import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { confirmDestructiveAction, formatApiErrorMessage, migrateDatasourceViewStateKeys, showBanner } from "./utils.js";
import { apiJson } from "./api.js";
import {
    getDirtyPendingInserts,
    getEffectiveTxtViewMode,
    isTxtEditorActive,
    isTxtEditorDirty,
    isTxtFileMeta,
    resetPendingChanges,
    updateActiveSubtitle,
    updateTxtEditorControls
} from "./view-state.js";
import { openFileTable, reloadActiveViewRows } from "./views-loader.js";
import { clearWorkspaceGrid, loadCellInfo } from "./sidebar.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";

const fileBrowserState = {
    currentDir: null,
    parentDir: null,
    baseDir: null,
    homeDir: null,
    selectedEntry: null,
    requestSeq: 0
};

const fileSheetProbeState = {
    seq: 0,
    sheets: [],
    modeTouched: false,
    debounceTimer: null,
    lastTargetKey: null,
    offsetsDraft: {},
    editingSingleSheet: null,
    fallbackStartRow: null,
    fallbackStartColumn: null,
    fallbackHasHeader: true
};

export function isTxtFormatInModal() {
    const format = (els.fileFormat?.value || "AUTO").trim().toUpperCase();
    if (format === "TXT") return true;
    if (format !== "AUTO") return false;
    const target = (state.fileUploadPayload?.fileName || els.filePath?.value || "").trim().toLowerCase();
    return target.endsWith(".txt");
}

export function isExcelFormatInModal() {
    const format = (els.fileFormat?.value || "AUTO").trim().toUpperCase();
    if (format === "XLS" || format === "XLSX") return true;
    if (format !== "AUTO") return false;
    const target = (state.fileUploadPayload?.fileName || els.filePath?.value || "").trim().toLowerCase();
    if (target.endsWith(".xls") || target.endsWith(".xlsx") || target.endsWith(".xlsm")) {
        return true;
    }
    return Boolean(state.fileEditingId && (state.fileEditingFormat === "XLS" || state.fileEditingFormat === "XLSX"));
}

export function parseOptionalStartRow(raw, label = "Start row") {
    const trimmed = String(raw ?? "").trim();
    if (!trimmed) return null;
    if (!/^\d+$/.test(trimmed)) {
        throw new Error(`${label} must be a whole number >= 1.`);
    }
    const n = Number.parseInt(trimmed, 10);
    if (!Number.isFinite(n) || n < 1) {
        throw new Error(`${label} must be >= 1.`);
    }
    return n;
}

export function parseOptionalStartColumn(raw, label = "Start column") {
    const trimmed = String(raw ?? "").trim();
    if (!trimmed) return null;
    if (/^\d+$/.test(trimmed)) {
        const n = Number.parseInt(trimmed, 10);
        if (!Number.isFinite(n) || n < 1) {
            throw new Error(`${label} must be >= 1.`);
        }
        return n;
    }
    if (/^[A-Za-z]+$/.test(trimmed)) {
        return trimmed.toUpperCase();
    }
    throw new Error(`${label} must be a 1-based column number or Excel column letters (e.g. A, B, AA).`);
}

export function lookupOffsetDraft(sheetName) {
    if (!sheetName) return null;
    if (Object.prototype.hasOwnProperty.call(fileSheetProbeState.offsetsDraft, sheetName)) {
        return fileSheetProbeState.offsetsDraft[sheetName];
    }
    const lower = String(sheetName).toLowerCase();
    for (const [k, v] of Object.entries(fileSheetProbeState.offsetsDraft)) {
        if (String(k).toLowerCase() === lower) {
            return v;
        }
    }
    return null;
}

export function captureCurrentFileSheetOffsetsDraft() {
    if (!els.fileSheetOffsetsList) return;
    const rows = els.fileSheetOffsetsList.querySelectorAll(".file-sheet-offset-row");
    for (const row of rows) {
        const sheet = row.dataset.sheetName;
        if (!sheet) continue;
        const rowVal = (row.querySelector("input[data-field='startRow']")?.value || "").trim();
        const colVal = (row.querySelector("input[data-field='startColumn']")?.value || "").trim();
        const hasHdrEl = row.querySelector("input[data-field='hasHeader']");
        const hasHdrVal = hasHdrEl ? Boolean(hasHdrEl.checked) : fileSheetProbeState.fallbackHasHeader;
        if (rowVal || colVal || hasHdrVal !== fileSheetProbeState.fallbackHasHeader) {
            fileSheetProbeState.offsetsDraft[sheet] = { startRow: rowVal, startColumn: colVal, hasHeader: hasHdrVal };
        } else {
            delete fileSheetProbeState.offsetsDraft[sheet];
        }
    }
}

