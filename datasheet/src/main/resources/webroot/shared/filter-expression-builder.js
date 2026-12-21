/**
 * Shared dual-mode filter & predicate expression parser, serializer, and visual builder UI
 * for Datasheet runtime report viewers and report/view/form definition editors.
 *
 * Strictly zero-eval and XSS-safe (DOM APIs / textContent only).
 * Supports three dialects:
 * - "predicate" (default): matches `org.reldb.datasheet.form.FormPredicateEvaluator`
 * - "form": extends "predicate" with `form-expr.js` functions & context identifiers
 * - "sql": SQL WHERE / HAVING / QBE Condition Box expressions (`''`, `"ident"`, `:param`, `BETWEEN`, `LIKE`)
 */

const RESERVED_KEYWORDS = new Set([
    "TRUE", "FALSE", "NULL", "AND", "OR", "NOT", "IN", "IS", "LIKE",
    "$PARENT", "$CHILD", "$ROW", "PARENT"
]);

const SQL_RESERVED_WORDS = new Set([
    "SELECT", "FROM", "WHERE", "GROUP", "ORDER", "BY", "JOIN", "ON", "AS",
    "TABLE", "INDEX", "VALUES", "DISTINCT", "ALL", "AND", "OR", "NOT", "NULL",
    "TRUE", "FALSE", "IS", "IN", "LIKE", "BETWEEN", "CASE", "WHEN", "THEN",
    "ELSE", "END", "LIMIT", "OFFSET", "HAVING", "UNION", "INTERSECT", "EXCEPT",
    "INNER", "LEFT", "RIGHT", "FULL", "CROSS", "NATURAL", "OUTER", "USING",
    "EXISTS", "CREATE", "ALTER", "DROP", "INSERT", "UPDATE", "DELETE", "INTO",
    "SET", "DEFAULT", "PRIMARY", "KEY", "FOREIGN", "REFERENCES", "CHECK",
    "UNIQUE", "CONSTRAINT", "ASC", "DESC", "WITH", "RECURSIVE", "USER", "VALUE"
]);

const BLOCKED_KEYS = new Set(["__proto__", "constructor", "prototype"]);

const SUPPORTED_FUNCTIONS = new Set([
    "PARENT", "CHILD", "CONTAINS", "STARTSWITH", "ENDSWITH",
    "LOWER", "UPPER", "TRIM", "LEN", "SUBSTR", "REPLACE", "CONCAT",
    "ABS", "ROUND", "FLOOR", "CEIL", "MIN", "MAX", "SUM", "AVG",
    "NUMBER", "COALESCE", "ISBLANK", "NOT", "IF", "TODAY", "NOW"
]);

const FORM_EXTRA_FUNCTIONS = new Set([
    "FORMAT_CURRENCY", "FORMAT_PERCENT",
    "SUBFORM_COUNT", "SUBFORM_SUM", "SUBFORM_AVG", "SUBFORM_MIN", "SUBFORM_MAX"
]);

const MAX_EXPRESSION_LENGTH = 16_384;
const MAX_PARSE_DEPTH = 64;
const MAX_GROUP_DEPTH = 4;

const COMPARE_OPS = new Map([
    ["eq", "="],
    ["neq", "!="],
    ["gt", ">"],
    ["gte", ">="],
    ["lt", "<"],
    ["lte", "<="]
]);

const OP_SYMBOL_TO_KEY = new Map([
    ["==", "eq"],
    ["=", "eq"],
    ["!=", "neq"],
    ["<>", "neq"],
    [">", "gt"],
    [">=", "gte"],
    ["<", "lt"],
    ["<=", "lte"]
]);

const FLIP_OP_MAP = new Map([
    ["eq", "eq"],
    ["neq", "neq"],
    ["gt", "lt"],
    ["gte", "lte"],
    ["lt", "gt"],
    ["lte", "gte"]
]);

const UNARY_OPS = new Set(["is_null", "is_not_null", "is_blank", "is_not_blank"]);
const BLANK_OPS = new Set(["is_blank", "is_not_blank"]);
const SQL_PARAM_PATTERN = /^:[A-Za-z_][A-Za-z0-9_]*$/;

const OP_DEFS = [
    { key: "eq", label: "=" },
    { key: "neq", label: "!=" },
    { key: "gt", label: ">" },
    { key: "gte", label: ">=" },
    { key: "lt", label: "<" },
    { key: "lte", label: "<=" },
    { key: "between", label: "between" },
    { key: "contains", label: "contains" },
    { key: "not_contains", label: "does not contain" },
    { key: "starts_with", label: "starts with" },
    { key: "ends_with", label: "ends with" },
    { key: "like", label: "matches LIKE" },
    { key: "not_like", label: "not LIKE" },
    { key: "in", label: "is one of (IN)" },
    { key: "not_in", label: "is not one of (NOT IN)" },
    { key: "is_null", label: "is null" },
    { key: "is_not_null", label: "is not null" },
    { key: "is_blank", label: "is blank" },
    { key: "is_not_blank", label: "is not blank" }
];

const OP_LABEL_MAP = new Map(OP_DEFS.map(o => [o.key, o.label]));

const OPS_BY_TYPE = {
    BOOLEAN: ["eq", "neq", "is_null", "is_not_null"],
    NUMERIC: ["eq", "neq", "gt", "gte", "lt", "lte", "between", "in", "not_in", "is_null", "is_not_null"],
    DATE: ["eq", "neq", "gt", "gte", "lt", "lte", "between", "in", "not_in", "is_null", "is_not_null", "is_blank", "is_not_blank"],
    TEXT: [
        "eq", "neq", "contains", "not_contains", "starts_with", "ends_with",
        "like", "not_like", "in", "not_in", "gt", "gte", "lt", "lte", "between",
        "is_null", "is_not_null", "is_blank", "is_not_blank"
    ]
};

let nextNodeSeq = 1;
function genId(prefix) {
    return `${prefix}-${nextNodeSeq++}`;
}

function normalizeOpts(opts) {
    const rawDialect = String(opts?.dialect || "predicate").trim().toLowerCase();
    const dialect = rawDialect === "sql" ? "sql" : (rawDialect === "form" ? "form" : "predicate");
    const allowParentFields = Boolean(opts?.allowParentFields);
    return { dialect, allowParentFields };
}

function isSupportedFunctionName(fnUpper, dialect) {
    return dialect === "sql"
        || SUPPORTED_FUNCTIONS.has(fnUpper)
        || (dialect === "form" && FORM_EXTRA_FUNCTIONS.has(fnUpper));
}

