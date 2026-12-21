import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { confirmDestructiveAction, copyText, escapeHtml, showBanner } from "./utils.js";
import { apiJson } from "./api.js";
import { saveCurrentViewState } from "./view-state.js";
import { clearWorkspaceGrid, loadCellInfo } from "./sidebar.js";
import { resetSqlSessionCache } from "./sql-sessions.js";
import { actions as appActions } from "./actions.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";

/** @type {any} */
let dsWsImportEditor = null;

function ensureDsWsImportEditor() {
    if (dsWsImportEditor) return dsWsImportEditor;
    if (!els.dsWsImportJson) return null;
    dsWsImportEditor = upgradeTextareaToCodeEditor(els.dsWsImportJson, {
        language: "json",
        onOpenWorkbench: (ed) => {
            void appActions.openCodeBufferInWorkbench?.({
                title: "Datasheet Manifest JSON",
                content: ed.getValue(),
                language: "json",
                saveLabel: "Apply Manifest",
                returnPanelEl: els.datasheetModal,
                onSave: (next) => {
                    setDsWsImportValue(next);
                    return true;
                }
            });
        }
    });
    return dsWsImportEditor;
}

function getDsWsImportValue() {
    const ed = ensureDsWsImportEditor();
    return ed ? ed.getValue() : (els.dsWsImportJson?.value || "");
}

function setDsWsImportValue(val) {
    const ed = ensureDsWsImportEditor();
    if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
    else if (els.dsWsImportJson) els.dsWsImportJson.value = String(val ?? "");
}

export function switchDsWsTab(tab) {
    state.dsWsTab = tab;
    const isWs = tab === "workspaces";
    const isCreate = tab === "create";
    const isImport = tab === "import";
    if (els.dsWsTabBtnWorkspaces) els.dsWsTabBtnWorkspaces.classList.toggle("active", isWs);
    if (els.dsWsTabBtnCreate) els.dsWsTabBtnCreate.classList.toggle("active", isCreate);
    if (els.dsWsTabBtnImport) els.dsWsTabBtnImport.classList.toggle("active", isImport);
    if (els.dsWsTabWorkspaces) els.dsWsTabWorkspaces.classList.toggle("hidden", !isWs);
    if (els.dsWsTabCreate) els.dsWsTabCreate.classList.toggle("hidden", !isCreate);
    if (els.dsWsTabImport) els.dsWsTabImport.classList.toggle("hidden", !isImport);
}

export function setDsWsError(msg = "") {
    if (!els.dsWsError) return;
    if (!msg) {
        els.dsWsError.textContent = "";
        els.dsWsError.classList.add("hidden");
    } else {
        els.dsWsError.textContent = msg;
        els.dsWsError.classList.remove("hidden");
    }
}

export function renderDatasheetModalList() {
    if (!els.dsWsList) return;
    const info = state.cellInfo || {};
    const active = info.activeDatasheet || {};
    if (els.dsWsEditName) els.dsWsEditName.value = active.name || active.id || "";
    if (els.dsWsEditDesc) els.dsWsEditDesc.value = active.description || "";
    if (els.dsWsEditCodeDir) {
        els.dsWsEditCodeDir.value = active.customCodeDir || "";
        els.dsWsEditCodeDir.placeholder = active.codeDir || "<dataDir>/datasheets/<id>/code";
    }

    els.dsWsList.innerHTML = "";
    const list = info.datasheets || [];
    for (const item of list) {
        const card = document.createElement("div");
        card.className = `ws-card${item.active ? " is-active" : ""}`;
        card.dataset.datasheetId = item.id;

        const infoDiv = document.createElement("div");
        infoDiv.className = "ws-card-info";
        const titleDiv = document.createElement("div");
        titleDiv.className = "ws-card-title";
        titleDiv.innerHTML = `${escapeHtml(item.name || item.id)} <code>${escapeHtml(item.id)}</code>${item.active ? `<span class="ds-badge ok">Active</span>` : ""}`;
        infoDiv.appendChild(titleDiv);

        const wsUri = item.uri || (info.cellId ? `ds://${info.cellId}/datasheets/${item.id}` : "");
        const metaDiv = document.createElement("div");
        metaDiv.className = "ws-card-meta";
        const descPart = item.description ? ` · ${item.description}` : "";
        const uriPart = wsUri ? `<code>${escapeHtml(wsUri)}</code> · ` : "";
        const dirPart = item.dataDir ? `<br><span>dir: <code>${escapeHtml(item.dataDir)}</code></span>` : "";
        metaDiv.innerHTML = `${uriPart}${escapeHtml(`${item.sqlCount || 0} SQL · ${item.restCount || 0} REST · ${item.dsCount || 0} ds:// · ${item.derivedCount || 0} Views${descPart}`)}${dirPart}`;
        infoDiv.appendChild(metaDiv);
        card.appendChild(infoDiv);

        const actionsDiv = document.createElement("div");
        actionsDiv.className = "ws-card-actions";
        if (!item.active) {
            const actBtn = document.createElement("button");
            actBtn.type = "button";
            actBtn.className = "btn-mini";
            actBtn.textContent = "Activate";
            actBtn.addEventListener("click", () => void activateDatasheet(item.id));
            actionsDiv.appendChild(actBtn);
        }
        const expBtn = document.createElement("button");
        expBtn.type = "button";
        expBtn.className = "btn-mini";
        expBtn.textContent = "Export";
        expBtn.addEventListener("click", () => void exportDatasheetManifest(item.id));
        actionsDiv.appendChild(expBtn);

        if (!item.active) {
            const delBtn = document.createElement("button");
            delBtn.type = "button";
            delBtn.className = "btn-danger-mini";
            delBtn.textContent = "Delete";
            delBtn.addEventListener("click", () => void deleteDatasheetById(item.id, item.name));
            actionsDiv.appendChild(delBtn);
        }
        card.appendChild(actionsDiv);
        els.dsWsList.appendChild(card);
    }
    renderDatasourceRenamesList(info.datasourceRenames || []);
}

