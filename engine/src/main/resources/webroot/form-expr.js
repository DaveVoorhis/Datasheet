/**
 * Safe, zero-eval expression, formula, template, and formatting engine for Datasheet Forms.
 */

const BLOCKED_KEYS = new Set(["__proto__", "constructor", "prototype"]);

function safePropGet(obj, key) {
    if (obj == null || typeof obj !== "object" || BLOCKED_KEYS.has(key)) {
        return undefined;
    }
    if (Object.prototype.hasOwnProperty.call(obj, key)) {
        return obj[key];
    }
    const lower = String(key).toLowerCase();
    for (const k of Object.keys(obj)) {
        if (!BLOCKED_KEYS.has(k) && k.toLowerCase() === lower) {
            return obj[k];
        }
    }
    return undefined;
}

function toNum(v) {
    if (v == null || v === "" || typeof v === "boolean") {
        return typeof v === "boolean" ? (v ? 1 : 0) : 0;
    }
    const n = Number(v);
    return Number.isFinite(n) ? n : NaN;
}

function isBlankVal(v) {
    return v == null || (typeof v === "string" && v.trim() === "");
}

function isTruthy(v) {
    if (v == null) return false;
    if (typeof v === "boolean") return v;
    if (typeof v === "number") return v !== 0 && !Number.isNaN(v);
    if (typeof v === "string") {
        const s = v.trim().toLowerCase();
        return s !== "" && s !== "false" && s !== "0";
    }
    if (Array.isArray(v)) return v.length > 0;
    return true;
}

function flattenArgs(args) {
    const out = [];
    for (const a of args) {
        if (Array.isArray(a)) {
            out.push(...a);
        } else {
            out.push(a);
        }
    }
    return out;
}

function getSubformRows(ctx, subformId) {
    const map = ctx?.subforms;
    if (!map || typeof map !== "object") return [];
    const key = String(subformId || "").trim().toLowerCase();
    if (!key) return [];
    const rows = safePropGet(map, key);
    return Array.isArray(rows) ? rows : [];
}

function numericSubformValues(ctx, subformId, fieldName) {
    const rows = getSubformRows(ctx, subformId);
    const vals = [];
    for (const row of rows) {
        const raw = safePropGet(row, fieldName);
        if (raw == null || raw === "") continue;
        const n = Number(raw);
        if (Number.isFinite(n)) {
            vals.push(n);
        }
    }
    return vals;
}

