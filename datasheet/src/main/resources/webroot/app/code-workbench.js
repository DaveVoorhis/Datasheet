import { els, openWorkspacePanel, closeWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { apiJson } from "./api.js";
import { copyText, escapeHtml, formatApiErrorMessage, showBanner, confirmDestructiveAction } from "./utils.js";
import { loadSiteInfo } from "./sidebar.js";
import { actions as appActions } from "./actions.js";
import { createToolbarCodeEditor, langFromPath } from "./cm-toolbar.js";
import {
    configureCodeDebugger,
    onBreakpointGutterContextMenu,
    onBreakpointGutterToggle,
    onHoverEvaluateExpression,
    openDebugPanel,
    openProblemsTabInDrawer,
    syncDebugFloatingBar,
    syncEditorDebugDecorations,
    syncRunnerAvailability
} from "./code-debugger.js";

/** @type {any} */
let cmInstance = null;

const wbState = {
    workspace: null,
    files: [],
    gitReposFiles: {}, // repoName -> Array<{ path, content? }>
    gitStatus: null,
    gitDiagnostics: [], // diagnostics parsed from buildError on Git commit
    mode: "workspace", // "workspace" | "git" | "buffer"
    gitTarget: null, // { repo, path, commitMessage, repinHooks, hookId, pluginName, onCommitted }
    bufferTarget: null, // { title, language, readOnly, saveLabel, returnPanelEl, onSave, onClose, onRunSql }
    leftTab: "components", // "components" | "files" | "search"
    searchQuery: "",
    searchCase: false,
    searchRegex: false,
    searchLang: "all",
    searchResult: null,
    searchError: null,
    searchSeq: 0,
    searchTimer: null,
    currentPath: null,
    currentSha256: null,
    currentEtag: null,
    originalContent: "",
    currentLang: "",
    currentReadOnly: false,
    dirty: false,
    externalConflict: null, // { diskSha256, diskContent, reason }
    knownCodeDir: null,
    knownCustomCodeDir: null,
    suppressChange: false,
    pendingStreamTimer: null,
    lastScaffoldDefaults: null,
    wired: false
};

function langBadgeLabel(lang) {
    const l = String(lang || "").toLowerCase();
    if (l === "java") return "Java";
    if (l === "python" || l === "py") return "Python";
    if (l === "js" || l === "javascript") return "JS";
    if (l === "ts") return "TS";
    if (l === "json") return "JSON";
    if (l === "xml") return "XML";
    if (l === "markdown") return "MD";
    if (l === "sql") return "SQL";
    return "Text";
}

function encodeFilePath(relPath) {
    return String(relPath || "")
        .replace(/^\/+/, "")
        .split("/")
        .map(seg => encodeURIComponent(seg))
        .join("/");
}

function mergeWorkspaceSummary(next) {
    if (!next || typeof next !== "object") return;
    if (next.codeDir) wbState.knownCodeDir = next.codeDir;
    if (Object.prototype.hasOwnProperty.call(next, "customCodeDir")) {
        wbState.knownCustomCodeDir = next.customCodeDir;
    }
    const merged = { ...next };
    if (!merged.codeDir && wbState.knownCodeDir) {
        merged.codeDir = wbState.knownCodeDir;
    }
    if (!Object.prototype.hasOwnProperty.call(merged, "customCodeDir") && wbState.knownCustomCodeDir) {
        merged.customCodeDir = wbState.knownCustomCodeDir;
    }
    wbState.workspace = merged;
    state.codeWorkspace = merged;
    if (state.siteInfo) {
        state.siteInfo.codeWorkspace = merged;
    }
}

export function isCodeWorkbenchOpen() {
    return Boolean(els.codeWorkbenchPanel && !els.codeWorkbenchPanel.classList.contains("hidden"));
}

async function ensureEditorMounted(initialValue, lang, readOnly) {
    const host = els.codeWbEditorHost;
    if (!host) return;
    if (cmInstance) {
        setEditorValue(initialValue, { lang, readOnly, preserveHistory: false });
        return;
    }
    cmInstance = createToolbarCodeEditor(host, els.codeWbEditorToolbar, {
        value: initialValue || "",
        language: lang || "plain",
        readOnly: Boolean(readOnly),
        debugGutter: true,
        onBreakpointToggle: (line, ev) => onBreakpointGutterToggle(line, ev),
        onBreakpointContextMenu: (line, ev) => onBreakpointGutterContextMenu(line, ev),
        onHoverEvaluate: (expr, line) => onHoverEvaluateExpression(expr, line),
        onChange: (nextVal) => handleEditorContentChanged(nextVal),
        onSave: () => {
            void saveActiveTarget();
        }
    });
}

function getActiveTargetLabel() {
    if (wbState.mode === "git" && wbState.gitTarget) {
        return `git:${wbState.gitTarget.repo} :: ${wbState.gitTarget.path}`;
    }
    if (wbState.mode === "buffer" && wbState.bufferTarget) {
        return wbState.bufferTarget.title || "Editor";
    }
    return wbState.currentPath || "";
}

function hasActiveTarget() {
    if (wbState.mode === "git") return Boolean(wbState.gitTarget);
    if (wbState.mode === "buffer") return Boolean(wbState.bufferTarget);
    return Boolean(wbState.currentPath);
}

function confirmDiscardIfDirty() {
    if (!wbState.dirty) return true;
    const label = getActiveTargetLabel() || "current file";
    return window.confirm(`Discard unsaved changes in '${label}'?`);
}

function restoreReturnPanel(returnPanelEl) {
    if (!returnPanelEl) return;
    openWorkspacePanel(returnPanelEl);
}

function getCombinedDiagnostics() {
    return [
        ...(wbState.workspace?.diagnostics || []),
        ...(wbState.gitDiagnostics || [])
    ];
}

function getEditorValue() {
    if (cmInstance) return cmInstance.getValue();
    return wbState.originalContent || "";
}

function setEditorValue(text, { lang, readOnly, preserveHistory = false } = {}) {
    wbState.suppressChange = true;
    try {
        if (cmInstance) {
            if (lang !== undefined) cmInstance.setLanguage(lang);
            if (readOnly !== undefined) cmInstance.setReadOnly(Boolean(readOnly));
            cmInstance.setValue(text ?? "", { preserveHistory });
            if (!preserveHistory && cmInstance.view?.scrollDOM) {
                cmInstance.view.scrollDOM.scrollTop = 0;
                cmInstance.view.scrollDOM.scrollLeft = 0;
            }
        }
    } finally {
        wbState.suppressChange = false;
    }
}

function applyDiagnosticsToEditor() {
    const allDiags = getCombinedDiagnostics();
    let fileDiags = [];
    if (wbState.mode === "workspace" && wbState.currentPath) {
        fileDiags = allDiags.filter(d => d && d.file === wbState.currentPath);
    } else if (wbState.mode === "git" && wbState.gitTarget) {
        const key = `git:${wbState.gitTarget.repo} :: ${wbState.gitTarget.path}`;
        fileDiags = allDiags.filter(d => d && (d.file === key || d.file === wbState.gitTarget.path));
    }
    if (cmInstance && typeof cmInstance.setDiagnostics === "function") {
        cmInstance.setDiagnostics(fileDiags);
    }
}

function handleEditorContentChanged(nextVal) {
    if (wbState.suppressChange || !hasActiveTarget()) return;
    const nextDirty = nextVal !== wbState.originalContent;
    if (nextDirty !== wbState.dirty) {
        wbState.dirty = nextDirty;
        updateFileHeaderUi();
    }
}

function canRunSqlInActiveTarget() {
    if (wbState.mode === "buffer" && typeof wbState.bufferTarget?.onRunSql === "function") {
        return true;
    }
    return String(wbState.currentLang || "").toLowerCase() === "sql"
        && (state.siteInfo?.datasources || []).length > 0;
}

function updateFileHeaderUi() {
    const active = hasActiveTarget();
    const label = wbState.mode === "workspace"
        ? (wbState.currentPath || "Select a file or component")
        : getActiveTargetLabel();
    if (els.codeWbFilePath) {
        els.codeWbFilePath.textContent = label;
    }
    if (els.codeWbFileLang) {
        els.codeWbFileLang.textContent = active ? langBadgeLabel(wbState.currentLang) : "";
        els.codeWbFileLang.classList.toggle("hidden", !active);
    }
    if (els.codeWbDirtyDot) {
        els.codeWbDirtyDot.classList.toggle("hidden", !wbState.dirty);
    }
    if (els.codeWbFileCommitMsg) {
        const showCommit = wbState.mode === "git" && Boolean(wbState.gitTarget) && !wbState.currentReadOnly;
        els.codeWbFileCommitMsg.classList.toggle("hidden", !showCommit);
    }
    if (els.codeWbRunSqlBtn) {
        els.codeWbRunSqlBtn.classList.toggle("hidden", !canRunSqlInActiveTarget());
    }
    if (els.codeWbSaveBtn) {
        if (wbState.mode === "buffer") {
            const hideSave = wbState.currentReadOnly || !wbState.bufferTarget?.onSave;
            els.codeWbSaveBtn.classList.toggle("hidden", hideSave);
            els.codeWbSaveBtn.disabled = hideSave;
            const baseLabel = wbState.bufferTarget?.saveLabel || "Apply";
            els.codeWbSaveBtn.textContent = wbState.dirty ? `${baseLabel} *` : baseLabel;
        } else if (wbState.mode === "git") {
            els.codeWbSaveBtn.classList.toggle("hidden", wbState.currentReadOnly);
            els.codeWbSaveBtn.disabled = !wbState.gitTarget || wbState.currentReadOnly;
            const isEndpoints = String(wbState.gitTarget?.path || "").toLowerCase().endsWith("endpoints.json");
            const baseLabel = (wbState.gitTarget?.repinHooks || isEndpoints) ? "Commit & Reload" : "Commit to Git";
            els.codeWbSaveBtn.textContent = wbState.dirty ? `${baseLabel} *` : baseLabel;
        } else {
            els.codeWbSaveBtn.classList.remove("hidden");
            els.codeWbSaveBtn.disabled = !wbState.currentPath || wbState.currentReadOnly;
            els.codeWbSaveBtn.textContent = wbState.dirty ? "Save & Reload *" : "Save & Reload";
        }
    }
    if (els.codeWbDeleteBtn) {
        const showDelete = wbState.mode === "workspace";
        els.codeWbDeleteBtn.classList.toggle("hidden", !showDelete);
        els.codeWbDeleteBtn.disabled = !showDelete || !wbState.currentPath || wbState.currentReadOnly;
    }
}

function renderConflictBanner() {
    if (!els.codeWbConflictBanner) return;
    if (!wbState.externalConflict) {
        els.codeWbConflictBanner.classList.add("hidden");
        return;
    }
    const msgEl = els.codeWbConflictBanner.querySelector(".code-wb-conflict-msg");
    if (msgEl) {
        msgEl.textContent = wbState.externalConflict.reason || "This file was modified on disk while you have unsaved edits.";
    }
    els.codeWbConflictBanner.classList.remove("hidden");
}

function renderTopBarMeta() {
    const ws = wbState.workspace;
    if (els.codeWbPath) {
        const dir = ws?.codeDir || "";
        els.codeWbPath.textContent = dir || "(admin only)";
        els.codeWbPath.title = dir || "Code workspace path is only visible to admins";
    }
    if (els.codeWbCopyPathBtn) {
        els.codeWbCopyPathBtn.disabled = !ws?.codeDir;
    }
    if (els.codeWbIdeSelect) {
        const detected = Array.isArray(ws?.detectedIdes) ? ws.detectedIdes : [];
        const prev = els.codeWbIdeSelect.value;
        const available = detected.filter(i => i.available && i.id !== "reveal");
        const opts = available.length > 0
            ? available
            : [
                { id: "intellij", label: "IntelliJ IDEA" },
                { id: "vscode", label: "VS Code" },
                { id: "eclipse", label: "Eclipse" }
            ];
        els.codeWbIdeSelect.innerHTML = "";
        for (const item of opts) {
            const opt = document.createElement("option");
            opt.value = item.id;
            opt.textContent = item.label || item.id;
            els.codeWbIdeSelect.appendChild(opt);
        }
        if (prev && Array.from(els.codeWbIdeSelect.options).some(o => o.value === prev)) {
            els.codeWbIdeSelect.value = prev;
        }
    }
    renderGitBadge();
}

function renderGitBadge() {
    const count = Number(wbState.gitStatus?.changedCount || 0);
    if (els.codeWbGitBadge) {
        els.codeWbGitBadge.textContent = count > 0 ? String(count) : "";
        els.codeWbGitBadge.classList.toggle("hidden", count <= 0);
    }
    if (els.codeWbGitSummary) {
        const gs = wbState.gitStatus;
        if (!gs) {
            els.codeWbGitSummary.textContent = "Loading Git status…";
        } else if (gs.error) {
            els.codeWbGitSummary.textContent = `Git error: ${gs.error}`;
        } else {
            const head = gs.headCommitHash ? gs.headCommitHash.slice(0, 8) : "unborn";
            const parts = [];
            if ((gs.modified || []).length) parts.push(`${gs.modified.length} modified`);
            if ((gs.untracked || []).length) parts.push(`${gs.untracked.length} new`);
            if ((gs.added || []).length) parts.push(`${gs.added.length} staged`);
            if ((gs.removed || []).length) parts.push(`${gs.removed.length} removed`);
            els.codeWbGitSummary.textContent = parts.length > 0
                ? `HEAD ${head} · ${parts.join(", ")}`
                : `HEAD ${head} · Clean working tree`;
        }
    }
}

function renderSidebarStatusPill(ws) {
    if (!els.codeStatusPill) return;
    if (!ws) {
        els.codeStatusPill.textContent = "—";
        els.codeStatusPill.className = "code-status-pill is-idle";
        return;
    }
    const errCount = Number(ws.errorCount || 0);
    if (errCount > 0 || ws.status === "ERROR") {
        els.codeStatusPill.textContent = `${errCount || 1} error${errCount === 1 ? "" : "s"}`;
        els.codeStatusPill.className = "code-status-pill is-error";
        els.codeStatusPill.title = "Code workspace has build or syntax errors — click Edit to inspect";
    } else {
        const compCount = Number(ws.componentCount ?? (ws.components || []).length);
        els.codeStatusPill.textContent = compCount > 0 ? "OK" : "Idle";
        els.codeStatusPill.className = compCount > 0 ? "code-status-pill is-ok" : "code-status-pill is-idle";
        els.codeStatusPill.title = `${compCount} live component(s) in code/`;
    }
}

function renderLanguagePills() {
    if (!els.codeWbLangPills) return;
    const projects = wbState.workspace?.projects || [];
    const byLang = new Map(projects.map(p => [String(p.language || "").toLowerCase(), p]));
    els.codeWbLangPills.innerHTML = "";
    for (const [key, label] of [["java", "Java"], ["python", "Python"], ["js", "JS"]]) {
        const proj = byLang.get(key);
        const st = String(proj?.status || "IDLE").toUpperCase();
        const errCount = (proj?.diagnostics || []).filter(d => d.severity === "error").length;
        const pill = document.createElement("span");
        const cls = errCount > 0 || st === "ERROR" ? "is-error" : (st === "OK" ? "is-ok" : "is-idle");
        pill.className = `code-lang-pill ${cls}`;
        pill.setAttribute("role", "status");
        const statusText = errCount > 0 ? `${errCount} err` : (st === "OK" ? "OK" : (st === "ERROR" ? "ERR" : "Idle"));
        pill.innerHTML = `<span class="code-lang-name">${escapeHtml(label)}</span> <span class="code-lang-status">${escapeHtml(statusText)}</span>`;
        if (errCount > 0 || st === "ERROR") {
            pill.title = `${label}: ${errCount || 1} error${errCount === 1 ? "" : "s"}`;
        } else if (st === "OK") {
            pill.title = proj?.lastBuiltAt ? `${label}: built cleanly at ${proj.lastBuiltAt}` : `${label}: built cleanly`;
        } else {
            pill.title = `${label}: no source files in code/${key} yet`;
        }
        els.codeWbLangPills.appendChild(pill);
    }
}

function renderSearchControls() {
    if (els.codeWbSearchBox) {
        els.codeWbSearchBox.classList.toggle("hidden", wbState.leftTab !== "search");
    }
    if (els.codeWbSearchCase) {
        els.codeWbSearchCase.classList.toggle("active", wbState.searchCase);
        els.codeWbSearchCase.setAttribute("aria-pressed", wbState.searchCase ? "true" : "false");
    }
    if (els.codeWbSearchRegex) {
        els.codeWbSearchRegex.classList.toggle("active", wbState.searchRegex);
        els.codeWbSearchRegex.setAttribute("aria-pressed", wbState.searchRegex ? "true" : "false");
    }
    if (els.codeWbSearchLang && els.codeWbSearchLang.value !== wbState.searchLang) {
        els.codeWbSearchLang.value = wbState.searchLang;
    }
    if (els.codeWbSearchSummary) {
        if (wbState.searchError) {
            els.codeWbSearchSummary.textContent = wbState.searchError;
            els.codeWbSearchSummary.classList.add("is-error");
        } else if (!wbState.searchQuery) {
            els.codeWbSearchSummary.textContent = "Type to search across code/";
            els.codeWbSearchSummary.classList.remove("is-error");
        } else if (!wbState.searchResult) {
            els.codeWbSearchSummary.textContent = "Searching…";
            els.codeWbSearchSummary.classList.remove("is-error");
        } else {
            const total = Number(wbState.searchResult.totalMatches || 0);
            const files = Number(wbState.searchResult.fileCount || 0);
            const trunc = wbState.searchResult.truncated ? " (truncated)" : "";
            els.codeWbSearchSummary.textContent = total === 0
                ? "No matches"
                : `${total} match${total === 1 ? "" : "es"} in ${files} file${files === 1 ? "" : "s"}${trunc}`;
            els.codeWbSearchSummary.classList.remove("is-error");
        }
    }
}

function renderSearchResults() {
    renderSearchControls();
    if (!els.codeWbList) return;
    if (wbState.searchError) {
        els.codeWbList.innerHTML = `<div class="nav-empty">${escapeHtml(wbState.searchError)}</div>`;
        return;
    }
    if (!wbState.searchQuery) {
        els.codeWbList.innerHTML = `<div class="nav-empty">Search across java/, python/, and js/ files. Use Open in IDE for multi-file refactoring.</div>`;
        return;
    }
    const matches = Array.isArray(wbState.searchResult?.matches) ? wbState.searchResult.matches : [];
    if (matches.length === 0) {
        els.codeWbList.innerHTML = `<div class="nav-empty">${wbState.searchResult ? "No matches found." : "Searching…"}</div>`;
        return;
    }

    const byFile = new Map();
    for (const hit of matches) {
        const key = hit.path || "";
        if (!byFile.has(key)) byFile.set(key, []);
        byFile.get(key).push(hit);
    }

    for (const [filePath, hits] of byFile.entries()) {
        const header = document.createElement("div");
        header.className = "code-wb-search-file-header";
        header.title = filePath;
        const nameSpan = document.createElement("span");
        nameSpan.className = "code-wb-search-file-name";
        nameSpan.textContent = filePath;
        const countSpan = document.createElement("span");
        countSpan.className = "code-wb-search-file-count";
        countSpan.textContent = String(hits.length);
        header.appendChild(nameSpan);
        header.appendChild(countSpan);
        els.codeWbList.appendChild(header);

        for (const hit of hits) {
            const btn = document.createElement("button");
            btn.type = "button";
            btn.className = "code-wb-search-hit";
            btn.dataset.path = filePath;
            btn.dataset.line = String(hit.line || 1);
            btn.title = `${filePath}:${hit.line || 1}:${hit.column || 1}`;

            const lineSpan = document.createElement("span");
            lineSpan.className = "code-wb-search-line";
            lineSpan.textContent = `:${hit.line || 1}`;
            btn.appendChild(lineSpan);

            const prevSpan = document.createElement("span");
            prevSpan.className = "code-wb-search-preview";
            const preview = typeof hit.preview === "string" ? hit.preview : "";
            const mStart = Math.max(0, Math.min(preview.length, Number(hit.previewMatchStart) || 0));
            const mEnd = Math.max(mStart, Math.min(preview.length, Number(hit.previewMatchEnd) || mStart));
            if (mEnd > mStart) {
                if (mStart > 0) prevSpan.appendChild(document.createTextNode(preview.slice(0, mStart)));
                const mark = document.createElement("mark");
                mark.textContent = preview.slice(mStart, mEnd);
                prevSpan.appendChild(mark);
                if (mEnd < preview.length) prevSpan.appendChild(document.createTextNode(preview.slice(mEnd)));
            } else {
                prevSpan.textContent = preview;
            }
            btn.appendChild(prevSpan);

            btn.addEventListener("click", () => {
                void openFileInWorkbench(filePath, { line: hit.line || 1, column: hit.column || 1 });
            });
            els.codeWbList.appendChild(btn);
        }
    }
}

function scheduleWorkspaceSearch({ immediate = false } = {}) {
    if (wbState.searchTimer !== null) {
        window.clearTimeout(wbState.searchTimer);
        wbState.searchTimer = null;
    }
    const q = wbState.searchQuery;
    if (!q) {
        wbState.searchSeq += 1;
        wbState.searchResult = null;
        wbState.searchError = null;
        if (wbState.leftTab === "search") {
            renderLeftList();
        }
        return;
    }
    if (immediate) {
        void runWorkspaceSearchNow();
    } else {
        wbState.searchTimer = window.setTimeout(() => {
            wbState.searchTimer = null;
            void runWorkspaceSearchNow();
        }, 160);
    }
}

async function runWorkspaceSearchNow() {
    const q = wbState.searchQuery;
    if (!q) return;
    const seq = ++wbState.searchSeq;
    wbState.searchError = null;
    if (wbState.leftTab === "search") {
        renderSearchControls();
    }
    const params = new URLSearchParams({
        q,
        caseSensitive: String(Boolean(wbState.searchCase)),
        regex: String(Boolean(wbState.searchRegex)),
        lang: wbState.searchLang || "all",
        limit: "200"
    });
    const res = await apiJson(`/api/v1/code/search?${params.toString()}`, {
        actionLabel: "Search code workspace files",
        isMutation: false,
        skipDisconnectModal: true
    });
    if (seq !== wbState.searchSeq) return;
    if (!res.ok) {
        wbState.searchResult = null;
        wbState.searchError = formatApiErrorMessage(res.data, res.status);
    } else {
        wbState.searchResult = res.data || null;
        wbState.searchError = null;
    }
    if (wbState.leftTab === "search") {
        renderLeftList();
    }
}

function renderLeftList() {
    if (!els.codeWbList) return;
    if (els.codeWbTabComponents) els.codeWbTabComponents.classList.toggle("active", wbState.leftTab === "components");
    if (els.codeWbTabFiles) els.codeWbTabFiles.classList.toggle("active", wbState.leftTab === "files");
    if (els.codeWbTabSearch) els.codeWbTabSearch.classList.toggle("active", wbState.leftTab === "search");
    if (els.codeWbSearchBox) els.codeWbSearchBox.classList.toggle("hidden", wbState.leftTab !== "search");

    els.codeWbList.innerHTML = "";
    if (wbState.leftTab === "search") {
        renderSearchResults();
        return;
    }
    if (wbState.leftTab === "components") {
        const comps = wbState.workspace?.components || [];
        if (comps.length === 0) {
            els.codeWbList.innerHTML = `<div class="nav-empty">No live components yet. Click + New Code to scaffold one.</div>`;
            return;
        }
        const order = ["FORM", "REPORT", "HOOK", "ENDPOINT", "DATASOURCE", "TYPE", "LOOKUP"];
        const groupLabel = {
            FORM: "Form Plugins",
            REPORT: "Report Plugins",
            HOOK: "Hook Plugins",
            ENDPOINT: "Endpoint Plugins",
            DATASOURCE: "Datasource Plugins",
            TYPE: "Type Plugins",
            LOOKUP: "Lookup Plugins",
            OTHER: "Other Plugins"
        };
        const grouped = new Map();
        for (const c of comps) {
            const k = order.includes(String(c.kind || "").toUpperCase()) ? String(c.kind).toUpperCase() : "OTHER";
            if (!grouped.has(k)) grouped.set(k, []);
            grouped.get(k).push(c);
        }
        const appendCompItem = (c) => {
            const btn = document.createElement("button");
            btn.type = "button";
            const hasPath = Boolean(c.relativePath);
            btn.className = `code-wb-item${wbState.currentPath === c.relativePath ? " active" : ""}${hasPath ? "" : " is-disabled"}`;
            btn.dataset.path = c.relativePath || "";
            const langTag = c.language === "python" ? "PY" : (c.language === "js" ? "JS" : "JAVA");
            btn.innerHTML = `<span class="code-wb-item-name">${escapeHtml(c.pluginName || c.relativePath)}</span><span class="col-type">${escapeHtml(langTag)}</span>`;
            if (!hasPath) {
                btn.disabled = true;
                btn.title = `${c.pluginName || "Component"} — No editable source file in code/`;
            } else {
                btn.title = `${c.group ? `[${c.group}] ` : ""}${c.relativePath}${c.description ? ` — ${c.description}` : ""}`;
                btn.addEventListener("click", () => {
                    void openFileInWorkbench(c.relativePath);
                });
            }
            els.codeWbList.appendChild(btn);
        };
        for (const k of [...order, "OTHER"]) {
            const items = grouped.get(k);
            if (!items || items.length === 0) continue;
            const header = document.createElement("div");
            header.className = "code-wb-group-title";
            header.textContent = groupLabel[k] || k;
            els.codeWbList.appendChild(header);
            if (k === "FORM" || k === "REPORT") {
                const subBuckets = new Map();
                const ungrouped = [];
                for (const c of items) {
                    const g = String(c.group || "").trim();
                    if (!g) ungrouped.push(c);
                    else {
                        if (!subBuckets.has(g)) subBuckets.set(g, []);
                        subBuckets.get(g).push(c);
                    }
                }
                const sortedGroupNames = Array.from(subBuckets.keys()).sort((a, b) => a.localeCompare(b));
                for (const gName of sortedGroupNames) {
                    const subHdr = document.createElement("div");
                    subHdr.className = "code-wb-subgroup-title";
                    subHdr.textContent = gName;
                    els.codeWbList.appendChild(subHdr);
                    for (const c of subBuckets.get(gName)) appendCompItem(c);
                }
                for (const c of ungrouped) appendCompItem(c);
            } else {
                for (const c of items) appendCompItem(c);
            }
        }
        return;
    }

    // Files tab — strictly the canonical code/ repository
    const files = wbState.files || [];
    if (files.length === 0) {
        els.codeWbList.innerHTML = `<div class="nav-empty">No files found in workspace.</div>`;
        return;
    }
    const diagCounts = new Map();
    for (const d of getCombinedDiagnostics()) {
        if (d?.file && d.severity === "error") {
            diagCounts.set(d.file, (diagCounts.get(d.file) || 0) + 1);
        }
    }
    const wsHeader = document.createElement("div");
    wsHeader.className = "code-wb-file-group-title";
    wsHeader.textContent = "code/ (Live Workspace)";
    els.codeWbList.appendChild(wsHeader);
    const sorted = [...files].sort((a, b) => String(a.path || "").localeCompare(String(b.path || "")));
    for (const f of sorted) {
        const p = f.path || "";
        const errN = diagCounts.get(p) || 0;
        const isActive = wbState.mode === "workspace" && wbState.currentPath === p;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = `code-wb-item code-wb-file-item${isActive ? " active" : ""}${errN > 0 ? " has-error" : ""}`;
        btn.dataset.path = p;
        btn.innerHTML = `<span class="code-wb-item-name">${escapeHtml(p)}</span>${errN > 0 ? `<span class="code-wb-err-badge">${errN}</span>` : ""}`;
        btn.title = p;
        btn.addEventListener("click", () => void openFileInWorkbench(p));
        els.codeWbList.appendChild(btn);
    }
}

function renderProblemsDrawer() {
    if (!els.codeWbProblemsDrawer || !els.codeWbProblemsList || !els.codeWbProblemsCount) return;
    const diags = getCombinedDiagnostics();
    els.codeWbProblemsCount.textContent = String(diags.length);
    els.codeWbProblemsCount.classList.toggle("is-error", diags.some(d => d.severity === "error"));

    els.codeWbProblemsList.innerHTML = "";
    if (diags.length === 0) {
        els.codeWbProblemsList.innerHTML = `<div class="code-wb-problem-empty">No build or syntax problems.</div>`;
        return;
    }
    for (const d of diags) {
        const row = document.createElement("button");
        row.type = "button";
        const sev = String(d.severity || "error").toLowerCase();
        row.className = `code-wb-problem-row sev-${sev}`;
        const loc = d.file ? `${d.file}${d.line > 0 ? `:${d.line}${d.column > 0 ? `:${d.column}` : ""}` : ""}` : (d.project || "workspace");
        row.innerHTML = `<span class="code-wb-problem-sev">${escapeHtml(sev.toUpperCase())}</span><span class="code-wb-problem-loc">${escapeHtml(loc)}</span><span class="code-wb-problem-msg">${escapeHtml(d.message || "")}</span>`;
        row.addEventListener("click", () => {
            if (d.gitRepo && d.gitPath) {
                void openGitFileInWorkbench(d.gitRepo, d.gitPath, { line: d.line || 1, column: d.column || 1, repinHooks: true, tab: "files" });
            } else if (d.file) {
                void openFileInWorkbench(d.file, { line: d.line || 1, column: d.column || 1 });
            }
        });
        els.codeWbProblemsList.appendChild(row);
    }
}

function renderAllWorkbenchUi() {
    renderTopBarMeta();
    renderLanguagePills();
    renderLeftList();
    renderProblemsDrawer();
    updateFileHeaderUi();
    renderConflictBanner();
    renderSidebarStatusPill(wbState.workspace);
}

async function refreshGitReposFiles() {
    const repos = (Array.isArray(state.siteInfo?.gitRepos) ? state.siteInfo.gitRepos : [])
        .filter(r => String(r).toLowerCase() !== "code");
    if (repos.length === 0) {
        wbState.gitReposFiles = {};
        return;
    }
    const next = {};
    await Promise.all(repos.map(async (repo) => {
        try {
            const res = await apiJson(`/api/v1/logic/repos/${encodeURIComponent(repo)}/files`, {
                actionLabel: `Load files in git:${repo}`,
                isMutation: false,
                skipDisconnectModal: true
            });
            if (res.ok) {
                next[repo] = Array.isArray(res.data?.rows) ? res.data.rows : (Array.isArray(res.data) ? res.data : []);
            }
        } catch {
            // ignore individual repo fetch errors
        }
    }));
    wbState.gitReposFiles = next;
}

export async function refreshCodeWorkspaceState({ includeFiles = true, includeGit = false } = {}) {
    if (includeFiles) {
        const [filesRes] = await Promise.all([
            apiJson("/api/v1/code/files", {
                actionLabel: "Load code workspace files",
                isMutation: false,
                skipDisconnectModal: true
            }),
            refreshGitReposFiles()
        ]);
        if (filesRes.ok && filesRes.data) {
            wbState.files = Array.isArray(filesRes.data.files) ? filesRes.data.files : [];
            if (filesRes.data.workspace) mergeWorkspaceSummary(filesRes.data.workspace);
        }
    } else {
        const res = await apiJson("/api/v1/code/workspace", {
            actionLabel: "Load code workspace status",
            isMutation: false,
            skipDisconnectModal: true
        });
        if (res.ok && res.data) {
            mergeWorkspaceSummary(res.data);
        }
    }
    if (includeGit) {
        await refreshGitStatus();
    }
    renderAllWorkbenchUi();
    applyDiagnosticsToEditor();
}

export async function refreshGitStatus() {
    const res = await apiJson("/api/v1/code/git/status", {
        actionLabel: "Load code workspace git status",
        isMutation: false,
        skipDisconnectModal: true
    });
    if (res.ok && res.data) {
        wbState.gitStatus = res.data;
        renderGitBadge();
    }
}

async function openFileInWorkbench(relPath, { line = null, column = null, searchToken = null, force = false } = {}) {
    if (!relPath) return false;
    const isSame = wbState.mode === "workspace" && wbState.currentPath === relPath;
    if (!force && !isSame && !confirmDiscardIfDirty()) {
        return false;
    }
    const res = await apiJson(`/api/v1/code/files/${encodeFilePath(relPath)}`, {
        actionLabel: `Open code file ${relPath}`,
        isMutation: false,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return false;
    }
    const data = res.data || {};
    wbState.mode = "workspace";
    wbState.gitTarget = null;
    wbState.bufferTarget = null;
    wbState.currentPath = data.path || relPath;
    wbState.currentSha256 = data.sha256 || null;
    wbState.currentEtag = res.etag || (data.sha256 ? `"${String(data.sha256).toLowerCase()}"` : null);
    wbState.originalContent = typeof data.content === "string" ? data.content : "";
    wbState.currentLang = data.language || langFromPath(wbState.currentPath);
    wbState.currentReadOnly = Boolean(data.readOnly);
    wbState.dirty = false;
    wbState.externalConflict = null;

    await ensureEditorMounted(wbState.originalContent, wbState.currentLang, wbState.currentReadOnly);
    renderLeftList();
    updateFileHeaderUi();
    renderConflictBanner();
    applyDiagnosticsToEditor();
    syncEditorDebugDecorations(cmInstance, wbState.currentPath);
    const matchingComp = (wbState.workspace?.components || []).find(
        c => c.relativePath && String(c.relativePath).toLowerCase() === String(wbState.currentPath || "").toLowerCase()
    ) || null;
    syncRunnerAvailability(wbState.currentPath, matchingComp);

    let targetLine = line;
    let targetCol = column || 1;
    if (!targetLine && searchToken) {
        const lines = wbState.originalContent.split(/\r?\n/);
        const idx = lines.findIndex(l => l.includes(searchToken));
        if (idx >= 0) {
            targetLine = idx + 1;
            targetCol = Math.max(1, lines[idx].indexOf(searchToken) + 1);
        }
    }
    if (targetLine && cmInstance && typeof cmInstance.goToLine === "function") {
        cmInstance.goToLine(targetLine, targetCol);
    }
    return true;
}

async function saveActiveTarget() {
    if (wbState.mode === "git") {
        return await saveCurrentGitFile();
    }
    if (wbState.mode === "buffer") {
        return await saveCurrentBuffer();
    }
    return await saveCurrentCodeFile();
}

function parseGitBuildErrorDiagnostics(repo, filePath, buildError) {
    if (!buildError) return [];
    const text = String(buildError);
    const key = `git:${repo} :: ${filePath}`;
    const lineMatch = text.match(/:(\d+)\)/);
    const lineNum = lineMatch ? Number(lineMatch[1]) : 1;
    return [{
        severity: "error",
        file: key,
        gitRepo: repo,
        gitPath: filePath,
        line: Number.isFinite(lineNum) && lineNum > 0 ? lineNum : 1,
        column: 1,
        message: text
    }];
}

async function saveCurrentGitFile() {
    const target = wbState.gitTarget;
    if (!target || wbState.currentReadOnly) return false;
    const content = getEditorValue();
    const message = (els.codeWbFileCommitMsg?.value || "").trim() || `Update ${target.path} via Code Workbench`;
    const res = await apiJson(`/api/v1/logic/repos/${encodeURIComponent(target.repo)}/files/${encodeFilePath(target.path)}`, {
        method: "PUT",
        body: JSON.stringify({
            content,
            message,
            repinHooks: Boolean(target.repinHooks)
        }),
        actionLabel: `Commit ${target.path} to git:${target.repo}`,
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", `Git commit failed: ${formatApiErrorMessage(res.data, res.status)}`);
        return false;
    }
    wbState.originalContent = content;
    wbState.dirty = false;
    wbState.externalConflict = null;
    const cached = wbState.gitReposFiles[target.repo];
    if (Array.isArray(cached)) {
        const hit = cached.find(r => String(r?.path || "") === String(target.path));
        if (hit) hit.content = content;
        else cached.push({ path: target.path, content });
    }
    const shortHash = String(res.data?.commitHash || "").slice(0, 8);
    const updatedHookIds = Array.isArray(res.data?.updatedHookIds) ? res.data.updatedHookIds : [];
    const buildError = res.data?.buildError || null;
    if (!buildError && state.activeView?.kind === "hook"
            && updatedHookIds.some(id => String(id).toLowerCase() === String(state.activeView.id || "").toLowerCase())) {
        state.activeView.meta = { ...(state.activeView.meta || {}), gitCommitHash: res.data.commitHash };
        if (els.hookDetailGitCommit) {
            els.hookDetailGitCommit.textContent = res.data.commitHash || "HEAD";
        }
    }
    if (buildError) {
        wbState.gitDiagnostics = parseGitBuildErrorDiagnostics(target.repo, target.path, buildError);
        openProblemsTabInDrawer();
        renderAllWorkbenchUi();
        applyDiagnosticsToEditor();
        showBanner("error", `Committed ${target.path} -> ${shortHash}, but build failed (last known-good hook remains active): ${buildError}`);
    } else {
        wbState.gitDiagnostics = wbState.gitDiagnostics.filter(d => !(d.gitRepo === target.repo && d.gitPath === target.path));
        renderAllWorkbenchUi();
        applyDiagnosticsToEditor();
        const extras = [];
        if (res.data?.endpointsReloaded != null) extras.push(`hot-reloaded ${res.data.endpointsReloaded} endpoints`);
        if (res.data?.hooksReloaded > 0) extras.push(`reloaded ${res.data.hooksReloaded} hook(s)`);
        const extraStr = extras.length > 0 ? ` (${extras.join(", ")})` : "";
        showBanner("ok", `Committed ${target.path} -> ${shortHash}${extraStr}`);
    }
    await loadSiteInfo({ autoOpenDefault: false });
    if (state.activeView?.kind === "hook" && updatedHookIds.some(id => String(id).toLowerCase() === String(state.activeView.id || "").toLowerCase())) {
        const updatedHook = (state.siteInfo?.hooks || []).find(
            h => String(h.hookId || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updatedHook) {
            state.activeView.meta = updatedHook;
            if (els.hookDetailGitCommit) {
                els.hookDetailGitCommit.textContent = updatedHook.gitCommitHash || "HEAD";
            }
        }
    }
    if (typeof target.onCommitted === "function") {
        await target.onCommitted(res.data);
    }
    return true;
}

async function saveCurrentBuffer() {
    const target = wbState.bufferTarget;
    if (!target || wbState.currentReadOnly || typeof target.onSave !== "function") return false;
    const result = await target.onSave(getEditorValue());
    if (result === false) {
        return false;
    }
    const returnPanelEl = target.returnPanelEl || null;
    wbState.dirty = false;
    wbState.bufferTarget = null;
    wbState.mode = "workspace";
    closeWorkspacePanel(els.codeWorkbenchPanel);
    restoreReturnPanel(returnPanelEl);
    return true;
}

export async function saveCurrentCodeFile({ force = false } = {}) {
    if (!wbState.currentPath || wbState.currentReadOnly) return false;
    const content = getEditorValue();
    const body = {
        content,
        autoBuild: true
    };
    const reqHeaders = {};
    if (!force && wbState.currentEtag) {
        reqHeaders["If-Match"] = wbState.currentEtag;
    } else if (!force && wbState.currentSha256) {
        body.expectedSha256 = wbState.currentSha256;
    }
    const res = await apiJson(`/api/v1/code/files/${encodeFilePath(wbState.currentPath)}`, {
        method: "PUT",
        headers: reqHeaders,
        body: JSON.stringify(body),
        actionLabel: `Save ${wbState.currentPath}`,
        isMutation: true,
        skipDisconnectModal: true
    });
    if (res.status === 409 || res.status === 412) {
        wbState.externalConflict = {
            diskSha256: res.data?.diskSha256 || null,
            diskEtag: res.etag || res.data?.currentEtag || (res.data?.diskSha256 ? `"${String(res.data.diskSha256).toLowerCase()}"` : null),
            diskContent: typeof res.data?.diskContent === "string" ? res.data.diskContent : "",
            reason: res.data?.error || "File changed on disk before save."
        };
        renderConflictBanner();
        return false;
    }
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return false;
    }
    wbState.currentSha256 = res.data?.sha256 || wbState.currentSha256;
    wbState.currentEtag = res.etag || (wbState.currentSha256 ? `"${String(wbState.currentSha256).toLowerCase()}"` : null);
    wbState.originalContent = content;
    wbState.dirty = false;
    wbState.externalConflict = null;
    if (res.data?.workspace) {
        mergeWorkspaceSummary(res.data.workspace);
    }
    await refreshGitStatus();
    renderAllWorkbenchUi();
    applyDiagnosticsToEditor();
    if (wbState.leftTab === "search" && wbState.searchQuery) {
        scheduleWorkspaceSearch({ immediate: true });
    }
    const errCount = Number(wbState.workspace?.errorCount || 0);
    if (errCount > 0) {
        openProblemsTabInDrawer();
        renderProblemsDrawer();
        showBanner("error", `Saved ${wbState.currentPath}, but build reported ${errCount} error(s).`);
    } else {
        showBanner("ok", `Saved & reloaded ${wbState.currentPath}.`);
    }
    void loadSiteInfo({ autoOpenDefault: false });
    return true;
}

async function deleteCurrentCodeFile() {
    if (!wbState.currentPath || wbState.currentReadOnly) return;
    if (!confirmDestructiveAction(`Delete '${wbState.currentPath}' from the code workspace?`)) return;
    const deletedPath = wbState.currentPath;
    const res = await apiJson(`/api/v1/code/files/${encodeFilePath(deletedPath)}`, {
        method: "DELETE",
        actionLabel: `Delete ${deletedPath}`,
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    wbState.currentPath = null;
    wbState.currentSha256 = null;
    wbState.currentEtag = null;
    wbState.originalContent = "";
    wbState.dirty = false;
    wbState.externalConflict = null;
    setEditorValue("", { lang: "plain", readOnly: true, preserveHistory: false });
    if (res.data?.workspace) mergeWorkspaceSummary(res.data.workspace);
    await refreshCodeWorkspaceState({ includeFiles: true, includeGit: true });
    showBanner("ok", `Deleted ${deletedPath}.`);
    void loadSiteInfo({ autoOpenDefault: false });
}

async function runWorkspaceBuild({ language = null, useMaven = false } = {}) {
    if (els.codeWbBuildBtn) els.codeWbBuildBtn.disabled = true;
    if (els.codeWbMavenBtn) els.codeWbMavenBtn.disabled = true;
    try {
        const res = await apiJson("/api/v1/code/build", {
            method: "POST",
            body: JSON.stringify({ language, useMaven }),
            actionLabel: useMaven ? "Build Java with Maven" : "Build code workspace",
            isMutation: true,
            skipDisconnectModal: true
        });
        if (!res.ok) {
            showBanner("error", formatApiErrorMessage(res.data, res.status));
            return;
        }
        mergeWorkspaceSummary(res.data);
        renderAllWorkbenchUi();
        applyDiagnosticsToEditor();
        const errCount = Number(wbState.workspace?.errorCount || 0);
        if (errCount > 0) {
            openProblemsTabInDrawer();
            renderProblemsDrawer();
            showBanner("error", `Build completed with ${errCount} error(s). Last known-good plugins remain active.`);
        } else {
            showBanner("ok", useMaven ? "Maven build & reload succeeded." : "Workspace build & reload succeeded.");
        }
        void loadSiteInfo({ autoOpenDefault: false });
    } finally {
        if (els.codeWbBuildBtn) els.codeWbBuildBtn.disabled = false;
        if (els.codeWbMavenBtn) els.codeWbMavenBtn.disabled = false;
    }
}

export function openScaffoldBar(defaults = {}) {
    if (!els.codeWbScaffoldBar) return;
    wbState.lastScaffoldDefaults = defaults || {};
    if (els.codeWbGitBar) els.codeWbGitBar.classList.add("hidden");
    if (els.codeWbScaffoldKind && defaults.kind) {
        els.codeWbScaffoldKind.value = String(defaults.kind).toUpperCase();
    }
    if (els.codeWbScaffoldLang && defaults.language) {
        els.codeWbScaffoldLang.value = String(defaults.language).toLowerCase();
    }
    if (els.codeWbScaffoldName) {
        els.codeWbScaffoldName.value = defaults.pluginName || defaults.name || "";
    }
    if (els.codeWbScaffoldBind) {
        els.codeWbScaffoldBind.value = defaults.bindTarget || defaults.formId || "";
    }
    els.codeWbScaffoldBar.classList.remove("hidden");
    els.codeWbScaffoldName?.focus();
}

async function submitScaffoldBar() {
    const kind = (els.codeWbScaffoldKind?.value || "HOOK").toUpperCase();
    const language = (els.codeWbScaffoldLang?.value || "java").toLowerCase();
    const pluginName = (els.codeWbScaffoldName?.value || "").trim() || null;
    const bindRaw = (els.codeWbScaffoldBind?.value || "").trim();
    const target = { ...(wbState.lastScaffoldDefaults?.target || {}) };
    if (kind === "FORM" && bindRaw) {
        target.formId = bindRaw;
    } else if (kind === "REPORT" && bindRaw) {
        target.reportId = bindRaw;
    } else if (kind === "HOOK" && bindRaw) {
        const parts = bindRaw.split(".");
        if (parts.length >= 2) {
            target.datasourceId = parts[0];
            target.tableName = parts[1];
            if (parts[2]) target.columnName = parts[2];
        } else {
            target.tableName = bindRaw;
        }
    }
    const res = await apiJson("/api/v1/code/scaffold", {
        method: "POST",
        body: JSON.stringify({
            kind,
            language,
            pluginName,
            target,
            withTest: true,
            bind: Boolean(Object.keys(target).length > 0)
        }),
        actionLabel: `Scaffold ${kind} (${language})`,
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    if (els.codeWbScaffoldBar) els.codeWbScaffoldBar.classList.add("hidden");
    await refreshCodeWorkspaceState({ includeFiles: true, includeGit: true });
    if (res.data?.filePath) {
        await openFileInWorkbench(res.data.filePath, { force: true });
    }
    showBanner("ok", `Scaffolded ${res.data?.pluginName || kind} (${res.data?.filePath || ""}).`);
    void loadSiteInfo({ autoOpenDefault: false });
}

async function submitGitCommit() {
    const message = (els.codeWbGitMsg?.value || "").trim() || "Update workspace code";
    const res = await apiJson("/api/v1/code/git/commit", {
        method: "POST",
        body: JSON.stringify({ message }),
        actionLabel: "Commit code workspace snapshot",
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    if (els.codeWbGitMsg) els.codeWbGitMsg.value = "";
    if (els.codeWbGitBar) els.codeWbGitBar.classList.add("hidden");
    await refreshGitStatus();
    const shortHash = res.data?.shortHash || (res.data?.commitHash || "").slice(0, 8);
    showBanner("ok", shortHash ? `Committed code snapshot ${shortHash}.` : "Committed code snapshot.");
}

export async function openIdeForWorkspace(target = "reveal", { filePath = null, line = null } = {}) {
    const payload = { target: target || "reveal" };
    if (filePath) payload.filePath = filePath;
    if (line && line > 0) payload.line = Math.floor(line);
    const res = await apiJson("/api/v1/code/open-ide", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Open code workspace in ${target}`,
        isMutation: false,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return false;
    }
    if (res.data?.disabled) {
        showBanner("warn", "IDE and file-manager launching is disabled by configuration.");
        return false;
    }
    if (res.data && res.data.launched === false) {
        showBanner("error", res.data.error || `Could not launch ${target} for code workspace.`);
        return false;
    }
    showBanner("ok", target === "reveal" ? "Opened code folder in file manager." : `Launched ${target} for code workspace.`);
    return true;
}

export async function openCodeWorkbench(opts = {}) {
    if (!els.codeWorkbenchPanel) return;
    wbState.mode = "workspace";
    wbState.gitTarget = null;
    wbState.bufferTarget = null;
    if (opts.tab === "files" || opts.tab === "components" || opts.tab === "search") {
        wbState.leftTab = opts.tab;
    }
    openWorkspacePanel(els.codeWorkbenchPanel);
    if (opts.openDebug) {
        openDebugPanel();
    }
    syncDebugFloatingBar();
    await refreshCodeWorkspaceState({ includeFiles: true, includeGit: true });

    let pathToOpen = opts.filePath || null;
    if (!pathToOpen && opts.pluginName) {
        const lower = String(opts.pluginName).toLowerCase();
        const match = (wbState.workspace?.components || []).find(c => String(c.pluginName || "").toLowerCase() === lower);
        if (match?.relativePath) pathToOpen = match.relativePath;
    }
    if (!pathToOpen && opts.scaffold) {
        openScaffoldBar(opts.scaffold);
        return;
    }
    if (!pathToOpen) {
        if (wbState.currentPath && wbState.files.some(f => f.path === wbState.currentPath)) {
            pathToOpen = wbState.currentPath;
        } else {
            const firstComp = (wbState.workspace?.components || []).find(c => c.relativePath);
            pathToOpen = firstComp?.relativePath || wbState.files[0]?.path || null;
        }
    }
    if (pathToOpen) {
        await openFileInWorkbench(pathToOpen, {
            line: opts.line || null,
            column: opts.column || null,
            searchToken: opts.searchToken || null,
            force: Boolean(opts.force)
        });
    } else {
        await ensureEditorMounted("", "plain", true);
        updateFileHeaderUi();
    }
    if (opts.scaffold) {
        openScaffoldBar(opts.scaffold);
    }
}

async function fetchGitRepoFiles(repoName) {
    const res = await apiJson(`/api/v1/logic/repos/${encodeURIComponent(repoName)}/files`, {
        actionLabel: `Load files in git:${repoName}`,
        isMutation: false,
        skipDisconnectModal: true
    });
    if (!res.ok) return [];
    const rows = Array.isArray(res.data?.rows) ? res.data.rows : (Array.isArray(res.data) ? res.data : []);
    wbState.gitReposFiles[repoName] = rows;
    return rows;
}

function toSnakeCase(name) {
    return String(name || "")
        .replace(/([a-z0-9])([A-Z])/g, "$1_$2")
        .replace(/[^a-zA-Z0-9]+/g, "_")
        .replace(/^_+|_+$/g, "")
        .toLowerCase();
}

function fileStem(relPath) {
    const base = String(relPath || "").split("/").pop() || "";
    const dot = base.lastIndexOf(".");
    return dot > 0 ? base.slice(0, dot) : base;
}

async function findPluginFileInGitRepo(repoName, { pluginName = "", className = "" } = {}) {
    const rows = await fetchGitRepoFiles(repoName);
    if (!rows.length) return null;
    const classTail = String(className || "").split(".").pop() || "";
    const stems = new Set(
        [pluginName, classTail, toSnakeCase(pluginName), toSnakeCase(classTail)]
            .map(s => String(s || "").trim().toLowerCase())
            .filter(Boolean)
    );
    const sourceExtRe = /\.(java|py|js|cjs|mjs|ts)$/i;
    const stemHit = rows.find(r => sourceExtRe.test(String(r?.path || "")) && stems.has(fileStem(r.path).toLowerCase()));
    if (stemHit) return stemHit;
    if (pluginName) {
        const needle = String(pluginName).trim();
        const contentHit = rows.find(r => typeof r?.content === "string" && r.content.includes(needle));
        if (contentHit) return contentHit;
    }
    return rows.find(r => sourceExtRe.test(String(r?.path || ""))) || rows[0] || null;
}

function findPluginFileInWorkspace({ pluginName = "", className = "" } = {}) {
    const files = wbState.files || [];
    const sourceExtRe = /\.(java|py|js|cjs|mjs|ts)$/i;
    const testPathRe = /(?:^|\/)(?:src\/test|tests)\/|Test\.java$|\.test\.js$|(?:^|\/)test_[^/]+\.py$/i;
    const candidates = files.filter(f => {
        const p = String(f?.path || "").replace(/\\/g, "/");
        return sourceExtRe.test(p) && !testPathRe.test(p);
    });
    if (!candidates.length) return null;
    const trimmedClass = String(className || "").trim();
    if (trimmedClass.includes(".")) {
        const fqcnSuffix = `/${trimmedClass.replace(/\./g, "/")}.java`.toLowerCase();
        const fqcnHit = candidates.find(f => {
            const p = String(f.path || "").replace(/\\/g, "/").toLowerCase();
            return p.endsWith(fqcnSuffix) || p === fqcnSuffix.slice(1);
        });
        if (fqcnHit) return fqcnHit;
    }
    const classTail = trimmedClass.split(".").pop() || "";
    const stems = new Set(
        [pluginName, classTail, toSnakeCase(pluginName), toSnakeCase(classTail)]
            .map(s => String(s || "").trim().toLowerCase())
            .filter(Boolean)
    );
    if (!stems.size) return null;
    return candidates.find(f => stems.has(fileStem(f.path).toLowerCase())) || null;
}

export async function openGitFileInWorkbench(repoName, filePath, opts = {}) {
    if (!els.codeWorkbenchPanel || !repoName || !filePath) return false;
    if (String(repoName).toLowerCase() === "code") {
        await openCodeWorkbench({
            filePath,
            line: opts.line || null,
            column: opts.column || null,
            searchToken: opts.searchToken || null,
            tab: opts.tab || "files"
        });
        return true;
    }
    const isSame = wbState.mode === "git" && wbState.gitTarget?.repo === repoName && wbState.gitTarget?.path === filePath;
    if (!opts.force && !isSame && !confirmDiscardIfDirty()) {
        return false;
    }
    if (opts.tab === "files" || opts.tab === "components" || opts.tab === "search") {
        wbState.leftTab = opts.tab;
    } else {
        wbState.leftTab = "files";
    }
    openWorkspacePanel(els.codeWorkbenchPanel);
    syncDebugFloatingBar();
    await refreshCodeWorkspaceState({ includeFiles: true, includeGit: false });

    let content = typeof opts.initialContent === "string" ? opts.initialContent : null;
    if (content === null) {
        const rows = Array.isArray(wbState.gitReposFiles[repoName]) && wbState.gitReposFiles[repoName].length > 0
            ? wbState.gitReposFiles[repoName]
            : await fetchGitRepoFiles(repoName);
        const match = rows.find(r => String(r?.path || "") === String(filePath));
        content = match && typeof match.content === "string" ? match.content : "";
    }

    wbState.mode = "git";
    wbState.bufferTarget = null;
    wbState.currentPath = null;
    wbState.currentSha256 = null;
    wbState.currentEtag = null;
    wbState.gitTarget = {
        repo: repoName,
        path: filePath,
        repinHooks: opts.repinHooks !== false,
        hookId: opts.hookId || null,
        pluginName: opts.pluginName || null,
        onCommitted: typeof opts.onCommitted === "function" ? opts.onCommitted : null
    };
    wbState.originalContent = content;
    wbState.currentLang = langFromPath(filePath);
    wbState.currentReadOnly = Boolean(opts.readOnly);
    wbState.dirty = false;
    wbState.externalConflict = null;
    if (els.codeWbFileCommitMsg) {
        els.codeWbFileCommitMsg.value = opts.commitMessage || `Update ${filePath} via Code Workbench`;
    }

    await ensureEditorMounted(content, wbState.currentLang, wbState.currentReadOnly);
    renderLeftList();
    updateFileHeaderUi();
    renderConflictBanner();
    applyDiagnosticsToEditor();
    syncEditorDebugDecorations(cmInstance, null);
    syncRunnerAvailability(null, null);

    let targetLine = opts.line || null;
    let targetCol = opts.column || 1;
    if (!targetLine && opts.searchToken) {
        const lines = content.split(/\r?\n/);
        const idx = lines.findIndex(l => l.includes(opts.searchToken));
        if (idx >= 0) {
            targetLine = idx + 1;
            targetCol = Math.max(1, lines[idx].indexOf(opts.searchToken) + 1);
        }
    }
    if (targetLine && cmInstance && typeof cmInstance.goToLine === "function") {
        cmInstance.goToLine(targetLine, targetCol);
    }
    return true;
}

export async function openCodeBufferInWorkbench(opts = {}) {
    if (!els.codeWorkbenchPanel) return false;
    if (!opts.force && !confirmDiscardIfDirty()) {
        return false;
    }
    openWorkspacePanel(els.codeWorkbenchPanel);
    syncDebugFloatingBar();
    if (!wbState.workspace) {
        void refreshCodeWorkspaceState({ includeFiles: true, includeGit: false });
    }
    const content = String(opts.content ?? "");
    wbState.mode = "buffer";
    wbState.gitTarget = null;
    wbState.currentPath = null;
    wbState.currentSha256 = null;
    wbState.currentEtag = null;
    wbState.bufferTarget = {
        title: opts.title || "Editor",
        language: opts.language || "plain",
        readOnly: Boolean(opts.readOnly),
        saveLabel: opts.saveLabel || "Apply & Return",
        returnPanelEl: opts.returnPanelEl || null,
        onSave: typeof opts.onSave === "function" ? opts.onSave : null,
        onClose: typeof opts.onClose === "function" ? opts.onClose : null,
        onRunSql: typeof opts.onRunSql === "function" ? opts.onRunSql : null
    };
    wbState.originalContent = content;
    wbState.currentLang = opts.language || "plain";
    wbState.currentReadOnly = Boolean(opts.readOnly);
    wbState.dirty = false;
    wbState.externalConflict = null;

    await ensureEditorMounted(content, wbState.currentLang, wbState.currentReadOnly);
    renderAllWorkbenchUi();
    applyDiagnosticsToEditor();
    syncEditorDebugDecorations(cmInstance, null);
    syncRunnerAvailability(null, null);
    cmInstance?.focus();
    return true;
}

export async function openCodeForEndpoints() {
    await openCodeWorkbench({ filePath: "endpoints.json", tab: "files" });
}

export async function openCodeForForm(formObj, handlerName = null) {
    const cb = formObj?.codeBehind || null;
    const formId = formObj?.id || "";
    const pluginName = cb?.pluginName || "";
    const sourcePath = cb?.sourcePath || "";
    const gitRepo = (cb?.gitRepo || "").trim();

    await openWorkspacePanelAndEnsureState();
    const comps = wbState.workspace?.components || [];
    const byPlugin = pluginName
        ? comps.find(c => String(c.pluginName || "").toLowerCase() === pluginName.toLowerCase())
        : null;
    const byPath = sourcePath && wbState.files.some(f => f.path === sourcePath) ? sourcePath : null;

    if (byPlugin?.relativePath) {
        await openCodeWorkbench({
            filePath: byPlugin.relativePath,
            searchToken: handlerName || null
        });
        return;
    }
    if (byPath) {
        await openCodeWorkbench({
            filePath: byPath,
            searchToken: handlerName || null
        });
        return;
    }
    if (gitRepo && gitRepo.toLowerCase() !== "code" && sourcePath) {
        await openGitFileInWorkbench(gitRepo, sourcePath, {
            searchToken: handlerName || null,
            commitMessage: `Update ${sourcePath} via Code Workbench`,
            repinHooks: true,
            tab: "files"
        });
        return;
    }
    const defaultName = pluginName || `${String(formId || "Form").replace(/[^A-Za-z0-9]+/g, " ").trim().split(/\s+/).map(p => p ? p[0].toUpperCase() + p.slice(1) : "").join("")}CodeBehindPlugin`;
    const target = formId ? { formId } : {};
    if (formObj?.group) target.group = formObj.group;
    await openCodeWorkbench({
        scaffold: {
            kind: "FORM",
            language: (cb?.runtime || "").toLowerCase().includes("python") ? "python" : ((cb?.runtime || "").toLowerCase() === "js" ? "js" : "java"),
            pluginName: defaultName,
            bindTarget: formId,
            target
        }
    });
}

export async function openCodeForReport(reportObj) {
    const cb = reportObj?.codeBehind || null;
    const reportId = reportObj?.id || "";
    const pluginName = cb?.pluginName || "";
    const sourcePath = cb?.sourcePath || "";
    const gitRepo = (cb?.gitRepo || "").trim();

    await openWorkspacePanelAndEnsureState();
    const comps = wbState.workspace?.components || [];
    const byPlugin = pluginName
        ? comps.find(c => String(c.pluginName || "").toLowerCase() === pluginName.toLowerCase())
        : null;
    const byPath = sourcePath && wbState.files.some(f => f.path === sourcePath) ? sourcePath : null;

    if (byPlugin?.relativePath) {
        await openCodeWorkbench({ filePath: byPlugin.relativePath });
        return;
    }
    if (byPath) {
        await openCodeWorkbench({ filePath: byPath });
        return;
    }
    if (gitRepo && gitRepo.toLowerCase() !== "code" && sourcePath) {
        await openGitFileInWorkbench(gitRepo, sourcePath, {
            commitMessage: `Update ${sourcePath} via Code Workbench`,
            repinHooks: true,
            tab: "files"
        });
        return;
    }
    const defaultName = pluginName || `${String(reportId || "Report").replace(/[^A-Za-z0-9]+/g, " ").trim().split(/\s+/).map(p => p ? p[0].toUpperCase() + p.slice(1) : "").join("")}ReportCodeBehindPlugin`;
    const target = reportId ? { reportId } : {};
    if (reportObj?.group) target.group = reportObj.group;
    await openCodeWorkbench({
        scaffold: {
            kind: "REPORT",
            language: (cb?.runtime || "").toLowerCase().includes("python") ? "python" : ((cb?.runtime || "").toLowerCase() === "js" ? "js" : "java"),
            pluginName: defaultName,
            bindTarget: reportId,
            target
        }
    });
}

export async function openCodeForHook(hookObj) {
    const pluginName = hookObj?.pluginName || "";
    const className = hookObj?.className || "";
    const gitRepo = (hookObj?.gitRepo || "").trim();
    const matchComponent = () => {
        const pluginLower = String(pluginName).toLowerCase();
        const classLower = String(className).toLowerCase();
        return (wbState.workspace?.components || []).find(
            c => c?.relativePath && (
                (pluginLower && String(c.pluginName || "").toLowerCase() === pluginLower)
                || (classLower && String(c.className || "").toLowerCase() === classLower)
            )
        ) || null;
    };
    await openWorkspacePanelAndEnsureState();
    const match = matchComponent();
    if (match?.relativePath) {
        await openCodeWorkbench({ filePath: match.relativePath });
        return;
    }
    if (!gitRepo || gitRepo.toLowerCase() === "code") {
        let wsFile = findPluginFileInWorkspace({ pluginName, className });
        if (!wsFile) {
            await refreshCodeWorkspaceState({ includeFiles: true, includeGit: false });
            const refreshedMatch = matchComponent();
            if (refreshedMatch?.relativePath) {
                await openCodeWorkbench({ filePath: refreshedMatch.relativePath });
                return;
            }
            wsFile = findPluginFileInWorkspace({ pluginName, className });
        }
        if (wsFile?.path) {
            await openCodeWorkbench({ filePath: wsFile.path, tab: "files" });
            return;
        }
    }
    if (gitRepo && gitRepo.toLowerCase() !== "code") {
        const gitMatch = await findPluginFileInGitRepo(gitRepo, {
            pluginName,
            className
        });
        if (gitMatch?.path) {
            await openGitFileInWorkbench(gitRepo, gitMatch.path, {
                initialContent: gitMatch.content,
                hookId: hookObj?.hookId || null,
                pluginName,
                commitMessage: `Update ${gitMatch.path} (${pluginName || "hook"})`,
                repinHooks: true,
                tab: "files"
            });
            return;
        }
    }
    const ds = hookObj?.datasourceId || "";
    const tbl = hookObj?.tableName || "";
    const col = hookObj?.columnName || "";
    await openCodeWorkbench({
        scaffold: {
            kind: "HOOK",
            language: (hookObj?.runtime || "").toLowerCase().includes("python") ? "python" : ((hookObj?.runtime || "").toLowerCase() === "js" ? "js" : "java"),
            pluginName,
            bindTarget: [ds, tbl, col].filter(Boolean).join("."),
            target: ds && tbl ? { datasourceId: ds, tableName: tbl, ...(col ? { columnName: col } : {}) } : {}
        }
    });
}

export async function openCodeForPlugin(pluginName, fallbackScaffold = null) {
    await openWorkspacePanelAndEnsureState();
    const match = pluginName
        ? (wbState.workspace?.components || []).find(c => String(c.pluginName || "").toLowerCase() === String(pluginName).toLowerCase())
        : null;
    if (match?.relativePath) {
        await openCodeWorkbench({ filePath: match.relativePath });
        return;
    }
    if (pluginName) {
        let wsFile = findPluginFileInWorkspace({ pluginName });
        if (!wsFile) {
            await refreshCodeWorkspaceState({ includeFiles: true, includeGit: false });
            const refreshedMatch = (wbState.workspace?.components || []).find(
                c => String(c.pluginName || "").toLowerCase() === String(pluginName).toLowerCase()
            );
            if (refreshedMatch?.relativePath) {
                await openCodeWorkbench({ filePath: refreshedMatch.relativePath });
                return;
            }
            wsFile = findPluginFileInWorkspace({ pluginName });
        }
        if (wsFile?.path) {
            await openCodeWorkbench({ filePath: wsFile.path, tab: "files" });
            return;
        }
    }
    await openCodeWorkbench({
        scaffold: fallbackScaffold || { kind: "HOOK", language: "java", pluginName: pluginName || "" }
    });
}

async function openWorkspacePanelAndEnsureState() {
    if (!wbState.workspace || wbState.files.length === 0) {
        await refreshCodeWorkspaceState({ includeFiles: true, includeGit: false });
    }
}

export function handleCodeStreamEvent(evt) {
    if (!evt) return;
    if (wbState.pendingStreamTimer !== null) {
        window.clearTimeout(wbState.pendingStreamTimer);
    }
    const evtType = String(evt.eventType || "");
    const changedPath = evt.tableName || evt.target || null;
    wbState.pendingStreamTimer = window.setTimeout(() => {
        wbState.pendingStreamTimer = null;
        void processCodeStreamRefresh(evtType, changedPath);
    }, 150);
}

async function processCodeStreamRefresh(evtType, changedPath) {
    await refreshCodeWorkspaceState({ includeFiles: isCodeWorkbenchOpen(), includeGit: isCodeWorkbenchOpen() });
    if (!isCodeWorkbenchOpen()) return;
    if (evtType === "CODE_FILE_CHANGED" && wbState.currentPath) {
        if (!changedPath || changedPath === wbState.currentPath) {
            const reqHeaders = wbState.currentEtag ? { "If-None-Match": wbState.currentEtag } : {};
            const res = await apiJson(`/api/v1/code/files/${encodeFilePath(wbState.currentPath)}`, {
                headers: reqHeaders,
                isMutation: false,
                skipDisconnectModal: true
            });
            if (res.notModified) {
                return;
            }
            if (res.ok && res.data && res.data.sha256 && res.data.sha256 !== wbState.currentSha256) {
                const nextEtag = res.etag || `"${String(res.data.sha256).toLowerCase()}"`;
                if (!wbState.dirty) {
                    wbState.currentSha256 = res.data.sha256;
                    wbState.currentEtag = nextEtag;
                    wbState.originalContent = typeof res.data.content === "string" ? res.data.content : "";
                    setEditorValue(wbState.originalContent, { preserveHistory: true });
                    applyDiagnosticsToEditor();
                } else {
                    wbState.externalConflict = {
                        diskSha256: res.data.sha256,
                        diskEtag: nextEtag,
                        diskContent: typeof res.data.content === "string" ? res.data.content : "",
                        reason: "This file changed on disk outside the editor while you have unsaved edits."
                    };
                    renderConflictBanner();
                }
            }
        }
    }
    if (evtType === "CODE_FILE_CHANGED" && wbState.leftTab === "search" && wbState.searchQuery) {
        scheduleWorkspaceSearch({ immediate: false });
    }
}

export function wireCodeWorkbenchEvents() {
    if (wbState.wired) return;
    wbState.wired = true;

    configureCodeDebugger({
        getEditor: () => cmInstance,
        getCurrentPath: () => wbState.currentPath,
        getMode: () => wbState.mode,
        openFile: (filePath, opts) => openFileInWorkbench(filePath, opts),
        isWorkbenchOpen: () => isCodeWorkbenchOpen()
    });

    els.codeWbCloseBtn?.addEventListener("click", () => {
        if (!confirmDiscardIfDirty()) return;
        const returnPanelEl = wbState.mode === "buffer" ? wbState.bufferTarget?.returnPanelEl : null;
        const onClose = wbState.mode === "buffer" ? wbState.bufferTarget?.onClose : null;
        wbState.dirty = false;
        if (wbState.mode === "buffer") {
            wbState.bufferTarget = null;
            wbState.mode = "workspace";
        }
        closeWorkspacePanel(els.codeWorkbenchPanel);
        syncDebugFloatingBar();
        if (typeof onClose === "function") onClose();
        restoreReturnPanel(returnPanelEl);
    });
    els.codeWbCopyPathBtn?.addEventListener("click", async () => {
        const dir = wbState.workspace?.codeDir;
        if (!dir) return;
        await copyText(dir);
        showBanner("ok", `Copied code path: ${dir}`);
    });
    els.codeWbRevealBtn?.addEventListener("click", () => {
        void openIdeForWorkspace("reveal", { filePath: wbState.currentPath });
    });
    els.codeWbOpenIdeBtn?.addEventListener("click", () => {
        const target = els.codeWbIdeSelect?.value || "intellij";
        void openIdeForWorkspace(target, { filePath: wbState.currentPath });
    });
    els.codeWbBuildBtn?.addEventListener("click", () => void runWorkspaceBuild({ language: "all", useMaven: false }));
    els.codeWbMavenBtn?.addEventListener("click", () => void runWorkspaceBuild({ language: "java", useMaven: true }));
    els.codeWbGitToggleBtn?.addEventListener("click", () => {
        if (!els.codeWbGitBar) return;
        if (els.codeWbScaffoldBar) els.codeWbScaffoldBar.classList.add("hidden");
        const willOpen = els.codeWbGitBar.classList.contains("hidden");
        els.codeWbGitBar.classList.toggle("hidden", !willOpen);
        if (willOpen) {
            void refreshGitStatus();
            els.codeWbGitMsg?.focus();
        }
    });
    els.codeWbGitCommitBtn?.addEventListener("click", () => void submitGitCommit());
    els.codeWbGitCancelBtn?.addEventListener("click", () => els.codeWbGitBar?.classList.add("hidden"));
    els.codeWbNewBtn?.addEventListener("click", () => openScaffoldBar({ kind: "HOOK", language: "java" }));
    els.codeWbScaffoldSubmit?.addEventListener("click", () => void submitScaffoldBar());
    els.codeWbScaffoldCancel?.addEventListener("click", () => els.codeWbScaffoldBar?.classList.add("hidden"));
    els.codeWbTabComponents?.addEventListener("click", () => {
        wbState.leftTab = "components";
        renderLeftList();
    });
    els.codeWbTabFiles?.addEventListener("click", () => {
        wbState.leftTab = "files";
        renderLeftList();
    });
    els.codeWbTabSearch?.addEventListener("click", () => {
        wbState.leftTab = "search";
        renderLeftList();
        els.codeWbSearchInput?.focus();
        els.codeWbSearchInput?.select();
    });
    els.codeWbSearchInput?.addEventListener("input", () => {
        wbState.searchQuery = els.codeWbSearchInput.value || "";
        scheduleWorkspaceSearch({ immediate: false });
    });
    els.codeWbSearchInput?.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            wbState.searchQuery = els.codeWbSearchInput.value || "";
            scheduleWorkspaceSearch({ immediate: true });
        }
    });
    els.codeWbSearchCase?.addEventListener("click", () => {
        wbState.searchCase = !wbState.searchCase;
        renderSearchControls();
        scheduleWorkspaceSearch({ immediate: true });
    });
    els.codeWbSearchRegex?.addEventListener("click", () => {
        wbState.searchRegex = !wbState.searchRegex;
        renderSearchControls();
        scheduleWorkspaceSearch({ immediate: true });
    });
    els.codeWbSearchLang?.addEventListener("change", () => {
        wbState.searchLang = els.codeWbSearchLang.value || "all";
        scheduleWorkspaceSearch({ immediate: true });
    });
    document.addEventListener("keydown", (e) => {
        if ((e.metaKey || e.ctrlKey) && e.shiftKey && e.key.toLowerCase() === "f" && isCodeWorkbenchOpen()) {
            e.preventDefault();
            wbState.leftTab = "search";
            renderLeftList();
            els.codeWbSearchInput?.focus();
            els.codeWbSearchInput?.select();
        }
    });
    els.codeWbSaveBtn?.addEventListener("click", () => void saveActiveTarget());
    els.codeWbRunSqlBtn?.addEventListener("click", () => {
        const sqlText = getEditorValue();
        if (wbState.mode === "buffer" && typeof wbState.bufferTarget?.onRunSql === "function") {
            const fn = wbState.bufferTarget.onRunSql;
            wbState.dirty = false;
            wbState.bufferTarget = null;
            wbState.mode = "workspace";
            fn(sqlText);
            return;
        }
        void appActions.openSqlSessionWithQuery?.(sqlText, { run: true });
    });
    els.codeWbDeleteBtn?.addEventListener("click", () => void deleteCurrentCodeFile());
    els.codeWbConflictReloadBtn?.addEventListener("click", () => {
        const c = wbState.externalConflict;
        if (!c) return;
        wbState.currentSha256 = c.diskSha256;
        wbState.currentEtag = c.diskEtag || (c.diskSha256 ? `"${String(c.diskSha256).toLowerCase()}"` : null);
        wbState.originalContent = c.diskContent;
        wbState.dirty = false;
        wbState.externalConflict = null;
        setEditorValue(c.diskContent, { preserveHistory: false });
        updateFileHeaderUi();
        renderConflictBanner();
        applyDiagnosticsToEditor();
    });
    els.codeWbConflictOverwriteBtn?.addEventListener("click", () => {
        void saveCurrentCodeFile({ force: true });
    });
}
