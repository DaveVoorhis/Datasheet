import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { actions as appActions } from "./actions.js";
import { state } from "./state.js";
import { confirmDestructiveAction, formatApiErrorMessage, migrateDatasourceViewStateKeys, showBanner } from "./utils.js";
import { apiJson } from "./api.js";
import { openProgTable } from "./views-loader.js";
import { clearWorkspaceGrid, loadSiteInfo } from "./sidebar.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";

/** @type {any} */
let progConfigEditor = null;

function ensureProgConfigEditor() {
    if (progConfigEditor) return progConfigEditor;
    if (!els.progConfigJson) return null;
    progConfigEditor = upgradeTextareaToCodeEditor(els.progConfigJson, {
        language: "json",
        compact: true,
        fill: true,
        onOpenWorkbench: (ed) => {
            const id = (state.progEditingId || els.progId?.value || "Programmatic DS").trim();
            void appActions.openCodeBufferInWorkbench?.({
                title: `Programmatic Config JSON · prog:${id}`,
                content: ed.getValue(),
                language: "json",
                saveLabel: "Apply Config",
                returnPanelEl: els.progModal,
                onSave: (next) => {
                    setProgConfigValue(next);
                    return true;
                }
            });
        }
    });
    return progConfigEditor;
}

function getProgConfigValue() {
    const ed = ensureProgConfigEditor();
    return ed ? ed.getValue() : (els.progConfigJson?.value || "");
}

function setProgConfigValue(val) {
    const ed = ensureProgConfigEditor();
    if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
    else if (els.progConfigJson) els.progConfigJson.value = String(val ?? "");
}

export function setProgError(msg = "") {
    if (!els.progError) return;
    if (!msg) {
        els.progError.textContent = "";
        els.progError.classList.add("hidden");
    } else {
        els.progError.textContent = msg;
        els.progError.classList.remove("hidden");
    }
}

export function populateProgPluginDatalist() {
    if (!els.progPluginDatalist) return;
    const names = state.siteInfo?.plugins || [];
    els.progPluginDatalist.innerHTML = "";
    for (const name of names) {
        const opt = document.createElement("option");
        opt.value = name;
        els.progPluginDatalist.appendChild(opt);
    }
}

export function openProgModal(progSummary = null) {
    if (!els.progModal) return;
    populateProgPluginDatalist();
    const editing = Boolean(progSummary && progSummary.id);
    state.progEditingId = editing ? progSummary.id : null;

    if (els.progModalTitle) {
        els.progModalTitle.textContent = editing
            ? `Edit Programmatic Datasource · prog:${progSummary.id}`
            : "Mount Programmatic Datasource";
    }
    if (els.progRenameWrap) {
        els.progRenameWrap.classList.toggle("hidden", !editing);
    }
    if (els.progRenameInput) {
        els.progRenameInput.value = editing ? progSummary.id : "";
    }
    if (els.progId) {
        els.progId.value = editing ? progSummary.id : "";
        els.progId.disabled = editing;
    }
    if (els.progPlugin) {
        els.progPlugin.value = editing ? (progSummary.pluginName || "") : "";
    }
    if (els.progRuntime) {
        els.progRuntime.value = editing ? (progSummary.runtime || "jvm-inprocess") : "jvm-inprocess";
    }
    if (els.progDescription) {
        els.progDescription.value = editing ? (progSummary.description || "") : "";
    }
    if (els.progGitRepo) {
        els.progGitRepo.value = editing ? (progSummary.gitRepo || "") : "";
    }
    if (els.progGitCommit) {
        els.progGitCommit.value = editing ? (progSummary.gitCommitHash || "") : "";
    }
    if (els.progReadonly) {
        els.progReadonly.checked = editing ? Boolean(progSummary.configuredReadOnly ?? progSummary.readOnly) : false;
    }
    const cfgObj = editing && progSummary.config ? progSummary.config : {};
    setProgConfigValue(JSON.stringify(cfgObj, null, 2));
    if (els.progDeleteBtn) {
        els.progDeleteBtn.classList.toggle("hidden", !editing);
    }
    if (els.progSubmit) {
        els.progSubmit.textContent = editing ? "Save Changes" : "Mount Datasource";
    }
    setProgError("");
    openWorkspacePanel(els.progModal);
}