const BUILTIN_FUNCTIONS = {
    ROUND(args) {
        const n = Number(args[0] ?? 0);
        const digits = args.length > 1 ? Math.trunc(Number(args[1] ?? 0)) : 0;
        if (!Number.isFinite(n)) return 0;
        const factor = Math.pow(10, Math.max(0, Math.min(10, digits)));
        return Math.round(n * factor) / factor;
    },
    FLOOR(args) {
        const n = Number(args[0] ?? 0);
        return Number.isFinite(n) ? Math.floor(n) : 0;
    },
    CEIL(args) {
        const n = Number(args[0] ?? 0);
        return Number.isFinite(n) ? Math.ceil(n) : 0;
    },
    ABS(args) {
        const n = Number(args[0] ?? 0);
        return Number.isFinite(n) ? Math.abs(n) : 0;
    },
    NUMBER(args) {
        const raw = args[0];
        if (raw == null || raw === "") return 0;
        const n = Number(raw);
        return Number.isFinite(n) ? n : 0;
    },
    MIN(args) {
        const nums = flattenArgs(args)
            .filter(v => v != null && v !== "")
            .map(Number)
            .filter(Number.isFinite);
        return nums.length === 0 ? 0 : Math.min(...nums);
    },
    MAX(args) {
        const nums = flattenArgs(args)
            .filter(v => v != null && v !== "")
            .map(Number)
            .filter(Number.isFinite);
        return nums.length === 0 ? 0 : Math.max(...nums);
    },
    SUM(args) {
        let total = 0;
        for (const v of flattenArgs(args)) {
            if (v == null || v === "") continue;
            const n = Number(v);
            if (Number.isFinite(n)) total += n;
        }
        return total;
    },
    AVG(args) {
        const nums = flattenArgs(args)
            .filter(v => v != null && v !== "")
            .map(Number)
            .filter(Number.isFinite);
        if (nums.length === 0) return 0;
        return nums.reduce((acc, n) => acc + n, 0) / nums.length;
    },
    IF(args) {
        return isTruthy(args[0]) ? (args[1] ?? null) : (args[2] ?? null);
    },
    COALESCE(args) {
        for (const v of args) {
            if (!isBlankVal(v)) return v;
        }
        return null;
    },
    ISBLANK(args) {
        return isBlankVal(args[0]);
    },
    NOT(args) {
        return !isTruthy(args[0]);
    },
    CONCAT(args) {
        return flattenArgs(args)
            .map(v => (v == null ? "" : String(v)))
            .join("");
    },
    UPPER(args) {
        return args[0] == null ? "" : String(args[0]).toUpperCase();
    },
    LOWER(args) {
        return args[0] == null ? "" : String(args[0]).toLowerCase();
    },
    TRIM(args) {
        return args[0] == null ? "" : String(args[0]).trim();
    },
    LEN(args) {
        const v = args[0];
        if (v == null) return 0;
        if (Array.isArray(v)) return v.length;
        return String(v).length;
    },
    CONTAINS(args) {
        const hay = args[0] == null ? "" : String(args[0]).toLowerCase();
        const needle = args[1] == null ? "" : String(args[1]).toLowerCase();
        return needle === "" ? true : hay.includes(needle);
    },
    STARTSWITH(args) {
        const hay = args[0] == null ? "" : String(args[0]).toLowerCase();
        const prefix = args[1] == null ? "" : String(args[1]).toLowerCase();
        return hay.startsWith(prefix);
    },
    ENDSWITH(args) {
        const hay = args[0] == null ? "" : String(args[0]).toLowerCase();
        const suffix = args[1] == null ? "" : String(args[1]).toLowerCase();
        return hay.endsWith(suffix);
    },
    REPLACE(args) {
        const src = args[0] == null ? "" : String(args[0]);
        const target = args[1] == null ? "" : String(args[1]);
        const repl = args[2] == null ? "" : String(args[2]);
        return target === "" ? src : src.split(target).join(repl);
    },
    SUBSTR(args) {
        const src = args[0] == null ? "" : String(args[0]);
        const start = Math.max(0, Math.trunc(Number(args[1] ?? 0)));
        if (args.length > 2 && args[2] != null) {
            const len = Math.max(0, Math.trunc(Number(args[2])));
            return src.slice(start, start + len);
        }
        return src.slice(start);
    },
    FORMAT_CURRENCY(args) {
        const n = Number(args[0] ?? 0);
        const sym = args[1] != null ? String(args[1]) : "$";
        if (!Number.isFinite(n)) return `${sym}0.00`;
        const neg = n < 0 ? "-" : "";
        return `${neg}${sym}${Math.abs(n).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
    },
    FORMAT_PERCENT(args) {
        const n = Number(args[0] ?? 0);
        const digits = args.length > 1 ? Math.max(0, Math.min(6, Math.trunc(Number(args[1] ?? 1)))) : 1;
        if (!Number.isFinite(n)) return `0%`;
        return `${n.toFixed(digits)}%`;
    },
    TODAY() {
        return new Date().toISOString().slice(0, 10);
    },
    NOW() {
        return new Date().toISOString();
    },
    PARENT(args, ctx) {
        const name = args[0] == null ? "" : String(args[0]).trim();
        return name ? safePropGet(ctx?.parentValues, name) : undefined;
    },
    CHILD(args, ctx) {
        const name = args[0] == null ? "" : String(args[0]).trim();
        return name ? safePropGet(ctx?.values, name) : undefined;
    },
    SUBFORM_COUNT(args, ctx) {
        return getSubformRows(ctx, args[0]).length;
    },
    SUBFORM_SUM(args, ctx) {
        const vals = numericSubformValues(ctx, args[0], args[1]);
        return vals.reduce((acc, n) => acc + n, 0);
    },
    SUBFORM_AVG(args, ctx) {
        const vals = numericSubformValues(ctx, args[0], args[1]);
        if (vals.length === 0) return 0;
        return vals.reduce((acc, n) => acc + n, 0) / vals.length;
    },
    SUBFORM_MIN(args, ctx) {
        const vals = numericSubformValues(ctx, args[0], args[1]);
        return vals.length === 0 ? 0 : Math.min(...vals);
    },
    SUBFORM_MAX(args, ctx) {
        const vals = numericSubformValues(ctx, args[0], args[1]);
        return vals.length === 0 ? 0 : Math.max(...vals);
    }
};

function tokenize(input) {
    const tokens = [];
    let i = 0;
    const len = input.length;

    while (i < len) {
        const ch = input[i];
        if (/\s/.test(ch)) {
            i++;
            continue;
        }
        // Numbers
        if (/[0-9]/.test(ch) || (ch === "." && i + 1 < len && /[0-9]/.test(input[i + 1]))) {
            let start = i;
            let hasDot = ch === ".";
            i++;
            while (i < len) {
                const c = input[i];
                if (/[0-9]/.test(c)) {
                    i++;
                } else if (c === "." && !hasDot) {
                    hasDot = true;
                    i++;
                } else {
                    break;
                }
            }
            tokens.push({ type: "NUMBER", value: Number(input.slice(start, i)) });
            continue;
        }
        // Quoted strings
        if (ch === "'" || ch === "\"") {
            const quote = ch;
            i++;
            let str = "";
            let closed = false;
            while (i < len) {
                const c = input[i];
                if (c === "\\") {
                    i++;
                    if (i < len) {
                        const esc = input[i];
                        if (esc === "n") str += "\n";
                        else if (esc === "t") str += "\t";
                        else if (esc === "r") str += "\r";
                        else str += esc;
                        i++;
                    }
                } else if (c === quote) {
                    closed = true;
                    i++;
                    break;
                } else {
                    str += c;
                    i++;
                }
            }
            if (!closed) {
                throw new Error("Unterminated string literal");
            }
            tokens.push({ type: "STRING", value: str });
            continue;
        }
        // Bracketed field names e.g. [Unit Price] vs bracket string subscript ['Unit Price']
        if (ch === "[") {
            let probe = i + 1;
            while (probe < len && /\s/.test(input[probe])) {
                probe++;
            }
            if (probe < len && (input[probe] === "'" || input[probe] === "\"")) {
                tokens.push({ type: "PUNCT", value: "[", raw: "[" });
                i++;
                continue;
            }
            i++;
            let name = "";
            let closed = false;
            while (i < len) {
                if (input[i] === "]") {
                    closed = true;
                    i++;
                    break;
                }
                name += input[i++];
            }
            if (!closed || !name.trim()) {
                throw new Error("Invalid bracketed identifier");
            }
            tokens.push({ type: "IDENT", value: name.trim(), raw: `[${name.trim()}]`, bracketed: true });
            continue;
        }
        if (ch === "]") {
            tokens.push({ type: "PUNCT", value: "]", raw: "]" });
            i++;
            continue;
        }
        // Multi-char operators
        const three = input.slice(i, i + 3);
        if (three === "===" || three === "!==") {
            tokens.push({ type: "OP", value: three.slice(0, 2) });
            i += 3;
            continue;
        }
        const two = input.slice(i, i + 2);
        if (two === "==" || two === "!=" || two === "<>" || two === "<=" || two === ">=" || two === "&&" || two === "||") {
            tokens.push({ type: "OP", value: two === "<>" ? "!=" : two });
            i += 2;
            continue;
        }
        // Single-char operators & punctuation
        if ("+-*/%<>=!?:,().".includes(ch)) {
            if (ch === "=") {
                tokens.push({ type: "OP", value: "==" });
            } else if ("(),.".includes(ch) || "?:".includes(ch)) {
                tokens.push({ type: "PUNCT", value: ch });
            } else {
                tokens.push({ type: "OP", value: ch });
            }
            i++;
            continue;
        }
        // Identifiers / keywords
        if (/[A-Za-z_$]/.test(ch)) {
            let start = i;
            i++;
            while (i < len && /[A-Za-z0-9_$]/.test(input[i])) {
                i++;
            }
            const raw = input.slice(start, i);
            const upper = raw.toUpperCase();
            if (upper === "TRUE") {
                tokens.push({ type: "BOOLEAN", value: true, raw });
            } else if (upper === "FALSE") {
                tokens.push({ type: "BOOLEAN", value: false, raw });
            } else if (upper === "NULL") {
                tokens.push({ type: "NULL", value: null, raw });
            } else if (upper === "AND" && input[i] !== "(") {
                tokens.push({ type: "OP", value: "&&", raw });
            } else if (upper === "OR" && input[i] !== "(") {
                tokens.push({ type: "OP", value: "||", raw });
            } else if ((upper === "NOT" || upper === "IN" || upper === "IS" || upper === "LIKE") && input[i] !== "(") {
                tokens.push({ type: "KEYWORD", value: upper, raw });
            } else {
                tokens.push({ type: "IDENT", value: raw, raw, bracketed: false });
            }
            continue;
        }
        throw new Error(`Unexpected character '${ch}' in expression`);
    }
    return tokens;
}

class ExprParser {
    constructor(tokens, ctx) {
        this.tokens = tokens;
        this.ctx = ctx || {};
        this.pos = 0;
    }

    peek(offset = 0) {
        return this.tokens[this.pos + offset] || null;
    }

    consume() {
        return this.tokens[this.pos++] || null;
    }

    match(type, value) {
        const t = this.peek();
        if (!t || t.type !== type) return false;
        if (value !== undefined && t.value !== value) return false;
        this.pos++;
        return true;
    }

    matchKeyword(kw) {
        const t = this.peek();
        if (!t || t.type !== "KEYWORD" || t.value !== kw) return false;
        this.pos++;
        return true;
    }

    peekKeyword(offset, kw) {
        const t = this.peek(offset);
        return Boolean(t && t.type === "KEYWORD" && t.value === kw);
    }

    parse() {
        const val = this.parseTernary();
        if (this.pos < this.tokens.length) {
            throw new Error(`Unexpected token '${this.tokens[this.pos].value}'`);
        }
        return val;
    }

    parseTernary() {
        const cond = this.parseOr();
        if (this.match("PUNCT", "?")) {
            const thenVal = this.parseTernary();
            if (!this.match("PUNCT", ":")) {
                throw new Error("Expected ':' in conditional expression");
            }
            const elseVal = this.parseTernary();
            return isTruthy(cond) ? thenVal : elseVal;
        }
        return cond;
    }

    parseOr() {
        let left = this.parseAnd();
        while (this.match("OP", "||")) {
            const right = this.parseAnd();
            left = isTruthy(left) || isTruthy(right);
        }
        return left;
    }

    parseAnd() {
        let left = this.parseEquality();
        while (this.match("OP", "&&")) {
            const right = this.parseEquality();
            left = isTruthy(left) && isTruthy(right);
        }
        return left;
    }

    parseEquality() {
        let left = this.parseRelational();
        while (true) {
            if (this.match("OP", "==")) {
                const right = this.parseRelational();
                left = compareEqual(left, right);
            } else if (this.match("OP", "!=")) {
                const right = this.parseRelational();
                left = !compareEqual(left, right);
            } else {
                break;
            }
        }
        return left;
    }

    parseRelational() {
        let left = this.parseAdditive();
        while (true) {
            const t = this.peek();
            if (t?.type === "OP" && (t.value === "<" || t.value === "<=" || t.value === ">" || t.value === ">=")) {
                this.consume();
                const right = this.parseAdditive();
                left = compareOrdered(left, right, t.value);
            } else if (this.matchKeyword("IS")) {
                const negated = this.matchKeyword("NOT");
                if (!this.match("NULL")) {
                    throw new Error(`Expected NULL after IS${negated ? " NOT" : ""}`);
                }
                const isNull = left == null;
                left = negated ? !isNull : isNull;
            } else if (this.matchKeyword("IN")) {
                const list = this.parseInList();
                left = list.some(item => compareEqual(left, item));
            } else if (this.matchKeyword("LIKE")) {
                const pat = this.parseAdditive();
                left = matchesSqlLike(left, pat);
            } else if (this.peekKeyword(0, "NOT") && this.peekKeyword(1, "IN")) {
                this.consume();
                this.consume();
                const list = this.parseInList();
                left = !list.some(item => compareEqual(left, item));
            } else if (this.peekKeyword(0, "NOT") && this.peekKeyword(1, "LIKE")) {
                this.consume();
                this.consume();
                const pat = this.parseAdditive();
                left = !matchesSqlLike(left, pat);
            } else {
                break;
            }
        }
        return left;
    }

    parseInList() {
        if (!this.match("PUNCT", "(")) {
            throw new Error("Expected '(' after IN");
        }
        const items = [];
        if (!this.match("PUNCT", ")")) {
            do {
                const val = this.parseTernary();
                if (Array.isArray(val)) items.push(...val);
                else items.push(val);
            } while (this.match("PUNCT", ","));
            if (!this.match("PUNCT", ")")) {
                throw new Error("Expected ')' after IN list");
            }
        }
        return items;
    }

    parseAdditive() {
        let left = this.parseMultiplicative();
        while (true) {
            if (this.match("OP", "+")) {
                const right = this.parseMultiplicative();
                if (typeof left === "string" || typeof right === "string") {
                    const lStr = left == null ? "" : String(left);
                    const rStr = right == null ? "" : String(right);
                    if (typeof left === "number" && right !== "" && !Number.isNaN(Number(right))) {
                        left = left + Number(right);
                    } else if (typeof right === "number" && left !== "" && !Number.isNaN(Number(left))) {
                        left = Number(left) + right;
                    } else {
                        left = lStr + rStr;
                    }
                } else {
                    left = toNum(left) + toNum(right);
                }
            } else if (this.match("OP", "-")) {
                const right = this.parseMultiplicative();
                left = toNum(left) - toNum(right);
            } else {
                break;
            }
        }
        return left;
    }

    parseMultiplicative() {
        let left = this.parseUnary();
        while (true) {
            if (this.match("OP", "*")) {
                left = toNum(left) * toNum(this.parseUnary());
            } else if (this.match("OP", "/")) {
                const denom = toNum(this.parseUnary());
                left = denom === 0 ? 0 : toNum(left) / denom;
            } else if (this.match("OP", "%")) {
                const denom = toNum(this.parseUnary());
                left = denom === 0 ? 0 : toNum(left) % denom;
            } else {
                break;
            }
        }
        return left;
    }

    parseUnary() {
        if (this.match("OP", "!") || this.matchKeyword("NOT")) {
            return !isTruthy(this.parseUnary());
        }
        if (this.match("OP", "-")) {
            return -toNum(this.parseUnary());
        }
        if (this.match("OP", "+")) {
            return toNum(this.parseUnary());
        }
        return this.parsePostfix();
    }

    parsePostfix() {
        let val = this.parsePrimary();
        while (true) {
            if (this.match("PUNCT", ".")) {
                const propTok = this.consume();
                if (!propTok || (propTok.type !== "IDENT" && propTok.type !== "KEYWORD"
                        && propTok.type !== "BOOLEAN" && propTok.type !== "NULL")) {
                    throw new Error("Expected property name after '.'");
                }
                const propName = propTok.type === "IDENT" ? propTok.value : (propTok.raw || String(propTok.value));
                val = safePropGet(val, propName);
            } else if (this.match("PUNCT", "[")) {
                const strTok = this.consume();
                if (!strTok || strTok.type !== "STRING") {
                    throw new Error("Expected quoted property name inside '[...]'");
                }
                if (!this.match("PUNCT", "]")) {
                    throw new Error("Expected ']' after property name");
                }
                val = safePropGet(val, strTok.value);
            } else {
                break;
            }
        }
        return val;
    }

    parsePrimary() {
        const tok = this.peek();
        if (!tok) {
            throw new Error("Unexpected end of expression");
        }
        if (tok.type === "NUMBER" || tok.type === "STRING" || tok.type === "BOOLEAN" || tok.type === "NULL") {
            this.consume();
            return tok.value;
        }
        if (this.match("PUNCT", "(")) {
            const inner = this.parseTernary();
            if (!this.match("PUNCT", ")")) {
                throw new Error("Expected ')'");
            }
            return inner;
        }
        if (tok.type === "IDENT") {
            this.consume();
            // Function call?
            if (!tok.bracketed && this.match("PUNCT", "(")) {
                const args = [];
                if (!this.match("PUNCT", ")")) {
                    do {
                        args.push(this.parseTernary());
                    } while (this.match("PUNCT", ","));
                    if (!this.match("PUNCT", ")")) {
                        throw new Error(`Expected ')' after arguments to ${tok.value}`);
                    }
                }
                const fnName = tok.value.toUpperCase();
                const fn = Object.prototype.hasOwnProperty.call(BUILTIN_FUNCTIONS, fnName)
                    ? BUILTIN_FUNCTIONS[fnName]
                    : null;
                if (!fn) {
                    throw new Error(`Unknown function '${tok.value}'`);
                }
                return fn(args, this.ctx);
            }
            return this.resolveIdentifier(tok.value, tok.bracketed);
        }
        throw new Error(`Unexpected token '${tok.value}'`);
    }

    resolveIdentifier(name, bracketed = false) {
        if (BLOCKED_KEYS.has(name)) return undefined;
        const lower = String(name).toLowerCase();
        if (name === "$isNew") return Boolean(this.ctx.isNewRecord);
        if (name === "$recordIndex") return Number(this.ctx.recordIndex ?? 0);
        if (name === "$recordCount") return Number(this.ctx.recordCount ?? 0);
        if (lower === "$parent" && !bracketed) return this.ctx.parentValues || {};
        if ((lower === "$row" || lower === "$child") && !bracketed) return this.ctx.values || {};
        if (lower === "parent" && !bracketed) {
            const next = this.peek();
            if (next && next.type === "PUNCT" && (next.value === "." || next.value === "[")) {
                return this.ctx.parentValues || {};
            }
        }
        return safePropGet(this.ctx.values, name);
    }
}

function compareEqual(a, b) {
    if (a == null && b == null) return true;
    if (a == null || b == null) return false;
    if (typeof a === "boolean" || typeof b === "boolean") {
        return isTruthy(a) === isTruthy(b);
    }
    const na = Number(a);
    const nb = Number(b);
    if (a !== "" && b !== "" && Number.isFinite(na) && Number.isFinite(nb)) {
        return na === nb;
    }
    return String(a).toLowerCase() === String(b).toLowerCase();
}

function compareOrdered(a, b, op) {
    if (a == null || b == null) return false;
    const na = Number(a);
    const nb = Number(b);
    let cmp;
    if (a !== "" && b !== "" && Number.isFinite(na) && Number.isFinite(nb)) {
        cmp = na - nb;
    } else {
        cmp = String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: "base" });
    }
    if (op === "<") return cmp < 0;
    if (op === "<=") return cmp <= 0;
    if (op === ">") return cmp > 0;
    if (op === ">=") return cmp >= 0;
    return false;
}

function matchesSqlLike(textVal, patternVal) {
    if (textVal == null || patternVal == null) return false;
    const text = String(textVal);
    const pat = String(patternVal);
    let regex = "^";
    for (let i = 0; i < pat.length; i++) {
        const c = pat[i];
        if (c === "%") regex += ".*";
        else if (c === "_") regex += ".";
        else regex += c.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    }
    regex += "$";
    return new RegExp(regex, "is").test(text);
}

export function extractParentFieldsFromPredicate(rawExpr) {
    if (rawExpr == null) return [];
    let expr = String(rawExpr).trim();
    if (expr.startsWith("=")) expr = expr.slice(1).trim();
    if (!expr) return [];
    const fields = new Set();
    try {
        const tokens = tokenize(expr);
        for (let i = 0; i < tokens.length; i++) {
            const t = tokens[i];
            if (t.type === "IDENT" && !t.bracketed) {
                const lower = String(t.value).toLowerCase();
                if (lower === "parent" && tokens[i + 1]?.type === "PUNCT" && tokens[i + 1].value === "(") {
                    const arg = tokens[i + 2];
                    if (arg?.type === "STRING" && arg.value) {
                        fields.add(String(arg.value).trim());
                    }
                } else if (lower === "$parent" || lower === "parent") {
                    const p1 = tokens[i + 1];
                    const p2 = tokens[i + 2];
                    const p3 = tokens[i + 3];
                    if (p1?.type === "PUNCT" && p1.value === "." && p2 && (p2.type === "IDENT" || p2.type === "KEYWORD" || p2.type === "BOOLEAN" || p2.type === "NULL")) {
                        const name = p2.type === "IDENT" ? p2.value : (p2.raw || String(p2.value));
                        if (name) fields.add(String(name).trim());
                    } else if (p1?.type === "PUNCT" && p1.value === "[" && p2?.type === "STRING" && p3?.type === "PUNCT" && p3.value === "]") {
                        if (p2.value) fields.add(String(p2.value).trim());
                    }
                }
            }
        }
    } catch {
        // Ignore partial syntax while typing
    }
    return Array.from(fields);
}

export function evaluateFormExpression(rawExpr, ctx = {}) {
    if (rawExpr == null) {
        return { ok: true, value: null };
    }
    let expr = String(rawExpr).trim();
    if (expr.startsWith("=")) {
        expr = expr.slice(1).trim();
    }
    if (!expr) {
        return { ok: true, value: null };
    }
    try {
        const tokens = tokenize(expr);
        if (tokens.length === 0) {
            return { ok: true, value: null };
        }
        const parser = new ExprParser(tokens, ctx);
        const value = parser.parse();
        return { ok: true, value };
    } catch (err) {
        return { ok: false, value: null, error: err?.message || String(err) };
    }
}

export function evaluateFormCondition(rawExpr, ctx = {}) {
    if (rawExpr == null || String(rawExpr).trim() === "") {
        return true;
    }
    const res = evaluateFormExpression(rawExpr, ctx);
    if (!res.ok) {
        return true;
    }
    return isTruthy(res.value);
}

export function interpolateFormTemplate(template, ctx = {}) {
    if (template == null) return "";
    const str = String(template);
    if (!str.includes("{{")) return str;
    return str.replace(/\{\{([\s\S]*?)}}/g, (_match, inner) => {
        const res = evaluateFormExpression(inner, ctx);
        if (!res.ok || res.value == null) return "";
        return String(res.value);
    });
}

export function formatDisplayValue(val, opts = {}) {
    if (val == null || val === "") {
        return opts.emptyText ?? "";
    }
    const fmt = String(opts.format || "text").toLowerCase();
    const decimals = opts.decimals != null && opts.decimals !== "" ? Math.max(0, Math.min(8, Number(opts.decimals))) : null;
    let formatted;
    if (fmt === "currency") {
        const n = Number(val);
        const sym = opts.currencySymbol != null ? String(opts.currencySymbol) : "$";
        if (Number.isFinite(n)) {
            const d = decimals ?? 2;
            const neg = n < 0 ? "-" : "";
            formatted = `${neg}${sym}${Math.abs(n).toLocaleString(undefined, { minimumFractionDigits: d, maximumFractionDigits: d })}`;
        } else {
            formatted = String(val);
        }
    } else if (fmt === "percent") {
        const n = Number(val);
        if (Number.isFinite(n)) {
            const d = decimals ?? 1;
            formatted = `${n.toFixed(d)}%`;
        } else {
            formatted = String(val);
        }
    } else if (fmt === "number") {
        const n = Number(val);
        if (Number.isFinite(n)) {
            formatted = decimals != null
                ? n.toLocaleString(undefined, { minimumFractionDigits: decimals, maximumFractionDigits: decimals })
                : n.toLocaleString();
        } else {
            formatted = String(val);
        }
    } else {
        formatted = String(val);
    }
    const prefix = opts.prefix != null ? String(opts.prefix) : "";
    const suffix = opts.suffix != null ? String(opts.suffix) : "";
    return `${prefix}${formatted}${suffix}`;
}

export function humanizeFieldName(name) {
    if (name == null) return "";
    const trimmed = String(name).trim();
    if (!trimmed) return "";
    const spaced = trimmed
        .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
        .replace(/[_-]+/g, " ")
        .replace(/\s+/g, " ");
    const acronyms = new Set(["id", "sku", "uuid", "url", "api"]);
    return spaced
        .split(" ")
        .filter(Boolean)
        .map(w => {
            const lower = w.toLowerCase();
            return acronyms.has(lower) ? lower.toUpperCase() : w.charAt(0).toUpperCase() + w.slice(1);
        })
        .join(" ");
}

export function normalizeDateInputValue(raw, includeTime = false) {
    if (raw == null || raw === "") return "";
    const text = String(raw).trim();
    if (!text) return "";
    if (!includeTime) {
        const dateMatch = text.match(/^(\d{4}-\d{2}-\d{2})/);
        if (dateMatch) return dateMatch[1];
        const parsed = new Date(text);
        return Number.isNaN(parsed.getTime()) ? "" : parsed.toISOString().slice(0, 10);
    }
    const dtMatch = text.match(/^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})(?::\d{2})?/);
    if (dtMatch) {
        return `${dtMatch[1]}T${dtMatch[2]}`;
    }
    const dateOnly = text.match(/^(\d{4}-\d{2}-\d{2})$/);
    if (dateOnly) {
        return `${dateOnly[1]}T00:00`;
    }
    const parsed = new Date(text);
    if (Number.isNaN(parsed.getTime())) return "";
    const pad = n => String(n).padStart(2, "0");
    return `${parsed.getFullYear()}-${pad(parsed.getMonth() + 1)}-${pad(parsed.getDate())}T${pad(parsed.getHours())}:${pad(parsed.getMinutes())}`;
}
