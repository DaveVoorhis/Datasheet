import { els, openWorkspacePanel, closeWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { apiJson } from "./api.js";
import { copyText, escapeHtml, formatApiErrorMessage, showBanner, confirmDestructiveAction } from "./utils.js";
import { loadCellInfo } from "./sidebar.js";
import { openGitFileEditorByPath } from "./code-modals.js";
import { openGitTable } from "./views-loader.js";
import { createToolbarCodeEditor, langFromPath } from "./cm-toolbar.js";

/** @type {any} */
let cmInstance = null;

const wbState = {
    workspace: null,
    files: [],
    gitStatus: null,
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
    originalContent: "",
    currentLang: "",
    currentReadOnly: false,
    dirty: false,
    externalConflict: null, // { diskSha256, diskContent, reason }
    problemsOpen: true,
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
    if (state.cellInfo) {
        state.cellInfo.codeWorkspace = merged;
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
        onChange: (nextVal) => handleEditorContentChanged(nextVal),
        onSave: () => {
            void saveCurrentCodeFile();
        }
    });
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
        }
    } finally {
        wbState.suppressChange = false;
    }
}

function applyDiagnosticsToEditor() {
    const allDiags = wbState.workspace?.diagnostics || [];
    const cur = wbState.currentPath || "";
    const fileDiags = cur ? allDiags.filter(d => d && d.file === cur) : [];
    if (cmInstance && typeof cmInstance.setDiagnostics === "function") {
        cmInstance.setDiagnostics(fileDiags);
    }
}

function handleEditorContentChanged(nextVal) {
    if (wbState.suppressChange || !wbState.currentPath) return;
    const nextDirty = nextVal !== wbState.originalContent;
    if (nextDirty !== wbState.dirty) {
        wbState.dirty = nextDirty;
        updateFileHeaderUi();
    }
}

function updateFileHeaderUi() {
    if (els.codeWbFilePath) {
        els.codeWbFilePath.textContent = wbState.currentPath || "Select a file or component";
    }
    if (els.codeWbFileLang) {
        els.codeWbFileLang.textContent = wbState.currentPath ? langBadgeLabel(wbState.currentLang) : "";
        els.codeWbFileLang.classList.toggle("hidden", !wbState.currentPath);
    }
    if (els.codeWbDirtyDot) {
        els.codeWbDirtyDot.classList.toggle("hidden", !wbState.dirty);
    }
    if (els.codeWbSaveBtn) {
        els.codeWbSaveBtn.disabled = !wbState.currentPath || wbState.currentReadOnly;
        els.codeWbSaveBtn.textContent = wbState.dirty ? "Save & Reload *" : "Save & Reload";
    }
    if (els.codeWbDeleteBtn) {
        els.codeWbDeleteBtn.disabled = !wbState.currentPath || wbState.currentReadOnly;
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
        const order = ["FORM", "HOOK", "ENDPOINT", "DATASOURCE", "TYPE", "LOOKUP"];
        const groupLabel = {
            FORM: "Forms",
            HOOK: "Hooks",
            ENDPOINT: "Endpoints",
            DATASOURCE: "Datasources",
            TYPE: "Types",
            LOOKUP: "Lookups",
            OTHER: "Other"
        };
        const grouped = new Map();
        for (const c of comps) {
            const k = order.includes(String(c.kind || "").toUpperCase()) ? String(c.kind).toUpperCase() : "OTHER";
            if (!grouped.has(k)) grouped.set(k, []);
            grouped.get(k).push(c);
        }
        for (const k of [...order, "OTHER"]) {
            const items = grouped.get(k);
            if (!items || items.length === 0) continue;
            const header = document.createElement("div");
            header.className = "code-wb-group-title";
            header.textContent = groupLabel[k] || k;
            els.codeWbList.appendChild(header);
            for (const c of items) {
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
                    btn.title = `${c.relativePath}${c.description ? ` — ${c.description}` : ""}`;
                    btn.addEventListener("click", () => {
                        void openFileInWorkbench(c.relativePath);
                    });
                }
                els.codeWbList.appendChild(btn);
            }
        }
        return;
    }

    // Files tab
    const files = wbState.files || [];
    if (files.length === 0) {
        els.codeWbList.innerHTML = `<div class="nav-empty">No files found in workspace.</div>`;
        return;
    }
    const diagCounts = new Map();
    for (const d of wbState.workspace?.diagnostics || []) {
        if (d?.file && d.severity === "error") {
            diagCounts.set(d.file, (diagCounts.get(d.file) || 0) + 1);
        }
    }
    const sorted = [...files].sort((a, b) => String(a.path || "").localeCompare(String(b.path || "")));
    for (const f of sorted) {
        const p = f.path || "";
        const errN = diagCounts.get(p) || 0;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = `code-wb-item code-wb-file-item${wbState.currentPath === p ? " active" : ""}${errN > 0 ? " has-error" : ""}`;
        btn.dataset.path = p;
        btn.innerHTML = `<span class="code-wb-item-name">${escapeHtml(p)}</span>${errN > 0 ? `<span class="code-wb-err-badge">${errN}</span>` : ""}`;
        btn.title = p;
        btn.addEventListener("click", () => void openFileInWorkbench(p));
        els.codeWbList.appendChild(btn);
    }
}

