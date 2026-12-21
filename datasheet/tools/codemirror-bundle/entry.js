import { basicSetup } from "codemirror";
import { EditorState, Compartment, StateField, StateEffect, RangeSetBuilder } from "@codemirror/state";
import { EditorView, keymap, placeholder as cmPlaceholder, gutter, GutterMarker, Decoration, hoverTooltip } from "@codemirror/view";
import { indentWithTab, undo, redo, undoDepth, redoDepth } from "@codemirror/commands";
import { openSearchPanel, gotoLine } from "@codemirror/search";
import { setDiagnostics, lintGutter } from "@codemirror/lint";
import { oneDark } from "@codemirror/theme-one-dark";
import { HighlightStyle, syntaxHighlighting } from "@codemirror/language";
import { tags } from "@lezer/highlight";
import { java } from "@codemirror/lang-java";
import { python } from "@codemirror/lang-python";
import { javascript } from "@codemirror/lang-javascript";
import { json } from "@codemirror/lang-json";
import { sql } from "@codemirror/lang-sql";
import { markdown } from "@codemirror/lang-markdown";
import { xml } from "@codemirror/lang-xml";

const lightHighlight = HighlightStyle.define([
    { tag: tags.keyword, color: "#7c3aed", fontWeight: "600" },
    { tag: [tags.name, tags.deleted, tags.character, tags.propertyName, tags.macroName], color: "#0f172a" },
    { tag: [tags.function(tags.variableName), tags.labelName], color: "#0369a1" },
    { tag: [tags.color, tags.constant(tags.name), tags.standard(tags.name)], color: "#b45309" },
    { tag: [tags.definition(tags.name), tags.separator], color: "#0f172a" },
    { tag: [tags.typeName, tags.className, tags.number, tags.changed, tags.annotation, tags.modifier, tags.self, tags.namespace], color: "#0e7490" },
    { tag: [tags.operator, tags.operatorKeyword, tags.url, tags.escape, tags.regexp, tags.link, tags.special(tags.string)], color: "#be123c" },
    { tag: [tags.meta, tags.comment], color: "#64748b", fontStyle: "italic" },
    { tag: tags.string, color: "#15803d" },
    { tag: tags.bool, color: "#b45309", fontWeight: "600" },
    { tag: tags.invalid, color: "#dc2626" }
]);

const lightTheme = EditorView.theme({
    "&": {
        backgroundColor: "#ffffff",
        color: "#0f172a",
        height: "100%",
        fontSize: "13px"
    },
    ".cm-content": {
        fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "Liberation Mono", "Courier New", monospace',
        caretColor: "#0284c7"
    },
    ".cm-gutters": {
        backgroundColor: "#f8fafc",
        color: "#64748b",
        borderRight: "1px solid #e2e8f0"
    },
    ".cm-activeLine": {
        backgroundColor: "rgba(14, 165, 233, 0.08)"
    },
    ".cm-activeLineGutter": {
        backgroundColor: "rgba(14, 165, 233, 0.12)"
    },
    ".cm-selectionBackground, ::selection": {
        backgroundColor: "rgba(14, 165, 233, 0.24) !important"
    },
    ".cm-scroller": {
        overflow: "auto"
    }
}, { dark: false });

const darkLayoutTheme = EditorView.theme({
    "&": {
        height: "100%",
        fontSize: "13px"
    },
    ".cm-content": {
        fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "Liberation Mono", "Courier New", monospace'
    },
    ".cm-scroller": {
        overflow: "auto"
    }
}, { dark: true });

function languageExtension(lang) {
    const lower = String(lang || "").trim().toLowerCase();
    switch (lower) {
        case "java":
            return java();
        case "python":
        case "py":
            return python();
        case "js":
        case "javascript":
        case "mjs":
        case "cjs":
            return javascript();
        case "ts":
        case "typescript":
        case "dts":
            return javascript({ typescript: true });
        case "json":
        case "jsonc":
        case "code-workspace":
            return json();
        case "sql":
            return sql();
        case "md":
        case "markdown":
            return markdown();
        case "xml":
        case "pom":
        case "html":
            return xml();
        default:
            return [];
    }
}