export function renderFileSheetOffsetsList(sheets) {
    if (!els.fileSheetOffsetsList) return;
    els.fileSheetOffsetsList.innerHTML = "";
    if (!Array.isArray(sheets) || sheets.length <= 1) return;

    const header = document.createElement("div");
    header.className = "file-sheet-offset-header";
    const hTab = document.createElement("span");
    hTab.textContent = "Tab";
    const hRow = document.createElement("span");
    hRow.textContent = "Start Row";
    const hCol = document.createElement("span");
    hCol.textContent = "Start Column";
    const hHdr = document.createElement("span");
    hHdr.className = "file-sheet-offset-header-center";
    hHdr.textContent = "Headers";
    hHdr.title = "First row (at Start Row) contains column headers";
    header.append(hTab, hRow, hCol, hHdr);
    els.fileSheetOffsetsList.appendChild(header);

    for (const tab of sheets) {
        const row = document.createElement("div");
        row.className = "file-sheet-offset-row";
        row.dataset.sheetName = tab;

        const tabLabel = document.createElement("span");
        tabLabel.className = "file-sheet-offset-tab";
        tabLabel.textContent = tab;
        tabLabel.title = tab;

        const saved = lookupOffsetDraft(tab);
        const startRowInput = document.createElement("input");
        startRowInput.type = "number";
        startRowInput.min = "1";
        startRowInput.placeholder = "1";
        startRowInput.dataset.sheetName = tab;
        startRowInput.dataset.field = "startRow";
        startRowInput.setAttribute("aria-label", `${tab} start row`);
        const initRow = saved?.startRow ?? fileSheetProbeState.fallbackStartRow;
        if (initRow !== null && initRow !== undefined && String(initRow).trim() !== "") {
            startRowInput.value = String(initRow);
        }

        const startColInput = document.createElement("input");
        startColInput.type = "text";
        startColInput.placeholder = "1 or A";
        startColInput.dataset.sheetName = tab;
        startColInput.dataset.field = "startColumn";
        startColInput.setAttribute("aria-label", `${tab} start column`);
        const initCol = saved?.startColumn ?? fileSheetProbeState.fallbackStartColumn;
        if (initCol !== null && initCol !== undefined && String(initCol).trim() !== "") {
            startColInput.value = String(initCol);
        }

        const hasHdrWrap = document.createElement("label");
        hasHdrWrap.className = "file-sheet-offset-check";
        hasHdrWrap.title = "First row (at Start Row) contains column headers";
        const hasHdrCheck = document.createElement("input");
        hasHdrCheck.type = "checkbox";
        hasHdrCheck.dataset.sheetName = tab;
        hasHdrCheck.dataset.field = "hasHeader";
        hasHdrCheck.setAttribute("aria-label", `${tab} first row contains column headers`);
        hasHdrCheck.checked = (saved && saved.hasHeader !== undefined && saved.hasHeader !== null)
            ? Boolean(saved.hasHeader)
            : Boolean(fileSheetProbeState.fallbackHasHeader);
        hasHdrWrap.appendChild(hasHdrCheck);

        row.append(tabLabel, startRowInput, startColInput, hasHdrWrap);
        els.fileSheetOffsetsList.appendChild(row);
    }
}

export function syncFileFormatFieldsUi() {
    const isTxt = isTxtFormatInModal();
    if (els.fileTxtModeWrap) {
        els.fileTxtModeWrap.classList.toggle("hidden", !isTxt);
    }
    if (els.fileCsvOptionsWrap) {
        // Charset applies to TXT too; hide only CSV delimiter when editing TXT.
        const delimiterField = els.fileDelimiter?.closest(".form-field");
        if (delimiterField) {
            delimiterField.classList.toggle("hidden", isTxt);
        }
    }
    if (els.fileHasHeaderWrap) {
        els.fileHasHeaderWrap.classList.toggle("hidden", isTxt);
    }
    if (els.fileCreateFields && isTxt) {
        els.fileCreateFields.classList.add("hidden");
    } else if (els.fileCreateFields && els.fileCreateMissing?.checked && !isTxt) {
        els.fileCreateFields.classList.remove("hidden");
    }
    syncFileExcelSheetModeUi();
}

export async function switchActiveTxtViewMode(nextMode) {
    if (!state.activeView || state.activeView.kind !== "file" || !isTxtFileMeta(state.activeView.meta)) return;
    const target = nextMode === "TEXT" ? "TEXT" : "ROWS";
    if (getEffectiveTxtViewMode() === target) return;
    const hasDirtyGrid = state.dirtyEdits.size > 0 || getDirtyPendingInserts().length > 0;
    if ((hasDirtyGrid || isTxtEditorDirty()) && !confirmDestructiveAction("Discard unsaved edits and switch view mode?")) {
        return;
    }
    state.activeView.txtViewMode = target;
    resetPendingChanges();
    await reloadActiveViewRows({ preserveSchema: false });
}