function escapeSingleQuoted(str) {
    return String(str ?? "")
        .replace(/\\/g, "\\\\")
        .replace(/'/g, "\\'")
        .replace(/\r/g, "\\r")
        .replace(/\n/g, "\\n")
        .replace(/\t/g, "\\t");
}

function escapeSqlSingleQuoted(str) {
    return String(str ?? "").replace(/'/g, "''");
}

function quoteLiteralString(str, dialect) {
    return dialect === "sql"
        ? `'${escapeSqlSingleQuoted(str)}'`
        : `'${escapeSingleQuoted(str)}'`;
}

function isIdentStart(ch) {
    return /[A-Za-z_$]/.test(ch);
}

function isIdentPart(ch) {
    return /[A-Za-z0-9_$]/.test(ch);
}

function isDigit(ch) {
    return ch >= "0" && ch <= "9";
}

function isWhitespace(ch) {
    return ch === " " || ch === "\t" || ch === "\n" || ch === "\r" || ch === "\f";
}

function normalizeDataType(rawType) {
    const t = String(rawType || "").trim().toUpperCase();
    if (t === "BOOLEAN" || t === "BOOL") return "BOOLEAN";
    if (t === "INTEGER" || t === "INT" || t === "LONG" || t === "BIGINT") return "INTEGER";
    if (t === "DECIMAL" || t === "DOUBLE" || t === "FLOAT" || t === "NUMBER" || t === "NUMERIC" || t === "CURRENCY" || t === "PERCENT") return "DECIMAL";
    if (t === "DATE") return "DATE";
    if (t === "TIMESTAMP" || t === "DATETIME") return "TIMESTAMP";
    if (t === "UUID") return "UUID";
    if (t === "JSON") return "JSON";
    if (t === "STRING" || t === "TEXT") return "STRING";
    return t;
}

function getOpGroupForType(dataType) {
    const t = normalizeDataType(dataType);
    if (t === "BOOLEAN") return "BOOLEAN";
    if (t === "INTEGER" || t === "DECIMAL") return "NUMERIC";
    if (t === "DATE" || t === "TIMESTAMP") return "DATE";
    return "TEXT";
}

function getOpsForField(fieldMeta, currentOp, dialect = "predicate") {
    let base = [...(OPS_BY_TYPE[getOpGroupForType(fieldMeta?.dataType)] || OPS_BY_TYPE.TEXT)];
    if (dialect === "sql") {
        base = base.filter(op => !BLANK_OPS.has(op));
    }
    if (currentOp && OP_LABEL_MAP.has(currentOp) && !base.includes(currentOp)) {
        base.push(currentOp);
    }
    return base;
}

function findFieldMeta(fields, name) {
    if (!name || !Array.isArray(fields)) return null;
    const lower = String(name).toLowerCase();
    return fields.find(f => String(f.name || "").toLowerCase() === lower) || null;
}

function canonicalizeFieldName(name, fields) {
    const meta = findFieldMeta(fields, name);
    return meta ? meta.name : String(name || "");
}

// ==================== Identifier & Literal Formatting ====================

function formatSqlSegment(seg) {
    if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(seg) && !SQL_RESERVED_WORDS.has(seg.toUpperCase())) {
        return seg;
    }
    return `"${seg.replace(/"/g, '""')}"`;
}

export function formatFieldIdentifier(name, opts = {}) {
    const { dialect, allowParentFields } = normalizeOpts(opts);
    const raw = String(name ?? "");
    if (!raw) return "";

    if (dialect === "sql") {
        if (raw.includes(".")) {
            return raw.split(".").map(formatSqlSegment).join(".");
        }
        return formatSqlSegment(raw);
    }

    if (allowParentFields && raw.toLowerCase().startsWith("$parent.")) {
        const sub = raw.slice(8);
        if (/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(sub) && !RESERVED_KEYWORDS.has(sub.toUpperCase())) {
            return `$parent.${sub}`;
        }
        if (!sub.includes("]")) {
            return `$parent.[${sub}]`;
        }
        return `PARENT('${escapeSingleQuoted(sub)}')`;
    }

    if (/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(raw) && !RESERVED_KEYWORDS.has(raw.toUpperCase())) {
        return raw;
    }
    if (!raw.includes("]")) {
        return `[${raw}]`;
    }
    return `CHILD('${escapeSingleQuoted(raw)}')`;
}

function formatScalarLiteral(rawVal, fieldMeta, valueTypeHint = "auto", opts = {}) {
    const { dialect } = normalizeOpts(opts);
    const str = rawVal == null ? "" : String(rawVal);
    const trimmed = str.trim();
    const dt = normalizeDataType(fieldMeta?.dataType);

    if (dialect === "sql" && SQL_PARAM_PATTERN.test(trimmed)) {
        return trimmed;
    }

    if (dt === "BOOLEAN") {
        const lower = trimmed.toLowerCase();
        if (lower === "true" || lower === "1") return "true";
        if (lower === "false" || lower === "0") return "false";
        return quoteLiteralString(trimmed, dialect);
    }
    if (dt === "INTEGER" || dt === "DECIMAL") {
        if (/^-?\d+(\.\d+)?$/.test(trimmed)) return trimmed;
        return quoteLiteralString(trimmed, dialect);
    }
    if (dt) {
        // STRING, TEXT, DATE, TIMESTAMP, UUID, JSON, etc. always stay quoted
        return quoteLiteralString(trimmed, dialect);
    }

    // Unknown field: use hint from parser or auto-detect
    if (valueTypeHint === "param" && SQL_PARAM_PATTERN.test(trimmed)) {
        return trimmed;
    }
    if (valueTypeHint === "boolean") {
        const lower = trimmed.toLowerCase();
        if (lower === "true" || lower === "false") return lower;
        return quoteLiteralString(trimmed, dialect);
    }
    if (valueTypeHint === "number") {
        if (/^-?\d+(\.\d+)?$/.test(trimmed)) return trimmed;
        return quoteLiteralString(trimmed, dialect);
    }
    if (valueTypeHint === "string") {
        return quoteLiteralString(trimmed, dialect);
    }

    const lower = trimmed.toLowerCase();
    if (lower === "true" || lower === "false") return lower;
    if (/^-?\d+(\.\d+)?$/.test(trimmed)) return trimmed;
    return quoteLiteralString(trimmed, dialect);
}

function parseListInput(raw, dialect = "predicate") {
    const text = String(raw ?? "");
    const items = [];
    let i = 0;
    const len = text.length;
    while (i < len) {
        while (i < len && (isWhitespace(text[i]) || text[i] === ",")) {
            i++;
        }
        if (i >= len) break;
        if (text[i] === "'" || text[i] === '"') {
            const quote = text[i++];
            let val = "";
            let closed = false;
            while (i < len) {
                const c = text[i++];
                if (dialect === "sql" && c === "'" && quote === "'" && text[i] === "'") {
                    val += "'";
                    i++;
                } else if (c === "\\" && i < len) {
                    const esc = text[i++];
                    if (esc === "n") val += "\n";
                    else if (esc === "t") val += "\t";
                    else if (esc === "r") val += "\r";
                    else val += esc;
                } else if (c === quote) {
                    closed = true;
                    break;
                } else {
                    val += c;
                }
            }
            if (!closed) {
                items.push({ value: val, quoted: true });
                break;
            }
            items.push({ value: val, quoted: true });
            while (i < len && isWhitespace(text[i])) i++;
            if (i < len && text[i] === ",") i++;
        } else {
            const start = i;
            while (i < len && text[i] !== ",") i++;
            const val = text.slice(start, i).trim();
            if (val.length > 0) {
                items.push({ value: val, quoted: false });
            }
            if (i < len && text[i] === ",") i++;
        }
    }
    return items;
}

function formatListItemForInput(astLit, dialect = "predicate") {
    if (astLit.kind === "number" || astLit.kind === "boolean" || astLit.kind === "null" || astLit.kind === "param") {
        return astLit.value === null ? "null" : String(astLit.value);
    }
    const s = String(astLit.value ?? "");
    const trimmed = s.trim();
    const needsQuote = s.includes(",")
        || s !== trimmed
        || s.startsWith("'") || s.endsWith("'")
        || s.startsWith('"') || s.endsWith('"')
        || s.length === 0;
    return needsQuote ? quoteLiteralString(s, dialect) : s;
}

// ==================== Tokenizer ====================

function stripExpressionSource(input, dialect) {
    let source = String(input ?? "").trim();
    if (dialect !== "sql" && source.startsWith("=")) {
        source = source.slice(1).trim();
    }
    return source;
}

export function tokenizeFilterExpression(input, opts = {}) {
    const { dialect } = normalizeOpts(opts);
    const isSql = dialect === "sql";
    const raw = String(input ?? "");
    if (raw.length > MAX_EXPRESSION_LENGTH) {
        throw new Error(`Filter expression exceeds maximum length of ${MAX_EXPRESSION_LENGTH}`);
    }
    const trimmed = stripExpressionSource(raw, dialect);
    const tokens = [];
    let i = 0;
    const len = trimmed.length;

    while (i < len) {
        const ch = trimmed[i];
        if (isWhitespace(ch)) {
            i++;
            continue;
        }

        // Numbers
        if (isDigit(ch) || (ch === "." && i + 1 < len && isDigit(trimmed[i + 1]))) {
            const start = i;
            let hasDot = ch === ".";
            i++;
            while (i < len) {
                const c = trimmed[i];
                if (isDigit(c)) {
                    i++;
                } else if (c === "." && !hasDot) {
                    hasDot = true;
                    i++;
                } else {
                    break;
                }
            }
            const numRaw = trimmed.slice(start, i);
            if (!/^(?:\d+(?:\.\d*)?|\.\d+)$/.test(numRaw)) {
                throw new Error(`Invalid number literal '${numRaw}' in filter expression`);
            }
            tokens.push({ type: "NUMBER", value: numRaw, raw: numRaw, bracketed: false, start, end: i });
            continue;
        }

        // SQL quoted identifiers: "ident" or `ident`
        if (isSql && (ch === '"' || ch === "`")) {
            const start = i;
            const quote = ch;
            i++;
            let name = "";
            let closed = false;
            while (i < len) {
                const c = trimmed[i];
                if (c === quote) {
                    if (i + 1 < len && trimmed[i + 1] === quote) {
                        name += quote;
                        i += 2;
                    } else {
                        closed = true;
                        i++;
                        break;
                    }
                } else {
                    name += c;
                    i++;
                }
            }
            if (!closed || !name) {
                throw new Error(`Invalid quoted identifier in filter expression`);
            }
            tokens.push({ type: "IDENT", value: name, raw: trimmed.slice(start, i), bracketed: true, start, end: i });
            continue;
        }

        // Quoted strings ('...' always; "..." in predicate/form dialects)
        if (ch === "'" || (!isSql && ch === '"')) {
            const start = i;
            const quote = ch;
            i++;
            let val = "";
            let closed = false;
            while (i < len) {
                const c = trimmed[i];
                if (isSql && c === "'" && quote === "'" && i + 1 < len && trimmed[i + 1] === "'") {
                    val += "'";
                    i += 2;
                } else if (c === "\\") {
                    i++;
                    if (i < len) {
                        const esc = trimmed[i];
                        if (esc === "n") val += "\n";
                        else if (esc === "t") val += "\t";
                        else if (esc === "r") val += "\r";
                        else val += esc;
                        i++;
                    }
                } else if (c === quote) {
                    closed = true;
                    i++;
                    break;
                } else {
                    val += c;
                    i++;
                }
            }
            if (!closed) {
                throw new Error("Unterminated string literal in filter expression");
            }
            tokens.push({ type: "STRING", value: val, raw: trimmed.slice(start, i), bracketed: false, start, end: i });
            continue;
        }

        // SQL named parameter :paramName (not :: type cast)
        if (isSql && ch === ":" && i + 1 < len && trimmed[i + 1] !== ":" && /[A-Za-z_]/.test(trimmed[i + 1])) {
            const start = i;
            i += 2;
            while (i < len && /[A-Za-z0-9_]/.test(trimmed[i])) i++;
            const paramRaw = trimmed.slice(start, i);
            tokens.push({ type: "PARAM", value: paramRaw, raw: paramRaw, bracketed: false, start, end: i });
            continue;
        }

        // Bracketed identifier [Field Name] vs bracket string subscript ['Field Name']
        if (ch === "[") {
            const start = i;
            let probe = i + 1;
            while (probe < len && isWhitespace(trimmed[probe])) probe++;
            if (probe < len && (trimmed[probe] === "'" || trimmed[probe] === '"')) {
                tokens.push({ type: "PUNCT", value: "[", raw: "[", bracketed: false, start, end: start + 1 });
                i++;
                continue;
            }
            i++;
            let name = "";
            let closed = false;
            while (i < len) {
                const c = trimmed[i];
                if (c === "]") {
                    closed = true;
                    i++;
                    break;
                }
                name += c;
                i++;
            }
            const cleanName = name.trim();
            if (!closed || !cleanName) {
                throw new Error("Invalid bracketed identifier in filter expression");
            }
            tokens.push({ type: "IDENT", value: cleanName, raw: `[${cleanName}]`, bracketed: true, start, end: i });
            continue;
        }

        if (ch === "]") {
            tokens.push({ type: "PUNCT", value: "]", raw: "]", bracketed: false, start: i, end: i + 1 });
            i++;
            continue;
        }

        // Three-char operators
        if (i + 3 <= len) {
            const three = trimmed.slice(i, i + 3);
            if (three === "===" || three === "!==") {
                tokens.push({ type: "OP", value: three.slice(0, 2), raw: three, bracketed: false, start: i, end: i + 3 });
                i += 3;
                continue;
            }
        }

        // Two-char operators
        if (i + 2 <= len) {
            const two = trimmed.slice(i, i + 2);
            if (two === "==" || two === "!=" || two === "<>" || two === "<=" || two === ">=" || two === "&&" || two === "||") {
                const norm = two === "<>" ? "!=" : two;
                tokens.push({ type: "OP", value: norm, raw: two, bracketed: false, start: i, end: i + 2 });
                i += 2;
                continue;
            }
        }

        // Single-char operators & punctuation
        if ("+-*/%<>=!?:,().".includes(ch)) {
            if (ch === "=") {
                tokens.push({ type: "OP", value: "==", raw: "=", bracketed: false, start: i, end: i + 1 });
            } else if ("(),.?:".includes(ch)) {
                tokens.push({ type: "PUNCT", value: ch, raw: ch, bracketed: false, start: i, end: i + 1 });
            } else {
                tokens.push({ type: "OP", value: ch, raw: ch, bracketed: false, start: i, end: i + 1 });
            }
            i++;
            continue;
        }

        // Identifiers & keywords
        if (isIdentStart(ch)) {
            const start = i;
            i++;
            while (i < len && isIdentPart(trimmed[i])) i++;
            const identRaw = trimmed.slice(start, i);
            const upper = identRaw.toUpperCase();
            const nextIsParen = i < len && trimmed[i] === "(";
            if (upper === "TRUE") {
                tokens.push({ type: "BOOLEAN", value: true, raw: identRaw, bracketed: false, start, end: i });
            } else if (upper === "FALSE") {
                tokens.push({ type: "BOOLEAN", value: false, raw: identRaw, bracketed: false, start, end: i });
            } else if (upper === "NULL") {
                tokens.push({ type: "NULL", value: null, raw: identRaw, bracketed: false, start, end: i });
            } else if (!nextIsParen && upper === "AND") {
                tokens.push({ type: "OP", value: "&&", raw: identRaw, bracketed: false, start, end: i });
            } else if (!nextIsParen && upper === "OR") {
                tokens.push({ type: "OP", value: "||", raw: identRaw, bracketed: false, start, end: i });
            } else if (!nextIsParen && upper === "NOT") {
                tokens.push({ type: "KEYWORD", value: "NOT", raw: identRaw, bracketed: false, start, end: i });
            } else if (isSql && !nextIsParen && (upper === "BETWEEN" || upper === "DISTINCT")) {
                tokens.push({ type: "KEYWORD", value: upper, raw: identRaw, bracketed: false, start, end: i });
            } else if (upper === "IN" || upper === "IS" || upper === "LIKE") {
                tokens.push({ type: "KEYWORD", value: upper, raw: identRaw, bracketed: false, start, end: i });
            } else {
                tokens.push({ type: "IDENT", value: identRaw, raw: identRaw, bracketed: false, start, end: i });
            }
            continue;
        }

        throw new Error(`Unexpected character '${ch}' in filter expression`);
    }

    return tokens;
}

// ==================== Recursive-Descent Parser ====================

export function parseFilterExpression(input, opts = {}) {
    const { dialect } = normalizeOpts(opts);
    const isSql = dialect === "sql";
    const source = stripExpressionSource(input, dialect);
    if (!source) {
        throw new Error("Filter expression must not be blank");
    }
    const tokens = tokenizeFilterExpression(source, opts);
    if (tokens.length === 0) {
        throw new Error("Filter expression must not be blank");
    }

    let pos = 0;
    let depth = 0;

    const enterDepth = () => {
        if (++depth > MAX_PARSE_DEPTH) {
            throw new Error(`Filter expression exceeds maximum nesting depth of ${MAX_PARSE_DEPTH}`);
        }
    };
    const exitDepth = () => { depth--; };
    const peek = (offset = 0) => {
        const idx = pos + offset;
        return idx >= 0 && idx < tokens.length ? tokens[idx] : null;
    };
    const consume = () => (pos < tokens.length ? tokens[pos++] : null);
    const match = (type, value = null) => {
        const t = peek(0);
        if (!t || t.type !== type) return false;
        if (value !== null && t.value !== value) return false;
        pos++;
        return true;
    };
    const matchKeyword = (kw) => {
        const t = peek(0);
        if (t && t.type === "KEYWORD" && t.value === kw) {
            pos++;
            return true;
        }
        return false;
    };
    const peekKeyword = (offset, kw) => {
        const t = peek(offset);
        return Boolean(t && t.type === "KEYWORD" && t.value === kw);
    };

    function parseTernary() {
        const cond = parseOr();
        if (match("PUNCT", "?")) {
            const thenExpr = parseTernary();
            if (!match("PUNCT", ":")) {
                throw new Error("Expected ':' in conditional expression");
            }
            const elseExpr = parseTernary();
            return { type: "TernaryExpr", condition: cond, thenExpr, elseExpr, start: cond.start, end: elseExpr.end };
        }
        return cond;
    }

    function parseOr() {
        let left = parseAnd();
        while (match("OP", "||")) {
            const right = parseAnd();
            left = { type: "BinaryExpr", op: "||", left, right, start: left.start, end: right.end };
        }
        return left;
    }

    function parseAnd() {
        let left = parseNot();
        while (match("OP", "&&")) {
            const right = parseNot();
            left = { type: "BinaryExpr", op: "&&", left, right, start: left.start, end: right.end };
        }
        return left;
    }

    function parseNot() {
        const tok = peek(0);
        if (matchKeyword("NOT")) {
            enterDepth();
            try {
                const operand = parseNot();
                return { type: "UnaryExpr", op: "!", operand, start: tok.start, end: operand.end };
            } finally {
                exitDepth();
            }
        }
        return parseEquality();
    }

    function parseEquality() {
        let left = parseRelational();
        while (true) {
            if (match("OP", "==")) {
                const right = parseRelational();
                left = { type: "BinaryExpr", op: "==", left, right, start: left.start, end: right.end };
            } else if (match("OP", "!=")) {
                const right = parseRelational();
                left = { type: "BinaryExpr", op: "!=", left, right, start: left.start, end: right.end };
            } else {
                break;
            }
        }
        return left;
    }

    function parseInList() {
        if (!match("PUNCT", "(")) {
            throw new Error("Expected '(' after IN");
        }
        const items = [];
        let endTok = tokens[pos - 1];
        if (!match("PUNCT", ")")) {
            do {
                items.push(parseTernary());
            } while (match("PUNCT", ","));
            if (!match("PUNCT", ")")) {
                throw new Error("Expected ')' after IN list");
            }
        }
        endTok = tokens[pos - 1];
        return { items, end: endTok.end };
    }

    function parseBetweenTail(target, negated) {
        const lo = parseAdditive();
        const andTok = peek(0);
        if (!andTok || andTok.type !== "OP" || andTok.value !== "&&" || andTok.raw.toUpperCase() !== "AND") {
            throw new Error("Expected AND in BETWEEN expression");
        }
        consume();
        const hi = parseAdditive();
        return { type: "BetweenExpr", target, lo, hi, negated, start: target.start, end: hi.end };
    }

    function parseRelational() {
        let left = parseAdditive();
        while (true) {
            const t = peek(0);
            if (t && t.type === "OP" && (t.value === "<" || t.value === "<=" || t.value === ">" || t.value === ">=")) {
                consume();
                const right = parseAdditive();
                left = { type: "BinaryExpr", op: t.value, left, right, start: left.start, end: right.end };
            } else if (matchKeyword("IS")) {
                const negated = matchKeyword("NOT");
                const nullTok = peek(0);
                if (!match("NULL")) {
                    throw new Error(`Expected NULL after IS${negated ? " NOT" : ""}`);
                }
                left = { type: "IsNullExpr", target: left, negated, start: left.start, end: nullTok.end };
            } else if (isSql && matchKeyword("BETWEEN")) {
                left = parseBetweenTail(left, false);
            } else if (matchKeyword("IN")) {
                const { items, end } = parseInList();
                left = { type: "InExpr", target: left, options: items, negated: false, start: left.start, end };
            } else if (matchKeyword("LIKE")) {
                const pattern = parseAdditive();
                left = { type: "LikeExpr", target: left, pattern, negated: false, start: left.start, end: pattern.end };
            } else if (isSql && peekKeyword(0, "NOT") && peekKeyword(1, "BETWEEN")) {
                consume();
                consume();
                left = parseBetweenTail(left, true);
            } else if (peekKeyword(0, "NOT") && peekKeyword(1, "IN")) {
                consume();
                consume();
                const { items, end } = parseInList();
                left = { type: "InExpr", target: left, options: items, negated: true, start: left.start, end };
            } else if (peekKeyword(0, "NOT") && peekKeyword(1, "LIKE")) {
                consume();
                consume();
                const pattern = parseAdditive();
                left = { type: "LikeExpr", target: left, pattern, negated: true, start: left.start, end: pattern.end };
            } else {
                break;
            }
        }
        return left;
    }

    function parseAdditive() {
        let left = parseMultiplicative();
        while (true) {
            if (match("OP", "+")) {
                const right = parseMultiplicative();
                left = { type: "BinaryExpr", op: "+", left, right, start: left.start, end: right.end };
            } else if (match("OP", "-")) {
                const right = parseMultiplicative();
                left = { type: "BinaryExpr", op: "-", left, right, start: left.start, end: right.end };
            } else {
                break;
            }
        }
        return left;
    }

    function parseMultiplicative() {
        let left = parseUnary();
        while (true) {
            if (match("OP", "*")) {
                const right = parseUnary();
                left = { type: "BinaryExpr", op: "*", left, right, start: left.start, end: right.end };
            } else if (match("OP", "/")) {
                const right = parseUnary();
                left = { type: "BinaryExpr", op: "/", left, right, start: left.start, end: right.end };
            } else if (match("OP", "%")) {
                const right = parseUnary();
                left = { type: "BinaryExpr", op: "%", left, right, start: left.start, end: right.end };
            } else {
                break;
            }
        }
        return left;
    }

    function parseUnary() {
        const tok = peek(0);
        if (match("OP", "!")) {
            enterDepth();
            try {
                const operand = parseUnary();
                return { type: "UnaryExpr", op: "!", operand, start: tok.start, end: operand.end };
            } finally {
                exitDepth();
            }
        }
        if (match("OP", "-")) {
            enterDepth();
            try {
                const operand = parseUnary();
                return { type: "UnaryExpr", op: "-", operand, start: tok.start, end: operand.end };
            } finally {
                exitDepth();
            }
        }
        if (match("OP", "+")) {
            enterDepth();
            try {
                const operand = parseUnary();
                return { type: "UnaryExpr", op: "+", operand, start: tok.start, end: operand.end };
            } finally {
                exitDepth();
            }
        }
        return parsePostfix();
    }

    function combinePropertyAccess(target, propertyName, end) {
        if (BLOCKED_KEYS.has(propertyName)) {
            throw new Error(`Disallowed property name '${propertyName}'`);
        }
        if (target.type === "RootMapExpr") {
            if (target.kind === "PARENT") {
                return { type: "ParentFieldExpr", fieldName: propertyName, start: target.start, end };
            }
            return { type: "ChildFieldExpr", fieldName: propertyName, start: target.start, end };
        }
        if (isSql && target.type === "ChildFieldExpr") {
            return { type: "ChildFieldExpr", fieldName: `${target.fieldName}.${propertyName}`, start: target.start, end };
        }
        return { type: "PropertyAccessExpr", target, propertyName, start: target.start, end };
    }

    function parsePostfix() {
        let val = parsePrimary();
        while (true) {
            if (match("PUNCT", ".")) {
                const propTok = consume();
                if (!propTok || (propTok.type !== "IDENT" && propTok.type !== "KEYWORD"
                    && propTok.type !== "BOOLEAN" && propTok.type !== "NULL")) {
                    throw new Error("Expected property name after '.'");
                }
                const propName = propTok.type === "IDENT" ? String(propTok.value) : propTok.raw;
                val = combinePropertyAccess(val, propName, propTok.end);
            } else if (match("PUNCT", "[")) {
                const strTok = consume();
                if (!strTok || strTok.type !== "STRING") {
                    throw new Error("Expected quoted property name inside '[...]'");
                }
                const closeTok = peek(0);
                if (!match("PUNCT", "]")) {
                    throw new Error("Expected ']' after property name");
                }
                val = combinePropertyAccess(val, String(strTok.value), closeTok.end);
            } else {
                break;
            }
        }
        return val;
    }

    function parsePrimary() {
        const tok = peek(0);
        if (!tok) {
            throw new Error("Unexpected end of filter expression");
        }
        if (tok.type === "NUMBER") {
            consume();
            return { type: "LiteralExpr", kind: "number", value: tok.value, start: tok.start, end: tok.end };
        }
        if (tok.type === "STRING") {
            consume();
            return { type: "LiteralExpr", kind: "string", value: tok.value, start: tok.start, end: tok.end };
        }
        if (tok.type === "BOOLEAN") {
            consume();
            return { type: "LiteralExpr", kind: "boolean", value: tok.value, start: tok.start, end: tok.end };
        }
        if (tok.type === "NULL") {
            consume();
            return { type: "LiteralExpr", kind: "null", value: null, start: tok.start, end: tok.end };
        }
        if (tok.type === "PARAM") {
            consume();
            return { type: "LiteralExpr", kind: "param", value: tok.value, start: tok.start, end: tok.end };
        }
        if (match("PUNCT", "(")) {
            enterDepth();
            try {
                const inner = parseTernary();
                const closeTok = peek(0);
                if (!match("PUNCT", ")")) {
                    throw new Error("Expected ')' in filter expression");
                }
                return { ...inner, parenthesized: true, start: tok.start, end: closeTok.end };
            } finally {
                exitDepth();
            }
        }
        if (tok.type === "IDENT") {
            consume();
            const identName = String(tok.value);
            if (!tok.bracketed && match("PUNCT", "(")) {
                const args = [];
                if (!match("PUNCT", ")")) {
                    do {
                        if (isSql) {
                            const starTok = peek(0);
                            if (starTok && starTok.type === "OP" && starTok.value === "*") {
                                consume();
                                args.push({ type: "LiteralExpr", kind: "star", value: "*", start: starTok.start, end: starTok.end });
                                continue;
                            }
                            matchKeyword("DISTINCT");
                        }
                        args.push(parseTernary());
                    } while (match("PUNCT", ","));
                    if (!match("PUNCT", ")")) {
                        throw new Error(`Expected ')' after arguments to ${identName}`);
                    }
                }
                const closeTok = tokens[pos - 1];
                const fnUpper = identName.toUpperCase();
                if (!isSupportedFunctionName(fnUpper, dialect)) {
                    throw new Error(`Unknown function '${identName}' in filter expression`);
                }
                return { type: "CallExpr", functionName: fnUpper, args, start: tok.start, end: closeTok.end };
            }
            if (!tok.bracketed && !isSql) {
                const lower = identName.toLowerCase();
                if (lower === "$parent") {
                    return { type: "RootMapExpr", kind: "PARENT", start: tok.start, end: tok.end };
                }
                if (lower === "$child" || lower === "$row") {
                    return { type: "RootMapExpr", kind: "CHILD", start: tok.start, end: tok.end };
                }
                if (lower === "parent") {
                    const next = peek(0);
                    if (next && next.type === "PUNCT" && (next.value === "." || next.value === "[")) {
                        return { type: "RootMapExpr", kind: "PARENT", start: tok.start, end: tok.end };
                    }
                }
            }
            if (BLOCKED_KEYS.has(identName)) {
                throw new Error(`Disallowed identifier '${identName}'`);
            }
            return { type: "ChildFieldExpr", fieldName: identName, start: tok.start, end: tok.end };
        }
        throw new Error(`Unexpected token '${tok.raw}' in filter expression`);
    }

    const ast = parseTernary();
    if (pos < tokens.length) {
        throw new Error(`Unexpected token '${tokens[pos].raw}' in filter expression`);
    }
    return { ast, source };
}

// ==================== AST <-> Tree Conversion ====================

export function createEmptyFilterTree(fields = []) {
    return {
        id: genId("grp"),
        type: "group",
        combinator: "AND",
        negated: false,
        children: [createEmptyRule(fields)]
    };
}

function createEmptyRule(fields = []) {
    return {
        id: genId("rule"),
        type: "rule",
        field: fields.length > 0 ? fields[0].name : "",
        op: "eq",
        rhsMode: "value",
        value: "",
        value2: "",
        valueTypeHint: "auto",
        touched: false
    };
}

function extractFieldRef(node, fields, opts) {
    if (!node) return null;
    if (node.type === "ChildFieldExpr") {
        return canonicalizeFieldName(node.fieldName, fields);
    }
    if (opts.dialect !== "sql" && node.type === "CallExpr" && node.functionName === "CHILD" && node.args.length === 1) {
        const arg = node.args[0];
        if (arg.type === "LiteralExpr" && arg.kind === "string" && String(arg.value).trim()) {
            return canonicalizeFieldName(String(arg.value).trim(), fields);
        }
    }
    if (opts.allowParentFields) {
        if (node.type === "ParentFieldExpr") {
            return canonicalizeFieldName(`$parent.${node.fieldName}`, fields);
        }
        if (node.type === "CallExpr" && node.functionName === "PARENT" && node.args.length === 1) {
            const arg = node.args[0];
            if (arg.type === "LiteralExpr" && arg.kind === "string" && String(arg.value).trim()) {
                return canonicalizeFieldName(`$parent.${String(arg.value).trim()}`, fields);
            }
        }
    }
    return null;
}

function extractLiteral(node) {
    if (!node) return null;
    if (node.type === "LiteralExpr") {
        if (node.kind === "string" || node.kind === "number" || node.kind === "boolean"
            || node.kind === "null" || node.kind === "param") {
            return { kind: node.kind, value: node.value };
        }
    }
    if (node.type === "UnaryExpr" && (node.op === "-" || node.op === "+")
        && node.operand?.type === "LiteralExpr" && node.operand.kind === "number") {
        const prefix = node.op === "-" ? "-" : "";
        return { kind: "number", value: prefix + node.operand.value };
    }
    return null;
}

function literalToHint(lit) {
    if (lit.kind === "param") return "param";
    if (lit.kind === "number") return "number";
    if (lit.kind === "boolean") return "boolean";
    if (lit.kind === "string") return "string";
    return "auto";
}

function literalToString(lit) {
    if (lit.value === null || lit.value === undefined) return "";
    return String(lit.value);
}

function makeRule(field, op, extra = {}) {
    return {
        id: genId("rule"),
        type: "rule",
        field,
        op,
        rhsMode: extra.rhsMode || "value",
        value: extra.value ?? "",
        value2: extra.value2 ?? "",
        valueTypeHint: extra.valueTypeHint || "auto",
        touched: true
    };
}

function makeRaw(source, node) {
    return {
        id: genId("raw"),
        type: "raw",
        expression: source.slice(node.start, node.end).trim()
    };
}

function makeGroup(combinator, children, negated = false) {
    return {
        id: genId("grp"),
        type: "group",
        combinator,
        negated,
        children
    };
}

function flattenBinary(node, targetOp, out) {
    if (node.type === "BinaryExpr" && node.op === targetOp && !node.parenthesized) {
        flattenBinary(node.left, targetOp, out);
        flattenBinary(node.right, targetOp, out);
    } else {
        out.push(node);
    }
}

function tryCollapseBetween(children) {
    if (children.length !== 2) return null;
    const [a, b] = children;
    if (a.type !== "rule" || b.type !== "rule") return null;
    if (a.rhsMode !== "value" || b.rhsMode !== "value") return null;
    if (a.field.toLowerCase() !== b.field.toLowerCase()) return null;
    if (a.op === "gte" && b.op === "lte") {
        return makeRule(a.field, "between", {
            value: a.value,
            value2: b.value,
            valueTypeHint: a.valueTypeHint
        });
    }
    if (a.op === "lte" && b.op === "gte") {
        return makeRule(a.field, "between", {
            value: b.value,
            value2: a.value,
            valueTypeHint: b.valueTypeHint
        });
    }
    return null;
}

function convertSqlLikePattern(field, patStr, negated) {
    if (patStr.length >= 3 && patStr.startsWith("%") && patStr.endsWith("%")) {
        const inner = patStr.slice(1, -1);
        if (!inner.includes("%") && !inner.includes("_")) {
            return makeRule(field, negated ? "not_contains" : "contains", { value: inner, valueTypeHint: "string" });
        }
    }
    if (!negated && patStr.length >= 2 && patStr.endsWith("%")) {
        const inner = patStr.slice(0, -1);
        if (!inner.includes("%") && !inner.includes("_")) {
            return makeRule(field, "starts_with", { value: inner, valueTypeHint: "string" });
        }
    }
    if (!negated && patStr.length >= 2 && patStr.startsWith("%")) {
        const inner = patStr.slice(1);
        if (!inner.includes("%") && !inner.includes("_")) {
            return makeRule(field, "ends_with", { value: inner, valueTypeHint: "string" });
        }
    }
    return makeRule(field, negated ? "not_like" : "like", { value: patStr, valueTypeHint: "string" });
}

function astToNode(node, source, fields, opts) {
    if (!node) return null;
    const isSql = opts.dialect === "sql";

    if (node.type === "BinaryExpr" && (node.op === "&&" || node.op === "||")) {
        const comb = node.op === "&&" ? "AND" : "OR";
        const parts = [];
        flattenBinary(node.left, node.op, parts);
        flattenBinary(node.right, node.op, parts);
        const children = parts.map(p => astToNode(p, source, fields, opts));
        if (node.parenthesized && node.op === "&&") {
            const betweenRule = tryCollapseBetween(children);
            if (betweenRule) return betweenRule;
        }
        return makeGroup(comb, children, false);
    }

    if (node.type === "UnaryExpr" && node.op === "!") {
        return convertNegated(node, node.operand, source, fields, opts);
    }

    if (!isSql && node.type === "CallExpr" && node.functionName === "NOT" && node.args.length === 1) {
        return convertNegated(node, node.args[0], source, fields, opts);
    }

    if (node.type === "BinaryExpr" && OP_SYMBOL_TO_KEY.has(node.op)) {
        const opKey = OP_SYMBOL_TO_KEY.get(node.op);
        const leftField = extractFieldRef(node.left, fields, opts);
        const rightField = extractFieldRef(node.right, fields, opts);
        const leftLit = extractLiteral(node.left);
        const rightLit = extractLiteral(node.right);

        if (leftField && rightLit && rightLit.kind !== "null") {
            return makeRule(leftField, opKey, {
                rhsMode: "value",
                value: literalToString(rightLit),
                valueTypeHint: literalToHint(rightLit)
            });
        }
        if (leftField && rightField) {
            return makeRule(leftField, opKey, {
                rhsMode: "field",
                value: rightField,
                valueTypeHint: "auto"
            });
        }
        if (leftLit && leftLit.kind !== "null" && rightField) {
            return makeRule(rightField, FLIP_OP_MAP.get(opKey) || opKey, {
                rhsMode: "value",
                value: literalToString(leftLit),
                valueTypeHint: literalToHint(leftLit)
            });
        }
        return makeRaw(source, node);
    }

    if (node.type === "BetweenExpr") {
        const targetField = extractFieldRef(node.target, fields, opts);
        const loLit = extractLiteral(node.lo);
        const hiLit = extractLiteral(node.hi);
        if (!node.negated && targetField && loLit && hiLit && loLit.kind !== "null" && hiLit.kind !== "null") {
            return makeRule(targetField, "between", {
                value: literalToString(loLit),
                value2: literalToString(hiLit),
                valueTypeHint: literalToHint(loLit)
            });
        }
        return makeRaw(source, node);
    }

    if (node.type === "IsNullExpr") {
        const targetField = extractFieldRef(node.target, fields, opts);
        if (targetField) {
            return makeRule(targetField, node.negated ? "is_not_null" : "is_null");
        }
        return makeRaw(source, node);
    }

    if (node.type === "LikeExpr") {
        const targetField = extractFieldRef(node.target, fields, opts);
        const patLit = extractLiteral(node.pattern);
        if (targetField && patLit && patLit.kind === "string") {
            if (isSql) {
                return convertSqlLikePattern(targetField, String(patLit.value), node.negated);
            }
            return makeRule(targetField, node.negated ? "not_like" : "like", {
                value: String(patLit.value),
                valueTypeHint: "string"
            });
        }
        return makeRaw(source, node);
    }

    if (node.type === "InExpr") {
        const targetField = extractFieldRef(node.target, fields, opts);
        if (targetField && node.options.length > 0) {
            const lits = node.options.map(extractLiteral);
            if (lits.every(Boolean)) {
                return makeRule(targetField, node.negated ? "not_in" : "in", {
                    value: lits.map(l => formatListItemForInput(l, opts.dialect)).join(", "),
                    valueTypeHint: "auto"
                });
            }
        }
        return makeRaw(source, node);
    }

    if (!isSql && node.type === "CallExpr") {
        if (node.functionName === "CONTAINS" && node.args.length === 2) {
            const f = extractFieldRef(node.args[0], fields, opts);
            const lit = extractLiteral(node.args[1]);
            if (f && lit && lit.kind === "string") {
                return makeRule(f, "contains", { value: String(lit.value), valueTypeHint: "string" });
            }
        }
        if (node.functionName === "STARTSWITH" && node.args.length === 2) {
            const f = extractFieldRef(node.args[0], fields, opts);
            const lit = extractLiteral(node.args[1]);
            if (f && lit && lit.kind === "string") {
                return makeRule(f, "starts_with", { value: String(lit.value), valueTypeHint: "string" });
            }
        }
        if (node.functionName === "ENDSWITH" && node.args.length === 2) {
            const f = extractFieldRef(node.args[0], fields, opts);
            const lit = extractLiteral(node.args[1]);
            if (f && lit && lit.kind === "string") {
                return makeRule(f, "ends_with", { value: String(lit.value), valueTypeHint: "string" });
            }
        }
        if (node.functionName === "ISBLANK" && node.args.length === 1) {
            const f = extractFieldRef(node.args[0], fields, opts);
            if (f) {
                return makeRule(f, "is_blank");
            }
        }
    }

    return makeRaw(source, node);
}

function convertNegated(outerNode, inner, source, fields, opts) {
    if (!inner) return makeRaw(source, outerNode);
    const isSql = opts.dialect === "sql";

    if (!isSql && inner.type === "CallExpr" && inner.functionName === "CONTAINS" && inner.args.length === 2) {
        const f = extractFieldRef(inner.args[0], fields, opts);
        const lit = extractLiteral(inner.args[1]);
        if (f && lit && lit.kind === "string") {
            return makeRule(f, "not_contains", { value: String(lit.value), valueTypeHint: "string" });
        }
    }
    if (!isSql && inner.type === "CallExpr" && inner.functionName === "ISBLANK" && inner.args.length === 1) {
        const f = extractFieldRef(inner.args[0], fields, opts);
        if (f) {
            return makeRule(f, "is_not_blank");
        }
    }
    if (inner.type === "IsNullExpr") {
        const f = extractFieldRef(inner.target, fields, opts);
        if (f) {
            return makeRule(f, inner.negated ? "is_null" : "is_not_null");
        }
    }
    if (inner.type === "LikeExpr") {
        const f = extractFieldRef(inner.target, fields, opts);
        const pat = extractLiteral(inner.pattern);
        if (f && pat && pat.kind === "string") {
            if (isSql) {
                return convertSqlLikePattern(f, String(pat.value), !inner.negated);
            }
            return makeRule(f, inner.negated ? "like" : "not_like", { value: String(pat.value), valueTypeHint: "string" });
        }
    }
    if (inner.type === "InExpr") {
        const f = extractFieldRef(inner.target, fields, opts);
        if (f && inner.options.length > 0) {
            const lits = inner.options.map(extractLiteral);
            if (lits.every(Boolean)) {
                return makeRule(f, inner.negated ? "in" : "not_in", {
                    value: lits.map(l => formatListItemForInput(l, opts.dialect)).join(", "),
                    valueTypeHint: "auto"
                });
            }
        }
    }
    if (inner.type === "BinaryExpr" && (inner.op === "&&" || inner.op === "||")) {
        const innerNode = astToNode(inner, source, fields, opts);
        if (innerNode.type === "group") {
            return { ...innerNode, negated: !innerNode.negated };
        }
        return makeGroup("AND", [innerNode], true);
    }
    if (inner.parenthesized) {
        const innerNode = astToNode(inner, source, fields, opts);
        if (innerNode.type === "rule") {
            return makeGroup("AND", [innerNode], true);
        }
        if (innerNode.type === "group") {
            return { ...innerNode, negated: !innerNode.negated };
        }
    }
    return makeRaw(source, outerNode);
}

export function parseFilterExpressionToTree(input, fields = [], opts = {}) {
    const normOpts = normalizeOpts(opts);
    const raw = String(input ?? "").trim();
    if (!raw) {
        return { ok: true, tree: createEmptyFilterTree(fields) };
    }
    let parsed;
    try {
        parsed = parseFilterExpression(raw, normOpts);
    } catch (err) {
        return { ok: false, error: err instanceof Error ? err.message : String(err) };
    }
    const rootNode = astToNode(parsed.ast, parsed.source, fields, normOpts);
    if (rootNode.type === "group") {
        return { ok: true, tree: rootNode };
    }
    return { ok: true, tree: makeGroup("AND", [rootNode], false) };
}

function hasMatchingOuterParens(expr) {
    if (!expr.startsWith("(") || !expr.endsWith(")")) return false;
    let depth = 0;
    let quote = null;
    for (let i = 0; i < expr.length; i++) {
        const c = expr[i];
        if (quote) {
            if (c === "\\") { i++; continue; }
            if (c === quote) quote = null;
            continue;
        }
        if (c === "'" || c === '"') { quote = c; continue; }
        if (c === "(") depth++;
        else if (c === ")") {
            depth--;
            if (depth === 0 && i < expr.length - 1) return false;
        }
    }
    return depth === 0;
}

function needsParensForRaw(rawExpr, opts) {
    if (hasMatchingOuterParens(rawExpr)) return false;
    try {
        const tokens = tokenizeFilterExpression(rawExpr, opts);
        let depth = 0;
        for (const t of tokens) {
            if (t.type === "PUNCT" && t.value === "(") depth++;
            else if (t.type === "PUNCT" && t.value === ")") depth = Math.max(0, depth - 1);
            else if (depth === 0) {
                if (t.type === "OP" && (t.value === "&&" || t.value === "||")) return true;
                if (t.type === "PUNCT" && t.value === "?") return true;
            }
        }
    } catch {
        return true;
    }
    return false;
}

function serializeRule(rule, fields, opts) {
    const isSql = opts.dialect === "sql";
    const fieldName = String(rule.field || "").trim();
    if (!fieldName) {
        return { expr: "", incomplete: true };
    }
    const fieldMeta = findFieldMeta(fields, fieldName);
    const fieldId = formatFieldIdentifier(fieldName, opts);
    const op = rule.op || "eq";

    if (UNARY_OPS.has(op)) {
        switch (op) {
            case "is_null": return { expr: `${fieldId} IS NULL`, incomplete: false };
            case "is_not_null": return { expr: `${fieldId} IS NOT NULL`, incomplete: false };
            case "is_blank": return { expr: `ISBLANK(${fieldId})`, incomplete: false };
            case "is_not_blank": return { expr: `!ISBLANK(${fieldId})`, incomplete: false };
        }
    }

    if (COMPARE_OPS.has(op)) {
        const sym = COMPARE_OPS.get(op);
        if (rule.rhsMode === "field") {
            const rhsField = String(rule.value || "").trim();
            if (!rhsField) return { expr: "", incomplete: true };
            return { expr: `${fieldId} ${sym} ${formatFieldIdentifier(rhsField, opts)}`, incomplete: false };
        }
        const val = String(rule.value ?? "").trim();
        if (!val) return { expr: "", incomplete: true };
        const lit = formatScalarLiteral(val, fieldMeta, rule.valueTypeHint || "auto", opts);
        return { expr: `${fieldId} ${sym} ${lit}`, incomplete: false };
    }

    if (op === "between") {
        const loRaw = String(rule.value ?? "").trim();
        const hiRaw = String(rule.value2 ?? "").trim();
        if (!loRaw || !hiRaw) return { expr: "", incomplete: true };
        const lo = formatScalarLiteral(loRaw, fieldMeta, rule.valueTypeHint || "auto", opts);
        const hi = formatScalarLiteral(hiRaw, fieldMeta, rule.valueTypeHint || "auto", opts);
        return {
            expr: isSql
                ? `${fieldId} BETWEEN ${lo} AND ${hi}`
                : `(${fieldId} >= ${lo} AND ${fieldId} <= ${hi})`,
            incomplete: false
        };
    }

    if (op === "in" || op === "not_in") {
        const items = parseListInput(rule.value, opts.dialect);
        if (items.length === 0) return { expr: "", incomplete: true };
        const serializedItems = items.map(it => (
            it.quoted
                ? quoteLiteralString(it.value, opts.dialect)
                : formatScalarLiteral(it.value, fieldMeta, rule.valueTypeHint || "auto", opts)
        ));
        const kw = op === "not_in" ? "NOT IN" : "IN";
        return { expr: `${fieldId} ${kw} (${serializedItems.join(", ")})`, incomplete: false };
    }

    const val = String(rule.value ?? "").trim();
    if (!val) return { expr: "", incomplete: true };

    if (isSql) {
        const esc = escapeSqlSingleQuoted(val);
        switch (op) {
            case "contains": return { expr: `${fieldId} LIKE '%${esc}%'`, incomplete: false };
            case "not_contains": return { expr: `${fieldId} NOT LIKE '%${esc}%'`, incomplete: false };
            case "starts_with": return { expr: `${fieldId} LIKE '${esc}%'`, incomplete: false };
            case "ends_with": return { expr: `${fieldId} LIKE '%${esc}'`, incomplete: false };
            case "like": return { expr: `${fieldId} LIKE '${esc}'`, incomplete: false };
            case "not_like": return { expr: `${fieldId} NOT LIKE '${esc}'`, incomplete: false };
            default: return { expr: "", incomplete: true };
        }
    }

    const quoted = quoteLiteralString(val, opts.dialect);
    switch (op) {
        case "contains": return { expr: `CONTAINS(${fieldId}, ${quoted})`, incomplete: false };
        case "not_contains": return { expr: `!CONTAINS(${fieldId}, ${quoted})`, incomplete: false };
        case "starts_with": return { expr: `STARTSWITH(${fieldId}, ${quoted})`, incomplete: false };
        case "ends_with": return { expr: `ENDSWITH(${fieldId}, ${quoted})`, incomplete: false };
        case "like": return { expr: `${fieldId} LIKE ${quoted}`, incomplete: false };
        case "not_like": return { expr: `${fieldId} NOT LIKE ${quoted}`, incomplete: false };
        default: return { expr: "", incomplete: true };
    }
}

export function filterTreeToExpression(tree, fields = [], opts = {}) {
    const normOpts = normalizeOpts(opts);
    let incompleteCount = 0;
    let activeCount = 0;

    function visitGroup(group, isRoot) {
        const parts = [];
        for (const child of group.children || []) {
            if (child.type === "rule") {
                const res = serializeRule(child, fields, normOpts);
                if (res.incomplete) {
                    incompleteCount++;
                } else {
                    activeCount++;
                    parts.push({ expr: res.expr, isRaw: false });
                }
            } else if (child.type === "raw") {
                const rawExpr = String(child.expression || "").trim();
                if (!rawExpr) {
                    incompleteCount++;
                } else {
                    activeCount++;
                    parts.push({ expr: rawExpr, isRaw: true });
                }
            } else if (child.type === "group") {
                const sub = visitGroup(child, false);
                if (sub) {
                    parts.push({ expr: sub, isRaw: false });
                }
            }
        }
        if (parts.length === 0) return "";
        const joined = parts
            .map(p => (parts.length > 1 && p.isRaw && needsParensForRaw(p.expr, normOpts) ? `(${p.expr})` : p.expr))
            .join(` ${group.combinator === "OR" ? "OR" : "AND"} `);
        if (group.negated) {
            return `NOT (${joined})`;
        }
        if (!isRoot && parts.length > 1) {
            return `(${joined})`;
        }
        return joined;
    }

    const expression = tree ? visitGroup(tree, true) : "";
    return { expression, incompleteCount, activeCount };
}

// ==================== Shared Field Helpers & Builder Renderer ====================

function normalizeFieldObjects(rawFields) {
    const out = [];
    const seen = new Set();
    if (!Array.isArray(rawFields)) return out;
    for (const f of rawFields) {
        if (!f || !f.name) continue;
        const name = String(f.name).trim();
        const key = name.toLowerCase();
        if (!name || seen.has(key)) continue;
        seen.add(key);
        out.push({
            name,
            label: f.label && String(f.label).trim() ? String(f.label).trim() : name,
            dataType: f.dataType ? String(f.dataType).trim().toUpperCase() : "STRING",
            group: f.group && String(f.group).trim() ? String(f.group).trim() : "",
            sampleValues: Array.isArray(f.sampleValues) ? f.sampleValues.map(v => String(v)) : []
        });
    }
    return out;
}

function normalizeFieldsList(filterFields, fallbackColumns) {
    if (Array.isArray(filterFields) && filterFields.length > 0) {
        return normalizeFieldObjects(filterFields);
    }
    const out = [];
    const seen = new Set();
    if (Array.isArray(fallbackColumns)) {
        for (const c of fallbackColumns) {
            if (!c || c.expression || !c.fieldName) continue;
            const name = String(c.fieldName).trim();
            const key = name.toLowerCase();
            if (!name || seen.has(key)) continue;
            seen.add(key);
            const fmt = String(c.format || "AUTO").toUpperCase();
            const dataType = fmt === "INTEGER" ? "INTEGER"
                : (fmt === "DECIMAL" || fmt === "CURRENCY" || fmt === "PERCENT") ? "DECIMAL"
                    : fmt === "BOOLEAN" ? "BOOLEAN"
                        : fmt === "DATE" ? "DATE"
                            : fmt === "TIMESTAMP" ? "TIMESTAMP"
                                : "STRING";
            out.push({
                name,
                label: c.label && String(c.label).trim() ? String(c.label).trim() : name,
                dataType,
                group: "",
                sampleValues: []
            });
        }
    }
    return out;
}

function fieldsSignature(fields) {
    return fields.map(f => `${f.name}:${f.label}:${f.dataType}:${f.group}:${f.sampleValues.join("\u0001")}`).join("\u0002");
}

function treeHasTouchedOrMultiple(group) {
    if (!group) return false;
    const children = group.children || [];
    if (children.length > 1) return true;
    for (const c of children) {
        if (c.type === "group") return true;
        if (c.type === "raw" && String(c.expression || "").trim() !== "") return true;
        if (c.type === "rule" && c.touched) return true;
    }
    return false;
}

function canonicalizeTreeFields(group, fields) {
    if (!group || fields.length === 0) return;
    for (const c of group.children || []) {
        if (c.type === "group") {
            canonicalizeTreeFields(c, fields);
        } else if (c.type === "rule") {
            if (c.field) c.field = canonicalizeFieldName(c.field, fields);
            if (c.rhsMode === "field" && c.value) c.value = canonicalizeFieldName(c.value, fields);
        }
    }
}

function createBuilderPanelRenderer({
    idPrefix,
    panelEl,
    opts,
    getFields,
    getRhsFields,
    getTree,
    setTree,
    getParseError,
    setParseError,
    getValidationMessage,
    setValidationMessage,
    onModelChange,
    onApply,
    onReturnToExpression
}) {
    function getDatalistId(fieldName) {
        const safe = String(fieldName || "").replace(/[^A-Za-z0-9_-]/g, "_");
        return `${idPrefix}-fb-dl-${safe}`;
    }

    function appendFieldOptions(sel, listFields, selectedField) {
        const hasMatch = selectedField && listFields.some(f => f.name.toLowerCase() === selectedField.toLowerCase());
        if (!selectedField) {
            const blank = document.createElement("option");
            blank.value = "";
            blank.textContent = "Select field…";
            sel.appendChild(blank);
        } else if (!hasMatch) {
            const missing = document.createElement("option");
            missing.value = selectedField;
            missing.textContent = selectedField;
            missing.selected = true;
            sel.appendChild(missing);
        }

        const distinctGroups = new Set(listFields.map(f => f.group).filter(Boolean));
        const makeOption = (f) => {
            const opt = document.createElement("option");
            opt.value = f.name;
            opt.textContent = f.label !== f.name ? `${f.label} (${f.name})` : f.name;
            if (hasMatch && f.name.toLowerCase() === selectedField.toLowerCase()) {
                opt.selected = true;
            }
            return opt;
        };

        if (distinctGroups.size === 0) {
            for (const f of listFields) {
                sel.appendChild(makeOption(f));
            }
            return;
        }

        const ungrouped = listFields.filter(f => !f.group);
        for (const f of ungrouped) {
            sel.appendChild(makeOption(f));
        }
        const byGroup = new Map();
        for (const f of listFields) {
            if (!f.group) continue;
            if (!byGroup.has(f.group)) byGroup.set(f.group, []);
            byGroup.get(f.group).push(f);
        }
        for (const [grpLabel, grpFields] of byGroup.entries()) {
            const og = document.createElement("optgroup");
            og.label = grpLabel;
            for (const f of grpFields) {
                og.appendChild(makeOption(f));
            }
            sel.appendChild(og);
        }
    }

    function createFieldSelectOrInput(selectedField, listFields, { datasetKey, className, ariaLabel, onChange }) {
        if (listFields.length === 0) {
            const inp = document.createElement("input");
            inp.type = "text";
            inp.className = className;
            inp.dataset[datasetKey] = "";
            inp.setAttribute("aria-label", ariaLabel);
            inp.placeholder = "Field name";
            inp.value = selectedField || "";
            inp.addEventListener("input", () => onChange(inp.value, false));
            inp.addEventListener("keydown", (e) => {
                if (e.key === "Enter" && onApply) {
                    e.preventDefault();
                    onApply();
                }
            });
            return inp;
        }
        const sel = document.createElement("select");
        sel.className = className;
        sel.dataset[datasetKey] = "";
        sel.setAttribute("aria-label", ariaLabel);
        appendFieldOptions(sel, listFields, selectedField);
        sel.addEventListener("change", () => onChange(sel.value, true));
        return sel;
    }

    function buildValueInput(rule, fieldMeta, fieldIdxKey, isSecond = false) {
        const dt = normalizeDataType(fieldMeta?.dataType);
        const currentVal = isSecond ? rule.value2 : rule.value;
        const propKey = isSecond ? "value2" : "value";
        const dataAttr = isSecond ? "fbValue2" : "fbValue";
        const labelText = isSecond ? "Upper value" : "Filter value";

        if (dt === "BOOLEAN") {
            const sel = document.createElement("select");
            sel.className = "rpt-fb-value";
            sel.dataset[dataAttr] = "";
            sel.setAttribute("aria-label", labelText);
            for (const [val, txt] of [["", "Select…"], ["true", "true"], ["false", "false"]]) {
                const opt = document.createElement("option");
                opt.value = val;
                opt.textContent = txt;
                if (String(currentVal).toLowerCase() === val) opt.selected = true;
                sel.appendChild(opt);
            }
            sel.addEventListener("change", () => {
                rule[propKey] = sel.value;
                rule.touched = true;
                rule.valueTypeHint = "boolean";
                setValidationMessage("");
                onModelChange();
            });
            return sel;
        }

        const inp = document.createElement("input");
        const isDateInput = dt === "DATE" && (!currentVal || /^\d{4}-\d{2}-\d{2}$/.test(String(currentVal).trim()));
        inp.type = isDateInput ? "date" : "text";
        if (!isDateInput && (dt === "INTEGER" || dt === "DECIMAL")) {
            inp.inputMode = "decimal";
        }
        inp.className = "rpt-fb-value";
        inp.dataset[dataAttr] = "";
        inp.setAttribute("aria-label", labelText);
        inp.value = currentVal ?? "";

        if (rule.op === "in" || rule.op === "not_in") {
            inp.classList.add("rpt-fb-value-list");
            const samples = (fieldMeta?.sampleValues || []).slice(0, 2);
            inp.placeholder = samples.length > 0 ? `e.g. ${samples.join(", ")}` : "val1, val2, …";
        } else if (rule.op === "like" || rule.op === "not_like") {
            inp.placeholder = "SQL LIKE pattern (e.g. %Hard%)";
        } else if (rule.op === "contains" || rule.op === "not_contains") {
            inp.placeholder = "Substring…";
        } else if (rule.op === "starts_with") {
            inp.placeholder = "Prefix…";
        } else if (rule.op === "ends_with") {
            inp.placeholder = "Suffix…";
        } else if (isSecond) {
            inp.placeholder = "Max…";
        } else if (rule.op === "between") {
            inp.placeholder = "Min…";
        } else if (opts.dialect === "sql" && (dt === "INTEGER" || dt === "DECIMAL")) {
            inp.placeholder = "Number or :param…";
        } else if (dt === "INTEGER" || dt === "DECIMAL") {
            inp.placeholder = "Number…";
        } else {
            inp.placeholder = opts.dialect === "sql" ? "Value or :param…" : "Value…";
        }

        const canAttachDatalist = !isDateInput
            && rule.op !== "in" && rule.op !== "not_in"
            && rule.op !== "like" && rule.op !== "not_like"
            && fieldMeta && fieldMeta.sampleValues.length > 0;
        if (canAttachDatalist) {
            inp.setAttribute("list", getDatalistId(fieldIdxKey));
        }

        inp.addEventListener("input", () => {
            rule[propKey] = inp.value;
            rule.touched = true;
            setValidationMessage("");
            onModelChange();
        });
        inp.addEventListener("keydown", (e) => {
            if (e.key === "Enter" && onApply) {
                e.preventDefault();
                onApply();
            }
        });
        return inp;
    }

    function renderGroup(group, parentGroup, depth) {
        const fields = getFields();
        const rhsFields = getRhsFields() || fields;
        const tree = getTree();

        const card = document.createElement("div");
        card.className = "rpt-fb-group";
        if (depth > 0) card.classList.add("rpt-fb-group-nested");
        if (group.negated) card.classList.add("is-negated");
        card.dataset.fbGroupId = group.id;

        const head = document.createElement("div");
        head.className = "rpt-fb-group-head";

        const left = document.createElement("div");
        left.className = "rpt-fb-group-logic";

        const matchLbl = document.createElement("span");
        matchLbl.className = "rpt-fb-group-label";
        matchLbl.textContent = "Match";

        const combWrap = document.createElement("div");
        combWrap.className = "mode-toggle";
        combWrap.setAttribute("role", "group");
        combWrap.setAttribute("aria-label", "Group logical operator");

        for (const [comb, text] of [["AND", "ALL (AND)"], ["OR", "ANY (OR)"]]) {
            const btn = document.createElement("button");
            btn.type = "button";
            btn.className = "mode-btn";
            btn.dataset.fbCombinator = comb;
            const active = (group.combinator || "AND") === comb;
            btn.classList.toggle("active", active);
            btn.setAttribute("aria-pressed", String(active));
            btn.textContent = text;
            btn.addEventListener("click", () => {
                group.combinator = comb;
                setValidationMessage("");
                render();
                onModelChange();
            });
            combWrap.appendChild(btn);
        }

        const notLbl = document.createElement("label");
        notLbl.className = "rpt-fb-not-toggle";
        const notChk = document.createElement("input");
        notChk.type = "checkbox";
        notChk.dataset.fbNegate = "";
        notChk.checked = Boolean(group.negated);
        notChk.addEventListener("change", () => {
            group.negated = notChk.checked;
            setValidationMessage("");
            render();
            onModelChange();
        });
        notLbl.append(notChk, document.createTextNode(" NOT"));

        left.append(matchLbl, combWrap, notLbl);

        const right = document.createElement("div");
        right.className = "rpt-fb-group-actions";

        const addRuleBtn = document.createElement("button");
        addRuleBtn.type = "button";
        addRuleBtn.className = "btn btn-mini btn-secondary";
        addRuleBtn.dataset.fbAddRule = "";
        addRuleBtn.textContent = "+ Condition";
        addRuleBtn.addEventListener("click", () => {
            group.children.push(createEmptyRule(fields));
            setValidationMessage("");
            render();
            onModelChange();
        });
        right.appendChild(addRuleBtn);

        if (depth < MAX_GROUP_DEPTH) {
            const addGrpBtn = document.createElement("button");
            addGrpBtn.type = "button";
            addGrpBtn.className = "btn btn-mini btn-secondary";
            addGrpBtn.dataset.fbAddGroup = "";
            addGrpBtn.textContent = "+ Group";
            addGrpBtn.addEventListener("click", () => {
                group.children.push(makeGroup(group.combinator === "AND" ? "OR" : "AND", [createEmptyRule(fields)], false));
                setValidationMessage("");
                render();
                onModelChange();
            });
            right.appendChild(addGrpBtn);
        }

        const addRawBtn = document.createElement("button");
        addRawBtn.type = "button";
        addRawBtn.className = "btn btn-mini btn-secondary";
        addRawBtn.dataset.fbAddRaw = "";
        addRawBtn.textContent = "+ Expr";
        addRawBtn.addEventListener("click", () => {
            group.children.push({ id: genId("raw"), type: "raw", expression: "" });
            setValidationMessage("");
            render();
            onModelChange();
        });
        right.appendChild(addRawBtn);

        if (parentGroup) {
            const rmGrpBtn = document.createElement("button");
            rmGrpBtn.type = "button";
            rmGrpBtn.className = "btn btn-mini rpt-fb-remove-btn";
            rmGrpBtn.dataset.fbRemoveGroup = "";
            rmGrpBtn.title = "Remove group";
            rmGrpBtn.setAttribute("aria-label", "Remove group");
            rmGrpBtn.textContent = "×";
            rmGrpBtn.addEventListener("click", () => {
                const idx = parentGroup.children.indexOf(group);
                if (idx >= 0) parentGroup.children.splice(idx, 1);
                setValidationMessage("");
                render();
                onModelChange();
            });
            right.appendChild(rmGrpBtn);
        }

        head.append(left, right);
        card.appendChild(head);

        const body = document.createElement("div");
        body.className = "rpt-fb-group-body";

        if (!group.children || group.children.length === 0) {
            const empty = document.createElement("div");
            empty.className = "rpt-fb-empty";
            empty.textContent = "No conditions in this group.";
            body.appendChild(empty);
        } else {
            for (const child of group.children) {
                if (child.type === "group") {
                    body.appendChild(renderGroup(child, group, depth + 1));
                } else if (child.type === "raw") {
                    body.appendChild(renderRawRow(child, group, tree));
                } else {
                    body.appendChild(renderRuleRow(child, group, fields, rhsFields, tree));
                }
            }
        }

        card.appendChild(body);
        return card;
    }

    function renderRuleRow(rule, parentGroup, fields, rhsFields, tree) {
        const row = document.createElement("div");
        row.className = "rpt-fb-rule";
        row.dataset.fbRuleId = rule.id;

        const fieldMeta = findFieldMeta(fields, rule.field);
        const fieldControl = createFieldSelectOrInput(rule.field, fields, {
            datasetKey: "fbField",
            className: "rpt-fb-field",
            ariaLabel: "Filter field",
            onChange: (nextField, isSelect) => {
                const prevMeta = findFieldMeta(fields, rule.field);
                const nextMeta = findFieldMeta(fields, nextField);
                rule.field = nextField;
                rule.touched = true;
                setValidationMessage("");
                if (!isSelect) {
                    onModelChange();
                    return;
                }
                const prevType = normalizeDataType(prevMeta?.dataType);
                const nextType = normalizeDataType(nextMeta?.dataType);
                const allowedOps = getOpsForField(nextMeta, null, opts.dialect);
                if (!allowedOps.includes(rule.op)) {
                    rule.op = "eq";
                    rule.value2 = "";
                }
                if (nextType !== prevType && rule.rhsMode === "value") {
                    if (nextType === "BOOLEAN") {
                        const lower = String(rule.value || "").trim().toLowerCase();
                        rule.value = (lower === "true" || lower === "false") ? lower : "";
                    } else if (prevType === "BOOLEAN") {
                        rule.value = "";
                    }
                    rule.valueTypeHint = "auto";
                }
                render();
                onModelChange();
            }
        });
        row.appendChild(fieldControl);

        const opSel = document.createElement("select");
        opSel.className = "rpt-fb-op";
        opSel.dataset.fbOp = "";
        opSel.setAttribute("aria-label", "Filter operator");
        for (const opKey of getOpsForField(fieldMeta, rule.op, opts.dialect)) {
            const opt = document.createElement("option");
            opt.value = opKey;
            opt.textContent = OP_LABEL_MAP.get(opKey) || opKey;
            if (rule.op === opKey) opt.selected = true;
            opSel.appendChild(opt);
        }
        opSel.addEventListener("change", () => {
            const prevOp = rule.op;
            rule.op = opSel.value;
            rule.touched = true;
            setValidationMessage("");
            if (!COMPARE_OPS.has(rule.op)) {
                rule.rhsMode = "value";
            }
            if (rule.op !== "between" && prevOp === "between") {
                rule.value2 = "";
            }
            render();
            onModelChange();
        });
        row.appendChild(opSel);

        if (COMPARE_OPS.has(rule.op)) {
            const toggleBtn = document.createElement("button");
            toggleBtn.type = "button";
            toggleBtn.className = "btn btn-mini rpt-fb-rhs-toggle";
            toggleBtn.dataset.fbRhsToggle = "";
            const isFieldRhs = rule.rhsMode === "field";
            toggleBtn.classList.toggle("is-field", isFieldRhs);
            toggleBtn.textContent = isFieldRhs ? "Field" : "Val";
            toggleBtn.title = "Switch between literal value and comparing against another field";
            toggleBtn.addEventListener("click", () => {
                rule.rhsMode = rule.rhsMode === "field" ? "value" : "field";
                rule.value = "";
                rule.touched = true;
                setValidationMessage("");
                render();
                onModelChange();
            });
            row.appendChild(toggleBtn);

            if (isFieldRhs) {
                const rhsControl = createFieldSelectOrInput(rule.value, rhsFields, {
                    datasetKey: "fbRhsField",
                    className: "rpt-fb-value",
                    ariaLabel: "Compare against field",
                    onChange: (nextVal) => {
                        rule.value = nextVal;
                        rule.touched = true;
                        setValidationMessage("");
                        onModelChange();
                    }
                });
                row.appendChild(rhsControl);
            } else {
                row.appendChild(buildValueInput(rule, fieldMeta, fieldMeta?.name || rule.field, false));
            }
        } else if (rule.op === "between") {
            const fk = fieldMeta?.name || rule.field;
            row.appendChild(buildValueInput(rule, fieldMeta, fk, false));
            const sep = document.createElement("span");
            sep.className = "rpt-fb-between-sep";
            sep.textContent = "and";
            row.appendChild(sep);
            row.appendChild(buildValueInput(rule, fieldMeta, fk, true));
        } else if (!UNARY_OPS.has(rule.op)) {
            row.appendChild(buildValueInput(rule, fieldMeta, fieldMeta?.name || rule.field, false));
        }

        const rmBtn = document.createElement("button");
        rmBtn.type = "button";
        rmBtn.className = "btn btn-mini rpt-fb-remove-btn";
        rmBtn.dataset.fbRemoveRule = "";
        rmBtn.title = "Remove condition";
        rmBtn.setAttribute("aria-label", "Remove condition");
        rmBtn.textContent = "×";
        rmBtn.addEventListener("click", () => {
            const idx = parentGroup.children.indexOf(rule);
            if (idx >= 0) parentGroup.children.splice(idx, 1);
            if (parentGroup === tree && parentGroup.children.length === 0) {
                parentGroup.children.push(createEmptyRule(fields));
            }
            setValidationMessage("");
            render();
            onModelChange();
        });
        row.appendChild(rmBtn);
        return row;
    }

    function renderRawRow(rawNode, parentGroup, tree) {
        const fields = getFields();
        const row = document.createElement("div");
        row.className = "rpt-fb-raw-row";
        row.dataset.fbRawId = rawNode.id;

        const badge = document.createElement("span");
        badge.className = "rpt-fb-raw-badge";
        badge.textContent = "Expr";

        const inp = document.createElement("input");
        inp.type = "text";
        inp.className = "rpt-fb-raw-input";
        inp.dataset.fbRawInput = "";
        inp.setAttribute("aria-label", "Custom predicate expression");
        inp.placeholder = opts.dialect === "sql"
            ? "Custom SQL predicate (e.g. price * stock > 500)"
            : "Custom predicate (e.g. price * stock > 500)";
        inp.value = rawNode.expression || "";
        inp.addEventListener("input", () => {
            rawNode.expression = inp.value;
            setValidationMessage("");
            onModelChange();
        });
        inp.addEventListener("keydown", (e) => {
            if (e.key === "Enter" && onApply) {
                e.preventDefault();
                onApply();
            }
        });

        const rmBtn = document.createElement("button");
        rmBtn.type = "button";
        rmBtn.className = "btn btn-mini rpt-fb-remove-btn";
        rmBtn.dataset.fbRemoveRaw = "";
        rmBtn.title = "Remove expression";
        rmBtn.setAttribute("aria-label", "Remove expression");
        rmBtn.textContent = "×";
        rmBtn.addEventListener("click", () => {
            const idx = parentGroup.children.indexOf(rawNode);
            if (idx >= 0) parentGroup.children.splice(idx, 1);
            if (parentGroup === tree && parentGroup.children.length === 0) {
                parentGroup.children.push(createEmptyRule(fields));
            }
            setValidationMessage("");
            render();
            onModelChange();
        });

        row.append(badge, inp, rmBtn);
        return row;
    }

    function renderDatalists(host, fields) {
        for (const f of fields) {
            if (!f.sampleValues || f.sampleValues.length === 0) continue;
            if (normalizeDataType(f.dataType) === "BOOLEAN") continue;
            const dl = document.createElement("datalist");
            dl.id = getDatalistId(f.name);
            for (const s of f.sampleValues) {
                const opt = document.createElement("option");
                opt.value = s;
                dl.appendChild(opt);
            }
            host.appendChild(dl);
        }
    }

    function updatePreviewFooter(res) {
        if (!panelEl) return;
        const previewEl = panelEl.querySelector("[data-fb-preview]");
        if (previewEl) {
            previewEl.textContent = res.expression || "(none)";
        }
        const statusEl = panelEl.querySelector("[data-fb-status]");
        if (statusEl) {
            const validationMessage = getValidationMessage();
            const tree = getTree();
            if (validationMessage) {
                statusEl.textContent = validationMessage;
                statusEl.className = "rpt-fb-status is-error";
            } else if (res.incompleteCount > 0 && res.activeCount > 0) {
                statusEl.textContent = `${res.incompleteCount} incomplete ${res.incompleteCount === 1 ? "condition" : "conditions"} skipped`;
                statusEl.className = "rpt-fb-status is-warn";
            } else if (res.incompleteCount > 0 && treeHasTouchedOrMultiple(tree)) {
                statusEl.textContent = "Complete all condition fields to build a filter";
                statusEl.className = "rpt-fb-status is-warn";
            } else {
                statusEl.textContent = "";
                statusEl.className = "rpt-fb-status hidden";
            }
        }
    }

    function render() {
        if (!panelEl) return;
        const fields = getFields();
        const parseError = getParseError();
        panelEl.textContent = "";

        if (parseError) {
            const warn = document.createElement("div");
            warn.className = "rpt-fb-warn";

            const msg = document.createElement("div");
            msg.className = "rpt-fb-warn-msg";
            msg.textContent = `Could not parse expression into visual builder: ${parseError}`;

            const actions = document.createElement("div");
            actions.className = "rpt-fb-warn-actions";

            const retBtn = document.createElement("button");
            retBtn.type = "button";
            retBtn.className = "btn btn-mini btn-primary";
            retBtn.dataset.fbReturnExpr = "";
            retBtn.textContent = "Return to Expression";
            retBtn.addEventListener("click", onReturnToExpression);

            const resetBtn = document.createElement("button");
            resetBtn.type = "button";
            resetBtn.className = "btn btn-mini btn-secondary";
            resetBtn.dataset.fbResetBuilder = "";
            resetBtn.textContent = "Reset Builder";
            resetBtn.addEventListener("click", () => {
                setParseError(null);
                setValidationMessage("");
                setTree(createEmptyFilterTree(fields));
                render();
                onModelChange();
            });

            actions.append(retBtn, resetBtn);
            warn.append(msg, actions);
            panelEl.appendChild(warn);
            return;
        }

        renderDatalists(panelEl, fields);
        panelEl.appendChild(renderGroup(getTree(), null, 0));

        const footer = document.createElement("div");
        footer.className = "rpt-fb-footer";

        const previewWrap = document.createElement("div");
        previewWrap.className = "rpt-fb-preview-wrap";
        const previewLbl = document.createElement("span");
        previewLbl.className = "rpt-fb-preview-label";
        previewLbl.textContent = "Expression:";
        const code = document.createElement("code");
        code.className = "rpt-fb-expr-code";
        code.dataset.fbPreview = "";
        previewWrap.append(previewLbl, code);

        const right = document.createElement("div");
        right.className = "rpt-fb-footer-right";

        const status = document.createElement("span");
        status.className = "rpt-fb-status hidden";
        status.dataset.fbStatus = "";

        const switchBtn = document.createElement("button");
        switchBtn.type = "button";
        switchBtn.className = "btn btn-mini btn-secondary";
        switchBtn.dataset.fbSwitchExpr = "";
        switchBtn.textContent = "Edit as Expression";
        switchBtn.addEventListener("click", onReturnToExpression);

        right.append(status, switchBtn);
        footer.append(previewWrap, right);
        panelEl.appendChild(footer);

        const res = filterTreeToExpression(getTree(), fields, opts);
        updatePreviewFooter(res);
    }

    return { render, updatePreviewFooter };
}

// ==================== Runtime Filter Bar Controller ====================

export function createRuntimeFilterController({
    idPrefix = "report-filter",
    inputEl,
    applyBtn,
    clearBtn,
    modeExprBtn,
    modeBuilderBtn,
    builderSummaryEl,
    builderPanelEl,
    onApply = () => {}
}) {
    const opts = normalizeOpts({ dialect: "predicate", allowParentFields: false });
    let mode = "expression";
    let fields = [];
    let lastFieldsSig = "";
    let currentReportId = null;
    let tree = createEmptyFilterTree([]);
    let parseError = null;
    let validationMessage = "";

    function updateModeButtons() {
        const isBuilder = mode === "builder";
        modeExprBtn?.classList.toggle("active", !isBuilder);
        modeExprBtn?.setAttribute("aria-pressed", String(!isBuilder));
        modeBuilderBtn?.classList.toggle("active", isBuilder);
        modeBuilderBtn?.setAttribute("aria-pressed", String(isBuilder));
        inputEl?.classList.toggle("hidden", isBuilder);
        builderSummaryEl?.classList.toggle("hidden", !isBuilder);
        builderPanelEl?.classList.toggle("hidden", !isBuilder);
    }

    function updateClearBtn() {
        const hasText = Boolean((inputEl?.value || "").trim());
        clearBtn?.classList.toggle("hidden", !hasText);
    }

    const renderer = createBuilderPanelRenderer({
        idPrefix,
        panelEl: builderPanelEl,
        opts,
        getFields: () => fields,
        getRhsFields: () => fields,
        getTree: () => tree,
        setTree: (next) => { tree = next; },
        getParseError: () => parseError,
        setParseError: (err) => { parseError = err; },
        getValidationMessage: () => validationMessage,
        setValidationMessage: (msg) => { validationMessage = msg; },
        onModelChange: () => {
            syncExpressionOutput();
        },
        onApply: () => applyCurrentFilter(),
        onReturnToExpression: () => setMode("expression")
    });

    function syncExpressionOutput() {
        if (mode !== "builder") {
            updateClearBtn();
            return { expression: (inputEl?.value || "").trim(), incompleteCount: 0, activeCount: 0 };
        }
        if (parseError) {
            if (builderSummaryEl) {
                builderSummaryEl.textContent = "Expression could not be parsed — keeping literal text";
                builderSummaryEl.title = parseError;
            }
            updateClearBtn();
            return { expression: (inputEl?.value || "").trim(), incompleteCount: 0, activeCount: 0 };
        }
        const res = filterTreeToExpression(tree, fields, opts);
        if (inputEl) {
            inputEl.value = res.expression;
        }
        if (builderSummaryEl) {
            if (res.expression) {
                builderSummaryEl.textContent = res.expression;
                builderSummaryEl.classList.remove("is-empty");
                builderSummaryEl.title = `${res.expression} (click to edit as expression)`;
            } else {
                builderSummaryEl.textContent = "Visual builder — no active filter";
                builderSummaryEl.classList.add("is-empty");
                builderSummaryEl.title = "Add conditions below or click to edit as expression";
            }
        }
        renderer.updatePreviewFooter(res);
        updateClearBtn();
        return res;
    }

    function applyCurrentFilter() {
        validationMessage = "";
        if (mode === "expression" || parseError) {
            const expr = (inputEl?.value || "").trim();
            updateClearBtn();
            onApply(expr);
            return;
        }
        const res = filterTreeToExpression(tree, fields, opts);
        if (res.activeCount === 0 && res.incompleteCount > 0 && treeHasTouchedOrMultiple(tree)) {
            validationMessage = "Enter a value for each condition before applying.";
            syncExpressionOutput();
            return;
        }
        if (inputEl) {
            inputEl.value = res.expression;
        }
        syncExpressionOutput();
        onApply(res.expression);
    }

    function clearFilter() {
        parseError = null;
        validationMessage = "";
        tree = createEmptyFilterTree(fields);
        if (inputEl) inputEl.value = "";
        updateClearBtn();
        if (mode === "builder") {
            renderer.render();
            syncExpressionOutput();
        }
        onApply("");
    }

    function setMode(nextMode) {
        const target = nextMode === "builder" ? "builder" : "expression";
        if (target === mode) return;
        validationMessage = "";
        if (target === "builder") {
            const expr = (inputEl?.value || "").trim();
            if (!expr) {
                parseError = null;
                tree = createEmptyFilterTree(fields);
            } else {
                const parsed = parseFilterExpressionToTree(expr, fields, opts);
                if (parsed.ok) {
                    parseError = null;
                    tree = parsed.tree;
                } else {
                    parseError = parsed.error || "Unable to parse filter expression.";
                }
            }
            mode = "builder";
            updateModeButtons();
            renderer.render();
            syncExpressionOutput();
        } else {
            mode = "expression";
            updateModeButtons();
            updateClearBtn();
            inputEl?.focus();
        }
    }

    modeExprBtn?.addEventListener("click", () => setMode("expression"));
    modeBuilderBtn?.addEventListener("click", () => setMode("builder"));
    builderSummaryEl?.addEventListener("click", () => setMode("expression"));
    applyBtn?.addEventListener("click", applyCurrentFilter);
    clearBtn?.addEventListener("click", clearFilter);
    inputEl?.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            applyCurrentFilter();
        }
    });

    updateModeButtons();
    updateClearBtn();

    return {
        getMode() {
            return mode;
        },
        setMode,
        getValue() {
            return (inputEl?.value || "").trim();
        },
        setValue(expr) {
            const clean = expr != null ? String(expr) : "";
            if (inputEl) inputEl.value = clean;
            validationMessage = "";
            if (mode === "builder") {
                if (!clean.trim()) {
                    parseError = null;
                    tree = createEmptyFilterTree(fields);
                } else {
                    const parsed = parseFilterExpressionToTree(clean, fields, opts);
                    if (parsed.ok) {
                        parseError = null;
                        tree = parsed.tree;
                    } else {
                        parseError = parsed.error || "Unable to parse filter expression.";
                    }
                }
                renderer.render();
                syncExpressionOutput();
            } else {
                parseError = null;
                updateClearBtn();
            }
        },
        setFields(filterFields, { reportId = null, fallbackColumns = null } = {}) {
            if (reportId != null) {
                currentReportId = reportId;
            }
            const next = normalizeFieldsList(filterFields, fallbackColumns);
            const sig = fieldsSignature(next);
            const changed = sig !== lastFieldsSig;
            fields = next;
            lastFieldsSig = sig;
            if (!changed) return;

            canonicalizeTreeFields(tree, fields);
            if (fields.length > 0 && tree.children.length === 1) {
                const only = tree.children[0];
                if (only.type === "rule" && !only.touched && !only.field) {
                    only.field = fields[0].name;
                }
            }
            if (mode === "builder" && !parseError && !(builderPanelEl && builderPanelEl.contains(document.activeElement))) {
                renderer.render();
                syncExpressionOutput();
            }
        },
        resetForReport(reportId, initialFilter = "") {
            if (reportId !== currentReportId) {
                fields = [];
                lastFieldsSig = "";
                currentReportId = reportId;
            }
            parseError = null;
            validationMessage = "";
            const clean = initialFilter != null ? String(initialFilter) : "";
            if (inputEl) inputEl.value = clean;
            if (mode === "builder") {
                if (!clean.trim()) {
                    tree = createEmptyFilterTree(fields);
                } else {
                    const parsed = parseFilterExpressionToTree(clean, fields, opts);
                    if (parsed.ok) {
                        tree = parsed.tree;
                    } else {
                        parseError = parsed.error || "Unable to parse filter expression.";
                    }
                }
                renderer.render();
                syncExpressionOutput();
            } else {
                updateClearBtn();
            }
        }
    };
}

