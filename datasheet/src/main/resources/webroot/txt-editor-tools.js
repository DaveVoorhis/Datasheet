/**
 * Pure text-editing utilities for the Plain Text File Editor:
 * search/regex matching, replace, line/case transformations, and undo/redo history.
 */

const WORD_CHAR_RE = /[A-Za-z0-9_]/;

export function isWordChar(ch) {
    return typeof ch === "string" && ch.length > 0 && WORD_CHAR_RE.test(ch);
}

export function escapeRegExp(literal) {
    return String(literal).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

/**
 * Finds all match ranges [{ start, end, groups }] in `text` for `query`.
 */
export function findTextMatches(text, query, options = {}) {
    const source = typeof text === "string" ? text : "";
    const needle = typeof query === "string" ? query : "";
    if (!needle) {
        return { matches: [], error: null };
    }

    const caseSensitive = Boolean(options.caseSensitive);
    const wholeWord = Boolean(options.wholeWord);
    const regexMode = Boolean(options.regex);
    const rangeStart = Number.isInteger(options.rangeStart) ? Math.max(0, options.rangeStart) : 0;
    const rangeEnd = Number.isInteger(options.rangeEnd) ? Math.min(source.length, options.rangeEnd) : source.length;

    const pattern = regexMode ? needle : escapeRegExp(needle);
    let re;
    try {
        re = new RegExp(pattern, caseSensitive ? "g" : "gi");
    } catch (err) {
        return { matches: [], error: err instanceof Error ? err.message : "Invalid regular expression" };
    }

    const matches = [];
    let m;
    while ((m = re.exec(source)) !== null) {
        const matchedText = m[0];
        const start = m.index;
        const end = start + matchedText.length;

        if (matchedText.length === 0) {
            if (re.lastIndex >= source.length) break;
            re.lastIndex = start + 1;
            continue;
        }

        if (start >= rangeStart && end <= rangeEnd) {
            let valid = true;
            if (wholeWord) {
                const startsWithWord = isWordChar(matchedText[0]);
                const endsWithWord = isWordChar(matchedText[matchedText.length - 1]);
                if (startsWithWord && start > 0 && isWordChar(source[start - 1])) {
                    valid = false;
                }
                if (valid && endsWithWord && end < source.length && isWordChar(source[end])) {
                    valid = false;
                }
            }
            if (valid) {
                matches.push({
                    start,
                    end,
                    match: matchedText,
                    groups: m.slice(1)
                });
            }
        }
    }

    return { matches, error: null };
}

/**
 * Unescapes common backslash sequences (\n, \t, \r, \\) for regex replace templates.
 */
function unescapeReplaceTemplate(template) {
    let out = "";
    for (let i = 0; i < template.length; i++) {
        const ch = template[i];
        if (ch === "\\" && i + 1 < template.length) {
            const next = template[i + 1];
            if (next === "n") {
                out += "\n";
                i++;
                continue;
            }
            if (next === "t") {
                out += "\t";
                i++;
                continue;
            }
            if (next === "r") {
                out += "\r";
                i++;
                continue;
            }
            if (next === "\\") {
                out += "\\";
                i++;
                continue;
            }
        }
        out += ch;
    }
    return out;
}

/**
 * Expands replacement string for a single match (literal in plain mode; $&, $$, $`, $', $1..$n in regex mode).
 */
export function expandReplacement(sourceText, matchObj, replaceTemplate, regexMode) {
    const raw = typeof replaceTemplate === "string" ? replaceTemplate : "";
    if (!regexMode) {
        return raw;
    }
    const tpl = unescapeReplaceTemplate(raw);
    return tpl.replace(/\$([&`'$]|\d{1,2})/g, (full, token) => {
        if (token === "$") return "$";
        if (token === "&") return matchObj.match;
        if (token === "`") return sourceText.slice(0, matchObj.start);
        if (token === "'") return sourceText.slice(matchObj.end);
        const idx = Number.parseInt(token, 10);
        if (idx >= 1 && idx <= matchObj.groups.length) {
            return matchObj.groups[idx - 1] ?? "";
        }
        if (idx >= 10 && Math.floor(idx / 10) <= matchObj.groups.length) {
            const single = Math.floor(idx / 10);
            const trailing = String(idx % 10);
            return (matchObj.groups[single - 1] ?? "") + trailing;
        }
        return full;
    });
}

/**
 * Replaces a single match object in `text` and returns { text, selStart, selEnd }.
 */
export function replaceSingleMatch(text, matchObj, replaceTemplate, regexMode) {
    const replacement = expandReplacement(text, matchObj, replaceTemplate, regexMode);
    const nextText = text.slice(0, matchObj.start) + replacement + text.slice(matchObj.end);
    return {
        text: nextText,
        selStart: matchObj.start,
        selEnd: matchObj.start + replacement.length
    };
}

/**
 * Replaces all matches in `text` (respecting optional rangeStart/rangeEnd in options).
 */
export function replaceAllTextMatches(text, query, replaceTemplate, options = {}) {
    const { matches, error } = findTextMatches(text, query, options);
    if (error) {
        return { text, count: 0, error };
    }
    if (matches.length === 0) {
        return { text, count: 0, error: null };
    }
    const regexMode = Boolean(options.regex);
    let out = "";
    let cursor = 0;
    for (const m of matches) {
        out += text.slice(cursor, m.start);
        out += expandReplacement(text, m, replaceTemplate, regexMode);
        cursor = m.end;
    }
    out += text.slice(cursor);
    return { text: out, count: matches.length, error: null };
}

/**
 * Computes 1-based line and column for a 0-based character offset.
 */
export function getLineAndColumn(text, offset) {
    const safeOffset = Math.max(0, Math.min(offset, text.length));
    let line = 1;
    let lastNewline = -1;
    for (let i = 0; i < safeOffset; i++) {
        if (text.charCodeAt(i) === 10) {
            line++;
            lastNewline = i;
        }
    }
    return {
        line,
        column: safeOffset - lastNewline
    };
}

/**
 * Parses "line" or "line:col" (1-based) and returns the clamped 0-based offset.
 */
export function resolveLineColumnOffset(text, spec) {
    const trimmed = String(spec || "").trim();
    const match = /^(\d+)(?::(\d+))?$/.exec(trimmed);
    if (!match) {
        return { error: "Enter a line number (e.g. 12 or 12:5)" };
    }
    const rawLine = Number.parseInt(match[1], 10);
    const rawCol = match[2] ? Number.parseInt(match[2], 10) : 1;

    const lines = text.split("\n");
    const targetLine = Math.max(1, Math.min(rawLine, lines.length));
    let offset = 0;
    for (let i = 0; i < targetLine - 1; i++) {
        offset += lines[i].length + 1;
    }
    const lineLen = lines[targetLine - 1].length;
    const targetCol = Math.max(1, Math.min(rawCol, lineLen + 1));
    return {
        offset: offset + (targetCol - 1),
        line: targetLine,
        column: targetCol,
        totalLines: lines.length,
        error: null
    };
}

function getLineBounds(text, offset) {
    const safe = Math.max(0, Math.min(offset, text.length));
    let start = safe;
    while (start > 0 && text.charCodeAt(start - 1) !== 10) {
        start--;
    }
    let end = safe;
    while (end < text.length && text.charCodeAt(end) !== 10) {
        end++;
    }
    return { start, end };
}

function toTitleCase(str) {
    return str.replace(/(^|[^A-Za-z0-9_'])([A-Za-z])([A-Za-z]*)/g, (_, sep, first, rest) => {
        return sep + first.toUpperCase() + rest.toLowerCase();
    });
}

/**
 * Converts case on the active selection, or on the current line when nothing is selected.
 */
export function transformTextCase(text, selStart, selEnd, mode) {
    const hasSelection = selStart < selEnd;
    const target = hasSelection ? { start: selStart, end: selEnd } : getLineBounds(text, selStart);
    const slice = text.slice(target.start, target.end);
    let converted = slice;
    if (mode === "upper") {
        converted = slice.toUpperCase();
    } else if (mode === "lower") {
        converted = slice.toLowerCase();
    } else if (mode === "title") {
        converted = toTitleCase(slice);
    }
    const nextText = text.slice(0, target.start) + converted + text.slice(target.end);
    if (hasSelection) {
        return { text: nextText, selStart: target.start, selEnd: target.start + converted.length };
    }
    return { text: nextText, selStart, selEnd };
}

/**
 * Expands [selStart, selEnd] to full line boundaries; when nothing is selected, targets the full document.
 */
function resolveLineBlockTarget(text, selStart, selEnd, singleLineWhenCollapsed = false) {
    if (selStart === selEnd) {
        if (singleLineWhenCollapsed) {
            return getLineBounds(text, selStart);
        }
        return { start: 0, end: text.length };
    }
    const startBounds = getLineBounds(text, selStart);
    const effectiveEnd = selEnd > selStart && text.charCodeAt(selEnd - 1) === 10 ? selEnd - 1 : selEnd;
    const endBounds = getLineBounds(text, effectiveEnd);
    return { start: startBounds.start, end: endBounds.end };
}

function applyLinesTransform(text, selStart, selEnd, transformFn, singleLineWhenCollapsed = false) {
    const target = resolveLineBlockTarget(text, selStart, selEnd, singleLineWhenCollapsed);
    const slice = text.slice(target.start, target.end);
    const hasTrailingNewline = selStart === selEnd && !singleLineWhenCollapsed && slice.endsWith("\n");
    const core = hasTrailingNewline ? slice.slice(0, -1) : slice;
    const lines = core.length === 0 && hasTrailingNewline ? [] : core.split("\n");
    const nextLines = transformFn(lines);
    let replacement = nextLines.join("\n");
    if (hasTrailingNewline && replacement.length > 0) {
        replacement += "\n";
    }
    const nextText = text.slice(0, target.start) + replacement + text.slice(target.end);
    if (selStart < selEnd) {
        return { text: nextText, selStart: target.start, selEnd: target.start + replacement.length };
    }
    const clamped = Math.min(selStart, nextText.length);
    return { text: nextText, selStart: clamped, selEnd: clamped };
}

export function sortTextLines(text, selStart, selEnd, descending = false) {
    return applyLinesTransform(text, selStart, selEnd, (lines) => {
        const copy = [...lines];
        copy.sort((a, b) => {
            const cmp = a.localeCompare(b, undefined, { sensitivity: "base" });
            const resolved = cmp !== 0 ? cmp : (a < b ? -1 : (a > b ? 1 : 0));
            return descending ? -resolved : resolved;
        });
        return copy;
    });
}

export function dedupeTextLines(text, selStart, selEnd) {
    return applyLinesTransform(text, selStart, selEnd, (lines) => {
        const seen = new Set();
        const out = [];
        for (const line of lines) {
            if (!seen.has(line)) {
                seen.add(line);
                out.push(line);
            }
        }
        return out;
    });
}

export function removeBlankTextLines(text, selStart, selEnd) {
    return applyLinesTransform(text, selStart, selEnd, (lines) => lines.filter(l => l.trim().length > 0));
}

export function trimTrailingTextWhitespace(text, selStart, selEnd) {
    return applyLinesTransform(text, selStart, selEnd, (lines) => lines.map(l => l.replace(/[ \t]+$/g, "")));
}

export function duplicateLineOrSelection(text, selStart, selEnd) {
    if (selStart < selEnd) {
        const selected = text.slice(selStart, selEnd);
        const nextText = text.slice(0, selEnd) + selected + text.slice(selEnd);
        return { text: nextText, selStart: selEnd, selEnd: selEnd + selected.length };
    }
    const bounds = getLineBounds(text, selStart);
    const lineText = text.slice(bounds.start, bounds.end);
    const colOffset = selStart - bounds.start;
    const nextText = text.slice(0, bounds.end) + "\n" + lineText + text.slice(bounds.end);
    const nextCursor = bounds.end + 1 + colOffset;
    return { text: nextText, selStart: nextCursor, selEnd: nextCursor };
}

export function indentTextLines(text, selStart, selEnd, indentUnit = "    ", insertAtCaretWhenCollapsed = false) {
    if (selStart === selEnd && insertAtCaretWhenCollapsed) {
        const nextText = text.slice(0, selStart) + indentUnit + text.slice(selEnd);
        const nextPos = selStart + indentUnit.length;
        return { text: nextText, selStart: nextPos, selEnd: nextPos };
    }
    const target = resolveLineBlockTarget(text, selStart, selEnd, true);
    const slice = text.slice(target.start, target.end);
    const lines = slice.split("\n");
    const indented = lines.map(l => indentUnit + l).join("\n");
    const nextText = text.slice(0, target.start) + indented + text.slice(target.end);
    if (selStart === selEnd) {
        const nextPos = selStart + indentUnit.length;
        return { text: nextText, selStart: nextPos, selEnd: nextPos };
    }
    return {
        text: nextText,
        selStart: selStart + indentUnit.length,
        selEnd: selEnd + lines.length * indentUnit.length
    };
}

export function outdentTextLines(text, selStart, selEnd, maxSpaces = 4) {
    const target = resolveLineBlockTarget(text, selStart, selEnd, true);
    const slice = text.slice(target.start, target.end);
    const lines = slice.split("\n");
    let firstRemoved = 0;
    let totalRemoved = 0;
    const outdented = lines.map((line, idx) => {
        let removed = 0;
        if (line.startsWith("\t")) {
            removed = 1;
        } else {
            while (removed < maxSpaces && removed < line.length && line[removed] === " ") {
                removed++;
            }
        }
        if (idx === 0) firstRemoved = removed;
        totalRemoved += removed;
        return line.slice(removed);
    }).join("\n");

    const nextText = text.slice(0, target.start) + outdented + text.slice(target.end);
    if (selStart === selEnd) {
        const lineOffset = selStart - target.start;
        const nextPos = target.start + Math.max(0, lineOffset - firstRemoved);
        return { text: nextText, selStart: nextPos, selEnd: nextPos };
    }
    const nextStart = Math.max(target.start, selStart - firstRemoved);
    const nextEnd = Math.max(nextStart, selEnd - totalRemoved);
    return { text: nextText, selStart: nextStart, selEnd: nextEnd };
}

/**
 * Bounded Undo/Redo history manager for the text editor.
 */
export class TextEditorHistory {
    constructor(initialValue = "", maxEntries = 200) {
        this.maxEntries = maxEntries;
        this.reset(initialValue);
    }

    reset(value = "", selectionStart = 0, selectionEnd = 0) {
        this.stack = [{ value: String(value), selectionStart, selectionEnd }];
        this.index = 0;
        this.lastPushTime = 0;
    }

    canUndo() {
        return this.index > 0;
    }

    canRedo() {
        return this.index < this.stack.length - 1;
    }

    current() {
        return this.stack[this.index];
    }

    /**
     * Records a new snapshot; coalesces rapid single-character typing bursts.
     */
    record(value, selectionStart = 0, selectionEnd = 0, { coalesce = false } = {}) {
        const cur = this.current();
        if (cur && cur.value === value) {
            cur.selectionStart = selectionStart;
            cur.selectionEnd = selectionEnd;
            return;
        }
        const now = Date.now();
        const isSmallDelta = cur && Math.abs(value.length - cur.value.length) <= 2;
        if (coalesce && this.index > 0 && isSmallDelta && (now - this.lastPushTime) < 600 && this.index === this.stack.length - 1) {
            this.stack[this.index] = { value, selectionStart, selectionEnd };
            this.lastPushTime = now;
            return;
        }
        if (this.index < this.stack.length - 1) {
            this.stack = this.stack.slice(0, this.index + 1);
        }
        this.stack.push({ value, selectionStart, selectionEnd });
        if (this.stack.length > this.maxEntries) {
            this.stack.shift();
        }
        this.index = this.stack.length - 1;
        this.lastPushTime = now;
    }

    undo() {
        if (!this.canUndo()) return null;
        this.index--;
        this.lastPushTime = 0;
        return this.stack[this.index];
    }

    redo() {
        if (!this.canRedo()) return null;
        this.index++;
        this.lastPushTime = 0;
        return this.stack[this.index];
    }
}


const WRAP_STORAGE_KEY = "datasheet.txtEditor.wordWrap";
const LINE_NUMS_STORAGE_KEY = "datasheet.txtEditor.lineNumbers";
const LINE_HEIGHT_PX = 20;
const EDITOR_PAD_PX = 14;
const MAX_WRAP_MEASURE_LINES = 2000;

function escapeHtmlBasic(str) {
    return String(str)
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
}

/**
 * UI controller binding Plain Text File Editor DOM controls, Find & Replace, Go to Line,
 * Undo/Redo history, line-number gutter, word wrap, and text transformations.
 */
export class TxtEditorController {
    constructor(deps) {
        this.els = deps.els;
        this.isActive = deps.isActive;
        this.isReadOnly = deps.isReadOnly;
        this.getFilename = deps.getFilename || (() => "notes.txt");
        this.onChanged = deps.onChanged || (() => {});
        this.onSave = deps.onSave || (() => {});
        this.onShowBanner = deps.onShowBanner || (() => {});
        this.readStorage = deps.readStorage || ((_k, fb) => fb);
        this.writeStorage = deps.writeStorage || (() => {});
        this.wrapStorageKey = deps.wrapStorageKey || WRAP_STORAGE_KEY;
        this.lineNumsStorageKey = deps.lineNumsStorageKey || LINE_NUMS_STORAGE_KEY;

        this.history = new TextEditorHistory("");
        this.wordWrap = this.readStorage(this.wrapStorageKey, "true") !== "false";
        this.showLineNumbers = this.readStorage(this.lineNumsStorageKey, "true") !== "false";

        this.findOpen = false;
        this.replaceOpen = false;
        this.gotoOpen = false;
        this.caseSensitive = false;
        this.wholeWord = false;
        this.regexMode = false;
        this.inSelection = false;
        this.selectionScope = null;
        this.matches = [];
        this.activeMatchIdx = -1;
        this.findError = null;
        this.measureEl = null;

        this.bindEvents();
        this.applyViewPreferences();
    }

    bindEvents() {
        const els = this.els;
        const ta = els.txtEditorTextarea;
        if (!ta) return;

        ta.addEventListener("input", () => {
            this.history.record(ta.value, ta.selectionStart, ta.selectionEnd, { coalesce: true });
            if (this.inSelection) {
                this.selectionScope = null;
            }
            this.onEditorMutated();
        });

        const refreshCursorAndGutter = () => {
            if (!this.isActive()) return;
            this.updateCursorIndicator();
            this.updateGutterActiveLine();
            if (this.inSelection && ta.selectionStart < ta.selectionEnd && document.activeElement === ta) {
                this.selectionScope = { start: ta.selectionStart, end: ta.selectionEnd };
                if (this.findOpen) this.refreshMatches({ scrollToMatch: false });
            }
        };

        ta.addEventListener("click", refreshCursorAndGutter);
        ta.addEventListener("keyup", refreshCursorAndGutter);
        ta.addEventListener("select", refreshCursorAndGutter);

        ta.addEventListener("scroll", () => {
            if (els.txtEditorHighlights) {
                els.txtEditorHighlights.scrollTop = ta.scrollTop;
                els.txtEditorHighlights.scrollLeft = ta.scrollLeft;
            }
            if (els.txtEditorGutter) {
                els.txtEditorGutter.scrollTop = ta.scrollTop;
            }
        });

        ta.addEventListener("keydown", (e) => this.handleTextareaKeyDown(e));

        if (typeof ResizeObserver !== "undefined") {
            const ro = new ResizeObserver(() => {
                if (!this.isActive()) return;
                this.syncHighlightBoxSize();
                this.renderGutter();
                this.renderHighlights();
            });
            ro.observe(ta);
        }

        els.txtUndoBtn?.addEventListener("click", () => this.undo());
        els.txtRedoBtn?.addEventListener("click", () => this.redo());
        els.txtFindBtn?.addEventListener("click", () => {
            if (this.findOpen && !this.replaceOpen) {
                this.closeFindBar({ focusTextarea: true });
            } else {
                this.openFindBar({ showReplace: false });
            }
        });
        els.txtReplaceBtn?.addEventListener("click", () => {
            if (this.findOpen && this.replaceOpen) {
                this.closeFindBar({ focusTextarea: true });
            } else {
                this.openFindBar({ showReplace: true });
            }
        });
        els.txtGotoBtn?.addEventListener("click", () => {
            if (this.gotoOpen) {
                this.closeGotoBar({ focusTextarea: true });
            } else {
                this.openGotoBar();
            }
        });

        els.txtWrapBtn?.addEventListener("click", () => {
            this.wordWrap = !this.wordWrap;
            this.writeStorage(this.wrapStorageKey, String(this.wordWrap));
            this.applyViewPreferences();
            this.renderGutter();
            this.renderHighlights();
        });

        els.txtLinenumsBtn?.addEventListener("click", () => {
            this.showLineNumbers = !this.showLineNumbers;
            this.writeStorage(this.lineNumsStorageKey, String(this.showLineNumbers));
            this.applyViewPreferences();
            this.renderGutter();
        });

        els.txtToolsBtn?.addEventListener("click", (e) => {
            e.stopPropagation();
            this.toggleToolsMenu();
        });

        els.txtToolsMenu?.addEventListener("click", (e) => {
            const item = e.target.closest("[data-txt-action]");
            if (!item || item.disabled) return;
            const action = item.dataset.txtAction;
            this.closeToolsMenu();
            this.runToolAction(action);
        });

        document.addEventListener("click", (e) => {
            if (els.txtToolsMenu && !els.txtToolsMenu.classList.contains("hidden")) {
                const dropdown = els.txtToolsBtn?.closest(".txt-tools-dropdown");
                if (!dropdown || !dropdown.contains(e.target)) {
                    this.closeToolsMenu();
                }
            }
        });

        els.txtFindInput?.addEventListener("input", () => {
            this.clearReplaceStatus();
            this.refreshMatches({ scrollToMatch: true });
        });
        els.txtFindInput?.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                e.preventDefault();
                if (e.shiftKey) {
                    this.stepMatch(-1);
                } else {
                    this.stepMatch(1);
                }
            } else if (e.key === "Escape") {
                e.preventDefault();
                this.closeFindBar({ focusTextarea: true });
            }
        });

        els.txtReplaceInput?.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                e.preventDefault();
                if (e.metaKey || e.ctrlKey || e.altKey) {
                    this.replaceAll();
                } else {
                    this.replaceCurrentMatch();
                }
            } else if (e.key === "Escape") {
                e.preventDefault();
                this.closeFindBar({ focusTextarea: true });
            }
        });

        els.txtFindCase?.addEventListener("click", () => {
            this.caseSensitive = !this.caseSensitive;
            this.syncFindFlagButtons();
            this.refreshMatches({ scrollToMatch: true });
        });
        els.txtFindWord?.addEventListener("click", () => {
            this.wholeWord = !this.wholeWord;
            this.syncFindFlagButtons();
            this.refreshMatches({ scrollToMatch: true });
        });
        els.txtFindRegex?.addEventListener("click", () => {
            this.regexMode = !this.regexMode;
            this.syncFindFlagButtons();
            this.refreshMatches({ scrollToMatch: true });
        });

        els.txtFindPrevBtn?.addEventListener("click", () => this.stepMatch(-1));
        els.txtFindNextBtn?.addEventListener("click", () => this.stepMatch(1));
        els.txtFindToggleReplaceBtn?.addEventListener("click", () => {
            if (this.isReadOnly()) return;
            this.replaceOpen = !this.replaceOpen;
            this.syncFindBarVisibility();
            if (this.replaceOpen) {
                els.txtReplaceInput?.focus();
            }
        });
        els.txtFindCloseBtn?.addEventListener("click", () => this.closeFindBar({ focusTextarea: true }));

        els.txtReplaceInSel?.addEventListener("change", () => {
            this.inSelection = Boolean(els.txtReplaceInSel?.checked);
            if (this.inSelection) {
                if (ta.selectionStart < ta.selectionEnd) {
                    this.selectionScope = { start: ta.selectionStart, end: ta.selectionEnd };
                } else {
                    this.selectionScope = null;
                }
            } else {
                this.selectionScope = null;
            }
            this.refreshMatches({ scrollToMatch: false });
        });

        els.txtReplaceOneBtn?.addEventListener("click", () => this.replaceCurrentMatch());
        els.txtReplaceAllBtn?.addEventListener("click", () => this.replaceAll());

        els.txtGotoInput?.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                e.preventDefault();
                this.submitGotoLine();
            } else if (e.key === "Escape") {
                e.preventDefault();
                this.closeGotoBar({ focusTextarea: true });
            }
        });
        els.txtGotoSubmitBtn?.addEventListener("click", () => this.submitGotoLine());
        els.txtGotoCloseBtn?.addEventListener("click", () => this.closeGotoBar({ focusTextarea: true }));
    }

    load(content) {
        const ta = this.els.txtEditorTextarea;
        if (ta) {
            ta.value = content;
            ta.setSelectionRange(0, 0);
            ta.scrollTop = 0;
            ta.scrollLeft = 0;
        }
        this.history.reset(content, 0, 0);
        this.selectionScope = null;
        this.clearReplaceStatus();
        this.closeToolsMenu();
        this.syncControls();
        if (this.findOpen) {
            this.refreshMatches({ scrollToMatch: false });
        } else {
            this.renderHighlights();
        }
    }

    resetToOriginal(originalContent) {
        const ta = this.els.txtEditorTextarea;
        if (ta) {
            ta.value = originalContent;
            ta.setSelectionRange(0, 0);
        }
        this.history.reset(originalContent, 0, 0);
        this.selectionScope = null;
        this.clearReplaceStatus();
        this.syncControls();
        if (this.findOpen) {
            this.refreshMatches({ scrollToMatch: false });
        } else {
            this.renderHighlights();
        }
    }

    clear() {
        const ta = this.els.txtEditorTextarea;
        if (ta) {
            ta.value = "";
        }
        this.history.reset("", 0, 0);
        this.matches = [];
        this.activeMatchIdx = -1;
        this.selectionScope = null;
        this.closeFindBar({ focusTextarea: false });
        this.closeGotoBar({ focusTextarea: false });
        this.closeToolsMenu();
        if (this.els.txtEditorHighlights) {
            this.els.txtEditorHighlights.innerHTML = "";
        }
        if (this.els.txtEditorGutter) {
            this.els.txtEditorGutter.innerHTML = "";
        }
    }

    syncControls() {
        const els = this.els;
        const ta = els.txtEditorTextarea;
        const ro = this.isReadOnly();
        if (ta) {
            ta.readOnly = ro;
        }
        if (els.txtUndoBtn) {
            els.txtUndoBtn.disabled = ro || !this.history.canUndo();
        }
        if (els.txtRedoBtn) {
            els.txtRedoBtn.disabled = ro || !this.history.canRedo();
        }
        if (els.txtReplaceBtn) {
            els.txtReplaceBtn.disabled = ro;
            els.txtReplaceBtn.title = ro
                ? "Replace is unavailable on read-only files"
                : "Find and Replace (Ctrl+H / Cmd+Option+F)";
        }
        if (els.txtFindToggleReplaceBtn) {
            els.txtFindToggleReplaceBtn.disabled = ro;
        }
        if (ro && this.replaceOpen) {
            this.replaceOpen = false;
            this.syncFindBarVisibility();
        }
        if (els.txtReplaceInput) els.txtReplaceInput.disabled = ro;
        if (els.txtReplaceOneBtn) els.txtReplaceOneBtn.disabled = ro;
        if (els.txtReplaceAllBtn) els.txtReplaceAllBtn.disabled = ro;
        if (els.txtReplaceInSel) els.txtReplaceInSel.disabled = ro;

        if (els.txtToolsMenu) {
            els.txtToolsMenu.querySelectorAll("[data-txt-action]").forEach(btn => {
                const okRo = btn.dataset.readonlyOk === "true";
                btn.disabled = ro && !okRo;
            });
        }

        this.applyViewPreferences();
        this.updateCursorIndicator();
        this.renderGutter();
        this.syncHighlightBoxSize();
    }

    applyViewPreferences() {
        const els = this.els;
        if (els.txtEditorStage) {
            els.txtEditorStage.classList.toggle("no-wrap", !this.wordWrap);
        }
        if (els.txtWrapBtn) {
            els.txtWrapBtn.classList.toggle("active", this.wordWrap);
            els.txtWrapBtn.setAttribute("aria-pressed", String(this.wordWrap));
        }
        if (els.txtEditorGutter) {
            els.txtEditorGutter.classList.toggle("hidden", !this.showLineNumbers);
        }
        if (els.txtLinenumsBtn) {
            els.txtLinenumsBtn.classList.toggle("active", this.showLineNumbers);
            els.txtLinenumsBtn.setAttribute("aria-pressed", String(this.showLineNumbers));
        }
        this.syncHighlightBoxSize();
    }

    onEditorMutated() {
        this.onChanged();
        this.syncControls();
        if (this.findOpen) {
            this.refreshMatches({ scrollToMatch: false });
        } else {
            this.renderHighlights();
        }
    }

    applyEdit(nextText, selStart, selEnd, { coalesce = false } = {}) {
        const ta = this.els.txtEditorTextarea;
        if (!ta || this.isReadOnly()) return;
        ta.value = nextText;
        const s = Math.max(0, Math.min(selStart, nextText.length));
        const e = Math.max(s, Math.min(selEnd, nextText.length));
        ta.setSelectionRange(s, e);
        this.history.record(nextText, s, e, { coalesce });
        this.onEditorMutated();
    }

    undo() {
        const ta = this.els.txtEditorTextarea;
        if (!ta || this.isReadOnly()) return;
        const snap = this.history.undo();
        if (!snap) return;
        ta.value = snap.value;
        ta.setSelectionRange(snap.selectionStart, snap.selectionEnd);
        this.scrollOffsetIntoView(snap.selectionStart);
        this.onEditorMutated();
    }

    redo() {
        const ta = this.els.txtEditorTextarea;
        if (!ta || this.isReadOnly()) return;
        const snap = this.history.redo();
        if (!snap) return;
        ta.value = snap.value;
        ta.setSelectionRange(snap.selectionStart, snap.selectionEnd);
        this.scrollOffsetIntoView(snap.selectionStart);
        this.onEditorMutated();
    }

    handleTextareaKeyDown(e) {
        const ta = this.els.txtEditorTextarea;
        if (!ta) return;
        const mod = e.metaKey || e.ctrlKey;

        if (mod && e.key.toLowerCase() === "s") {
            e.preventDefault();
            this.onSave();
            return;
        }
        if (mod && e.key.toLowerCase() === "z" && !e.altKey) {
            e.preventDefault();
            if (!this.isReadOnly()) {
                if (e.shiftKey) {
                    this.redo();
                } else {
                    this.undo();
                }
            }
            return;
        }
        if (e.ctrlKey && !e.metaKey && !e.altKey && e.key.toLowerCase() === "y") {
            e.preventDefault();
            if (!this.isReadOnly()) {
                this.redo();
            }
            return;
        }
        if (mod && !e.altKey && !e.shiftKey && e.key.toLowerCase() === "d") {
            e.preventDefault();
            if (!this.isReadOnly()) {
                const res = duplicateLineOrSelection(ta.value, ta.selectionStart, ta.selectionEnd);
                this.applyEdit(res.text, res.selStart, res.selEnd);
            }
            return;
        }
        if (e.key === "Tab" && !mod && !e.altKey) {
            if (!this.isReadOnly()) {
                e.preventDefault();
                if (e.shiftKey) {
                    const res = outdentTextLines(ta.value, ta.selectionStart, ta.selectionEnd);
                    this.applyEdit(res.text, res.selStart, res.selEnd);
                } else {
                    const res = indentTextLines(ta.value, ta.selectionStart, ta.selectionEnd, "    ", true);
                    this.applyEdit(res.text, res.selStart, res.selEnd);
                }
            }
        }
    }

    handleGlobalKeyDown(e) {
        if (!this.isActive()) return false;
        const mod = e.metaKey || e.ctrlKey;
        const key = e.key.toLowerCase();

        if (mod && key === "s") {
            e.preventDefault();
            this.onSave();
            return true;
        }
        if (mod && !e.altKey && key === "f") {
            e.preventDefault();
            this.openFindBar({ showReplace: false });
            return true;
        }
        if ((e.ctrlKey && !e.metaKey && key === "h") ||
            (e.metaKey && e.altKey && key === "f") ||
            (mod && e.shiftKey && key === "h")) {
            e.preventDefault();
            this.openFindBar({ showReplace: !this.isReadOnly() });
            return true;
        }
        if ((e.ctrlKey && !e.metaKey && key === "g") || (e.altKey && !mod && key === "g")) {
            e.preventDefault();
            this.openGotoBar();
            return true;
        }
        if (e.key === "F3") {
            e.preventDefault();
            if (!this.findOpen) {
                this.openFindBar({ showReplace: false });
            } else {
                this.stepMatch(e.shiftKey ? -1 : 1);
            }
            return true;
        }
        if (e.key === "Escape") {
            if (this.els.txtToolsMenu && !this.els.txtToolsMenu.classList.contains("hidden")) {
                e.preventDefault();
                this.closeToolsMenu();
                this.els.txtEditorTextarea?.focus();
                return true;
            }
            if (this.findOpen) {
                e.preventDefault();
                this.closeFindBar({ focusTextarea: true });
                return true;
            }
            if (this.gotoOpen) {
                e.preventDefault();
                this.closeGotoBar({ focusTextarea: true });
                return true;
            }
        }
        return false;
    }

    openFindBar({ showReplace = false } = {}) {
        const els = this.els;
        const ta = els.txtEditorTextarea;
        const wasOpen = this.findOpen;
        this.findOpen = true;
        this.replaceOpen = Boolean(showReplace && !this.isReadOnly());
        this.closeGotoBar({ focusTextarea: false });
        this.closeToolsMenu();

        if ((!wasOpen || document.activeElement === ta) && ta && ta.selectionStart < ta.selectionEnd) {
            const selected = ta.value.slice(ta.selectionStart, ta.selectionEnd);
            if (!selected.includes("\n") && selected.length <= 200 && els.txtFindInput) {
                els.txtFindInput.value = selected;
            } else if (selected.includes("\n") && this.inSelection) {
                this.selectionScope = { start: ta.selectionStart, end: ta.selectionEnd };
            }
        }

        this.syncFindBarVisibility();
        this.syncFindFlagButtons();
        this.refreshMatches({ scrollToMatch: true });
        if (this.replaceOpen && els.txtFindInput && els.txtFindInput.value) {
            els.txtReplaceInput?.focus();
            els.txtReplaceInput?.select();
        } else {
            els.txtFindInput?.focus();
            els.txtFindInput?.select();
        }
    }

    closeFindBar({ focusTextarea = false } = {}) {
        this.findOpen = false;
        this.replaceOpen = false;
        this.matches = [];
        this.activeMatchIdx = -1;
        this.findError = null;
        this.clearReplaceStatus();
        this.syncFindBarVisibility();
        this.renderHighlights();
        if (focusTextarea) {
            this.els.txtEditorTextarea?.focus();
        }
    }

    syncFindBarVisibility() {
        const els = this.els;
        els.txtFindBar?.classList.toggle("hidden", !this.findOpen);
        els.txtReplaceRow?.classList.toggle("hidden", !(this.findOpen && this.replaceOpen));
        els.txtFindBtn?.classList.toggle("active", this.findOpen && !this.replaceOpen);
        els.txtReplaceBtn?.classList.toggle("active", this.findOpen && this.replaceOpen);
        els.txtFindToggleReplaceBtn?.classList.toggle("active", this.replaceOpen);
        els.txtFindToggleReplaceBtn?.setAttribute("aria-expanded", String(this.replaceOpen));
        this.syncHighlightBoxSize();
    }

    syncFindFlagButtons() {
        const els = this.els;
        els.txtFindCase?.classList.toggle("active", this.caseSensitive);
        els.txtFindCase?.setAttribute("aria-pressed", String(this.caseSensitive));
        els.txtFindWord?.classList.toggle("active", this.wholeWord);
        els.txtFindWord?.setAttribute("aria-pressed", String(this.wholeWord));
        els.txtFindRegex?.classList.toggle("active", this.regexMode);
        els.txtFindRegex?.setAttribute("aria-pressed", String(this.regexMode));
    }

    getSearchOptions() {
        const opts = {
            caseSensitive: this.caseSensitive,
            wholeWord: this.wholeWord,
            regex: this.regexMode
        };
        if (this.inSelection && this.selectionScope && this.selectionScope.start < this.selectionScope.end) {
            opts.rangeStart = this.selectionScope.start;
            opts.rangeEnd = this.selectionScope.end;
        }
        return opts;
    }

    refreshMatches({ scrollToMatch = false } = {}) {
        const els = this.els;
        const ta = els.txtEditorTextarea;
        const query = els.txtFindInput?.value || "";
        const text = ta?.value || "";

        if (!query) {
            this.matches = [];
            this.activeMatchIdx = -1;
            this.findError = null;
            this.updateFindStatus();
            this.renderHighlights();
            return;
        }

        const { matches, error } = findTextMatches(text, query, this.getSearchOptions());
        this.matches = matches;
        this.findError = error;

        if (error || matches.length === 0) {
            this.activeMatchIdx = -1;
        } else {
            const caret = ta ? ta.selectionStart : 0;
            let idx = matches.findIndex(m => m.start >= caret);
            if (idx < 0) idx = 0;
            this.activeMatchIdx = idx;
            if (scrollToMatch) {
                this.scrollOffsetIntoView(matches[idx].start);
            }
        }

        this.updateFindStatus();
        this.renderHighlights();
    }

    updateFindStatus() {
        const els = this.els;
        const query = els.txtFindInput?.value || "";
        const wrap = els.txtFindInput?.closest(".txt-find-input-wrap");
        wrap?.classList.toggle("is-invalid", Boolean(this.findError));

        if (els.txtFindCount) {
            els.txtFindCount.classList.toggle("is-error", Boolean(this.findError));
            if (this.findError) {
                els.txtFindCount.textContent = "Invalid regex";
                els.txtFindCount.title = this.findError;
            } else if (!query) {
                els.txtFindCount.textContent = "0 matches";
                els.txtFindCount.title = "";
            } else if (this.matches.length === 0) {
                els.txtFindCount.textContent = "No matches";
                els.txtFindCount.title = "";
            } else {
                const pos = this.activeMatchIdx >= 0 ? this.activeMatchIdx + 1 : 1;
                els.txtFindCount.textContent = `${pos} of ${this.matches.length}`;
                els.txtFindCount.title = "";
            }
        }

        const hasMatches = this.matches.length > 0 && !this.findError;
        if (els.txtFindPrevBtn) els.txtFindPrevBtn.disabled = !hasMatches;
        if (els.txtFindNextBtn) els.txtFindNextBtn.disabled = !hasMatches;
        if (els.txtReplaceOneBtn) els.txtReplaceOneBtn.disabled = this.isReadOnly() || !hasMatches;
        if (els.txtReplaceAllBtn) els.txtReplaceAllBtn.disabled = this.isReadOnly() || !hasMatches;
    }

    stepMatch(delta) {
        if (!this.findOpen || this.matches.length === 0) return;
        const n = this.matches.length;
        const base = this.activeMatchIdx >= 0 ? this.activeMatchIdx : (delta > 0 ? -1 : 0);
        this.activeMatchIdx = (base + delta + n) % n;
        const m = this.matches[this.activeMatchIdx];
        const ta = this.els.txtEditorTextarea;
        if (ta && !this.inSelection) {
            ta.setSelectionRange(m.start, m.end);
            this.updateCursorIndicator();
            this.updateGutterActiveLine();
        }
        this.scrollOffsetIntoView(m.start);
        this.updateFindStatus();
        this.renderHighlights();
    }

    replaceCurrentMatch() {
        const ta = this.els.txtEditorTextarea;
        if (!ta || this.isReadOnly() || this.matches.length === 0) return;
        if (this.activeMatchIdx < 0 || this.activeMatchIdx >= this.matches.length) {
            this.activeMatchIdx = 0;
        }
        const matchObj = this.matches[this.activeMatchIdx];
        const replaceTpl = this.els.txtReplaceInput?.value ?? "";
        const result = replaceSingleMatch(ta.value, matchObj, replaceTpl, this.regexMode);

        if (this.inSelection && this.selectionScope) {
            const deltaLen = (result.selEnd - result.selStart) - (matchObj.end - matchObj.start);
            this.selectionScope = {
                start: this.selectionScope.start,
                end: Math.max(this.selectionScope.start, this.selectionScope.end + deltaLen)
            };
        }

        this.applyEdit(result.text, result.selEnd, result.selEnd);
        this.setReplaceStatus("Replaced 1 occurrence");

        if (this.matches.length > 0) {
            let nextIdx = this.matches.findIndex(m => m.start >= result.selEnd);
            if (nextIdx < 0) nextIdx = 0;
            this.activeMatchIdx = nextIdx;
            const nextMatch = this.matches[nextIdx];
            if (!this.inSelection) {
                ta.setSelectionRange(nextMatch.start, nextMatch.end);
            }
            this.scrollOffsetIntoView(nextMatch.start);
            this.updateFindStatus();
            this.renderHighlights();
        }
    }

    replaceAll() {
        const ta = this.els.txtEditorTextarea;
        if (!ta || this.isReadOnly()) return;
        const query = this.els.txtFindInput?.value || "";
        if (!query) return;
        const replaceTpl = this.els.txtReplaceInput?.value ?? "";
        const opts = this.getSearchOptions();
        const res = replaceAllTextMatches(ta.value, query, replaceTpl, opts);
        if (res.error) {
            this.findError = res.error;
            this.updateFindStatus();
            return;
        }
        if (res.count === 0) {
            this.setReplaceStatus("0 occurrences replaced");
            return;
        }
        if (this.inSelection && this.selectionScope) {
            const lenDiff = res.text.length - ta.value.length;
            this.selectionScope = {
                start: this.selectionScope.start,
                end: Math.max(this.selectionScope.start, this.selectionScope.end + lenDiff)
            };
        }
        const pos = Math.min(ta.selectionStart, res.text.length);
        this.applyEdit(res.text, pos, pos);
        this.setReplaceStatus(`Replaced ${res.count} occurrence${res.count === 1 ? "" : "s"}`);
    }

    setReplaceStatus(msg) {
        if (this.els.txtReplaceStatus) {
            this.els.txtReplaceStatus.textContent = msg;
        }
    }

    clearReplaceStatus() {
        if (this.els.txtReplaceStatus) {
            this.els.txtReplaceStatus.textContent = "";
        }
    }

    openGotoBar() {
        this.gotoOpen = true;
        this.closeFindBar({ focusTextarea: false });
        this.closeToolsMenu();
        this.els.txtGotoBar?.classList.remove("hidden");
        this.els.txtGotoBtn?.classList.add("active");
        if (this.els.txtGotoHint) {
            this.els.txtGotoHint.textContent = "";
        }
        if (this.els.txtGotoInput) {
            const ta = this.els.txtEditorTextarea;
            const cur = ta ? getLineAndColumn(ta.value, ta.selectionStart) : { line: 1 };
            this.els.txtGotoInput.value = String(cur.line);
            this.els.txtGotoInput.focus();
            this.els.txtGotoInput.select();
        }
        this.syncHighlightBoxSize();
    }

    closeGotoBar({ focusTextarea = false } = {}) {
        this.gotoOpen = false;
        this.els.txtGotoBar?.classList.add("hidden");
        this.els.txtGotoBtn?.classList.remove("active");
        if (this.els.txtGotoHint) {
            this.els.txtGotoHint.textContent = "";
        }
        this.syncHighlightBoxSize();
        if (focusTextarea) {
            this.els.txtEditorTextarea?.focus();
        }
    }

    submitGotoLine() {
        const ta = this.els.txtEditorTextarea;
        const raw = this.els.txtGotoInput?.value || "";
        if (!ta) return;
        const res = resolveLineColumnOffset(ta.value, raw);
        if (res.error) {
            if (this.els.txtGotoHint) {
                this.els.txtGotoHint.textContent = res.error;
            }
            return;
        }
        this.closeGotoBar({ focusTextarea: true });
        ta.setSelectionRange(res.offset, res.offset);
        this.scrollOffsetIntoView(res.offset);
        this.updateCursorIndicator();
        this.updateGutterActiveLine();
    }

    toggleToolsMenu() {
        const menu = this.els.txtToolsMenu;
        const btn = this.els.txtToolsBtn;
        if (!menu) return;
        const opening = menu.classList.contains("hidden");
        menu.classList.toggle("hidden", !opening);
        btn?.setAttribute("aria-expanded", String(opening));
    }

    closeToolsMenu() {
        this.els.txtToolsMenu?.classList.add("hidden");
        this.els.txtToolsBtn?.setAttribute("aria-expanded", "false");
    }

    runToolAction(action) {
        const ta = this.els.txtEditorTextarea;
        if (!ta) return;
        const text = ta.value;
        const s = ta.selectionStart;
        const e = ta.selectionEnd;

        if (action === "copy-all") {
            void this.copyAllText(text);
            return;
        }
        if (action === "download") {
            this.downloadTextFile(text);
            return;
        }
        if (this.isReadOnly()) return;

        let res = null;
        switch (action) {
            case "upper":
            case "lower":
            case "title":
                res = transformTextCase(text, s, e, action);
                break;
            case "sort-asc":
                res = sortTextLines(text, s, e, false);
                break;
            case "sort-desc":
                res = sortTextLines(text, s, e, true);
                break;
            case "dedupe-lines":
                res = dedupeTextLines(text, s, e);
                break;
            case "remove-blank-lines":
                res = removeBlankTextLines(text, s, e);
                break;
            case "trim-trailing":
                res = trimTrailingTextWhitespace(text, s, e);
                break;
            case "duplicate-line":
                res = duplicateLineOrSelection(text, s, e);
                break;
            case "indent":
                res = indentTextLines(text, s, e, "    ", false);
                break;
            case "outdent":
                res = outdentTextLines(text, s, e);
                break;
            default:
                return;
        }

        if (res) {
            this.applyEdit(res.text, res.selStart, res.selEnd);
            ta.focus();
        }
    }

    async copyAllText(text) {
        try {
            if (navigator.clipboard && navigator.clipboard.writeText) {
                await navigator.clipboard.writeText(text);
                this.onShowBanner("ok", "Copied text file contents to clipboard.");
                return;
            }
        } catch (_ignored) {
            // Fall through to selection copy fallback
        }
        const ta = this.els.txtEditorTextarea;
        if (ta) {
            const prevStart = ta.selectionStart;
            const prevEnd = ta.selectionEnd;
            ta.focus();
            ta.select();
            try {
                document.execCommand("copy");
                this.onShowBanner("ok", "Copied text file contents to clipboard.");
            } finally {
                ta.setSelectionRange(prevStart, prevEnd);
            }
        }
    }

    downloadTextFile(text) {
        const blob = new Blob([text], { type: "text/plain;charset=utf-8" });
        const url = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = url;
        a.download = this.getFilename() || "document.txt";
        document.body.appendChild(a);
        a.click();
        a.remove();
        URL.revokeObjectURL(url);
    }

    updateCursorIndicator() {
        const el = this.els.txtEditorCursor;
        const ta = this.els.txtEditorTextarea;
        if (!el || !ta) return;
        const pos = getLineAndColumn(ta.value, ta.selectionStart);
        const selectedCount = Math.max(0, ta.selectionEnd - ta.selectionStart);
        el.textContent = selectedCount > 0
            ? `Ln ${pos.line}, Col ${pos.column} (${selectedCount} selected)`
            : `Ln ${pos.line}, Col ${pos.column}`;
    }

    syncHighlightBoxSize() {
        const ta = this.els.txtEditorTextarea;
        const hl = this.els.txtEditorHighlights;
        if (!ta || !hl) return;
        hl.style.width = `${ta.clientWidth}px`;
        hl.style.height = `${ta.clientHeight}px`;
        hl.scrollTop = ta.scrollTop;
        hl.scrollLeft = ta.scrollLeft;
    }

    renderHighlights() {
        const hl = this.els.txtEditorHighlights;
        const ta = this.els.txtEditorTextarea;
        if (!hl || !ta) return;

        if (!this.findOpen || this.matches.length === 0) {
            hl.innerHTML = "";
            return;
        }

        const text = ta.value;
        let html = "";
        let cursor = 0;
        for (let i = 0; i < this.matches.length; i++) {
            const m = this.matches[i];
            if (m.start > cursor) {
                html += escapeHtmlBasic(text.slice(cursor, m.start));
            }
            const cls = i === this.activeMatchIdx ? "txt-find-mark is-current" : "txt-find-mark";
            html += `<mark class="${cls}">${escapeHtmlBasic(text.slice(m.start, m.end))}</mark>`;
            cursor = m.end;
        }
        if (cursor < text.length) {
            html += escapeHtmlBasic(text.slice(cursor));
        }
        if (text.endsWith("\n")) {
            html += " ";
        }
        hl.innerHTML = html;
        this.syncHighlightBoxSize();
    }

    ensureMeasureEl() {
        if (!this.measureEl) {
            const div = document.createElement("div");
            div.setAttribute("aria-hidden", "true");
            div.style.position = "fixed";
            div.style.top = "-99999px";
            div.style.left = "-99999px";
            div.style.visibility = "hidden";
            div.style.pointerEvents = "none";
            div.style.fontFamily = "ui-monospace, SFMono-Regular, Menlo, monospace";
            div.style.fontSize = "13px";
            div.style.lineHeight = `${LINE_HEIGHT_PX}px`;
            div.style.tabSize = "4";
            div.style.whiteSpace = "pre-wrap";
            div.style.overflowWrap = "break-word";
            div.style.wordBreak = "normal";
            div.style.boxSizing = "content-box";
            div.style.padding = "0";
            div.style.margin = "0";
            document.body.appendChild(div);
            this.measureEl = div;
        }
        return this.measureEl;
    }

    measureWrappedHeight(text, innerWidth) {
        const el = this.ensureMeasureEl();
        el.style.width = `${Math.max(40, innerWidth)}px`;
        el.textContent = text.length === 0 ? " " : text;
        return Math.max(LINE_HEIGHT_PX, Math.round(el.getBoundingClientRect().height));
    }

    renderGutter() {
        const gutter = this.els.txtEditorGutter;
        const ta = this.els.txtEditorTextarea;
        if (!gutter || !ta || !this.showLineNumbers || !this.isActive()) return;

        const text = ta.value;
        const lines = text.split("\n");
        const activeLine = getLineAndColumn(text, ta.selectionStart).line;
        const innerWidth = Math.max(0, ta.clientWidth - EDITOR_PAD_PX * 2);
        const canMeasureWrap = this.wordWrap && innerWidth > 40 && lines.length <= MAX_WRAP_MEASURE_LINES;
        const approxCharsPerLine = canMeasureWrap ? Math.max(8, Math.floor(innerWidth / 8.5)) : Infinity;

        const frag = document.createDocumentFragment();
        for (let i = 0; i < lines.length; i++) {
            const lineNum = i + 1;
            const div = document.createElement("div");
            div.className = lineNum === activeLine ? "txt-gutter-line is-active" : "txt-gutter-line";
            div.textContent = String(lineNum);
            if (canMeasureWrap && lines[i].length > approxCharsPerLine) {
                const h = this.measureWrappedHeight(lines[i], innerWidth);
                if (h !== LINE_HEIGHT_PX) {
                    div.style.height = `${h}px`;
                }
            }
            frag.appendChild(div);
        }
        gutter.replaceChildren(frag);

        const digits = String(lines.length).length;
        gutter.style.width = `${Math.max(46, digits * 9 + 24)}px`;
        gutter.scrollTop = ta.scrollTop;
    }

    updateGutterActiveLine() {
        const gutter = this.els.txtEditorGutter;
        const ta = this.els.txtEditorTextarea;
        if (!gutter || !ta || !this.showLineNumbers) return;
        const activeLine = getLineAndColumn(ta.value, ta.selectionStart).line;
        const prev = gutter.querySelector(".txt-gutter-line.is-active");
        if (prev) prev.classList.remove("is-active");
        const next = gutter.children[activeLine - 1];
        if (next) next.classList.add("is-active");
    }

    scrollOffsetIntoView(offset) {
        const ta = this.els.txtEditorTextarea;
        if (!ta) return;
        const prefix = ta.value.slice(0, Math.max(0, Math.min(offset, ta.value.length)));
        let pixelY;
        if (this.wordWrap && ta.clientWidth > EDITOR_PAD_PX * 2 + 40) {
            const innerWidth = ta.clientWidth - EDITOR_PAD_PX * 2;
            const el = this.ensureMeasureEl();
            el.style.width = `${innerWidth}px`;
            el.textContent = prefix.endsWith("\n") ? `${prefix} ` : (prefix || " ");
            pixelY = EDITOR_PAD_PX + Math.max(0, el.getBoundingClientRect().height - LINE_HEIGHT_PX);
        } else {
            const lineIdx = prefix.split("\n").length - 1;
            pixelY = EDITOR_PAD_PX + lineIdx * LINE_HEIGHT_PX;
        }

        const viewTop = ta.scrollTop;
        const viewHeight = ta.clientHeight || 240;
        if (pixelY < viewTop + EDITOR_PAD_PX || pixelY > viewTop + viewHeight - LINE_HEIGHT_PX * 2) {
            ta.scrollTop = Math.max(0, pixelY - viewHeight / 3);
        }
        if (!this.wordWrap && ta.clientWidth > EDITOR_PAD_PX * 2) {
            const lineStart = prefix.lastIndexOf("\n") + 1;
            const colChars = prefix.length - lineStart;
            const approxX = EDITOR_PAD_PX + colChars * 7.8;
            const viewLeft = ta.scrollLeft;
            const viewW = ta.clientWidth;
            if (approxX < viewLeft + EDITOR_PAD_PX || approxX > viewLeft + viewW - 60) {
                ta.scrollLeft = Math.max(0, approxX - viewW / 3);
            }
        }
        if (this.els.txtEditorHighlights) {
            this.els.txtEditorHighlights.scrollTop = ta.scrollTop;
            this.els.txtEditorHighlights.scrollLeft = ta.scrollLeft;
        }
        if (this.els.txtEditorGutter) {
            this.els.txtEditorGutter.scrollTop = ta.scrollTop;
        }
    }
}