export async function saveTxtEditorContent() {
    if (!isTxtEditorActive() || !els.txtEditorTextarea) return false;
    const { id } = state.activeView;
    const content = els.txtEditorTextarea.value;
    const res = await apiJson(`/api/v1/files/${encodeURIComponent(id)}/text`, {
        method: "PUT",
        body: JSON.stringify({ content }),
        actionLabel: `Save text for file:${id}`,
        retryFn: () => saveTxtEditorContent(),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to save text file: ${formatApiErrorMessage(res.data, res.status)}`);
        }
        return false;
    }
    state.txtEditorOriginal = content;
    state.txtEditorMeta = res.data;
    updateActiveSubtitle();
    updateTxtEditorControls();
    showBanner("ok", `Saved ${res.data?.lineCount ?? 0} line(s) to file:${id}.`);
    return true;
}

export function syncFileExcelSheetModeUi() {
    const isExcel = isExcelFormatInModal();
    const editing = Boolean(state.fileEditingId);
    const creating = !editing && Boolean(els.fileCreateMissing?.checked);
    const editingSingle = editing && Boolean(fileSheetProbeState.editingSingleSheet);
    const sheets = fileSheetProbeState.sheets || [];
    const hasMultiSheets = isExcel && !creating && !editingSingle && sheets.length > 1;
    const mode = els.fileSheetMode?.value || "WORKBOOK";
    const showSingleSelect = hasMultiSheets && !editing && mode === "SINGLE";
    const showPerTabOffsets = hasMultiSheets && (editing || mode === "WORKBOOK" || mode === "SPLIT");

    if (els.fileExcelSheetsWrap) {
        els.fileExcelSheetsWrap.classList.toggle("hidden", !hasMultiSheets);
    }
    if (els.fileSheetModeRow) {
        els.fileSheetModeRow.classList.toggle("hidden", !hasMultiSheets || editing);
    }
    if (els.fileSheetSingleWrap) {
        els.fileSheetSingleWrap.classList.toggle("hidden", !showSingleSelect);
    }
    if (els.fileSheetOffsetsWrap) {
        els.fileSheetOffsetsWrap.classList.toggle("hidden", !showPerTabOffsets);
    }
    if (els.fileExcelStartWrap) {
        els.fileExcelStartWrap.classList.toggle("hidden", !isExcel || showPerTabOffsets);
    }
    if (els.fileHasHeaderWrap) {
        els.fileHasHeaderWrap.classList.toggle("hidden", isTxtFormatInModal() || showPerTabOffsets);
    }
}

export async function probeFileSheetsForModal() {
    if (!els.fileExcelSheetsWrap) {
        return [];
    }
    const editing = Boolean(state.fileEditingId);
    if (!editing && els.fileCreateMissing?.checked) {
        fileSheetProbeState.sheets = [];
        syncFileExcelSheetModeUi();
        return [];
    }
    if (editing && fileSheetProbeState.editingSingleSheet) {
        fileSheetProbeState.sheets = [fileSheetProbeState.editingSingleSheet];
        syncFileExcelSheetModeUi();
        return fileSheetProbeState.sheets;
    }
    const filePath = (els.filePath?.value || "").trim();
    const format = (els.fileFormat?.value || "AUTO").trim();
    const upload = state.fileUploadPayload;
    if (!filePath && !upload) {
        fileSheetProbeState.sheets = [];
        fileSheetProbeState.lastTargetKey = null;
        syncFileExcelSheetModeUi();
        return [];
    }
    const lowerTarget = (upload?.fileName || filePath).toLowerCase();
    const looksLikeExcel = format === "XLS" || format === "XLSX"
        || (format === "AUTO" && (lowerTarget.endsWith(".xls") || lowerTarget.endsWith(".xlsx") || lowerTarget.endsWith(".xlsm")));
    if (!looksLikeExcel) {
        fileSheetProbeState.sheets = [];
        fileSheetProbeState.lastTargetKey = null;
        syncFileExcelSheetModeUi();
        return [];
    }
    const targetKey = `${format}|${upload ? `upload:${upload.fileName}:${upload.contentBase64?.length || 0}` : filePath}`;
    if (targetKey === fileSheetProbeState.lastTargetKey && fileSheetProbeState.sheets.length > 0) {
        syncFileExcelSheetModeUi();
        return fileSheetProbeState.sheets;
    }
    captureCurrentFileSheetOffsetsDraft();
    const seq = ++fileSheetProbeState.seq;
    const res = await apiJson("/api/v1/files/probe", {
        method: "POST",
        body: JSON.stringify({
            filePath: upload ? null : filePath,
            format,
            fileName: upload?.fileName || null,
            contentBase64: upload?.contentBase64 || null
        }),
        actionLabel: "Inspect workbook tabs",
        retryFn: () => probeFileSheetsForModal(),
        isMutation: false
    });
    if (seq !== fileSheetProbeState.seq) return [];
    const sheets = (res.ok && Array.isArray(res.data?.sheets)) ? res.data.sheets : [];
    if (res.ok) {
        fileSheetProbeState.lastTargetKey = targetKey;
    }
    if (sheets.length > 0 || !editing) {
        fileSheetProbeState.sheets = sheets;
    }
    if (fileSheetProbeState.sheets.length <= 1) {
        syncFileExcelSheetModeUi();
        return fileSheetProbeState.sheets;
    }
    if (els.fileSheetsDetectedHint) {
        els.fileSheetsDetectedHint.textContent = `Detected ${fileSheetProbeState.sheets.length} tabs: ${fileSheetProbeState.sheets.join(", ")}`;
    }
    if (els.fileSheetSelect && !editing) {
        const prev = els.fileSheetSelect.value;
        els.fileSheetSelect.innerHTML = "";
        for (const tab of fileSheetProbeState.sheets) {
            const opt = document.createElement("option");
            opt.value = tab;
            opt.textContent = tab;
            els.fileSheetSelect.appendChild(opt);
        }
        els.fileSheetSelect.value = fileSheetProbeState.sheets.includes(prev) ? prev : fileSheetProbeState.sheets[0];
    }
    if (!editing && els.fileSheetMode && !fileSheetProbeState.modeTouched) {
        els.fileSheetMode.value = "WORKBOOK";
    }
    captureCurrentFileSheetOffsetsDraft();
    const renderedTabs = Array.from(els.fileSheetOffsetsList?.querySelectorAll(".file-sheet-offset-row") || [])
        .map(row => row.dataset.sheetName);
    const tabsChanged = renderedTabs.length !== fileSheetProbeState.sheets.length
        || renderedTabs.some((tab, idx) => tab !== fileSheetProbeState.sheets[idx]);
    if (tabsChanged) {
        renderFileSheetOffsetsList(fileSheetProbeState.sheets);
    }
    syncFileExcelSheetModeUi();
    return fileSheetProbeState.sheets;
}

export function scheduleFileSheetProbe() {
    if (fileSheetProbeState.debounceTimer) {
        clearTimeout(fileSheetProbeState.debounceTimer);
    }
    fileSheetProbeState.debounceTimer = setTimeout(() => {
        fileSheetProbeState.debounceTimer = null;
        void probeFileSheetsForModal();
    }, 150);
}

export function suggestFileIdFromName(fileName) {
    const stem = String(fileName || "")
        .replace(/\.[^.]+$/, "")
        .replace(/[^A-Za-z0-9._-]+/g, "-")
        .replace(/^-+|-+$/g, "");
    return stem || "file-ds";
}

export function setFileBrowserError(msg = "") {
    if (!els.fileBrowserError) return;
    if (!msg) {
        els.fileBrowserError.textContent = "";
        els.fileBrowserError.classList.add("hidden");
    } else {
        els.fileBrowserError.textContent = msg;
        els.fileBrowserError.classList.remove("hidden");
    }
}

export function applySelectedFileBrowserEntry(entry) {
    if (!entry) return;
    const chosenPath = entry.relativePath || entry.path || "";
    if (els.filePath) {
        els.filePath.value = chosenPath;
    }
    state.fileUploadPayload = null;
    if (els.fileUploadInput) {
        els.fileUploadInput.value = "";
    }
    if (els.fileId && !els.fileId.disabled && !els.fileId.value.trim()) {
        els.fileId.value = suggestFileIdFromName(entry.name);
    }
    if (els.fileBrowserModal) {
        els.fileBrowserModal.classList.add("hidden");
    }
    fileSheetProbeState.modeTouched = false;
    syncFileFormatFieldsUi();
    void probeFileSheetsForModal();
    if (els.filePath) {
        els.filePath.focus();
    }
}

export function formatBrowserFileSize(bytes) {
    if (typeof bytes !== "number" || Number.isNaN(bytes)) return "";
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function renderFileBrowserEntries(entries) {
    if (!els.fileBrowserList) return;
    els.fileBrowserList.innerHTML = "";
    fileBrowserState.selectedEntry = null;
    if (els.fileBrowserSelectBtn) els.fileBrowserSelectBtn.disabled = true;
    if (els.fileBrowserSelectedHint) {
        els.fileBrowserSelectedHint.textContent = "Select a .csv, .txt, .xls, or .xlsx file (double-click to choose immediately).";
    }
    if (!Array.isArray(entries) || entries.length === 0) {
        const empty = document.createElement("div");
        empty.className = "file-browser-empty";
        empty.textContent = "No folders or .csv/.txt/.xls/.xlsx files in this directory.";
        els.fileBrowserList.appendChild(empty);
        return;
    }
    for (const entry of entries) {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "file-browser-entry";
        btn.setAttribute("role", "option");
        btn.setAttribute("aria-selected", "false");
        btn.dataset.entryType = entry.type;
        btn.dataset.entryPath = entry.relativePath || entry.path;

        const main = document.createElement("span");
        main.className = "file-browser-entry-main";
        const badge = document.createElement("span");
        badge.className = "file-browser-badge";
        const ext = String(entry.name || "").split(".").pop()?.toUpperCase() || "FILE";
        badge.textContent = entry.type === "dir" ? "DIR" : ext;
        const nameSpan = document.createElement("span");
        nameSpan.className = "file-browser-entry-name";
        nameSpan.textContent = entry.type === "dir" ? `${entry.name}/` : entry.name;
        main.append(badge, nameSpan);

        const meta = document.createElement("span");
        meta.className = "form-hint";
        meta.textContent = entry.type === "file" ? formatBrowserFileSize(entry.size) : "";
        btn.append(main, meta);

        if (entry.type === "dir") {
            btn.addEventListener("click", () => void loadFileBrowserDirectory(entry.path));
        } else {
            btn.addEventListener("click", () => {
                els.fileBrowserList.querySelectorAll(".file-browser-entry.is-selected").forEach(el => {
                    el.classList.remove("is-selected");
                    el.setAttribute("aria-selected", "false");
                });
                btn.classList.add("is-selected");
                btn.setAttribute("aria-selected", "true");
                fileBrowserState.selectedEntry = entry;
                if (els.fileBrowserSelectBtn) els.fileBrowserSelectBtn.disabled = false;
                if (els.fileBrowserSelectedHint) {
                    els.fileBrowserSelectedHint.textContent = entry.relativePath || entry.path;
                }
            });
            btn.addEventListener("dblclick", () => applySelectedFileBrowserEntry(entry));
        }
        els.fileBrowserList.appendChild(btn);
    }
}

export async function loadFileBrowserDirectory(dirPath = "", fallbackToDefault = false) {
    const seq = ++fileBrowserState.requestSeq;
    setFileBrowserError("");
    const qs = dirPath ? `?dir=${encodeURIComponent(dirPath)}` : "";
    const res = await apiJson(`/api/v1/files/browse${qs}`, {
        actionLabel: "Browse server files",
        retryFn: () => loadFileBrowserDirectory(dirPath, fallbackToDefault),
        isMutation: false
    });
    if (seq !== fileBrowserState.requestSeq) return false;
    if (!res.ok) {
        if (fallbackToDefault && dirPath) {
            return loadFileBrowserDirectory("", false);
        }
        if (!res.networkError) {
            setFileBrowserError(formatApiErrorMessage(res.data, res.status));
        }
        return false;
    }
    fileBrowserState.currentDir = res.data.currentDir || "";
    fileBrowserState.parentDir = res.data.parentDir || null;
    fileBrowserState.baseDir = res.data.baseDir || null;
    fileBrowserState.homeDir = res.data.homeDir || null;
    if (els.fileBrowserDirInput) els.fileBrowserDirInput.value = fileBrowserState.currentDir;
    if (els.fileBrowserUpBtn) els.fileBrowserUpBtn.disabled = !fileBrowserState.parentDir;
    renderFileBrowserEntries(res.data.entries || []);
    return true;
}

export async function openFilePathBrowser() {
    if (!els.fileBrowserModal) return;
    setFileBrowserError("");
    els.fileBrowserModal.classList.remove("hidden");
    const initial = (els.filePath?.value || "").trim();
    await loadFileBrowserDirectory(initial, Boolean(initial));
}

export function setFileError(msg = "") {
    if (!els.fileError) return;
    if (!msg) {
        els.fileError.textContent = "";
        els.fileError.classList.add("hidden");
    } else {
        els.fileError.textContent = msg;
        els.fileError.classList.remove("hidden");
    }
}

export function openFileModal(fileSummary = null) {
    if (!els.fileModal) return;
    const editing = Boolean(fileSummary && fileSummary.id);
    state.fileEditingId = editing ? fileSummary.id : null;
    state.fileEditingFormat = editing ? (fileSummary.format || fileSummary.configuredFormat || null) : null;
    state.fileUploadPayload = null;

    if (els.fileModalTitle) {
        els.fileModalTitle.textContent = editing
            ? `Edit File Datasource · file:${fileSummary.id}`
            : "Add File Datasource";
    }
    if (els.fileRenameWrap) els.fileRenameWrap.classList.toggle("hidden", !editing);
    if (els.fileRenameInput) els.fileRenameInput.value = editing ? fileSummary.id : "";
    if (els.fileId) {
        els.fileId.value = editing ? fileSummary.id : "";
        els.fileId.disabled = editing;
    }
    if (els.fileFormat) els.fileFormat.value = editing ? (fileSummary.configuredFormat || "AUTO") : "AUTO";
    if (els.filePath) els.filePath.value = editing ? (fileSummary.filePath || "") : "";
    if (els.fileUploadInput) els.fileUploadInput.value = "";
    fileSheetProbeState.seq++;
    fileSheetProbeState.sheets = [];
    fileSheetProbeState.modeTouched = false;
    fileSheetProbeState.lastTargetKey = null;
    fileSheetProbeState.offsetsDraft = {};
    fileSheetProbeState.editingSingleSheet = editing ? (fileSummary.sheetName || null) : null;
    fileSheetProbeState.fallbackStartRow = editing && fileSummary.startRow != null ? fileSummary.startRow : null;
    fileSheetProbeState.fallbackStartColumn = editing && fileSummary.startColumn != null ? fileSummary.startColumn : null;
    fileSheetProbeState.fallbackHasHeader = editing ? (fileSummary.hasHeader !== false) : true;
    if (editing && fileSummary.sheetOffsets && typeof fileSummary.sheetOffsets === "object") {
        for (const [tab, off] of Object.entries(fileSummary.sheetOffsets)) {
            if (!off || typeof off !== "object") continue;
            fileSheetProbeState.offsetsDraft[tab] = {
                startRow: off.startRow != null ? String(off.startRow) : "",
                startColumn: off.startColumn != null ? String(off.startColumn) : "",
                hasHeader: (off.hasHeader !== null && off.hasHeader !== undefined)
                    ? Boolean(off.hasHeader)
                    : fileSheetProbeState.fallbackHasHeader
            };
        }
    }
    if (els.fileSheetMode) els.fileSheetMode.value = "WORKBOOK";
    if (els.fileSheetOffsetsList) els.fileSheetOffsetsList.innerHTML = "";
    if (els.fileStartRow) {
        els.fileStartRow.value = editing && fileSummary.startRow != null ? String(fileSummary.startRow) : "";
    }
    if (els.fileStartCol) {
        els.fileStartCol.value = editing && fileSummary.startColumn != null ? String(fileSummary.startColumn) : "";
    }
    if (els.fileExcelSheetsWrap) els.fileExcelSheetsWrap.classList.add("hidden");
    if (editing && !fileSummary.sheetName && Array.isArray(fileSummary.tables) && fileSummary.tables.length > 1
            && (fileSummary.format === "XLS" || fileSummary.format === "XLSX")) {
        fileSheetProbeState.sheets = [...fileSummary.tables];
        if (els.fileSheetsDetectedHint) {
            els.fileSheetsDetectedHint.textContent = `Detected ${fileSheetProbeState.sheets.length} tabs: ${fileSheetProbeState.sheets.join(", ")}`;
        }
        renderFileSheetOffsetsList(fileSheetProbeState.sheets);
    }
    if (els.fileTxtMode) {
        els.fileTxtMode.value = editing && fileSummary.txtMode === "TEXT" ? "TEXT" : "ROWS";
    }
    if (els.fileCreateWrap) els.fileCreateWrap.classList.toggle("hidden", editing);
    if (els.fileCreateMissing) els.fileCreateMissing.checked = false;
    if (els.fileCreateFields) els.fileCreateFields.classList.add("hidden");
    if (els.fileInitColumns) els.fileInitColumns.value = "";
    if (els.fileInitSheet) els.fileInitSheet.value = "";
    if (els.filePkCol) els.filePkCol.value = editing ? (fileSummary.primaryKeyColumn || "") : "";
    if (els.fileTableName) els.fileTableName.value = editing ? (fileSummary.tableName || "") : "";
    if (els.fileDelimiter) {
        els.fileDelimiter.value = editing && fileSummary.delimiter ? (fileSummary.delimiter === "\t" ? "\\t" : fileSummary.delimiter) : ",";
    }
    if (els.fileCharset) els.fileCharset.value = editing ? (fileSummary.charset || "UTF-8") : "UTF-8";
    if (els.fileDescription) els.fileDescription.value = editing ? (fileSummary.description || "") : "";
    if (els.fileReadonly) {
        els.fileReadonly.checked = editing ? Boolean(fileSummary.configuredReadOnly ?? fileSummary.readOnly) : false;
    }
    if (els.fileHasHeader) {
        els.fileHasHeader.checked = editing ? (fileSummary.hasHeader !== false) : true;
    }
    if (els.fileDeleteBtn) els.fileDeleteBtn.classList.toggle("hidden", !editing);
    if (els.fileSubmit) els.fileSubmit.textContent = editing ? "Save Changes" : "Add File Datasource";
    syncFileFormatFieldsUi();
    setFileError("");
    openWorkspacePanel(els.fileModal);
    if (editing && !fileSummary.sheetName && (fileSummary.format === "XLS" || fileSummary.format === "XLSX")) {
        void probeFileSheetsForModal();
    }
}

export async function submitFileModal() {
    setFileError("");
    const id = (state.fileEditingId || els.fileId?.value || "").trim().replace(/^file:/i, "");
    const filePath = (els.filePath?.value || "").trim();
    const format = (els.fileFormat?.value || "AUTO").trim();
    const readOnly = Boolean(els.fileReadonly?.checked);
    const hasHeader = els.fileHasHeader ? Boolean(els.fileHasHeader.checked) : true;
    const delimiter = els.fileDelimiter?.value || ",";
    const charset = (els.fileCharset?.value || "UTF-8").trim();
    const primaryKeyColumn = (els.filePkCol?.value || "").trim();
    const tableName = (els.fileTableName?.value || "").trim();
    const description = (els.fileDescription?.value || "").trim();
    const txtMode = isTxtFormatInModal() ? (els.fileTxtMode?.value || "ROWS") : null;
    const editingId = state.fileEditingId;
    const createIfMissing = !editingId && Boolean(els.fileCreateMissing?.checked);
    const isExcel = isExcelFormatInModal();

    if (!id) {
        setFileError("Datasource ID is required.");
        return;
    }
    if (!filePath && !state.fileUploadPayload) {
        setFileError("Provide a file path or choose a local .csv/.txt/.xls/.xlsx file to upload.");
        return;
    }

    const body = {
        id,
        filePath: filePath || null,
        format,
        readOnly,
        hasHeader,
        delimiter,
        charset: charset || "UTF-8",
        primaryKeyColumn: primaryKeyColumn || null,
        tableName: tableName || null,
        txtMode,
        description: description || null
    };
    if (state.fileUploadPayload) {
        body.fileName = state.fileUploadPayload.fileName;
        body.contentBase64 = state.fileUploadPayload.contentBase64;
    }
    let preProbeStartRow = null;
    let preProbeStartCol = null;
    if (!editingId && isExcel && fileSheetProbeState.sheets.length === 0) {
        try {
            preProbeStartRow = parseOptionalStartRow(els.fileStartRow?.value, "Start row");
            preProbeStartCol = parseOptionalStartColumn(els.fileStartCol?.value, "Start column");
        } catch (err) {
            setFileError(err.message || String(err));
            return;
        }
    }

    if (createIfMissing) {
        body.createIfMissing = true;
        const rawCols = (els.fileInitColumns?.value || "").trim();
        if (rawCols) {
            body.columns = rawCols.split(",").map(c => c.trim()).filter(Boolean);
        }
        const sheetName = (els.fileInitSheet?.value || "").trim();
        if (sheetName) {
            body.sheetName = sheetName;
        }
    } else if (!editingId) {
        let sheets = fileSheetProbeState.sheets;
        if (sheets.length === 0 && isExcel) {
            sheets = await probeFileSheetsForModal();
        }
        if (sheets.length > 1) {
            const mode = els.fileSheetMode?.value || "WORKBOOK";
            if (mode === "SPLIT") {
                body.splitSheets = true;
            } else if (mode === "SINGLE") {
                const chosenSheet = els.fileSheetSelect?.value || sheets[0];
                if (chosenSheet) {
                    body.sheetName = chosenSheet;
                }
            }
        }
    }

    if (isExcel) {
        const showPerTabOffsets = els.fileSheetOffsetsWrap && !els.fileSheetOffsetsWrap.classList.contains("hidden");
        try {
            if (showPerTabOffsets) {
                captureCurrentFileSheetOffsetsDraft();
                const tabConfigs = [];
                const rows = els.fileSheetOffsetsList?.querySelectorAll(".file-sheet-offset-row") || [];
                for (const row of rows) {
                    const tab = row.dataset.sheetName;
                    if (!tab) continue;
                    const sRow = parseOptionalStartRow(
                        row.querySelector("input[data-field='startRow']")?.value,
                        `Tab '${tab}' start row`);
                    const sCol = parseOptionalStartColumn(
                        row.querySelector("input[data-field='startColumn']")?.value,
                        `Tab '${tab}' start column`);
                    const hasHdrEl = row.querySelector("input[data-field='hasHeader']");
                    const sHdr = hasHdrEl ? Boolean(hasHdrEl.checked) : true;
                    tabConfigs.push({ tab, sRow, sCol, sHdr });
                }
                const allSameHasHeader = tabConfigs.length > 0 && tabConfigs.every(t => t.sHdr === tabConfigs[0].sHdr);
                if (allSameHasHeader) {
                    body.hasHeader = tabConfigs[0].sHdr;
                } else {
                    body.hasHeader = true;
                }
                const parsedOffsets = {};
                for (const t of tabConfigs) {
                    const entry = {};
                    if (t.sRow !== null) entry.startRow = t.sRow;
                    if (t.sCol !== null) entry.startColumn = t.sCol;
                    if (!allSameHasHeader) {
                        entry.hasHeader = t.sHdr;
                    }
                    if (Object.keys(entry).length > 0) {
                        parsedOffsets[t.tab] = entry;
                    }
                }
                body.sheetOffsets = Object.keys(parsedOffsets).length > 0 ? parsedOffsets : null;
                body.startRow = body.sheetOffsets ? null : preProbeStartRow;
                body.startColumn = body.sheetOffsets ? null : preProbeStartCol;
            } else {
                body.startRow = parseOptionalStartRow(els.fileStartRow?.value, "Start row");
                body.startColumn = parseOptionalStartColumn(els.fileStartCol?.value, "Start column");
                body.sheetOffsets = null;
            }
        } catch (err) {
            setFileError(err.message || String(err));
            return;
        }
    }

    const res = editingId
        ? await apiJson(`/api/v1/files/${encodeURIComponent(editingId)}`, {
            method: "PATCH",
            body: JSON.stringify(body),
            actionLabel: `Update file:${editingId}`,
            retryFn: () => submitFileModal(),
            isMutation: true
        })
        : await apiJson("/api/v1/files", {
            method: "POST",
            body: JSON.stringify(body),
            actionLabel: `Add file:${id}`,
            retryFn: () => submitFileModal(),
            isMutation: true
        });

    if (!res.ok) {
        setFileError(formatApiErrorMessage(res.data, res.status));
        return;
    }

    state.fileUploadPayload = null;
    closeWorkspacePanel(els.fileModal);
    await loadCellInfo({ autoOpenDefault: false });
    const createdList = (res.data?.splitSheets && Array.isArray(res.data?.fileDatasources))
        ? res.data.fileDatasources
        : null;
    const targetId = createdList && createdList.length > 0 ? createdList[0].id : (res.data?.id || id);
    const saved = (state.cellInfo?.fileDatasources || []).find(f => f.id === targetId);
    if (saved && Array.isArray(saved.tables) && saved.tables.length > 0) {
        const targetTable = (editingId && state.activeView?.kind === "file" && state.activeView.id === editingId && saved.tables.includes(state.activeView.table))
            ? state.activeView.table
            : saved.tables[0];
        await openFileTable(saved, targetTable);
    }
    if (createdList && createdList.length > 1) {
        const names = createdList.map(d => d.datasourceId || `file:${d.id}`).join(", ");
        showBanner("ok", `Added ${createdList.length} file datasources: ${names}.`);
    } else {
        showBanner("ok", `${editingId ? "Updated" : "Added"} file datasource file:${targetId}.`);
    }
}

export async function renameFileDatasource() {
    const id = state.fileEditingId;
    if (!id) return;
    const newId = (els.fileRenameInput?.value || "").trim().replace(/^file:/i, "");
    setFileError("");
    if (!newId) {
        setFileError("Enter a new file datasource ID before renaming.");
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "file" && state.activeView.id === id;
    const prevTable = state.activeView?.table || null;
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/files/${encodeURIComponent(id)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename file:${id} to file:${newId}`,
        retryFn: () => renameFileDatasource(),
        isMutation: true
    }));
    if (!res.ok) {
        setFileError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["file"], id, finalId);
    closeWorkspacePanel(els.fileModal);
    await loadCellInfo({ autoOpenDefault: !wasActive });
    if (wasActive) {
        const updated = (state.cellInfo?.fileDatasources || []).find(f => f.id === finalId);
        if (updated) {
            const targetTable = prevTable || (updated.tables || [])[0];
            if (targetTable) await openFileTable(updated, targetTable);
        }
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed file datasource 'file:${id}' to 'file:${finalId}' (${refsTotal} internal reference(s) updated).`);
}

export async function deleteFileDatasource() {
    const id = state.fileEditingId;
    if (!id) return;
    if (!confirmDestructiveAction(`Unmount file datasource 'file:${id}' from this Datasheet?`)) {
        return;
    }
    setFileError("");
    const res = await apiJson(`/api/v1/files/${encodeURIComponent(id)}`, {
        method: "DELETE",
        actionLabel: `Unmount file:${id}`,
        retryFn: () => deleteFileDatasource(),
        isMutation: true
    });
    if (!res.ok) {
        setFileError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    closeWorkspacePanel(els.fileModal);
    const wasActive = state.activeView && state.activeView.kind === "file" && state.activeView.id === id;
    if (wasActive) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadCellInfo({ autoOpenDefault: false });
    showBanner("ok", `Unmounted file datasource file:${id}.`);
}

export function wireFileModalEvents() {
    // CSV, Excel & Text File Datasource panel events
    if (els.fileModalClose) els.fileModalClose.addEventListener("click", () => closeWorkspacePanel(els.fileModal));
    if (els.fileSubmit) els.fileSubmit.addEventListener("click", () => void submitFileModal());
    if (els.fileRenameBtn) els.fileRenameBtn.addEventListener("click", () => void renameFileDatasource());
    if (els.fileDeleteBtn) els.fileDeleteBtn.addEventListener("click", () => void deleteFileDatasource());
    if (els.fileChoosePathBtn) els.fileChoosePathBtn.addEventListener("click", () => void openFilePathBrowser());
    if (els.filePath) {
        els.filePath.addEventListener("input", () => {
            fileSheetProbeState.modeTouched = false;
            syncFileFormatFieldsUi();
            scheduleFileSheetProbe();
        });
        els.filePath.addEventListener("change", () => {
            syncFileFormatFieldsUi();
            void probeFileSheetsForModal();
        });
    }
    if (els.fileFormat) {
        els.fileFormat.addEventListener("change", () => {
            syncFileFormatFieldsUi();
            void probeFileSheetsForModal();
        });
    }
    if (els.txtModeRowsBtn) {
        els.txtModeRowsBtn.addEventListener("click", () => void switchActiveTxtViewMode("ROWS"));
    }
    if (els.txtModeTextBtn) {
        els.txtModeTextBtn.addEventListener("click", () => void switchActiveTxtViewMode("TEXT"));
    }
    if (els.fileSheetMode) {
        els.fileSheetMode.addEventListener("change", () => {
            fileSheetProbeState.modeTouched = true;
            syncFileExcelSheetModeUi();
        });
    }
    if (els.fileBrowserClose) els.fileBrowserClose.addEventListener("click", () => els.fileBrowserModal?.classList.add("hidden"));
    if (els.fileBrowserGoBtn) {
        els.fileBrowserGoBtn.addEventListener("click", () => void loadFileBrowserDirectory((els.fileBrowserDirInput?.value || "").trim()));
    }
    if (els.fileBrowserDirInput) {
        els.fileBrowserDirInput.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                e.preventDefault();
                void loadFileBrowserDirectory((els.fileBrowserDirInput?.value || "").trim());
            }
        });
    }
    if (els.fileBrowserUpBtn) {
        els.fileBrowserUpBtn.addEventListener("click", () => {
            if (fileBrowserState.parentDir) void loadFileBrowserDirectory(fileBrowserState.parentDir);
        });
    }
    if (els.fileBrowserBaseBtn) {
        els.fileBrowserBaseBtn.addEventListener("click", () => {
            void loadFileBrowserDirectory(fileBrowserState.baseDir || "");
        });
    }
    if (els.fileBrowserHomeBtn) {
        els.fileBrowserHomeBtn.addEventListener("click", () => {
            void loadFileBrowserDirectory(fileBrowserState.homeDir || "~");
        });
    }
    if (els.fileBrowserSelectBtn) {
        els.fileBrowserSelectBtn.addEventListener("click", () => {
            if (fileBrowserState.selectedEntry) {
                applySelectedFileBrowserEntry(fileBrowserState.selectedEntry);
            }
        });
    }
    if (els.fileCreateMissing) {
        els.fileCreateMissing.addEventListener("change", () => {
            syncFileFormatFieldsUi();
            void probeFileSheetsForModal();
        });
    }
    if (els.fileUploadInput) {
        els.fileUploadInput.addEventListener("change", () => {
            const file = els.fileUploadInput.files && els.fileUploadInput.files[0];
            if (!file) {
                state.fileUploadPayload = null;
                syncFileFormatFieldsUi();
                void probeFileSheetsForModal();
                return;
            }
            const reader = new FileReader();
            reader.onload = () => {
                const result = typeof reader.result === "string" ? reader.result : "";
                const commaIdx = result.indexOf(",");
                const base64 = commaIdx >= 0 ? result.slice(commaIdx + 1) : result;
                state.fileUploadPayload = { fileName: file.name, contentBase64: base64 };
                if (els.filePath && !els.filePath.value.trim()) {
                    els.filePath.value = `files/${file.name}`;
                }
                if (els.fileId && !els.fileId.disabled && !els.fileId.value.trim()) {
                    els.fileId.value = suggestFileIdFromName(file.name);
                }
                fileSheetProbeState.modeTouched = false;
                syncFileFormatFieldsUi();
                void probeFileSheetsForModal();
            };
            reader.readAsDataURL(file);
        });
    }
}
