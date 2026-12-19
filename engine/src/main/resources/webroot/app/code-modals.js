import { controllers } from "./controllers.js";
import { TEXT_CELL_HEIGHT_STORAGE_KEY, TEXT_CELL_MODAL_MIN_H, TEXT_CELL_MODAL_MIN_W, TEXT_CELL_WIDTH_STORAGE_KEY } from "./constants.js";
import { readStorage, writeStorage } from "./storage.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { formatApiErrorMessage, getActiveDatasourceId, isTextCellModalOpen, showBanner } from "./utils.js";
import { apiJson } from "./api.js";
import { getProcessedRows, isEditableView, updateGridStats } from "./grid-model.js";
import { applyStringValueToCellInput, closeLookupDropdown } from "./grid-lookups.js";
import { syncTrailingBlankRowDom, updateCommitButton } from "./grid-mutations.js";
import { openEndpointsGrid, openGitTable } from "./views-loader.js";
import { loadCellInfo } from "./sidebar.js";
import { createToolbarCodeEditor, langFromPath } from "./cm-toolbar.js";

/** @type {any} */
let modalCodeEditor = null;

function ensureModalCodeEditor() {
    if (modalCodeEditor) return modalCodeEditor;
    if (!els.modalCodeEditorHost) return null;
    modalCodeEditor = createToolbarCodeEditor(els.modalCodeEditorHost, els.modalCodeEditorToolbar, {
        contentId: "modal-code-editor",
        ariaLabel: "Code and JSON editor",
        onSave: () => {
            if (!modalCodeEditor.isReadOnly()) {
                void handleModalSave();
            }
        }
    });
    return modalCodeEditor;
}

function setModalCodeContent(text, { language = "plain", readOnly = false } = {}) {
    const editor = ensureModalCodeEditor();
    if (!editor) return;
    editor.setLanguage(language);
    editor.setReadOnly(Boolean(readOnly));
    editor.setValue(text ?? "", { preserveHistory: false });
}

function getModalCodeValue() {
    return modalCodeEditor ? modalCodeEditor.getValue() : "";
}

export function openGitEditor(filePath, content) {
    state.modalMode = "git";
    state.modalContext = { repo: state.activeView.id, path: filePath };
    els.modalFilePath.textContent = `${state.activeView.id} :: ${filePath}`;
    setModalCodeContent(content, { language: langFromPath(filePath), readOnly: false });
    els.modalCommitMsg.classList.remove("hidden");
    els.modalCommitMsg.value = `Update ${filePath} via Datasheet Grid`;
    els.modalCommitBtn.textContent = "Commit to Git";
    els.modalCommitBtn.classList.remove("hidden");
    openWorkspacePanel(els.codeModal);
}

export async function openGitFileEditorByPath(repoName, filePath, initialContent = null) {
    if (!repoName || !filePath) {
        showBanner("error", "Git repo and source file path are required.");
        return false;
    }
    let content = initialContent;
    if (content == null) {
        const res = await apiJson(`/api/v1/logic/repos/${encodeURIComponent(repoName)}/files`, {
            actionLabel: `Open ${repoName}/${filePath}`,
            isMutation: false
        });
        const rows = Array.isArray(res.data?.rows) ? res.data.rows : (Array.isArray(res.data) ? res.data : []);
        const match = rows.find(r => String(r?.path || "") === String(filePath));
        content = match && typeof match.content === "string" ? match.content : "";
    }
    state.modalMode = "git";
    state.modalContext = { repo: repoName, path: filePath };
    els.modalFilePath.textContent = `${repoName} :: ${filePath}`;
    setModalCodeContent(content, { language: langFromPath(filePath), readOnly: false });
    els.modalCommitMsg.classList.remove("hidden");
    els.modalCommitMsg.value = `Update ${filePath} via Datasheet Form Editor`;
    els.modalCommitBtn.textContent = "Commit to Git";
    els.modalCommitBtn.classList.remove("hidden");
    openWorkspacePanel(els.codeModal);
    return true;
}

