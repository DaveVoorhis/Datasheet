/**
 * Pure filtering and sorting helpers shared by the Datasheet workbench grids
 * and the lightweight standalone / form-only application player.
 */

export function isNumericType(dsType) {
    return dsType === "INTEGER" || dsType === "DECIMAL";
}

export function valueToFilterString(val) {
    if (val == null) return "";
    if (typeof val === "object") return JSON.stringify(val);
    return String(val);
}

export function matchesColumnFilter(val, rawExpr, col) {
    const expr = String(rawExpr ?? "").trim();
    if (!expr) return true;

    if (col?.datasheetType === "BOOLEAN") {
        const boolVal = val === true || val === 1 || String(val).toLowerCase() === "true";
        if (expr === "true") return boolVal;
        if (expr === "false") return !boolVal;
    }

    const lower = expr.toLowerCase();
    const isEmptyVal = val == null || String(val).trim() === "";
    if (lower === "=null" || lower === "is:null" || lower === "=empty") {
        return isEmptyVal;
    }
    if (lower === "!null" || lower === "not:null" || lower === "!empty") {
        return !isEmptyVal;
    }

    // Range syntax: min..max (supports decimals and dates)
    const rangeIdx = expr.indexOf("..");
    if (rangeIdx > 0 && rangeIdx < expr.length - 2 && expr.indexOf("..", rangeIdx + 2) === -1) {
        const loRaw = expr.slice(0, rangeIdx).trim();
        const hiRaw = expr.slice(rangeIdx + 2).trim();
        if (loRaw && hiRaw) {
            if (isEmptyVal) return false;
            if (isNumericType(col?.datasheetType) || (!Number.isNaN(Number(loRaw)) && !Number.isNaN(Number(hiRaw)) && !Number.isNaN(Number(val)))) {
                const num = Number(val);
                const lo = Number(loRaw);
                const hi = Number(hiRaw);
                return Number.isFinite(num) && Number.isFinite(lo) && Number.isFinite(hi) && num >= lo && num <= hi;
            }
            const s = valueToFilterString(val).toLowerCase();
            return s >= loRaw.toLowerCase() && s <= hiRaw.toLowerCase();
        }
    }

    // Comparison operators: >=, <=, !=, >, <, =
    const opMatch = expr.match(/^(>=|<=|!=|>|<|=)\s*(.+)$/);
    if (opMatch) {
        const [, op, operand] = opMatch;
        const opLower = operand.trim().toLowerCase();
        if (isNumericType(col?.datasheetType) && !isEmptyVal && !Number.isNaN(Number(operand)) && !Number.isNaN(Number(val))) {
            const left = Number(val);
            const right = Number(operand);
            switch (op) {
                case ">": return left > right;
                case ">=": return left >= right;
                case "<": return left < right;
                case "<=": return left <= right;
                case "=": return left === right;
                case "!=": return left !== right;
            }
        }
        const leftStr = valueToFilterString(val).trim().toLowerCase();
        switch (op) {
            case "=": return leftStr === opLower;
            case "!=": return leftStr !== opLower;
            case ">": return leftStr > opLower;
            case ">=": return leftStr >= opLower;
            case "<": return leftStr < opLower;
            case "<=": return leftStr <= opLower;
        }
    }

    // Negation prefix: !term
    if (expr.startsWith("!") && expr.length > 1) {
        const term = expr.slice(1).trim().toLowerCase();
        return !valueToFilterString(val).toLowerCase().includes(term);
    }

    return valueToFilterString(val).toLowerCase().includes(lower);
}

export function compareGridValues(a, b, col, dir) {
    const aEmpty = a == null || String(a).trim() === "";
    const bEmpty = b == null || String(b).trim() === "";
    if (aEmpty && bEmpty) return 0;
    if (aEmpty) return 1; // Keep blanks at bottom regardless of sort direction
    if (bEmpty) return -1;

    let cmp;
    if (isNumericType(col?.datasheetType)) {
        const na = Number(a);
        const nb = Number(b);
        if (Number.isFinite(na) && Number.isFinite(nb)) {
            cmp = na - nb;
        } else {
            cmp = String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: "base" });
        }
    } else if (col?.datasheetType === "BOOLEAN") {
        const ba = (a === true || a === 1 || String(a).toLowerCase() === "true") ? 1 : 0;
        const bb = (b === true || b === 1 || String(b).toLowerCase() === "true") ? 1 : 0;
        cmp = ba - bb;
    } else if (col?.datasheetType === "DATE" || col?.datasheetType === "TIMESTAMP") {
        const ta = Date.parse(String(a));
        const tb = Date.parse(String(b));
        if (!Number.isNaN(ta) && !Number.isNaN(tb)) {
            cmp = ta - tb;
        } else {
            cmp = String(a).localeCompare(String(b));
        }
    } else if (col?.datasheetType === "UUID") {
        cmp = valueToFilterString(a).toLowerCase().localeCompare(valueToFilterString(b).toLowerCase());
    } else {
        cmp = valueToFilterString(a).localeCompare(valueToFilterString(b), undefined, { numeric: true, sensitivity: "base" });
    }
    return dir === "desc" ? -cmp : cmp;
}

export function isSimpleServerFilterExpr(raw) {
    const trimmed = String(raw ?? "").trim();
    if (!trimmed) return false;
    if (/^(>=|<=|!=|>|<|=|!|is:|not:)/i.test(trimmed)) return false;
    return !trimmed.includes("..");
}
