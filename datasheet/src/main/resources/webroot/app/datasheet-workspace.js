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
    const isBackup = tab === "backup";
    const isTransfer = tab === "transfer";
    const isImport = tab === "import";
    if (els.dsWsTabBtnWorkspaces) els.dsWsTabBtnWorkspaces.classList.toggle("active", isWs);
    if (els.dsWsTabBtnCreate) els.dsWsTabBtnCreate.classList.toggle("active", isCreate);
    if (els.dsWsTabBtnBackup) els.dsWsTabBtnBackup.classList.toggle("active", isBackup);
    if (els.dsWsTabBtnTransfer) els.dsWsTabBtnTransfer.classList.toggle("active", isTransfer);
    if (els.dsWsTabBtnImport) els.dsWsTabBtnImport.classList.toggle("active", isImport);
    if (els.dsWsTabWorkspaces) els.dsWsTabWorkspaces.classList.toggle("hidden", !isWs);
    if (els.dsWsTabCreate) els.dsWsTabCreate.classList.toggle("hidden", !isCreate);
    if (els.dsWsTabBackup) els.dsWsTabBackup.classList.toggle("hidden", !isBackup);
    if (els.dsWsTabTransfer) els.dsWsTabTransfer.classList.toggle("hidden", !isTransfer);
    if (els.dsWsTabImport) els.dsWsTabImport.classList.toggle("hidden", !isImport);
}

function setInlineStatus(el, kind, msg = "") {
    if (!el) return;
    el.classList.remove("ok", "error", "hidden");
    if (!msg) {
        el.textContent = "";
        el.classList.add("hidden");
        return;
    }
    if (kind === "ok") el.classList.add("ok");
    else if (kind === "error") el.classList.add("error");
    el.textContent = msg;
}