export function openJsonCellModal(pkVal, col, val, td, chip, pendingInsert = null) {
    state.modalMode = "json-cell";
    state.modalContext = { pkVal, col, td, chip, pendingInsert };
    const editable = pendingInsert ? true : (col.editable && isEditableView() && pkVal !== null);
    els.modalFilePath.textContent = pendingInsert
        ? `${col.name} (JSON · New Row)`
        : `${col.name} (JSON · Row ${pkVal ?? "-"})`;
    setModalCodeContent(
        val == null ? "{}" : (typeof val === "string" ? val : JSON.stringify(val, null, 2)),
        { language: "json", readOnly: !editable }
    );
    els.modalCommitMsg.classList.add("hidden");
    els.modalCommitBtn.textContent = "Stage JSON Edit";
    els.modalCommitBtn.classList.toggle("hidden", !editable);
    openWorkspacePanel(els.codeModal);
}

export function updateTextCellModalStats() {
    if (!els.textCellStats || !els.textCellTextarea) return;
    const current = els.textCellTextarea.value || "";
    const lineCount = current.length === 0 ? 0 : current.split(/\r?\n/).length;
    const chars = current.length;
    const ctx = state.textCellContext;
    const dirty = Boolean(ctx && !ctx.readOnly && current !== (ctx.initialValue ?? ""));
    els.textCellStats.textContent = `${lineCount} line${lineCount === 1 ? "" : "s"} · ${chars} chars${dirty ? " · Modified" : ""}`;
}

let suppressTextCellBackdropClose = false;

export function clampTextCellModalWidth(w) {
    const maxW = Math.max(TEXT_CELL_MODAL_MIN_W, Math.floor(window.innerWidth * 0.96));
    return Math.round(Math.max(TEXT_CELL_MODAL_MIN_W, Math.min(maxW, Number(w) || 0)));
}

export function clampTextCellModalHeight(h) {
    const maxH = Math.max(TEXT_CELL_MODAL_MIN_H, Math.floor(window.innerHeight * 0.94));
    return Math.round(Math.max(TEXT_CELL_MODAL_MIN_H, Math.min(maxH, Number(h) || 0)));
}

export function applyTextCellModalSize(widthPx, heightPx, { persist = false } = {}) {
    const card = els.textCellModalCard;
    if (!card) return;
    if (widthPx != null) {
        const w = clampTextCellModalWidth(widthPx);
        card.style.width = `${w}px`;
        if (persist) writeStorage(TEXT_CELL_WIDTH_STORAGE_KEY, String(w));
    }
    if (heightPx != null) {
        const h = clampTextCellModalHeight(heightPx);
        card.style.height = `${h}px`;
        if (persist) writeStorage(TEXT_CELL_HEIGHT_STORAGE_KEY, String(h));
    }
    if (isTextCellModalOpen()) {
        controllers.textCellEditor.syncHighlightBoxSize();
        controllers.textCellEditor.renderGutter();
    }
}

export function restoreTextCellModalSize() {
    const card = els.textCellModalCard;
    if (!card) return;
    const savedW = Number(readStorage(TEXT_CELL_WIDTH_STORAGE_KEY, ""));
    const savedH = Number(readStorage(TEXT_CELL_HEIGHT_STORAGE_KEY, ""));
    card.style.width = Number.isFinite(savedW) && savedW > 0 ? `${clampTextCellModalWidth(savedW)}px` : "";
    card.style.height = Number.isFinite(savedH) && savedH > 0 ? `${clampTextCellModalHeight(savedH)}px` : "";
}

export function resetTextCellModalSize() {
    const card = els.textCellModalCard;
    if (!card) return;
    card.style.width = "";
    card.style.height = "";
    writeStorage(TEXT_CELL_WIDTH_STORAGE_KEY, "");
    writeStorage(TEXT_CELL_HEIGHT_STORAGE_KEY, "");
    if (isTextCellModalOpen()) {
        controllers.textCellEditor.syncHighlightBoxSize();
        controllers.textCellEditor.renderGutter();
    }
}