export function renderDatasourceRenamesList(renames) {
    if (!els.dsWsRenamesList) return;
    els.dsWsRenamesList.innerHTML = "";
    if (!Array.isArray(renames) || renames.length === 0) {
        els.dsWsRenamesList.innerHTML = `<div class="nav-empty">No datasource renames recorded in this Datasheet.</div>`;
        return;
    }
    for (const rec of renames) {
        const card = document.createElement("div");
        card.className = "ws-card";
        const infoDiv = document.createElement("div");
        infoDiv.className = "ws-card-info";
        const titleDiv = document.createElement("div");
        titleDiv.className = "ws-card-title";
        titleDiv.innerHTML = `<span class="ds-badge">${escapeHtml(rec.kind || "SQL")}</span> <code>${escapeHtml(rec.oldId || "")}</code> → <code>${escapeHtml(rec.newId || "")}</code>`;
        infoDiv.appendChild(titleDiv);
        const metaDiv = document.createElement("div");
        metaDiv.className = "ws-card-meta";
        const whenPart = rec.renamedAt ? `Renamed at ${rec.renamedAt}. ` : "";
        metaDiv.textContent = `${whenPart}${rec.advice || ""}`;
        infoDiv.appendChild(metaDiv);
        card.appendChild(infoDiv);
        els.dsWsRenamesList.appendChild(card);
    }
}

export async function openDatasheetModal(initialTab = "workspaces") {
    if (!els.datasheetModal) return;
    setDsWsError("");
    if (els.dsWsCreateId) els.dsWsCreateId.value = "";
    if (els.dsWsCreateName) els.dsWsCreateName.value = "";
    if (els.dsWsCreateDesc) els.dsWsCreateDesc.value = "";
    if (els.dsWsCreateDir) els.dsWsCreateDir.value = "";
    if (els.dsWsCreateCodeDir) els.dsWsCreateCodeDir.value = "";
    if (els.dsWsCloneActive) els.dsWsCloneActive.checked = false;
    if (els.dsWsImportOverwrite) els.dsWsImportOverwrite.checked = false;
    renderDatasheetModalList();
    switchDsWsTab(initialTab);
    openWorkspacePanel(els.datasheetModal);
    if (initialTab === "create" && els.dsWsCreateId) {
        els.dsWsCreateId.focus();
    }
}

export async function activateDatasheet(id, options = {}) {
    if (!id) return false;
    const { autoOpenDefault = true, preserveView = false } = options;
    setDsWsError("");
    const res = await apiJson(`/api/v1/datasheets/${encodeURIComponent(id)}/activate`, {
        method: "POST",
        actionLabel: `Activate Datasheet '${id}'`,
        retryFn: () => activateDatasheet(id, options),
        isMutation: true
    });
    if (!res.ok) {
        const msg = res.data?.error || `Failed to switch Datasheet (${res.status})`;
        setDsWsError(msg);
        showBanner("error", msg);
        await loadCellInfo({ autoOpenDefault: false });
        return false;
    }
    if (els.datasheetModal && !els.datasheetModal.classList.contains("hidden")) {
        closeWorkspacePanel(els.datasheetModal);
    }
    resetSqlSessionCache();
    if (!preserveView) {
        saveCurrentViewState();
        clearWorkspaceGrid({ syncLocation: false });
    }
    await loadCellInfo({ autoOpenDefault });
    showBanner("ok", `Switched active Datasheet to '${res.data.datasheet?.name || id}'.`);
    return true;
}