function renderProblemsDrawer() {
    if (!els.codeWbProblemsDrawer || !els.codeWbProblemsList || !els.codeWbProblemsCount) return;
    const diags = wbState.workspace?.diagnostics || [];
    els.codeWbProblemsCount.textContent = String(diags.length);
    els.codeWbProblemsCount.classList.toggle("is-error", diags.some(d => d.severity === "error"));
    els.codeWbProblemsDrawer.classList.toggle("is-collapsed", !wbState.problemsOpen);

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
            if (d.file) {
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

export async function refreshCodeWorkspaceState({ includeFiles = true, includeGit = false } = {}) {
    if (includeFiles) {
        const res = await apiJson("/api/v1/code/files", {
            actionLabel: "Load code workspace files",
            isMutation: false,
            skipDisconnectModal: true
        });
        if (res.ok && res.data) {
            wbState.files = Array.isArray(res.data.files) ? res.data.files : [];
            if (res.data.workspace) mergeWorkspaceSummary(res.data.workspace);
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
    if (!force && wbState.dirty && wbState.currentPath && wbState.currentPath !== relPath) {
        const ok = window.confirm(`Discard unsaved changes in '${wbState.currentPath}'?`);
        if (!ok) return false;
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
    wbState.currentPath = data.path || relPath;
    wbState.currentSha256 = data.sha256 || null;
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

export async function saveCurrentCodeFile({ force = false } = {}) {
    if (!wbState.currentPath || wbState.currentReadOnly) return false;
    const content = getEditorValue();
    const body = {
        content,
        autoBuild: true
    };
    if (!force && wbState.currentSha256) {
        body.expectedSha256 = wbState.currentSha256;
    }
    const res = await apiJson(`/api/v1/code/files/${encodeFilePath(wbState.currentPath)}`, {
        method: "PUT",
        body: JSON.stringify(body),
        actionLabel: `Save ${wbState.currentPath}`,
        isMutation: true,
        skipDisconnectModal: true
    });
    if (res.status === 409) {
        wbState.externalConflict = {
            diskSha256: res.data?.diskSha256 || null,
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
        wbState.problemsOpen = true;
        renderProblemsDrawer();
        showBanner("error", `Saved ${wbState.currentPath}, but build reported ${errCount} error(s).`);
    } else {
        showBanner("ok", `Saved & reloaded ${wbState.currentPath}.`);
    }
    void loadCellInfo({ autoOpenDefault: false });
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
    wbState.originalContent = "";
    wbState.dirty = false;
    wbState.externalConflict = null;
    setEditorValue("", { lang: "plain", readOnly: true, preserveHistory: false });
    if (res.data?.workspace) mergeWorkspaceSummary(res.data.workspace);
    await refreshCodeWorkspaceState({ includeFiles: true, includeGit: true });
    showBanner("ok", `Deleted ${deletedPath}.`);
    void loadCellInfo({ autoOpenDefault: false });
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
            wbState.problemsOpen = true;
            renderProblemsDrawer();
            showBanner("error", `Build completed with ${errCount} error(s). Last known-good plugins remain active.`);
        } else {
            showBanner("ok", useMaven ? "Maven build & reload succeeded." : "Workspace build & reload succeeded.");
        }
        void loadCellInfo({ autoOpenDefault: false });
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
    void loadCellInfo({ autoOpenDefault: false });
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
    if (opts.tab === "files" || opts.tab === "components" || opts.tab === "search") {
        wbState.leftTab = opts.tab;
    }
    openWorkspacePanel(els.codeWorkbenchPanel);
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
        closeWorkspacePanel(els.codeWorkbenchPanel);
        await openGitFileEditorByPath(gitRepo, sourcePath);
        return;
    }
    const defaultName = pluginName || `${String(formId || "Form").replace(/[^A-Za-z0-9]+/g, " ").trim().split(/\s+/).map(p => p ? p[0].toUpperCase() + p.slice(1) : "").join("")}CodeBehindPlugin`;
    await openCodeWorkbench({
        scaffold: {
            kind: "FORM",
            language: (cb?.runtime || "").toLowerCase().includes("python") ? "python" : ((cb?.runtime || "").toLowerCase() === "js" ? "js" : "java"),
            pluginName: defaultName,
            bindTarget: formId,
            target: formId ? { formId } : {}
        }
    });
}

export async function openCodeForHook(hookObj) {
    const pluginName = hookObj?.pluginName || "";
    const gitRepo = (hookObj?.gitRepo || "").trim();
    await openWorkspacePanelAndEnsureState();
    const match = (wbState.workspace?.components || []).find(
        c => String(c.pluginName || "").toLowerCase() === String(pluginName).toLowerCase()
    );
    if (match?.relativePath) {
        await openCodeWorkbench({ filePath: match.relativePath });
        return;
    }
    if (gitRepo && gitRepo.toLowerCase() !== "code") {
        closeWorkspacePanel(els.codeWorkbenchPanel);
        await openGitTable(gitRepo, "Source_Files");
        return;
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
            const res = await apiJson(`/api/v1/code/files/${encodeFilePath(wbState.currentPath)}`, {
                isMutation: false,
                skipDisconnectModal: true
            });
            if (res.ok && res.data && res.data.sha256 && res.data.sha256 !== wbState.currentSha256) {
                if (!wbState.dirty) {
                    wbState.currentSha256 = res.data.sha256;
                    wbState.originalContent = typeof res.data.content === "string" ? res.data.content : "";
                    setEditorValue(wbState.originalContent, { preserveHistory: true });
                    applyDiagnosticsToEditor();
                } else {
                    wbState.externalConflict = {
                        diskSha256: res.data.sha256,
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

    els.codeWbCloseBtn?.addEventListener("click", () => {
        if (wbState.dirty) {
            const ok = window.confirm(`Discard unsaved changes in '${wbState.currentPath}'?`);
            if (!ok) return;
        }
        closeWorkspacePanel(els.codeWorkbenchPanel);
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
    els.codeWbSaveBtn?.addEventListener("click", () => void saveCurrentCodeFile());
    els.codeWbDeleteBtn?.addEventListener("click", () => void deleteCurrentCodeFile());
    els.codeWbProblemsToggle?.addEventListener("click", () => {
        wbState.problemsOpen = !wbState.problemsOpen;
        renderProblemsDrawer();
    });
    els.codeWbConflictReloadBtn?.addEventListener("click", () => {
        const c = wbState.externalConflict;
        if (!c) return;
        wbState.currentSha256 = c.diskSha256;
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
