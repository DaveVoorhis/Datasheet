import {
    evaluateFormExpression,
    evaluateFormCondition,
    extractParentFieldsFromPredicate,
    interpolateFormTemplate,
    formatDisplayValue,
    humanizeFieldName,
    normalizeDateInputValue
} from "./form-expr.js";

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
    "CUSTOM",
    "COMPUTED",
    "LOOKUP",
    "SLIDER",
    "RATING",
    "BADGE",
    "PROGRESS"
];

const PALETTE_WIDGETS = [
    { type: "TEXT_INPUT", label: "Text", icon: "Aa" },
    { type: "TEXT_AREA", label: "Area", icon: "¶" },
    { type: "NUMBER_INPUT", label: "Number", icon: "#" },
    { type: "SELECT", label: "Select", icon: "▾" },
    { type: "LOOKUP", label: "Lookup", icon: "🔗" },
    { type: "CHECKBOX", label: "Check", icon: "☑" },
    { type: "TOGGLE", label: "Toggle", icon: "◐" },
    { type: "DATE_PICKER", label: "Date", icon: "📅" },
    { type: "DATETIME_PICKER", label: "DateTime", icon: "🕒" },
    { type: "SLIDER", label: "Slider", icon: "━●" },
    { type: "RATING", label: "Rating", icon: "★" },
    { type: "COMPUTED", label: "Formula", icon: "fx" },
    { type: "BADGE", label: "Badge", icon: "●" },
    { type: "PROGRESS", label: "Progress", icon: "▰" },
    { type: "LABEL", label: "Label", icon: "T" },
    { type: "BUTTON", label: "Button", icon: "▶" },
    { type: "DIVIDER", label: "Divider", icon: "—" }
];

const SIZE_UNITS = ["FR", "PX", "PERCENT", "AUTO"];
const ACTION_TYPES = ["SUBMIT", "NEW", "DUPLICATE", "RESET", "DELETE", "REFRESH", "PRINT", "SET_FIELDS", "CALL_ENDPOINT", "OPEN_FORM", "OPEN_URI", "CODE_BEHIND"];
const CODE_BEHIND_EVENTS = [
    "FORM_OPEN",
    "FORM_LOAD",
    "RECORD_CURRENT",
    "RECORD_NEW",
    "FIELD_CHANGE",
    "FIELD_BLUR",
    "WIDGET_CLICK",
    "BEFORE_SAVE",
    "AFTER_SAVE",
    "BEFORE_DELETE",
    "AFTER_DELETE",
    "PARAMS_CHANGED",
    "CUSTOM"
];

function setElementClass(el, className, active) {
    if (el) {
        el.classList.toggle(className, Boolean(active));
    }
}

function columnLetters(index) {
    let n = index;
    let out = "";
    while (n >= 0) {
        out = String.fromCharCode(65 + (n % 26)) + out;
        n = Math.floor(n / 26) - 1;
    }
    return out;
}

function formatCellRef(row, col) {
    return `${columnLetters(col)}${row + 1}`;
}

function formatTrackSize(track, isColumn) {
    if (!track) return isColumn ? "1fr" : "auto";
    const unit = String(track.unit || (isColumn ? "FR" : "AUTO")).toUpperCase();
    const val = isColumn ? track.width : track.height;
    if (unit === "PX" && val != null) return `${Math.round(Number(val))}px`;
    if (unit === "PERCENT" && val != null) return `${Number(val)}%`;
    if (unit === "FR" && val != null) return `${Number(val)}fr`;
    return "auto";
}

function designerTrackCssSize(track, isColumn) {
    if (!track) return isColumn ? "minmax(96px, 1fr)" : "minmax(40px, auto)";
    const unit = String(track.unit || (isColumn ? "FR" : "AUTO")).toUpperCase();
    const val = isColumn ? track.width : track.height;
    if (unit === "PX" && val != null) {
        const px = Math.max(isColumn ? 48 : 32, Number(val));
        return `${px}px`;
    }
    if (unit === "PERCENT" && val != null) return `minmax(72px, ${Number(val)}%)`;
    if (unit === "FR" && val != null) return `minmax(84px, ${Number(val)}fr)`;
    return isColumn ? "minmax(96px, auto)" : "minmax(40px, auto)";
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

function inferSubformLinkMode(sf) {
    if (!sf) return "NONE";
    const raw = sf.linkMode ? String(sf.linkMode).trim().toUpperCase() : "";
    if (raw === "NONE" || raw === "FOREIGN_KEY" || raw === "FIELD_MAPPING" || raw === "PREDICATE") {
        return raw;
    }
    if (sf.foreignKeyName) return "FOREIGN_KEY";
    const hasMaps = sf.fieldMappings && Object.keys(sf.fieldMappings).length > 0;
    if (sf.predicate && !hasMaps) return "PREDICATE";
    if (hasMaps) return "FIELD_MAPPING";
    return "NONE";
}

function formatPredicateIdent(prefix, name) {
    const clean = String(name || "").trim();
    if (!clean) return "";
    if (/^[A-Za-z_][A-Za-z0-9_$]*$/.test(clean)) {
        return `${prefix}${clean}`;
    }
    return `${prefix}[${clean}]`;
}

function formatSubformRestrictionBadge(sf, resolvedInfo = null) {
    const mode = inferSubformLinkMode(resolvedInfo || sf);
    if (mode === "NONE") {
        return "All";
    }
    if (mode === "FOREIGN_KEY") {
        const maps = resolvedInfo?.resolvedFieldMappings || sf?.fieldMappings || {};
        const entries = Object.entries(maps);
        if (entries.length === 1) {
            return `FK: ${entries[0][0]} → ${entries[0][1]}`;
        }
        if (entries.length > 1) {
            return `FK (${entries.length})`;
        }
        const fkName = resolvedInfo?.foreignKeyName || sf?.foreignKeyName;
        return fkName ? `FK: ${fkName}` : "FK";
    }
    if (mode === "FIELD_MAPPING") {
        const maps = resolvedInfo?.resolvedFieldMappings || sf?.fieldMappings || {};
        const entries = Object.entries(maps);
        if (entries.length === 1) {
            return `Map: ${entries[0][0]} → ${entries[0][1]}`;
        }
        return `Map: ${entries.length} field${entries.length === 1 ? "" : "s"}`;
    }
    const pred = String((resolvedInfo?.predicate ?? sf?.predicate) || "").trim();
    if (!pred) return "Where";
    return pred.length > 34 ? `Where: ${pred.slice(0, 31)}…` : `Where: ${pred}`;
}

function createBlankFormDraft() {
    return {
        id: "",
        title: "",
        description: null,
        datasourceId: null,
        tableName: null,
        readOnly: false,
        allowFilter: true,
        allowSort: true,
        viewParameters: {},
        writeTargets: [],
        codeBehind: null,
        columns: [defaultColumnTrack(), defaultColumnTrack()],
        rows: [defaultRowTrack(), defaultRowTrack()],
        cells: [],
        properties: {}
    };
}

function sanitizeIdFragment(raw) {
    const cleaned = String(raw || "")
        .trim()
        .toLowerCase()
        .replace(/[^a-z0-9._-]+/g, "-")
        .replace(/^-+|-+$/g, "");
    return cleaned && /^[a-z0-9]/.test(cleaned) ? cleaned : "form";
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

function widgetTypeForColumn(col, schema = null) {
    if (schema && col?.name) {
        const lower = String(col.name).toLowerCase();
        const hasLookup = (schema.lookups || []).some(l => String(l.columnName || "").toLowerCase() === lower)
            || (schema.foreignKeys || []).some(fk => (fk.columns || []).length === 1 && String(fk.columns[0]).toLowerCase() === lower);
        if (hasLookup) return "LOOKUP";
    }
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

function normalizeComparableValue(val) {
    if (val === undefined || val === null) return "";
    if (typeof val === "object") return JSON.stringify(val);
    return String(val);
}

function getBadgeColorVariant(text, colorMap) {
    const raw = String(text ?? "").trim();
    const lower = raw.toLowerCase();
    if (colorMap && typeof colorMap === "object") {
        for (const [k, v] of Object.entries(colorMap)) {
            if (String(k).trim().toLowerCase() === lower) {
                return String(v || "muted").toLowerCase();
            }
        }
    }
    if (["active", "open", "shipped", "paid", "approved", "complete", "completed", "done", "ok", "true", "yes", "pass"].includes(lower)) {
        return "green";
    }
    if (["review", "pending", "warning", "hold", "draft", "in_progress", "partial"].includes(lower)) {
        return "amber";
    }
    if (["error", "rejected", "cancelled", "canceled", "overdue", "failed", "closed", "inactive", "false", "no"].includes(lower)) {
        return "red";
    }
    if (["info", "new", "restock", "internal_transfer"].includes(lower)) {
        return "blue";
    }
    return "muted";
}

function findColumnSchema(schema, fieldName) {
    if (!schema || !fieldName || !Array.isArray(schema.columns)) return null;
    const lower = String(fieldName).toLowerCase();
    return schema.columns.find(c => String(c.name || "").toLowerCase() === lower) || null;
}

function findSchemaLookupForField(schema, fieldName) {
    if (!schema || !fieldName) return null;
    const lower = String(fieldName).toLowerCase();
    const direct = (schema.lookups || []).find(l => String(l.columnName || "").toLowerCase() === lower);
    if (direct) return direct;
    const fk = (schema.foreignKeys || []).find(f =>
        Array.isArray(f.columns) && f.columns.length === 1 && String(f.columns[0]).toLowerCase() === lower
        && f.referencedTable && Array.isArray(f.referencedColumns) && f.referencedColumns.length >= 1
    );
    if (fk) {
        return {
            sourceType: "FOREIGN_KEY",
            columnName: fk.columns[0],
            targetDatasourceId: schema.datasourceId,
            targetTable: fk.referencedTable,
            valueColumn: fk.referencedColumns[0],
            displayColumns: []
        };
    }
    return null;
}

function parseWidgetOptionsText(raw) {
    return String(raw || "")
        .split(/\r?\n/)
        .map(l => l.trim())
        .filter(Boolean)
        .map(line => {
            const idx = line.indexOf(":");
            if (idx < 0) return { value: line, label: line };
            return { value: line.slice(0, idx).trim(), label: line.slice(idx + 1).trim() };
        });
}

function parseKeyValueLines(raw) {
    const out = {};
    for (const line of String(raw || "").split(/\r?\n/)) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        const idx = trimmed.indexOf(":");
        if (idx <= 0) continue;
        const k = trimmed.slice(0, idx).trim();
        const v = trimmed.slice(idx + 1).trim();
        if (k) out[k] = v;
    }
    return out;
}

const FIELD_LOOKUP_WIDGET_TYPES = new Set([
    "TEXT_INPUT",
    "TEXT_AREA",
    "NUMBER_INPUT",
    "SELECT",
    "LOOKUP",
    "RADIO_GROUP",
    "UUID_INPUT",
    "DATE_PICKER",
    "DATETIME_PICKER",
    "CHECKBOX",
    "TOGGLE",
    "SLIDER",
    "RATING"
]);

function isViewDatasource(dsId) {
    return String(dsId || "").trim().toLowerCase() === "views";
}

function isFieldWidgetBindable(widgetType) {
    return FIELD_LOOKUP_WIDGET_TYPES.has(String(widgetType || "").toUpperCase());
}

function isMultiLineText(val) {
    return typeof val === "string" && (val.includes("\n") || val.includes("\r"));
}

function formatMultiLinePreview(val) {
    return String(val ?? "").replace(/\r?\n/g, " ⏎ ");
}

function parseParamsMapInput(raw) {
    const text = String(raw || "").trim();
    if (!text) return {};
    if (text.startsWith("{")) {
        try {
            const parsed = JSON.parse(text);
            if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
                const out = {};
                for (const [k, v] of Object.entries(parsed)) {
                    if (k) out[k] = v == null ? "" : String(v);
                }
                return out;
            }
        } catch { /* fall through to line parser */ }
    }
    const out = {};
    for (const line of text.split(/\r?\n/)) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        const colonIdx = trimmed.indexOf(":");
        const eqIdx = trimmed.indexOf("=");
        let sep = -1;
        if (colonIdx > 0 && eqIdx > 0) sep = Math.min(colonIdx, eqIdx);
        else sep = Math.max(colonIdx, eqIdx);
        if (sep <= 0) continue;
        const k = trimmed.slice(0, sep).trim();
        const v = trimmed.slice(sep + 1).trim();
        if (k) out[k] = v;
    }
    return out;
}

function formatParamsMapOutput(obj) {
    if (!obj || typeof obj !== "object" || Object.keys(obj).length === 0) return "";
    return Object.entries(obj)
        .map(([k, v]) => `${k}: ${v == null ? "" : (typeof v === "object" ? JSON.stringify(v) : String(v))}`)
        .join("\n");
}

function parseFieldMappingLines(raw) {
    const out = {};
    for (const line of String(raw || "").split(/\r?\n/)) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        const eqIdx = trimmed.indexOf("=");
        const colonIdx = trimmed.indexOf(":");
        let sep = -1;
        if (eqIdx > 0 && colonIdx > 0) sep = Math.min(eqIdx, colonIdx);
        else sep = Math.max(eqIdx, colonIdx);
        if (sep <= 0) continue;
        const k = trimmed.slice(0, sep).trim();
        const v = trimmed.slice(sep + 1).trim();
        if (k && v) out[k] = v;
    }
    return out;
}

function formatFieldMappingLines(map) {
    if (!map || typeof map !== "object" || Object.keys(map).length === 0) return "";
    return Object.entries(map).map(([k, v]) => `${k}=${v}`).join("\n");
}

function buildViewParamsQueryString(viewParams) {
    const qs = new URLSearchParams();
    for (const [k, v] of Object.entries(viewParams || {})) {
        if (v !== undefined && v !== null && String(v).trim() !== "") {
            qs.set(`param.${k}`, String(v));
        }
    }
    const str = qs.toString();
    return str ? `?${str}` : "";
}

function getEffectiveFieldLookup(widget, ctx, schema = ctx?.schema) {
    if (!widget) return null;
    const explicit = widget.lookup;
    if (explicit && typeof explicit === "object") {
        const st = String(explicit.sourceType || "AUTO").toUpperCase();
        if (st === "NONE") {
            return null;
        }
        if (st === "STATIC" || st === "TABLE" || st === "CODE") {
            return {
                ...explicit,
                sourceType: st,
                columnName: widget.fieldName || null,
                _source: "form"
            };
        }
    }
    const props = widget.properties || {};
    if (props.lookupDatasourceId && props.lookupTableName) {
        return {
            sourceType: "TABLE",
            allowCustomValue: Boolean(explicit?.allowCustomValue),
            targetDatasourceId: props.lookupDatasourceId,
            targetTable: props.lookupTableName,
            valueColumn: props.lookupValueColumn || null,
            displayColumns: props.lookupLabelColumn ? [props.lookupLabelColumn] : [],
            columnName: widget.fieldName || null,
            _source: "form"
        };
    }
    const schemaLkp = widget.fieldName && schema ? findSchemaLookupForField(schema, widget.fieldName) : null;
    if (schemaLkp) {
        return {
            ...schemaLkp,
            allowCustomValue: Boolean(schemaLkp.allowCustomValue || explicit?.allowCustomValue),
            _source: "schema"
        };
    }
    return null;
}

export class FormsController {
    constructor(deps) {
        this.deps = deps;
        this.runtimeState = {
            form: null,
            schema: null,
            allRows: [],
            rows: [],
            pageInfo: null,
            recordIndex: 0,
            isNewRecord: false,
            values: {},
            baselineValues: {},
            isDirty: false,
            fieldErrors: {},
            showRecordList: false,
            subformData: {},
            lookupCache: {},
            viewParams: {},
            renderSeq: 0,
            actionOutput: null,
            activeCtx: null,
            widgetStatePatches: {},
            lastCommittedValues: {},
            globalFilter: "",
            colFilters: {},
            showColFilters: false,
            sortSpecs: []
        };
        this._applyingCodeBehindPatch = false;
        this._activeLookupPopoverCleanup = null;
        this.editorState = {
            editingId: null,
            mode: "VISUAL", // 'VISUAL' | 'PREVIEW' | 'JSON'
            draft: createBlankFormDraft(),
            selectedRow: 0,
            selectedCol: 0,
            selection: { anchorRow: 0, anchorCol: 0, focusRow: 0, focusCol: 0 },
            activeTrack: null,
            boundSchema: null,
            boundColumns: [],
            boundViewMeta: null,
            relatedTables: [],
            referencedTables: [],
            allRelationships: [],
            subformSchemas: {},
            subformRelationshipsCache: {},
            undoStack: [],
            redoStack: [],
            clipboardCell: null,
            previewValues: null,
            previewSubformData: {},
            previewRowSample: null
        };
        this.wireEditorEvents();
    }

    getEls() {
        return this.deps.els;
    }

    isRuntimeDirty() {
        return Boolean(this.runtimeState.isDirty);
    }

    confirmDiscardDirtyIfNeeded() {
        if (!this.runtimeState.isDirty) return true;
        return window.confirm("You have unsaved changes in this form. Discard them?");
    }

    recomputeDirtyFlag() {
        const vals = this.runtimeState.values || {};
        const base = this.runtimeState.baselineValues || {};
        const keys = new Set([...Object.keys(vals), ...Object.keys(base)]);
        let dirty = false;
        for (const k of keys) {
            if (normalizeComparableValue(vals[k]) !== normalizeComparableValue(base[k])) {
                dirty = true;
                break;
            }
        }
        this.runtimeState.isDirty = dirty;
        const pill = document.getElementById("form-dirty-pill");
        if (pill) {
            pill.classList.toggle("hidden", !dirty);
        }
    }

    async applyExternalGlobalFilter(filterText) {
        if (!this.runtimeState.form) return;
        this.runtimeState.globalFilter = String(filterText || "");
        this.runtimeState.recordIndex = 0;
        const globalInput = /** @type {HTMLInputElement | null} */ (document.getElementById("form-filter-global"));
        if (globalInput) globalInput.value = this.runtimeState.globalFilter;
        await this.applyQueryChange();
    }

    // ==================== Runtime Form View ====================

    async renderRuntimeView(form, options = {}) {
        const container = this.getEls().formRuntimeView;
        if (!container || !form) return;

        if (typeof this._activeLookupPopoverCleanup === "function") {
            this._activeLookupPopoverCleanup();
            this._activeLookupPopoverCleanup = null;
        }

        this.runtimeState.renderSeq += 1;
        this.runtimeState.form = cloneFormDef(form);
        this.runtimeState.schema = null;
        this.runtimeState.allRows = [];
        this.runtimeState.rows = [];
        this.runtimeState.pageInfo = null;
        this.runtimeState.recordIndex = 0;
        this.runtimeState.isNewRecord = false;
        this.runtimeState.fieldErrors = {};
        this.runtimeState.isDirty = false;
        this.runtimeState.subformData = {};
        this.runtimeState.lookupCache = {};
        this.runtimeState.actionOutput = null;
        this.runtimeState.widgetStatePatches = {};
        this.runtimeState.globalFilter = "";
        this.runtimeState.colFilters = {};
        this.runtimeState.showColFilters = false;
        this.runtimeState.sortSpecs = [];

        const viewDef = this.getActiveViewDef(form);
        const initParams = {};
        if (viewDef && Array.isArray(viewDef.parameters)) {
            for (const p of viewDef.parameters) {
                if (p.defaultValue != null && p.defaultValue !== "") {
                    initParams[p.name] = String(p.defaultValue);
                }
            }
        }
        if (form.viewParameters && typeof form.viewParameters === "object") {
            for (const [k, v] of Object.entries(form.viewParameters)) {
                if (v != null && String(v) !== "") initParams[k] = String(v);
            }
        }
        if (options?.viewParams && typeof options.viewParams === "object") {
            for (const [k, v] of Object.entries(options.viewParams)) {
                if (v != null && String(v) !== "") initParams[k] = String(v);
            }
        }
        this.runtimeState.viewParams = initParams;

        const defaults = this.collectDefaultValues(form, { forNewRecord: true });
        this.runtimeState.values = defaults;
        this.runtimeState.baselineValues = cloneFormDef(defaults);
        this.runtimeState.lastCommittedValues = cloneFormDef(defaults);

        const missingRequiredParams = Boolean(
            isViewDatasource(form.datasourceId)
            && viewDef
            && Array.isArray(viewDef.parameters)
            && viewDef.parameters.some(p =>
                p.required !== false && (initParams[p.name] == null || String(initParams[p.name]).trim() === "")
            )
        );

        if (form.datasourceId && form.tableName) {
            if (missingRequiredParams) {
                await this.loadResolvedFormSchema(form);
            } else {
                await this.loadBoundDatasourceRecords(form);
            }
        }

        this.drawRuntimeDom();

        if (missingRequiredParams) {
            this.setRuntimeStatus("info", "Enter required View parameters above and click Apply to load records.");
            const bar = document.getElementById("form-view-params-bar");
            const firstMissing = (viewDef?.parameters || []).find(p =>
                p.required !== false && (initParams[p.name] == null || String(initParams[p.name]).trim() === "")
            );
            if (bar && firstMissing) {
                const ctrl = bar.querySelector(`[data-param-name="${CSS.escape(firstMissing.name)}"]`);
                if (ctrl && typeof ctrl.focus === "function") {
                    ctrl.focus();
                }
            }
        }

        if (this.hasActiveCodeBehind(form)) {
            await this.dispatchCodeBehindEvent("FORM_OPEN");
            await this.dispatchCodeBehindEvent("FORM_LOAD");
            if (!missingRequiredParams) {
                await this.dispatchCodeBehindEvent(this.runtimeState.isNewRecord ? "RECORD_NEW" : "RECORD_CURRENT");
            }
        }
    }

    getActiveViewDef(form = this.runtimeState.form) {
        if (!form || String(form.datasourceId || "").toLowerCase() !== "views" || !form.tableName) {
            return null;
        }
        const views = this.deps.getCellInfo()?.derivedDatasources || [];
        return views.find(v => String(v.id || "").toLowerCase() === String(form.tableName).toLowerCase()) || null;
    }

    getRuntimeColumns(form = this.runtimeState.form) {
        if (Array.isArray(this.runtimeState.schema?.columns) && this.runtimeState.schema.columns.length > 0) {
            return this.runtimeState.schema.columns;
        }
        const names = new Set();
        for (const cell of form?.cells || []) {
            if (cell.contentKind === "WIDGET" && cell.widget?.fieldName) {
                names.add(cell.widget.fieldName);
            }
        }
        if (this.runtimeState.allRows.length > 0) {
            for (const k of Object.keys(this.runtimeState.allRows[0])) {
                names.add(k);
            }
        }
        return Array.from(names).map(name => ({ name, datasheetType: "STRING" }));
    }

    hasActiveRuntimeQuery() {
        const rs = this.runtimeState;
        if (rs.globalFilter.trim() !== "") return true;
        if (rs.sortSpecs.length > 0) return true;
        return Object.values(rs.colFilters).some(v => String(v ?? "").trim() !== "");
    }

    hasActiveRuntimeFilters() {
        const rs = this.runtimeState;
        if (rs.globalFilter.trim() !== "") return true;
        return Object.values(rs.colFilters).some(v => String(v ?? "").trim() !== "");
    }

    buildBoundRowsQueryParams(form, cursor = null) {
        const params = new URLSearchParams();
        params.set("limit", "200");
        if (cursor) {
            params.set("cursor", cursor);
        }
        const allowFilter = form.allowFilter !== false;
        const allowSort = form.allowSort !== false;
        if (allowSort && this.runtimeState.sortSpecs.length > 0) {
            params.set("sortBy", this.runtimeState.sortSpecs.map(s => s.col).join(","));
            params.set("sortDir", this.runtimeState.sortSpecs.map(s => s.dir.toUpperCase()).join(","));
        }
        if (allowFilter) {
            const g = this.runtimeState.globalFilter.trim();
            if (g) {
                params.set("filter", g);
            } else {
                const activeCols = Object.entries(this.runtimeState.colFilters)
                    .filter(([, v]) => String(v ?? "").trim() !== "");
                if (activeCols.length === 1 && this.deps.isSimpleServerFilterExpr(activeCols[0][1])) {
                    params.set("filterColumn", activeCols[0][0]);
                    params.set("filter", String(activeCols[0][1]).trim());
                }
            }
        }
        for (const [k, v] of Object.entries(this.runtimeState.viewParams || {})) {
            if (v !== undefined && v !== null && String(v).trim() !== "") {
                params.set(`param.${k}`, String(v));
            }
        }
        return `?${params.toString()}`;
    }

    async loadResolvedFormSchema(form) {
        if (!form?.id || !form?.datasourceId || !form?.tableName) return null;
        const pqs = buildViewParamsQueryString(this.runtimeState.viewParams);
        const resolvedUrl = `/api/v1/forms/${encodeURIComponent(form.id)}/resolved-schema${pqs}`;
        const schemaRes = await this.deps.apiJson(resolvedUrl, {
            actionLabel: `Load schema ${form.datasourceId}/${form.tableName}`,
            skipDisconnectModal: true,
            isMutation: false
        });
        if (schemaRes.ok && schemaRes.data && !schemaRes.data.unbound) {
            this.runtimeState.schema = schemaRes.data;
            return schemaRes.data;
        }
        const paths = resolveDatasourceApiPaths(form.datasourceId, form.tableName);
        if (paths) {
            const fallbackRes = await this.deps.apiJson(paths.schemaUrl, {
                actionLabel: `Load schema ${form.datasourceId}/${form.tableName}`,
                skipDisconnectModal: true,
                isMutation: false
            });
            if (fallbackRes.ok) {
                this.runtimeState.schema = fallbackRes.data;
                return fallbackRes.data;
            }
        }
        return null;
    }

    async loadBoundDatasourceRecords(form, { append = false } = {}) {
        const paths = resolveDatasourceApiPaths(form.datasourceId, form.tableName);
        if (!paths) return;

        const schemaPromise = this.runtimeState.schema && append
            ? Promise.resolve(this.runtimeState.schema)
            : this.loadResolvedFormSchema(form);

        let rowsPromise;
        if (isViewDatasource(form.datasourceId)) {
            const cursor = append ? (this.runtimeState.pageInfo?.nextCursor || null) : null;
            const allowFilter = form.allowFilter !== false;
            const allowSort = form.allowSort !== false;
            const body = {
                paramValues: this.runtimeState.viewParams || {},
                limit: 200,
                cursor,
                includeTotal: true
            };
            if (allowSort && this.runtimeState.sortSpecs.length > 0) {
                body.sortBy = this.runtimeState.sortSpecs.map(s => s.col).join(",");
                body.sortDir = this.runtimeState.sortSpecs.map(s => s.dir.toUpperCase()).join(",");
            }
            if (allowFilter) {
                const g = this.runtimeState.globalFilter.trim();
                if (g) {
                    body.filter = g;
                } else {
                    const activeCols = Object.entries(this.runtimeState.colFilters)
                        .filter(([, v]) => String(v ?? "").trim() !== "");
                    if (activeCols.length === 1 && this.deps.isSimpleServerFilterExpr(activeCols[0][1])) {
                        body.filterColumn = activeCols[0][0];
                        body.filter = String(activeCols[0][1]).trim();
                    }
                }
            }
            rowsPromise = this.deps.apiJson(`/api/v1/views/${encodeURIComponent(form.tableName)}/invoke`, {
                method: "POST",
                body: JSON.stringify(body),
                actionLabel: `Invoke View ${form.tableName}`,
                skipDisconnectModal: true,
                isMutation: false
            });
        } else {
            const cursor = append ? (this.runtimeState.pageInfo?.nextCursor || null) : null;
            const qs = this.buildBoundRowsQueryParams(form, cursor);
            rowsPromise = this.deps.apiJson(`${paths.rowsUrl}${qs}`, {
                actionLabel: `Load rows ${form.datasourceId}/${form.tableName}`,
                isMutation: false
            });
        }

        const [, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (rowsRes.ok && Array.isArray(rowsRes.data?.rows)) {
            if (!this.runtimeState.schema && rowsRes.data?.schema) {
                this.runtimeState.schema = rowsRes.data.schema;
            }
            this.runtimeState.allRows = append
                ? [...this.runtimeState.allRows, ...rowsRes.data.rows]
                : rowsRes.data.rows;
            this.runtimeState.pageInfo = rowsRes.data.pageInfo || null;
            this.applyRuntimeFiltersAndSort();
        } else if (!rowsRes.ok) {
            this.setRuntimeStatus("error", rowsRes.data?.error || this.deps.formatApiErrorMessage(rowsRes.data, rowsRes.status));
        }
    }

    applyRuntimeFiltersAndSort() {
        const form = this.runtimeState.form;
        if (!form) return;
        const columns = this.getRuntimeColumns(form);
        const colByName = new Map(columns.map(c => [c.name, c]));
        const allowFilter = form.allowFilter !== false;
        const allowSort = form.allowSort !== false;

        let list = [...this.runtimeState.allRows];
        if (allowFilter) {
            const gQuery = this.runtimeState.globalFilter.trim().toLowerCase();
            list = list.filter(row => {
                if (gQuery) {
                    const anyMatch = columns.some(col =>
                        this.deps.valueToFilterString(row[col.name]).toLowerCase().includes(gQuery)
                    );
                    if (!anyMatch) return false;
                }
                for (const col of columns) {
                    const expr = this.runtimeState.colFilters[col.name];
                    if (expr && !this.deps.matchesColumnFilter(row[col.name], expr, col)) {
                        return false;
                    }
                }
                return true;
            });
        }

        if (allowSort && this.runtimeState.sortSpecs.length > 0) {
            list.sort((rowA, rowB) => {
                for (const spec of this.runtimeState.sortSpecs) {
                    const col = colByName.get(spec.col) || { name: spec.col, datasheetType: "STRING" };
                    const cmp = this.deps.compareGridValues(rowA[col.name], rowB[col.name], col, spec.dir);
                    if (cmp !== 0) return cmp;
                }
                return 0;
            });
        }

        this.runtimeState.rows = list;
        if (list.length > 0) {
            if (this.runtimeState.recordIndex >= list.length || this.runtimeState.recordIndex < 0) {
                this.runtimeState.recordIndex = 0;
            }
            this.setRuntimeRecord(form, this.runtimeState.recordIndex, { isNew: false });
        } else {
            this.setRuntimeRecord(form, 0, { isNew: !this.hasActiveRuntimeFilters() });
        }
    }

    setRuntimeRecord(form, index, { isNew = false, valuesOverride = null } = {}) {
        const rows = this.runtimeState.rows;
        this.runtimeState.recordIndex = isNew ? 0 : Math.max(0, Math.min(index, Math.max(0, rows.length - 1)));
        this.runtimeState.isNewRecord = Boolean(isNew);
        let nextValues;
        if (valuesOverride) {
            nextValues = { ...this.collectDefaultValues(form, { forNewRecord: isNew }), ...valuesOverride };
        } else if (isNew || !rows[this.runtimeState.recordIndex]) {
            nextValues = this.collectDefaultValues(form, { forNewRecord: true });
        } else {
            nextValues = { ...this.collectDefaultValues(form, { forNewRecord: false }), ...rows[this.runtimeState.recordIndex] };
        }
        this.runtimeState.values = nextValues;
        this.runtimeState.baselineValues = isNew ? {} : cloneFormDef(nextValues);
        this.runtimeState.lastCommittedValues = cloneFormDef(nextValues);
        this.runtimeState.isDirty = Boolean(valuesOverride && isNew);
        this.runtimeState.fieldErrors = {};
        this.runtimeState.subformData = {};
        this.runtimeState.widgetStatePatches = {};
    }

    collectDefaultValues(form, { forNewRecord = false } = {}) {
        const vals = {};
        for (const cell of form.cells || []) {
            if (cell.contentKind === "WIDGET" && cell.widget?.fieldName) {
                const w = cell.widget;
                if (w.defaultValue !== undefined && w.defaultValue !== null) {
                    vals[w.fieldName] = w.defaultValue;
                } else if (forNewRecord && String(w.type).toUpperCase() === "UUID_INPUT" && w.properties?.autoGenerate) {
                    vals[w.fieldName] = generateUuidV4();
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
        container.tabIndex = -1;
        if (!container.dataset.keysWired) {
            container.dataset.keysWired = "true";
            container.addEventListener("keydown", (e) => {
                if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "s") {
                    e.preventDefault();
                    void this.handleFormAction("SUBMIT");
                } else if (e.altKey && e.key === "ArrowLeft") {
                    e.preventDefault();
                    this.navigateRecord(this.runtimeState.recordIndex - 1);
                } else if (e.altKey && e.key === "ArrowRight") {
                    e.preventDefault();
                    this.navigateRecord(this.runtimeState.recordIndex + 1);
                }
            });
        }

        if (form.datasourceId && form.tableName) {
            const toolbarWrap = document.createElement("div");
            toolbarWrap.id = "form-runtime-toolbar-wrap";
            toolbarWrap.appendChild(this.buildBoundRecordToolbar(form));
            container.appendChild(toolbarWrap);

            const viewDef = this.getActiveViewDef(form);
            if (viewDef && Array.isArray(viewDef.parameters) && viewDef.parameters.length > 0) {
                container.appendChild(this.buildViewParamsBar(form, viewDef));
            }

            if (form.allowFilter !== false || form.allowSort !== false) {
                container.appendChild(this.buildRuntimeQueryBar(form));
            }
        }

        const split = document.createElement("div");
        split.id = "form-runtime-split";
        split.className = "form-runtime-split";

        const listPane = document.createElement("div");
        listPane.id = "form-record-list-pane";
        listPane.className = "form-record-list-pane hidden";
        split.appendChild(listPane);

        const cardWrap = document.createElement("div");
        cardWrap.id = "form-runtime-card-wrap";
        cardWrap.className = "form-runtime-card-wrap";
        cardWrap.appendChild(this.buildRuntimeCard(form));
        split.appendChild(cardWrap);

        container.appendChild(split);

        const actionResult = document.createElement("div");
        actionResult.id = "form-action-result";
        actionResult.className = "form-action-result hidden";
        container.appendChild(actionResult);

        const statusEl = document.createElement("div");
        statusEl.id = "form-runtime-status";
        statusEl.className = "inline-status hidden";
        container.appendChild(statusEl);

        this.renderRecordListPaneIfVisible(form);
    }

    buildViewParamsBar(form, viewDef) {
        const bar = document.createElement("div");
        bar.id = "form-view-params-bar";
        bar.className = "form-view-params-bar";

        const title = document.createElement("span");
        title.className = "ds-section-label";
        title.textContent = "View Parameters";
        bar.appendChild(title);

        for (const p of viewDef.parameters || []) {
            const lbl = document.createElement("label");
            lbl.className = "form-view-param-item";
            const nameSpan = document.createElement("span");
            nameSpan.textContent = p.label || p.name;
            if (p.required !== false) {
                const star = document.createElement("span");
                star.className = "view-param-req-star";
                star.textContent = "*";
                nameSpan.appendChild(star);
            }
            const pt = String(p.type || "STRING").toUpperCase();
            let ctrl;
            if (pt === "BOOLEAN") {
                const sel = document.createElement("select");
                const emptyOpt = document.createElement("option");
                emptyOpt.value = "";
                emptyOpt.textContent = "—";
                const trueOpt = document.createElement("option");
                trueOpt.value = "true";
                trueOpt.textContent = "true";
                const falseOpt = document.createElement("option");
                falseOpt.value = "false";
                falseOpt.textContent = "false";
                sel.append(emptyOpt, trueOpt, falseOpt);
                const curVal = this.runtimeState.viewParams[p.name] ?? "";
                sel.value = curVal === true ? "true" : (curVal === false ? "false" : String(curVal));
                ctrl = sel;
            } else {
                const inp = document.createElement("input");
                inp.type = "text";
                if (pt === "INTEGER") inp.inputMode = "numeric";
                else if (pt === "DECIMAL") inp.inputMode = "decimal";
                inp.value = this.runtimeState.viewParams[p.name] ?? "";
                inp.placeholder = p.defaultValue ?? "";
                ctrl = inp;
            }
            ctrl.dataset.paramName = p.name;
            const syncVal = () => {
                this.runtimeState.viewParams[p.name] = ctrl.value;
            };
            ctrl.addEventListener("input", syncVal);
            ctrl.addEventListener("change", syncVal);
            ctrl.addEventListener("keydown", (ev) => {
                if (ev.key === "Enter") {
                    ev.preventDefault();
                    applyBtn.click();
                }
            });
            lbl.appendChild(nameSpan);
            lbl.appendChild(ctrl);
            bar.appendChild(lbl);
        }

        const applyBtn = document.createElement("button");
        applyBtn.type = "button";
        applyBtn.id = "form-view-params-apply-btn";
        applyBtn.className = "btn-mini";
        applyBtn.textContent = "Apply";
        applyBtn.addEventListener("click", () => {
            void (async () => {
                const missing = (viewDef.parameters || []).filter(p =>
                    p.required !== false && (this.runtimeState.viewParams[p.name] == null || String(this.runtimeState.viewParams[p.name]).trim() === "")
                );
                if (missing.length > 0) {
                    const labels = missing.map(p => p.label || p.name).join(", ");
                    this.setRuntimeStatus("error", `Missing required View parameter(s): ${labels}.`);
                    const firstEl = bar.querySelector(`[data-param-name="${CSS.escape(missing[0].name)}"]`);
                    if (firstEl && typeof firstEl.focus === "function") firstEl.focus();
                    return;
                }
                this.setRuntimeStatus(null, "");
                await this.loadBoundDatasourceRecords(form);
                this.refreshRuntimeRecordsAndCard();
                if (this.hasActiveCodeBehind(form)) {
                    await this.dispatchCodeBehindEvent("PARAMS_CHANGED", { viewParams: { ...this.runtimeState.viewParams } });
                }
            })();
        });
        bar.appendChild(applyBtn);

        if (typeof this.deps.openViewParamsModal === "function") {
            const modalBtn = document.createElement("button");
            modalBtn.type = "button";
            modalBtn.id = "form-view-params-modal-btn";
            modalBtn.className = "btn-mini";
            modalBtn.textContent = "Parameters…";
            modalBtn.addEventListener("click", () => {
                this.deps.openViewParamsModal(viewDef, {
                    title: `Parameters · Form ${form.title || form.id}`,
                    submitLabel: "Apply Parameters",
                    initialValues: { ...this.runtimeState.viewParams },
                    onConfirm: async (vals) => {
                        this.runtimeState.viewParams = { ...vals };
                        bar.querySelectorAll("[data-param-name]").forEach(el => {
                            const pn = el.getAttribute("data-param-name");
                            if (pn && vals[pn] !== undefined) el.value = String(vals[pn]);
                        });
                        this.setRuntimeStatus(null, "");
                        await this.loadBoundDatasourceRecords(form);
                        this.refreshRuntimeRecordsAndCard();
                        if (this.hasActiveCodeBehind(form)) {
                            await this.dispatchCodeBehindEvent("PARAMS_CHANGED", { viewParams: { ...vals } });
                        }
                    }
                });
            });
            bar.appendChild(modalBtn);
        }
        return bar;
    }

    refreshRuntimeRecordsAndCard() {
        const form = this.runtimeState.form;
        if (!form) return;
        const toolbarWrap = document.getElementById("form-runtime-toolbar-wrap");
        if (toolbarWrap && form.datasourceId && form.tableName) {
            toolbarWrap.innerHTML = "";
            toolbarWrap.appendChild(this.buildBoundRecordToolbar(form));
        }
        const cardWrap = document.getElementById("form-runtime-card-wrap");
        if (cardWrap) {
            cardWrap.innerHTML = "";
            cardWrap.appendChild(this.buildRuntimeCard(form));
        }
        this.renderRecordListPaneIfVisible(form);
        this.updateRuntimeQueryBarState();
        this.renderActionResultDrawer();
    }

    renderRecordListPaneIfVisible(form) {
        const listPane = document.getElementById("form-record-list-pane");
        const split = document.getElementById("form-runtime-split");
        if (!listPane || !split) return;
        const show = Boolean(form.datasourceId && form.tableName && this.runtimeState.showRecordList);
        listPane.classList.toggle("hidden", !show);
        split.classList.toggle("has-list", show);
        if (!show) return;

        listPane.innerHTML = "";
        const rows = this.runtimeState.rows;
        if (rows.length === 0) {
            listPane.innerHTML = `<div class="form-hint" style="padding:10px;">No records</div>`;
            return;
        }
        const cols = this.getRuntimeColumns(form);
        const pkSet = new Set((this.runtimeState.schema?.primaryKeyColumns || []).map(c => String(c).toLowerCase()));
        const orderedCols = [
            ...cols.filter(c => pkSet.has(String(c.name).toLowerCase())),
            ...cols.filter(c => !pkSet.has(String(c.name).toLowerCase()))
        ].slice(0, 4);

        const table = document.createElement("table");
        table.className = "form-record-list-table";
        const thead = document.createElement("thead");
        const headTr = document.createElement("tr");
        for (const col of orderedCols) {
            const th = document.createElement("th");
            th.textContent = col.name;
            headTr.appendChild(th);
        }
        thead.appendChild(headTr);
        table.appendChild(thead);

        const tbody = document.createElement("tbody");
        rows.forEach((row, idx) => {
            const tr = document.createElement("tr");
            if (!this.runtimeState.isNewRecord && idx === this.runtimeState.recordIndex) {
                tr.classList.add("is-active");
            }
            tr.dataset.recordIndex = String(idx);
            for (const col of orderedCols) {
                const td = document.createElement("td");
                const raw = row[col.name];
                td.textContent = raw == null ? "" : String(raw);
                tr.appendChild(td);
            }
            tr.addEventListener("click", () => this.navigateRecord(idx));
            tbody.appendChild(tr);
        });
        table.appendChild(tbody);
        listPane.appendChild(table);
    }

    renderActionResultDrawer() {
        const el = document.getElementById("form-action-result");
        if (!el) return;
        const out = this.runtimeState.actionOutput;
        if (!out) {
            el.classList.add("hidden");
            el.innerHTML = "";
            return;
        }
        el.classList.remove("hidden");
        el.innerHTML = `
            <div class="subpanel-header-row" style="margin-bottom:6px;">
                <span class="ds-section-label">${escapeHtmlLocal(out.title || "Action Result")}</span>
                <button type="button" class="btn-mini" id="form-action-result-close">Dismiss</button>
            </div>
            <pre class="form-action-result-pre">${escapeHtmlLocal(typeof out.payload === "string" ? out.payload : JSON.stringify(out.payload, null, 2))}</pre>
        `;
        document.getElementById("form-action-result-close")?.addEventListener("click", () => {
            this.runtimeState.actionOutput = null;
            this.renderActionResultDrawer();
        });
    }

    navigateRecord(nextIndex) {
        const form = this.runtimeState.form;
        const rows = this.runtimeState.rows;
        if (!form || !rows[nextIndex]) return;
        if (!this.confirmDiscardDirtyIfNeeded()) return;
        this.setRuntimeRecord(form, nextIndex, { isNew: false });
        this.refreshRuntimeRecordsAndCard();
        if (this.hasActiveCodeBehind(form)) {
            void this.dispatchCodeBehindEvent("RECORD_CURRENT");
        }
    }

    buildRuntimeCard(form) {
        const card = document.createElement("div");
        card.className = "form-runtime-card";
        const formProps = form.properties || {};
        if (formProps.paddingPx != null && formProps.paddingPx !== "") {
            card.style.padding = `${Number(formProps.paddingPx)}px`;
        }
        if (formProps.maxWidthPx != null && formProps.maxWidthPx !== "") {
            card.style.maxWidth = `${Number(formProps.maxWidthPx)}px`;
        }

        const seq = ++this.runtimeState.renderSeq;
        const ctx = {
            form,
            values: this.runtimeState.values,
            originalValues: this.runtimeState.baselineValues,
            schema: this.runtimeState.schema,
            readOnly: Boolean(form.readOnly),
            allowTrackResize: true,
            isNewRecord: this.runtimeState.isNewRecord,
            recordIndex: this.runtimeState.recordIndex,
            recordCount: this.runtimeState.rows.length,
            fieldErrors: this.runtimeState.fieldErrors,
            subformData: this.runtimeState.subformData,
            lookupCache: this.runtimeState.lookupCache,
            renderSeq: seq,
            isStale: () => seq !== this.runtimeState.renderSeq,
            visitedForms: new Set([String(form.id).toLowerCase()]),
            widgetBindings: [],
            subformBindings: [],
            onFieldChange: (field, val) => {
                this.runtimeState.values[field] = val;
                if (this.runtimeState.fieldErrors[field]) {
                    delete this.runtimeState.fieldErrors[field];
                    this.clearFieldErrorDom(card, field);
                }
                this.recomputeDirtyFlag();
                this.updateDynamicFormState(ctx);
                this.scheduleSubformRefreshForField(ctx, field);
            },
            onFieldCommit: (field, val, widget = null) => {
                if (!field || this._applyingCodeBehindPatch) return;
                const oldVal = this.runtimeState.lastCommittedValues?.[field];
                if (normalizeComparableValue(oldVal) === normalizeComparableValue(val)) {
                    return;
                }
                this.runtimeState.lastCommittedValues[field] = val;
                if (this.hasActiveCodeBehind(form)) {
                    void this.dispatchCodeBehindEvent("FIELD_CHANGE", {
                        fieldName: field,
                        widgetId: widget?.widgetId || null,
                        oldValue: oldVal ?? null,
                        newValue: val ?? null
                    });
                }
            },
            onAction: (actionPayload) => void this.handleFormAction(actionPayload)
        };
        this.runtimeState.activeCtx = ctx;
        const grid = this.buildFormGridElement(form, ctx);
        card.appendChild(grid);
        return card;
    }

    hasActiveCodeBehind(form = this.runtimeState.form) {
        return Boolean(form?.codeBehind?.enabled !== false && form?.codeBehind?.pluginName);
    }

    shouldDispatchCodeBehindEvent(form, eventType, fieldName = null) {
        if (!this.hasActiveCodeBehind(form)) return false;
        const cb = form.codeBehind;
        const evUpper = String(eventType || "CUSTOM").toUpperCase();
        if (Array.isArray(cb.subscribedEvents) && cb.subscribedEvents.length > 0) {
            const allowed = cb.subscribedEvents.some(e => String(e || "").trim().toUpperCase() === evUpper);
            if (!allowed) return false;
        }
        if (evUpper === "FIELD_CHANGE" && Array.isArray(cb.fieldChangeFields) && cb.fieldChangeFields.length > 0 && fieldName) {
            const fLower = String(fieldName).trim().toLowerCase();
            return cb.fieldChangeFields.some(f => String(f || "").trim().toLowerCase() === fLower);
        }
        return true;
    }

    getCurrentRuntimePrimaryKey(form = this.runtimeState.form) {
        if (this.runtimeState.isNewRecord) return null;
        const row = this.runtimeState.rows[this.runtimeState.recordIndex] || {};
        const pkCol = this.runtimeState.schema?.primaryKeyColumns?.[0];
        if (pkCol && row[pkCol] != null) return String(row[pkCol]);
        for (const wt of form?.writeTargets || []) {
            if (!wt || wt.enabled === false) continue;
            const f = wt.primaryKeyField || wt.primaryKeyColumn;
            if (f && this.runtimeState.baselineValues?.[f] != null) {
                return String(this.runtimeState.baselineValues[f]);
            }
        }
        return null;
    }

    async dispatchCodeBehindEvent(eventType, extra = {}) {
        const form = this.runtimeState.form;
        if (!form || !this.shouldDispatchCodeBehindEvent(form, eventType, extra.fieldName)) {
            return null;
        }
        if (this._applyingCodeBehindPatch && String(eventType).toUpperCase() === "FIELD_CHANGE") {
            return null;
        }
        const rs = this.runtimeState;
        const payload = {
            eventType: String(eventType || "CUSTOM").toUpperCase(),
            formId: form.id,
            datasourceId: form.datasourceId || null,
            tableName: form.tableName || null,
            widgetId: extra.widgetId || null,
            fieldName: extra.fieldName || null,
            handlerName: extra.handlerName || null,
            oldValue: extra.oldValue ?? null,
            newValue: extra.newValue ?? null,
            values: rs.values || {},
            originalValues: rs.baselineValues || {},
            viewParams: extra.viewParams || rs.viewParams || {},
            subforms: rs.subformData || {},
            newRecord: Boolean(rs.isNewRecord),
            dirty: Boolean(rs.isDirty),
            recordIndex: Number(rs.recordIndex || 0),
            recordCount: Number(rs.rows.length || 0),
            primaryKey: this.getCurrentRuntimePrimaryKey(form),
            payload: extra.payload || {}
        };
        const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}/events`, {
            method: "POST",
            body: JSON.stringify(payload),
            actionLabel: `Form event ${payload.eventType}`,
            skipDisconnectModal: true,
            isMutation: true
        });
        if (!res.data) {
            if (!res.ok) {
                this.setRuntimeStatus("error", this.deps.formatApiErrorMessage(res.data, res.status));
            }
            return null;
        }
        await this.applyCodeBehindResponse(res.data, form);
        return res.data;
    }

    syncValueToDomControls(ctx, fieldName, nextVal) {
        if (!ctx || !Array.isArray(ctx.widgetBindings)) return;
        const fLower = String(fieldName).toLowerCase();
        for (const binding of ctx.widgetBindings) {
            const w = binding.widget;
            if (!w || !w.fieldName || String(w.fieldName).toLowerCase() !== fLower) continue;
            const wType = String(w.type || "").toUpperCase();
            for (const ctrl of binding.controlEls || []) {
                if (!ctrl) continue;
                if (ctrl.type === "checkbox") {
                    ctrl.checked = nextVal === true || String(nextVal).toLowerCase() === "true" || nextVal === 1 || nextVal === "1";
                } else if (ctrl.type === "radio") {
                    ctrl.checked = nextVal != null && String(nextVal) === String(ctrl.value);
                } else if (ctrl.tagName === "SELECT") {
                    ctrl.value = nextVal == null ? "" : String(nextVal);
                } else if (wType === "DATE_PICKER") {
                    ctrl.value = normalizeDateInputValue(nextVal, false);
                } else if (wType === "DATETIME_PICKER") {
                    ctrl.value = normalizeDateInputValue(nextVal, true);
                } else if (ctrl.tagName === "INPUT" && ctrl.type !== "number" && ctrl.type !== "range" && ctrl.type !== "file") {
                    const strVal = nextVal == null ? "" : String(nextVal);
                    ctrl.dataset.rawValue = strVal;
                    if (isMultiLineText(strVal)) {
                        ctrl.classList.add("is-multiline");
                        ctrl.value = formatMultiLinePreview(strVal);
                        ctrl.readOnly = true;
                    } else {
                        ctrl.classList.remove("is-multiline");
                        ctrl.value = strVal;
                    }
                } else {
                    ctrl.value = nextVal == null ? "" : String(nextVal);
                }
            }
            if (typeof binding.refreshLookupHint === "function") {
                binding.refreshLookupHint(nextVal);
            }
        }
    }

    async applyCodeBehindResponse(resp, form = this.runtimeState.form) {
        if (!resp || typeof resp !== "object") return;
        const ctx = this.runtimeState.activeCtx;
        const card = document.querySelector("#form-runtime-card-wrap .form-runtime-card");

        this._applyingCodeBehindPatch = true;
        try {
            if (Array.isArray(resp.clearFieldErrors)) {
                for (const fn of resp.clearFieldErrors) {
                    if (!fn) continue;
                    delete this.runtimeState.fieldErrors[fn];
                    if (card) this.clearFieldErrorDom(card, fn);
                }
            }
            if (resp.fieldErrors && typeof resp.fieldErrors === "object") {
                for (const [fn, msg] of Object.entries(resp.fieldErrors)) {
                    if (msg) this.runtimeState.fieldErrors[fn] = String(msg);
                    else delete this.runtimeState.fieldErrors[fn];
                }
                if (Object.keys(resp.fieldErrors).length > 0) {
                    this.paintRuntimeValidationErrors(this.runtimeState.fieldErrors, Object.keys(resp.fieldErrors)[0]);
                }
            }

            if (resp.setValues && typeof resp.setValues === "object") {
                for (const [k, v] of Object.entries(resp.setValues)) {
                    this.runtimeState.values[k] = v;
                    if (ctx?.values) ctx.values[k] = v;
                    this.runtimeState.lastCommittedValues[k] = v;
                    this.syncValueToDomControls(ctx, k, v);
                }
                this.recomputeDirtyFlag();
            }

            if (resp.widgetStates && typeof resp.widgetStates === "object") {
                for (const [targetKey, patch] of Object.entries(resp.widgetStates)) {
                    if (!targetKey || !patch) continue;
                    this.runtimeState.widgetStatePatches[String(targetKey).toLowerCase()] = {
                        ...(this.runtimeState.widgetStatePatches[String(targetKey).toLowerCase()] || {}),
                        ...patch
                    };
                }
            }

            if (ctx) {
                this.updateDynamicFormState(ctx);
            }

            if (resp.output !== undefined && resp.output !== null) {
                this.runtimeState.actionOutput = {
                    title: form?.codeBehind?.pluginName || "Code-Behind Output",
                    payload: resp.output
                };
                this.renderActionResultDrawer();
            }

            if (resp.error) {
                this.setRuntimeStatus("error", String(resp.error));
            } else if (resp.message) {
                const lvlRaw = String(resp.messageLevel || "ok").toLowerCase();
                const lvl = lvlRaw === "error" ? "error" : ((lvlRaw === "warn" || lvlRaw === "warning") ? "warn" : "ok");
                this.setRuntimeStatus(lvl, String(resp.message));
            }

            if (resp.focusTarget) {
                const tgtKey = String(resp.focusTarget);
                const esc = CSS.escape(tgtKey);
                const focusHost = card?.querySelector(`[data-widget-id="${esc}"], [data-field-name="${esc}"]`);
                const focusEl = focusHost?.querySelector("input, select, textarea, button") || focusHost;
                if (focusEl && typeof focusEl.focus === "function") {
                    focusEl.focus();
                }
            }
        } finally {
            this._applyingCodeBehindPatch = false;
        }

        if (resp.setViewParams && typeof resp.setViewParams === "object" && Object.keys(resp.setViewParams).length > 0) {
            this.runtimeState.viewParams = {
                ...this.runtimeState.viewParams,
                ...resp.setViewParams
            };
            const bar = document.getElementById("form-view-params-bar");
            if (bar) {
                bar.querySelectorAll("[data-param-name]").forEach(el => {
                    const pn = el.getAttribute("data-param-name");
                    if (pn && this.runtimeState.viewParams[pn] !== undefined) {
                        el.value = String(this.runtimeState.viewParams[pn]);
                    }
                });
            }
            if (form) {
                await this.loadBoundDatasourceRecords(form);
                this.refreshRuntimeRecordsAndCard();
            }
        }

        if (Array.isArray(resp.commands)) {
            for (const cmd of resp.commands) {
                await this.executeCodeBehindCommand(cmd);
            }
        }
    }

    async executeCodeBehindCommand(cmd) {
        if (!cmd || !cmd.type) return;
        const type = String(cmd.type).trim().toUpperCase();
        const args = cmd.args && typeof cmd.args === "object" ? cmd.args : {};
        switch (type) {
            case "REFRESH":
            case "RELOAD":
                await this.handleFormAction("REFRESH");
                break;
            case "NEW":
            case "NEW_RECORD":
                await this.handleFormAction("NEW");
                break;
            case "SAVE":
            case "SUBMIT":
                await this.handleFormAction("SUBMIT");
                break;
            case "DELETE":
                await this.handleFormAction("DELETE");
                break;
            case "NEXT":
            case "NEXT_RECORD":
                this.navigateRecord(this.runtimeState.recordIndex + 1);
                break;
            case "PREV":
            case "PREVIOUS":
            case "PREV_RECORD":
                this.navigateRecord(this.runtimeState.recordIndex - 1);
                break;
            case "FIRST":
            case "FIRST_RECORD":
                this.navigateRecord(0);
                break;
            case "LAST":
            case "LAST_RECORD":
                this.navigateRecord(this.runtimeState.rows.length - 1);
                break;
            case "PRINT":
                window.print();
                break;
            case "OPEN_FORM":
                if (args.formId) {
                    const target = (this.deps.getCellInfo()?.forms || [])
                        .find(f => String(f.id).toLowerCase() === String(args.formId).toLowerCase());
                    if (target) {
                        if (args.filter && this.deps.openFormWithFilter) {
                            await this.deps.openFormWithFilter(target, String(args.filter));
                        } else {
                            await this.deps.openFormView(target, args.viewParams ? { viewParams: args.viewParams } : {});
                        }
                    }
                }
                break;
            case "OPEN_URI":
                if (args.uri && this.deps.navigateToUri) {
                    await this.deps.navigateToUri(String(args.uri));
                }
                break;
            case "APPLY_FILTER":
                await this.applyExternalGlobalFilter(args.filter || "");
                break;
            case "CLEAR_FILTERS":
                await this.clearRuntimeQuery();
                break;
            default:
                break;
        }
    }

    clearFieldErrorDom(scopeEl, fieldName) {
        scopeEl.querySelectorAll(`[data-error-field]`).forEach(errEl => {
            if (errEl.getAttribute("data-error-field") === fieldName) {
                errEl.textContent = "";
                errEl.classList.add("hidden");
                const cellEl = errEl.closest(".form-grid-cell");
                cellEl?.classList.remove("is-invalid");
                cellEl?.querySelectorAll(".is-invalid").forEach(ctrl => ctrl.classList.remove("is-invalid"));
            }
        });
    }

    buildRuntimeQueryBar(form) {
        const allowFilter = form.allowFilter !== false;
        const allowSort = form.allowSort !== false;
        const columns = this.getRuntimeColumns(form);

        const bar = document.createElement("div");
        bar.id = "form-runtime-query-bar";
        bar.className = "form-runtime-query-bar";

        const topRow = document.createElement("div");
        topRow.className = "form-runtime-query-row";

        const left = document.createElement("div");
        left.className = "form-runtime-query-left";

        if (allowFilter) {
            const searchWrap = document.createElement("div");
            searchWrap.className = "grid-search-wrap";

            const globalInput = document.createElement("input");
            globalInput.id = "form-filter-global";
            globalInput.type = "text";
            globalInput.className = "grid-search-input";
            globalInput.setAttribute("aria-label", "Filter all columns");
            globalInput.placeholder = "Filter all columns…";
            globalInput.value = this.runtimeState.globalFilter;
            globalInput.addEventListener("input", () => {
                this.runtimeState.globalFilter = globalInput.value;
                this.runtimeState.recordIndex = 0;
                void this.applyQueryChange();
            });

            const globalClear = document.createElement("button");
            globalClear.id = "form-filter-global-clear";
            globalClear.type = "button";
            globalClear.className = "grid-search-clear";
            globalClear.title = "Clear global filter";
            globalClear.textContent = "×";
            setElementClass(globalClear, "hidden", this.runtimeState.globalFilter === "");
            globalClear.addEventListener("click", () => {
                this.runtimeState.globalFilter = "";
                globalInput.value = "";
                this.runtimeState.recordIndex = 0;
                void this.applyQueryChange();
            });

            searchWrap.appendChild(globalInput);
            searchWrap.appendChild(globalClear);
            left.appendChild(searchWrap);

            const colToggleBtn = document.createElement("button");
            colToggleBtn.id = "form-toggle-filters-btn";
            colToggleBtn.type = "button";
            colToggleBtn.className = "btn-mini";
            colToggleBtn.title = "Toggle per-column filter expressions";
            colToggleBtn.textContent = "Filters";
            setElementClass(colToggleBtn, "active", this.runtimeState.showColFilters);
            colToggleBtn.addEventListener("click", () => {
                this.runtimeState.showColFilters = !this.runtimeState.showColFilters;
                this.updateRuntimeQueryBarState();
            });
            left.appendChild(colToggleBtn);
        }

        if (allowSort) {
            const sortSelect = document.createElement("select");
            sortSelect.id = "form-sort-select";
            sortSelect.className = "form-sort-select";
            sortSelect.setAttribute("aria-label", "Sort by column");
            const placeholderOpt = document.createElement("option");
            placeholderOpt.value = "";
            placeholderOpt.textContent = "Sort by column…";
            sortSelect.appendChild(placeholderOpt);
            for (const col of columns) {
                const opt = document.createElement("option");
                opt.value = col.name;
                opt.textContent = col.name;
                sortSelect.appendChild(opt);
            }
            sortSelect.addEventListener("change", () => {
                const chosen = sortSelect.value;
                sortSelect.value = "";
                if (!chosen) return;
                this.toggleRuntimeSortColumn(chosen);
            });
            left.appendChild(sortSelect);

            const chipsWrap = document.createElement("div");
            chipsWrap.id = "form-sort-chips";
            chipsWrap.className = "form-sort-chips";
            left.appendChild(chipsWrap);
        }

        const clearBtn = document.createElement("button");
        clearBtn.id = "form-clear-filters-btn";
        clearBtn.type = "button";
        clearBtn.className = "btn-mini";
        clearBtn.title = "Clear active filters and sorting";
        clearBtn.textContent = "Clear";
        clearBtn.addEventListener("click", () => void this.clearRuntimeQuery());
        left.appendChild(clearBtn);

        const right = document.createElement("div");
        right.className = "form-runtime-query-right";
        const stats = document.createElement("span");
        stats.id = "form-query-stats";
        stats.className = "grid-stats";
        right.appendChild(stats);

        topRow.appendChild(left);
        topRow.appendChild(right);
        bar.appendChild(topRow);

        if (allowFilter) {
            const colPanel = document.createElement("div");
            colPanel.id = "form-col-filters-panel";
            colPanel.className = "form-col-filters-panel";
            setElementClass(colPanel, "hidden", !this.runtimeState.showColFilters);

            for (const col of columns) {
                const item = document.createElement("label");
                item.className = "form-col-filter-item";
                const lbl = document.createElement("span");
                lbl.textContent = col.name;
                const input = document.createElement("input");
                input.type = "text";
                input.dataset.formColFilter = col.name;
                input.placeholder = "Filter… (= != < > .. !term)";
                input.value = this.runtimeState.colFilters[col.name] || "";
                input.addEventListener("input", () => {
                    if (input.value.trim() === "") {
                        delete this.runtimeState.colFilters[col.name];
                    } else {
                        this.runtimeState.colFilters[col.name] = input.value;
                    }
                    this.runtimeState.recordIndex = 0;
                    void this.applyQueryChange();
                });
                item.appendChild(lbl);
                item.appendChild(input);
                colPanel.appendChild(item);
            }
            bar.appendChild(colPanel);
        }

        setTimeout(() => this.updateRuntimeQueryBarState(), 0);
        return bar;
    }

    toggleRuntimeSortColumn(colName) {
        const specs = this.runtimeState.sortSpecs;
        const idx = specs.findIndex(s => s.col === colName);
        if (idx === -1) {
            specs.push({ col: colName, dir: "asc" });
        } else if (specs[idx].dir === "asc") {
            specs[idx].dir = "desc";
        } else {
            specs.splice(idx, 1);
        }
        this.runtimeState.recordIndex = 0;
        void this.applyQueryChange();
    }

    async clearRuntimeQuery() {
        this.runtimeState.globalFilter = "";
        this.runtimeState.colFilters = {};
        this.runtimeState.sortSpecs = [];
        this.runtimeState.recordIndex = 0;
        const globalInput = /** @type {HTMLInputElement | null} */ (document.getElementById("form-filter-global"));
        if (globalInput) globalInput.value = "";
        document.querySelectorAll("#form-col-filters-panel input").forEach(inp => {
            if ("value" in inp) inp.value = "";
        });
        await this.applyQueryChange();
    }

    async applyQueryChange() {
        const form = this.runtimeState.form;
        if (!form) return;
        if (this.runtimeState.pageInfo?.hasMore) {
            await this.loadBoundDatasourceRecords(form);
        } else {
            this.applyRuntimeFiltersAndSort();
        }
        this.refreshRuntimeRecordsAndCard();
    }

    updateRuntimeQueryBarState() {
        const rs = this.runtimeState;
        setElementClass(document.getElementById("form-filter-global-clear"), "hidden", rs.globalFilter === "");
        setElementClass(document.getElementById("form-clear-filters-btn"), "hidden", !this.hasActiveRuntimeQuery());
        setElementClass(document.getElementById("form-toggle-filters-btn"), "active", rs.showColFilters);
        setElementClass(document.getElementById("form-col-filters-panel"), "hidden", !rs.showColFilters);

        const chipsWrap = document.getElementById("form-sort-chips");
        if (chipsWrap) {
            chipsWrap.innerHTML = "";
            rs.sortSpecs.forEach((spec, idx) => {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "form-sort-chip";
                chip.dataset.sortCol = spec.col;
                chip.title = "Click to toggle ascending / descending / clear";
                const prefix = rs.sortSpecs.length > 1 ? `${idx + 1}. ` : "";
                chip.textContent = `${prefix}${spec.col} ${spec.dir === "asc" ? "▲" : "▼"}`;
                chip.addEventListener("click", () => this.toggleRuntimeSortColumn(spec.col));
                chipsWrap.appendChild(chip);
            });
        }

        const statsEl = document.getElementById("form-query-stats");
        if (statsEl) {
            const shown = rs.rows.length;
            const totalLoaded = rs.allRows.length;
            const totalServer = rs.pageInfo?.totalCount;
            if (totalServer != null && totalServer > totalLoaded) {
                statsEl.textContent = `${shown} matching (${totalLoaded} of ${totalServer} loaded)`;
            } else if (shown !== totalLoaded) {
                statsEl.textContent = `${shown} of ${totalLoaded} matching`;
            } else {
                statsEl.textContent = `${totalLoaded} record${totalLoaded === 1 ? "" : "s"}`;
            }
        }
    }

    formatRecordSelectorLabel(form, row, index, pkCol) {
        const tmpl = form.properties?.recordLabelTemplate;
        if (tmpl) {
            const text = interpolateFormTemplate(tmpl, { values: row }).trim();
            if (text) return `#${index + 1}: ${text}`;
        }
        const pkVal = pkCol ? row[pkCol] : index + 1;
        const cols = this.getRuntimeColumns(form);
        const textCol = cols.find(c =>
            c.name !== pkCol
            && ["STRING", "TEXT"].includes(String(c.datasheetType || "").toUpperCase())
            && row[c.name] != null
            && String(row[c.name]).trim() !== ""
        );
        const extra = textCol ? ` — ${String(row[textCol.name]).slice(0, 32)}` : "";
        return `#${index + 1}: ${pkVal ?? "(blank)"}${extra}`;
    }

    buildBoundRecordToolbar(form) {
        const bar = document.createElement("div");
        bar.className = "form-runtime-toolbar";

        const navGroup = document.createElement("div");
        navGroup.className = "form-runtime-nav-group";

        const rows = this.runtimeState.rows;
        const idx = this.runtimeState.recordIndex;
        const isNew = this.runtimeState.isNewRecord;

        const firstBtn = document.createElement("button");
        firstBtn.type = "button";
        firstBtn.className = "btn-mini";
        firstBtn.textContent = "⏮";
        firstBtn.title = "First record";
        firstBtn.disabled = isNew || idx <= 0;
        firstBtn.addEventListener("click", () => this.navigateRecord(0));

        const prevBtn = document.createElement("button");
        prevBtn.type = "button";
        prevBtn.className = "btn-mini";
        prevBtn.textContent = "◀ Prev";
        prevBtn.disabled = isNew || idx <= 0;
        prevBtn.addEventListener("click", () => this.navigateRecord(this.runtimeState.recordIndex - 1));

        const indicator = document.createElement("span");
        indicator.className = "form-hint";
        indicator.textContent = isNew
            ? `New Record (${rows.length} existing)`
            : (rows.length === 0 ? "0 matching records" : `Record ${idx + 1} of ${rows.length}`);

        const nextBtn = document.createElement("button");
        nextBtn.type = "button";
        nextBtn.className = "btn-mini";
        nextBtn.textContent = "Next ▶";
        nextBtn.disabled = isNew || idx >= rows.length - 1;
        nextBtn.addEventListener("click", () => this.navigateRecord(this.runtimeState.recordIndex + 1));

        const lastBtn = document.createElement("button");
        lastBtn.type = "button";
        lastBtn.className = "btn-mini";
        lastBtn.textContent = "⏭";
        lastBtn.title = "Last record";
        lastBtn.disabled = isNew || idx >= rows.length - 1;
        lastBtn.addEventListener("click", () => this.navigateRecord(rows.length - 1));

        navGroup.appendChild(firstBtn);
        navGroup.appendChild(prevBtn);
        navGroup.appendChild(indicator);
        navGroup.appendChild(nextBtn);
        navGroup.appendChild(lastBtn);

        if (rows.length > 0) {
            const pkCol = this.runtimeState.schema?.primaryKeyColumns?.[0] || Object.keys(rows[0])[0];
            const select = document.createElement("select");
            select.setAttribute("aria-label", "Select record");
            rows.forEach((r, i) => {
                const opt = document.createElement("option");
                opt.value = String(i);
                opt.textContent = this.formatRecordSelectorLabel(form, r, i, pkCol);
                if (!isNew && i === idx) opt.selected = true;
                select.appendChild(opt);
            });
            select.addEventListener("change", () => {
                const nextIdx = Number(select.value);
                if (!Number.isNaN(nextIdx) && rows[nextIdx]) {
                    if (!this.confirmDiscardDirtyIfNeeded()) {
                        select.value = isNew ? "" : String(idx);
                        return;
                    }
                    this.setRuntimeRecord(form, nextIdx, { isNew: false });
                    this.refreshRuntimeRecordsAndCard();
                    if (this.hasActiveCodeBehind(form)) {
                        void this.dispatchCodeBehindEvent("RECORD_CURRENT");
                    }
                }
            });
            navGroup.appendChild(select);
        }

        const listToggleBtn = document.createElement("button");
        listToggleBtn.id = "form-toggle-list-btn";
        listToggleBtn.type = "button";
        listToggleBtn.className = "btn-mini";
        listToggleBtn.textContent = "List";
        listToggleBtn.title = "Toggle record list split view";
        setElementClass(listToggleBtn, "active", this.runtimeState.showRecordList);
        listToggleBtn.addEventListener("click", () => {
            this.runtimeState.showRecordList = !this.runtimeState.showRecordList;
            setElementClass(listToggleBtn, "active", this.runtimeState.showRecordList);
            this.renderRecordListPaneIfVisible(form);
        });
        navGroup.appendChild(listToggleBtn);

        if (this.runtimeState.pageInfo?.hasMore && this.runtimeState.pageInfo?.nextCursor) {
            const moreBtn = document.createElement("button");
            moreBtn.id = "form-load-more-btn";
            moreBtn.type = "button";
            moreBtn.className = "btn-mini";
            moreBtn.textContent = "Load More";
            moreBtn.addEventListener("click", () => {
                void (async () => {
                    await this.loadBoundDatasourceRecords(form, { append: true });
                    this.refreshRuntimeRecordsAndCard();
                })();
            });
            navGroup.appendChild(moreBtn);
        }

        const dirtyPill = document.createElement("span");
        dirtyPill.id = "form-dirty-pill";
        dirtyPill.className = `form-dirty-pill${this.runtimeState.isDirty ? "" : " hidden"}`;
        dirtyPill.textContent = "Unsaved changes";
        navGroup.appendChild(dirtyPill);

        const actionsGroup = document.createElement("div");
        actionsGroup.className = "form-runtime-nav-group";

        const isWritable = !form.readOnly && this.isBoundSchemaWritable();

        const newBtn = document.createElement("button");
        newBtn.type = "button";
        newBtn.className = "btn-mini";
        newBtn.textContent = "+ New Record";
        newBtn.disabled = !isWritable;
        newBtn.addEventListener("click", () => void this.handleFormAction("NEW"));

        const dupBtn = document.createElement("button");
        dupBtn.id = "form-duplicate-record-btn";
        dupBtn.type = "button";
        dupBtn.className = "btn-mini";
        dupBtn.textContent = "Duplicate";
        dupBtn.title = "Clone current record into a new record";
        dupBtn.disabled = !isWritable || isNew || rows.length === 0;
        dupBtn.addEventListener("click", () => void this.handleFormAction("DUPLICATE"));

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
        actionsGroup.appendChild(dupBtn);
        actionsGroup.appendChild(resetBtn);
        actionsGroup.appendChild(delBtn);
        actionsGroup.appendChild(saveBtn);

        bar.appendChild(navGroup);
        bar.appendChild(actionsGroup);
        return bar;
    }

    isBoundSchemaWritable() {
        const form = this.runtimeState.form;
        if (form?.readOnly) return false;
        const schema = this.runtimeState.schema;
        if (!schema) return true;
        if (Array.isArray(schema.columns) && schema.columns.some(c => c.editable)) {
            return true;
        }
        if (Array.isArray(form?.writeTargets) && form.writeTargets.some(t => t && t.enabled !== false && (t.allowInsert || t.allowUpdate || t.allowDelete))) {
            return true;
        }
        return this.hasActiveCodeBehind(form);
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

        if (!Array.isArray(ctx.widgetBindings)) {
            ctx.widgetBindings = [];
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
                    cellEl.dataset.widgetCell = "true";
                    cellEl.appendChild(this.renderWidgetControl(cell.widget, ctx, cellEl));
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

        this.updateDynamicFormState(ctx);
        return gridEl;
    }

    updateDynamicFormState(ctx) {
        if (!ctx || !Array.isArray(ctx.widgetBindings)) return;
        const exprCtx = {
            values: ctx.values || {},
            subforms: ctx.subformData || this.runtimeState.subformData || {},
            isNewRecord: Boolean(ctx.isNewRecord),
            recordIndex: Number(ctx.recordIndex ?? 0),
            recordCount: Number(ctx.recordCount ?? 0)
        };

        for (const binding of ctx.widgetBindings) {
            const { widget, cellEl, wrapEl, controlEls, labelEl, displayEl, progressFill, progressText } = binding;
            const props = widget.properties || {};
            const patches = this.runtimeState.widgetStatePatches || {};
            const patch = (widget.widgetId && patches[String(widget.widgetId).toLowerCase()])
                || (widget.fieldName && patches[String(widget.fieldName).toLowerCase()])
                || null;

            // 1. Visibility
            const baseVisible = patch?.visible !== undefined && patch?.visible !== null
                ? Boolean(patch.visible)
                : widget.visible !== false;
            const condVisible = props.visibleWhen ? evaluateFormCondition(props.visibleWhen, exprCtx) : true;
            const effectiveVisible = baseVisible && condVisible;
            if (cellEl) {
                cellEl.classList.toggle("is-conditionally-hidden", !effectiveVisible);
            }
            if (wrapEl) {
                wrapEl.style.display = effectiveVisible ? "" : "none";
            }

            // 2. Conditional Read-Only
            const condReadOnly = props.readOnlyWhen ? evaluateFormCondition(props.readOnlyWhen, exprCtx) : false;
            const effectiveReadOnly = Boolean(
                ctx.readOnly
                || (patch?.readOnly !== undefined && patch?.readOnly !== null ? patch.readOnly : widget.readOnly)
                || condReadOnly
            );
            const effectiveDisabled = Boolean(
                patch?.disabled !== undefined && patch?.disabled !== null ? patch.disabled : widget.disabled
            );
            for (const ctrl of controlEls || []) {
                if (!ctrl) continue;
                const tag = ctrl.tagName;
                if (tag === "SELECT" || ctrl.type === "checkbox" || ctrl.type === "radio" || ctrl.type === "range") {
                    ctrl.disabled = effectiveDisabled || effectiveReadOnly;
                } else if (tag === "BUTTON" && ctrl.classList.contains("form-rating-star")) {
                    ctrl.disabled = effectiveDisabled || effectiveReadOnly;
                } else if ("readOnly" in ctrl) {
                    ctrl.readOnly = effectiveReadOnly || ctrl.classList.contains("is-multiline");
                    ctrl.disabled = effectiveDisabled;
                }
                if (patch?.placeholder != null && "placeholder" in ctrl) {
                    ctrl.placeholder = String(patch.placeholder);
                }
            }

            // 3. Conditional Required & Dynamic Patch Metadata
            const condRequired = props.requiredWhen ? evaluateFormCondition(props.requiredWhen, exprCtx) : false;
            const effectiveRequired = Boolean(
                (patch?.required !== undefined && patch?.required !== null ? patch.required : widget.required)
                || condRequired
            );
            for (const ctrl of controlEls || []) {
                if (ctrl && "required" in ctrl) {
                    ctrl.required = effectiveRequired;
                }
            }
            if (labelEl && patch?.label != null) {
                const textNode = Array.from(labelEl.childNodes).find(n => n.nodeType === Node.TEXT_NODE);
                if (textNode) textNode.textContent = String(patch.label);
                else labelEl.textContent = String(patch.label);
            }
            if (wrapEl && patch?.tooltip != null) {
                wrapEl.title = String(patch.tooltip);
            }
            if (wrapEl && patch?.style && typeof patch.style === "object") {
                for (const [sk, sv] of Object.entries(patch.style)) {
                    wrapEl.style[sk] = sv;
                }
            }
            if (patch?.options && Array.isArray(patch.options)) {
                const sel = (controlEls || []).find(el => el && el.tagName === "SELECT");
                if (sel) {
                    const currentVal = widget.fieldName ? exprCtx.values[widget.fieldName] : null;
                    sel.innerHTML = "";
                    const blank = document.createElement("option");
                    blank.value = "";
                    blank.textContent = widget.placeholder || "— Select —";
                    sel.appendChild(blank);
                    for (const o of patch.options) {
                        const opt = document.createElement("option");
                        opt.value = o.value == null ? "" : String(o.value);
                        opt.textContent = o.label || opt.value;
                        if (currentVal != null && String(currentVal) === opt.value) opt.selected = true;
                        sel.appendChild(opt);
                    }
                }
            }
            if (labelEl) {
                let star = labelEl.querySelector(".view-param-req-star");
                if (effectiveRequired && !star) {
                    star = document.createElement("span");
                    star.className = "view-param-req-star";
                    star.textContent = "*";
                    labelEl.appendChild(star);
                } else if (!effectiveRequired && star) {
                    star.remove();
                }
            }

            // 4. Reactive Widget Display Values
            const type = String(widget.type || "").toUpperCase();
            if (type === "COMPUTED" && displayEl) {
                let val = props.formula
                    ? evaluateFormExpression(props.formula, exprCtx)
                    : { ok: true, value: widget.fieldName ? exprCtx.values[widget.fieldName] : widget.defaultValue };
                if (!val.ok) {
                    displayEl.textContent = `#ERR: ${val.error || "Formula error"}`;
                    displayEl.classList.add("is-formula-error");
                } else {
                    displayEl.classList.remove("is-formula-error");
                    displayEl.textContent = formatDisplayValue(val.value, props);
                }
            } else if (type === "PROGRESS" && progressFill) {
                const minVal = props.min != null ? Number(props.min) : 0;
                const maxVal = props.max != null ? Number(props.max) : 100;
                let rawVal;
                if (props.formula) {
                    const res = evaluateFormExpression(props.formula, exprCtx);
                    rawVal = res.ok ? Number(res.value ?? 0) : 0;
                } else if (widget.fieldName) {
                    rawVal = Number(exprCtx.values[widget.fieldName] ?? 0);
                } else {
                    rawVal = Number(widget.defaultValue ?? 0);
                }
                const span = maxVal - minVal;
                const pct = Number.isFinite(rawVal) && span > 0
                    ? Math.max(0, Math.min(100, ((rawVal - minVal) / span) * 100))
                    : 0;
                progressFill.style.width = `${pct.toFixed(1)}%`;
                if (progressText) {
                    progressText.textContent = props.format
                        ? formatDisplayValue(rawVal, props)
                        : `${Math.round(pct)}%`;
                }
            } else if (type === "BADGE" && displayEl) {
                const rawVal = props.template
                    ? interpolateFormTemplate(props.template, exprCtx)
                    : (props.formula
                        ? evaluateFormExpression(props.formula, exprCtx).value
                        : (widget.fieldName ? exprCtx.values[widget.fieldName] : widget.defaultValue));
                const text = rawVal == null || String(rawVal).trim() === "" ? (props.emptyText ?? "—") : String(rawVal);
                displayEl.textContent = text;
                const variant = getBadgeColorVariant(text, props.colorMap);
                displayEl.className = `form-widget-badge is-${variant}`;
            } else if (type === "LABEL" && displayEl) {
                const raw = widget.fieldName && exprCtx.values[widget.fieldName] != null
                    ? String(exprCtx.values[widget.fieldName])
                    : (props.text ?? widget.label ?? "");
                displayEl.textContent = interpolateFormTemplate(raw, exprCtx);
            } else if (type === "IMAGE" && displayEl) {
                const srcRaw = widget.fieldName && exprCtx.values[widget.fieldName]
                    ? String(exprCtx.values[widget.fieldName])
                    : (props.src || "");
                const resolvedSrc = interpolateFormTemplate(srcRaw, exprCtx);
                if (displayEl.getAttribute("src") !== resolvedSrc) {
                    displayEl.setAttribute("src", resolvedSrc);
                }
            }
        }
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
    renderWidgetControl(widget, ctx, cellEl = null) {
        const wrap = document.createElement("div");
        wrap.className = "form-widget-wrap";
        if (widget.widgetId) wrap.dataset.widgetId = widget.widgetId;
        if (widget.fieldName) wrap.dataset.fieldName = widget.fieldName;
        if (widget.visible === false) {
            wrap.style.display = "none";
        }
        if (widget.tooltip) {
            wrap.title = widget.tooltip;
        }
        if (widget.alignment) {
            const hMap = { LEFT: "flex-start", CENTER: "center", RIGHT: "flex-end", STRETCH: "stretch" };
            const vMap = { TOP: "flex-start", MIDDLE: "center", BOTTOM: "flex-end", STRETCH: "stretch" };
            wrap.style.alignItems = hMap[widget.alignment.horizontal] || "stretch";
            wrap.style.justifyContent = vMap[widget.alignment.vertical] || "center";
        }

        const type = String(widget.type || "TEXT_INPUT").toUpperCase();
        const field = widget.fieldName;
        const currentVal = field ? ctx.values[field] : widget.defaultValue;
        const isReadOnly = Boolean(ctx.readOnly || widget.readOnly);
        const isDisabled = Boolean(widget.disabled);
        const widgetProps = widget.properties || {};
        const binding = { widget, cellEl, wrapEl: wrap, controlEls: [], labelEl: null, displayEl: null, progressFill: null, progressText: null };
        ctx.widgetBindings?.push(binding);

        if (type === "LABEL") {
            const lbl = document.createElement("div");
            const styleVariant = String(widgetProps.style || "").toLowerCase();
            lbl.className = styleVariant
                ? `form-widget-static-label form-widget-heading-${styleVariant}`
                : "form-widget-static-label";
            lbl.textContent = widgetProps.text ?? widget.label ?? "";
            binding.displayEl = lbl;
            wrap.appendChild(lbl);
            return wrap;
        }
        if (type === "DIVIDER") {
            if (widget.label) {
                const divRow = document.createElement("div");
                divRow.className = "form-widget-divider-labeled";
                divRow.innerHTML = `<span>${escapeHtmlLocal(widget.label)}</span>`;
                wrap.appendChild(divRow);
            } else {
                const hr = document.createElement("hr");
                hr.className = "form-widget-divider";
                wrap.appendChild(hr);
            }
            return wrap;
        }
        if (type === "IMAGE") {
            if (widget.label && !widgetProps.hideLabel) {
                const l = this.makeWidgetLabel(widget);
                binding.labelEl = l;
                wrap.appendChild(l);
            }
            const img = document.createElement("img");
            img.className = "form-widget-image";
            img.src = (field && currentVal ? String(currentVal) : widgetProps.src) || "";
            img.alt = widgetProps.alt || widget.label || "Image";
            if (widgetProps.maxHeight) img.style.maxHeight = `${Number(widgetProps.maxHeight)}px`;
            binding.displayEl = img;
            wrap.appendChild(img);
            return wrap;
        }
        if (type === "BUTTON") {
            const btn = document.createElement("button");
            btn.type = "button";
            const variant = widgetProps["variant"];
            btn.className = variant === "danger"
                ? "btn btn-danger"
                : (variant === "secondary" ? "btn btn-secondary" : "btn btn-primary");
            btn.textContent = widget.label || widgetProps.text || "Action";
            btn.disabled = isDisabled;
            btn.addEventListener("click", () => {
                ctx.onAction({ action: widgetProps.action || "SUBMIT", widget });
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
            input.checked = currentVal === true || String(currentVal).toLowerCase() === "true" || currentVal === 1 || currentVal === "1";
            input.disabled = isDisabled || isReadOnly;
            input.addEventListener("change", () => {
                if (field) {
                    ctx.onFieldChange(field, input.checked);
                    ctx.onFieldCommit?.(field, input.checked, widget);
                }
            });
            binding.controlEls.push(input);
            const span = document.createElement("span");
            span.textContent = widget.label || field || "";
            row.appendChild(input);
            row.appendChild(span);
            wrap.appendChild(row);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if ((widget.label || field) && !widgetProps.hideLabel) {
            const lblEl = this.makeWidgetLabel(widget);
            binding.labelEl = lblEl;
            wrap.appendChild(lblEl);
        }

        if (type === "COMPUTED") {
            const box = document.createElement("div");
            box.className = "form-widget-computed";
            if (field) box.dataset.computedField = field;
            binding.displayEl = box;
            wrap.appendChild(box);
            return wrap;
        }

        if (type === "BADGE") {
            const pill = document.createElement("span");
            pill.className = "form-widget-badge is-muted";
            binding.displayEl = pill;
            wrap.appendChild(pill);
            return wrap;
        }

        if (type === "PROGRESS") {
            const progWrap = document.createElement("div");
            progWrap.className = "form-widget-progress-wrap";
            const track = document.createElement("div");
            track.className = "form-widget-progress-track";
            const fill = document.createElement("div");
            fill.className = "form-widget-progress-fill";
            track.appendChild(fill);
            const txt = document.createElement("span");
            txt.className = "form-widget-progress-text";
            progWrap.appendChild(track);
            progWrap.appendChild(txt);
            binding.progressFill = fill;
            binding.progressText = txt;
            wrap.appendChild(progWrap);
            return wrap;
        }

        if (type === "SLIDER") {
            const minVal = widget.validation?.min ?? widgetProps.min ?? 0;
            const maxVal = widget.validation?.max ?? widgetProps.max ?? 100;
            const stepVal = widget.validation?.step ?? widgetProps.step ?? 1;
            const row = document.createElement("div");
            row.className = "form-widget-slider-row";
            const slider = document.createElement("input");
            slider.type = "range";
            slider.className = "form-widget-slider";
            slider.min = String(minVal);
            slider.max = String(maxVal);
            slider.step = String(stepVal);
            const numVal = currentVal != null && currentVal !== "" ? Number(currentVal) : Number(minVal);
            slider.value = String(Number.isFinite(numVal) ? numVal : minVal);
            slider.disabled = isDisabled || isReadOnly;
            const valBadge = document.createElement("span");
            valBadge.className = "form-widget-slider-val";
            valBadge.textContent = formatDisplayValue(slider.value, widgetProps);
            slider.addEventListener("input", () => {
                const n = Number(slider.value);
                valBadge.textContent = formatDisplayValue(n, widgetProps);
                if (field) ctx.onFieldChange(field, n);
            });
            slider.addEventListener("change", () => {
                const n = Number(slider.value);
                if (field) ctx.onFieldCommit?.(field, n, widget);
            });
            binding.controlEls.push(slider);
            row.appendChild(slider);
            row.appendChild(valBadge);
            wrap.appendChild(row);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "RATING") {
            const maxStars = Math.max(1, Math.min(10, Number(widgetProps.maxStars || 5)));
            let ratingVal = currentVal != null && currentVal !== "" ? Number(currentVal) : 0;
            const row = document.createElement("div");
            row.className = "form-widget-rating-row";
            row.setAttribute("role", "radiogroup");
            row.setAttribute("aria-label", widget.label || field || "Rating");
            const starBtns = [];
            const repaintStars = () => {
                starBtns.forEach((b, i) => {
                    const active = i + 1 <= ratingVal;
                    b.classList.toggle("is-active", active);
                    b.textContent = active ? "★" : "☆";
                });
            };
            for (let i = 1; i <= maxStars; i++) {
                const starBtn = document.createElement("button");
                starBtn.type = "button";
                starBtn.className = "form-rating-star";
                starBtn.dataset.ratingValue = String(i);
                starBtn.title = `${i} of ${maxStars}`;
                starBtn.disabled = isDisabled || isReadOnly;
                starBtn.addEventListener("click", () => {
                    ratingVal = ratingVal === i ? 0 : i;
                    repaintStars();
                    if (field) {
                        ctx.onFieldChange(field, ratingVal);
                        ctx.onFieldCommit?.(field, ratingVal, widget);
                    }
                });
                starBtns.push(starBtn);
                binding.controlEls.push(starBtn);
                row.appendChild(starBtn);
            }
            repaintStars();
            wrap.appendChild(row);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "TEXT_AREA") {
            const ta = document.createElement("textarea");
            ta.className = "form-widget-textarea";
            ta.rows = Number(widgetProps.rows || 3);
            ta.value = currentVal == null ? "" : String(currentVal);
            if (widget.placeholder) ta.placeholder = widget.placeholder;
            if (widget.validation?.maxLength != null) ta.maxLength = Number(widget.validation.maxLength);
            ta.readOnly = isReadOnly;
            ta.disabled = isDisabled;
            ta.required = Boolean(widget.required);
            ta.setAttribute("aria-label", widget.label || field || "Text area");
            ta.addEventListener("input", () => {
                if (field) ctx.onFieldChange(field, ta.value);
            });
            ta.addEventListener("change", () => {
                if (field) ctx.onFieldCommit?.(field, ta.value, widget);
            });
            binding.controlEls.push(ta);

            const colMeta = findColumnSchema(ctx.schema, field) || { name: field || widget.label || "Text", datasheetType: "TEXT" };
            const textWrap = this.attachFormTextPopupTrigger({
                inputEl: ta,
                widget,
                ctx,
                colMeta,
                isReadOnly,
                isDisabled,
                getCurrentValue: () => ta.value,
                applyValue: (nextVal) => {
                    ta.value = nextVal;
                    if (field) {
                        ctx.onFieldChange(field, nextVal);
                        ctx.onFieldCommit?.(field, nextVal, widget);
                    }
                }
            });
            const lkp = getEffectiveFieldLookup(widget, ctx);
            if (lkp) {
                this.attachLookupPickerToInput({
                    inputEl: ta,
                    hostRow: textWrap,
                    wrap,
                    widget,
                    ctx,
                    binding,
                    isReadOnly,
                    isDisabled
                });
            }
            wrap.appendChild(textWrap);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "JSON_EDITOR") {
            const jsonBar = document.createElement("div");
            jsonBar.className = "form-widget-json-bar";
            const statusSpan = document.createElement("span");
            statusSpan.className = "form-widget-json-status";
            const fmtBtn = document.createElement("button");
            fmtBtn.type = "button";
            fmtBtn.className = "btn-mini";
            fmtBtn.textContent = "Format";
            fmtBtn.disabled = isDisabled || isReadOnly;
            jsonBar.appendChild(statusSpan);
            jsonBar.appendChild(fmtBtn);

            const ta = document.createElement("textarea");
            ta.className = "form-widget-textarea is-json";
            ta.rows = Number(widgetProps.rows || 4);
            ta.value = currentVal == null
                ? ""
                : (typeof currentVal === "string" ? currentVal : JSON.stringify(currentVal, null, 2));
            ta.placeholder = widget.placeholder || "{}";
            ta.readOnly = isReadOnly;
            ta.disabled = isDisabled;
            ta.spellcheck = false;

            const updateJsonBadge = () => {
                const txt = ta.value.trim();
                if (!txt) {
                    statusSpan.textContent = "Empty";
                    statusSpan.className = "form-widget-json-status";
                    return;
                }
                try {
                    JSON.parse(txt);
                    statusSpan.textContent = "Valid JSON";
                    statusSpan.className = "form-widget-json-status is-ok";
                } catch {
                    statusSpan.textContent = "Invalid JSON";
                    statusSpan.className = "form-widget-json-status is-err";
                }
            };
            updateJsonBadge();

            fmtBtn.addEventListener("click", () => {
                const txt = ta.value.trim();
                if (!txt) return;
                try {
                    const parsed = JSON.parse(txt);
                    ta.value = JSON.stringify(parsed, null, 2);
                    updateJsonBadge();
                    if (field) ctx.onFieldChange(field, parsed);
                } catch {
                    updateJsonBadge();
                }
            });
            ta.addEventListener("input", () => {
                updateJsonBadge();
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
            binding.controlEls.push(ta);
            wrap.appendChild(jsonBar);
            wrap.appendChild(ta);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "LOOKUP" || ((type === "SELECT" || type === "RADIO_GROUP") && this.widgetUsesLookup(widget, ctx))) {
            this.renderLookupOrSelectControl(wrap, widget, ctx, binding, currentVal, isReadOnly, isDisabled, cellEl);
            return wrap;
        }

        if (type === "SELECT") {
            const sel = document.createElement("select");
            sel.className = "form-widget-select";
            sel.disabled = isDisabled || isReadOnly;
            sel.required = Boolean(widget.required);
            sel.setAttribute("aria-label", widget.label || field || "Select");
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
                if (field) {
                    const nv = sel.value === "" ? null : sel.value;
                    ctx.onFieldChange(field, nv);
                    ctx.onFieldCommit?.(field, nv, widget);
                }
            });
            binding.controlEls.push(sel);
            wrap.appendChild(sel);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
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
                    if (radio.checked && field) {
                        ctx.onFieldChange(field, optDef.value);
                        ctx.onFieldCommit?.(field, optDef.value, widget);
                    }
                });
                binding.controlEls.push(radio);
                const lbl = document.createElement("span");
                lbl.textContent = optDef.label || optDef.value;
                item.appendChild(radio);
                item.appendChild(lbl);
                group.appendChild(item);
            }
            wrap.appendChild(group);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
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
            input.addEventListener("change", () => {
                if (field) ctx.onFieldCommit?.(field, input.value, widget);
            });
            binding.controlEls.push(input);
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
                    if (field) {
                        ctx.onFieldChange(field, uuid);
                        ctx.onFieldCommit?.(field, uuid, widget);
                    }
                });
                row.appendChild(genBtn);
            }
            const lkp = getEffectiveFieldLookup(widget, ctx);
            if (lkp) {
                this.attachLookupPickerToInput({
                    inputEl: input,
                    hostRow: row,
                    wrap,
                    widget,
                    ctx,
                    binding,
                    isReadOnly,
                    isDisabled
                });
            }
            wrap.appendChild(row);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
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
                binding.controlEls.push(input);
                box.appendChild(input);
            }
            wrap.appendChild(box);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        const inputWrap = document.createElement("div");
        inputWrap.className = "form-widget-input-row";
        if (widgetProps.prefix) {
            const pre = document.createElement("span");
            pre.className = "form-widget-adornment";
            pre.textContent = String(widgetProps.prefix);
            inputWrap.appendChild(pre);
        }

        const isStringTextInput = type !== "NUMBER_INPUT" && type !== "DATE_PICKER" && type !== "DATETIME_PICKER" && type !== "FILE_INPUT";
        const colMeta = findColumnSchema(ctx.schema, field) || { name: field || widget.label || "String", datasheetType: "STRING" };
        const input = document.createElement("input");
        input.className = "form-widget-input";
        input.setAttribute("aria-label", widget.label || field || "Input");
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
            if (widgetProps.accept) input.accept = String(widgetProps.accept);
        } else {
            input.type = widgetProps.inputType || "text";
            if (widget.validation?.maxLength != null) input.maxLength = Number(widget.validation.maxLength);
        }

        const applyStringValToInput = (rawVal) => {
            const strVal = rawVal == null ? "" : String(rawVal);
            input.dataset.rawValue = strVal;
            if (isStringTextInput && isMultiLineText(strVal)) {
                input.classList.add("is-multiline");
                input.value = formatMultiLinePreview(strVal);
                input.readOnly = true;
                input.title = "Multi-line string — double-click, press F2, or click editor icon";
            } else {
                input.classList.remove("is-multiline");
                input.value = strVal;
                input.readOnly = Boolean(ctx.readOnly || widget.readOnly || (widgetProps.readOnlyWhen ? evaluateFormCondition(widgetProps.readOnlyWhen, {
                    values: ctx.values || {},
                    subforms: ctx.subformData || {},
                    isNewRecord: Boolean(ctx.isNewRecord),
                    recordIndex: Number(ctx.recordIndex ?? 0),
                    recordCount: Number(ctx.recordCount ?? 0)
                }) : false));
                input.title = "";
            }
        };

        if (type !== "FILE_INPUT") {
            if (type === "DATE_PICKER") {
                input.value = normalizeDateInputValue(currentVal, false);
            } else if (type === "DATETIME_PICKER") {
                input.value = normalizeDateInputValue(currentVal, true);
            } else if (isStringTextInput) {
                applyStringValToInput(currentVal);
            } else {
                input.value = currentVal == null ? "" : String(currentVal);
            }
        }
        if (widget.placeholder) input.placeholder = widget.placeholder;
        if (!input.classList.contains("is-multiline")) {
            input.readOnly = isReadOnly;
        }
        input.disabled = isDisabled;
        input.required = Boolean(widget.required);
        input.addEventListener("input", () => {
            if (!field) return;
            if (type === "NUMBER_INPUT") {
                ctx.onFieldChange(field, input.value === "" ? null : Number(input.value));
            } else if (type === "FILE_INPUT") {
                ctx.onFieldChange(field, input.files?.[0]?.name || null);
            } else if (!input.classList.contains("is-multiline")) {
                input.dataset.rawValue = input.value;
                ctx.onFieldChange(field, input.value);
            }
        });
        input.addEventListener("change", () => {
            if (!field) return;
            if (type === "NUMBER_INPUT") {
                ctx.onFieldCommit?.(field, input.value === "" ? null : Number(input.value), widget);
            } else if (type === "FILE_INPUT") {
                ctx.onFieldCommit?.(field, input.files?.[0]?.name || null, widget);
            } else if (!input.classList.contains("is-multiline")) {
                ctx.onFieldCommit?.(field, input.value, widget);
            }
        });
        binding.controlEls.push(input);
        inputWrap.appendChild(input);

        const effectiveLookup = getEffectiveFieldLookup(widget, ctx);
        const supportsTextPopup = isStringTextInput && (!effectiveLookup || Boolean(effectiveLookup.allowCustomValue));
        let hostRow = inputWrap;
        if (supportsTextPopup) {
            hostRow = this.attachFormTextPopupTrigger({
                inputEl: input,
                containerRow: inputWrap,
                widget,
                ctx,
                colMeta,
                isReadOnly,
                isDisabled,
                getCurrentValue: () => input.classList.contains("is-multiline")
                    ? (input.dataset.rawValue ?? "")
                    : input.value,
                applyValue: (nextVal) => {
                    applyStringValToInput(nextVal);
                    if (field) {
                        ctx.onFieldChange(field, nextVal);
                        ctx.onFieldCommit?.(field, nextVal, widget);
                    }
                }
            });
            input.addEventListener("dblclick", () => {
                if (input.classList.contains("is-multiline")) {
                    hostRow.querySelector(".form-text-edit-btn")?.click();
                }
            });
        }
        if (effectiveLookup) {
            this.attachLookupPickerToInput({
                inputEl: input,
                hostRow,
                wrap,
                widget,
                ctx,
                binding,
                isReadOnly,
                isDisabled
            });
        }

        if (widgetProps.suffix) {
            const suf = document.createElement("span");
            suf.className = "form-widget-adornment";
            suf.textContent = String(widgetProps.suffix);
            inputWrap.appendChild(suf);
        }

        if (widgetProps.prefix || widgetProps.suffix || supportsTextPopup || effectiveLookup) {
            wrap.appendChild(inputWrap);
        } else {
            wrap.appendChild(input);
        }
        this.appendInlineErrorEl(wrap, field, ctx, cellEl);
        return wrap;
    }

    attachFormTextPopupTrigger({ inputEl, containerRow = null, widget, ctx, colMeta, isReadOnly, isDisabled, getCurrentValue, applyValue }) {
        const row = containerRow || document.createElement("div");
        if (!row.classList.contains("form-widget-input-row")) {
            row.classList.add("form-text-control-wrap");
        }
        if (!inputEl.parentNode) {
            row.appendChild(inputEl);
        }
        const openPopup = () => {
            if (typeof this.deps.openTextCellModal !== "function") return;
            const liveReadOnly = Boolean(
                isDisabled
                || isReadOnly
                || ctx.readOnly
                || widget.readOnly
                || (!inputEl.classList.contains("is-multiline") && inputEl.readOnly)
                || inputEl.disabled
            );
            const curVal = getCurrentValue();
            const fieldTitle = widget?.label || widget?.fieldName || colMeta?.name || "Text";
            this.deps.openTextCellModal({
                col: colMeta || { name: fieldTitle, datasheetType: "STRING" },
                value: curVal,
                originalValue: widget?.fieldName && ctx.originalValues ? (ctx.originalValues[widget.fieldName] ?? "") : "",
                readOnly: liveReadOnly,
                input: inputEl,
                title: liveReadOnly
                    ? `${fieldTitle} (Form Field · Read-Only)`
                    : `${fieldTitle} (Form Field Text Editor)`,
                footerHint: liveReadOnly
                    ? "Read-only form field inspection (Find, Go to Line, Copy & Download available)."
                    : "Applies edited text back to the form field (Cmd/Ctrl+S to apply).",
                onApply: (nextVal) => applyValue(nextVal)
            });
        };

        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "cell-text-edit-btn form-text-edit-btn";
        btn.title = "Open full text editor (F2 / Alt+Enter)";
        btn.setAttribute("aria-label", `Open text editor for ${widget?.label || widget?.fieldName || "field"}`);
        btn.innerHTML = typeof this.deps.getTextPopupIconSvg === "function"
            ? this.deps.getTextPopupIconSvg()
            : "⤢";
        btn.addEventListener("click", (ev) => {
            ev.preventDefault();
            ev.stopPropagation();
            openPopup();
        });
        inputEl.addEventListener("keydown", (ev) => {
            if (ev.key === "F2" || (ev.altKey && ev.key === "Enter")) {
                ev.preventDefault();
                openPopup();
            }
        });
        row.appendChild(btn);
        return row;
    }

    attachLookupPickerToInput({ inputEl, hostRow, wrap, widget, ctx, binding, isReadOnly, isDisabled }) {
        const field = widget.fieldName;
        if (field) inputEl.dataset.lookupField = field;

        const pickerBtn = document.createElement("button");
        pickerBtn.type = "button";
        pickerBtn.className = "btn-mini form-lookup-picker-btn";
        pickerBtn.textContent = "▾";
        pickerBtn.title = "Choose from lookup (Alt+↓)";
        pickerBtn.setAttribute("aria-label", `Lookup options for ${widget.label || field || "field"}`);
        pickerBtn.disabled = Boolean(isReadOnly || isDisabled);

        const hintEl = document.createElement("div");
        hintEl.className = "form-lookup-display-hint hidden";

        const refreshLookupHint = (val, cachedOpts = null) => {
            if (!cachedOpts || !Array.isArray(cachedOpts) || val == null || val === "") {
                hintEl.textContent = "";
                hintEl.classList.add("hidden");
                return;
            }
            const match = cachedOpts.find(o => String(o.value ?? "") === String(val));
            if (match && match.label && String(match.label) !== String(match.value ?? "")) {
                hintEl.textContent = String(match.label);
                hintEl.classList.remove("hidden");
            } else {
                hintEl.textContent = "";
                hintEl.classList.add("hidden");
            }
        };

        let cachedOpts = [];
        binding.refreshLookupHint = (nextVal) => refreshLookupHint(nextVal, cachedOpts);

        const applyPickedOption = (opt) => {
            const raw = opt.value == null ? "" : String(opt.value);
            const colMeta = findColumnSchema(ctx.schema, field);
            const dt = String(colMeta?.datasheetType || "").toUpperCase();
            const isNum = String(widget.type || "").toUpperCase() === "NUMBER_INPUT" || dt === "INTEGER" || dt === "DECIMAL";
            const typedVal = raw === "" ? null : (isNum && !Number.isNaN(Number(raw)) ? Number(raw) : raw);
            inputEl.classList.remove("is-multiline");
            inputEl.dataset.rawValue = raw;
            inputEl.value = raw;
            refreshLookupHint(typedVal, cachedOpts.length > 0 ? cachedOpts : [opt]);
            if (field) {
                ctx.onFieldChange(field, typedVal);
                ctx.onFieldCommit?.(field, typedVal, widget);
            }
        };

        const openPicker = () => {
            if (pickerBtn.disabled || inputEl.disabled) return;
            void this.openFormLookupPopover({
                anchorEl: inputEl,
                widget,
                ctx,
                currentValue: inputEl.classList.contains("is-multiline") ? (inputEl.dataset.rawValue ?? "") : inputEl.value,
                onSelect: applyPickedOption
            });
        };

        pickerBtn.addEventListener("click", (ev) => {
            ev.preventDefault();
            ev.stopPropagation();
            openPicker();
        });
        inputEl.addEventListener("keydown", (ev) => {
            if (ev.altKey && ev.key === "ArrowDown") {
                ev.preventDefault();
                openPicker();
            }
        });
        inputEl.addEventListener("input", () => {
            refreshLookupHint(inputEl.value, cachedOpts);
        });

        hostRow.appendChild(pickerBtn);
        wrap.appendChild(hintEl);

        void (async () => {
            const opts = await this.resolveWidgetLookupOptions(widget, ctx);
            if (ctx.isStale && ctx.isStale()) return;
            cachedOpts = opts;
            const curVal = field ? ctx.values[field] : inputEl.value;
            refreshLookupHint(curVal, cachedOpts);
        })();
    }

    async openFormLookupPopover({ anchorEl, widget, ctx, currentValue, onSelect }) {
        if (typeof this._activeLookupPopoverCleanup === "function") {
            const sameAnchor = this._activeLookupPopoverAnchor === anchorEl;
            this._activeLookupPopoverCleanup();
            this._activeLookupPopoverCleanup = null;
            this._activeLookupPopoverAnchor = null;
            if (sameAnchor) return;
        }

        const popover = document.createElement("div");
        popover.className = "form-lookup-popover";
        popover.setAttribute("role", "listbox");

        const search = document.createElement("input");
        search.type = "text";
        search.className = "form-lookup-popover-search";
        search.placeholder = "Filter lookup options…";
        popover.appendChild(search);

        const listEl = document.createElement("div");
        listEl.className = "form-lookup-popover-list";
        popover.appendChild(listEl);

        document.body.appendChild(popover);

        const rect = anchorEl.getBoundingClientRect();
        popover.style.minWidth = `${Math.max(220, Math.round(rect.width))}px`;
        const top = Math.min(window.innerHeight - 260, rect.bottom + 4);
        const left = Math.max(8, Math.min(window.innerWidth - 340, rect.left));
        popover.style.top = `${top}px`;
        popover.style.left = `${left}px`;

        const cleanup = () => {
            popover.remove();
            document.removeEventListener("mousedown", onDocClick);
            document.removeEventListener("keydown", onEsc);
        };
        const onDocClick = (ev) => {
            if (!popover.contains(ev.target) && ev.target !== anchorEl) {
                cleanup();
                this._activeLookupPopoverCleanup = null;
                this._activeLookupPopoverAnchor = null;
            }
        };
        const onEsc = (ev) => {
            if (ev.key === "Escape") {
                cleanup();
                this._activeLookupPopoverCleanup = null;
                this._activeLookupPopoverAnchor = null;
                anchorEl.focus?.();
            }
        };
        document.addEventListener("mousedown", onDocClick);
        document.addEventListener("keydown", onEsc);
        this._activeLookupPopoverCleanup = cleanup;
        this._activeLookupPopoverAnchor = anchorEl;

        const renderOptions = (opts) => {
            listEl.innerHTML = "";
            if (!opts || opts.length === 0) {
                const empty = document.createElement("div");
                empty.className = "form-hint";
                empty.style.padding = "8px";
                empty.textContent = "No matching lookup options.";
                listEl.appendChild(empty);
                return;
            }
            for (const o of opts) {
                const item = document.createElement("button");
                item.type = "button";
                item.className = "form-lookup-popover-item";
                const vStr = o.value == null ? "" : String(o.value);
                const lStr = o.label || vStr;
                if (currentValue != null && String(currentValue) === vStr) {
                    item.classList.add("is-selected");
                }
                item.textContent = lStr !== vStr && vStr !== "" ? `${lStr} (${vStr})` : lStr;
                item.dataset.lookupValue = vStr;
                item.addEventListener("click", () => {
                    onSelect(o);
                    cleanup();
                    this._activeLookupPopoverCleanup = null;
                    this._activeLookupPopoverAnchor = null;
                });
                listEl.appendChild(item);
            }
        };

        let allOpts = await this.resolveWidgetLookupOptions(widget, ctx);
        renderOptions(allOpts);
        search.focus();

        search.addEventListener("input", () => {
            const q = search.value.trim().toLowerCase();
            if (!q) {
                renderOptions(allOpts);
                return;
            }
            const filtered = allOpts.filter(o => {
                const v = String(o.value ?? "").toLowerCase();
                const l = String(o.label ?? "").toLowerCase();
                return v.includes(q) || l.includes(q);
            });
            renderOptions(filtered);
        });
    }

    appendInlineErrorEl(wrap, field, ctx, cellEl) {
        if (!field) return;
        const errMsg = ctx.fieldErrors?.[field];
        const errEl = document.createElement("div");
        errEl.className = `form-field-error${errMsg ? "" : " hidden"}`;
        errEl.dataset.errorField = field;
        errEl.textContent = errMsg || "";
        wrap.appendChild(errEl);
        if (errMsg) {
            cellEl?.classList.add("is-invalid");
            wrap.querySelectorAll("input, select, textarea").forEach(el => el.classList.add("is-invalid"));
        }
    }

    widgetUsesLookup(widget, ctx) {
        if (!widget) return false;
        const explicit = widget.lookup;
        if (explicit && String(explicit.sourceType || "AUTO").toUpperCase() === "NONE") {
            return false;
        }
        return Boolean(getEffectiveFieldLookup(widget, ctx));
    }

    async resolveWidgetLookupOptions(widget, ctx, schema = ctx.schema, { query = "", limit = 200 } = {}) {
        const lkp = getEffectiveFieldLookup(widget, ctx, schema);
        const field = widget.fieldName;

        if (!lkp) {
            if (Array.isArray(widget.options) && widget.options.length > 0) {
                const q = String(query || "").trim().toLowerCase();
                return q
                    ? widget.options.filter(o => String(o.value ?? "").toLowerCase().includes(q) || String(o.label ?? "").toLowerCase().includes(q))
                    : widget.options;
            }
            return [];
        }

        if (String(lkp.sourceType || "").toUpperCase() === "STATIC") {
            const rawOpts = Array.isArray(lkp.staticOptions) && lkp.staticOptions.length > 0
                ? lkp.staticOptions
                : (Array.isArray(widget.options) ? widget.options : []);
            const q = String(query || "").trim().toLowerCase();
            return rawOpts
                .map(o => ({ value: o.value, label: o.label || String(o.value ?? "") }))
                .filter(o => !q || String(o.value ?? "").toLowerCase().includes(q) || String(o.label ?? "").toLowerCase().includes(q));
        }

        const dsId = lkp.targetDatasourceId && lkp._source === "form"
            ? (ctx.form?.datasourceId || schema?.datasourceId || this.runtimeState.form?.datasourceId || null)
            : (schema?.datasourceId || this.runtimeState.form?.datasourceId || lkp.targetDatasourceId || null);
        const tableName = lkp._source === "form"
            ? (ctx.form?.tableName || schema?.tableName || this.runtimeState.form?.tableName || null)
            : (schema?.tableName || this.runtimeState.form?.tableName || lkp.targetTable || null);

        const qStr = String(query || "").trim();
        const isDynamicCode = String(lkp.sourceType || "").toUpperCase() === "CODE";
        const cacheKey = JSON.stringify({
            dsId, tableName, field,
            src: lkp.sourceType,
            tgtDs: lkp.targetDatasourceId || "",
            tgtTbl: lkp.targetTable || "",
            valCol: lkp.valueColumn || "",
            dispCols: lkp.displayColumns || [],
            plugin: lkp.pluginName || "",
            rt: lkp.runtime || "",
            repo: lkp.gitRepo || "",
            commit: lkp.gitCommitHash || ""
        });
        const cache = ctx.lookupCache || this.runtimeState.lookupCache;
        if (!qStr && !isDynamicCode && Array.isArray(cache[cacheKey])) {
            return cache[cacheKey];
        }

        let lookupPayload = null;
        if (lkp._source === "form" || isViewDatasource(dsId) || !lkp.id || String(lkp.id).startsWith("fk:") || String(lkp.id).startsWith("wt:")) {
            lookupPayload = {
                id: lkp.id || null,
                columnName: field || lkp.columnName || "field",
                sourceType: lkp.sourceType || "TABLE",
                allowCustomValue: Boolean(lkp.allowCustomValue),
                targetDatasourceId: lkp.targetDatasourceId || null,
                targetTable: lkp.targetTable || null,
                valueColumn: lkp.valueColumn || null,
                displayColumns: Array.isArray(lkp.displayColumns) ? lkp.displayColumns : [],
                pluginName: lkp.pluginName || null,
                runtime: lkp.runtime || null,
                gitRepo: lkp.gitRepo || null,
                gitCommitHash: lkp.gitCommitHash || null,
                staticOptions: Array.isArray(lkp.staticOptions) ? lkp.staticOptions : []
            };
        }

        let options = [];
        if (lookupPayload || (dsId && tableName && field)) {
            const res = await this.deps.apiJson("/api/v1/lookups/options", {
                method: "POST",
                body: JSON.stringify({
                    datasourceId: dsId,
                    tableName,
                    columnName: field || lkp.columnName || "field",
                    query: qStr,
                    limit,
                    rowContext: ctx.values || {},
                    lookup: lookupPayload
                }),
                skipDisconnectModal: true,
                isMutation: false
            });
            if (res.ok && Array.isArray(res.data?.options)) {
                options = res.data.options;
            }
        } else if (Array.isArray(widget.options) && widget.options.length > 0) {
            options = widget.options;
        }

        if (!qStr && !isDynamicCode) {
            cache[cacheKey] = options;
        }
        return options;
    }

    renderLookupOrSelectControl(wrap, widget, ctx, binding, currentVal, isReadOnly, isDisabled, cellEl) {
        const field = widget.fieldName;
        const lkp = getEffectiveFieldLookup(widget, ctx);
        const type = String(widget.type || "LOOKUP").toUpperCase();

        if (type === "LOOKUP" && lkp?.allowCustomValue) {
            const inputRow = document.createElement("div");
            inputRow.className = "form-widget-input-row";
            const input = document.createElement("input");
            input.type = "text";
            input.className = "form-widget-input";
            input.value = currentVal == null ? "" : String(currentVal);
            if (widget.placeholder) input.placeholder = widget.placeholder;
            input.readOnly = isReadOnly;
            input.disabled = isDisabled;
            input.required = Boolean(widget.required);
            input.setAttribute("aria-label", widget.label || field || "Lookup");
            if (field) input.dataset.lookupField = field;
            input.addEventListener("input", () => {
                if (field) ctx.onFieldChange(field, input.value === "" ? null : input.value);
            });
            input.addEventListener("change", () => {
                if (field) ctx.onFieldCommit?.(field, input.value === "" ? null : input.value, widget);
            });
            binding.controlEls.push(input);
            inputRow.appendChild(input);
            this.attachLookupPickerToInput({
                inputEl: input,
                hostRow: inputRow,
                wrap,
                widget,
                ctx,
                binding,
                isReadOnly,
                isDisabled
            });
            wrap.appendChild(inputRow);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return;
        }

        const container = document.createElement("div");
        container.className = "form-widget-lookup-wrap";

        const sel = document.createElement("select");
        sel.className = "form-widget-select";
        sel.disabled = isDisabled || isReadOnly;
        sel.required = Boolean(widget.required);
        sel.setAttribute("aria-label", widget.label || field || "Lookup");
        if (field) sel.dataset.lookupField = field;

        let loadedOptions = Array.isArray(widget.options) ? [...widget.options] : [];

        const populateSelect = () => {
            const valNow = field ? ctx.values[field] : currentVal;
            sel.innerHTML = "";
            const blankOpt = document.createElement("option");
            blankOpt.value = "";
            blankOpt.textContent = widget.placeholder || "— Select —";
            sel.appendChild(blankOpt);

            let matchedCurrent = valNow == null || valNow === "";
            for (const optDef of loadedOptions) {
                const vStr = optDef.value == null ? "" : String(optDef.value);
                const lStr = optDef.label || vStr;
                const isSelected = valNow != null && String(valNow) === vStr;
                const opt = document.createElement("option");
                opt.value = vStr;
                opt.textContent = lStr;
                opt.disabled = Boolean(optDef.disabled);
                if (isSelected) {
                    opt.selected = true;
                    matchedCurrent = true;
                }
                sel.appendChild(opt);
            }
            if (!matchedCurrent && valNow != null && valNow !== "") {
                const fallbackOpt = document.createElement("option");
                fallbackOpt.value = String(valNow);
                fallbackOpt.textContent = String(valNow);
                fallbackOpt.selected = true;
                sel.appendChild(fallbackOpt);
            }
        };

        populateSelect();

        sel.addEventListener("change", () => {
            if (!field) return;
            const raw = sel.value;
            let typed = null;
            if (raw !== "") {
                const colMeta = findColumnSchema(ctx.schema, field);
                const dt = String(colMeta?.datasheetType || "").toUpperCase();
                typed = (dt === "INTEGER" || dt === "DECIMAL") && !Number.isNaN(Number(raw)) ? Number(raw) : raw;
            }
            ctx.onFieldChange(field, typed);
            ctx.onFieldCommit?.(field, typed, widget);
        });

        binding.controlEls.push(sel);
        container.appendChild(sel);
        wrap.appendChild(container);
        this.appendInlineErrorEl(wrap, field, ctx, cellEl);

        if (this.widgetUsesLookup(widget, ctx)) {
            void (async () => {
                const opts = await this.resolveWidgetLookupOptions(widget, ctx);
                if (ctx.isStale && ctx.isStale()) return;
                if (opts.length > 0) {
                    loadedOptions = opts;
                    populateSelect();
                }
            })();
        }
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

    scheduleSubformRefreshForField(ctx, field) {
        if (!ctx || !Array.isArray(ctx.subformBindings) || !field) return;
        const fieldLower = String(field).trim().toLowerCase();
        for (const binding of ctx.subformBindings) {
            const refs = binding.referencedParentFields || [];
            const matches = refs.some(rf => String(rf).trim().toLowerCase() === fieldLower);
            if (!matches) continue;
            if (binding.refreshTimer) clearTimeout(binding.refreshTimer);
            binding.refreshTimer = setTimeout(() => {
                if (ctx.isStale && ctx.isStale()) return;
                void binding.refresh();
            }, 180);
        }
    }

    renderSubformCell(subformRef, ctx) {
        const box = document.createElement("div");
        const isTabular = String(subformRef.displayMode || "SINGLE").toUpperCase() === "TABULAR";
        box.className = `form-subform-box${subformRef.scrollable !== false ? " is-scrollable" : ""}${isTabular ? " is-tabular" : ""}`;
        box.dataset.subformId = subformRef.formId;

        const forms = this.deps.getCellInfo()?.forms || [];
        const target = forms.find(f => String(f.id).toLowerCase() === String(subformRef.formId).toLowerCase());

        const header = document.createElement("div");
        header.className = "form-subform-header";
        const titleSpan = document.createElement("span");
        titleSpan.textContent = subformRef.title || target?.title || subformRef.formId;
        const headerRight = document.createElement("div");
        headerRight.className = "form-subform-header-right";
        const badgeSpan = document.createElement("span");
        badgeSpan.className = "form-subform-link-badge";
        badgeSpan.textContent = formatSubformRestrictionBadge(subformRef);
        if (subformRef.predicate) {
            badgeSpan.title = subformRef.predicate;
        }
        const typeSpan = document.createElement("span");
        typeSpan.className = "col-type";
        typeSpan.textContent = `SUBFORM: ${subformRef.formId}`;
        headerRight.appendChild(badgeSpan);
        headerRight.appendChild(typeSpan);
        header.appendChild(titleSpan);
        header.appendChild(headerRight);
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

        const subDsId = subformRef.datasourceId || target.datasourceId;
        const subTable = subformRef.tableName || target.tableName;
        const subReadOnly = Boolean(ctx.readOnly || subformRef.readOnly || target.readOnly);

        // Unbound subform -> share / propagate values with parent
        if (!subDsId || !subTable) {
            const reverseMap = new Map();
            const childValues = this.collectDefaultValues(target);
            for (const [parentField, childField] of Object.entries(subformRef.fieldMappings || {})) {
                reverseMap.set(childField, parentField);
                if (ctx.values[parentField] !== undefined) {
                    childValues[childField] = ctx.values[parentField];
                }
            }
            for (const cell of target.cells || []) {
                const fn = cell.widget?.fieldName;
                if (fn && !reverseMap.has(fn) && ctx.values[fn] !== undefined) {
                    childValues[fn] = ctx.values[fn];
                }
            }
            if (ctx.subformData) {
                ctx.subformData[key] = [childValues];
            }
            const subGrid = this.buildFormGridElement(target, {
                form: target,
                values: childValues,
                readOnly: subReadOnly,
                allowTrackResize: false,
                isNewRecord: ctx.isNewRecord,
                visitedForms: nextVisited,
                widgetBindings: [],
                subformBindings: [],
                onFieldChange: (f, v) => {
                    childValues[f] = v;
                    const mappedParent = reverseMap.get(f) || f;
                    ctx.onFieldChange(mappedParent, v);
                },
                onAction: ctx.onAction
            });
            box.appendChild(subGrid);
            return box;
        }

        // Data-bound Master-Detail subform
        const body = document.createElement("div");
        body.className = "form-subform-body";
        body.innerHTML = `<div class="form-hint" style="padding:8px;">Loading ${escapeHtmlLocal(subTable)}…</div>`;
        box.appendChild(body);

        const initialRefs = new Set(Object.keys(subformRef.fieldMappings || {}));
        if (subformRef.predicate) {
            for (const pf of extractParentFieldsFromPredicate(subformRef.predicate)) {
                initialRefs.add(pf);
            }
        }
        const binding = {
            subformRef,
            referencedParentFields: Array.from(initialRefs),
            refreshTimer: null,
            refreshSeq: 0,
            refresh: null
        };
        binding.refresh = () => this.loadAndRenderBoundSubform({
            box,
            headerRight,
            badgeSpan,
            body,
            target,
            subformRef,
            subDsId,
            subTable,
            subReadOnly,
            isTabular,
            nextVisited,
            ctx,
            binding
        });
        if (!Array.isArray(ctx.subformBindings)) {
            ctx.subformBindings = [];
        }
        ctx.subformBindings.push(binding);
        void binding.refresh();

        return box;
    }

    async loadAndRenderBoundSubform(opts) {
        const { headerRight, badgeSpan, body, target, subformRef, subDsId, subTable, subReadOnly, isTabular, nextVisited, ctx, binding } = opts;
        const mySeq = binding ? ++binding.refreshSeq : 0;

        const savedForms = this.deps.getCellInfo()?.forms || [];
        const hasSavedParent = Boolean(
            ctx.form?.id
            && !ctx.isPreview
            && savedForms.some(f => String(f.id).toLowerCase() === String(ctx.form.id).toLowerCase())
        );
        const queryUrl = hasSavedParent
            ? `/api/v1/forms/${encodeURIComponent(ctx.form.id)}/subforms/query`
            : "/api/v1/forms/subforms/query";

        const res = await this.deps.apiJson(queryUrl, {
            method: "POST",
            body: JSON.stringify({
                parentFormId: ctx.form?.id || null,
                parentDatasourceId: ctx.form?.datasourceId || null,
                parentTableName: ctx.form?.tableName || null,
                subform: subformRef,
                parentValues: ctx.values || {},
                isNewParent: Boolean(ctx.isNewRecord),
                limit: 200,
                offset: 0
            }),
            skipDisconnectModal: true,
            isMutation: false
        });
        if ((ctx.isStale && ctx.isStale()) || (binding && mySeq !== binding.refreshSeq)) return;

        if (!res.ok) {
            headerRight.querySelectorAll(".form-subform-add-btn").forEach(b => b.remove());
            body.innerHTML = `<div class="form-hint" style="padding:8px;">Failed to load ${escapeHtmlLocal(subTable)}: ${escapeHtmlLocal(res.data?.error || this.deps.formatApiErrorMessage(res.data, res.status))}</div>`;
            return;
        }

        const data = res.data || {};
        if (binding && Array.isArray(data.referencedParentFields)) {
            binding.referencedParentFields = data.referencedParentFields;
        }
        if (badgeSpan) {
            badgeSpan.textContent = formatSubformRestrictionBadge(subformRef, data);
            if (data.predicate) badgeSpan.title = data.predicate;
        }

        const subKey = String(target.id).toLowerCase();
        if (data.waitingForParent) {
            headerRight.querySelectorAll(".form-subform-add-btn").forEach(b => b.remove());
            if (!ctx.subformData) ctx.subformData = {};
            ctx.subformData[subKey] = [];
            if (ctx.subformData === this.runtimeState.subformData) {
                this.runtimeState.subformData[subKey] = [];
            }
            this.updateDynamicFormState(ctx);
            body.innerHTML = `<div class="form-hint" style="padding:8px;">${escapeHtmlLocal(data.waitingReason || `Waiting for parent ${subTable} criteria.`)}</div>`;
            return;
        }

        const childSchema = data.schema || null;
        const matchedRows = Array.isArray(data.rows) ? data.rows : [];
        const childColumnDefaults = data.childColumnDefaults || {};
        const resolvedViewParams = data.resolvedViewParams || {};

        if (!ctx.subformData) ctx.subformData = {};
        ctx.subformData[subKey] = matchedRows;
        if (ctx.subformData === this.runtimeState.subformData) {
            this.runtimeState.subformData[subKey] = matchedRows;
        }
        this.updateDynamicFormState(ctx);

        const hasWriteTargets = Array.isArray(target.writeTargets) && target.writeTargets.some(wt => wt && wt.enabled !== false);
        const canWrite = !subReadOnly && (
            isViewDatasource(subDsId)
                ? (hasWriteTargets || (childSchema && (childSchema.columns || []).some(c => c.editable)))
                : (!childSchema || (childSchema.columns || []).some(c => c.editable))
        );
        const paths = resolveDatasourceApiPaths(subDsId, subTable);
        const reloadSelf = binding?.refresh || (() => this.loadAndRenderBoundSubform(opts));

        if (isTabular) {
            await this.renderTabularSubform({
                headerRight,
                body,
                target,
                subDsId,
                subTable,
                paths,
                childSchema,
                rows: matchedRows,
                childColumnDefaults,
                resolvedViewParams,
                canWrite,
                ctx,
                reloadSelf
            });
        } else {
            this.renderSingleCardSubform({
                headerRight,
                body,
                target,
                subDsId,
                subTable,
                paths,
                childSchema,
                rows: matchedRows,
                childColumnDefaults,
                resolvedViewParams,
                canWrite,
                nextVisited,
                ctx,
                reloadSelf
            });
        }
    }

    async saveSubformRow({ target, subDsId, subTable, paths, childSchema, pkCol, rowValues, originalValues, isNew, resolvedViewParams }) {
        const useFormWrite = isViewDatasource(subDsId)
            || (Array.isArray(target.writeTargets) && target.writeTargets.some(wt => wt && wt.enabled !== false))
            || this.hasActiveCodeBehind(target);

        if (useFormWrite) {
            const pkVal = (!isNew && rowValues?.[pkCol] != null) ? String(rowValues[pkCol]) : null;
            const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(target.id)}/records/save`, {
                method: "POST",
                body: JSON.stringify({
                    isNewRecord: Boolean(isNew),
                    values: rowValues || {},
                    originalValues: originalValues || {},
                    primaryKey: pkVal,
                    viewParams: resolvedViewParams || {}
                }),
                actionLabel: `${isNew ? "Insert" : "Update"} ${subTable} row`,
                isMutation: true
            });
            if (!res.ok || res.data?.cancelled) {
                return {
                    ok: false,
                    error: res.data?.error || res.data?.reason || res.data?.message || this.deps.formatApiErrorMessage(res.data, res.status)
                };
            }
            return { ok: true };
        }

        if (!paths) {
            return { ok: false, error: `Invalid subform datasource: ${subDsId}` };
        }
        const payload = this.buildSubformWritePayload(rowValues, childSchema, isNew);
        let res;
        if (isNew) {
            res = await this.deps.apiJson(paths.insertUrl, {
                method: "POST",
                body: JSON.stringify(payload),
                actionLabel: `Insert ${subTable} row`,
                isMutation: true
            });
        } else {
            const pk = rowValues?.[pkCol];
            if (pk == null) {
                return { ok: false, error: "Cannot update subform row without primary key." };
            }
            res = await this.deps.apiJson(paths.rowUrl(pk), {
                method: "PATCH",
                body: JSON.stringify(payload),
                actionLabel: `Update ${subTable} row`,
                isMutation: true
            });
        }
        if (!res.ok) {
            return { ok: false, error: res.data?.reason || this.deps.formatApiErrorMessage(res.data, res.status) };
        }
        return { ok: true };
    }

    async deleteSubformRow({ target, subDsId, subTable, paths, pkCol, rowValues, originalValues, resolvedViewParams }) {
        const pk = rowValues?.[pkCol];
        if (pk == null) {
            return { ok: false, error: "Cannot delete subform row without primary key." };
        }
        const ok = window.confirm(`Delete row ${pkCol}=${pk} from ${subTable}?`);
        if (!ok) {
            return { cancelled: true };
        }

        const useFormWrite = isViewDatasource(subDsId)
            || (Array.isArray(target.writeTargets) && target.writeTargets.some(wt => wt && wt.enabled !== false))
            || this.hasActiveCodeBehind(target);

        let res;
        if (useFormWrite) {
            res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(target.id)}/records/delete`, {
                method: "POST",
                body: JSON.stringify({
                    values: rowValues || {},
                    originalValues: originalValues || {},
                    primaryKey: String(pk),
                    viewParams: resolvedViewParams || {}
                }),
                actionLabel: `Delete ${subTable} row`,
                isMutation: true
            });
            if (!res.ok || res.data?.cancelled) {
                return {
                    ok: false,
                    error: res.data?.error || res.data?.reason || res.data?.message || this.deps.formatApiErrorMessage(res.data, res.status)
                };
            }
            return { ok: true };
        }

        if (!paths) {
            return { ok: false, error: `Invalid subform datasource: ${subDsId}` };
        }
        res = await this.deps.apiJson(paths.rowUrl(pk), {
            method: "DELETE",
            actionLabel: `Delete ${subTable} row`,
            isMutation: true
        });
        if (!res.ok) {
            return { ok: false, error: res.data?.reason || this.deps.formatApiErrorMessage(res.data, res.status) };
        }
        return { ok: true };
    }

    async renderTabularSubform(params) {
        const { headerRight, body, target, subDsId, subTable, paths, childSchema, rows, childColumnDefaults, resolvedViewParams, canWrite, ctx, reloadSelf } = params;
        headerRight.querySelectorAll(".form-subform-add-btn").forEach(b => b.remove());

        const mappedChildCols = new Set(Object.keys(childColumnDefaults || {}).map(c => String(c).toLowerCase()));
        const widgetCols = [];
        for (const cell of target.cells || []) {
            if (cell.contentKind === "WIDGET" && cell.widget?.fieldName) {
                const fn = cell.widget.fieldName;
                if (!widgetCols.some(w => w.fieldName.toLowerCase() === fn.toLowerCase())) {
                    widgetCols.push(cell.widget);
                }
            }
        }
        let displaySpecs = widgetCols.length > 0
            ? widgetCols
            : (childSchema?.columns || []).map(c => ({
                type: widgetTypeForColumn(c, childSchema),
                fieldName: c.name,
                label: c.name,
                readOnly: !c.editable,
                options: [],
                properties: {}
            }));
        if (mappedChildCols.size > 0) {
            const withoutFk = displaySpecs.filter(w => !mappedChildCols.has(String(w.fieldName).toLowerCase()));
            if (withoutFk.length > 0) displaySpecs = withoutFk;
        }

        // Preload lookup options for any LOOKUP columns (respecting custom FormFieldLookup or NONE)
        const lookupOptsMap = new Map();
        for (const spec of displaySpecs) {
            const subCtx = { ...ctx, form: target, schema: childSchema, values: {} };
            if (getEffectiveFieldLookup(spec, subCtx, childSchema)) {
                const opts = await this.resolveWidgetLookupOptions(spec, subCtx, childSchema);
                if (ctx.isStale && ctx.isStale()) return;
                lookupOptsMap.set(spec.fieldName.toLowerCase(), opts);
            }
        }

        const localRows = rows.map(r => ({ data: { ...r }, originalData: { ...r }, isNew: false, dirty: false }));
        const pkCol = childSchema?.primaryKeyColumns?.[0] || "id";

        const renderTable = () => {
            body.innerHTML = "";
            if (localRows.length === 0) {
                const empty = document.createElement("div");
                empty.className = "form-hint";
                empty.style.padding = "8px";
                empty.textContent = `No ${subTable} rows.`;
                body.appendChild(empty);
                return;
            }

            const table = document.createElement("table");
            table.className = "form-subform-table";
            const thead = document.createElement("thead");
            const headRow = document.createElement("tr");
            for (const spec of displaySpecs) {
                const th = document.createElement("th");
                th.textContent = spec.label || spec.fieldName;
                headRow.appendChild(th);
            }
            if (canWrite) {
                const thAct = document.createElement("th");
                thAct.textContent = "Actions";
                headRow.appendChild(thAct);
            }
            thead.appendChild(headRow);
            table.appendChild(thead);

            const tbody = document.createElement("tbody");
            localRows.forEach((entry) => {
                const tr = document.createElement("tr");
                if (entry.dirty || entry.isNew) tr.classList.add("is-dirty");

                for (const spec of displaySpecs) {
                    const td = document.createElement("td");
                    const colMeta = findColumnSchema(childSchema, spec.fieldName);
                    const cellRo = !canWrite || Boolean(spec.readOnly) || (!entry.isNew && colMeta && !colMeta.editable);
                    const val = entry.data[spec.fieldName];
                    const lkpOpts = lookupOptsMap.get(spec.fieldName.toLowerCase());
                    const wt = String(spec.type || "TEXT_INPUT").toUpperCase();

                    if (lkpOpts && lkpOpts.length > 0) {
                        const sel = document.createElement("select");
                        sel.className = "form-subform-input";
                        sel.dataset.subformField = spec.fieldName;
                        sel.disabled = cellRo;
                        const blank = document.createElement("option");
                        blank.value = "";
                        blank.textContent = "—";
                        sel.appendChild(blank);
                        for (const o of lkpOpts) {
                            const opt = document.createElement("option");
                            opt.value = String(o.value ?? "");
                            opt.textContent = o.label || String(o.value ?? "");
                            if (val != null && String(val) === opt.value) opt.selected = true;
                            sel.appendChild(opt);
                        }
                        sel.addEventListener("change", () => {
                            const dt = String(colMeta?.datasheetType || "").toUpperCase();
                            entry.data[spec.fieldName] = sel.value === ""
                                ? null
                                : ((dt === "INTEGER" || dt === "DECIMAL") && !Number.isNaN(Number(sel.value)) ? Number(sel.value) : sel.value);
                            entry.dirty = true;
                            tr.classList.add("is-dirty");
                        });
                        td.appendChild(sel);
                    } else if (wt === "CHECKBOX" || wt === "TOGGLE") {
                        const chk = document.createElement("input");
                        chk.type = "checkbox";
                        chk.dataset.subformField = spec.fieldName;
                        chk.checked = val === true || String(val).toLowerCase() === "true" || val === 1;
                        chk.disabled = cellRo;
                        chk.addEventListener("change", () => {
                            entry.data[spec.fieldName] = chk.checked;
                            entry.dirty = true;
                            tr.classList.add("is-dirty");
                        });
                        td.appendChild(chk);
                    } else {
                        const inp = document.createElement("input");
                        inp.className = "form-subform-input";
                        inp.dataset.subformField = spec.fieldName;
                        const isNum = wt === "NUMBER_INPUT" || ["INTEGER", "DECIMAL"].includes(String(colMeta?.datasheetType || "").toUpperCase());
                        const isDate = wt === "DATE_PICKER" || wt === "DATETIME_PICKER";
                        inp.type = isNum ? "number" : (wt === "DATE_PICKER" ? "date" : "text");
                        if (isNum && spec.validation?.step != null) inp.step = String(spec.validation.step);
                        else if (isNum) inp.step = "any";

                        const syncSubStrVal = (rawV) => {
                            const sV = rawV == null ? "" : String(rawV);
                            inp.dataset.rawValue = sV;
                            if (!isNum && !isDate && isMultiLineText(sV)) {
                                inp.classList.add("is-multiline");
                                inp.value = formatMultiLinePreview(sV);
                                inp.readOnly = true;
                            } else {
                                inp.classList.remove("is-multiline");
                                inp.value = wt === "DATE_PICKER" ? normalizeDateInputValue(rawV, false) : sV;
                                inp.readOnly = cellRo;
                            }
                        };
                        syncSubStrVal(val);

                        inp.addEventListener("input", () => {
                            if (inp.classList.contains("is-multiline")) return;
                            entry.data[spec.fieldName] = isNum ? (inp.value === "" ? null : Number(inp.value)) : inp.value;
                            inp.dataset.rawValue = inp.value;
                            entry.dirty = true;
                            tr.classList.add("is-dirty");
                            if (ctx.subformData) {
                                ctx.subformData[String(target.id).toLowerCase()] = localRows.map(lr => lr.data);
                                this.updateDynamicFormState(ctx);
                            }
                        });

                        if (!isNum && !isDate && typeof this.deps.openTextCellModal === "function") {
                            const textWrap = document.createElement("div");
                            textWrap.className = "cell-text-wrap";
                            textWrap.appendChild(inp);
                            const openSubPopup = () => {
                                this.deps.openTextCellModal({
                                    col: colMeta || { name: spec.label || spec.fieldName, datasheetType: "STRING" },
                                    value: inp.classList.contains("is-multiline") ? (inp.dataset.rawValue ?? "") : inp.value,
                                    readOnly: cellRo,
                                    input: inp,
                                    title: `${spec.label || spec.fieldName} (Subform Field${cellRo ? " · Read-Only" : ""})`,
                                    footerHint: cellRo
                                        ? "Read-only subform field inspection."
                                        : "Applies edited text back to the subform row (Cmd/Ctrl+S to apply).",
                                    onApply: (nextVal) => {
                                        syncSubStrVal(nextVal);
                                        entry.data[spec.fieldName] = nextVal;
                                        entry.dirty = true;
                                        tr.classList.add("is-dirty");
                                        if (ctx.subformData) {
                                            ctx.subformData[String(target.id).toLowerCase()] = localRows.map(lr => lr.data);
                                            this.updateDynamicFormState(ctx);
                                        }
                                    }
                                });
                            };
                            const editBtn = document.createElement("button");
                            editBtn.type = "button";
                            editBtn.className = "cell-text-edit-btn form-text-edit-btn";
                            editBtn.title = "Open full text editor (F2)";
                            editBtn.innerHTML = typeof this.deps.getTextPopupIconSvg === "function"
                                ? this.deps.getTextPopupIconSvg()
                                : "⤢";
                            editBtn.addEventListener("click", (ev) => {
                                ev.preventDefault();
                                ev.stopPropagation();
                                openSubPopup();
                            });
                            inp.addEventListener("dblclick", () => {
                                if (inp.classList.contains("is-multiline")) openSubPopup();
                            });
                            inp.addEventListener("keydown", (ev) => {
                                if (ev.key === "F2" || (ev.altKey && ev.key === "Enter")) {
                                    ev.preventDefault();
                                    openSubPopup();
                                }
                            });
                            textWrap.appendChild(editBtn);
                            td.appendChild(textWrap);
                        } else {
                            td.appendChild(inp);
                        }
                    }
                    tr.appendChild(td);
                }

                if (canWrite) {
                    const tdAct = document.createElement("td");
                    tdAct.className = "form-subform-row-actions";
                    const saveBtn = document.createElement("button");
                    saveBtn.type = "button";
                    saveBtn.className = "btn-mini form-subform-save-row";
                    saveBtn.textContent = "✓";
                    saveBtn.title = entry.isNew ? "Insert row" : "Save row";
                    saveBtn.addEventListener("click", () => {
                        void (async () => {
                            const res = await this.saveSubformRow({
                                target, subDsId, subTable, paths, childSchema, pkCol,
                                rowValues: entry.data, originalValues: entry.originalData,
                                isNew: entry.isNew, resolvedViewParams
                            });
                            if (!res.ok) {
                                this.setRuntimeStatus("error", res.error);
                                return;
                            }
                            this.setRuntimeStatus("ok", `${subTable} row saved.`);
                            await reloadSelf();
                        })();
                    });

                    const delBtn = document.createElement("button");
                    delBtn.type = "button";
                    delBtn.className = "btn-danger-mini form-subform-del-row";
                    delBtn.textContent = "×";
                    delBtn.title = entry.isNew ? "Discard unsaved row" : "Delete row";
                    delBtn.addEventListener("click", () => {
                        void (async () => {
                            if (entry.isNew) {
                                const i = localRows.indexOf(entry);
                                if (i >= 0) localRows.splice(i, 1);
                                if (ctx.subformData) {
                                    ctx.subformData[String(target.id).toLowerCase()] = localRows.map(lr => lr.data);
                                    this.updateDynamicFormState(ctx);
                                }
                                renderTable();
                                return;
                            }
                            const res = await this.deleteSubformRow({
                                target, subDsId, subTable, paths, pkCol,
                                rowValues: entry.data, originalValues: entry.originalData, resolvedViewParams
                            });
                            if (res.cancelled) return;
                            if (!res.ok) {
                                this.setRuntimeStatus("error", res.error);
                                return;
                            }
                            this.setRuntimeStatus("ok", `${subTable} row deleted.`);
                            await reloadSelf();
                        })();
                    });

                    tdAct.appendChild(saveBtn);
                    tdAct.appendChild(delBtn);
                    tr.appendChild(tdAct);
                }
                tbody.appendChild(tr);
            });
            table.appendChild(tbody);
            body.appendChild(table);

            // Numeric summary footer
            const footer = document.createElement("div");
            footer.className = "form-subform-footer";
            const sums = [];
            for (const spec of displaySpecs) {
                const colMeta = findColumnSchema(childSchema, spec.fieldName);
                const dt = String(colMeta?.datasheetType || "").toUpperCase();
                const isPk = (childSchema?.primaryKeyColumns || []).some(p => p.toLowerCase() === spec.fieldName.toLowerCase());
                if (!isPk && (dt === "INTEGER" || dt === "DECIMAL" || spec.type === "NUMBER_INPUT") && !lookupOptsMap.has(spec.fieldName.toLowerCase())) {
                    let sum = 0;
                    let hasAny = false;
                    for (const lr of localRows) {
                        const n = Number(lr.data[spec.fieldName]);
                        if (lr.data[spec.fieldName] != null && lr.data[spec.fieldName] !== "" && Number.isFinite(n)) {
                            sum += n;
                            hasAny = true;
                        }
                    }
                    if (hasAny) {
                        sums.push(`Σ ${spec.label || spec.fieldName}: ${Number.isInteger(sum) ? sum : sum.toFixed(2)}`);
                    }
                }
            }
            footer.textContent = `${localRows.length} item${localRows.length === 1 ? "" : "s"}${sums.length > 0 ? " · " + sums.join(" · ") : ""}`;
            body.appendChild(footer);
        };

        if (canWrite) {
            const addBtn = document.createElement("button");
            addBtn.type = "button";
            addBtn.className = "btn-mini form-subform-add-btn";
            addBtn.textContent = "+ Add Row";
            addBtn.addEventListener("click", () => {
                const newData = this.collectDefaultValues(target, { forNewRecord: true });
                for (const [childCol, parentVal] of Object.entries(childColumnDefaults || {})) {
                    newData[childCol] = parentVal;
                }
                localRows.push({ data: newData, originalData: {}, isNew: true, dirty: true });
                if (ctx.subformData) {
                    ctx.subformData[String(target.id).toLowerCase()] = localRows.map(lr => lr.data);
                    this.updateDynamicFormState(ctx);
                }
                renderTable();
            });
            headerRight.prepend(addBtn);
        }

        renderTable();
    }

    renderSingleCardSubform(params) {
        const { headerRight, body, target, subDsId, subTable, paths, childSchema, rows, childColumnDefaults, resolvedViewParams, canWrite, nextVisited, ctx, reloadSelf } = params;
        headerRight?.querySelectorAll(".form-subform-add-btn").forEach(b => b.remove());
        let idx = 0;
        let isNew = rows.length === 0;
        const makeValuesFor = (newMode, index) => {
            const vals = newMode || !rows[index]
                ? this.collectDefaultValues(target, { forNewRecord: true })
                : { ...this.collectDefaultValues(target, { forNewRecord: false }), ...rows[index] };
            if (newMode || !rows[index]) {
                for (const [childCol, parentVal] of Object.entries(childColumnDefaults || {})) {
                    vals[childCol] = parentVal;
                }
            }
            return vals;
        };
        let childValues = makeValuesFor(isNew, 0);
        let originalValues = isNew ? {} : { ...(rows[0] || {}) };
        const pkCol = childSchema?.primaryKeyColumns?.[0] || "id";

        const renderChildCard = () => {
            body.innerHTML = "";
            const bar = document.createElement("div");
            bar.className = "form-subform-toolbar";

            const nav = document.createElement("div");
            nav.className = "form-runtime-nav-group";
            const prev = document.createElement("button");
            prev.type = "button";
            prev.className = "btn-mini";
            prev.textContent = "◀";
            prev.disabled = isNew || idx <= 0;
            prev.addEventListener("click", () => {
                idx = Math.max(0, idx - 1);
                isNew = false;
                childValues = makeValuesFor(false, idx);
                originalValues = { ...(rows[idx] || {}) };
                renderChildCard();
            });
            const ind = document.createElement("span");
            ind.className = "form-hint";
            ind.textContent = isNew ? `New (${rows.length})` : `${idx + 1} / ${rows.length}`;
            const next = document.createElement("button");
            next.type = "button";
            next.className = "btn-mini";
            next.textContent = "▶";
            next.disabled = isNew || idx >= rows.length - 1;
            next.addEventListener("click", () => {
                idx = Math.min(rows.length - 1, idx + 1);
                isNew = false;
                childValues = makeValuesFor(false, idx);
                originalValues = { ...(rows[idx] || {}) };
                renderChildCard();
            });
            nav.appendChild(prev);
            nav.appendChild(ind);
            nav.appendChild(next);

            const acts = document.createElement("div");
            acts.className = "form-runtime-nav-group";
            if (canWrite) {
                const newBtn = document.createElement("button");
                newBtn.type = "button";
                newBtn.className = "btn-mini";
                newBtn.textContent = "+ New";
                newBtn.addEventListener("click", () => {
                    isNew = true;
                    childValues = makeValuesFor(true, 0);
                    originalValues = {};
                    renderChildCard();
                });

                const saveBtn = document.createElement("button");
                saveBtn.type = "button";
                saveBtn.className = "btn-mini";
                saveBtn.textContent = isNew ? "Insert" : "Save";
                saveBtn.addEventListener("click", () => {
                    void (async () => {
                        const res = await this.saveSubformRow({
                            target, subDsId, subTable, paths, childSchema, pkCol,
                            rowValues: childValues, originalValues, isNew, resolvedViewParams
                        });
                        if (!res.ok) {
                            this.setRuntimeStatus("error", res.error);
                            return;
                        }
                        this.setRuntimeStatus("ok", `${subTable} saved.`);
                        await reloadSelf();
                    })();
                });

                const delBtn = document.createElement("button");
                delBtn.type = "button";
                delBtn.className = "btn-danger-mini";
                delBtn.textContent = "Delete";
                delBtn.disabled = isNew || rows.length === 0 || childValues[pkCol] == null;
                delBtn.addEventListener("click", () => {
                    void (async () => {
                        const res = await this.deleteSubformRow({
                            target, subDsId, subTable, paths, pkCol,
                            rowValues: childValues, originalValues, resolvedViewParams
                        });
                        if (res.cancelled) return;
                        if (!res.ok) {
                            this.setRuntimeStatus("error", res.error);
                            return;
                        }
                        this.setRuntimeStatus("ok", `${subTable} deleted.`);
                        await reloadSelf();
                    })();
                });

                acts.appendChild(newBtn);
                acts.appendChild(saveBtn);
                acts.appendChild(delBtn);
            }

            bar.appendChild(nav);
            bar.appendChild(acts);
            body.appendChild(bar);

            const childCtx = {
                form: target,
                values: childValues,
                schema: childSchema,
                readOnly: !canWrite,
                allowTrackResize: false,
                isNewRecord: isNew,
                subformData: ctx.subformData,
                lookupCache: ctx.lookupCache,
                visitedForms: nextVisited,
                widgetBindings: [],
                subformBindings: [],
                onFieldChange: (f, v) => {
                    childValues[f] = v;
                    if (!isNew && rows[idx]) {
                        rows[idx][f] = v;
                    }
                    if (ctx.subformData) {
                        const subKey = String(target.id).toLowerCase();
                        ctx.subformData[subKey] = isNew ? [childValues] : rows;
                    }
                    this.updateDynamicFormState(childCtx);
                    this.updateDynamicFormState(ctx);
                    this.scheduleSubformRefreshForField(childCtx, f);
                },
                onAction: ctx.onAction
            };
            body.appendChild(this.buildFormGridElement(target, childCtx));
        };

        renderChildCard();
    }

    buildSubformWritePayload(rowValues, schema, isNew) {
        const payload = {};
        const editableSet = new Set(
            (schema?.columns || []).filter(c => c.editable).map(c => String(c.name).toLowerCase())
        );
        const pkSet = new Set((schema?.primaryKeyColumns || []).map(c => String(c).toLowerCase()));
        for (const [k, v] of Object.entries(rowValues || {})) {
            const lower = k.toLowerCase();
            if (schema) {
                if (!isNew && pkSet.has(lower)) continue;
                if (isNew && pkSet.has(lower) && (v == null || v === "")) continue;
                if (editableSet.size > 0 && !editableSet.has(lower) && !(isNew && pkSet.has(lower))) continue;
            }
            payload[k] = v;
        }
        return payload;
    }

    setRuntimeStatus(kind, msg) {
        const el = document.getElementById("form-runtime-status");
        if (!el) return;
        if (!msg) {
            el.classList.add("hidden");
            el.textContent = "";
            return;
        }
        const normalized = (kind === "error" || kind === "warn" || kind === "info") ? kind : "ok";
        el.className = `inline-status ${normalized}`;
        el.textContent = msg;
        el.classList.remove("hidden");
    }

    async validateRuntimeValues(form, values = this.runtimeState.values, { isNewRecord = this.runtimeState.isNewRecord, subforms = this.runtimeState.subformData } = {}) {
        const errors = {};
        let firstField = null;
        const exprCtx = { values: values || {}, subforms: subforms || {}, isNewRecord };
        const customTypes = this.deps.getCellInfo()?.types || [];

        const recordErr = (field, msg) => {
            if (!errors[field]) {
                errors[field] = msg;
                if (!firstField) firstField = field;
            }
        };

        for (const cell of form.cells || []) {
            if (cell.contentKind !== "WIDGET" || !cell.widget) continue;
            const w = cell.widget;
            if (!w.fieldName) continue;
            const props = w.properties || {};
            if (w.visible === false || (props.visibleWhen && !evaluateFormCondition(props.visibleWhen, exprCtx))) {
                continue;
            }

            const val = values[w.fieldName];
            const label = w.label || w.fieldName;
            const isReq = Boolean(w.required) || (props.requiredWhen ? evaluateFormCondition(props.requiredWhen, exprCtx) : false);
            if (isReq && (val == null || String(val).trim() === "")) {
                recordErr(w.fieldName, `Field '${label}' is required.`);
                continue;
            }
            if (val == null || String(val) === "") continue;

            if (String(w.type).toUpperCase() === "JSON_EDITOR" && typeof val === "string") {
                try {
                    JSON.parse(val);
                } catch {
                    recordErr(w.fieldName, `'${label}' must be valid JSON.`);
                    continue;
                }
            }

            if (w.validation) {
                const v = w.validation;
                const s = String(val);
                if (v.minLength != null && s.length < v.minLength) {
                    recordErr(w.fieldName, v.message || `'${label}' must be at least ${v.minLength} characters.`);
                    continue;
                }
                if (v.maxLength != null && s.length > v.maxLength) {
                    recordErr(w.fieldName, v.message || `'${label}' must be at most ${v.maxLength} characters.`);
                    continue;
                }
                if (v.min != null || v.max != null || v.step != null) {
                    const num = Number(val);
                    if (Number.isNaN(num)) {
                        recordErr(w.fieldName, v.message || `'${label}' must be a valid number.`);
                        continue;
                    }
                    if (v.min != null && num < v.min) {
                        recordErr(w.fieldName, v.message || `'${label}' must be >= ${v.min}.`);
                        continue;
                    }
                    if (v.max != null && num > v.max) {
                        recordErr(w.fieldName, v.message || `'${label}' must be <= ${v.max}.`);
                        continue;
                    }
                }
                if (v.pattern) {
                    try {
                        const re = new RegExp(v.pattern);
                        if (!re.test(s)) {
                            recordErr(w.fieldName, v.message || `'${label}' does not match required pattern.`);
                            continue;
                        }
                    } catch {
                        // ignore invalid pattern
                    }
                }
                if (v.customType) {
                    const typeDef = customTypes.find(t => String(t.name || "").toUpperCase() === String(v.customType).toUpperCase());
                    if (typeDef?.pattern) {
                        try {
                            const re = new RegExp(typeDef.pattern);
                            if (!re.test(s)) {
                                recordErr(w.fieldName, v.message || `'${label}' is not a valid ${v.customType}.`);
                            }
                        } catch {
                            // ignore
                        }
                    } else if (typeDef && typeDef.kind && String(typeDef.kind).toUpperCase() !== "BUILTIN") {
                        const res = await this.deps.apiJson(`/api/v1/types/${encodeURIComponent(v.customType)}/validate`, {
                            method: "POST",
                            body: JSON.stringify({
                                value: val,
                                datasourceId: form.datasourceId,
                                tableName: form.tableName,
                                columnName: w.fieldName
                            }),
                            skipDisconnectModal: true,
                            isMutation: false
                        });
                        if (res.ok && res.data && res.data.valid === false) {
                            recordErr(w.fieldName, res.data.message || v.message || `'${label}' failed ${v.customType} validation.`);
                        }
                    }
                }
            }
        }
        return {
            valid: Object.keys(errors).length === 0,
            errors,
            firstField
        };
    }

    paintRuntimeValidationErrors(errors, firstField) {
        this.runtimeState.fieldErrors = errors || {};
        const cardWrap = document.getElementById("form-runtime-card-wrap");
        if (!cardWrap) return;

        cardWrap.querySelectorAll(".form-grid-cell.is-invalid").forEach(el => el.classList.remove("is-invalid"));
        cardWrap.querySelectorAll(".is-invalid").forEach(el => el.classList.remove("is-invalid"));
        cardWrap.querySelectorAll(".form-field-error").forEach(el => {
            el.textContent = "";
            el.classList.add("hidden");
        });

        for (const [field, msg] of Object.entries(errors || {})) {
            cardWrap.querySelectorAll("[data-error-field]").forEach(errEl => {
                if (errEl.getAttribute("data-error-field") === field) {
                    errEl.textContent = msg;
                    errEl.classList.remove("hidden");
                    const cellEl = errEl.closest(".form-grid-cell");
                    cellEl?.classList.add("is-invalid");
                    cellEl?.querySelectorAll("input, select, textarea").forEach(ctrl => ctrl.classList.add("is-invalid"));
                }
            });
        }

        if (firstField) {
            const targetErr = Array.from(cardWrap.querySelectorAll("[data-error-field]"))
                .find(el => el.getAttribute("data-error-field") === firstField);
            const focusTarget = targetErr?.closest(".form-widget-wrap")?.querySelector("input, select, textarea");
            if (focusTarget && typeof focusTarget.focus === "function") {
                focusTarget.focus();
            }
        }
    }

    async handleFormAction(rawAction) {
        const isObj = rawAction && typeof rawAction === "object";
        const action = String(isObj ? (rawAction.action || "SUBMIT") : (rawAction || "SUBMIT")).toUpperCase();
        const widget = isObj ? rawAction.widget : null;
        const wProps = widget?.properties || {};
        const form = this.runtimeState.form;
        if (!form) return;

        if (action === "NEW") {
            if (!this.confirmDiscardDirtyIfNeeded()) return;
            this.setRuntimeRecord(form, 0, { isNew: true });
            this.refreshRuntimeRecordsAndCard();
            if (this.hasActiveCodeBehind(form)) {
                await this.dispatchCodeBehindEvent("RECORD_NEW");
            }
            return;
        }
        if (action === "DUPLICATE") {
            if (!this.confirmDiscardDirtyIfNeeded()) return;
            const cloned = { ...this.runtimeState.values };
            for (const pk of this.runtimeState.schema?.primaryKeyColumns || []) {
                const colMeta = findColumnSchema(this.runtimeState.schema, pk);
                if (String(colMeta?.datasheetType || "").toUpperCase() === "UUID") {
                    cloned[pk] = generateUuidV4();
                } else {
                    delete cloned[pk];
                }
            }
            this.setRuntimeRecord(form, 0, { isNew: true, valuesOverride: cloned });
            this.refreshRuntimeRecordsAndCard();
            this.setRuntimeStatus("ok", "Cloned record as new unsaved draft.");
            if (this.hasActiveCodeBehind(form)) {
                await this.dispatchCodeBehindEvent("RECORD_NEW");
            }
            return;
        }
        if (action === "RESET") {
            const wasNew = this.runtimeState.isNewRecord || !this.runtimeState.rows[this.runtimeState.recordIndex];
            if (!wasNew) {
                this.setRuntimeRecord(form, this.runtimeState.recordIndex, { isNew: false });
            } else {
                this.setRuntimeRecord(form, 0, { isNew: true });
            }
            this.refreshRuntimeRecordsAndCard();
            this.setRuntimeStatus("ok", "Form values reset.");
            if (this.hasActiveCodeBehind(form)) {
                await this.dispatchCodeBehindEvent(wasNew ? "RECORD_NEW" : "RECORD_CURRENT");
            }
            return;
        }
        if (action === "CODE_BEHIND") {
            await this.dispatchCodeBehindEvent("WIDGET_CLICK", {
                widgetId: widget?.widgetId || null,
                handlerName: wProps.handlerName || widget?.label || null
            });
            return;
        }
        if (action === "REFRESH") {
            if (!this.confirmDiscardDirtyIfNeeded()) return;
            await this.renderRuntimeView(form);
            return;
        }
        if (action === "PRINT") {
            window.print();
            return;
        }
        if (action === "SET_FIELDS") {
            const fieldsMap = wProps.setFields && typeof wProps.setFields === "object" ? wProps.setFields : {};
            const exprCtx = {
                values: this.runtimeState.values,
                subforms: this.runtimeState.subformData,
                isNewRecord: this.runtimeState.isNewRecord
            };
            for (const [k, rawVal] of Object.entries(fieldsMap)) {
                this.runtimeState.values[k] = typeof rawVal === "string"
                    ? interpolateFormTemplate(rawVal, exprCtx)
                    : rawVal;
            }
            this.recomputeDirtyFlag();
            this.refreshRuntimeRecordsAndCard();
            this.setRuntimeStatus("ok", "Fields updated.");
            if (wProps.autoSave) {
                await this.handleFormAction("SUBMIT");
            }
            return;
        }
        if (action === "CALL_ENDPOINT") {
            const exprCtx = {
                values: this.runtimeState.values,
                subforms: this.runtimeState.subformData,
                isNewRecord: this.runtimeState.isNewRecord
            };
            const rawPath = String(wProps.endpointPath || "").trim();
            if (!rawPath) {
                this.setRuntimeStatus("error", "Button CALL_ENDPOINT requires properties.endpointPath");
                return;
            }
            const resolvedPath = interpolateFormTemplate(rawPath, exprCtx);
            const url = resolvedPath.startsWith("/") ? resolvedPath : `/endpoints/${resolvedPath}`;
            const method = String(wProps.httpMethod || "GET").toUpperCase();
            let bodyStr;
            if (method !== "GET" && method !== "DELETE" && wProps.requestBody != null) {
                const bodyRaw = typeof wProps.requestBody === "string"
                    ? wProps.requestBody
                    : JSON.stringify(wProps.requestBody);
                bodyStr = interpolateFormTemplate(bodyRaw, exprCtx);
            }
            const res = await this.deps.apiJson(url, {
                method,
                body: bodyStr,
                actionLabel: `Call ${method} ${url}`,
                isMutation: method !== "GET"
            });
            if (!res.ok) {
                this.setRuntimeStatus("error", res.data?.reason || this.deps.formatApiErrorMessage(res.data, res.status));
                return;
            }
            this.runtimeState.actionOutput = {
                title: `${method} ${url}`,
                payload: res.data
            };
            if (wProps.responseMappings && typeof wProps.responseMappings === "object" && res.data && typeof res.data === "object") {
                for (const [respKey, targetField] of Object.entries(wProps.responseMappings)) {
                    const val = respKey.split(".").reduce((acc, part) => (acc && typeof acc === "object" ? acc[part] : undefined), res.data);
                    if (val !== undefined) {
                        this.runtimeState.values[targetField] = val;
                    }
                }
                this.recomputeDirtyFlag();
                this.refreshRuntimeRecordsAndCard();
            } else {
                this.renderActionResultDrawer();
            }
            this.setRuntimeStatus("ok", `Endpoint ${method} ${url} succeeded.`);
            return;
        }
        if (action === "OPEN_FORM") {
            const targetId = String(wProps.targetFormId || "").trim();
            if (!targetId) {
                this.setRuntimeStatus("error", "Button OPEN_FORM requires properties.targetFormId");
                return;
            }
            const target = (this.deps.getCellInfo()?.forms || [])
                .find(f => String(f.id).toLowerCase() === targetId.toLowerCase());
            if (!target) {
                this.setRuntimeStatus("error", `Target form '${targetId}' not found.`);
                return;
            }
            const exprCtx = { values: this.runtimeState.values, subforms: this.runtimeState.subformData };
            const filterText = wProps.filterTemplate ? interpolateFormTemplate(wProps.filterTemplate, exprCtx) : "";
            if (this.deps.openFormWithFilter) {
                await this.deps.openFormWithFilter(target, filterText);
            } else {
                await this.deps.openFormView(target);
            }
            return;
        }
        if (action === "OPEN_URI") {
            const exprCtx = { values: this.runtimeState.values, subforms: this.runtimeState.subformData };
            const uri = interpolateFormTemplate(wProps.targetUri || "", exprCtx).trim();
            if (!uri) {
                this.setRuntimeStatus("error", "Button OPEN_URI requires properties.targetUri");
                return;
            }
            if (this.deps.navigateToUri) {
                await this.deps.navigateToUri(uri);
            }
            return;
        }

        if (action === "SUBMIT" || action === "SAVE") {
            const vRes = await this.validateRuntimeValues(form);
            if (!vRes.valid) {
                this.paintRuntimeValidationErrors(vRes.errors, vRes.firstField);
                this.setRuntimeStatus("error", Object.values(vRes.errors)[0]);
                return;
            }
            this.paintRuntimeValidationErrors({}, null);
        }

        const useFormWriteEndpoint = isViewDatasource(form.datasourceId)
            || (Array.isArray(form.writeTargets) && form.writeTargets.some(t => t && t.enabled !== false))
            || this.hasActiveCodeBehind(form);

        if (useFormWriteEndpoint) {
            if (action === "DELETE") {
                if (this.runtimeState.isNewRecord || this.runtimeState.rows.length === 0) return;
                const pkVal = this.getCurrentRuntimePrimaryKey(form);
                const ok = window.confirm(`Delete record${pkVal != null ? " " + pkVal : ""} from ${form.title || form.id}?`);
                if (!ok) return;
                const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}/records/delete`, {
                    method: "POST",
                    body: JSON.stringify({
                        values: this.runtimeState.values || {},
                        originalValues: this.runtimeState.baselineValues || {},
                        primaryKey: pkVal,
                        viewParams: this.runtimeState.viewParams || {},
                        subforms: this.runtimeState.subformData || {}
                    }),
                    actionLabel: `Delete ${form.id} record`,
                    isMutation: true
                });
                if (!res.ok || res.data?.cancelled) {
                    if (res.data?.codeBehind) {
                        await this.applyCodeBehindResponse(res.data.codeBehind, form);
                    }
                    const errMsg = res.data?.error || res.data?.reason || res.data?.message || this.deps.formatApiErrorMessage(res.data, res.status);
                    this.setRuntimeStatus("error", errMsg);
                    return;
                }
                if (form.datasourceId && form.tableName) {
                    await this.loadBoundDatasourceRecords(form);
                } else {
                    this.setRuntimeRecord(form, 0, { isNew: true });
                }
                this.refreshRuntimeRecordsAndCard();
                if (res.data?.codeBehind) {
                    await this.applyCodeBehindResponse(res.data.codeBehind, form);
                }
                if (!res.data?.codeBehind?.message && !res.data?.codeBehind?.error) {
                    this.setRuntimeStatus("ok", "Record deleted.");
                }
                return;
            }

            if (action === "SUBMIT" || action === "SAVE") {
                const pkVal = this.getCurrentRuntimePrimaryKey(form);
                const wasNew = Boolean(this.runtimeState.isNewRecord);
                const savedIdx = wasNew ? this.runtimeState.rows.length : this.runtimeState.recordIndex;
                const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}/records/save`, {
                    method: "POST",
                    body: JSON.stringify({
                        isNewRecord: wasNew,
                        values: this.runtimeState.values || {},
                        originalValues: this.runtimeState.baselineValues || {},
                        primaryKey: pkVal,
                        viewParams: this.runtimeState.viewParams || {},
                        subforms: this.runtimeState.subformData || {}
                    }),
                    actionLabel: `Save ${form.id} record`,
                    isMutation: true
                });
                if (!res.ok || res.data?.cancelled) {
                    if (res.data?.codeBehind) {
                        await this.applyCodeBehindResponse(res.data.codeBehind, form);
                    }
                    if (res.data?.fieldErrors && typeof res.data.fieldErrors === "object") {
                        this.runtimeState.fieldErrors = { ...this.runtimeState.fieldErrors, ...res.data.fieldErrors };
                        this.paintRuntimeValidationErrors(this.runtimeState.fieldErrors, Object.keys(res.data.fieldErrors)[0]);
                    }
                    const errMsg = res.data?.error || res.data?.reason || res.data?.message || this.deps.formatApiErrorMessage(res.data, res.status);
                    this.setRuntimeStatus("error", errMsg);
                    return;
                }
                if (res.data?.values && typeof res.data.values === "object") {
                    this.runtimeState.values = { ...this.runtimeState.values, ...res.data.values };
                }
                if (form.datasourceId && form.tableName) {
                    await this.loadBoundDatasourceRecords(form);
                    if (this.runtimeState.rows.length > 0) {
                        this.setRuntimeRecord(form, Math.min(savedIdx, this.runtimeState.rows.length - 1), { isNew: false });
                    }
                } else {
                    this.runtimeState.baselineValues = cloneFormDef(this.runtimeState.values);
                    this.recomputeDirtyFlag();
                }
                this.refreshRuntimeRecordsAndCard();
                if (res.data?.codeBehind) {
                    await this.applyCodeBehindResponse(res.data.codeBehind, form);
                }
                if (!res.data?.codeBehind?.message && !res.data?.codeBehind?.error) {
                    this.setRuntimeStatus("ok", "Record saved.");
                }
                return;
            }
        }

        if (!form.datasourceId || !form.tableName) {
            this.runtimeState.baselineValues = cloneFormDef(this.runtimeState.values);
            this.recomputeDirtyFlag();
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
            this.refreshRuntimeRecordsAndCard();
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
                this.setRuntimeRecord(form, Math.min(savedIdx, this.runtimeState.rows.length - 1), { isNew: false });
            }
            this.refreshRuntimeRecordsAndCard();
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
        e.formEditorDuplicateBtn?.addEventListener("click", () => void this.duplicateEditingForm());
        e.formEditorRenameBtn?.addEventListener("click", () => void this.renameEditingForm());
        e.formEditorOpenDsBtn?.addEventListener("click", () => {
            if (this.editorState.editingId && this.deps.openFormDatasource) {
                this.closeEditor();
                void this.deps.openFormDatasource(this.editorState.editingId);
            }
        });

        e.formEditorModeVisualBtn?.addEventListener("click", () => void this.switchEditorMode("VISUAL"));
        e.formEditorModePreviewBtn?.addEventListener("click", () => void this.switchEditorMode("PREVIEW"));
        e.formEditorModeJsonBtn?.addEventListener("click", () => void this.switchEditorMode("JSON"));
        e.formEditorPreviewRefreshBtn?.addEventListener("click", () => {
            this.editorState.previewValues = null;
            this.editorState.previewSubformData = {};
            void this.renderEditorPreview();
        });

        e.formEditorDs?.addEventListener("change", () => {
            this.editorState.draft.datasourceId = e.formEditorDs.value || null;
            this.populateTableSelect(e.formEditorDs.value, null);
            this.editorState.draft.tableName = e.formEditorTable.value || null;
            this.editorState.previewRowSample = null;
            void this.refreshBoundColumns();
        });
        e.formEditorTable?.addEventListener("change", () => {
            this.editorState.draft.tableName = e.formEditorTable.value || null;
            this.editorState.previewRowSample = null;
            void this.refreshBoundColumns();
        });
        e.formEditorUseActiveBtn?.addEventListener("click", () => {
            const target = this.deps.getActiveBindableTarget ? this.deps.getActiveBindableTarget() : null;
            if (!target) return;
            this.populateDatasourceSelect(target.datasourceId, target.tableName);
            this.editorState.draft.datasourceId = target.datasourceId;
            this.editorState.draft.tableName = target.tableName;
            void this.refreshBoundColumns();
        });
        e.formEditorPopulateBtn?.addEventListener("click", () => void this.populateGridFromBoundTable());
        e.formEditorDetectTargetsBtn?.addEventListener("click", () => void this.autoDetectViewWriteTargets({ quiet: false }));
        e.formEditorAddTargetBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            if (!Array.isArray(this.editorState.draft.writeTargets)) {
                this.editorState.draft.writeTargets = [];
            }
            const nextIdx = this.editorState.draft.writeTargets.length + 1;
            this.editorState.draft.writeTargets.push({
                id: `target-${nextIdx}`,
                datasourceId: "",
                tableName: "",
                primaryKeyField: "",
                primaryKeyColumn: "",
                fieldMappings: {},
                allowInsert: true,
                allowUpdate: true,
                allowDelete: false,
                enabled: true
            });
            this.renderWriteTargetsEditor();
        });
        e.formEditorCbRefreshBtn?.addEventListener("click", () => void this.loadAvailableCodeBehindPlugins());
        e.formEditorCbInspectBtn?.addEventListener("click", () => void this.inspectFormCodeBehind());
        e.formEditorCbScaffoldBtn?.addEventListener("click", () => void this.scaffoldFormCodeBehind());
        e.formEditorCbEditBtn?.addEventListener("click", () => void this.editFormCodeBehindInGit());
        e.formEditorCbEvents?.addEventListener("change", () => this.syncDraftMetadataFromInputs());
        e.formEditorCbFields?.addEventListener("change", () => this.syncDraftMetadataFromInputs());
        document.getElementById("form-editor-cb-events-all-btn")?.addEventListener("click", () => this.setAllCodeBehindCheckboxes(e.formEditorCbEvents, true));
        document.getElementById("form-editor-cb-events-clear-btn")?.addEventListener("click", () => this.setAllCodeBehindCheckboxes(e.formEditorCbEvents, false));
        document.getElementById("form-editor-cb-fields-all-btn")?.addEventListener("click", () => this.setAllCodeBehindCheckboxes(e.formEditorCbFields, true));
        document.getElementById("form-editor-cb-fields-clear-btn")?.addEventListener("click", () => this.setAllCodeBehindCheckboxes(e.formEditorCbFields, false));

        e.formEditorUndoBtn?.addEventListener("click", () => this.undoDraft());
        e.formEditorRedoBtn?.addEventListener("click", () => this.redoDraft());

        e.formEditorMergeBtn?.addEventListener("click", () => this.mergeSelectedCells());
        e.formEditorUnmergeBtn?.addEventListener("click", () => this.unmergeSelectedCell());

        e.formEditorAddRowBtn?.addEventListener("click", () => {
            this.pushUndoSnapshot();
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
                this.setEditorError(`Clear cells in row ${lastIdx + 1} before removing it.`);
                return;
            }
            this.setEditorError(null);
            this.pushUndoSnapshot();
            this.removeTrackAt("ROW", lastIdx);
        });
        e.formEditorAddColBtn?.addEventListener("click", () => {
            this.pushUndoSnapshot();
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
                this.setEditorError(`Clear cells in column ${columnLetters(lastIdx)} before removing it.`);
                return;
            }
            this.setEditorError(null);
            this.pushUndoSnapshot();
            this.removeTrackAt("COL", lastIdx);
        });

        // Keyboard shortcuts while visual designer is open (not editing text inputs)
        document.addEventListener("keydown", (evt) => {
            if (e.formEditorPanel.classList.contains("hidden") || this.editorState.mode !== "VISUAL") return;
            const active = document.activeElement;
            const tag = active?.tagName || "";
            if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || active?.isContentEditable) return;

            const mod = evt.metaKey || evt.ctrlKey;
            if (mod && evt.key.toLowerCase() === "z") {
                evt.preventDefault();
                if (evt.shiftKey) this.redoDraft();
                else this.undoDraft();
                return;
            }
            if (mod && evt.key.toLowerCase() === "y") {
                evt.preventDefault();
                this.redoDraft();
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
                evt.preventDefault();
                const d = this.editorState.draft;
                const sel = this.editorState.selection || {
                    anchorRow: this.editorState.selectedRow,
                    anchorCol: this.editorState.selectedCol,
                    focusRow: this.editorState.selectedRow,
                    focusCol: this.editorState.selectedCol
                };
                let fr = sel.focusRow;
                let fc = sel.focusCol;
                if (evt.key === "ArrowUp") fr = Math.max(0, fr - 1);
                if (evt.key === "ArrowDown") fr = Math.min(d.rows.length - 1, fr + 1);
                if (evt.key === "ArrowLeft") fc = Math.max(0, fc - 1);
                if (evt.key === "ArrowRight") fc = Math.min(d.columns.length - 1, fc + 1);
                if (evt.shiftKey) {
                    this.editorState.selection.focusRow = fr;
                    this.editorState.selection.focusCol = fc;
                    const norm = this.getNormalizedSelection();
                    this.editorState.selectedRow = norm.minRow;
                    this.editorState.selectedCol = norm.minCol;
                    this.renderDesigner();
                } else {
                    this.setSingleSelection(fr, fc);
                    this.renderDesigner();
                }
            }
        });
    }

    pushUndoSnapshot() {
        this.editorState.undoStack.push(cloneFormDef(this.editorState.draft));
        if (this.editorState.undoStack.length > 50) {
            this.editorState.undoStack.shift();
        }
        this.editorState.redoStack = [];
        this.updateUndoRedoButtons();
    }

    undoDraft() {
        if (this.editorState.undoStack.length === 0) return;
        this.editorState.redoStack.push(cloneFormDef(this.editorState.draft));
        this.editorState.draft = this.editorState.undoStack.pop();
        this.applyDraftMetadataToInputs(this.editorState.draft);
        this.renderDesigner();
    }

    redoDraft() {
        if (this.editorState.redoStack.length === 0) return;
        this.editorState.undoStack.push(cloneFormDef(this.editorState.draft));
        this.editorState.draft = this.editorState.redoStack.pop();
        this.applyDraftMetadataToInputs(this.editorState.draft);
        this.renderDesigner();
    }

    updateUndoRedoButtons() {
        const e = this.getEls();
        if (e.formEditorUndoBtn) e.formEditorUndoBtn.disabled = this.editorState.undoStack.length === 0;
        if (e.formEditorRedoBtn) e.formEditorRedoBtn.disabled = this.editorState.redoStack.length === 0;
    }

    getSelectedCodeBehindValues(host, attrName) {
        if (!host) return [];
        return Array.from(host.querySelectorAll(`input[type="checkbox"][${attrName}]:checked`))
            .map(el => el.getAttribute(attrName))
            .filter(Boolean);
    }

    getSelectedCodeBehindEvents() {
        return this.getSelectedCodeBehindValues(this.getEls().formEditorCbEvents, "data-cb-event");
    }

    getSelectedCodeBehindFields() {
        return this.getSelectedCodeBehindValues(this.getEls().formEditorCbFields, "data-cb-field");
    }

    setAllCodeBehindCheckboxes(host, checked) {
        if (!host) return;
        for (const box of host.querySelectorAll('input[type="checkbox"]')) {
            box.checked = Boolean(checked);
        }
        this.syncDraftMetadataFromInputs();
    }

    collectWatchableFormFields() {
        const fields = [];
        for (const col of (this.editorState.boundColumns || [])) {
            if (col?.name) fields.push(col.name);
        }
        for (const cell of (this.editorState.draft?.cells || [])) {
            if (cell?.contentKind === "WIDGET" && cell.widget?.fieldName) {
                fields.push(cell.widget.fieldName);
            }
        }
        return fields;
    }

    renderCodeBehindCheckboxList(host, items, selectedItems, attrName, emptyText = "") {
        if (!host) return;
        const selected = Array.isArray(selectedItems) ? selectedItems : [];
        const selectedSet = new Set(selected);
        const ordered = [];
        const seen = new Set();
        for (const raw of [...items, ...selected]) {
            const val = String(raw || "").trim();
            if (!val || seen.has(val)) continue;
            seen.add(val);
            ordered.push(val);
        }
        if (ordered.length === 0) {
            host.innerHTML = `<div class="form-cb-checklist-empty">${escapeHtmlLocal(emptyText)}</div>`;
            return;
        }
        host.innerHTML = ordered.map(val => {
            const checked = selectedSet.has(val) ? " checked" : "";
            return `<label class="form-check" title="${escapeHtmlLocal(val)}"><input type="checkbox" ${attrName}="${escapeHtmlLocal(val)}"${checked}><span>${escapeHtmlLocal(val)}</span></label>`;
        }).join("");
    }

    renderCodeBehindEventCheckboxes(selectedEvents = null) {
        const host = this.getEls().formEditorCbEvents;
        if (!host) return;
        const selected = Array.isArray(selectedEvents)
            ? selectedEvents
            : (this.editorState.draft?.codeBehind?.subscribedEvents || []);
        this.renderCodeBehindCheckboxList(host, CODE_BEHIND_EVENTS, selected, "data-cb-event");
    }

    renderCodeBehindFieldCheckboxes(selectedFields = null) {
        const host = this.getEls().formEditorCbFields;
        if (!host) return;
        const hasExistingBoxes = host.querySelectorAll('input[type="checkbox"][data-cb-field]').length > 0;
        const selected = Array.isArray(selectedFields)
            ? selectedFields
            : (hasExistingBoxes
                ? this.getSelectedCodeBehindFields()
                : (this.editorState.draft?.codeBehind?.fieldChangeFields || []));
        this.renderCodeBehindCheckboxList(
            host,
            this.collectWatchableFormFields(),
            selected,
            "data-cb-field",
            "No table columns or field widgets yet."
        );
    }

    applyDraftMetadataToInputs(d) {
        const e = this.getEls();
        if (!e.formEditorId.readOnly) e.formEditorId.value = d.id || "";
        e.formEditorTitleInput.value = d.title || "";
        e.formEditorDesc.value = d.description || "";
        e.formEditorReadonly.checked = Boolean(d.readOnly);
        if (e.formEditorAllowFilter) e.formEditorAllowFilter.checked = d.allowFilter !== false;
        if (e.formEditorAllowSort) e.formEditorAllowSort.checked = d.allowSort !== false;
        const props = d.properties || {};
        if (e.formEditorGapPx) e.formEditorGapPx.value = props.gapPx != null ? String(props.gapPx) : "";
        if (e.formEditorPaddingPx) e.formEditorPaddingPx.value = props.paddingPx != null ? String(props.paddingPx) : "";
        if (e.formEditorMaxWidthPx) e.formEditorMaxWidthPx.value = props.maxWidthPx != null ? String(props.maxWidthPx) : "";
        if (e.formEditorRecordLabel) e.formEditorRecordLabel.value = props.recordLabelTemplate || "";

        if (e.formEditorViewParams) {
            e.formEditorViewParams.value = formatParamsMapOutput(d.viewParameters || {});
        }
        this.renderWriteTargetsEditor();
        this.updateViewEditorSections();

        const cb = d.codeBehind || {};
        if (e.formEditorCbEnabled) e.formEditorCbEnabled.checked = Boolean(cb.enabled && cb.pluginName);
        if (e.formEditorCbRuntime) {
            const rt = cb.runtime || "";
            e.formEditorCbRuntime.value = Array.from(e.formEditorCbRuntime.options || []).some(o => o.value === rt) ? rt : "";
        }
        if (e.formEditorCbPlugin) e.formEditorCbPlugin.value = cb.pluginName || "";
        if (e.formEditorCbGitRepo) e.formEditorCbGitRepo.value = cb.gitRepo || "";
        if (e.formEditorCbGitCommit) e.formEditorCbGitCommit.value = cb.gitCommitHash || "";
        if (e.formEditorCbSourcePath) e.formEditorCbSourcePath.value = cb.sourcePath || "";
        this.renderCodeBehindEventCheckboxes(Array.isArray(cb.subscribedEvents) ? cb.subscribedEvents : []);
        this.renderCodeBehindFieldCheckboxes(Array.isArray(cb.fieldChangeFields) ? cb.fieldChangeFields : []);
        if (e.formEditorCbConfig) {
            e.formEditorCbConfig.value = (cb.config && Object.keys(cb.config).length > 0)
                ? JSON.stringify(cb.config, null, 2)
                : "";
        }
        if (e.formEditorCbInfo) e.formEditorCbInfo.textContent = "";
    }

    updateViewEditorSections() {
        const e = this.getEls();
        const dsId = e.formEditorDs?.value || this.editorState.draft?.datasourceId || "";
        const tbl = e.formEditorTable?.value || this.editorState.draft?.tableName || "";
        const isView = isViewDatasource(dsId);
        const hasTargets = Array.isArray(this.editorState.draft?.writeTargets) && this.editorState.draft.writeTargets.length > 0;
        if (e.formEditorViewOptions) {
            e.formEditorViewOptions.classList.toggle("hidden", !isView);
        }
        if (e.formEditorWriteTargetsDetails) {
            e.formEditorWriteTargetsDetails.classList.toggle("hidden", !isView && !hasTargets);
            if (isView && hasTargets) {
                e.formEditorWriteTargetsDetails.open = true;
            }
        }
        if (e.formEditorViewSummary) {
            if (!isView || !tbl) {
                e.formEditorViewSummary.textContent = "";
            } else {
                const viewDef = (this.deps.getCellInfo()?.derivedDatasources || [])
                    .find(v => String(v.id || "").toLowerCase() === String(tbl).toLowerCase());
                const vm = this.editorState.boundViewMeta;
                const parts = [];
                if (viewDef?.kind) parts.push(viewDef.kind);
                if (viewDef?.materialized) parts.push("Materialized");
                else parts.push("Live");
                const pCount = (viewDef?.parameters || []).length;
                parts.push(pCount > 0 ? `${pCount} parameter${pCount === 1 ? "" : "s"}` : "No parameters");
                if (vm?.editable) parts.push("View-native writable");
                e.formEditorViewSummary.textContent = parts.join(" · ");
            }
        }
    }

    renderWriteTargetsEditor() {
        const host = this.getEls().formEditorWriteTargetsList;
        if (!host) return;
        const targets = Array.isArray(this.editorState.draft?.writeTargets) ? this.editorState.draft.writeTargets : [];
        const dsEntries = getAllDatasourceEntries(this.deps.getCellInfo());
        host.innerHTML = "";
        if (targets.length === 0) {
            const empty = document.createElement("div");
            empty.className = "form-hint";
            empty.textContent = "No write targets configured. Click Auto-Detect Targets or + Add Target to make View fields writable.";
            host.appendChild(empty);
            return;
        }
        targets.forEach((wt, idx) => {
            const card = document.createElement("div");
            card.className = "form-write-target-card";
            card.dataset.targetIdx = String(idx);
            const curDs = wt.datasourceId || "";
            const mapStr = formatFieldMappingLines(wt.fieldMappings || {});
            card.innerHTML = `
                <div class="form-row-between" style="margin-bottom:6px;">
                    <strong style="font-size:12px;">Target #${idx + 1} (${escapeHtmlLocal(wt.id || (wt.datasourceId ? wt.datasourceId + "." + wt.tableName : "new"))})</strong>
                    <button type="button" class="btn-danger-mini form-wt-remove-btn">Remove</button>
                </div>
                <div class="form-grid-3-eq">
                    <label class="form-field"><span>Target Datasource</span>
                        <select class="form-wt-ds">
                            <option value="">— Select —</option>
                            ${dsEntries.map(de => `<option value="${escapeHtmlLocal(de.id)}"${curDs.toLowerCase() === de.id.toLowerCase() ? " selected" : ""}>${escapeHtmlLocal(de.label)}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field"><span>Target Table</span>
                        <input type="text" class="form-wt-table" value="${escapeHtmlLocal(wt.tableName || "")}" placeholder="TableName">
                    </label>
                    <label class="form-field"><span>Target ID</span>
                        <input type="text" class="form-wt-id" value="${escapeHtmlLocal(wt.id || "")}" placeholder="auto">
                    </label>
                </div>
                <div class="form-grid" style="margin-top:6px;">
                    <label class="form-field"><span>Form PK Field</span>
                        <input type="text" class="form-wt-pk-field" value="${escapeHtmlLocal(wt.primaryKeyField || "")}" placeholder="id">
                    </label>
                    <label class="form-field"><span>Target PK Column</span>
                        <input type="text" class="form-wt-pk-col" value="${escapeHtmlLocal(wt.primaryKeyColumn || "")}" placeholder="id">
                    </label>
                </div>
                <label class="form-field" style="margin-top:6px;"><span>Field Mappings (<code>formField=targetCol</code> per line)</span>
                    <textarea class="form-wt-mappings form-code-textarea" rows="2" spellcheck="false" placeholder="id=id&#10;name=name">${escapeHtmlLocal(mapStr)}</textarea>
                </label>
                <div class="form-grid-4" style="margin-top:6px;">
                    <label class="form-check"><input type="checkbox" class="form-wt-enabled"${wt.enabled !== false ? " checked" : ""}><span>Enabled</span></label>
                    <label class="form-check"><input type="checkbox" class="form-wt-insert"${wt.allowInsert !== false ? " checked" : ""}><span>Insert</span></label>
                    <label class="form-check"><input type="checkbox" class="form-wt-update"${wt.allowUpdate !== false ? " checked" : ""}><span>Update</span></label>
                    <label class="form-check"><input type="checkbox" class="form-wt-delete"${wt.allowDelete ? " checked" : ""}><span>Delete</span></label>
                </div>
            `;
            card.querySelector(".form-wt-remove-btn")?.addEventListener("click", () => {
                this.syncWriteTargetsFromDom();
                this.editorState.draft.writeTargets.splice(idx, 1);
                this.renderWriteTargetsEditor();
                this.updateViewEditorSections();
            });
            card.querySelectorAll("input, select, textarea").forEach(ctrl => {
                ctrl.addEventListener("change", () => this.syncWriteTargetsFromDom());
            });
            host.appendChild(card);
        });
    }

    syncWriteTargetsFromDom() {
        const host = this.getEls().formEditorWriteTargetsList;
        if (!host) return;
        const cards = host.querySelectorAll(".form-write-target-card");
        if (cards.length === 0 && (!this.editorState.draft.writeTargets || this.editorState.draft.writeTargets.length === 0)) {
            return;
        }
        if (cards.length === 0) return;
        const out = [];
        cards.forEach(card => {
            const ds = (card.querySelector(".form-wt-ds")?.value || "").trim();
            const tbl = (card.querySelector(".form-wt-table")?.value || "").trim();
            if (!ds || !tbl) return;
            const customId = (card.querySelector(".form-wt-id")?.value || "").trim();
            out.push({
                id: customId || `${ds}.${tbl}`,
                datasourceId: ds,
                tableName: tbl,
                primaryKeyField: (card.querySelector(".form-wt-pk-field")?.value || "").trim() || null,
                primaryKeyColumn: (card.querySelector(".form-wt-pk-col")?.value || "").trim() || null,
                fieldMappings: parseFieldMappingLines(card.querySelector(".form-wt-mappings")?.value || ""),
                enabled: Boolean(card.querySelector(".form-wt-enabled")?.checked),
                allowInsert: Boolean(card.querySelector(".form-wt-insert")?.checked),
                allowUpdate: Boolean(card.querySelector(".form-wt-update")?.checked),
                allowDelete: Boolean(card.querySelector(".form-wt-delete")?.checked)
            });
        });
        this.editorState.draft.writeTargets = out;
    }

    async autoDetectViewWriteTargets({ quiet = false } = {}) {
        const dsId = this.getEls().formEditorDs?.value || this.editorState.draft?.datasourceId;
        const viewId = this.getEls().formEditorTable?.value || this.editorState.draft?.tableName;
        if (!isViewDatasource(dsId) || !viewId) {
            if (!quiet) this.setEditorError("Select a View datasource (views) and View first.");
            return [];
        }
        const res = await this.deps.apiJson(`/api/v1/forms/view-write-targets?viewId=${encodeURIComponent(viewId)}`, {
            actionLabel: `Detect write targets for View ${viewId}`,
            skipDisconnectModal: quiet,
            isMutation: false
        });
        if (!res.ok) {
            if (!quiet) this.setEditorError(this.deps.formatApiErrorMessage(res.data, res.status));
            return [];
        }
        this.editorState.boundViewMeta = res.data;
        const detected = Array.isArray(res.data?.targets) ? res.data.targets : [];
        this.editorState.draft.writeTargets = detected;
        this.renderWriteTargetsEditor();
        this.updateViewEditorSections();
        return detected;
    }

    async loadAvailableCodeBehindPlugins() {
        const e = this.getEls();
        const res = await this.deps.apiJson("/api/v1/forms/code-behind/plugins", {
            actionLabel: "Load form code-behind plugins",
            skipDisconnectModal: true,
            isMutation: false
        });
        if (!res.ok) {
            if (e.formEditorCbInfo) {
                e.formEditorCbInfo.textContent = this.deps.formatApiErrorMessage(res.data, res.status);
            }
            return [];
        }
        const plugins = Array.isArray(res.data?.plugins) ? res.data.plugins : [];
        if (e.formEditorCbPluginList) {
            e.formEditorCbPluginList.innerHTML = plugins
                .map(p => `<option value="${escapeHtmlLocal(p.pluginName)}">${escapeHtmlLocal(p.runtime || "")}${p.description ? " — " + escapeHtmlLocal(p.description) : ""}</option>`)
                .join("");
        }
        if (e.formEditorCbInfo) {
            e.formEditorCbInfo.textContent = plugins.length === 0
                ? "No FormCodeBehindPlugin plugins discovered yet."
                : `Discovered ${plugins.length} plugin(s): ${plugins.map(p => `${p.pluginName} [${p.runtime || "jvm"}]`).join(", ")}`;
        }
        return plugins;
    }

    async inspectFormCodeBehind() {
        const e = this.getEls();
        this.syncDraftMetadataFromInputs();
        const cb = this.editorState.draft.codeBehind || {};
        const pluginName = (e.formEditorCbPlugin?.value || cb.pluginName || "").trim();
        const runtime = (e.formEditorCbRuntime?.value || cb.runtime || "").trim() || null;
        const gitRepo = (e.formEditorCbGitRepo?.value || cb.gitRepo || "").trim() || null;
        const gitCommitHash = (e.formEditorCbGitCommit?.value || cb.gitCommitHash || "").trim() || null;
        if (!pluginName) {
            if (e.formEditorCbInfo) e.formEditorCbInfo.textContent = "Enter or select a Plugin Name to inspect.";
            return;
        }
        const formId = this.editorState.editingId || this.editorState.draft.id;
        if (formId) {
            const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(formId)}/code-behind/describe`, {
                method: "POST",
                body: JSON.stringify({ pluginName, runtime, gitRepo, gitCommitHash }),
                actionLabel: `Describe ${pluginName}`,
                skipDisconnectModal: true,
                isMutation: false
            });
            if (res.ok && res.data) {
                const lines = [];
                if (res.data.description) lines.push(res.data.description);
                if (Array.isArray(res.data.supportedEvents) && res.data.supportedEvents.length > 0) {
                    lines.push(`Events: ${res.data.supportedEvents.join(", ")}`);
                }
                if (Array.isArray(res.data.handlers) && res.data.handlers.length > 0) {
                    lines.push(`Handlers: ${res.data.handlers.join(", ")}`);
                }
                if (e.formEditorCbInfo) {
                    e.formEditorCbInfo.textContent = lines.length > 0 ? lines.join("\n") : JSON.stringify(res.data, null, 2);
                }
                return;
            }
        }
        const plugins = await this.loadAvailableCodeBehindPlugins();
        const match = plugins.find(p => String(p.pluginName || "").toLowerCase() === pluginName.toLowerCase());
        if (match && e.formEditorCbInfo) {
            const lines = [];
            if (match.description) lines.push(match.description);
            if (Array.isArray(match.supportedEvents) && match.supportedEvents.length > 0) {
                lines.push(`Events: ${match.supportedEvents.join(", ")}`);
            }
            if (Array.isArray(match.handlers) && match.handlers.length > 0) {
                lines.push(`Handlers: ${match.handlers.join(", ")}`);
            }
            e.formEditorCbInfo.textContent = lines.join("\n") || `${match.pluginName} (${match.runtime})`;
        } else if (e.formEditorCbInfo) {
            e.formEditorCbInfo.textContent = `Plugin '${pluginName}' not found (save form first to inspect Git artifacts).`;
        }
    }

    async scaffoldFormCodeBehind() {
        const e = this.getEls();
        this.syncDraftMetadataFromInputs();
        const formId = this.editorState.editingId || this.editorState.draft.id;
        if (!formId) {
            if (e.formEditorCbInfo) e.formEditorCbInfo.textContent = "Enter and Save the form first before scaffolding code-behind.";
            return;
        }
        const rtVal = (e.formEditorCbRuntime?.value || "").toLowerCase();
        const language = rtVal.includes("python") ? "python" : (rtVal === "js" ? "js" : "java");
        const pluginName = (e.formEditorCbPlugin?.value || "").trim() || null;
        const gitRepo = (e.formEditorCbGitRepo?.value || "").trim() || null;
        const filePath = (e.formEditorCbSourcePath?.value || "").trim() || null;
        const commitToGit = Boolean(gitRepo);
        const buildArtifact = Boolean(gitRepo && language === "java");

        const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(formId)}/code-behind/scaffold`, {
            method: "POST",
            body: JSON.stringify({ language, pluginName, gitRepo, filePath, commitToGit, buildArtifact }),
            actionLabel: `Scaffold code-behind for ${formId}`,
            skipDisconnectModal: true,
            isMutation: commitToGit
        });
        if (!res.ok) {
            if (e.formEditorCbInfo) {
                e.formEditorCbInfo.textContent = res.status === 404
                    ? `Save form '${formId}' first before scaffolding code-behind.`
                    : this.deps.formatApiErrorMessage(res.data, res.status);
            }
            return;
        }
        const d = res.data || {};
        if (e.formEditorCbEnabled) e.formEditorCbEnabled.checked = true;
        if (d.pluginName && e.formEditorCbPlugin) e.formEditorCbPlugin.value = d.pluginName;
        if (d.filePath && e.formEditorCbSourcePath) e.formEditorCbSourcePath.value = d.filePath;
        if (d.gitCommitHash && e.formEditorCbGitCommit) e.formEditorCbGitCommit.value = d.gitCommitHash;
        if (d.runtime && e.formEditorCbRuntime && Array.from(e.formEditorCbRuntime.options || []).some(o => o.value === d.runtime)) {
            e.formEditorCbRuntime.value = d.runtime;
        }
        this.syncDraftMetadataFromInputs();
        if (e.formEditorCbInfo) {
            e.formEditorCbInfo.textContent = d.gitCommitHash
                ? `Scaffolded & committed '${d.pluginName}' to ${d.gitRepo}/${d.filePath} (${d.gitCommitHash.slice(0, 8)}).\n`
                : `Generated ${d.language} template for '${d.pluginName}' (${d.filePath}):\n${d.code || ""}`;
        }
    }

    async editFormCodeBehindInGit() {
        const e = this.getEls();
        const repo = (e.formEditorCbGitRepo?.value || "").trim();
        const path = (e.formEditorCbSourcePath?.value || "").trim();
        if (!repo || !path) {
            if (e.formEditorCbInfo) {
                e.formEditorCbInfo.textContent = "Specify both Git Repo and Source File Path first (or click Scaffold Code with a Git Repo).";
            }
            return;
        }
        if (typeof this.deps.openGitFileEditorByPath === "function") {
            await this.deps.openGitFileEditorByPath(repo, path);
        }
    }

    openEditor(existingForm = null) {
        const e = this.getEls();
        if (!e.formEditorPanel) return;

        this.setEditorError(null);
        this.editorState.mode = "VISUAL";
        this.editorState.undoStack = [];
        this.editorState.redoStack = [];
        this.editorState.previewValues = null;
        this.editorState.previewSubformData = {};
        this.editorState.previewRowSample = null;
        this.editorState.referencedTables = [];
        this.editorState.allRelationships = [];
        this.editorState.subformSchemas = {};
        this.editorState.subformRelationshipsCache = {};
        this.updateEditorModeButtons("VISUAL");

        if (existingForm) {
            this.editorState.editingId = existingForm.id;
            this.editorState.draft = cloneFormDef(existingForm);
            e.formEditorTitle.textContent = `Edit Form: ${existingForm.id}`;
            e.formEditorId.value = existingForm.id;
            e.formEditorId.readOnly = true;
            setElementClass(e.formEditorRenameWrap, "hidden", false);
            e.formEditorRenameInput.value = existingForm.id;
            setElementClass(e.formEditorDeleteBtn, "hidden", false);
            setElementClass(e.formEditorDuplicateBtn, "hidden", false);
            setElementClass(e.formEditorOpenDsBtn, "hidden", false);
        } else {
            this.editorState.editingId = null;
            this.editorState.draft = createBlankFormDraft();
            e.formEditorTitle.textContent = "Create Form";
            e.formEditorId.value = "";
            e.formEditorId.readOnly = false;
            setElementClass(e.formEditorRenameWrap, "hidden", true);
            setElementClass(e.formEditorDeleteBtn, "hidden", true);
            setElementClass(e.formEditorDuplicateBtn, "hidden", true);
            setElementClass(e.formEditorOpenDsBtn, "hidden", true);
        }

        const d = this.editorState.draft;
        this.applyDraftMetadataToInputs(d);
        if (e.formEditorPopulateLayout) {
            e.formEditorPopulateLayout.value = "TABLE_2COL";
        }

        const activeBindable = this.deps.getActiveBindableTarget ? this.deps.getActiveBindableTarget() : null;
        if (e.formEditorUseActiveBtn) {
            setElementClass(e.formEditorUseActiveBtn, "hidden", !activeBindable);
        }

        this.populateDatasourceSelect(d.datasourceId, d.tableName);
        this.editorState.activeTrack = null;
        this.setSingleSelection(0, 0);
        void this.refreshBoundColumns();
        this.renderDesigner();
        this.deps.openWorkspacePanel(e.formEditorPanel);
    }

    async openEditorForTable(dsId, tableName) {
        this.openEditor(null);
        const e = this.getEls();
        this.populateDatasourceSelect(dsId, tableName);
        this.editorState.draft.datasourceId = dsId;
        this.editorState.draft.tableName = tableName;
        if (e.formEditorPopulateLayout) {
            e.formEditorPopulateLayout.value = "COMPACT_2COL";
        }
        await this.refreshBoundColumns();
        await this.populateGridFromBoundTable();
    }

    closeEditor() {
        const e = this.getEls();
        if (e.formEditorPanel) {
            this.deps.closeWorkspacePanel(e.formEditorPanel);
        }
    }

    updateEditorModeButtons(mode) {
        const e = this.getEls();
        setElementClass(e.formEditorModeVisualBtn, "active", mode === "VISUAL");
        setElementClass(e.formEditorModePreviewBtn, "active", mode === "PREVIEW");
        setElementClass(e.formEditorModeJsonBtn, "active", mode === "JSON");
        setElementClass(e.formEditorVisualPane, "hidden", mode !== "VISUAL");
        setElementClass(e.formEditorPreviewPane, "hidden", mode !== "PREVIEW");
        setElementClass(e.formEditorJsonPane, "hidden", mode !== "JSON");
    }

    async switchEditorMode(nextMode) {
        const e = this.getEls();
        this.setEditorError(null);
        if (nextMode === this.editorState.mode) return;

        // Leaving JSON -> parse JSON into draft first
        if (this.editorState.mode === "JSON") {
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
                this.applyDraftMetadataToInputs(parsed);
                this.populateDatasourceSelect(parsed.datasourceId, parsed.tableName);
                this.editorState.activeTrack = null;
                this.setSingleSelection(0, 0);
            } catch (err) {
                this.setEditorError(`Invalid JSON: ${err.message}`);
                return;
            }
        } else if (this.editorState.mode === "VISUAL") {
            this.syncDraftMetadataFromInputs();
        }

        if (nextMode === "JSON") {
            e.formEditorJsonTextarea.value = JSON.stringify(this.editorState.draft, null, 2);
            this.editorState.mode = "JSON";
            this.updateEditorModeButtons("JSON");
            return;
        }
        if (nextMode === "PREVIEW") {
            this.editorState.mode = "PREVIEW";
            this.updateEditorModeButtons("PREVIEW");
            await this.renderEditorPreview();
            return;
        }

        this.editorState.mode = "VISUAL";
        this.updateEditorModeButtons("VISUAL");
        this.renderDesigner();
    }

    async renderEditorPreview() {
        const host = this.getEls().formEditorPreviewHost;
        if (!host) return;
        const draft = this.editorState.draft;
        host.innerHTML = "";

        if (!this.editorState.previewValues) {
            let sample = null;
            if (draft.datasourceId && draft.tableName) {
                if (this.editorState.previewRowSample) {
                    sample = this.editorState.previewRowSample;
                } else {
                    const paths = resolveDatasourceApiPaths(draft.datasourceId, draft.tableName);
                    if (paths) {
                        const res = await this.deps.apiJson(`${paths.rowsUrl}?limit=1`, { skipDisconnectModal: true, isMutation: false });
                        if (res.ok && Array.isArray(res.data?.rows) && res.data.rows.length > 0) {
                            sample = res.data.rows[0];
                            this.editorState.previewRowSample = sample;
                        }
                    }
                }
            }
            this.editorState.previewValues = {
                ...this.collectDefaultValues(draft, { forNewRecord: !sample }),
                ...(sample || {})
            };
            this.editorState.previewSubformData = {};
        }

        const card = document.createElement("div");
        card.className = "form-runtime-card";
        const props = draft.properties || {};
        if (props.paddingPx != null && props.paddingPx !== "") card.style.padding = `${Number(props.paddingPx)}px`;
        if (props.maxWidthPx != null && props.maxWidthPx !== "") card.style.maxWidth = `${Number(props.maxWidthPx)}px`;

        const previewStatus = document.createElement("div");
        previewStatus.className = "inline-status hidden";
        previewStatus.style.marginTop = "10px";

        const ctx = {
            form: draft,
            values: this.editorState.previewValues,
            schema: this.editorState.boundSchema,
            readOnly: Boolean(draft.readOnly),
            allowTrackResize: false,
            isNewRecord: !this.editorState.previewRowSample,
            isPreview: true,
            fieldErrors: {},
            subformData: this.editorState.previewSubformData,
            lookupCache: {},
            visitedForms: new Set([String(draft.id || "preview").toLowerCase()]),
            widgetBindings: [],
            subformBindings: [],
            onFieldChange: (field, val) => {
                this.editorState.previewValues[field] = val;
                this.updateDynamicFormState(ctx);
                this.scheduleSubformRefreshForField(ctx, field);
            },
            onAction: (actionPayload) => {
                void (async () => {
                    const act = typeof actionPayload === "object" ? String(actionPayload.action || "SUBMIT").toUpperCase() : String(actionPayload || "SUBMIT").toUpperCase();
                    if (act === "RESET") {
                        this.editorState.previewValues = null;
                        await this.renderEditorPreview();
                        return;
                    }
                    const vRes = await this.validateRuntimeValues(draft, this.editorState.previewValues, {
                        isNewRecord: ctx.isNewRecord,
                        subforms: this.editorState.previewSubformData
                    });
                    if (!vRes.valid) {
                        previewStatus.className = "inline-status error";
                        previewStatus.textContent = `Validation: ${Object.values(vRes.errors)[0]}`;
                        previewStatus.classList.remove("hidden");
                    } else {
                        previewStatus.className = "inline-status ok";
                        previewStatus.textContent = `Preview action '${act}' passed validation (${JSON.stringify(this.editorState.previewValues)})`;
                        previewStatus.classList.remove("hidden");
                    }
                })();
            }
        };

        card.appendChild(this.buildFormGridElement(draft, ctx));
        host.appendChild(card);
        host.appendChild(previewStatus);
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
        this.updateViewEditorSections();
        if (!dsId || !tbl) {
            this.editorState.boundSchema = null;
            this.editorState.boundColumns = [];
            this.editorState.boundViewMeta = null;
            this.editorState.relatedTables = [];
            this.editorState.referencedTables = [];
            this.editorState.allRelationships = [];
            this.editorState.subformRelationshipsCache = {};
            this.updateViewEditorSections();
            if (this.editorState.mode === "VISUAL") {
                this.renderDesignerPalette();
                this.renderCellInspector();
                this.renderCodeBehindFieldCheckboxes();
            }
            return;
        }
        const paths = resolveDatasourceApiPaths(dsId, tbl);
        if (!paths) return;
        const [schemaRes, relRes, viewMetaRes] = await Promise.all([
            this.deps.apiJson(paths.schemaUrl, { actionLabel: `Inspect ${dsId}/${tbl}`, isMutation: false }),
            this.deps.apiJson(`/api/v1/forms/related-tables?datasourceId=${encodeURIComponent(dsId)}&tableName=${encodeURIComponent(tbl)}`, { skipDisconnectModal: true, isMutation: false }),
            isViewDatasource(dsId)
                ? this.deps.apiJson(`/api/v1/forms/view-write-targets?viewId=${encodeURIComponent(tbl)}`, { skipDisconnectModal: true, isMutation: false })
                : Promise.resolve({ ok: false, data: null })
        ]);
        this.editorState.boundSchema = schemaRes.ok ? schemaRes.data : null;
        this.editorState.boundColumns = schemaRes.ok && Array.isArray(schemaRes.data?.columns) ? schemaRes.data.columns : [];
        this.editorState.relatedTables = relRes.ok && Array.isArray(relRes.data?.relatedTables) ? relRes.data.relatedTables : [];
        this.editorState.referencedTables = relRes.ok && Array.isArray(relRes.data?.referencedTables) ? relRes.data.referencedTables : [];
        this.editorState.allRelationships = relRes.ok && Array.isArray(relRes.data?.relationships)
            ? relRes.data.relationships
            : [...this.editorState.relatedTables, ...this.editorState.referencedTables];
        this.editorState.subformRelationshipsCache = {};
        this.editorState.boundViewMeta = viewMetaRes.ok ? viewMetaRes.data : null;
        this.updateViewEditorSections();
        if (this.editorState.mode === "VISUAL") {
            this.renderDesignerPalette();
            this.renderCellInspector();
            this.renderCodeBehindFieldCheckboxes();
        }
    }

    buildSmartWidgetForColumn(col, { hideLabel = false, humanizeLabel = false } = {}) {
        const schema = this.editorState.boundSchema;
        const wt = widgetTypeForColumn(col, schema);
        const props = {};
        if (hideLabel) props.hideLabel = true;
        if (wt === "LOOKUP") props.autoLookup = true;
        if (wt === "UUID_INPUT" && col.autoGenerated) props.autoGenerate = true;

        const maxLen = col.maxLength != null && col.maxLength > 0 ? Number(col.maxLength) : null;
        const customType = col.customType || null;
        const validation = (maxLen != null || customType != null)
            ? { maxLength: maxLen, customType }
            : null;

        return {
            type: wt,
            label: humanizeLabel ? humanizeFieldName(col.name) : col.name,
            fieldName: col.name,
            defaultValue: col.defaultValue ?? null,
            required: !col.nullable && !col.primaryKey,
            readOnly: Boolean(!col.editable),
            disabled: false,
            visible: true,
            options: [],
            validation,
            properties: props
        };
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
        this.pushUndoSnapshot();

        const draft = this.editorState.draft;
        if (isViewDatasource(dsId) && (!draft.writeTargets || draft.writeTargets.length === 0)) {
            await this.autoDetectViewWriteTargets({ quiet: true });
        }
        if (!draft.id) {
            draft.id = `${sanitizeIdFragment(tbl)}-form`;
            this.getEls().formEditorId.value = draft.id;
        }
        if (!draft.title) {
            draft.title = `${humanizeFieldName(tbl)} Form`;
            this.getEls().formEditorTitleInput.value = draft.title;
        }

        const layout = (this.getEls().formEditorPopulateLayout?.value || "TABLE_2COL").toUpperCase();

        if (layout === "TABLE_2COL") {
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
                draft.cells.push({
                    row: i, column: 1, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                    widget: this.buildSmartWidgetForColumn(col, { hideLabel: true, humanizeLabel: false })
                });
            });
            draft.rows.push(defaultRowTrack());
            draft.cells.push({
                row: cols.length, column: 1, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: { type: "BUTTON", label: "Save", properties: { action: "SUBMIT" } }
            });
        } else if (layout === "STACKED_1COL") {
            draft.columns = [defaultColumnTrack()];
            draft.rows = [defaultRowTrack()];
            draft.cells = [{
                row: 0, column: 0, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: { type: "LABEL", label: draft.title, properties: { text: draft.title, style: "h2" } }
            }];
            cols.forEach((col, i) => {
                draft.rows.push(defaultRowTrack());
                draft.cells.push({
                    row: i + 1, column: 0, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                    widget: this.buildSmartWidgetForColumn(col, { hideLabel: false, humanizeLabel: true })
                });
            });
            draft.rows.push(defaultRowTrack());
            draft.cells.push({
                row: cols.length + 1, column: 0, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: { type: "BUTTON", label: "Save", properties: { action: "SUBMIT" } }
            });
        } else {
            // COMPACT_2COL or MASTER_DETAIL
            draft.columns = [defaultColumnTrack(), defaultColumnTrack()];
            draft.rows = [defaultRowTrack()];
            draft.cells = [{
                row: 0, column: 0, rowSpan: 1, colSpan: 2, contentKind: "WIDGET",
                widget: { type: "LABEL", label: draft.title, properties: { text: draft.title, style: "h2" } }
            }];
            let r = 1;
            let c = 0;
            for (const col of cols) {
                const widget = this.buildSmartWidgetForColumn(col, { hideLabel: false, humanizeLabel: true });
                const wide = widget.type === "TEXT_AREA" || widget.type === "JSON_EDITOR";
                if (wide) {
                    if (c !== 0) { r += 1; c = 0; }
                    draft.rows.push(defaultRowTrack());
                    draft.cells.push({ row: r, column: 0, rowSpan: 1, colSpan: 2, contentKind: "WIDGET", widget });
                    r += 1;
                } else {
                    if (c === 0) draft.rows.push(defaultRowTrack());
                    draft.cells.push({ row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "WIDGET", widget });
                    if (c === 0) c = 1;
                    else { c = 0; r += 1; }
                }
            }
            if (c !== 0) r += 1;

            if (layout === "MASTER_DETAIL" && this.editorState.relatedTables.length > 0) {
                for (const rel of this.editorState.relatedTables) {
                    const childForm = await this.ensureRelatedSubform(rel);
                    if (childForm) {
                        draft.rows.push(defaultRowTrack());
                        draft.cells.push({
                            row: r, column: 0, rowSpan: 1, colSpan: 2, contentKind: "SUBFORM",
                            subform: {
                                formId: childForm.id,
                                title: humanizeFieldName(rel.tableName),
                                datasourceId: rel.datasourceId,
                                tableName: rel.tableName,
                                linkMode: "FOREIGN_KEY",
                                foreignKeyName: rel.foreignKeyName || null,
                                fieldMappings: rel.fieldMappings || {},
                                predicate: null,
                                readOnly: false,
                                scrollable: true,
                                displayMode: rel.recommendedDisplayMode || "TABULAR"
                            }
                        });
                        r += 1;
                    }
                }
            }

            draft.rows.push(defaultRowTrack());
            draft.cells.push({
                row: r, column: 1, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: {
                    type: "BUTTON",
                    label: "Save",
                    alignment: { horizontal: "RIGHT", vertical: "MIDDLE" },
                    properties: { action: "SUBMIT" }
                }
            });
        }

        this.setSingleSelection(0, 0);
        this.editorState.activeTrack = null;
        this.renderDesigner();
    }

    async ensureRelatedSubform(rel) {
        const existingForms = this.deps.getCellInfo()?.forms || [];
        const existing = existingForms.find(f =>
            String(f.datasourceId || "").toLowerCase() === String(rel.datasourceId || "").toLowerCase()
            && String(f.tableName || "").toLowerCase() === String(rel.tableName || "").toLowerCase()
        );
        if (existing) return existing;

        const childId = `${sanitizeIdFragment(rel.tableName)}-subform`;
        const res = await this.deps.apiJson("/api/v1/forms/generate", {
            method: "POST",
            body: JSON.stringify({
                id: childId,
                title: humanizeFieldName(rel.tableName),
                datasourceId: rel.datasourceId,
                tableName: rel.tableName,
                layout: "COMPACT_2COL",
                save: true,
                overwrite: true
            }),
            actionLabel: `Generate subform for ${rel.tableName}`,
            isMutation: true
        });
        if (!res.ok || !res.data?.form) {
            this.setEditorError(this.deps.formatApiErrorMessage(res.data, res.status));
            return null;
        }
        await this.deps.loadCellInfo({ autoOpenDefault: false });
        return res.data.form;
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
        d.allowFilter = e.formEditorAllowFilter ? Boolean(e.formEditorAllowFilter.checked) : true;
        d.allowSort = e.formEditorAllowSort ? Boolean(e.formEditorAllowSort.checked) : true;

        const props = { ...(d.properties || {}) };
        const setOptNum = (el, key) => {
            if (!el) return;
            const raw = el.value.trim();
            if (raw === "") delete props[key];
            else if (!Number.isNaN(Number(raw))) props[key] = Number(raw);
        };
        setOptNum(e.formEditorGapPx, "gapPx");
        setOptNum(e.formEditorPaddingPx, "paddingPx");
        setOptNum(e.formEditorMaxWidthPx, "maxWidthPx");
        if (e.formEditorRecordLabel) {
            const rl = e.formEditorRecordLabel.value.trim();
            if (rl) props.recordLabelTemplate = rl;
            else delete props.recordLabelTemplate;
        }
        d.properties = props;

        if (e.formEditorViewParams) {
            d.viewParameters = parseParamsMapInput(e.formEditorViewParams.value);
        }
        this.syncWriteTargetsFromDom();

        if (e.formEditorCbPlugin || e.formEditorCbEnabled) {
            const enabled = Boolean(e.formEditorCbEnabled?.checked);
            const pluginName = (e.formEditorCbPlugin?.value || "").trim() || null;
            const runtime = (e.formEditorCbRuntime?.value || "").trim() || null;
            const gitRepo = (e.formEditorCbGitRepo?.value || "").trim() || null;
            const gitCommitHash = (e.formEditorCbGitCommit?.value || "").trim() || null;
            const sourcePath = (e.formEditorCbSourcePath?.value || "").trim() || null;
            const subscribedEvents = this.getSelectedCodeBehindEvents();
            const fieldChangeFields = this.getSelectedCodeBehindFields();
            let config = {};
            const cfgRaw = (e.formEditorCbConfig?.value || "").trim();
            if (cfgRaw) {
                try {
                    const parsed = JSON.parse(cfgRaw);
                    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) config = parsed;
                } catch { /* preserve invalid text in UI until fixed */ }
            }
            if (enabled || pluginName || gitRepo || sourcePath) {
                d.codeBehind = {
                    enabled,
                    pluginName,
                    runtime,
                    gitRepo,
                    gitCommitHash,
                    sourcePath,
                    subscribedEvents,
                    fieldChangeFields,
                    config
                };
            } else {
                d.codeBehind = null;
            }
        }
    }

    setSingleSelection(row, col) {
        const d = this.editorState.draft;
        const maxR = Math.max(0, (d.rows?.length || 1) - 1);
        const maxC = Math.max(0, (d.columns?.length || 1) - 1);
        const r = Math.min(Math.max(0, row), maxR);
        const c = Math.min(Math.max(0, col), maxC);
        this.editorState.selectedRow = r;
        this.editorState.selectedCol = c;
        this.editorState.selection = { anchorRow: r, anchorCol: c, focusRow: r, focusCol: c };
    }

    getNormalizedSelection() {
        const d = this.editorState.draft;
        const maxR = Math.max(0, (d.rows?.length || 1) - 1);
        const maxC = Math.max(0, (d.columns?.length || 1) - 1);
        const sel = this.editorState.selection || {
            anchorRow: this.editorState.selectedRow,
            anchorCol: this.editorState.selectedCol,
            focusRow: this.editorState.selectedRow,
            focusCol: this.editorState.selectedCol
        };
        let minRow = Math.max(0, Math.min(maxR, Math.min(sel.anchorRow, sel.focusRow)));
        let maxRow = Math.max(0, Math.min(maxR, Math.max(sel.anchorRow, sel.focusRow)));
        let minCol = Math.max(0, Math.min(maxC, Math.min(sel.anchorCol, sel.focusCol)));
        let maxCol = Math.max(0, Math.min(maxC, Math.max(sel.anchorCol, sel.focusCol)));

        let expanded = true;
        while (expanded) {
            expanded = false;
            for (const cell of d.cells || []) {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                const cEndR = cell.row + rs - 1;
                const cEndC = cell.column + cs - 1;
                const overlaps = cell.row <= maxRow && cEndR >= minRow && cell.column <= maxCol && cEndC >= minCol;
                if (overlaps) {
                    if (cell.row < minRow) { minRow = cell.row; expanded = true; }
                    if (cEndR > maxRow) { maxRow = cEndR; expanded = true; }
                    if (cell.column < minCol) { minCol = cell.column; expanded = true; }
                    if (cEndC > maxCol) { maxCol = cEndC; expanded = true; }
                }
            }
        }
        return { minRow, maxRow, minCol, maxCol };
    }

    renderDesigner() {
        this.clampSelectionToBounds();
        this.updateUndoRedoButtons();
        this.renderDesignerPalette();
        this.renderTrackBar();
        this.renderGridCanvas();
        this.updateSelectionToolbar();
        this.renderCellInspector();
        this.renderCodeBehindFieldCheckboxes();
    }

    renderDesignerPalette() {
        const host = this.getEls().formEditorPalette;
        if (!host) return;
        host.innerHTML = "";
        const d = this.editorState.draft;

        // 1. Widgets row
        const wRow = document.createElement("div");
        wRow.className = "form-palette-row";
        const wTitle = document.createElement("span");
        wTitle.className = "form-palette-label";
        wTitle.textContent = "Widgets:";
        wRow.appendChild(wTitle);

        for (const item of PALETTE_WIDGETS) {
            const chip = document.createElement("button");
            chip.type = "button";
            chip.className = "form-palette-chip";
            chip.draggable = true;
            chip.dataset.paletteWidget = item.type;
            chip.title = `Click or drag to place ${item.type}`;
            chip.innerHTML = `<span class="form-palette-icon">${escapeHtmlLocal(item.icon)}</span><span>${escapeHtmlLocal(item.label)}</span>`;
            chip.addEventListener("dragstart", (evt) => {
                evt.dataTransfer?.setData("application/x-datasheet-form", JSON.stringify({ kind: "palette-widget", widgetType: item.type }));
            });
            chip.addEventListener("click", () => {
                this.placePaletteWidgetAt(this.editorState.selectedRow, this.editorState.selectedCol, item.type);
            });
            wRow.appendChild(chip);
        }
        host.appendChild(wRow);

        // 2. Bound Table Fields row
        if (this.editorState.boundColumns.length > 0) {
            const placedFields = new Set(
                (d.cells || [])
                    .filter(c => c.contentKind === "WIDGET" && c.widget?.fieldName)
                    .map(c => String(c.widget.fieldName).toLowerCase())
            );
            const fRow = document.createElement("div");
            fRow.className = "form-palette-row";
            const fTitle = document.createElement("span");
            fTitle.className = "form-palette-label";
            fTitle.textContent = "Table Fields:";
            fRow.appendChild(fTitle);

            for (const col of this.editorState.boundColumns) {
                const isPlaced = placedFields.has(String(col.name).toLowerCase());
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = `form-palette-chip${isPlaced ? " is-placed" : ""}`;
                chip.draggable = true;
                chip.dataset.paletteField = col.name;
                chip.title = `Click to insert '${col.name}' (${col.datasheetType}) or drag to a cell`;
                chip.textContent = isPlaced ? `✓ ${col.name}` : col.name;
                chip.addEventListener("dragstart", (evt) => {
                    evt.dataTransfer?.setData("application/x-datasheet-form", JSON.stringify({ kind: "palette-field", columnName: col.name }));
                });
                chip.addEventListener("click", () => {
                    const target = this.findSelectedOrNextEmptyCoord();
                    this.placeBoundFieldAt(target.row, target.col, col.name);
                });
                fRow.appendChild(chip);
            }
            host.appendChild(fRow);
        }

        // 3. Related FK Tables row (inbound child FKs + outbound referenced FKs)
        if (this.editorState.relatedTables.length > 0 || this.editorState.referencedTables.length > 0) {
            const rRow = document.createElement("div");
            rRow.className = "form-palette-row";
            const rTitle = document.createElement("span");
            rTitle.className = "form-palette-label";
            rTitle.textContent = "Related Tables:";
            rRow.appendChild(rTitle);

            for (const rel of this.editorState.relatedTables) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "form-palette-chip is-subform-suggest";
                chip.dataset.relatedTable = rel.tableName;
                chip.textContent = `+ Embed ${rel.tableName} (${rel.childColumn} → ${rel.parentColumn})`;
                chip.addEventListener("click", () => {
                    void this.embedRelatedChildSubform(rel);
                });
                rRow.appendChild(chip);
            }
            for (const rel of this.editorState.referencedTables) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "form-palette-chip is-subform-suggest";
                chip.dataset.referencedTable = rel.tableName;
                chip.textContent = `+ Embed ${rel.tableName} (${rel.parentColumn} → ${rel.childColumn})`;
                chip.addEventListener("click", () => {
                    void this.embedRelatedChildSubform(rel);
                });
                rRow.appendChild(chip);
            }
            host.appendChild(rRow);
        }
    }

    findSelectedOrNextEmptyCoord() {
        const d = this.editorState.draft;
        const r = this.editorState.selectedRow;
        const c = this.editorState.selectedCol;
        const occupied = new Set();
        for (const cell of d.cells || []) {
            if (cell.contentKind === "EMPTY") continue;
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            for (let rr = cell.row; rr < cell.row + rs; rr++) {
                for (let cc = cell.column; cc < cell.column + cs; cc++) {
                    occupied.add(`${rr}:${cc}`);
                }
            }
        }
        if (!occupied.has(`${r}:${c}`)) return { row: r, col: c };
        for (let rr = 0; rr < d.rows.length; rr++) {
            for (let cc = 0; cc < d.columns.length; cc++) {
                if (!occupied.has(`${rr}:${cc}`)) return { row: rr, col: cc };
            }
        }
        return { row: r, col: c };
    }

    placePaletteWidgetAt(r, c, widgetType) {
        this.setEditorError(null);
        const d = this.editorState.draft;
        const existing = (d.cells || []).find(cell => cell.row === r && cell.column === c);
        const rs = existing?.rowSpan || 1;
        const cs = existing?.colSpan || 1;
        this.pushUndoSnapshot();

        let widget;
        if (widgetType === "LABEL") {
            widget = { type: "LABEL", label: "Heading", properties: { text: "Heading", style: "h2" } };
        } else if (widgetType === "BUTTON") {
            widget = { type: "BUTTON", label: "Save", properties: { action: "SUBMIT" } };
        } else if (widgetType === "COMPUTED") {
            widget = { type: "COMPUTED", label: "Computed", readOnly: true, properties: { formula: "0" } };
        } else if (widgetType === "RATING") {
            widget = { type: "RATING", label: "Rating", fieldName: "rating", properties: { maxStars: 5 } };
        } else if (widgetType === "SLIDER") {
            widget = { type: "SLIDER", label: "Slider", fieldName: "value", validation: { min: 0, max: 100, step: 1 }, properties: {} };
        } else if (widgetType === "BADGE") {
            widget = { type: "BADGE", label: "Status", fieldName: "status", readOnly: true, properties: {} };
        } else if (widgetType === "PROGRESS") {
            widget = { type: "PROGRESS", label: "Progress", fieldName: "progress", readOnly: true, properties: { min: 0, max: 100 } };
        } else if (widgetType === "DIVIDER") {
            widget = { type: "DIVIDER", properties: {} };
        } else {
            widget = {
                type: widgetType,
                label: humanizeFieldName(widgetType.toLowerCase()),
                fieldName: widgetType === "IMAGE" ? null : "field",
                options: (widgetType === "SELECT" || widgetType === "RADIO_GROUP")
                    ? [{ value: "A", label: "Option A" }, { value: "B", label: "Option B" }]
                    : [],
                properties: widgetType === "LOOKUP" ? { autoLookup: true } : {}
            };
        }

        this.removeCellFromDraft(r, c);
        d.cells.push({ row: r, column: c, rowSpan: rs, colSpan: cs, contentKind: "WIDGET", widget });
        this.setSingleSelection(r, c);
        this.renderDesigner();
    }

    placeBoundFieldAt(r, c, columnName) {
        const col = this.editorState.boundColumns.find(x => x.name === columnName);
        if (!col) return;
        this.setEditorError(null);
        const d = this.editorState.draft;
        const existing = (d.cells || []).find(cell => cell.row === r && cell.column === c);
        const rs = existing?.rowSpan || 1;
        const cs = existing?.colSpan || 1;
        this.pushUndoSnapshot();
        const widget = this.buildSmartWidgetForColumn(col, { hideLabel: false, humanizeLabel: true });
        this.removeCellFromDraft(r, c);
        d.cells.push({ row: r, column: c, rowSpan: rs, colSpan: cs, contentKind: "WIDGET", widget });
        this.setSingleSelection(r, c);
        this.renderDesigner();
    }

    async embedRelatedChildSubform(rel) {
        this.setEditorError(null);
        const childForm = await this.ensureRelatedSubform(rel);
        if (!childForm) return;
        this.pushUndoSnapshot();
        const d = this.editorState.draft;
        const rowIdx = d.rows.length;
        d.rows.push(defaultRowTrack());
        d.cells.push({
            row: rowIdx,
            column: 0,
            rowSpan: 1,
            colSpan: Math.max(1, d.columns.length),
            contentKind: "SUBFORM",
            subform: {
                formId: childForm.id,
                title: humanizeFieldName(rel.tableName),
                datasourceId: rel.datasourceId,
                tableName: rel.tableName,
                linkMode: "FOREIGN_KEY",
                foreignKeyName: rel.foreignKeyName || null,
                fieldMappings: rel.fieldMappings || {},
                predicate: null,
                readOnly: false,
                scrollable: true,
                displayMode: rel.recommendedDisplayMode || "TABULAR"
            }
        });
        this.setSingleSelection(rowIdx, 0);
        this.renderDesigner();
    }

    clampSelectionToBounds() {
        const d = this.editorState.draft;
        const maxR = Math.max(0, (d.rows?.length || 1) - 1);
        const maxC = Math.max(0, (d.columns?.length || 1) - 1);
        const sel = this.editorState.selection;
        if (sel) {
            sel.anchorRow = Math.min(maxR, Math.max(0, sel.anchorRow));
            sel.anchorCol = Math.min(maxC, Math.max(0, sel.anchorCol));
            sel.focusRow = Math.min(maxR, Math.max(0, sel.focusRow));
            sel.focusCol = Math.min(maxC, Math.max(0, sel.focusCol));
        }
        const norm = this.getNormalizedSelection();
        this.editorState.selectedRow = norm.minRow;
        this.editorState.selectedCol = norm.minCol;
        const at = this.editorState.activeTrack;
        if (at) {
            const limit = at.kind === "COL" ? d.columns.length : d.rows.length;
            if (at.index < 0 || at.index >= limit) {
                this.editorState.activeTrack = null;
            }
        }
    }

    updateSelectionToolbar() {
        const e = this.getEls();
        const d = this.editorState.draft;
        const norm = this.getNormalizedSelection();
        const startRef = formatCellRef(norm.minRow, norm.minCol);
        const endRef = formatCellRef(norm.maxRow, norm.maxCol);
        const rSpan = norm.maxRow - norm.minRow + 1;
        const cSpan = norm.maxCol - norm.minCol + 1;
        const isMulti = rSpan > 1 || cSpan > 1;

        if (e.formEditorSelBadge) {
            e.formEditorSelBadge.textContent = isMulti
                ? `${startRef}:${endRef} (${rSpan}×${cSpan})`
                : startRef;
        }
        if (e.formEditorMergeBtn) {
            e.formEditorMergeBtn.disabled = !isMulti;
        }
        if (e.formEditorUnmergeBtn) {
            const hasMergedCell = (d.cells || []).some(cell => {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                if (rs <= 1 && cs <= 1) return false;
                return cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                    && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
            });
            e.formEditorUnmergeBtn.disabled = !hasMergedCell;
        }
    }

    copySelectedCell() {
        const r = this.editorState.selectedRow;
        const c = this.editorState.selectedCol;
        const found = (this.editorState.draft.cells || []).find(cell => cell.row === r && cell.column === c);
        this.editorState.clipboardCell = found ? cloneFormDef(found) : null;
    }

    clearSelectedCell() {
        const r = this.editorState.selectedRow;
        const c = this.editorState.selectedCol;
        this.pushUndoSnapshot();
        this.removeCellFromDraft(r, c);
        this.renderDesigner();
    }

    pasteToSelectedCell() {
        const clip = this.editorState.clipboardCell;
        if (!clip) return;
        const r = this.editorState.selectedRow;
        const c = this.editorState.selectedCol;
        const d = this.editorState.draft;
        const rs = Math.max(1, Number(clip.rowSpan || 1));
        const cs = Math.max(1, Number(clip.colSpan || 1));
        if (r + rs > d.rows.length || c + cs > d.columns.length) {
            this.setEditorError("Pasted cell span exceeds grid bounds.");
            return;
        }
        for (const other of d.cells || []) {
            if (other.row === r && other.column === c) continue;
            const ors = Math.max(1, Number(other.rowSpan || 1));
            const ocs = Math.max(1, Number(other.colSpan || 1));
            if (r < other.row + ors && r + rs > other.row && c < other.column + ocs && c + cs > other.column) {
                this.setEditorError(`Pasted cell overlaps cell at (${other.row}, ${other.column}).`);
                return;
            }
        }
        this.setEditorError(null);
        this.pushUndoSnapshot();
        this.removeCellFromDraft(r, c);
        const cloned = cloneFormDef(clip);
        cloned.row = r;
        cloned.column = c;
        d.cells.push(cloned);
        this.renderDesigner();
    }

    mergeSelectedCells() {
        this.setEditorError(null);
        const d = this.editorState.draft;
        const norm = this.getNormalizedSelection();
        const rowSpan = norm.maxRow - norm.minRow + 1;
        const colSpan = norm.maxCol - norm.minCol + 1;
        if (rowSpan <= 1 && colSpan <= 1) return;

        const overlapping = (d.cells || []).filter(cell => {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            return cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
        });
        const nonEmpty = overlapping.filter(c => c.contentKind !== "EMPTY");
        if (nonEmpty.length > 1) {
            this.setEditorError("Clear extra populated cells in the selection before merging.");
            return;
        }

        this.pushUndoSnapshot();
        const overlapSet = new Set(overlapping);
        d.cells = (d.cells || []).filter(cell => !overlapSet.has(cell));

        if (nonEmpty.length === 1) {
            const kept = nonEmpty[0];
            d.cells.push({
                ...kept,
                row: norm.minRow,
                column: norm.minCol,
                rowSpan,
                colSpan
            });
        } else {
            d.cells.push({
                row: norm.minRow,
                column: norm.minCol,
                rowSpan,
                colSpan,
                contentKind: "EMPTY"
            });
        }
        this.setSingleSelection(norm.minRow, norm.minCol);
        this.renderDesigner();
    }

    unmergeSelectedCell() {
        this.setEditorError(null);
        const d = this.editorState.draft;
        const norm = this.getNormalizedSelection();
        const merged = (d.cells || []).find(cell => {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            if (rs <= 1 && cs <= 1) return false;
            return cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
        });
        if (!merged) return;

        this.pushUndoSnapshot();
        if (merged.contentKind === "EMPTY") {
            d.cells = (d.cells || []).filter(c => c !== merged);
        } else {
            merged.rowSpan = 1;
            merged.colSpan = 1;
        }
        this.setSingleSelection(merged.row, merged.column);
        this.renderDesigner();
    }

    insertTrackBefore(kind, idx) {
        this.setEditorError(null);
        this.pushUndoSnapshot();
        const d = this.editorState.draft;
        if (kind === "COL") {
            d.columns.splice(idx, 0, defaultColumnTrack());
            for (const cell of d.cells || []) {
                const cs = Math.max(1, Number(cell.colSpan || 1));
                if (cell.column >= idx) {
                    cell.column += 1;
                } else if (cell.column + cs > idx) {
                    cell.colSpan = cs + 1;
                }
            }
            this.editorState.activeTrack = { kind: "COL", index: idx };
        } else {
            d.rows.splice(idx, 0, defaultRowTrack());
            for (const cell of d.cells || []) {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                if (cell.row >= idx) {
                    cell.row += 1;
                } else if (cell.row + rs > idx) {
                    cell.rowSpan = rs + 1;
                }
            }
            this.editorState.activeTrack = { kind: "ROW", index: idx };
        }
        this.renderDesigner();
    }

    removeTrackAt(kind, idx) {
        const d = this.editorState.draft;
        if (kind === "COL") {
            if (d.columns.length <= 1) return;
            const blocking = (d.cells || []).some(c => c.contentKind !== "EMPTY" && c.column === idx);
            if (blocking) {
                this.setEditorError(`Clear cells anchored in column ${columnLetters(idx)} before deleting it.`);
                return;
            }
            this.setEditorError(null);
            d.columns.splice(idx, 1);
            d.cells = (d.cells || []).filter(c => !(c.column === idx && c.contentKind === "EMPTY"));
            for (const cell of d.cells) {
                const cs = Math.max(1, Number(cell.colSpan || 1));
                if (cell.column > idx) {
                    cell.column -= 1;
                } else if (cell.column < idx && cell.column + cs > idx) {
                    cell.colSpan = Math.max(1, cs - 1);
                }
            }
            this.editorState.activeTrack = { kind: "COL", index: Math.min(idx, d.columns.length - 1) };
        } else {
            if (d.rows.length <= 1) return;
            const blocking = (d.cells || []).some(c => c.contentKind !== "EMPTY" && c.row === idx);
            if (blocking) {
                this.setEditorError(`Clear cells anchored in row ${idx + 1} before deleting it.`);
                return;
            }
            this.setEditorError(null);
            d.rows.splice(idx, 1);
            d.cells = (d.cells || []).filter(c => !(c.row === idx && c.contentKind === "EMPTY"));
            for (const cell of d.cells) {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                if (cell.row > idx) {
                    cell.row -= 1;
                } else if (cell.row < idx && cell.row + rs > idx) {
                    cell.rowSpan = Math.max(1, rs - 1);
                }
            }
            this.editorState.activeTrack = { kind: "ROW", index: Math.min(idx, d.rows.length - 1) };
        }
        this.renderDesigner();
    }

    renderTrackBar() {
        const bar = this.getEls().formEditorTrackBar;
        const d = this.editorState.draft;
        if (!bar) return;
        bar.innerHTML = "";

        const active = this.editorState.activeTrack;
        if (!active) {
            const hint = document.createElement("span");
            hint.className = "form-hint";
            hint.textContent = "Click a column/row header to configure units or insert/delete · Drag header borders to resize · Drag cells by ⋮⋮ to move/swap · Shift+Click or drag across cells to Merge.";
            bar.appendChild(hint);
            return;
        }

        const isCol = active.kind === "COL";
        const tracks = isCol ? d.columns : d.rows;
        const track = tracks[active.index];
        if (!track) return;

        const controls = document.createElement("div");
        controls.className = "form-sheet-track-controls";

        const badge = document.createElement("strong");
        badge.textContent = isCol ? `Column ${columnLetters(active.index)}` : `Row ${active.index + 1}`;
        controls.appendChild(badge);

        const labelInput = document.createElement("input");
        labelInput.type = "text";
        labelInput.placeholder = "Track label";
        labelInput.value = track.label || "";
        labelInput.title = "Optional track label";
        labelInput.addEventListener("change", () => {
            this.pushUndoSnapshot();
            track.label = labelInput.value.trim() || null;
            this.renderGridCanvas();
        });
        controls.appendChild(labelInput);

        const sizeInput = document.createElement("input");
        sizeInput.type = "number";
        sizeInput.step = "any";
        sizeInput.min = "1";
        const val = isCol ? track.width : track.height;
        sizeInput.value = val == null ? "" : String(val);
        sizeInput.disabled = String(track.unit || "").toUpperCase() === "AUTO";
        sizeInput.title = isCol ? "Column width" : "Row height";
        sizeInput.addEventListener("change", () => {
            this.pushUndoSnapshot();
            const num = sizeInput.value === "" ? null : Number(sizeInput.value);
            if (isCol) track.width = num;
            else track.height = num;
            this.renderGridCanvas();
        });
        controls.appendChild(sizeInput);

        const unitSel = document.createElement("select");
        unitSel.setAttribute("aria-label", `${isCol ? "Column" : "Row"} unit`);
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
            this.pushUndoSnapshot();
            track.unit = unitSel.value;
            if (track.unit === "AUTO") {
                if (isCol) track.width = null;
                else track.height = null;
                sizeInput.value = "";
                sizeInput.disabled = true;
            } else {
                const cur = isCol ? track.width : track.height;
                if (cur == null) {
                    const def = track.unit === "FR" ? 1 : (isCol ? 140 : 40);
                    if (isCol) track.width = def;
                    else track.height = def;
                    sizeInput.value = String(def);
                }
                sizeInput.disabled = false;
            }
            this.renderGridCanvas();
        });
        controls.appendChild(unitSel);

        const minInput = document.createElement("input");
        minInput.type = "number";
        minInput.min = "0";
        minInput.placeholder = "Min";
        minInput.title = isCol ? "Minimum width" : "Minimum height";
        const minVal = isCol ? track.minWidth : track.minHeight;
        minInput.value = minVal == null ? "" : String(minVal);
        minInput.addEventListener("change", () => {
            this.pushUndoSnapshot();
            const num = minInput.value === "" ? null : Number(minInput.value);
            if (isCol) track.minWidth = num;
            else track.minHeight = num;
        });
        controls.appendChild(minInput);

        const maxInput = document.createElement("input");
        maxInput.type = "number";
        maxInput.min = "1";
        maxInput.placeholder = "Max";
        maxInput.title = isCol ? "Maximum width" : "Maximum height";
        const maxVal = isCol ? track.maxWidth : track.maxHeight;
        maxInput.value = maxVal == null ? "" : String(maxVal);
        maxInput.addEventListener("change", () => {
            this.pushUndoSnapshot();
            const num = maxInput.value === "" ? null : Number(maxInput.value);
            if (isCol) track.maxWidth = num;
            else track.maxHeight = num;
        });
        controls.appendChild(maxInput);

        const resLbl = document.createElement("label");
        resLbl.className = "form-check";
        const resChk = document.createElement("input");
        resChk.type = "checkbox";
        resChk.checked = track.resizable !== false;
        resChk.addEventListener("change", () => {
            this.pushUndoSnapshot();
            track.resizable = resChk.checked;
            this.renderGridCanvas();
        });
        const resTxt = document.createElement("span");
        resTxt.textContent = "Resizable";
        resLbl.appendChild(resChk);
        resLbl.appendChild(resTxt);
        controls.appendChild(resLbl);

        const actions = document.createElement("div");
        actions.className = "form-grid-toolbar";

        const insBeforeBtn = document.createElement("button");
        insBeforeBtn.type = "button";
        insBeforeBtn.className = "btn-mini";
        insBeforeBtn.textContent = isCol ? "+ Before" : "+ Above";
        insBeforeBtn.addEventListener("click", () => this.insertTrackBefore(active.kind, active.index));

        const insAfterBtn = document.createElement("button");
        insAfterBtn.type = "button";
        insAfterBtn.className = "btn-mini";
        insAfterBtn.textContent = isCol ? "+ After" : "+ Below";
        insAfterBtn.addEventListener("click", () => this.insertTrackBefore(active.kind, active.index + 1));

        const delBtn = document.createElement("button");
        delBtn.type = "button";
        delBtn.className = "btn-danger-mini";
        delBtn.textContent = isCol ? "Delete Col" : "Delete Row";
        delBtn.disabled = tracks.length <= 1;
        delBtn.addEventListener("click", () => {
            this.pushUndoSnapshot();
            this.removeTrackAt(active.kind, active.index);
        });

        actions.appendChild(insBeforeBtn);
        actions.appendChild(insAfterBtn);
        actions.appendChild(delBtn);
        bar.appendChild(controls);
        bar.appendChild(actions);
    }

    renderGridCanvas() {
        const canvas = this.getEls().formEditorGridCanvas;
        const d = this.editorState.draft;
        if (!canvas) return;
        canvas.innerHTML = "";

        canvas.style.gridTemplateColumns = `64px ${d.columns.map(c => designerTrackCssSize(c, true)).join(" ")}`;
        canvas.style.gridTemplateRows = `30px ${d.rows.map(r => designerTrackCssSize(r, false)).join(" ")}`;

        const corner = document.createElement("div");
        corner.className = "form-sheet-corner";
        corner.textContent = `${d.rows.length}×${d.columns.length}`;
        corner.title = "Clear selected track";
        corner.addEventListener("click", () => {
            this.editorState.activeTrack = null;
            this.renderTrackBar();
            this.renderGridCanvas();
        });
        canvas.appendChild(corner);

        d.columns.forEach((col, cIdx) => {
            const hdr = document.createElement("div");
            hdr.className = "form-sheet-col-header";
            if (this.editorState.activeTrack?.kind === "COL" && this.editorState.activeTrack.index === cIdx) {
                hdr.classList.add("is-active-track");
            }
            hdr.style.gridRow = "1";
            hdr.style.gridColumn = String(cIdx + 2);
            hdr.dataset.colHeader = String(cIdx);
            hdr.title = `Column ${columnLetters(cIdx)} (${formatTrackSize(col, true)}) — click to configure, drag right edge to resize`;

            const titleSpan = document.createElement("span");
            titleSpan.className = "form-sheet-track-title";
            titleSpan.textContent = col.label ? `${columnLetters(cIdx)} · ${col.label}` : columnLetters(cIdx);

            const sizeSpan = document.createElement("span");
            sizeSpan.className = "form-sheet-track-size";
            sizeSpan.textContent = formatTrackSize(col, true);

            hdr.appendChild(titleSpan);
            hdr.appendChild(sizeSpan);
            hdr.addEventListener("click", () => {
                this.editorState.activeTrack = { kind: "COL", index: cIdx };
                this.renderTrackBar();
                this.renderGridCanvas();
            });

            const resizer = document.createElement("div");
            resizer.className = "form-sheet-col-resizer";
            resizer.dataset.colResizer = String(cIdx);
            if (col.resizable === false) {
                resizer.classList.add("is-locked");
                resizer.title = "Column resize locked";
            } else {
                resizer.title = "Drag to resize column width (double-click to reset to 1fr)";
                this.attachDesignerColumnResizer(resizer, hdr, sizeSpan, canvas, d, cIdx);
            }
            hdr.appendChild(resizer);
            canvas.appendChild(hdr);
        });

        d.rows.forEach((row, rIdx) => {
            const hdr = document.createElement("div");
            hdr.className = "form-sheet-row-header";
            if (this.editorState.activeTrack?.kind === "ROW" && this.editorState.activeTrack.index === rIdx) {
                hdr.classList.add("is-active-track");
            }
            hdr.style.gridRow = String(rIdx + 2);
            hdr.style.gridColumn = "1";
            hdr.dataset.rowHeader = String(rIdx);
            hdr.title = `Row ${rIdx + 1} (${formatTrackSize(row, false)}) — click to configure, drag bottom edge to resize`;

            const titleSpan = document.createElement("span");
            titleSpan.className = "form-sheet-track-title";
            titleSpan.textContent = String(rIdx + 1);

            const sizeSpan = document.createElement("span");
            sizeSpan.className = "form-sheet-track-size";
            sizeSpan.textContent = formatTrackSize(row, false);

            hdr.appendChild(titleSpan);
            hdr.appendChild(sizeSpan);
            hdr.addEventListener("click", () => {
                this.editorState.activeTrack = { kind: "ROW", index: rIdx };
                this.renderTrackBar();
                this.renderGridCanvas();
            });

            const resizer = document.createElement("div");
            resizer.className = "form-sheet-row-resizer";
            resizer.dataset.rowResizer = String(rIdx);
            if (row.resizable === false) {
                resizer.classList.add("is-locked");
                resizer.title = "Row resize locked";
            } else {
                resizer.title = "Drag to resize row height (double-click to reset to auto)";
                this.attachDesignerRowResizer(resizer, hdr, sizeSpan, canvas, d, rIdx);
            }
            hdr.appendChild(resizer);
            canvas.appendChild(hdr);
        });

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

        const norm = this.getNormalizedSelection();

        for (let r = 0; r < d.rows.length; r++) {
            for (let c = 0; c < d.columns.length; c++) {
                const occ = occupied.get(`${r}:${c}`);
                if (occ && (occ.row !== r || occ.column !== c)) {
                    continue;
                }
                const cell = occ || { row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "EMPTY" };
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                const isMerged = rs > 1 || cs > 1;
                const inSelection = cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                    && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
                const isAnchor = this.editorState.selectedRow === r && this.editorState.selectedCol === c;

                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "form-design-cell";
                if (cell.contentKind === "WIDGET") btn.classList.add("is-widget");
                if (cell.contentKind === "SUBFORM") btn.classList.add("is-subform");
                if (isMerged) btn.classList.add("is-merged");
                if (inSelection) btn.classList.add("is-in-selection");
                if (isAnchor) btn.classList.add("is-selected");

                btn.style.gridRow = `${r + 2} / span ${rs}`;
                btn.style.gridColumn = `${c + 2} / span ${cs}`;
                btn.dataset.row = String(r);
                btn.dataset.col = String(c);
                btn.dataset.rowSpan = String(rs);
                btn.dataset.colSpan = String(cs);

                const refStart = formatCellRef(r, c);
                const refLabel = isMerged
                    ? `${refStart}:${formatCellRef(r + rs - 1, c + cs - 1)} (${rs}×${cs})`
                    : refStart;
                let kindLabel = `${refLabel} · EMPTY`;
                let summary = "Empty cell";
                let badges = "";
                if (cell.contentKind === "WIDGET" && cell.widget) {
                    const w = cell.widget;
                    const wp = w.properties || {};
                    kindLabel = `${refLabel} · ${w.type}`;
                    summary = w.label || w.fieldName || wp.text || w.type;
                    const badgeParts = [];
                    if (w.required || wp.requiredWhen) badgeParts.push("*");
                    if (wp.formula) badgeParts.push("fx");
                    if (wp.visibleWhen || wp.readOnlyWhen || wp.requiredWhen) badgeParts.push("⚡");
                    if (w.type === "LOOKUP" || wp.autoLookup || wp.lookupDatasourceId) badgeParts.push("🔗");
                    if (w.fieldName) badgeParts.push(w.fieldName);
                    if (badgeParts.length > 0) {
                        badges = `<span class="form-design-cell-badges">${escapeHtmlLocal(badgeParts.join(" · "))}</span>`;
                    }
                } else if (cell.contentKind === "SUBFORM" && cell.subform) {
                    const sf = cell.subform;
                    kindLabel = `${refLabel} · SUBFORM`;
                    summary = sf.title || sf.formId;
                    badges = `<span class="form-design-cell-badges">${escapeHtmlLocal(`${sf.displayMode || "SINGLE"} · ${formatSubformRestrictionBadge(sf)}`)}</span>`;
                }

                const dragHtml = cell.contentKind !== "EMPTY"
                    ? `<span class="form-cell-drag-handle" draggable="true" title="Drag to move or swap cell">⋮⋮</span>`
                    : "";
                btn.innerHTML = `<div class="form-design-cell-top"><span class="form-design-cell-kind">${escapeHtmlLocal(kindLabel)}</span>${dragHtml}</div><span class="form-design-cell-summary">${escapeHtmlLocal(summary)}</span>${badges}`;

                const dragHandle = btn.querySelector(".form-cell-drag-handle");
                if (dragHandle) {
                    dragHandle.addEventListener("mousedown", (e) => e.stopPropagation());
                    dragHandle.addEventListener("dragstart", (evt) => {
                        evt.stopPropagation();
                        evt.dataTransfer?.setData("application/x-datasheet-form", JSON.stringify({ kind: "move-cell", fromRow: r, fromCol: c }));
                    });
                }

                btn.addEventListener("dragover", (evt) => {
                    if (evt.dataTransfer?.types?.includes("application/x-datasheet-form")) {
                        evt.preventDefault();
                        btn.classList.add("is-drop-target");
                    }
                });
                btn.addEventListener("dragleave", () => btn.classList.remove("is-drop-target"));
                btn.addEventListener("drop", (evt) => {
                    btn.classList.remove("is-drop-target");
                    const raw = evt.dataTransfer?.getData("application/x-datasheet-form");
                    if (!raw) return;
                    evt.preventDefault();
                    try {
                        const msg = JSON.parse(raw);
                        if (msg.kind === "palette-widget") {
                            this.placePaletteWidgetAt(r, c, msg.widgetType);
                        } else if (msg.kind === "palette-field") {
                            this.placeBoundFieldAt(r, c, msg.columnName);
                        } else if (msg.kind === "move-cell") {
                            this.moveOrSwapCell(msg.fromRow, msg.fromCol, r, c);
                        }
                    } catch {
                        // ignore invalid drag payload
                    }
                });

                btn.addEventListener("mousedown", (e) => {
                    if (e.button !== 0) return;
                    if (e.shiftKey && this.editorState.selection) {
                        this.editorState.selection.focusRow = r;
                        this.editorState.selection.focusCol = c;
                        const nextNorm = this.getNormalizedSelection();
                        this.editorState.selectedRow = nextNorm.minRow;
                        this.editorState.selectedCol = nextNorm.minCol;
                        this.renderDesigner();
                        return;
                    }
                    this.editorState.selection = { anchorRow: r, anchorCol: c, focusRow: r, focusCol: c };
                    this.editorState.selectedRow = r;
                    this.editorState.selectedCol = c;
                    this.updateSelectionHighlightsInPlace(canvas);
                    this.updateSelectionToolbar();

                    const onMove = (moveEvt) => {
                        const target = document.elementFromPoint(moveEvt.clientX, moveEvt.clientY)?.closest(".form-design-cell");
                        if (!target || !canvas.contains(target)) return;
                        const tr = Number(target.getAttribute("data-row"));
                        const tc = Number(target.getAttribute("data-col"));
                        if (!Number.isNaN(tr) && !Number.isNaN(tc)) {
                            this.editorState.selection.focusRow = tr;
                            this.editorState.selection.focusCol = tc;
                            this.updateSelectionHighlightsInPlace(canvas);
                            this.updateSelectionToolbar();
                        }
                    };
                    const onUp = () => {
                        document.removeEventListener("mousemove", onMove);
                        document.removeEventListener("mouseup", onUp);
                        const finalNorm = this.getNormalizedSelection();
                        this.editorState.selectedRow = finalNorm.minRow;
                        this.editorState.selectedCol = finalNorm.minCol;
                        this.renderDesigner();
                    };
                    document.addEventListener("mousemove", onMove);
                    document.addEventListener("mouseup", onUp);
                });

                canvas.appendChild(btn);
            }
        }
    }

    moveOrSwapCell(fromR, fromC, toR, toC) {
        if (fromR === toR && fromC === toC) return;
        const d = this.editorState.draft;
        const src = (d.cells || []).find(cell => cell.row === fromR && cell.column === fromC);
        if (!src || src.contentKind === "EMPTY") return;
        const dst = (d.cells || []).find(cell => cell.row === toR && cell.column === toC);

        if (!dst || dst.contentKind === "EMPTY") {
            const rs = Math.max(1, Number(src.rowSpan || 1));
            const cs = Math.max(1, Number(src.colSpan || 1));
            if (toR + rs > d.rows.length || toC + cs > d.columns.length) {
                this.setEditorError("Moved cell span exceeds grid bounds.");
                return;
            }
            for (const other of d.cells || []) {
                if (other === src) continue;
                const ors = Math.max(1, Number(other.rowSpan || 1));
                const ocs = Math.max(1, Number(other.colSpan || 1));
                if (toR < other.row + ors && toR + rs > other.row && toC < other.column + ocs && toC + cs > other.column) {
                    this.setEditorError(`Cannot move cell onto occupied range at (${other.row}, ${other.column}).`);
                    return;
                }
            }
            this.setEditorError(null);
            this.pushUndoSnapshot();
            src.row = toR;
            src.column = toC;
        } else {
            const sRs = Math.max(1, Number(src.rowSpan || 1));
            const sCs = Math.max(1, Number(src.colSpan || 1));
            const dRs = Math.max(1, Number(dst.rowSpan || 1));
            const dCs = Math.max(1, Number(dst.colSpan || 1));
            if (sRs !== 1 || sCs !== 1 || dRs !== 1 || dCs !== 1) {
                this.setEditorError("Only 1×1 cells can be swapped directly.");
                return;
            }
            this.setEditorError(null);
            this.pushUndoSnapshot();
            src.row = toR;
            src.column = toC;
            dst.row = fromR;
            dst.column = fromC;
        }
        this.setSingleSelection(toR, toC);
        this.renderDesigner();
    }

    updateSelectionHighlightsInPlace(canvas) {
        const norm = this.getNormalizedSelection();
        canvas.querySelectorAll(".form-design-cell").forEach((el) => {
            const r = Number(el.getAttribute("data-row"));
            const c = Number(el.getAttribute("data-col"));
            const rs = Math.max(1, Number(el.getAttribute("data-row-span") || 1));
            const cs = Math.max(1, Number(el.getAttribute("data-col-span") || 1));
            const inSel = r <= norm.maxRow && (r + rs - 1) >= norm.minRow
                && c <= norm.maxCol && (c + cs - 1) >= norm.minCol;
            const isAnchor = r === norm.minRow && c === norm.minCol;
            el.classList.toggle("is-in-selection", inSel);
            el.classList.toggle("is-selected", isAnchor);
        });
    }

    attachDesignerColumnResizer(handleEl, headerEl, sizeSpan, canvas, draft, colIdx) {
        handleEl.addEventListener("dblclick", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const track = draft.columns[colIdx];
            if (!track || track.resizable === false) return;
            this.pushUndoSnapshot();
            track.width = 1;
            track.unit = "FR";
            this.renderDesigner();
        });
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const track = draft.columns[colIdx];
            if (!track || track.resizable === false) return;
            this.pushUndoSnapshot();
            const startX = e.clientX;
            const startWidth = Math.max(48, Math.round(headerEl.getBoundingClientRect().width));
            handleEl.classList.add("is-resizing");

            const onMove = (moveEvt) => {
                const delta = moveEvt.clientX - startX;
                let nextW = Math.max(48, Math.round(startWidth + delta));
                if (track.minWidth != null) nextW = Math.max(track.minWidth, nextW);
                if (track.maxWidth != null) nextW = Math.min(track.maxWidth, nextW);
                track.width = nextW;
                track.unit = "PX";
                canvas.style.gridTemplateColumns = `64px ${draft.columns.map(c => designerTrackCssSize(c, true)).join(" ")}`;
                sizeSpan.textContent = `${nextW}px`;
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

    attachDesignerRowResizer(handleEl, headerEl, sizeSpan, canvas, draft, rowIdx) {
        handleEl.addEventListener("dblclick", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const track = draft.rows[rowIdx];
            if (!track || track.resizable === false) return;
            this.pushUndoSnapshot();
            track.height = null;
            track.unit = "AUTO";
            this.renderDesigner();
        });
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const track = draft.rows[rowIdx];
            if (!track || track.resizable === false) return;
            this.pushUndoSnapshot();
            const startY = e.clientY;
            const startHeight = Math.max(32, Math.round(headerEl.getBoundingClientRect().height));
            handleEl.classList.add("is-resizing");

            const onMove = (moveEvt) => {
                const delta = moveEvt.clientY - startY;
                let nextH = Math.max(32, Math.round(startHeight + delta));
                if (track.minHeight != null) nextH = Math.max(track.minHeight, nextH);
                if (track.maxHeight != null) nextH = Math.min(track.maxHeight, nextH);
                track.height = nextH;
                track.unit = "PX";
                canvas.style.gridTemplateRows = `30px ${draft.rows.map(r => designerTrackCssSize(r, false)).join(" ")}`;
                sizeSpan.textContent = `${nextH}px`;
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

    renderCellInspector() {
        const inspector = this.getEls().formEditorCellInspector;
        const d = this.editorState.draft;
        if (!inspector) return;

        const norm = this.getNormalizedSelection();
        const r = this.editorState.selectedRow;
        const c = this.editorState.selectedCol;
        const existing = (d.cells || []).find(cell => cell.row === r && cell.column === c)
            || { row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "EMPTY" };
        const defaultRowSpan = existing.rowSpan || (norm.maxRow - norm.minRow + 1) || 1;
        const defaultColSpan = existing.colSpan || (norm.maxCol - norm.minCol + 1) || 1;

        const kind = existing.contentKind || "EMPTY";
        const w = existing.widget || { type: "TEXT_INPUT", properties: {}, options: [], visible: true };
        const wp = w.properties || {};
        const wv = w.validation || {};
        const wa = w.alignment || {};
        const sf = existing.subform || { formId: "", fieldMappings: {}, scrollable: true, displayMode: "SINGLE" };
        const sfLinkMode = inferSubformLinkMode(sf);
        const sfInitFkMappingsJson = JSON.stringify(sf.fieldMappings || {});
        const sfHasInitFk = Boolean(sf.foreignKeyName) || Object.keys(sf.fieldMappings || {}).length > 0;
        const sfInitFkLabel = sf.foreignKeyName
            ? `${sf.foreignKeyName}: ${Object.entries(sf.fieldMappings || {}).map(([p, cCol]) => `${p} → ${cCol}`).join(", ") || "FK"}`
            : (Object.keys(sf.fieldMappings || {}).length > 0
                ? Object.entries(sf.fieldMappings || {}).map(([p, cCol]) => `${p} → ${cCol}`).join(", ")
                : "");
        const otherForms = (this.deps.getCellInfo()?.forms || [])
            .filter(f => !d.id || String(f.id).toLowerCase() !== String(d.id).toLowerCase());
        const colOptionsDatalist = this.editorState.boundColumns
            .map(col => `<option value="${escapeHtmlLocal(col.name)}"></option>`).join("");
        const customTypes = this.deps.getCellInfo()?.types || [];
        const dsEntries = getAllDatasourceEntries(this.deps.getCellInfo());

        const optionsText = (w.options || [])
            .map(o => (o.label && o.label !== o.value) ? `${o.value}:${o.label}` : o.value)
            .join("\n");
        const colorMapText = wp.colorMap && typeof wp.colorMap === "object"
            ? Object.entries(wp.colorMap).map(([k, v]) => `${k}:${v}`).join("\n")
            : "";

        const wType = String(w.type || "TEXT_INPUT").toUpperCase();
        const lkpObj = w.lookup || (wp.lookupDatasourceId ? {
            sourceType: "TABLE",
            allowCustomValue: false,
            targetDatasourceId: wp.lookupDatasourceId,
            targetTable: wp.lookupTableName,
            valueColumn: wp.lookupValueColumn || null,
            displayColumns: wp.lookupLabelColumn ? [wp.lookupLabelColumn] : []
        } : { sourceType: "AUTO", allowCustomValue: false });
        const lkpMode = String(lkpObj.sourceType || "AUTO").toUpperCase();
        const lkpAllowCustom = Boolean(lkpObj.allowCustomValue);
        const lkpStaticText = Array.isArray(lkpObj.staticOptions)
            ? lkpObj.staticOptions.map(o => (o.label && o.label !== o.value) ? `${o.value}:${o.label}` : String(o.value ?? "")).join("\n")
            : "";
        const lkpDispCols = Array.isArray(lkpObj.displayColumns) ? lkpObj.displayColumns.join(", ") : "";
        const schemaLkpInfo = w.fieldName && this.editorState.boundSchema
            ? findSchemaLookupForField(this.editorState.boundSchema, w.fieldName)
            : null;
        const autoLookupSummary = schemaLkpInfo
            ? `Inherited datasource lookup: ${schemaLkpInfo.targetDatasourceId || "self"} / ${schemaLkpInfo.targetTable || "?"} (${schemaLkpInfo.valueColumn || "id"})`
            : "No datasource lookup defined on this column.";

        inspector.innerHTML = `
            <div class="subpanel-header-row" style="margin-bottom:0;">
                <span class="ds-section-label">Cell ${formatCellRef(r, c)} (${r}, ${c})</span>
                <div class="form-grid-toolbar">
                    <button id="cell-insp-copy-btn" type="button" class="btn-mini" title="Copy cell">Copy</button>
                    <button id="cell-insp-paste-btn" type="button" class="btn-mini" title="Paste copied cell"${this.editorState.clipboardCell ? "" : " disabled"}>Paste</button>
                    <button id="cell-insp-clear-btn" type="button" class="btn-mini">Clear</button>
                </div>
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
                    <input id="cell-insp-rowspan" type="number" min="1" max="${Math.max(1, d.rows.length - r)}" value="${defaultRowSpan}">
                </label>
                <label class="form-field">
                    <span>Col Span</span>
                    <input id="cell-insp-colspan" type="number" min="1" max="${Math.max(1, d.columns.length - c)}" value="${defaultColSpan}">
                </label>
            </div>
            <div id="cell-insp-widget-fields" class="${kind === "WIDGET" ? "" : "hidden"}">
                <div class="form-grid">
                    <label class="form-field">
                        <span>Widget Type</span>
                        <select id="cell-insp-widget-type">
                            ${FORM_WIDGET_TYPES.map(t => `<option value="${t}"${wType === t ? " selected" : ""}>${t}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field">
                        <span>Label / Text</span>
                        <input id="cell-insp-widget-label" type="text" value="${escapeHtmlLocal(w.label ?? wp.text ?? "")}" placeholder="Field label or button text">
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

                <div id="cell-insp-ctx-section" class="form-insp-ctx-section">
                    <div class="form-insp-ctx${wType === "COMPUTED" ? "" : " hidden"}" data-ctx-types="COMPUTED">
                        <label class="form-field">
                            <span>Formula Expression</span>
                            <input id="cell-insp-formula" type="text" value="${escapeHtmlLocal(wp.formula || "")}" placeholder="SUBFORM_SUM('orderitems-subform', 'quantity') * unit_price">
                        </label>
                        <div class="form-grid-3">
                            <label class="form-field">
                                <span>Format</span>
                                <select id="cell-insp-fmt">
                                    <option value="text"${(wp.format || "text") === "text" ? " selected" : ""}>Text</option>
                                    <option value="number"${wp.format === "number" ? " selected" : ""}>Number</option>
                                    <option value="currency"${wp.format === "currency" ? " selected" : ""}>Currency</option>
                                    <option value="percent"${wp.format === "percent" ? " selected" : ""}>Percent</option>
                                </select>
                            </label>
                            <label class="form-field">
                                <span>Decimals</span>
                                <input id="cell-insp-decimals" type="number" min="0" max="8" value="${wp.decimals ?? ""}">
                            </label>
                            <label class="form-field">
                                <span>Symbol / Prefix</span>
                                <input id="cell-insp-currency" type="text" value="${escapeHtmlLocal(wp.currencySymbol ?? wp.prefix ?? "")}" placeholder="$">
                            </label>
                        </div>
                    </div>

                    <details id="cell-insp-lookup-details" class="form-inspector-details form-insp-ctx${isFieldWidgetBindable(wType) ? "" : " hidden"}" data-ctx-types="TEXT_INPUT TEXT_AREA NUMBER_INPUT SELECT LOOKUP RADIO_GROUP UUID_INPUT DATE_PICKER DATETIME_PICKER CHECKBOX TOGGLE SLIDER RATING"${(wType === "LOOKUP" || lkpMode !== "AUTO" || lkpAllowCustom) ? " open" : ""}>
                        <summary>Field Lookup</summary>
                        <div class="form-grid" style="margin-top:6px;">
                            <label class="form-field">
                                <span>Lookup Source</span>
                                <select id="cell-insp-lookup-mode">
                                    <option value="AUTO"${lkpMode === "AUTO" ? " selected" : ""}>AUTO (Inherit datasource lookup)</option>
                                    <option value="NONE"${lkpMode === "NONE" ? " selected" : ""}>NONE (Disable datasource lookup)</option>
                                    <option value="STATIC"${lkpMode === "STATIC" ? " selected" : ""}>STATIC (Custom option list)</option>
                                    <option value="TABLE"${lkpMode === "TABLE" ? " selected" : ""}>TABLE (Datasource table)</option>
                                    <option value="CODE"${lkpMode === "CODE" ? " selected" : ""}>CODE (Polyglot plugin)</option>
                                </select>
                            </label>
                            <label class="form-check" style="margin-top:18px;">
                                <input id="cell-insp-lookup-allow-custom" type="checkbox"${lkpAllowCustom ? " checked" : ""}>
                                <span>Allow custom values</span>
                            </label>
                        </div>
                        <div id="cell-insp-lookup-auto-hint" class="form-hint${lkpMode === "AUTO" ? "" : " hidden"}" data-lkp-panel="AUTO" style="margin-top:4px;">${escapeHtmlLocal(autoLookupSummary)}</div>
                        <div class="${lkpMode === "STATIC" ? "" : "hidden"}" data-lkp-panel="STATIC" style="margin-top:6px;">
                            <label class="form-field">
                                <span>Static Lookup Options (<code>value:Label</code> per line)</span>
                                <textarea id="cell-insp-lookup-static" rows="3" placeholder="OPT1:Option One&#10;OPT2:Option Two">${escapeHtmlLocal(lkpStaticText)}</textarea>
                            </label>
                        </div>
                        <div class="${lkpMode === "TABLE" ? "" : "hidden"}" data-lkp-panel="TABLE" style="margin-top:6px;">
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Target Datasource</span>
                                    <select id="cell-insp-lookup-ds">
                                        <option value="">— Select —</option>
                                        ${dsEntries.map(e => `<option value="${escapeHtmlLocal(e.id)}"${String(lkpObj.targetDatasourceId || "").toLowerCase() === e.id.toLowerCase() ? " selected" : ""}>${escapeHtmlLocal(e.label)}</option>`).join("")}
                                    </select>
                                </label>
                                <label class="form-field">
                                    <span>Target Table</span>
                                    <input id="cell-insp-lookup-table" type="text" value="${escapeHtmlLocal(lkpObj.targetTable || "")}" placeholder="Locations">
                                </label>
                            </div>
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Value Column</span>
                                    <input id="cell-insp-lookup-valcol" type="text" value="${escapeHtmlLocal(lkpObj.valueColumn || "")}" placeholder="id">
                                </label>
                                <label class="form-field">
                                    <span>Display Columns (comma-separated)</span>
                                    <input id="cell-insp-lookup-dispcols" type="text" value="${escapeHtmlLocal(lkpDispCols)}" placeholder="name, code">
                                </label>
                            </div>
                        </div>
                        <div class="${lkpMode === "CODE" ? "" : "hidden"}" data-lkp-panel="CODE" style="margin-top:6px;">
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Lookup Plugin Name</span>
                                    <input id="cell-insp-lookup-plugin" type="text" value="${escapeHtmlLocal(lkpObj.pluginName || "")}" placeholder="custom-lookup">
                                </label>
                                <label class="form-field">
                                    <span>Runtime</span>
                                    <select id="cell-insp-lookup-runtime">
                                        <option value=""${!lkpObj.runtime ? " selected" : ""}>Auto</option>
                                        <option value="jvm-inprocess"${lkpObj.runtime === "jvm-inprocess" ? " selected" : ""}>Java (In-Process)</option>
                                        <option value="jvm-container"${lkpObj.runtime === "jvm-container" ? " selected" : ""}>Java (Container)</option>
                                        <option value="python"${lkpObj.runtime === "python" ? " selected" : ""}>Python</option>
                                        <option value="js"${lkpObj.runtime === "js" ? " selected" : ""}>JavaScript / Node.js</option>
                                    </select>
                                </label>
                            </div>
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Git Repo (optional)</span>
                                    <input id="cell-insp-lookup-git-repo" type="text" value="${escapeHtmlLocal(lkpObj.gitRepo || "")}">
                                </label>
                                <label class="form-field">
                                    <span>Git Commit Hash</span>
                                    <input id="cell-insp-lookup-git-commit" type="text" value="${escapeHtmlLocal(lkpObj.gitCommitHash || "")}">
                                </label>
                            </div>
                        </div>
                        <div class="form-grid-toolbar" style="margin-top:6px;">
                            <button id="cell-insp-lookup-test-btn" type="button" class="btn-mini">Test Lookup</button>
                            <span id="cell-insp-lookup-preview" class="form-hint"></span>
                        </div>
                    </details>

                    <div class="form-insp-ctx${wType === "BUTTON" ? "" : " hidden"}" data-ctx-types="BUTTON">
                        <div class="form-grid">
                            <label class="form-field">
                                <span>Button Action</span>
                                <select id="cell-insp-btn-action">
                                    ${ACTION_TYPES.map(a => `<option value="${a}"${String(wp.action || "SUBMIT").toUpperCase() === a ? " selected" : ""}>${a}</option>`).join("")}
                                </select>
                            </label>
                            <label class="form-field">
                                <span>Variant</span>
                                <select id="cell-insp-btn-variant">
                                    <option value="primary"${(wp.variant || "primary") === "primary" ? " selected" : ""}>Primary</option>
                                    <option value="secondary"${wp.variant === "secondary" ? " selected" : ""}>Secondary</option>
                                    <option value="danger"${wp.variant === "danger" ? " selected" : ""}>Danger</option>
                                </select>
                            </label>
                        </div>
                        <div class="form-grid">
                            <label class="form-field">
                                <span>Endpoint Path / Target Form / URI</span>
                                <input id="cell-insp-btn-target" type="text" value="${escapeHtmlLocal(wp.endpointPath || wp.targetFormId || wp.targetUri || "")}" placeholder="/endpoints/quotes/{{sku}} or formId">
                            </label>
                            <label class="form-field">
                                <span>Set Fields JSON (for SET_FIELDS)</span>
                                <input id="cell-insp-btn-setfields" type="text" value="${escapeHtmlLocal(wp.setFields ? JSON.stringify(wp.setFields) : "")}" placeholder='{"status":"APPROVED"}'>
                            </label>
                        </div>
                        <label class="form-field">
                            <span>Code-Behind Handler (for CODE_BEHIND)</span>
                            <input id="cell-insp-btn-handler" type="text" value="${escapeHtmlLocal(wp.handlerName || "")}" placeholder="btnCalculate_Click">
                        </label>
                    </div>

                    <div class="form-insp-ctx${wType === "LABEL" ? "" : " hidden"}" data-ctx-types="LABEL">
                        <label class="form-field">
                            <span>Label Style</span>
                            <select id="cell-insp-lbl-style">
                                <option value=""${!wp.style ? " selected" : ""}>Normal</option>
                                <option value="h1"${wp.style === "h1" ? " selected" : ""}>Heading 1</option>
                                <option value="h2"${wp.style === "h2" ? " selected" : ""}>Heading 2</option>
                                <option value="subtitle"${wp.style === "subtitle" ? " selected" : ""}>Subtitle</option>
                                <option value="callout"${wp.style === "callout" ? " selected" : ""}>Callout</option>
                            </select>
                        </label>
                    </div>

                    <div class="form-insp-ctx${wType === "RATING" ? "" : " hidden"}" data-ctx-types="RATING">
                        <label class="form-field">
                            <span>Max Stars</span>
                            <input id="cell-insp-max-stars" type="number" min="1" max="10" value="${wp.maxStars ?? 5}">
                        </label>
                    </div>

                    <div class="form-insp-ctx${wType === "BADGE" ? "" : " hidden"}" data-ctx-types="BADGE">
                        <div class="form-grid">
                            <label class="form-field">
                                <span>Template (optional)</span>
                                <input id="cell-insp-badge-tmpl" type="text" value="${escapeHtmlLocal(wp.template || "")}" placeholder="{{status}}">
                            </label>
                            <label class="form-field">
                                <span>Color Map (<code>val:green|amber|red|blue</code>)</span>
                                <textarea id="cell-insp-badge-colors" rows="2" placeholder="OPEN:green&#10;CLOSED:red">${escapeHtmlLocal(colorMapText)}</textarea>
                            </label>
                        </div>
                    </div>

                    <div class="form-insp-ctx${wType === "PROGRESS" ? "" : " hidden"}" data-ctx-types="PROGRESS">
                        <div class="form-grid-3">
                            <label class="form-field">
                                <span>Formula (optional)</span>
                                <input id="cell-insp-prog-formula" type="text" value="${escapeHtmlLocal(wp.formula || "")}">
                            </label>
                            <label class="form-field">
                                <span>Min</span>
                                <input id="cell-insp-prog-min" type="number" value="${wp.min ?? 0}">
                            </label>
                            <label class="form-field">
                                <span>Max</span>
                                <input id="cell-insp-prog-max" type="number" value="${wp.max ?? 100}">
                            </label>
                        </div>
                    </div>

                    <div class="form-insp-ctx${wType === "UUID_INPUT" ? "" : " hidden"}" data-ctx-types="UUID_INPUT">
                        <label class="form-check">
                            <input id="cell-insp-uuid-autogen" type="checkbox"${wp.autoGenerate ? " checked" : ""}>
                            <span>Auto-generate UUID v4 on new records</span>
                        </label>
                    </div>
                </div>

                <details class="form-inspector-details">
                    <summary>Validation Constraints</summary>
                    <div class="form-grid-3" style="margin-top:6px;">
                        <label class="form-field"><span>Min Length</span><input id="cell-insp-val-minlen" type="number" min="0" value="${wv.minLength ?? ""}"></label>
                        <label class="form-field"><span>Max Length</span><input id="cell-insp-val-maxlen" type="number" min="0" value="${wv.maxLength ?? ""}"></label>
                        <label class="form-field"><span>Custom Type</span>
                            <select id="cell-insp-val-customtype">
                                <option value="">— None —</option>
                                ${customTypes.map(t => `<option value="${escapeHtmlLocal(t.name)}"${String(wv.customType || "").toUpperCase() === String(t.name).toUpperCase() ? " selected" : ""}>${escapeHtmlLocal(t.name)}</option>`).join("")}
                            </select>
                        </label>
                    </div>
                    <div class="form-grid-3">
                        <label class="form-field"><span>Min Value</span><input id="cell-insp-val-min" type="number" step="any" value="${wv.min ?? ""}"></label>
                        <label class="form-field"><span>Max Value</span><input id="cell-insp-val-max" type="number" step="any" value="${wv.max ?? ""}"></label>
                        <label class="form-field"><span>Step</span><input id="cell-insp-val-step" type="number" step="any" min="0.0001" value="${wv.step ?? ""}"></label>
                    </div>
                    <div class="form-grid">
                        <label class="form-field"><span>Regex Pattern</span><input id="cell-insp-val-pattern" type="text" value="${escapeHtmlLocal(wv.pattern || "")}"></label>
                        <label class="form-field"><span>Error Message</span><input id="cell-insp-val-msg" type="text" value="${escapeHtmlLocal(wv.message || "")}"></label>
                    </div>
                </details>

                <details class="form-inspector-details">
                    <summary>Conditional Rules</summary>
                    <div class="form-grid-3" style="margin-top:6px;">
                        <label class="form-field"><span>Visible When</span><input id="cell-insp-cond-visible" type="text" value="${escapeHtmlLocal(wp.visibleWhen || "")}" placeholder="status != 'CLOSED'"></label>
                        <label class="form-field"><span>Read-Only When</span><input id="cell-insp-cond-ro" type="text" value="${escapeHtmlLocal(wp.readOnlyWhen || "")}" placeholder="!$isNew"></label>
                        <label class="form-field"><span>Required When</span><input id="cell-insp-cond-req" type="text" value="${escapeHtmlLocal(wp.requiredWhen || "")}" placeholder="order_type == 'RESTOCK'"></label>
                    </div>
                </details>

                <details class="form-inspector-details">
                    <summary>Layout, Tooltip &amp; Advanced</summary>
                    <div class="form-grid" style="margin-top:6px;">
                        <label class="form-field">
                            <span>Horizontal Align</span>
                            <select id="cell-insp-align-h">
                                <option value="STRETCH"${(wa.horizontal || "STRETCH") === "STRETCH" ? " selected" : ""}>STRETCH</option>
                                <option value="LEFT"${wa.horizontal === "LEFT" ? " selected" : ""}>LEFT</option>
                                <option value="CENTER"${wa.horizontal === "CENTER" ? " selected" : ""}>CENTER</option>
                                <option value="RIGHT"${wa.horizontal === "RIGHT" ? " selected" : ""}>RIGHT</option>
                            </select>
                        </label>
                        <label class="form-field">
                            <span>Vertical Align</span>
                            <select id="cell-insp-align-v">
                                <option value="MIDDLE"${(wa.vertical || "MIDDLE") === "MIDDLE" ? " selected" : ""}>MIDDLE</option>
                                <option value="TOP"${wa.vertical === "TOP" ? " selected" : ""}>TOP</option>
                                <option value="BOTTOM"${wa.vertical === "BOTTOM" ? " selected" : ""}>BOTTOM</option>
                                <option value="STRETCH"${wa.vertical === "STRETCH" ? " selected" : ""}>STRETCH</option>
                            </select>
                        </label>
                    </div>
                    <div class="form-grid">
                        <label class="form-field"><span>Tooltip</span><input id="cell-insp-widget-tooltip" type="text" value="${escapeHtmlLocal(w.tooltip || "")}"></label>
                        <label class="form-field"><span>Widget ID</span><input id="cell-insp-widget-id" type="text" value="${escapeHtmlLocal(w.widgetId || "")}"></label>
                    </div>
                    <div class="form-grid">
                        <label class="form-check"><input id="cell-insp-widget-vis" type="checkbox"${w.visible !== false ? " checked" : ""}><span>Visible</span></label>
                        <label class="form-check"><input id="cell-insp-widget-hidelbl" type="checkbox"${wp.hideLabel ? " checked" : ""}><span>Hide inner label</span></label>
                    </div>
                    <label class="form-field">
                        <span>Properties JSON</span>
                        <textarea id="cell-insp-widget-props" class="spec-textarea" rows="2" spellcheck="false">${escapeHtmlLocal(JSON.stringify(wp))}</textarea>
                    </label>
                </details>
            </div>
            <div id="cell-insp-subform-fields" class="${kind === "SUBFORM" ? "" : "hidden"}">
                <div class="form-grid">
                    <label class="form-field">
                        <span>Predefined Subform</span>
                        <select id="cell-insp-subform-id">
                            <option value="">— Choose a predefined form —</option>
                            ${otherForms.map(f => `<option value="${escapeHtmlLocal(f.id)}"${String(sf.formId || "").toLowerCase() === String(f.id).toLowerCase() ? " selected" : ""}>${escapeHtmlLocal(f.title && f.title !== f.id ? `${f.title} (${f.id})` : f.id)}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field">
                        <span>Display Mode</span>
                        <select id="cell-insp-subform-mode">
                            <option value="SINGLE"${String(sf.displayMode || "SINGLE").toUpperCase() === "SINGLE" ? " selected" : ""}>Single Record Card</option>
                            <option value="TABULAR"${String(sf.displayMode || "").toUpperCase() === "TABULAR" ? " selected" : ""}>Tabular Editable Table</option>
                        </select>
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Title Override</span>
                        <input id="cell-insp-subform-title" type="text" value="${escapeHtmlLocal(sf.title || "")}">
                    </label>
                    <label class="form-field">
                        <span>Link Mode</span>
                        <select id="cell-insp-subform-link-mode">
                            <option value="NONE"${sfLinkMode === "NONE" ? " selected" : ""}>None (Show all records)</option>
                            <option value="FOREIGN_KEY"${sfLinkMode === "FOREIGN_KEY" ? " selected" : ""}>Foreign Key Relationship</option>
                            <option value="FIELD_MAPPING"${sfLinkMode === "FIELD_MAPPING" ? " selected" : ""}>Attribute Value Mapping</option>
                            <option value="PREDICATE"${sfLinkMode === "PREDICATE" ? " selected" : ""}>Restricting Predicate Expression</option>
                        </select>
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Datasource Override</span>
                        <input id="cell-insp-subform-ds" type="text" value="${escapeHtmlLocal(sf.datasourceId || "")}" placeholder="Optional datasourceId">
                    </label>
                    <label class="form-field">
                        <span>Table Override</span>
                        <input id="cell-insp-subform-tbl" type="text" value="${escapeHtmlLocal(sf.tableName || "")}" placeholder="Optional tableName">
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-check"><input id="cell-insp-subform-ro" type="checkbox"${sf.readOnly ? " checked" : ""}><span>Read-only subform</span></label>
                    <label class="form-check"><input id="cell-insp-subform-scroll" type="checkbox"${sf.scrollable !== false ? " checked" : ""}><span>Scrollable</span></label>
                </div>

                <datalist id="cell-insp-sf-parent-fields">${colOptionsDatalist}</datalist>
                <datalist id="cell-insp-sf-child-fields"></datalist>

                <div class="form-subform-restriction-box">
                    <div data-sf-panel="NONE" class="${sfLinkMode === "NONE" ? "" : "hidden"}">
                        <div class="form-hint">Shows all child records without filtering by the parent record.</div>
                    </div>

                    <div data-sf-panel="FOREIGN_KEY" class="${sfLinkMode === "FOREIGN_KEY" ? "" : "hidden"}">
                        <label class="form-field">
                            <span>Foreign Key Relationship</span>
                            <div class="input-action-row">
                                <select id="cell-insp-subform-fk-select">
                                    <option value="">Auto-detect FK to child table</option>
                                    ${sfLinkMode === "FOREIGN_KEY" && sfHasInitFk
                                        ? `<option value="__saved__" data-fk-name="${escapeHtmlLocal(sf.foreignKeyName || "")}" data-mappings="${escapeHtmlLocal(sfInitFkMappingsJson)}" selected>${escapeHtmlLocal(sfInitFkLabel)}</option>`
                                        : ""}
                                </select>
                                <button id="cell-insp-subform-autofk" type="button" class="btn-mini" title="Auto-detect FK relationship with child table">Auto FK</button>
                            </div>
                        </label>
                        <div id="cell-insp-subform-fk-summary" class="form-hint"></div>
                    </div>

                    <div data-sf-panel="FIELD_MAPPING" class="${sfLinkMode === "FIELD_MAPPING" ? "" : "hidden"}">
                        <div class="subpanel-header-row">
                            <span class="form-hint">Map parent fields to child columns (or View <code>param.&lt;name&gt;</code>)</span>
                            <div class="inline-actions">
                                <button id="cell-insp-subform-autofill-fk-map-btn" type="button" class="btn-mini" title="Pre-fill rows from detected FK">Fill from FK</button>
                                <button id="cell-insp-subform-add-mapping-btn" type="button" class="btn-mini">+ Add Mapping</button>
                            </div>
                        </div>
                        <div id="cell-insp-subform-mapping-rows" class="form-subform-mapping-list"></div>
                        <input id="cell-insp-subform-map" type="hidden" value="${escapeHtmlLocal(sfInitFkMappingsJson)}">
                    </div>

                    <div data-sf-panel="PREDICATE" class="${sfLinkMode === "PREDICATE" ? "" : "hidden"}">
                        <label class="form-field">
                            <span>Restricting Predicate Expression</span>
                            <textarea id="cell-insp-subform-predicate" class="spec-textarea" rows="3" spellcheck="false" placeholder="e.g. order_id == $parent.id && quantity >= 2">${escapeHtmlLocal(sfLinkMode === "PREDICATE" ? (sf.predicate || "") : "")}</textarea>
                        </label>
                        <div class="form-hint">Child fields use <code>column</code> or <code>[Col Name]</code>; parent fields use <code>$parent.column</code>, <code>$parent.[Col]</code>, or <code>PARENT('column')</code>. Supports <code>==</code>, <code>!=</code>, <code>&lt;</code>, <code>&lt;=</code>, <code>&gt;</code>, <code>&gt;=</code>, <code>&amp;&amp;</code>/<code>AND</code>, <code>||</code>/<code>OR</code>, <code>IN</code>, <code>LIKE</code>, <code>IS [NOT] NULL</code>, <code>CONTAINS</code>.</div>
                        <div id="cell-insp-sf-pred-chips" class="form-subform-chips"></div>
                    </div>

                    <details id="cell-insp-subform-extra-pred-details" class="form-inspector-details${(sfLinkMode === "FOREIGN_KEY" || sfLinkMode === "FIELD_MAPPING") ? "" : " hidden"}"${sfLinkMode !== "PREDICATE" && sf.predicate ? " open" : ""}>
                        <summary>Optional Additional Predicate Filter</summary>
                        <label class="form-field" style="margin-top:6px;">
                            <span>Extra Filter Predicate</span>
                            <textarea id="cell-insp-subform-extra-predicate" class="spec-textarea" rows="2" spellcheck="false" placeholder="Optional extra filter, e.g. quantity > 1 && price <= $parent.budget">${escapeHtmlLocal(sfLinkMode !== "PREDICATE" ? (sf.predicate || "") : "")}</textarea>
                        </label>
                    </details>

                    <div class="form-subform-test-row">
                        <button id="cell-insp-subform-test-btn" type="button" class="btn-mini">Test Restriction</button>
                        <span id="cell-insp-subform-test-result" class="form-subform-test-result form-hint"></span>
                    </div>
                </div>
            </div>
            <div class="modal-inline-actions">
                <button id="cell-insp-apply-btn" type="button" class="btn btn-secondary">Apply Cell</button>
            </div>
        `;

        const kindSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-kind"));
        const widgetTypeSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-widget-type"));
        const sfLinkModeSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-subform-link-mode"));
        const sfMappingRowsHost = document.getElementById("cell-insp-subform-mapping-rows");

        const syncMappingJsonHidden = () => {
            const hidden = /** @type {HTMLInputElement | null} */ (document.getElementById("cell-insp-subform-map"));
            if (!hidden || !sfMappingRowsHost) return;
            const out = {};
            sfMappingRowsHost.querySelectorAll(".form-subform-mapping-row").forEach(rowEl => {
                const p = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-sf-map-parent"))?.value || "").trim();
                const cField = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-sf-map-child"))?.value || "").trim();
                if (p && cField) out[p] = cField;
            });
            hidden.value = JSON.stringify(out);
        };

        const addMappingRow = (parentVal = "", childVal = "", { focus = false } = {}) => {
            if (!sfMappingRowsHost) return;
            const row = this.createSubformMappingRow(
                parentVal,
                childVal,
                () => {
                    syncMappingJsonHidden();
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                },
                () => {
                    syncMappingJsonHidden();
                    if (sfMappingRowsHost.children.length === 0) {
                        addMappingRow("", "");
                    }
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                }
            );
            sfMappingRowsHost.appendChild(row);
            syncMappingJsonHidden();
            if (focus) {
                row.querySelector(".cell-insp-sf-map-parent")?.focus();
            }
        };

        if (sfMappingRowsHost) {
            const existingEntries = Object.entries(sf.fieldMappings || {});
            if (existingEntries.length > 0) {
                for (const [pKey, cVal] of existingEntries) {
                    addMappingRow(pKey, cVal);
                }
            } else {
                addMappingRow("", "");
            }
        }

        const updateSubformPanels = () => {
            const curMode = String(sfLinkModeSel?.value || "NONE").toUpperCase();
            inspector.querySelectorAll("[data-sf-panel]").forEach(panel => {
                panel.classList.toggle("hidden", panel.getAttribute("data-sf-panel") !== curMode);
            });
            const extraDet = document.getElementById("cell-insp-subform-extra-pred-details");
            if (extraDet) {
                extraDet.classList.toggle("hidden", curMode !== "FOREIGN_KEY" && curMode !== "FIELD_MAPPING");
            }
            const testResult = document.getElementById("cell-insp-subform-test-result");
            if (testResult) {
                testResult.className = "form-subform-test-result form-hint";
                testResult.textContent = "";
            }
        };

        let subformMetaSeq = 0;
        const refreshSubformMetadata = async ({ preferAutoFk = false } = {}) => {
            const seq = ++subformMetaSeq;
            const curSfId = (document.getElementById("cell-insp-subform-id")?.value || "").trim();
            const curDs = (document.getElementById("cell-insp-subform-ds")?.value || "").trim();
            const curTbl = (document.getElementById("cell-insp-subform-tbl")?.value || "").trim();
            const targetForm = otherForms.find(f => String(f.id).toLowerCase() === curSfId.toLowerCase()) || null;
            const childDsId = curDs || targetForm?.datasourceId || null;
            const childTbl = curTbl || targetForm?.tableName || null;

            const [rels, childFields] = await Promise.all([
                this.fetchSubformRelationshipsForInspector(d.datasourceId, d.tableName, childDsId, childTbl),
                this.fetchSubformChildFieldsForInspector(childDsId, childTbl, targetForm)
            ]);
            if (seq !== subformMetaSeq || !inspector.isConnected) return;

            const childDatalist = document.getElementById("cell-insp-sf-child-fields");
            if (childDatalist) {
                childDatalist.innerHTML = childFields
                    .map(f => `<option value="${escapeHtmlLocal(f)}"></option>`)
                    .join("");
            }

            const chipsHost = document.getElementById("cell-insp-sf-pred-chips");
            if (chipsHost) {
                chipsHost.innerHTML = "";
                const insertChip = (token) => {
                    const extraArea = /** @type {HTMLTextAreaElement | null} */ (document.getElementById("cell-insp-subform-extra-predicate"));
                    const predArea = /** @type {HTMLTextAreaElement | null} */ (document.getElementById("cell-insp-subform-predicate"));
                    const curMode = String(sfLinkModeSel?.value || "NONE").toUpperCase();
                    const area = (curMode === "PREDICATE" || document.activeElement === predArea) ? predArea : extraArea;
                    if (!area) return;
                    const start = area.selectionStart ?? area.value.length;
                    const end = area.selectionEnd ?? area.value.length;
                    const before = area.value.slice(0, start);
                    const after = area.value.slice(end);
                    const needsLeadingSpace = before.length > 0 && !/[\s(]$/.test(before);
                    const inserted = `${needsLeadingSpace ? " " : ""}${token}`;
                    area.value = `${before}${inserted}${after}`;
                    const nextPos = before.length + inserted.length;
                    area.focus();
                    area.setSelectionRange(nextPos, nextPos);
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                };
                for (const col of this.editorState.boundColumns.slice(0, 6)) {
                    const token = formatPredicateIdent("$parent.", col.name);
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "form-subform-chip is-parent";
                    btn.textContent = `+ ${token}`;
                    btn.addEventListener("click", () => insertChip(token));
                    chipsHost.appendChild(btn);
                }
                for (const cf of childFields.filter(f => !f.startsWith("param.")).slice(0, 6)) {
                    const token = formatPredicateIdent("", cf);
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "form-subform-chip is-child";
                    btn.textContent = `+ ${token}`;
                    btn.addEventListener("click", () => insertChip(token));
                    chipsHost.appendChild(btn);
                }
            }

            const fkSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-subform-fk-select"));
            const fkSummary = document.getElementById("cell-insp-subform-fk-summary");
            if (fkSel) {
                const prevOpt = fkSel.selectedIndex >= 0 ? fkSel.options[fkSel.selectedIndex] : null;
                const prevFkName = prevOpt?.dataset?.fkName || "";
                const prevMappingsJson = prevOpt?.dataset?.mappings || sfInitFkMappingsJson;
                fkSel.innerHTML = "";
                const autoOpt = document.createElement("option");
                autoOpt.value = "";
                autoOpt.textContent = rels.length > 0
                    ? "Auto-detect FK to child table"
                    : "No foreign key found — use Attribute Mapping or Predicate";
                fkSel.appendChild(autoOpt);

                let matchedIdx = -1;
                rels.forEach((rel, idx) => {
                    const opt = document.createElement("option");
                    const mapEntries = Object.entries(rel.fieldMappings || {});
                    const mapStr = mapEntries.map(([p, cCol]) => `${p} → ${cCol}`).join(", ");
                    const dirTag = rel.direction === "PARENT_REFERENCES_CHILD"
                        ? "Parent FK"
                        : (rel.direction === "SELF_REFERENCE" ? "Self FK" : "Child FK");
                    const fkLabel = rel.foreignKeyName ? `${rel.foreignKeyName}: ` : "";
                    opt.value = `fk:${idx}`;
                    opt.dataset.fkName = rel.foreignKeyName || "";
                    opt.dataset.mappings = JSON.stringify(rel.fieldMappings || {});
                    opt.dataset.direction = rel.direction || "";
                    opt.textContent = `${fkLabel}${mapStr} (${dirTag})`;
                    fkSel.appendChild(opt);

                    if (preferAutoFk && idx === 0) {
                        matchedIdx = idx + 1;
                    } else if (prevFkName && rel.foreignKeyName && rel.foreignKeyName.toLowerCase() === prevFkName.toLowerCase()) {
                        matchedIdx = idx + 1;
                    } else if (matchedIdx < 0 && prevMappingsJson && prevMappingsJson !== "{}" && opt.dataset.mappings === prevMappingsJson) {
                        matchedIdx = idx + 1;
                    }
                });
                if (matchedIdx >= 0) {
                    fkSel.selectedIndex = matchedIdx;
                } else if (preferAutoFk && rels.length > 0) {
                    fkSel.selectedIndex = 1;
                }
                const updateFkSummary = () => {
                    if (!fkSummary) return;
                    const chosen = fkSel.selectedIndex >= 0 ? fkSel.options[fkSel.selectedIndex] : null;
                    if (chosen && chosen.value) {
                        fkSummary.textContent = `Active FK link: ${chosen.textContent}`;
                    } else if (rels.length > 0) {
                        fkSummary.textContent = `${rels.length} FK relationship(s) detected. Will auto-match at runtime.`;
                    } else if (childTbl) {
                        fkSummary.textContent = `No declared FK between ${d.tableName || "parent"} and ${childTbl}.`;
                    } else {
                        fkSummary.textContent = "Bind both parent and child forms to tables to discover FKs.";
                    }
                };
                updateFkSummary();
                fkSel.onchange = () => {
                    updateFkSummary();
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                };
                if (preferAutoFk && rels.length > 0) {
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                }
            }
        };

        const updateContextualSections = () => {
            const curType = String(widgetTypeSel?.value || "TEXT_INPUT").toUpperCase();
            inspector.querySelectorAll("[data-ctx-types]").forEach(sec => {
                const list = (sec.getAttribute("data-ctx-types") || "").split(/\s+/);
                sec.classList.toggle("hidden", !list.includes(curType));
            });
        };

        kindSel?.addEventListener("change", () => {
            setElementClass(document.getElementById("cell-insp-widget-fields"), "hidden", kindSel.value !== "WIDGET");
            setElementClass(document.getElementById("cell-insp-subform-fields"), "hidden", kindSel.value !== "SUBFORM");
            if (kindSel.value === "SUBFORM") {
                void refreshSubformMetadata();
            } else if (kindSel.value === "EMPTY") {
                this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
            }
        });
        sfLinkModeSel?.addEventListener("change", () => {
            updateSubformPanels();
            const curMode = String(sfLinkModeSel.value || "NONE").toUpperCase();
            if (curMode === "FOREIGN_KEY") {
                const fkSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-subform-fk-select"));
                if (fkSel && fkSel.options.length > 1 && !fkSel.value) {
                    fkSel.selectedIndex = 1;
                    fkSel.dispatchEvent(new Event("change"));
                    return;
                }
            }
            this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
        });
        document.getElementById("cell-insp-subform-id")?.addEventListener("change", () => {
            void refreshSubformMetadata({ preferAutoFk: String(sfLinkModeSel?.value || "").toUpperCase() === "FOREIGN_KEY" });
        });
        document.getElementById("cell-insp-subform-ds")?.addEventListener("change", () => {
            void refreshSubformMetadata();
        });
        document.getElementById("cell-insp-subform-tbl")?.addEventListener("change", () => {
            void refreshSubformMetadata();
        });

        const updateLookupPanels = () => {
            const curMode = String(document.getElementById("cell-insp-lookup-mode")?.value || "AUTO").toUpperCase();
            inspector.querySelectorAll("[data-lkp-panel]").forEach(panel => {
                panel.classList.toggle("hidden", panel.getAttribute("data-lkp-panel") !== curMode);
            });
        };
        document.getElementById("cell-insp-lookup-mode")?.addEventListener("change", () => {
            updateLookupPanels();
        });
        document.getElementById("cell-insp-lookup-test-btn")?.addEventListener("click", () => {
            void (async () => {
                this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                const previewEl = document.getElementById("cell-insp-lookup-preview");
                const updatedCell = (this.editorState.draft.cells || []).find(cell => cell.row === r && cell.column === c);
                const updatedWidget = updatedCell?.widget;
                if (!updatedWidget) return;
                const opts = await this.resolveWidgetLookupOptions(
                    updatedWidget,
                    { form: this.editorState.draft, schema: this.editorState.boundSchema, values: {}, lookupCache: {} },
                    this.editorState.boundSchema
                );
                if (previewEl) {
                    previewEl.textContent = opts.length === 0
                        ? "0 options returned."
                        : `${opts.length} option(s): ${opts.slice(0, 4).map(o => o.label || o.value).join(", ")}${opts.length > 4 ? "…" : ""}`;
                }
            })();
        });

        widgetTypeSel?.addEventListener("change", () => {
            updateContextualSections();
            this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
        });

        document.getElementById("cell-insp-copy-btn")?.addEventListener("click", () => {
            this.copySelectedCell();
            this.renderCellInspector();
        });
        document.getElementById("cell-insp-paste-btn")?.addEventListener("click", () => this.pasteToSelectedCell());
        document.getElementById("cell-insp-clear-btn")?.addEventListener("click", () => {
            this.pushUndoSnapshot();
            this.removeCellFromDraft(r, c);
            this.renderDesigner();
        });
        document.getElementById("cell-insp-subform-autofk")?.addEventListener("click", () => {
            void refreshSubformMetadata({ preferAutoFk: true });
        });
        document.getElementById("cell-insp-subform-add-mapping-btn")?.addEventListener("click", () => {
            addMappingRow("", "", { focus: true });
        });
        document.getElementById("cell-insp-subform-autofill-fk-map-btn")?.addEventListener("click", () => {
            void (async () => {
                const curSfId = (document.getElementById("cell-insp-subform-id")?.value || "").trim();
                const curDs = (document.getElementById("cell-insp-subform-ds")?.value || "").trim();
                const curTbl = (document.getElementById("cell-insp-subform-tbl")?.value || "").trim();
                const targetForm = otherForms.find(f => String(f.id).toLowerCase() === curSfId.toLowerCase()) || null;
                const rels = await this.fetchSubformRelationshipsForInspector(
                    d.datasourceId, d.tableName, curDs || targetForm?.datasourceId, curTbl || targetForm?.tableName
                );
                if (rels.length > 0 && sfMappingRowsHost) {
                    sfMappingRowsHost.innerHTML = "";
                    for (const [pKey, cVal] of Object.entries(rels[0].fieldMappings || {})) {
                        addMappingRow(pKey, cVal);
                    }
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                }
            })();
        });
        document.getElementById("cell-insp-subform-test-btn")?.addEventListener("click", () => {
            void this.testSubformRestrictionFromInspector(r, c);
        });

        if (kind === "SUBFORM") {
            void refreshSubformMetadata();
        }

        // Live silent auto-apply on change without rebuilding inspector (preserves typing focus)
        inspector.querySelectorAll("input, select, textarea").forEach(ctrl => {
            if (ctrl.id === "cell-insp-kind"
                || ctrl.id === "cell-insp-widget-type"
                || ctrl.id === "cell-insp-subform-link-mode"
                || ctrl.id === "cell-insp-subform-fk-select"
                || ctrl.classList.contains("cell-insp-sf-map-parent")
                || ctrl.classList.contains("cell-insp-sf-map-child")) {
                return;
            }
            ctrl.addEventListener("change", () => {
                this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
            });
        });

        document.getElementById("cell-insp-apply-btn")?.addEventListener("click", () => {
            this.applyInspectorToDraft(r, c, { silent: false, rerenderInspector: true });
        });
    }

    createSubformMappingRow(parentVal, childVal, onChange, onRemove) {
        const row = document.createElement("div");
        row.className = "form-subform-mapping-row";

        const parentInp = document.createElement("input");
        parentInp.type = "text";
        parentInp.className = "cell-insp-sf-map-parent";
        parentInp.setAttribute("list", "cell-insp-sf-parent-fields");
        parentInp.placeholder = "Parent field";
        parentInp.value = parentVal || "";

        const arrow = document.createElement("span");
        arrow.className = "form-subform-map-arrow";
        arrow.textContent = "→";

        const childInp = document.createElement("input");
        childInp.type = "text";
        childInp.className = "cell-insp-sf-map-child";
        childInp.setAttribute("list", "cell-insp-sf-child-fields");
        childInp.placeholder = "Child field or param.<name>";
        childInp.value = childVal || "";

        const removeBtn = document.createElement("button");
        removeBtn.type = "button";
        removeBtn.className = "btn-mini cell-insp-sf-map-remove";
        removeBtn.title = "Remove mapping row";
        removeBtn.textContent = "×";

        parentInp.addEventListener("change", onChange);
        childInp.addEventListener("change", onChange);
        removeBtn.addEventListener("click", () => {
            row.remove();
            onRemove();
        });

        row.append(parentInp, arrow, childInp, removeBtn);
        return row;
    }

    async fetchSubformRelationshipsForInspector(parentDs, parentTbl, childDs, childTbl) {
        if (!parentDs || !parentTbl) return [];
        const key = `${parentDs}|${parentTbl}|${childDs || ""}|${childTbl || ""}`.toLowerCase();
        const cached = this.editorState.subformRelationshipsCache[key];
        if (cached) return cached;

        if (!childDs && !childTbl) {
            return this.editorState.allRelationships || [];
        }
        const qs = new URLSearchParams({ datasourceId: parentDs, tableName: parentTbl });
        if (childDs) qs.set("childDatasourceId", childDs);
        if (childTbl) qs.set("childTableName", childTbl);
        const res = await this.deps.apiJson(`/api/v1/forms/related-tables?${qs.toString()}`, {
            skipDisconnectModal: true,
            isMutation: false
        });
        const rels = res.ok && Array.isArray(res.data?.relationships) ? res.data.relationships : [];
        this.editorState.subformRelationshipsCache[key] = rels;
        return rels;
    }

    async fetchSubformChildFieldsForInspector(childDs, childTbl, sfObj) {
        const fields = [];
        const seen = new Set();
        const pushField = (name) => {
            const trimmed = String(name || "").trim();
            if (trimmed && !seen.has(trimmed.toLowerCase())) {
                seen.add(trimmed.toLowerCase());
                fields.push(trimmed);
            }
        };
        if (childDs && childTbl) {
            const key = `${childDs}|${childTbl}`.toLowerCase();
            let schema = this.editorState.subformSchemas[key];
            if (!schema) {
                const paths = resolveDatasourceApiPaths(childDs, childTbl);
                if (paths) {
                    const res = await this.deps.apiJson(paths.schemaUrl, { skipDisconnectModal: true, isMutation: false });
                    if (res.ok && res.data) {
                        schema = res.data;
                        this.editorState.subformSchemas[key] = schema;
                    }
                }
            }
            for (const col of schema?.columns || []) {
                pushField(col.name);
            }
            for (const p of schema?.parameters || []) {
                if (p?.name) pushField(`param.${p.name}`);
            }
        }
        if (sfObj?.viewParameters && typeof sfObj.viewParameters === "object") {
            for (const k of Object.keys(sfObj.viewParameters)) {
                pushField(`param.${k}`);
            }
        }
        return fields;
    }

    buildSubformSpecFromInspector({ silent = true } = {}) {
        const subformId = (document.getElementById("cell-insp-subform-id")?.value || "").trim();
        if (!subformId) {
            if (!silent) this.setEditorError("Select a predefined form for the subform cell.");
            return null;
        }
        const linkMode = String(document.getElementById("cell-insp-subform-link-mode")?.value || "NONE").trim().toUpperCase();
        const dsOverride = (document.getElementById("cell-insp-subform-ds")?.value || "").trim() || null;
        const tblOverride = (document.getElementById("cell-insp-subform-tbl")?.value || "").trim() || null;
        const titleOverride = (document.getElementById("cell-insp-subform-title")?.value || "").trim() || null;
        const readOnly = Boolean(document.getElementById("cell-insp-subform-ro")?.checked);
        const scrollable = Boolean(document.getElementById("cell-insp-subform-scroll")?.checked);
        const displayMode = document.getElementById("cell-insp-subform-mode")?.value || "SINGLE";

        let foreignKeyName = null;
        let fieldMappings = {};
        let predicate = null;

        if (linkMode === "FOREIGN_KEY") {
            const fkSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-subform-fk-select"));
            const opt = fkSel && fkSel.selectedIndex >= 0 ? fkSel.options[fkSel.selectedIndex] : null;
            if (opt && opt.value) {
                foreignKeyName = opt.dataset.fkName || null;
                if (opt.dataset.mappings) {
                    try {
                        fieldMappings = JSON.parse(opt.dataset.mappings);
                    } catch {
                        fieldMappings = {};
                    }
                }
            }
            const extraPred = (document.getElementById("cell-insp-subform-extra-predicate")?.value || "").trim();
            predicate = extraPred || null;
        } else if (linkMode === "FIELD_MAPPING") {
            const rows = document.querySelectorAll("#cell-insp-subform-mapping-rows .form-subform-mapping-row");
            rows.forEach(rowEl => {
                const p = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-sf-map-parent"))?.value || "").trim();
                const cField = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-sf-map-child"))?.value || "").trim();
                if (p && cField) {
                    fieldMappings[p] = cField;
                }
            });
            const extraPred = (document.getElementById("cell-insp-subform-extra-predicate")?.value || "").trim();
            predicate = extraPred || null;
        } else if (linkMode === "PREDICATE") {
            predicate = (document.getElementById("cell-insp-subform-predicate")?.value || "").trim() || null;
            if (!silent && !predicate) {
                this.setEditorError("Enter a restricting predicate expression.");
                return null;
            }
        }

        return {
            formId: subformId,
            title: titleOverride,
            datasourceId: dsOverride,
            tableName: tblOverride,
            linkMode,
            foreignKeyName,
            fieldMappings,
            predicate,
            readOnly,
            scrollable,
            displayMode
        };
    }

    async testSubformRestrictionFromInspector(r, c) {
        const resultEl = document.getElementById("cell-insp-subform-test-result");
        const setTestResult = (cls, msg) => {
            if (!resultEl) return;
            resultEl.className = `form-subform-test-result inline-status ${cls}`;
            resultEl.textContent = msg;
        };

        const spec = this.buildSubformSpecFromInspector({ silent: false });
        if (!spec) {
            setTestResult("error", "Configure subform ID and restriction first.");
            return;
        }
        this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });

        const draft = this.editorState.draft;
        let sampleParent = this.editorState.previewValues || this.editorState.previewRowSample || null;
        if (!sampleParent && draft.datasourceId && draft.tableName) {
            const paths = resolveDatasourceApiPaths(draft.datasourceId, draft.tableName);
            if (paths) {
                const rowRes = await this.deps.apiJson(`${paths.rowsUrl}?limit=1`, { skipDisconnectModal: true, isMutation: false });
                if (rowRes.ok && Array.isArray(rowRes.data?.rows) && rowRes.data.rows.length > 0) {
                    sampleParent = rowRes.data.rows[0];
                    this.editorState.previewRowSample = sampleParent;
                }
            }
        }

        setTestResult("info", "Testing…");
        const res = await this.deps.apiJson("/api/v1/forms/subforms/query", {
            method: "POST",
            body: JSON.stringify({
                parentFormId: draft.id || null,
                parentDatasourceId: draft.datasourceId || null,
                parentTableName: draft.tableName || null,
                subform: spec,
                parentValues: sampleParent || {},
                isNewParent: !sampleParent,
                limit: 20,
                offset: 0
            }),
            skipDisconnectModal: true,
            isMutation: false
        });
        if (!res.ok) {
            setTestResult("error", res.data?.error || this.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const data = res.data || {};
        if (data.waitingForParent) {
            setTestResult("warn", data.waitingReason || "Waiting for parent values.");
            return;
        }
        const count = data.totalCount ?? (Array.isArray(data.rows) ? data.rows.length : 0);
        const refVals = (data.referencedParentFields || [])
            .map(pf => `${pf}=${sampleParent?.[pf] ?? "null"}`)
            .slice(0, 3)
            .join(", ");
        setTestResult("ok", `Matched ${count} row(s)${refVals ? ` (${refVals})` : ""}`);
    }

    removeCellFromDraft(r, c) {
        this.editorState.draft.cells = (this.editorState.draft.cells || [])
            .filter(cell => !(cell.row === r && cell.column === c));
    }

    applyInspectorToDraft(r, c, { silent = false, rerenderInspector = true } = {}) {
        if (!silent) this.setEditorError(null);
        const kind = document.getElementById("cell-insp-kind")?.value || "EMPTY";
        const rowSpan = Math.max(1, Number(document.getElementById("cell-insp-rowspan")?.value || 1));
        const colSpan = Math.max(1, Number(document.getElementById("cell-insp-colspan")?.value || 1));
        const d = this.editorState.draft;

        if (r + rowSpan > d.rows.length || c + colSpan > d.columns.length) {
            if (!silent) this.setEditorError("Cell span exceeds current grid dimensions.");
            return;
        }
        for (const other of d.cells || []) {
            if (other.row === r && other.column === c) continue;
            const ors = Math.max(1, Number(other.rowSpan || 1));
            const ocs = Math.max(1, Number(other.colSpan || 1));
            const overlapR = r < other.row + ors && r + rowSpan > other.row;
            const overlapC = c < other.column + ocs && c + colSpan > other.column;
            if (overlapR && overlapC) {
                if (!silent) this.setEditorError(`Cell span overlaps existing cell at (${other.row}, ${other.column}).`);
                return;
            }
        }

        if (kind === "EMPTY") {
            if (!silent) this.pushUndoSnapshot();
            this.removeCellFromDraft(r, c);
            if (rowSpan > 1 || colSpan > 1) {
                d.cells.push({ row: r, column: c, rowSpan, colSpan, contentKind: "EMPTY" });
            }
            if (rerenderInspector) this.renderDesigner();
            else {
                this.renderGridCanvas();
                this.updateSelectionToolbar();
            }
            return;
        }

        if (kind === "WIDGET") {
            const widgetType = document.getElementById("cell-insp-widget-type")?.value || "TEXT_INPUT";
            const label = (document.getElementById("cell-insp-widget-label")?.value || "").trim() || null;
            const fieldName = (document.getElementById("cell-insp-widget-field")?.value || "").trim() || null;
            const placeholder = document.getElementById("cell-insp-widget-placeholder")?.value || null;
            const defRaw = document.getElementById("cell-insp-widget-default")?.value ?? "";
            const defaultValue = defRaw === "" ? null : defRaw;
            const options = parseWidgetOptionsText(document.getElementById("cell-insp-widget-options")?.value || "");

            let properties = {};
            try {
                const rawProps = (document.getElementById("cell-insp-widget-props")?.value || "").trim();
                properties = rawProps ? JSON.parse(rawProps) : {};
            } catch (err) {
                if (!silent) this.setEditorError(`Invalid widget properties JSON: ${err.message}`);
                return;
            }

            // Merge structured contextual properties cleanly
            const setOptStr = (elId, key) => {
                const el = document.getElementById(elId);
                if (!el) return;
                const val = el.value.trim();
                if (val) properties[key] = val;
                else delete properties[key];
            };
            const setOptNum = (elId, key) => {
                const el = document.getElementById(elId);
                if (!el) return;
                const val = el.value.trim();
                if (val !== "" && !Number.isNaN(Number(val))) properties[key] = Number(val);
                else delete properties[key];
            };

            if (widgetType === "LABEL") {
                if (label) properties.text = label;
                setOptStr("cell-insp-lbl-style", "style");
            }
            if (widgetType === "COMPUTED") {
                setOptStr("cell-insp-formula", "formula");
                setOptStr("cell-insp-fmt", "format");
                setOptNum("cell-insp-decimals", "decimals");
                const sym = document.getElementById("cell-insp-currency")?.value.trim();
                if (sym) {
                    if (properties.format === "currency") properties.currencySymbol = sym;
                    else properties.prefix = sym;
                } else {
                    delete properties.currencySymbol;
                    delete properties.prefix;
                }
            }
            let lookup = null;
            if (isFieldWidgetBindable(widgetType)) {
                const lkpMode = String(document.getElementById("cell-insp-lookup-mode")?.value || "AUTO").toUpperCase();
                const allowCustom = Boolean(document.getElementById("cell-insp-lookup-allow-custom")?.checked);
                delete properties.lookupDatasourceId;
                delete properties.lookupTableName;
                delete properties.lookupValueColumn;
                delete properties.lookupLabelColumn;
                if (lkpMode === "AUTO") {
                    if (allowCustom) {
                        lookup = { sourceType: "AUTO", allowCustomValue: true };
                    }
                    if (widgetType === "LOOKUP") properties.autoLookup = true;
                } else if (lkpMode === "NONE") {
                    delete properties.autoLookup;
                    lookup = { sourceType: "NONE", allowCustomValue: allowCustom };
                } else if (lkpMode === "STATIC") {
                    delete properties.autoLookup;
                    const staticOpts = parseWidgetOptionsText(document.getElementById("cell-insp-lookup-static")?.value || "");
                    lookup = { sourceType: "STATIC", allowCustomValue: allowCustom, staticOptions: staticOpts };
                } else if (lkpMode === "TABLE") {
                    delete properties.autoLookup;
                    const dispColsRaw = (document.getElementById("cell-insp-lookup-dispcols")?.value || "")
                        .split(",").map(s => s.trim()).filter(Boolean);
                    lookup = {
                        sourceType: "TABLE",
                        allowCustomValue: allowCustom,
                        targetDatasourceId: (document.getElementById("cell-insp-lookup-ds")?.value || "").trim() || null,
                        targetTable: (document.getElementById("cell-insp-lookup-table")?.value || "").trim() || null,
                        valueColumn: (document.getElementById("cell-insp-lookup-valcol")?.value || "").trim() || null,
                        displayColumns: dispColsRaw
                    };
                } else if (lkpMode === "CODE") {
                    delete properties.autoLookup;
                    lookup = {
                        sourceType: "CODE",
                        allowCustomValue: allowCustom,
                        pluginName: (document.getElementById("cell-insp-lookup-plugin")?.value || "").trim() || null,
                        runtime: (document.getElementById("cell-insp-lookup-runtime")?.value || "").trim() || null,
                        gitRepo: (document.getElementById("cell-insp-lookup-git-repo")?.value || "").trim() || null,
                        gitCommitHash: (document.getElementById("cell-insp-lookup-git-commit")?.value || "").trim() || null
                    };
                }
            }
            if (widgetType === "BUTTON") {
                const act = document.getElementById("cell-insp-btn-action")?.value || "SUBMIT";
                properties.action = act;
                setOptStr("cell-insp-btn-variant", "variant");
                const tgt = document.getElementById("cell-insp-btn-target")?.value.trim() || "";
                if (act === "CALL_ENDPOINT") { if (tgt) properties.endpointPath = tgt; }
                else if (act === "OPEN_FORM") { if (tgt) properties.targetFormId = tgt; }
                else if (act === "OPEN_URI") { if (tgt) properties.targetUri = tgt; }
                setOptStr("cell-insp-btn-handler", "handlerName");
                const sfRaw = document.getElementById("cell-insp-btn-setfields")?.value.trim();
                if (sfRaw) {
                    try { properties.setFields = JSON.parse(sfRaw); } catch { /* ignore until valid */ }
                } else {
                    delete properties.setFields;
                }
            }
            if (widgetType === "RATING") {
                setOptNum("cell-insp-max-stars", "maxStars");
            }
            if (widgetType === "BADGE") {
                setOptStr("cell-insp-badge-tmpl", "template");
                const cm = parseKeyValueLines(document.getElementById("cell-insp-badge-colors")?.value || "");
                if (Object.keys(cm).length > 0) properties.colorMap = cm;
                else delete properties.colorMap;
            }
            if (widgetType === "PROGRESS") {
                setOptStr("cell-insp-prog-formula", "formula");
                setOptNum("cell-insp-prog-min", "min");
                setOptNum("cell-insp-prog-max", "max");
            }
            if (widgetType === "UUID_INPUT") {
                const ag = document.getElementById("cell-insp-uuid-autogen")?.checked;
                if (ag) properties.autoGenerate = true;
                else delete properties.autoGenerate;
            }

            setOptStr("cell-insp-cond-visible", "visibleWhen");
            setOptStr("cell-insp-cond-ro", "readOnlyWhen");
            setOptStr("cell-insp-cond-req", "requiredWhen");
            const hideLbl = document.getElementById("cell-insp-widget-hidelbl")?.checked;
            if (hideLbl) properties.hideLabel = true;
            else delete properties.hideLabel;

            // Validation object
            const readIntOrNull = (id) => {
                const v = document.getElementById(id)?.value?.trim();
                return v === "" || v == null ? null : Math.trunc(Number(v));
            };
            const readNumOrNull = (id) => {
                const v = document.getElementById(id)?.value?.trim();
                return v === "" || v == null ? null : Number(v);
            };
            const minLength = readIntOrNull("cell-insp-val-minlen");
            const maxLength = readIntOrNull("cell-insp-val-maxlen");
            const min = readNumOrNull("cell-insp-val-min");
            const max = readNumOrNull("cell-insp-val-max");
            const step = readNumOrNull("cell-insp-val-step");
            const pattern = document.getElementById("cell-insp-val-pattern")?.value || null;
            const customType = document.getElementById("cell-insp-val-customtype")?.value.trim() || null;
            const valMsg = document.getElementById("cell-insp-val-msg")?.value.trim() || null;
            const hasValidation = [minLength, maxLength, min, max, step, pattern, customType, valMsg].some(x => x != null && x !== "");
            const validation = hasValidation
                ? { minLength, maxLength, min, max, step, pattern: pattern || null, customType, message: valMsg }
                : null;

            const alignH = document.getElementById("cell-insp-align-h")?.value || "STRETCH";
            const alignV = document.getElementById("cell-insp-align-v")?.value || "MIDDLE";
            const alignment = (alignH !== "STRETCH" || alignV !== "MIDDLE") ? { horizontal: alignH, vertical: alignV } : null;

            const propsEl = /** @type {HTMLTextAreaElement | null} */ (document.getElementById("cell-insp-widget-props"));
            if (propsEl && document.activeElement !== propsEl) {
                propsEl.value = JSON.stringify(properties);
            }

            if (!silent) this.pushUndoSnapshot();
            const cell = {
                row: r, column: c, rowSpan, colSpan, contentKind: "WIDGET",
                widget: {
                    type: widgetType,
                    widgetId: (document.getElementById("cell-insp-widget-id")?.value || "").trim() || null,
                    label,
                    fieldName,
                    placeholder,
                    defaultValue,
                    required: Boolean(document.getElementById("cell-insp-widget-req")?.checked),
                    readOnly: Boolean(document.getElementById("cell-insp-widget-ro")?.checked),
                    disabled: Boolean(document.getElementById("cell-insp-widget-dis")?.checked),
                    visible: document.getElementById("cell-insp-widget-vis")?.checked !== false,
                    tooltip: (document.getElementById("cell-insp-widget-tooltip")?.value || "").trim() || null,
                    options,
                    lookup,
                    validation,
                    alignment,
                    properties
                }
            };
            this.removeCellFromDraft(r, c);
            d.cells.push(cell);
            if (rerenderInspector) this.renderDesigner();
            else {
                this.renderDesignerPalette();
                this.renderGridCanvas();
                this.updateSelectionToolbar();
            }
            return;
        }

        const subformSpec = this.buildSubformSpecFromInspector({ silent });
        if (!subformSpec) {
            return;
        }
        if (!silent) this.pushUndoSnapshot();
        const cell = {
            row: r,
            column: c,
            rowSpan,
            colSpan,
            contentKind: "SUBFORM",
            subform: subformSpec
        };
        this.removeCellFromDraft(r, c);
        d.cells.push(cell);
        if (rerenderInspector) this.renderDesigner();
        else {
            this.renderGridCanvas();
            this.updateSelectionToolbar();
        }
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

    async duplicateEditingForm() {
        const sourceId = this.editorState.editingId;
        if (!sourceId) return;
        const proposed = window.prompt(`Duplicate form '${sourceId}' as new ID:`, `${sourceId}-copy`);
        if (!proposed || !proposed.trim()) return;
        const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(sourceId)}/duplicate`, {
            method: "POST",
            body: JSON.stringify({ newId: proposed.trim() }),
            actionLabel: `Duplicate form ${sourceId}`,
            isMutation: true
        });
        if (!res.ok) {
            this.setEditorError(this.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const dupForm = res.data?.form;
        if (dupForm) {
            await this.deps.loadCellInfo({ autoOpenDefault: false });
            await this.deps.openFormView(dupForm);
            this.openEditor(dupForm);
        }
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
