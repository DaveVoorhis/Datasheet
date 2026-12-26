export function setElementClass(el, className, active) {
    if (el) {
        el.classList.toggle(className, Boolean(active));
    }
}

export function columnLetters(index) {
    let n = index;
    let out = "";
    while (n >= 0) {
        out = String.fromCharCode(65 + (n % 26)) + out;
        n = Math.floor(n / 26) - 1;
    }
    return out;
}

export function formatCellRef(row, col) {
    return `${columnLetters(col)}${row + 1}`;
}

export function formatTrackSize(track, isColumn) {
    if (!track) return isColumn ? "1fr" : "auto";
    const unit = String(track.unit || (isColumn ? "FR" : "AUTO")).toUpperCase();
    const val = isColumn ? track.width : track.height;
    if (unit === "PX" && val != null) return `${Math.round(Number(val))}px`;
    if (unit === "PERCENT" && val != null) return `${Number(val)}%`;
    if (unit === "FR" && val != null) return `${Number(val)}fr`;
    return "auto";
}

export function designerTrackCssSize(track, isColumn) {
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

export function escapeHtmlLocal(str) {
    return String(str ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;")
        .replace(/'/g, "&#39;");
}

export function trackCssSize(track, isColumn) {
    if (!track) return isColumn ? "minmax(100px, 1fr)" : "auto";
    const unit = String(track.unit || (isColumn ? "FR" : "AUTO")).toUpperCase();
    const val = isColumn ? track.width : track.height;
    if (unit === "PX" && val != null) return `${Number(val)}px`;
    if (unit === "PERCENT" && val != null) return `${Number(val)}%`;
    if (unit === "FR" && val != null) return `minmax(60px, ${Number(val)}fr)`;
    return isColumn ? "minmax(80px, auto)" : "auto";
}

export function defaultColumnTrack() {
    return { label: null, width: 1, unit: "FR", minWidth: null, maxWidth: null, resizable: true };
}

export function defaultRowTrack() {
    return { label: null, height: null, unit: "AUTO", minHeight: null, maxHeight: null, resizable: true };
}

export function cloneFormDef(form) {
    return JSON.parse(JSON.stringify(form));
}

export function inferSubformLinkMode(sf) {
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

export function formatPredicateIdent(prefix, name) {
    const clean = String(name || "").trim();
    if (!clean) return "";
    if (/^[A-Za-z_][A-Za-z0-9_$]*$/.test(clean)) {
        return `${prefix}${clean}`;
    }
    return `${prefix}[${clean}]`;
}

export function formatSubformRestrictionBadge(sf, resolvedInfo = null) {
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

export function createBlankFormDraft() {
    return {
        id: "",
        title: "",
        group: null,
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

export function sanitizeIdFragment(raw) {
    const cleaned = String(raw || "")
        .trim()
        .toLowerCase()
        .replace(/[^a-z0-9._-]+/g, "-")
        .replace(/^-+|-+$/g, "");
    return cleaned && /^[a-z0-9]/.test(cleaned) ? cleaned : "form";
}

export function resolveDatasourceApiPaths(dsId, tableName) {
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
    if (lower === "site:system" || lower === "cell:system") {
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
    if (lower === "applications") {
        return {
            schemaUrl: `/api/v1/applications/tables/${tbl}/schema`,
            rowsUrl: `/api/v1/applications/tables/${tbl}/rows`,
            insertUrl: `/api/v1/applications/tables/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/applications/tables/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    if (lower.startsWith("app:")) {
        const id = encodeURIComponent(raw.slice(4));
        return {
            schemaUrl: `/api/v1/applications/${id}/tables/${tbl}/schema`,
            rowsUrl: `/api/v1/applications/${id}/tables/${tbl}/rows`,
            insertUrl: `/api/v1/applications/${id}/tables/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/applications/${id}/tables/${tbl}/rows/${encodeURIComponent(pk)}`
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

export function getAllDatasourceEntries(siteInfo) {
    const out = [];
    if (!siteInfo) return out;
    for (const ds of siteInfo.datasources || []) {
        out.push({ id: ds.id, label: `${ds.id} (SQL)`, tables: ds.tables || [] });
    }
    for (const rs of siteInfo.restDatasources || []) {
        out.push({
            id: `rest:${rs.id}`,
            label: `rest:${rs.id} (REST)`,
            tables: (rs.resources || []).map(r => r.name)
        });
    }
    for (const ds of siteInfo.dsDatasources || []) {
        out.push({ id: `ds:${ds.id}`, label: `ds:${ds.id} (Linked)`, tables: ds.tables || [] });
    }
    for (const prog of siteInfo.programmaticDatasources || []) {
        out.push({ id: `prog:${prog.id}`, label: `prog:${prog.id} (Programmatic)`, tables: prog.tables || [] });
    }
    for (const f of siteInfo.fileDatasources || []) {
        out.push({ id: `file:${f.id}`, label: `file:${f.id} (${f.format || "File"})`, tables: f.tables || [] });
    }
    if ((siteInfo.derivedDatasources || []).length > 0) {
        out.push({
            id: "views",
            label: "views (Derived Views)",
            tables: (siteInfo.derivedDatasources || []).map(v => v.id)
        });
    }
    if ((siteInfo.applications || []).length > 0) {
        out.push({
            id: "applications",
            label: "applications (Applications Catalog)",
            tables: ["Applications", "Application_Forms", "Application_Reports", "Application_Releases"]
        });
    }
    return out;
}

export function widgetTypeForColumn(col, schema = null) {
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

export function generateUuidV4() {
    if (window.crypto && typeof window.crypto.randomUUID === "function") {
        return window.crypto.randomUUID();
    }
    return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, ch => {
        const r = (Math.random() * 16) | 0;
        const v = ch === "x" ? r : (r & 0x3) | 0x8;
        return v.toString(16);
    });
}

export function normalizeComparableValue(val) {
    if (val === undefined || val === null) return "";
    if (typeof val === "object") return JSON.stringify(val);
    return String(val);
}

export function getBadgeColorVariant(text, colorMap) {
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

export function isCssColorValue(val) {
    if (typeof val !== "string") return false;
    const trimmed = val.trim();
    return /^#([0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})$/i.test(trimmed)
        || /^(rgb|rgba|hsl|hsla)\(\s*[^)]+\s*\)$/i.test(trimmed);
}

export function hexColorToRgba(hex, alpha) {
    if (typeof hex !== "string") return null;
    const trimmed = hex.trim();
    if (!trimmed.startsWith("#")) return null;
    const raw = trimmed.slice(1);
    let r;
    let g;
    let b;
    if (raw.length === 3 || raw.length === 4) {
        r = parseInt(raw[0] + raw[0], 16);
        g = parseInt(raw[1] + raw[1], 16);
        b = parseInt(raw[2] + raw[2], 16);
    } else if (raw.length === 6 || raw.length === 8) {
        r = parseInt(raw.slice(0, 2), 16);
        g = parseInt(raw.slice(2, 4), 16);
        b = parseInt(raw.slice(4, 6), 16);
    } else {
        return null;
    }
    if ([r, g, b].some(n => Number.isNaN(n))) return null;
    return `rgba(${r}, ${g}, ${b}, ${alpha})`;
}

export function findColumnSchema(schema, fieldName) {
    if (!schema || !fieldName || !Array.isArray(schema.columns)) return null;
    const lower = String(fieldName).toLowerCase();
    return schema.columns.find(c => String(c.name || "").toLowerCase() === lower) || null;
}

export function findSchemaLookupForField(schema, fieldName) {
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

export function parseWidgetOptionsText(raw) {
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

export function parseKeyValueLines(raw) {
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

export function isViewDatasource(dsId) {
    return String(dsId || "").trim().toLowerCase() === "views";
}

export function isFieldWidgetBindable(widgetType) {
    return FIELD_LOOKUP_WIDGET_TYPES.has(String(widgetType || "").toUpperCase());
}

export function isMultiLineText(val) {
    return typeof val === "string" && (val.includes("\n") || val.includes("\r"));
}

export function formatMultiLinePreview(val) {
    return String(val ?? "").replace(/\r?\n/g, " ⏎ ");
}

export function parseParamsMapInput(raw) {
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

export function formatParamsMapOutput(obj) {
    if (!obj || typeof obj !== "object" || Object.keys(obj).length === 0) return "";
    return Object.entries(obj)
        .map(([k, v]) => `${k}: ${v == null ? "" : (typeof v === "object" ? JSON.stringify(v) : String(v))}`)
        .join("\n");
}

export function parseFieldMappingLines(raw) {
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

export function formatFieldMappingLines(map) {
    if (!map || typeof map !== "object" || Object.keys(map).length === 0) return "";
    return Object.entries(map).map(([k, v]) => `${k}=${v}`).join("\n");
}

export function buildViewParamsQueryString(viewParams) {
    const qs = new URLSearchParams();
    for (const [k, v] of Object.entries(viewParams || {})) {
        if (v !== undefined && v !== null && String(v).trim() !== "") {
            qs.set(`param.${k}`, String(v));
        }
    }
    const str = qs.toString();
    return str ? `?${str}` : "";
}

export function getEffectiveFieldLookup(widget, ctx, schema = ctx?.schema) {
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
