import { basicSetup } from "codemirror";
import { EditorState, Compartment } from "@codemirror/state";
import { EditorView, keymap, placeholder as cmPlaceholder } from "@codemirror/view";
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

export function createCodeEditor(container, options = {}) {
    const langComp = new Compartment();
    const themeComp = new Compartment();
    const readOnlyComp = new Compartment();
    const wrapComp = new Compartment();

    const onChange = typeof options.onChange === "function" ? options.onChange : null;
    const onSave = typeof options.onSave === "function" ? options.onSave : null;
    const onRun = typeof options.onRun === "function" ? options.onRun : null;
    const onStateChange = typeof options.onStateChange === "function" ? options.onStateChange : null;
    const contentId = typeof options.contentId === "string" && options.contentId.trim() ? options.contentId.trim() : null;
    const ariaLabel = typeof options.ariaLabel === "string" && options.ariaLabel.trim() ? options.ariaLabel.trim() : null;
    const placeholderText = typeof options.placeholder === "string" && options.placeholder.length > 0 ? options.placeholder : null;

    let suppressChange = false;
    let currentLang = options.language || "";
    let currentDark = Boolean(options.dark);
    let currentReadOnly = Boolean(options.readOnly);
    let currentWrap = Boolean(options.wordWrap);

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
