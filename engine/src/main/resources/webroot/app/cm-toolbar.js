import { createCodeEditor } from "../vendor/codemirror/codemirror6.bundle.js";

/** @type {Set<any>} */
const activeEditors = new Set();
/** @type {MutationObserver|null} */
let sharedThemeObserver = null;

function isDarkTheme() {
    const t = document.documentElement?.dataset?.theme;
    return t !== "light";
}

function ensureSharedThemeObserver() {
    if (sharedThemeObserver || typeof MutationObserver === "undefined") return;
    sharedThemeObserver = new MutationObserver(() => {
        const dark = isDarkTheme();
        for (const ed of activeEditors) {
            if (ed && typeof ed.setTheme === "function") {
                ed.setTheme(dark);
            }
        }
    });
    sharedThemeObserver.observe(document.documentElement, {
        attributes: true,
        attributeFilter: ["data-theme"]
    });
}

export function langFromPath(path) {
    const p = String(path || "").toLowerCase();
    if (p.endsWith(".java")) return "java";
    if (p.endsWith(".py")) return "python";
    if (p.endsWith(".js") || p.endsWith(".mjs") || p.endsWith(".cjs")) return "js";
    if (p.endsWith(".ts") || p.endsWith(".d.ts")) return "ts";
    if (p.endsWith(".json") || p.endsWith(".jsonc") || p.endsWith(".code-workspace")) return "json";
    if (p.endsWith(".xml") || p.endsWith(".pom") || p.endsWith(".html")) return "xml";
    if (p.endsWith(".md")) return "markdown";
    if (p.endsWith(".sql")) return "sql";
    return "plain";
}

/**
 * Mounts a CodeMirror 6 editor in `hostEl` paired with a shared compact toolbar in `toolbarEl`
 * (Undo, Redo, Find, Replace, Go to Line, Word Wrap toggle, and passive `Ln X, Col Y` cursor readout).
 *
 * @param {HTMLElement} hostEl
 * @param {HTMLElement|null} toolbarEl
 * @param {Record<string, any>} [options]
 */
export function createToolbarCodeEditor(hostEl, toolbarEl, options = {}) {
    if (!hostEl) {
        throw new Error("CodeMirror host element is required");
    }
    ensureSharedThemeObserver();

    let latestState = {
        canUndo: false,
        canRedo: false,
        readOnly: Boolean(options.readOnly),
        wordWrap: Boolean(options.wordWrap),
        cursor: { line: 1, col: 1, selectionLength: 0 }
    };

    /** @type {HTMLButtonElement|null} */
    let undoBtn = null;
    /** @type {HTMLButtonElement|null} */
    let redoBtn = null;
    /** @type {HTMLButtonElement|null} */
    let findBtn = null;
    /** @type {HTMLButtonElement|null} */
    let replaceBtn = null;
    /** @type {HTMLButtonElement|null} */
    let gotoBtn = null;
    /** @type {HTMLButtonElement|null} */
    let wrapBtn = null;
    /** @type {HTMLSpanElement|null} */
    let cursorEl = null;

    const applyToolbarState = (snap) => {
        if (snap) {
            latestState = snap;
        }
        if (undoBtn) undoBtn.disabled = latestState.readOnly || !latestState.canUndo;
        if (redoBtn) redoBtn.disabled = latestState.readOnly || !latestState.canRedo;
        if (replaceBtn) replaceBtn.disabled = latestState.readOnly;
        if (wrapBtn) {
            const wrapped = Boolean(latestState.wordWrap);
            wrapBtn.classList.toggle("active", wrapped);
            wrapBtn.setAttribute("aria-pressed", wrapped ? "true" : "false");
        }
        if (cursorEl) {
            const c = latestState.cursor || { line: 1, col: 1, selectionLength: 0 };
            const base = `Ln ${c.line}, Col ${c.col}`;
            cursorEl.textContent = c.selectionLength > 0 ? `${base} · ${c.selectionLength} sel` : base;
        }
    };

    if (toolbarEl) {
        toolbarEl.classList.add("cm-toolbar");
        toolbarEl.innerHTML = `
            <div class="cm-toolbar-group" role="group" aria-label="Editor actions">
                <button type="button" class="btn-mini" data-cm-action="undo" title="Undo (Cmd/Ctrl+Z)">Undo</button>
                <button type="button" class="btn-mini" data-cm-action="redo" title="Redo (Cmd/Ctrl+Shift+Z)">Redo</button>
                <span class="cm-toolbar-sep" aria-hidden="true"></span>
                <button type="button" class="btn-mini" data-cm-action="find" title="Find (Cmd/Ctrl+F)">Find</button>
                <button type="button" class="btn-mini" data-cm-action="replace" title="Find &amp; Replace (Cmd/Ctrl+H)">Replace</button>
                <button type="button" class="btn-mini" data-cm-action="goto" title="Go to Line (Alt+G)">Line…</button>
                <span class="cm-toolbar-sep" aria-hidden="true"></span>
                <button type="button" class="btn-mini" data-cm-action="wrap" aria-pressed="false" title="Toggle word wrapping">Wrap</button>
            </div>
            <span class="cm-toolbar-cursor" role="status" aria-live="polite">Ln 1, Col 1</span>
        `;
        undoBtn = toolbarEl.querySelector('[data-cm-action="undo"]');
        redoBtn = toolbarEl.querySelector('[data-cm-action="redo"]');
        findBtn = toolbarEl.querySelector('[data-cm-action="find"]');
        replaceBtn = toolbarEl.querySelector('[data-cm-action="replace"]');
        gotoBtn = toolbarEl.querySelector('[data-cm-action="goto"]');
        wrapBtn = toolbarEl.querySelector('[data-cm-action="wrap"]');
        cursorEl = toolbarEl.querySelector(".cm-toolbar-cursor");
    }

    const userOnStateChange = typeof options.onStateChange === "function" ? options.onStateChange : null;

    hostEl.innerHTML = "";
    const editor = createCodeEditor(hostEl, {
        ...options,
        dark: isDarkTheme(),
        onStateChange: (snap) => {
            applyToolbarState(snap);
            if (userOnStateChange) {
                userOnStateChange(snap);
            }
        }
    });
    activeEditors.add(editor);

    undoBtn?.addEventListener("click", () => editor.undo());
    redoBtn?.addEventListener("click", () => editor.redo());
    findBtn?.addEventListener("click", () => editor.openFind());
    replaceBtn?.addEventListener("click", () => editor.openReplace());
    gotoBtn?.addEventListener("click", () => editor.openGotoLine());
    wrapBtn?.addEventListener("click", () => editor.toggleWordWrap());

    applyToolbarState();

    const origDestroy = editor.destroy.bind(editor);
    return {
        ...editor,
        syncToolbar() {
            applyToolbarState({
                canUndo: editor.canUndo(),
                canRedo: editor.canRedo(),
                readOnly: editor.isReadOnly(),
                wordWrap: editor.getWordWrap(),
                cursor: editor.getCursor()
            });
        },
        destroy() {
            activeEditors.delete(editor);
            origDestroy();
        }
    };
}