export function openTextCellModal({ pkVal = null, col, pendingInsert = null, value = "", originalValue = "", readOnly = false, td = null, input = null, title = null, footerHint = null, onApply = null }) {
    if (!els.textCellModal || !els.textCellTextarea) return;
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    restoreTextCellModalSize();
    const initialValue = value == null ? "" : String(value);
    const effectiveRo = Boolean(readOnly);
    state.textCellContext = {
        pkVal,
        col,
        pendingInsert,
        initialValue,
        originalValue: originalValue == null ? "" : String(originalValue),
        readOnly: effectiveRo,
        td,
        input,
        onApply: typeof onApply === "function" ? onApply : null
    };
    const typeLabel = col?.customType ? `${col.customType} (${col.datasheetType})` : (col?.datasheetType || "STRING");
    const rowLabel = pendingInsert ? "New Row" : `Row ${pkVal ?? "-"}`;
    if (els.textCellModalTitle) {
        els.textCellModalTitle.textContent = title || (effectiveRo
            ? `${col?.name || "String"} (${typeLabel} · ${rowLabel} · Read-Only)`
            : `${col?.name || "String"} (${typeLabel} · ${rowLabel})`);
    }
    if (els.textCellApplyBtn) {
        els.textCellApplyBtn.classList.toggle("hidden", effectiveRo);
    }
    if (els.textCellCancelBtn) {
        els.textCellCancelBtn.textContent = effectiveRo ? "Close" : "Cancel";
    }
    if (els.textCellFooterHint) {
        els.textCellFooterHint.textContent = footerHint || (effectiveRo
            ? "Read-only string inspection (Find, Go to Line, Copy & Download available)."
            : "Stages edit into the grid cell (Cmd/Ctrl+S to apply).");
    }
    els.textCellModal.classList.remove("hidden");
    controllers.textCellEditor.load(initialValue);
    updateTextCellModalStats();
    window.requestAnimationFrame(() => {
        if (isTextCellModalOpen()) {
            controllers.textCellEditor.syncControls();
            els.textCellTextarea.focus();
        }
    });
}

export function closeTextCellModal({ restoreFocus = true } = {}) {
    if (!els.textCellModal) return;
    const prevInput = state.textCellContext?.input;
    els.textCellModal.classList.add("hidden");
    controllers.textCellEditor.clear();
    state.textCellContext = null;
    if (restoreFocus && prevInput && prevInput.isConnected) {
        prevInput.focus();
    }
}

export function applyTextCellModalEdit() {
    const ctx = state.textCellContext;
    if (!ctx || ctx.readOnly || !els.textCellTextarea) return;
    const nextVal = els.textCellTextarea.value;
    if (typeof ctx.onApply === "function") {
        ctx.onApply(nextVal);
        closeTextCellModal({ restoreFocus: true });
        return;
    }
    const { pkVal, col, pendingInsert, originalValue, td, input } = ctx;
    if (pendingInsert) {
        pendingInsert.values[col.name] = nextVal;
        if (nextVal !== "") {
            pendingInsert.touched.add(col.name);
        } else {
            pendingInsert.touched.delete(col.name);
        }
        if (td && td.isConnected) {
            td.classList.toggle("dirty", nextVal !== "");
        }
        if (input && input.isConnected) {
            applyStringValueToCellInput(input, nextVal, col);
        }
        updateCommitButton();
        updateGridStats(getProcessedRows());
        syncTrailingBlankRowDom(pendingInsert);
    } else {
        const key = `${pkVal}::${col.name}`;
        if (nextVal === originalValue) {
            state.dirtyEdits.delete(key);
            if (td && td.isConnected) {
                td.classList.remove("dirty");
            }
        } else {
            state.dirtyEdits.set(key, { pk: pkVal, col: col.name, value: nextVal });
            if (td && td.isConnected) {
                td.classList.add("dirty");
            }
        }
        if (input && input.isConnected) {
            applyStringValueToCellInput(input, nextVal, col);
        }
        updateCommitButton();
        updateGridStats(getProcessedRows());
    }
    closeTextCellModal({ restoreFocus: true });
}