function themeExtension(dark) {
    return dark
        ? [oneDark, darkLayoutTheme]
        : [lightTheme, syntaxHighlighting(lightHighlight)];
}

function mapDiagnostics(doc, diags) {
    if (!Array.isArray(diags) || diags.length === 0) {
        return [];
    }
    const maxLines = doc.lines;
    const out = [];
    for (const d of diags) {
        if (!d) continue;
        const lineNum = Math.max(1, Math.min(maxLines, Number(d.line) > 0 ? Math.floor(Number(d.line)) : 1));
        const lineInfo = doc.line(lineNum);
        const colOffset = Number(d.column) > 0 ? Math.floor(Number(d.column)) - 1 : 0;
        const from = Math.min(lineInfo.to, lineInfo.from + Math.max(0, colOffset));
        const to = Math.min(lineInfo.to, Math.max(from + 1, lineInfo.to));
        const sevRaw = String(d.severity || "error").toLowerCase();
        const severity = sevRaw === "warning" || sevRaw === "warn" ? "warning" : (sevRaw === "info" ? "info" : "error");
        out.push({
            from: from <= lineInfo.to ? from : lineInfo.from,
            to: to >= from ? to : lineInfo.to,
            severity,
            message: String(d.message || "Build error")
        });
    }
    return out;
}

const setBreakpointsEffect = StateEffect.define();
const setExecLineEffect = StateEffect.define();

class DebugGutterSpacerMarker extends GutterMarker {
    toDOM() {
        const el = document.createElement("span");
        el.className = "cm-debug-gutter-spacer";
        return el;
    }
}

class DebugGutterMarker extends GutterMarker {
    constructor(bp, isExec, isTopFrame) {
        super();
        this.bp = bp || null;
        this.isExec = Boolean(isExec);
        this.isTopFrame = isTopFrame !== false;
    }

    eq(other) {
        if (!other || !(other instanceof DebugGutterMarker)) return false;
        if (this.isExec !== other.isExec || this.isTopFrame !== other.isTopFrame) return false;
        if (!this.bp && !other.bp) return true;
        if (!this.bp || !other.bp) return false;
        return this.bp.enabled === other.bp.enabled
            && this.bp.verified === other.bp.verified
            && (this.bp.condition || "") === (other.bp.condition || "")
            && (this.bp.logMessage || "") === (other.bp.logMessage || "");
    }

    toDOM() {
        const wrap = document.createElement("span");
        wrap.className = "cm-debug-gutter-cell";
        if (this.bp) {
            const dot = document.createElement("span");
            const isLog = Boolean(this.bp.logMessage);
            const isCond = !isLog && Boolean(this.bp.condition);
            const cls = ["cm-debug-bp"];
            if (!this.bp.enabled) cls.push("is-disabled");
            else if (this.bp.verified === false) cls.push("is-unverified");
            if (isLog) cls.push("is-logpoint");
            else if (isCond) cls.push("is-conditional");
            dot.className = cls.join(" ");
            const parts = [];
            if (isLog) parts.push(`Logpoint: ${this.bp.logMessage}`);
            else if (isCond) parts.push(`Breakpoint if ${this.bp.condition}`);
            else parts.push("Breakpoint");
            if (!this.bp.enabled) parts.push("(disabled)");
            else if (this.bp.verified === false) parts.push("(unverified)");
            dot.title = parts.join(" ");
            wrap.appendChild(dot);
        }
        if (this.isExec) {
            const arrow = document.createElement("span");
            arrow.className = this.isTopFrame ? "cm-debug-exec-arrow" : "cm-debug-exec-arrow is-frame";
            arrow.textContent = "▶";
            arrow.title = this.isTopFrame ? "Paused here" : "Active call frame";
            wrap.appendChild(arrow);
        }
        return wrap;
    }
}