export async function submitCreateDatasheet() {
    const id = (els.dsWsCreateId?.value || "").trim();
    const name = (els.dsWsCreateName?.value || "").trim() || null;
    const description = (els.dsWsCreateDesc?.value || "").trim() || null;
    const dataDir = (els.dsWsCreateDir?.value || "").trim() || null;
    const codeDir = (els.dsWsCreateCodeDir?.value || "").trim() || null;
    const cloneActive = Boolean(els.dsWsCloneActive?.checked);

    setDsWsError("");
    if (!id) {
        setDsWsError("Datasheet ID is required (letters, numbers, '-', '_').");
        return;
    }

    const payload = { id, name, description, cloneActive, activate: true };
    if (dataDir) payload.dataDir = dataDir;
    if (codeDir) payload.codeDir = codeDir;

    const res = await apiJson("/api/v1/datasheets", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Create Datasheet '${id}'`,
        retryFn: () => submitCreateDatasheet(),
        isMutation: true
    });
    if (!res.ok) {
        setDsWsError(res.data?.error || `Create Datasheet failed (${res.status})`);
        return;
    }
    closeWorkspacePanel(els.datasheetModal);
    saveCurrentViewState();
    clearWorkspaceGrid({ syncLocation: false });
    await loadCellInfo();
    showBanner("ok", `${cloneActive ? "Cloned into" : "Created"} Datasheet '${res.data.datasheet?.name || id}'.`);
}

export async function submitUpdateDatasheetMeta() {
    const activeId = state.cellInfo?.activeDatasheet?.id || "default";
    const name = (els.dsWsEditName?.value || "").trim();
    const description = els.dsWsEditDesc?.value ?? "";
    const codeDirVal = els.dsWsEditCodeDir ? els.dsWsEditCodeDir.value.trim() : null;
    const prevCustomCodeDir = (state.cellInfo?.activeDatasheet?.customCodeDir || "").trim();
    setDsWsError("");
    if (!name) {
        setDsWsError("Datasheet name must not be blank.");
        return;
    }
    const body = { name, description };
    if (els.dsWsEditCodeDir && codeDirVal !== prevCustomCodeDir) {
        body.codeDir = codeDirVal || "";
    }
    const res = await apiJson(`/api/v1/datasheets/${encodeURIComponent(activeId)}`, {
        method: "PATCH",
        body: JSON.stringify(body),
        actionLabel: `Update Datasheet '${activeId}' metadata`,
        retryFn: () => submitUpdateDatasheetMeta(),
        isMutation: true
    });
    if (!res.ok) {
        setDsWsError(res.data?.error || `Update failed (${res.status})`);
        return;
    }
    await loadCellInfo();
    renderDatasheetModalList();
    showBanner("ok", `Updated Datasheet '${activeId}' settings.`);
}

export async function saveActiveDatasheetSnapshot() {
    setDsWsError("");
    const res = await apiJson("/api/v1/datasheets/active/save", {
        method: "POST",
        actionLabel: "Save Datasheet snapshot",
        retryFn: () => saveActiveDatasheetSnapshot(),
        isMutation: true
    });
    if (!res.ok) {
        setDsWsError(res.data?.error || `Save failed (${res.status})`);
        return;
    }
    await loadCellInfo();
    renderDatasheetModalList();
    showBanner("ok", `Saved Datasheet '${res.data.datasheet?.id || "active"}' to disk.`);
}

export async function exportDatasheetManifest(targetId = null) {
    const id = targetId || state.cellInfo?.activeDatasheet?.id || "default";
    setDsWsError("");
    const res = await apiJson(`/api/v1/datasheets/${encodeURIComponent(id)}/export`, {
        actionLabel: `Export Datasheet '${id}'`,
        retryFn: () => exportDatasheetManifest(targetId),
        isMutation: false
    });
    if (!res.ok) {
        setDsWsError(res.data?.error || `Export failed (${res.status})`);
        return;
    }
    const jsonText = JSON.stringify(res.data, null, 2);
    setDsWsImportValue(jsonText);
    switchDsWsTab("import");
    await copyText(jsonText);
    showBanner("ok", `Exported Datasheet '${id}' manifest (secrets redacted).`);
}

export async function importDatasheetJson() {
    setDsWsError("");
    const raw = getDsWsImportValue().trim();
    if (!raw) {
        setDsWsError("Paste a Datasheet manifest JSON before importing.");
        return;
    }
    let parsed;
    try {
        parsed = JSON.parse(raw);
    } catch (err) {
        setDsWsError(`Invalid JSON: ${err.message}`);
        return;
    }
    const overwrite = Boolean(els.dsWsImportOverwrite?.checked);
    if (overwrite && !confirmDestructiveAction(
        `Import and overwrite existing Datasheet workspace '${parsed?.id || "(unknown)"}' if it already exists?`
    )) {
        return;
    }
    const res = await apiJson("/api/v1/datasheets/import", {
        method: "POST",
        body: JSON.stringify({ datasheet: parsed, overwrite, activate: true }),
        actionLabel: "Import Datasheet manifest",
        retryFn: () => importDatasheetJson(),
        isMutation: true
    });
    if (!res.ok) {
        setDsWsError(res.data?.error || `Import failed (${res.status})`);
        return;
    }
    closeWorkspacePanel(els.datasheetModal);
    saveCurrentViewState();
    clearWorkspaceGrid({ syncLocation: false });
    await loadCellInfo();
    showBanner("ok", `Imported and activated Datasheet '${res.data.datasheet?.name || res.data.activeDatasheetId}'.`);
}

export async function executeDeleteDatasheetById(id) {
    setDsWsError("");
    const res = await apiJson(`/api/v1/datasheets/${encodeURIComponent(id)}`, {
        method: "DELETE",
        actionLabel: `Delete Datasheet '${id}'`,
        retryFn: () => executeDeleteDatasheetById(id),
        isMutation: true
    });
    if (!res.ok) {
        setDsWsError(res.data?.error || `Delete failed (${res.status})`);
        return;
    }
    await loadCellInfo();
    renderDatasheetModalList();
    showBanner("ok", `Deleted Datasheet '${id}'.`);
}

export async function deleteDatasheetById(id, name = null) {
    const label = name && name !== id ? `${name} (${id})` : id;
    if (!confirmDestructiveAction(`Delete Datasheet workspace '${label}'?`)) {
        return;
    }
    await executeDeleteDatasheetById(id);
}

export function wireDatasheetWorkspaceEvents() {
    // Datasheet switcher & Workspace Modal events
    if (els.datasheetSelect) {
        els.datasheetSelect.addEventListener("change", () => {
            const chosen = els.datasheetSelect.value;
            const current = state.cellInfo?.activeDatasheet?.id;
            if (chosen && chosen !== current) {
                void activateDatasheet(chosen);
            }
        });
    }
    if (els.newDatasheetBtn) {
        els.newDatasheetBtn.addEventListener("click", () => void openDatasheetModal("create"));
    }
    if (els.manageDatasheetBtn) {
        els.manageDatasheetBtn.addEventListener("click", () => void openDatasheetModal("workspaces"));
    }
    if (els.dsWsModalClose) {
        els.dsWsModalClose.addEventListener("click", () => closeWorkspacePanel(els.datasheetModal));
    }
    if (els.dsWsTabBtnWorkspaces) els.dsWsTabBtnWorkspaces.addEventListener("click", () => switchDsWsTab("workspaces"));
    if (els.dsWsTabBtnCreate) els.dsWsTabBtnCreate.addEventListener("click", () => switchDsWsTab("create"));
    if (els.dsWsTabBtnImport) els.dsWsTabBtnImport.addEventListener("click", () => switchDsWsTab("import"));
    if (els.dsWsSaveMetaBtn) els.dsWsSaveMetaBtn.addEventListener("click", () => void submitUpdateDatasheetMeta());
    if (els.dsWsSaveSnapshotBtn) els.dsWsSaveSnapshotBtn.addEventListener("click", () => void saveActiveDatasheetSnapshot());
    if (els.dsWsCreateSubmit) els.dsWsCreateSubmit.addEventListener("click", () => void submitCreateDatasheet());
    if (els.dsWsExportBtn) els.dsWsExportBtn.addEventListener("click", () => void exportDatasheetManifest());
    if (els.dsWsImportSubmit) els.dsWsImportSubmit.addEventListener("click", () => void importDatasheetJson());
}