export async function openOpenApiModal() {
    const res = await apiJson("/api/v1/endpoints/openapi.json", {
        actionLabel: "Load OpenAPI 3.1 specification",
        retryFn: () => openOpenApiModal(),
        isMutation: false
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to load OpenAPI spec: ${res.data?.error || res.status}`);
        }
        return;
    }
    state.modalMode = "openapi";
    state.modalContext = null;
    els.modalFilePath.textContent = "OpenAPI 3.1.0 Specification (/api/v1/endpoints/openapi.json)";
    setModalCodeContent(JSON.stringify(res.data, null, 2), { language: "json", readOnly: true });
    els.modalCommitMsg.classList.add("hidden");
    els.modalCommitBtn.classList.add("hidden");
    openWorkspacePanel(els.codeModal);
}

export function openNewEndpointModal() {
    state.modalMode = "new-endpoint";
    state.modalContext = null;
    els.modalFilePath.textContent = "Register New Hosted REST Endpoint";
    const activeDs = getActiveDatasourceId() || state.cellInfo?.datasources?.[0]?.id || "datasource-id";
    const activeTable = (state.activeView?.kind === "sql" && state.activeView?.table)
        ? state.activeView.table
        : "TableName";
    setModalCodeContent(JSON.stringify({
        endpointId: "ep-example",
        method: "GET",
        pathTemplate: "/items/:id",
        handlerKind: "SQL",
        datasourceId: activeDs,
        sqlTemplate: `SELECT * FROM ${activeTable} WHERE id = :id`,
        description: `Query ${activeTable} by id`
    }, null, 2), { language: "json", readOnly: false });
    els.modalCommitMsg.classList.add("hidden");
    els.modalCommitBtn.textContent = "Register Endpoint";
    els.modalCommitBtn.classList.remove("hidden");
    openWorkspacePanel(els.codeModal);
}

export async function handleModalSave() {
    if (state.modalMode === "git") {
        const { repo, path } = state.modalContext;
        const encodedPath = path.split("/").map(encodeURIComponent).join("/");
        const res = await apiJson(`/api/v1/logic/repos/${encodeURIComponent(repo)}/files/${encodedPath}`, {
            method: "PUT",
            body: JSON.stringify({
                content: getModalCodeValue(),
                message: els.modalCommitMsg.value
            }),
            actionLabel: `Commit ${path} to Git`,
            retryFn: () => handleModalSave(),
            isMutation: true
        });
        if (!res.ok) {
            if (!res.networkError) {
                showBanner("error", `Git commit failed: ${formatApiErrorMessage(res.data, res.status)}`);
            }
            return;
        }
        closeWorkspacePanel(els.codeModal);
        await loadCellInfo();
        await openGitTable(repo, "Source_Files");
        const extra = res.data.endpointsReloaded != null ? ` (hot-reloaded ${res.data.endpointsReloaded} endpoints)` : "";
        showBanner("ok", `Committed ${path} -> ${res.data.commitHash.slice(0, 8)}${extra}`);
    } else if (state.modalMode === "json-cell") {
        const { pkVal, col, td, chip, pendingInsert } = state.modalContext;
        try {
            const parsed = JSON.parse(getModalCodeValue());
            if (pendingInsert) {
                pendingInsert.values[col.name] = parsed;
                pendingInsert.touched.add(col.name);
            } else {
                const key = `${pkVal}::${col.name}`;
                state.dirtyEdits.set(key, { pk: pkVal, col: col.name, value: parsed });
            }
            td.classList.add("dirty");
            const summary = JSON.stringify(parsed);
            chip.textContent = summary.length > 60 ? summary.slice(0, 60) + "…" : summary;
            updateCommitButton();
            updateGridStats(getProcessedRows());
            if (pendingInsert) {
                syncTrailingBlankRowDom(pendingInsert);
            }
            closeWorkspacePanel(els.codeModal);
        } catch (err) {
            showBanner("error", `Invalid JSON: ${err.message}`);
        }
    } else if (state.modalMode === "new-endpoint") {
        try {
            const payload = JSON.parse(getModalCodeValue());
            const res = await apiJson("/api/v1/endpoints", {
                method: "POST",
                body: JSON.stringify(payload),
                actionLabel: "Register hosted endpoint",
                retryFn: () => handleModalSave(),
                isMutation: true
            });
            if (!res.ok) {
                if (!res.networkError) {
                    showBanner("error", `Failed to register endpoint: ${formatApiErrorMessage(res.data, res.status)}`);
                }
                return;
            }
            closeWorkspacePanel(els.codeModal);
            await loadCellInfo();
            await openEndpointsGrid();
            showBanner("ok", `Registered hosted endpoint ${res.data.method} ${res.data.pathTemplate}`);
        } catch (err) {
            showBanner("error", `Invalid endpoint JSON: ${err.message}`);
        }
    }
}

export function wireCodeModalsEvents() {
    // Code / JSON / OpenAPI / Endpoint modal events
    els.modalClose.addEventListener("click", () => closeWorkspacePanel(els.codeModal));
    els.modalCommitBtn.addEventListener("click", handleModalSave);
    // String cell popup text editor modal events
    if (els.textCellClose) els.textCellClose.addEventListener("click", () => closeTextCellModal());
    if (els.textCellCancelBtn) els.textCellCancelBtn.addEventListener("click", () => closeTextCellModal());
    if (els.textCellApplyBtn) els.textCellApplyBtn.addEventListener("click", () => applyTextCellModalEdit());
    if (els.textCellModal) {
        els.textCellModal.addEventListener("click", (e) => {
            if (suppressTextCellBackdropClose) return;
            if (e.target === els.textCellModal) closeTextCellModal();
        });
    }
    if (els.textCellModalCard) {
        els.textCellModalCard.querySelectorAll("[data-resize-dir]").forEach((handleEl) => {
            handleEl.addEventListener("pointerdown", (e) => {
                if (e.button !== 0 || !els.textCellModalCard) return;
                const dir = handleEl.dataset.resizeDir || "";
                if (!dir) return;
                e.preventDefault();
                e.stopPropagation();
                const startX = e.clientX;
                const startY = e.clientY;
                const rect = els.textCellModalCard.getBoundingClientRect();
                const startW = rect.width;
                const startH = rect.height;
                const hasE = dir.includes("e");
                const hasW = dir.includes("w");
                const hasS = dir.includes("s");
                const hasN = dir.includes("n");
                let latestW = hasE || hasW ? startW : null;
                let latestH = hasS || hasN ? startH : null;

                suppressTextCellBackdropClose = true;
                els.textCellModal?.classList.add("is-resizing");

                const onMove = (ev) => {
                    const dx = ev.clientX - startX;
                    const dy = ev.clientY - startY;
                    if (hasE) latestW = startW + dx * 2;
                    else if (hasW) latestW = startW - dx * 2;
                    if (hasS) latestH = startH + dy * 2;
                    else if (hasN) latestH = startH - dy * 2;
                    applyTextCellModalSize(latestW, latestH, { persist: false });
                };
                const onUp = () => {
                    window.removeEventListener("pointermove", onMove);
                    window.removeEventListener("pointerup", onUp);
                    window.removeEventListener("pointercancel", onUp);
                    els.textCellModal?.classList.remove("is-resizing");
                    applyTextCellModalSize(latestW, latestH, { persist: true });
                    window.setTimeout(() => {
                        suppressTextCellBackdropClose = false;
                    }, 0);
                };
                window.addEventListener("pointermove", onMove);
                window.addEventListener("pointerup", onUp);
                window.addEventListener("pointercancel", onUp);
            });
        });
    }
    if (els.textCellResizeHandle) {
        els.textCellResizeHandle.addEventListener("dblclick", (e) => {
            e.preventDefault();
            resetTextCellModalSize();
        });
        els.textCellResizeHandle.addEventListener("keydown", (e) => {
            if (!els.textCellModalCard) return;
            const rect = els.textCellModalCard.getBoundingClientRect();
            const step = e.shiftKey ? 48 : 20;
            if (e.key === "ArrowRight") {
                e.preventDefault();
                applyTextCellModalSize(rect.width + step, null, { persist: true });
            } else if (e.key === "ArrowLeft") {
                e.preventDefault();
                applyTextCellModalSize(rect.width - step, null, { persist: true });
            } else if (e.key === "ArrowDown") {
                e.preventDefault();
                applyTextCellModalSize(null, rect.height + step, { persist: true });
            } else if (e.key === "ArrowUp") {
                e.preventDefault();
                applyTextCellModalSize(null, rect.height - step, { persist: true });
            } else if (e.key === "Enter") {
                e.preventDefault();
                resetTextCellModalSize();
            }
        });
    }
    // Resize open text cell modal on viewport resize
    window.addEventListener("resize", () => {
            if (isTextCellModalOpen() && els.textCellModalCard) {
                const w = els.textCellModalCard.style.width ? parseFloat(els.textCellModalCard.style.width) : null;
                const h = els.textCellModalCard.style.height ? parseFloat(els.textCellModalCard.style.height) : null;
                if (w != null || h != null) {
                    applyTextCellModalSize(w, h, { persist: false });
                }
            }
    });
}