// ==================== Inline Definition Field Builder ====================

export function createInlineFilterFieldBuilder({
    idPrefix = "inline-filter",
    toggleHostEl,
    builderHostEl,
    dialect = "predicate",
    allowParentFields = false,
    fields: initialFields = [],
    rhsFields: initialRhsFields = null,
    getValue = () => "",
    setValue = () => {},
    setLiteralVisible = () => {},
    onChange = () => {},
    onModeChange = null,
    focusLiteral = null
}) {
    const opts = normalizeOpts({ dialect, allowParentFields });
    let mode = "expression";
    let fields = normalizeFieldObjects(initialFields);
    let rhsFields = Array.isArray(initialRhsFields) ? normalizeFieldObjects(initialRhsFields) : null;
    let lastFieldsSig = fieldsSignature(fields) + "|" + fieldsSignature(rhsFields || []);
    let tree = createEmptyFilterTree(fields);
    let parseError = null;
    let validationMessage = "";

    const toggleWrap = document.createElement("div");
    toggleWrap.className = "mode-toggle rpt-fb-inline-toggle";
    toggleWrap.setAttribute("role", "group");
    toggleWrap.setAttribute("aria-label", "Filter input mode");

    const exprBtn = document.createElement("button");
    exprBtn.type = "button";
    exprBtn.className = "mode-btn active";
    exprBtn.dataset.fbModeBtn = "expression";
    exprBtn.setAttribute("aria-pressed", "true");
    exprBtn.title = "Enter a literal expression";
    exprBtn.textContent = "Expression";

    const builderBtn = document.createElement("button");
    builderBtn.type = "button";
    builderBtn.className = "mode-btn";
    builderBtn.dataset.fbModeBtn = "builder";
    builderBtn.setAttribute("aria-pressed", "false");
    builderBtn.title = "Build conditions visually";
    builderBtn.textContent = "Builder";

    toggleWrap.append(exprBtn, builderBtn);
    if (toggleHostEl) {
        toggleHostEl.textContent = "";
        toggleHostEl.appendChild(toggleWrap);
    }

    if (builderHostEl) {
        builderHostEl.classList.add("rpt-fb-panel", "rpt-fb-inline", "hidden");
    }

    function updateModeUi() {
        const isBuilder = mode === "builder";
        exprBtn.classList.toggle("active", !isBuilder);
        exprBtn.setAttribute("aria-pressed", String(!isBuilder));
        builderBtn.classList.toggle("active", isBuilder);
        builderBtn.setAttribute("aria-pressed", String(isBuilder));
        setLiteralVisible(!isBuilder);
        builderHostEl?.classList.toggle("hidden", !isBuilder);
        if (typeof onModeChange === "function") {
            onModeChange(mode);
        }
    }

    function getAllLookupFields() {
        if (!rhsFields) return fields;
        const merged = [...fields];
        const seen = new Set(merged.map(f => f.name.toLowerCase()));
        for (const rf of rhsFields) {
            if (!seen.has(rf.name.toLowerCase())) {
                seen.add(rf.name.toLowerCase());
                merged.push(rf);
            }
        }
        return merged;
    }

    const renderer = createBuilderPanelRenderer({
        idPrefix,
        panelEl: builderHostEl,
        opts,
        getFields: () => fields,
        getRhsFields: () => rhsFields || fields,
        getTree: () => tree,
        setTree: (next) => { tree = next; },
        getParseError: () => parseError,
        setParseError: (err) => { parseError = err; },
        getValidationMessage: () => validationMessage,
        setValidationMessage: (msg) => { validationMessage = msg; },
        onModelChange: () => {
            if (parseError) return;
            const res = filterTreeToExpression(tree, getAllLookupFields(), opts);
            setValue(res.expression);
            renderer.updatePreviewFooter(res);
            onChange(res.expression);
        },
        onApply: null,
        onReturnToExpression: () => setMode("expression")
    });

    function setMode(nextMode) {
        const target = nextMode === "builder" ? "builder" : "expression";
        if (target === mode) return;
        validationMessage = "";
        if (target === "builder") {
            const raw = String(getValue() ?? "").trim();
            if (!raw) {
                parseError = null;
                tree = createEmptyFilterTree(fields);
            } else {
                const parsed = parseFilterExpressionToTree(raw, getAllLookupFields(), opts);
                if (parsed.ok) {
                    parseError = null;
                    tree = parsed.tree;
                } else {
                    parseError = parsed.error || "Unable to parse filter expression.";
                }
            }
            mode = "builder";
            updateModeUi();
            renderer.render();
        } else {
            mode = "expression";
            updateModeUi();
            focusLiteral?.();
        }
    }

    exprBtn.addEventListener("click", () => setMode("expression"));
    builderBtn.addEventListener("click", () => setMode("builder"));

    return {
        getMode() {
            return mode;
        },
        setMode,
        setFields(nextFields, nextRhsFields = null) {
            const normPrimary = normalizeFieldObjects(nextFields);
            const normRhs = Array.isArray(nextRhsFields) ? normalizeFieldObjects(nextRhsFields) : null;
            const sig = fieldsSignature(normPrimary) + "|" + fieldsSignature(normRhs || []);
            const changed = sig !== lastFieldsSig;
            fields = normPrimary;
            rhsFields = normRhs;
            lastFieldsSig = sig;
            if (!changed) return;

            canonicalizeTreeFields(tree, getAllLookupFields());
            if (fields.length > 0 && tree.children.length === 1) {
                const only = tree.children[0];
                if (only.type === "rule" && !only.touched && !only.field) {
                    only.field = fields[0].name;
                }
            }
            if (mode === "builder" && !parseError && !(builderHostEl && builderHostEl.contains(document.activeElement))) {
                renderer.render();
            }
        },
        syncFromLiteral() {
            if (mode !== "builder") return;
            const raw = String(getValue() ?? "").trim();
            validationMessage = "";
            if (!raw) {
                parseError = null;
                tree = createEmptyFilterTree(fields);
            } else {
                const parsed = parseFilterExpressionToTree(raw, getAllLookupFields(), opts);
                if (parsed.ok) {
                    parseError = null;
                    tree = parsed.tree;
                } else {
                    parseError = parsed.error || "Unable to parse filter expression.";
                }
            }
            renderer.render();
        }
    };
}