function formatBytes(bytes) {
    const n = Number(bytes || 0);
    if (!Number.isFinite(n) || n < 1024) return `${n} B`;
    if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
    if (n < 1024 * 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(2)} MB`;
    return `${(n / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function encodeBase64Utf8(str) {
    const bytes = new TextEncoder().encode(str);
    let bin = "";
    for (let i = 0; i < bytes.length; i += 0x8000) {
        bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
    }
    return window.btoa(bin);
}

function syncTransferDirectionUi() {
    const isPull = state.dsWsTransferDir === "pull";
    els.dsWsTransferDirPush?.classList.toggle("active", !isPull);
    els.dsWsTransferDirPull?.classList.toggle("active", isPull);
    els.dsWsTransferDirPush?.setAttribute("aria-selected", String(!isPull));
    els.dsWsTransferDirPull?.setAttribute("aria-selected", String(isPull));
    els.dsWsTransferPushFields?.classList.toggle("hidden", isPull);
    els.dsWsTransferPullFields?.classList.toggle("hidden", !isPull);
    const isMigrate = (els.dsWsTransferMode?.value || "COPY") === "MIGRATE";
    if (els.dsWsTransferSubmitBtn) {
        if (isPull) {
            els.dsWsTransferSubmitBtn.textContent = isMigrate ? "Migrate from Remote Cell" : "Pull from Remote Cell";
        } else {
            els.dsWsTransferSubmitBtn.textContent = isMigrate ? "Migrate to Remote Cell" : "Copy to Remote Cell";
        }
    }
}

function populateBackupAndTransferSelectors(list, activeId, info) {
    const fillSelect = (selectEl, preferred) => {
        if (!selectEl) return;
        const prev = preferred || selectEl.value || activeId;
        selectEl.innerHTML = "";
        for (const item of list) {
            const opt = document.createElement("option");
            opt.value = item.id;
            opt.textContent = item.name && item.name !== item.id
                ? `${item.name} (${item.id})${item.active ? " [Active]" : ""}`
                : `${item.id}${item.active ? " [Active]" : ""}`;
            selectEl.appendChild(opt);
        }
        if (prev && list.some(x => x.id === prev)) {
            selectEl.value = prev;
        } else if (activeId && list.some(x => x.id === activeId)) {
            selectEl.value = activeId;
        }
    };
    fillSelect(els.dsWsBackupId, null);
    fillSelect(els.dsWsTransferSourceId, null);

    if (els.dsWsTransferPeerPills) {
        els.dsWsTransferPeerPills.innerHTML = "";
        const rawPeers = Array.isArray(info?.peers) ? info.peers : [];
        const selfId = info?.cellId || "";
        const peers = rawPeers.filter(p => p && p.cellId && p.cellId !== selfId && p.baseUrl);
        if (peers.length === 0) {
            const hint = document.createElement("span");
            hint.className = "form-hint";
            hint.textContent = "No peer Cells registered — enter any Cell URL below.";
            els.dsWsTransferPeerPills.appendChild(hint);
        } else {
            for (const peer of peers) {
                const pill = document.createElement("button");
                pill.type = "button";
                pill.className = "table-chip";
                pill.textContent = `${peer.cellId} (${peer.baseUrl})`;
                pill.addEventListener("click", () => {
                    if (els.dsWsTransferUrl) els.dsWsTransferUrl.value = String(peer.baseUrl);
                });
                els.dsWsTransferPeerPills.appendChild(pill);
            }
        }
    }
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

        const bkpBtn = document.createElement("button");
        bkpBtn.type = "button";
        bkpBtn.className = "btn-mini";
        bkpBtn.textContent = "Backup";
        bkpBtn.addEventListener("click", () => {
            if (els.dsWsBackupId) els.dsWsBackupId.value = item.id;
            switchDsWsTab("backup");
        });
        actionsDiv.appendChild(bkpBtn);

        const xferBtn = document.createElement("button");
        xferBtn.type = "button";
        xferBtn.className = "btn-mini";
        xferBtn.textContent = "Transfer";
        xferBtn.addEventListener("click", () => {
            state.dsWsTransferDir = "push";
            if (els.dsWsTransferSourceId) els.dsWsTransferSourceId.value = item.id;
            syncTransferDirectionUi();
            switchDsWsTab("transfer");
        });
        actionsDiv.appendChild(xferBtn);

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
    populateBackupAndTransferSelectors(list, active.id || "default", info);
    syncTransferDirectionUi();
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
    setInlineStatus(els.dsWsBackupStatus, null, "");
    setInlineStatus(els.dsWsRestoreStatus, null, "");
    setInlineStatus(els.dsWsTransferStatus, null, "");
    if (els.dsWsRestorePreview) {
        els.dsWsRestorePreview.innerHTML = "";
        els.dsWsRestorePreview.classList.add("hidden");
    }
    if (els.dsWsTransferResult) {
        els.dsWsTransferResult.innerHTML = "";
        els.dsWsTransferResult.classList.add("hidden");
    }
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

function buildAuthHeaders(extra = {}) {
    const headers = { ...extra };
    if (state.authToken && !headers.Authorization) {
        headers.Authorization = `Bearer ${state.authToken}`;
    }
    return headers;
}

export async function downloadDatasheetBackup() {
    const id = els.dsWsBackupId?.value || state.cellInfo?.activeDatasheet?.id || "default";
    const includeDerivedMig = Boolean(els.dsWsBackupIncludeDerivedMig?.checked);
    const params = new URLSearchParams({
        includeDatabases: String(Boolean(els.dsWsBackupIncludeDbs?.checked)),
        includeExternalDatabases: String(Boolean(els.dsWsBackupIncludeExtDbs?.checked)),
        includeExternalFiles: String(Boolean(els.dsWsBackupIncludeExtFiles?.checked)),
        includeDerived: String(includeDerivedMig),
        includeMigrations: String(includeDerivedMig),
        includeUiState: String(Boolean(els.dsWsBackupIncludeUiState?.checked)),
        includeSecrets: String(Boolean(els.dsWsBackupIncludeSecrets?.checked))
    });
    setInlineStatus(els.dsWsBackupStatus, null, "Creating backup archive…");
    try {
        const res = await fetch(`/api/v1/datasheets/${encodeURIComponent(id)}/backup?${params.toString()}`, {
            method: "GET",
            headers: buildAuthHeaders()
        });
        if (!res.ok) {
            let errMsg = `Backup failed (${res.status})`;
            try {
                const json = await res.json();
                errMsg = json?.error || errMsg;
            } catch {
                // ignore
            }
            setInlineStatus(els.dsWsBackupStatus, "error", errMsg);
            showBanner("error", errMsg);
            return;
        }
        const blob = await res.blob();
        const disp = res.headers.get("Content-Disposition") || "";
        const m = disp.match(/filename="?([^"]+)"?/i);
        const fileName = (m && m[1]) ? m[1] : `${id}.dsbackup.zip`;
        const sha = res.headers.get("X-Backup-Sha256") || "";
        const objUrl = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = objUrl;
        a.download = fileName;
        document.body.appendChild(a);
        a.click();
        a.remove();
        window.setTimeout(() => URL.revokeObjectURL(objUrl), 1500);
        const msg = `Downloaded ${fileName} (${formatBytes(blob.size)})${sha ? ` · SHA-256: ${sha.slice(0, 16)}…` : ""}`;
        setInlineStatus(els.dsWsBackupStatus, "ok", msg);
        showBanner("ok", msg);
    } catch (err) {
        const msg = `Backup failed: ${err?.message || err}`;
        setInlineStatus(els.dsWsBackupStatus, "error", msg);
        showBanner("error", msg);
    }
}

function renderInspectionPreview(report) {
    if (!els.dsWsRestorePreview) return;
    const m = report?.manifest || {};
    const valid = Boolean(report?.valid);
    const verifiedBadge = report?.checksumsChecked
        ? (valid
            ? `<span class="backup-badge-ok">SHA-256 Verified (${report.verifiedCount || 0} entries)</span>`
            : `<span class="backup-badge-err">Checksum Failure (${(report.mismatchedFiles || []).length} mismatched, ${(report.missingFiles || []).length} missing)</span>`)
        : `<span class="backup-badge-warn">Checksums Not Checked</span>`;
    const secretBadge = m.secretsRedacted
        ? `<span class="backup-badge-warn">Secrets Redacted</span>`
        : `<span class="backup-badge-ok">Secrets Included</span>`;
    const conflictBadge = report?.targetExists
        ? `<span class="backup-badge-warn">ID Exists${report.targetIsActive ? " (Active)" : ""}</span>`
        : `<span class="backup-badge-ok">New ID</span>`;
    const dbs = Array.isArray(m.databases) ? m.databases : [];
    const dbHtml = dbs.length === 0
        ? `<div class="form-hint">No SQL databases in archive.</div>`
        : `<ul class="backup-db-list">${dbs.map(d =>
            `<li><code>${escapeHtml(d.datasourceId || "")}</code> (${escapeHtml(d.kind || "")} / ${escapeHtml(d.dialect || "")}): ${d.tableCount || 0} tables, ${d.rowCount || 0} rows — ${escapeHtml(d.status || "")}</li>`
        ).join("")}</ul>`;
    const warnings = Array.isArray(report?.warnings) ? report.warnings : [];
    const warnHtml = warnings.length === 0
        ? ""
        : `<ul class="backup-db-list">${warnings.map(w => `<li>${escapeHtml(w)}</li>`).join("")}</ul>`;
    els.dsWsRestorePreview.innerHTML = `
        <div class="preset-row">${verifiedBadge}${secretBadge}${conflictBadge}</div>
        <div class="backup-meta-grid">
            <div><strong>Datasheet:</strong> ${escapeHtml(m.datasheetName || m.datasheetId || "")} (<code>${escapeHtml(m.datasheetId || "")}</code>)</div>
            <div><strong>Source Cell:</strong> <code>${escapeHtml(m.sourceCellId || "")}</code></div>
            <div><strong>Created:</strong> ${escapeHtml(m.createdAt || "")}</div>
            <div><strong>Engine:</strong> ${escapeHtml(m.engineVersion || "")} (format v${escapeHtml(String(m.formatVersion || 1))})</div>
        </div>
        <div><strong>Databases (${dbs.length}):</strong>${dbHtml}</div>
        ${warnings.length ? `<div><strong>Warnings:</strong>${warnHtml}</div>` : ""}
    `;
    els.dsWsRestorePreview.classList.remove("hidden");
}

export async function inspectDatasheetBackup() {
    const file = els.dsWsRestoreFile?.files?.[0] || null;
    const pathStr = String(els.dsWsRestorePath?.value || "").trim();
    const verify = Boolean(els.dsWsRestoreVerify?.checked);
    setInlineStatus(els.dsWsRestoreStatus, null, "");
    if (!file && !pathStr) {
        setInlineStatus(els.dsWsRestoreStatus, "error", "Choose a .dsbackup.zip file or enter a server backup path.");
        return;
    }
    try {
        let res;
        if (file) {
            res = await fetch(`/api/v1/datasheets/backup/inspect?verify=${verify}`, {
                method: "POST",
                headers: buildAuthHeaders({
                    "Content-Type": "application/zip",
                    "X-Datasheet-Csrf": "1"
                }),
                body: file
            });
        } else {
            res = await fetch("/api/v1/datasheets/backup/inspect", {
                method: "POST",
                headers: buildAuthHeaders({
                    "Content-Type": "application/json",
                    "X-Datasheet-Csrf": "1"
                }),
                body: JSON.stringify({ backupPath: pathStr, verify })
            });
        }
        const data = await res.json();
        if (!res.ok) {
            setInlineStatus(els.dsWsRestoreStatus, "error", data?.error || `Inspect failed (${res.status})`);
            return;
        }
        renderInspectionPreview(data);
        if (data.valid) {
            setInlineStatus(els.dsWsRestoreStatus, "ok", `Backup '${data.manifest?.datasheetId || ""}' verified.`);
        } else {
            setInlineStatus(els.dsWsRestoreStatus, "error", "Backup integrity check failed — inspect details above.");
        }
    } catch (err) {
        setInlineStatus(els.dsWsRestoreStatus, "error", `Inspect failed: ${err?.message || err}`);
    }
}

export async function restoreDatasheetBackup() {
    const file = els.dsWsRestoreFile?.files?.[0] || null;
    const pathStr = String(els.dsWsRestorePath?.value || "").trim();
    if (!file && !pathStr) {
        setInlineStatus(els.dsWsRestoreStatus, "error", "Choose a .dsbackup.zip file or enter a server backup path.");
        return;
    }
    const targetDatasheetId = String(els.dsWsRestoreTargetId?.value || "").trim() || null;
    const overwrite = Boolean(els.dsWsRestoreOverwrite?.checked);
    const activate = Boolean(els.dsWsRestoreActivate?.checked);
    if (overwrite && !confirmDestructiveAction(
        `Restore backup and overwrite existing Datasheet '${targetDatasheetId || "(archive ID)"}' if it already exists?`
    )) {
        return;
    }
    const opts = {
        targetDatasheetId,
        overwrite,
        activate,
        restoreDatabases: Boolean(els.dsWsRestoreDbs?.checked),
        externalDbStrategy: els.dsWsRestoreExtDbStrategy?.value || "CONVERT_TO_SQLITE",
        preserveExistingSecrets: Boolean(els.dsWsRestorePreserveSecrets?.checked),
        restoreUiState: true,
        rewriteCellReferences: true,
        verifyChecksums: Boolean(els.dsWsRestoreVerify?.checked)
    };
    setInlineStatus(els.dsWsRestoreStatus, null, "Restoring Datasheet backup…");
    try {
        let res;
        if (file) {
            res = await fetch("/api/v1/datasheets/restore", {
                method: "POST",
                headers: buildAuthHeaders({
                    "Content-Type": "application/zip",
                    "X-Datasheet-Csrf": "1",
                    "X-Datasheet-Restore-Options": encodeBase64Utf8(JSON.stringify(opts))
                }),
                body: file
            });
        } else {
            res = await fetch("/api/v1/datasheets/restore", {
                method: "POST",
                headers: buildAuthHeaders({
                    "Content-Type": "application/json",
                    "X-Datasheet-Csrf": "1"
                }),
                body: JSON.stringify({ backupPath: pathStr, ...opts })
            });
        }
        const data = await res.json();
        if (!res.ok) {
            setInlineStatus(els.dsWsRestoreStatus, "error", data?.error || `Restore failed (${res.status})`);
            return;
        }
        const msg = `Restored '${data.datasheetName || data.datasheetId}' (${data.datasheetId})${data.activated ? " and activated it" : ""}.`;
        setInlineStatus(els.dsWsRestoreStatus, "ok", msg);
        showBanner("ok", msg);
        if (data.activated) {
            resetSqlSessionCache();
            saveCurrentViewState();
            clearWorkspaceGrid({ syncLocation: false });
        }
        await loadCellInfo({ autoOpenDefault: Boolean(data.activated) });
        renderDatasheetModalList();
    } catch (err) {
        setInlineStatus(els.dsWsRestoreStatus, "error", `Restore failed: ${err?.message || err}`);
    }
}

export async function discoverRemoteCellDatasheets() {
    const remoteCellUrl = String(els.dsWsTransferUrl?.value || "").trim();
    const bearerToken = String(els.dsWsTransferToken?.value || "").trim() || null;
    if (!remoteCellUrl) {
        setInlineStatus(els.dsWsTransferStatus, "error", "Enter a Remote Cell Base URL first.");
        return;
    }
    setInlineStatus(els.dsWsTransferStatus, null, "Fetching remote datasheets…");
    const res = await apiJson("/api/v1/datasheets/remote-list", {
        method: "POST",
        body: JSON.stringify({ remoteCellUrl, bearerToken }),
        actionLabel: "Fetch remote datasheets",
        isMutation: false
    });
    if (!res.ok) {
        setInlineStatus(els.dsWsTransferStatus, "error", res.data?.error || `Discovery failed (${res.status})`);
        return;
    }
    const list = Array.isArray(res.data?.datasheets) ? res.data.datasheets : [];
    if (els.dsWsPullSourceSelect) {
        els.dsWsPullSourceSelect.innerHTML = "";
        for (const item of list) {
            const opt = document.createElement("option");
            opt.value = item.id;
            opt.textContent = item.name && item.name !== item.id
                ? `${item.name} (${item.id})${item.active ? " [Active]" : ""}`
                : `${item.id}${item.active ? " [Active]" : ""}`;
            els.dsWsPullSourceSelect.appendChild(opt);
        }
    }
    const firstId = res.data?.activeDatasheetId || list[0]?.id || "";
    if (firstId && els.dsWsPullSourceId) {
        els.dsWsPullSourceId.value = firstId;
    }
    setInlineStatus(els.dsWsTransferStatus, "ok", `Found ${list.length} datasheet(s) on ${remoteCellUrl}.`);
}

function renderTransferResult(data) {
    if (!els.dsWsTransferResult) return;
    const warnings = Array.isArray(data?.warnings) ? data.warnings : [];
    const warnHtml = warnings.length
        ? `<div><strong>Warnings:</strong><ul class="backup-db-list">${warnings.map(w => `<li>${escapeHtml(w)}</li>`).join("")}</ul></div>`
        : "";
    els.dsWsTransferResult.innerHTML = `
        <div class="backup-meta-grid">
            <div><strong>Direction:</strong> ${escapeHtml(data?.direction || "")}</div>
            <div><strong>Mode:</strong> ${escapeHtml(data?.mode || "")}</div>
            <div><strong>Source:</strong> <code>${escapeHtml(data?.sourceDatasheetId || "")}</code></div>
            <div><strong>Target:</strong> <code>${escapeHtml(data?.targetDatasheetId || "")}</code></div>
            <div><strong>Archive Size:</strong> ${formatBytes(data?.archiveSizeBytes || 0)}</div>
            <div><strong>Source Deleted:</strong> ${data?.sourceDeleted ? "Yes" : "No"}</div>
        </div>
        ${data?.sha256 ? `<div><strong>SHA-256:</strong> <code>${escapeHtml(data.sha256)}</code></div>` : ""}
        ${warnHtml}
    `;
    els.dsWsTransferResult.classList.remove("hidden");
}

export async function submitDatasheetTransfer() {
    const isPull = state.dsWsTransferDir === "pull";
    const remoteUrl = String(els.dsWsTransferUrl?.value || "").trim();
    const bearerToken = String(els.dsWsTransferToken?.value || "").trim() || null;
    const mode = els.dsWsTransferMode?.value || "COPY";
    const overwrite = Boolean(els.dsWsTransferOverwrite?.checked);
    const activate = Boolean(els.dsWsTransferActivate?.checked);
    const includeDbs = Boolean(els.dsWsTransferIncludeDbs?.checked);
    const extStrategy = els.dsWsTransferExtDbStrategy?.value || "CONVERT_TO_SQLITE";
    const rewriteCellReferences = Boolean(els.dsWsTransferRewriteRefs?.checked);
    const includeSecrets = Boolean(els.dsWsTransferIncludeSecrets?.checked);

    if (!remoteUrl) {
        setInlineStatus(els.dsWsTransferStatus, "error", "Enter a Remote Cell Base URL.");
        return;
    }

    const srcId = isPull
        ? String(els.dsWsPullSourceId?.value || els.dsWsPullSourceSelect?.value || "").trim()
        : (els.dsWsTransferSourceId?.value || state.cellInfo?.activeDatasheet?.id || "default");
    const targetId = isPull
        ? (String(els.dsWsPullTargetId?.value || "").trim() || null)
        : (String(els.dsWsTransferTargetId?.value || "").trim() || null);

    if (!srcId) {
        setInlineStatus(els.dsWsTransferStatus, "error", "Select or enter a source Datasheet ID.");
        return;
    }
    if ((mode === "MIGRATE" || overwrite) && !confirmDestructiveAction(
        `${mode === "MIGRATE" ? "Migrate (and delete source after transfer)" : "Copy & overwrite"} Datasheet '${srcId}'?`
    )) {
        return;
    }

    setInlineStatus(els.dsWsTransferStatus, null, isPull ? "Pulling Datasheet from remote Cell…" : "Pushing Datasheet to remote Cell…");
    let res;
    if (isPull) {
        res = await apiJson("/api/v1/datasheets/pull", {
            method: "POST",
            body: JSON.stringify({
                sourceCellUrl: remoteUrl,
                sourceDatasheetId: srcId,
                bearerToken,
                targetDatasheetId: targetId,
                mode,
                deleteSource: mode === "MIGRATE",
                overwrite,
                activate,
                includeSecrets,
                includeDatabases: includeDbs,
                includeExternalDatabases: includeDbs,
                includeExternalFiles: true,
                externalDbStrategy: extStrategy,
                rewriteCellReferences
            }),
            actionLabel: `Pull Datasheet '${srcId}'`,
            isMutation: true
        });
    } else {
        res = await apiJson(`/api/v1/datasheets/${encodeURIComponent(srcId)}/transfer`, {
            method: "POST",
            body: JSON.stringify({
                targetCellUrl: remoteUrl,
                bearerToken,
                targetDatasheetId: targetId,
                mode,
                deleteSource: mode === "MIGRATE",
                overwrite,
                activate,
                includeSecrets,
                includeDatabases: includeDbs,
                includeExternalDatabases: includeDbs,
                includeExternalFiles: true,
                externalDbStrategy: extStrategy,
                rewriteCellReferences
            }),
            actionLabel: `Push Datasheet '${srcId}'`,
            isMutation: true
        });
    }
    if (!res.ok) {
        setInlineStatus(els.dsWsTransferStatus, "error", res.data?.error || `Transfer failed (${res.status})`);
        return;
    }
    renderTransferResult(res.data);
    const msg = `${isPull ? "Pulled" : "Pushed"} '${res.data.sourceDatasheetId}' → '${res.data.targetDatasheetId}' (${res.data.mode}).`;
    setInlineStatus(els.dsWsTransferStatus, "ok", msg);
    showBanner("ok", msg);
    if (isPull || res.data.sourceDeleted || res.data.switchedSourceActiveTo) {
        if ((isPull && activate) || res.data.switchedSourceActiveTo) {
            resetSqlSessionCache();
            saveCurrentViewState();
            clearWorkspaceGrid({ syncLocation: false });
        }
        await loadCellInfo({ autoOpenDefault: Boolean((isPull && activate) || res.data.switchedSourceActiveTo) });
        renderDatasheetModalList();
    }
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
    if (els.dsWsTabBtnBackup) els.dsWsTabBtnBackup.addEventListener("click", () => switchDsWsTab("backup"));
    if (els.dsWsTabBtnTransfer) els.dsWsTabBtnTransfer.addEventListener("click", () => switchDsWsTab("transfer"));
    if (els.dsWsTabBtnImport) els.dsWsTabBtnImport.addEventListener("click", () => switchDsWsTab("import"));
    if (els.dsWsSaveMetaBtn) els.dsWsSaveMetaBtn.addEventListener("click", () => void submitUpdateDatasheetMeta());
    if (els.dsWsSaveSnapshotBtn) els.dsWsSaveSnapshotBtn.addEventListener("click", () => void saveActiveDatasheetSnapshot());
    if (els.dsWsCreateSubmit) els.dsWsCreateSubmit.addEventListener("click", () => void submitCreateDatasheet());
    if (els.dsWsExportBtn) els.dsWsExportBtn.addEventListener("click", () => void exportDatasheetManifest());
    if (els.dsWsImportSubmit) els.dsWsImportSubmit.addEventListener("click", () => void importDatasheetJson());
    if (els.dsWsBackupDownloadBtn) els.dsWsBackupDownloadBtn.addEventListener("click", () => void downloadDatasheetBackup());
    if (els.dsWsRestoreInspectBtn) els.dsWsRestoreInspectBtn.addEventListener("click", () => void inspectDatasheetBackup());
    if (els.dsWsRestoreSubmitBtn) els.dsWsRestoreSubmitBtn.addEventListener("click", () => void restoreDatasheetBackup());
    if (els.dsWsTransferDirPush) {
        els.dsWsTransferDirPush.addEventListener("click", () => {
            state.dsWsTransferDir = "push";
            syncTransferDirectionUi();
        });
    }
    if (els.dsWsTransferDirPull) {
        els.dsWsTransferDirPull.addEventListener("click", () => {
            state.dsWsTransferDir = "pull";
            syncTransferDirectionUi();
        });
    }
    if (els.dsWsTransferMode) {
        els.dsWsTransferMode.addEventListener("change", () => syncTransferDirectionUi());
    }
    if (els.dsWsPullDiscoverBtn) els.dsWsPullDiscoverBtn.addEventListener("click", () => void discoverRemoteCellDatasheets());
    if (els.dsWsPullSourceSelect) {
        els.dsWsPullSourceSelect.addEventListener("change", () => {
            if (els.dsWsPullSourceId && els.dsWsPullSourceSelect.value) {
                els.dsWsPullSourceId.value = els.dsWsPullSourceSelect.value;
            }
        });
    }
    if (els.dsWsTransferSubmitBtn) els.dsWsTransferSubmitBtn.addEventListener("click", () => void submitDatasheetTransfer());
}