function buildBreakpointsRangeSet(doc, bps) {
    if (!Array.isArray(bps) || bps.length === 0) {
        return new Map();
    }
    const maxLines = doc.lines;
    const byLine = new Map();
    for (const bp of bps) {
        if (!bp) continue;
        const ln = Math.floor(Number(bp.line) || 0);
        if (ln >= 1 && ln <= maxLines) {
            byLine.set(ln, bp);
        }
    }
    return byLine;
}

function buildGutterRangeSet(doc, bpMap, execState) {
    const lines = new Set(bpMap.keys());
    if (execState && execState.line >= 1 && execState.line <= doc.lines) {
        lines.add(execState.line);
    }
    const sorted = Array.from(lines).sort((a, b) => a - b);
    const builder = new RangeSetBuilder();
    for (const ln of sorted) {
        const lineInfo = doc.line(ln);
        const bp = bpMap.get(ln) || null;
        const isExec = Boolean(execState && execState.line === ln);
        builder.add(lineInfo.from, lineInfo.from, new DebugGutterMarker(bp, isExec, execState?.isTopFrame));
    }
    return builder.finish();
}

function extractHoverExpr(doc, pos) {
    const lineInfo = doc.lineAt(pos);
    const text = lineInfo.text;
    const col = pos - lineInfo.from;
    const isPart = (ch) => /[A-Za-z0-9_$.]/.test(ch);
    if (col < 0 || col >= text.length || !/[A-Za-z0-9_$]/.test(text[col])) {
        return null;
    }
    let start = col;
    while (start > 0 && isPart(text[start - 1])) start--;
    let end = col + 1;
    while (end < text.length && /[A-Za-z0-9_$]/.test(text[end])) end++;
    while (start < end && text[start] === ".") start++;
    while (end > start && text[end - 1] === ".") end--;
    const expr = text.slice(start, end).trim();
    if (!expr || /^\d+$/.test(expr)) return null;
    return { expr, from: lineInfo.from + start, to: lineInfo.from + end, line: lineInfo.number };
}