export async function submitProgModal() {
    setProgError("");
    const id = (state.progEditingId || els.progId?.value || "").trim().replace(/^prog:/i, "");
    const pluginName = (els.progPlugin?.value || "").trim();
    const runtime = (els.progRuntime?.value || "jvm-inprocess").trim();
    const description = (els.progDescription?.value || "").trim();
    const gitRepo = (els.progGitRepo?.value || "").trim();
    const gitCommitHash = (els.progGitCommit?.value || "").trim();
    const readOnly = Boolean(els.progReadonly?.checked);

    if (!id) {
        setProgError("Datasource ID is required.");
        return;
    }
    if (!pluginName) {
        setProgError("Plugin Name is required.");
        return;
    }
    let configObj = {};
    const rawConfig = getProgConfigValue().trim();
    if (rawConfig) {
        try {
            configObj = JSON.parse(rawConfig);
        } catch (err) {
            setProgError(`Invalid config JSON: ${err.message}`);
            return;
        }
    }

    const editingId = state.progEditingId;
    const body = {
        id,
        pluginName,
        runtime,
        description: description || null,
        gitRepo: gitRepo || null,
        gitCommitHash: gitCommitHash || null,
        readOnly,
        config: configObj
    };

    const res = editingId
        ? await apiJson(`/api/v1/programmatic/${encodeURIComponent(editingId)}`, {
            method: "PATCH",
            body: JSON.stringify(body),
            actionLabel: `Update prog:${editingId}`,
            retryFn: () => submitProgModal(),
            isMutation: true
        })
        : await apiJson("/api/v1/programmatic", {
            method: "POST",
            body: JSON.stringify(body),
            actionLabel: `Mount prog:${id}`,
            retryFn: () => submitProgModal(),
            isMutation: true
        });

    if (!res.ok) {
        setProgError(formatApiErrorMessage(res.data, res.status));
        return;
    }

    closeWorkspacePanel(els.progModal);
    await loadSiteInfo({ autoOpenDefault: false });
    const saved = (state.siteInfo?.programmaticDatasources || []).find(p => p.id === (res.data?.id || id));
    if (saved && Array.isArray(saved.tables) && saved.tables.length > 0) {
        const targetTable = (editingId && state.activeView?.kind === "prog" && state.activeView.id === editingId)
            ? (state.activeView.table || saved.tables[0])
            : saved.tables[0];
        await openProgTable(saved, targetTable);
    }
    showBanner("ok", `${editingId ? "Updated" : "Mounted"} programmatic datasource prog:${id}.`);
}

export async function renameProgDatasource() {
    const id = state.progEditingId;
    if (!id) return;
    const newId = (els.progRenameInput?.value || "").trim().replace(/^prog:/i, "");
    setProgError("");
    if (!newId) {
        setProgError("Enter a new programmatic datasource ID before renaming.");
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "prog" && state.activeView.id === id;
    const prevTable = state.activeView?.table || null;
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/programmatic/${encodeURIComponent(id)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename prog:${id} to prog:${newId}`,
        retryFn: () => renameProgDatasource(),
        isMutation: true
    }));
    if (!res.ok) {
        setProgError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["prog"], id, finalId);
    closeWorkspacePanel(els.progModal);
    await loadSiteInfo({ autoOpenDefault: !wasActive });
    if (wasActive) {
        const updated = (state.siteInfo?.programmaticDatasources || []).find(p => p.id === finalId);
        if (updated) {
            const targetTable = prevTable || (updated.tables || [])[0];
            if (targetTable) await openProgTable(updated, targetTable);
        }
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed programmatic datasource 'prog:${id}' to 'prog:${finalId}' (${refsTotal} internal reference(s) updated).`);
}

export async function deleteProgDatasource() {
    const id = state.progEditingId;
    if (!id) return;
    if (!confirmDestructiveAction(`Unmount programmatic datasource 'prog:${id}' from this Datasheet?`)) {
        return;
    }
    setProgError("");
    const res = await apiJson(`/api/v1/programmatic/${encodeURIComponent(id)}`, {
        method: "DELETE",
        actionLabel: `Unmount prog:${id}`,
        retryFn: () => deleteProgDatasource(),
        isMutation: true
    });
    if (!res.ok) {
        setProgError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    closeWorkspacePanel(els.progModal);
    const wasActive = state.activeView && state.activeView.kind === "prog" && state.activeView.id === id;
    if (wasActive) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadSiteInfo({ autoOpenDefault: false });
    showBanner("ok", `Unmounted programmatic datasource prog:${id}.`);
}

export function wireProgModalEvents() {
    ensureProgConfigEditor();
    // Programmatic Datasource panel events
    if (els.progModalClose) els.progModalClose.addEventListener("click", () => closeWorkspacePanel(els.progModal));
    if (els.progSubmit) els.progSubmit.addEventListener("click", () => void submitProgModal());
    if (els.progRenameBtn) els.progRenameBtn.addEventListener("click", () => void renameProgDatasource());
    if (els.progDeleteBtn) els.progDeleteBtn.addEventListener("click", () => void deleteProgDatasource());
    if (els.progEditCodeBtn) {
        els.progEditCodeBtn.addEventListener("click", () => {
            const pluginName = (els.progPlugin?.value || "").trim();
            appActions.openCodeForPlugin?.(pluginName, {
                kind: "DATASOURCE",
                language: (els.progRuntime?.value || "").includes("python") ? "python" : ((els.progRuntime?.value || "") === "js" ? "js" : "java"),
                pluginName
            });
        });
    }
}
