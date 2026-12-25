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

    let onOpenWorkbench = typeof options.onOpenWorkbench === "function" ? options.onOpenWorkbench : null;
    const workbenchLabel = typeof options.workbenchLabel === "string" && options.workbenchLabel.trim()
        ? options.workbenchLabel.trim()
        : "</> Workbench";
    const workbenchTitle = typeof options.workbenchTitle === "string" && options.workbenchTitle.trim()
        ? options.workbenchTitle.trim()
        : "Open in Code Workbench";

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
    /** @type {HTMLButtonElement|null} */
    let workbenchBtn = null;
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
        if (workbenchBtn) {
            workbenchBtn.classList.toggle("hidden", !onOpenWorkbench);
        }
        if (cursorEl) {
            const c = latestState.cursor || { line: 1, col: 1, selectionLength: 0 };
            const base = `Ln ${c.line}, Col ${c.col}`;
            cursorEl.textContent = c.selectionLength > 0 ? `${base} · ${c.selectionLength} sel` : base;
        }
    };

    if (toolbarEl) {
        toolbarEl.classList.add("cm-toolbar");
        const safeWbLabel = workbenchLabel
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;");
        const safeWbTitle = workbenchTitle
            .replace(/&/g, "&amp;")
            .replace(/"/g, "&quot;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;");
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
            <div class="cm-toolbar-right">
                <span class="cm-toolbar-cursor" role="status" aria-live="polite">Ln 1, Col 1</span>
                <button type="button" class="btn-mini cm-toolbar-wb-btn${onOpenWorkbench ? "" : " hidden"}" data-cm-action="workbench" title="${safeWbTitle}">${safeWbLabel}</button>
            </div>
        `;
        undoBtn = toolbarEl.querySelector('[data-cm-action="undo"]');
        redoBtn = toolbarEl.querySelector('[data-cm-action="redo"]');
        findBtn = toolbarEl.querySelector('[data-cm-action="find"]');
        replaceBtn = toolbarEl.querySelector('[data-cm-action="replace"]');
        gotoBtn = toolbarEl.querySelector('[data-cm-action="goto"]');
        wrapBtn = toolbarEl.querySelector('[data-cm-action="wrap"]');
        workbenchBtn = toolbarEl.querySelector('[data-cm-action="workbench"]');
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

    const origDestroy = editor.destroy.bind(editor);
    const handle = {
        ...editor,
        setOnOpenWorkbench(fn) {
            onOpenWorkbench = typeof fn === "function" ? fn : null;
            applyToolbarState();
        },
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

    undoBtn?.addEventListener("click", () => editor.undo());
    redoBtn?.addEventListener("click", () => editor.redo());
    findBtn?.addEventListener("click", () => editor.openFind());
    replaceBtn?.addEventListener("click", () => editor.openReplace());
    gotoBtn?.addEventListener("click", () => editor.openGotoLine());
    wrapBtn?.addEventListener("click", () => editor.toggleWordWrap());
    workbenchBtn?.addEventListener("click", () => {
        if (onOpenWorkbench) {
            onOpenWorkbench(handle);
        }
    });

    applyToolbarState();

    return handle;
}

/**
 * Replaces a `<textarea>` in place with an inline CodeMirror 6 editor frame, shared toolbar,
 * and optional `</> Workbench` pop-out button while preserving the textarea's `id` on the
 * CodeMirror content element.
 *
 * @param {HTMLTextAreaElement|null} textareaEl
 * @param {Record<string, any>} [options]
 */
export function upgradeTextareaToCodeEditor(textareaEl, options = {}) {
    if (!textareaEl || !textareaEl.parentNode) return null;
    const originalId = textareaEl.id || "";
    const initialValue = textareaEl.value || "";
    const initialReadOnly = options.readOnly !== undefined ? Boolean(options.readOnly) : Boolean(textareaEl.readOnly);
    const placeholder = options.placeholder !== undefined ? options.placeholder : (textareaEl.placeholder || "");
    const ariaLabel = options.ariaLabel !== undefined ? options.ariaLabel : (textareaEl.getAttribute("aria-label") || "");
    const initiallyHidden = textareaEl.classList.contains("hidden");

    const frameEl = document.createElement("div");
    frameEl.className = "cm-inline-frame";
    if (options.compact) frameEl.classList.add("is-compact");
    if (options.tall) frameEl.classList.add("is-tall");
    if (options.fill) frameEl.classList.add("is-fill");
    if (initiallyHidden) frameEl.classList.add("hidden");

    const toolbarEl = document.createElement("div");
    toolbarEl.className = "cm-toolbar";

    const hostEl = document.createElement("div");
    hostEl.className = "cm-inline-host";

    frameEl.append(toolbarEl, hostEl);
    textareaEl.replaceWith(frameEl);

    const handle = createToolbarCodeEditor(hostEl, toolbarEl, {
        ...options,
        value: initialValue,
        readOnly: initialReadOnly,
        contentId: originalId || undefined,
        ariaLabel: ariaLabel || undefined,
        placeholder: placeholder || undefined
    });

    return {
        ...handle,
        frameEl,
        hostEl,
        toolbarEl,
        setVisible(visible) {
            frameEl.classList.toggle("hidden", !visible);
        },
        isVisible() {
            return !frameEl.classList.contains("hidden");
        }
    };
}