export function createCodeEditor(container, options = {}) {
    const langComp = new Compartment();
    const themeComp = new Compartment();
    const readOnlyComp = new Compartment();
    const wrapComp = new Compartment();

    const onChange = typeof options.onChange === "function" ? options.onChange : null;
    const onSave = typeof options.onSave === "function" ? options.onSave : null;
    const onRun = typeof options.onRun === "function" ? options.onRun : null;
    const onStateChange = typeof options.onStateChange === "function" ? options.onStateChange : null;
    const debugGutterEnabled = Boolean(options.debugGutter);
    const onBreakpointToggle = typeof options.onBreakpointToggle === "function" ? options.onBreakpointToggle : null;
    const onBreakpointContextMenu = typeof options.onBreakpointContextMenu === "function" ? options.onBreakpointContextMenu : null;
    const onHoverEvaluate = typeof options.onHoverEvaluate === "function" ? options.onHoverEvaluate : null;
    const contentId = typeof options.contentId === "string" && options.contentId.trim() ? options.contentId.trim() : null;
    const ariaLabel = typeof options.ariaLabel === "string" && options.ariaLabel.trim() ? options.ariaLabel.trim() : null;
    const placeholderText = typeof options.placeholder === "string" && options.placeholder.length > 0 ? options.placeholder : null;

    let suppressChange = false;
    let currentLang = options.language || "";
    let currentDark = Boolean(options.dark);
    let currentReadOnly = Boolean(options.readOnly);
    let currentWrap = Boolean(options.wordWrap);
    let currentBreakpoints = [];
    let currentExecLine = { line: 0, isTopFrame: true };

    const debugStateField = debugGutterEnabled ? StateField.define({
        create() {
            return { bps: new Map(), exec: { line: 0, isTopFrame: true } };
        },
        update(value, tr) {
            let nextBps = value.bps;
            let nextExec = value.exec;
            let changed = false;
            if (tr.docChanged) {
                const remapped = new Map();
                for (const [ln, bp] of value.bps.entries()) {
                    if (ln >= 1 && ln <= tr.newDoc.lines) {
                        remapped.set(ln, bp);
                    }
                }
                nextBps = remapped;
                if (value.exec.line > tr.newDoc.lines) {
                    nextExec = { line: 0, isTopFrame: true };
                }
                changed = true;
            }
            for (const eff of tr.effects) {
                if (eff.is(setBreakpointsEffect)) {
                    nextBps = buildBreakpointsRangeSet(tr.newDoc, eff.value);
                    changed = true;
                } else if (eff.is(setExecLineEffect)) {
                    nextExec = eff.value || { line: 0, isTopFrame: true };
                    changed = true;
                }
            }
            return changed ? { bps: nextBps, exec: nextExec } : value;
        }
    }) : null;

    const debugGutterMarkersField = debugStateField ? StateField.define({
        create(state) {
            const ds = state.field(debugStateField);
            return buildGutterRangeSet(state.doc, ds.bps, ds.exec);
        },
        update(set, tr) {
            if (tr.docChanged || tr.effects.some(e => e.is(setBreakpointsEffect) || e.is(setExecLineEffect))) {
                const ds = tr.state.field(debugStateField);
                return buildGutterRangeSet(tr.newDoc, ds.bps, ds.exec);
            }
            return set;
        }
    }) : null;

    const execLineDecoExt = debugStateField ? EditorView.decorations.compute([debugStateField], (state) => {
        const ds = state.field(debugStateField);
        if (!ds.exec || ds.exec.line < 1 || ds.exec.line > state.doc.lines) {
            return Decoration.none;
        }
        const lineInfo = state.doc.line(ds.exec.line);
        const cls = ds.exec.isTopFrame ? "cm-debug-exec-line" : "cm-debug-frame-line";
        return Decoration.set([Decoration.line({ class: cls }).range(lineInfo.from)]);
    }) : [];

    const debugGutterExt = debugGutterMarkersField ? gutter({
        class: "cm-debug-gutter",
        markers: (v) => v.state.field(debugGutterMarkersField),
        initialSpacer: () => new DebugGutterSpacerMarker(),
        domEventHandlers: {
            mousedown(v, line, event) {
                if (event.button !== 0) return false;
                const lineNum = v.state.doc.lineAt(line.from).number;
                if (event.shiftKey && onBreakpointContextMenu) {
                    event.preventDefault();
                    onBreakpointContextMenu(lineNum, event);
                    return true;
                }
                if (onBreakpointToggle) {
                    event.preventDefault();
                    onBreakpointToggle(lineNum, event);
                    return true;
                }
                return false;
            },
            contextmenu(v, line, event) {
                if (!onBreakpointContextMenu) return false;
                const lineNum = v.state.doc.lineAt(line.from).number;
                event.preventDefault();
                onBreakpointContextMenu(lineNum, event);
                return true;
            }
        }
    }) : [];

    const debugHoverExt = (debugGutterEnabled && onHoverEvaluate) ? hoverTooltip(async (v, pos) => {
        const target = extractHoverExpr(v.state.doc, pos);
        if (!target) return null;
        let res;
        try {
            res = await onHoverEvaluate(target.expr, target.line);
        } catch {
            return null;
        }
        if (!res || !res.ok) return null;
        return {
            pos: target.from,
            end: target.to,
            above: true,
            create() {
                const dom = document.createElement("div");
                dom.className = "cm-debug-hover-tip";
                const nameEl = document.createElement("span");
                nameEl.className = "cm-debug-hover-name";
                nameEl.textContent = target.expr;
                const eqEl = document.createElement("span");
                eqEl.className = "cm-debug-hover-eq";
                eqEl.textContent = " = ";
                const valEl = document.createElement("span");
                valEl.className = "cm-debug-hover-val";
                valEl.textContent = String(res.value ?? "");
                dom.append(nameEl, eqEl, valEl);
                if (res.type) {
                    const typeEl = document.createElement("span");
                    typeEl.className = "cm-debug-hover-type";
                    typeEl.textContent = ` (${res.type})`;
                    dom.appendChild(typeEl);
                }
                return { dom };
            }
        };
    }, { hoverTime: 300 }) : [];

    /** @type {EditorView} */
    let view;

    const getCursor = () => {
        const sel = view.state.selection.main;
        const lineInfo = view.state.doc.lineAt(sel.head);
        return {
            line: lineInfo.number,
            col: sel.head - lineInfo.from + 1,
            selectionLength: Math.abs(sel.to - sel.from)
        };
    };

    const snapshotState = () => ({
        canUndo: !currentReadOnly && undoDepth(view.state) > 0,
        canRedo: !currentReadOnly && redoDepth(view.state) > 0,
        readOnly: currentReadOnly,
        wordWrap: currentWrap,
        cursor: getCursor()
    });

    const emitStateChange = () => {
        if (onStateChange && view) {
            onStateChange(snapshotState());
        }
    };

    const focusReplaceInput = () => {
        if (currentReadOnly || !view) return false;
        openSearchPanel(view);
        const tryFocus = () => {
            const input = view.dom.querySelector('.cm-search input[name="replace"]');
            if (input instanceof HTMLInputElement) {
                input.focus();
                input.select();
            }
        };
        if (typeof window !== "undefined" && typeof window.requestAnimationFrame === "function") {
            window.requestAnimationFrame(tryFocus);
        } else {
            tryFocus();
        }
        return true;
    };

    const buildContentAttributes = () => {
        const attrs = {};
        if (contentId) attrs.id = contentId;
        if (ariaLabel) attrs["aria-label"] = ariaLabel;
        return Object.keys(attrs).length > 0 ? EditorView.contentAttributes.of(attrs) : [];
    };

    const buildKeyBindings = () => {
        const bindings = [
            indentWithTab,
            {
                key: "Mod-h",
                preventDefault: true,
                run: () => focusReplaceInput()
            }
        ];
        if (onSave) {
            bindings.push({
                key: "Mod-s",
                preventDefault: true,
                run: () => {
                    onSave();
                    return true;
                }
            });
        }
        if (onRun) {
            bindings.push({
                key: "Mod-Enter",
                preventDefault: true,
                run: () => {
                    onRun();
                    return true;
                }
            });
        }
        return keymap.of(bindings);
    };

    const buildExtensions = () => [
        debugStateField || [],
        debugGutterMarkersField || [],
        debugGutterExt,
        execLineDecoExt,
        debugHoverExt,
        basicSetup,
        lintGutter(),
        buildKeyBindings(),
        buildContentAttributes(),
        placeholderText ? cmPlaceholder(placeholderText) : [],
        langComp.of(languageExtension(currentLang)),
        themeComp.of(themeExtension(currentDark)),
        wrapComp.of(currentWrap ? EditorView.lineWrapping : []),
        readOnlyComp.of([
            EditorState.readOnly.of(currentReadOnly),
            EditorView.editable.of(!currentReadOnly)
        ]),
        EditorView.updateListener.of((update) => {
            if (update.docChanged && !suppressChange && onChange) {
                onChange(update.state.doc.toString());
            }
            if (update.docChanged || update.selectionSet) {
                emitStateChange();
            }
        })
    ];

    const state = EditorState.create({
        doc: typeof options.value === "string" ? options.value : "",
        extensions: buildExtensions()
    });

    view = new EditorView({
        state,
        parent: container
    });

    const controller = {
        view,
        getValue() {
            return view.state.doc.toString();
        },
        setValue(text, { preserveHistory = false } = {}) {
            const next = typeof text === "string" ? text : "";
            const current = view.state.doc.toString();
            if (next === current && preserveHistory) {
                emitStateChange();
                return;
            }
            suppressChange = true;
            try {
                if (preserveHistory) {
                    view.dispatch({
                        changes: { from: 0, to: current.length, insert: next }
                    });
                } else {
                    const nextState = EditorState.create({
                        doc: next,
                        extensions: buildExtensions()
                    });
                    view.setState(nextState);
                    if (debugGutterEnabled) {
                        view.dispatch({
                            effects: [
                                setBreakpointsEffect.of(currentBreakpoints),
                                setExecLineEffect.of(currentExecLine)
                            ]
                        });
                    }
                }
            } finally {
                suppressChange = false;
            }
            emitStateChange();
        },
        setLanguage(lang) {
            currentLang = lang || "";
            view.dispatch({
                effects: langComp.reconfigure(languageExtension(currentLang))
            });
        },
        setTheme(dark) {
            currentDark = Boolean(dark);
            view.dispatch({
                effects: themeComp.reconfigure(themeExtension(currentDark))
            });
        },
        setReadOnly(ro) {
            currentReadOnly = Boolean(ro);
            view.dispatch({
                effects: readOnlyComp.reconfigure([
                    EditorState.readOnly.of(currentReadOnly),
                    EditorView.editable.of(!currentReadOnly)
                ])
            });
            emitStateChange();
        },
        isReadOnly() {
            return currentReadOnly;
        },
        undo() {
            if (currentReadOnly) return false;
            const ok = undo(view);
            view.focus();
            emitStateChange();
            return ok;
        },
        redo() {
            if (currentReadOnly) return false;
            const ok = redo(view);
            view.focus();
            emitStateChange();
            return ok;
        },
        canUndo() {
            return !currentReadOnly && undoDepth(view.state) > 0;
        },
        canRedo() {
            return !currentReadOnly && redoDepth(view.state) > 0;
        },
        openFind() {
            const ok = openSearchPanel(view);
            const input = view.dom.querySelector('.cm-search input[name="search"]');
            if (input instanceof HTMLInputElement) {
                input.focus();
                input.select();
            }
            return ok;
        },
        openReplace() {
            return focusReplaceInput();
        },
        openGotoLine() {
            return gotoLine(view);
        },
        setWordWrap(enabled) {
            currentWrap = Boolean(enabled);
            view.dispatch({
                effects: wrapComp.reconfigure(currentWrap ? EditorView.lineWrapping : [])
            });
            emitStateChange();
        },
        toggleWordWrap() {
            controller.setWordWrap(!currentWrap);
            return currentWrap;
        },
        getWordWrap() {
            return currentWrap;
        },
        getSelection() {
            const sel = view.state.selection.main;
            return sel.to > sel.from ? view.state.doc.sliceString(sel.from, sel.to) : "";
        },
        replaceSelection(text) {
            const insert = typeof text === "string" ? text : "";
            view.dispatch(view.state.replaceSelection(insert));
            emitStateChange();
        },
        getCursor,
        setDiagnostics(diags) {
            const mapped = mapDiagnostics(view.state.doc, diags);
            view.dispatch(setDiagnostics(view.state, mapped));
        },
        setBreakpoints(bps) {
            currentBreakpoints = Array.isArray(bps) ? bps : [];
            if (debugGutterEnabled) {
                view.dispatch({ effects: setBreakpointsEffect.of(currentBreakpoints) });
            }
        },
        setExecutionLine(line, { isTopFrame = true } = {}) {
            const ln = Math.floor(Number(line) || 0);
            currentExecLine = { line: ln > 0 ? ln : 0, isTopFrame: isTopFrame !== false };
            if (debugGutterEnabled) {
                view.dispatch({ effects: setExecLineEffect.of(currentExecLine) });
            }
        },
        clearDebugState() {
            currentExecLine = { line: 0, isTopFrame: true };
            if (debugGutterEnabled) {
                view.dispatch({ effects: setExecLineEffect.of(currentExecLine) });
            }
        },
        goToLine(line, col = 1) {
            const lineNum = Math.max(1, Math.min(view.state.doc.lines, Math.floor(Number(line) || 1)));
            const lineInfo = view.state.doc.line(lineNum);
            const colOffset = Math.max(0, Math.floor(Number(col) || 1) - 1);
            const pos = Math.min(lineInfo.to, lineInfo.from + colOffset);
            view.dispatch({
                selection: { anchor: pos },
                scrollIntoView: true
            });
            view.focus();
            emitStateChange();
        },
        focus() {
            view.focus();
        },
        destroy() {
            view.destroy();
        }
    };

    if (Array.isArray(options.diagnostics) && options.diagnostics.length > 0) {
        controller.setDiagnostics(options.diagnostics);
    }
    emitStateChange();

    return controller;
}
