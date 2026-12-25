import { OPENAI_OPENAPI_PRESET_YAML } from "./constants.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import {
    confirmDestructiveAction,
    formatApiErrorMessage,
    migrateDatasourceViewStateKeys,
    parseCommaList,
    showBanner
} from "./utils.js";
import { apiJson, dsUrl } from "./api.js";
import { openRestOperationsGrid, openRestResource, reloadActiveViewRows } from "./views-loader.js";
import { clearWorkspaceGrid, loadCellInfo } from "./sidebar.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";
import { actions as appActions } from "./actions.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";

/** @type {any} */
let oaSpecEditor = null;
/** @type {any} */
let restConfigCmEditor = null;
/** @type {any} */
let editRestResourcesEditor = null;

function detectSpecLang(text) {
    return String(text || "").trimStart().startsWith("{") ? "json" : "plain";
}

function ensureOaSpecEditor() {
    if (oaSpecEditor) return oaSpecEditor;
    if (!els.oaSpecText) return null;
    oaSpecEditor = upgradeTextareaToCodeEditor(els.oaSpecText, {
        language: detectSpecLang(els.oaSpecText.value),
        fill: true,
        onChange: (nextVal) => {
            oaSpecEditor?.setLanguage(detectSpecLang(nextVal));
        },
        onOpenWorkbench: (ed) => {
            const val = ed.getValue();
            void appActions.openCodeBufferInWorkbench?.({
                title: "OpenAPI 3.x Spec",
                content: val,
                language: detectSpecLang(val),
                saveLabel: "Apply to OpenAPI Spec",
                returnPanelEl: els.restModal,
                onSave: (next) => {
                    setOaSpecTextValue(next);
                    return true;
                }
            });
        }
    });
    return oaSpecEditor;
}

function getOaSpecTextValue() {
    const ed = ensureOaSpecEditor();
    return ed ? ed.getValue() : (els.oaSpecText?.value || "");
}

function setOaSpecTextValue(val) {
    const str = String(val ?? "");
    const ed = ensureOaSpecEditor();
    if (ed) {
        ed.setLanguage(detectSpecLang(str));
        ed.setValue(str, { preserveHistory: false });
    } else if (els.oaSpecText) {
        els.oaSpecText.value = str;
    }
}

function ensureRestConfigCmEditor() {
    if (restConfigCmEditor) return restConfigCmEditor;
    if (!els.restConfigEditor) return null;
    restConfigCmEditor = upgradeTextareaToCodeEditor(els.restConfigEditor, {
        language: "json",
        fill: true,
        onOpenWorkbench: (ed) => {
            void appActions.openCodeBufferInWorkbench?.({
                title: "REST Datasource Config JSON",
                content: ed.getValue(),
                language: "json",
                saveLabel: "Apply to REST Config",
                returnPanelEl: els.restModal,
                onSave: (next) => {
                    setRestConfigValue(next);
                    return true;
                }
            });
        }
    });
    return restConfigCmEditor;
}

function getRestConfigValue() {
    const ed = ensureRestConfigCmEditor();
    return ed ? ed.getValue() : (els.restConfigEditor?.value || "");
}

function setRestConfigValue(val) {
    const ed = ensureRestConfigCmEditor();
    if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
    else if (els.restConfigEditor) els.restConfigEditor.value = String(val ?? "");
}

function ensureEditRestResourcesEditor() {
    if (editRestResourcesEditor) return editRestResourcesEditor;
    if (!els.editRestResourcesJson) return null;
    editRestResourcesEditor = upgradeTextareaToCodeEditor(els.editRestResourcesJson, {
        language: "json",
        fill: true,
        onOpenWorkbench: (ed) => {
            void appActions.openCodeBufferInWorkbench?.({
                title: `REST Resources JSON · rest:${state.restEditingId || ""}`,
                content: ed.getValue(),
                language: "json",
                saveLabel: "Apply to REST Config",
                returnPanelEl: els.editRestModal,
                onSave: (next) => {
                    setEditRestResourcesValue(next);
                    return true;
                }
            });
        }
    });
    return editRestResourcesEditor;
}

function getEditRestResourcesValue() {
    const ed = ensureEditRestResourcesEditor();
    return ed ? ed.getValue() : (els.editRestResourcesJson?.value || "");
}

function setEditRestResourcesValue(val) {
    const ed = ensureEditRestResourcesEditor();
    if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
    else if (els.editRestResourcesJson) els.editRestResourcesJson.value = String(val ?? "");
}

export function switchRestModalTab(tab) {
    state.restModalTab = tab;
    const isOpenApi = tab === "openapi";
    els.restTabBtnOpenApi.classList.toggle("active", isOpenApi);
    els.restTabBtnManual.classList.toggle("active", !isOpenApi);
    els.restTabOpenApi.classList.toggle("hidden", !isOpenApi);
    els.restTabManual.classList.toggle("hidden", isOpenApi);
    els.oaPreviewBtn.classList.toggle("hidden", !isOpenApi);
    els.restLinkSubmit.textContent = isOpenApi ? "Link REST API" : "Link REST Datasource";
}

export function openLinkRestModal() {
    setRestConfigValue(JSON.stringify({
        id: "partner-api",
        baseUrl: "https://api.example.com/v1",
        authType: "NONE",
        resources: [
            {
                name: "Items",
                listPath: "/items",
                itemPath: "/items/{id}",
                primaryKeyField: "id",
                itemsPointer: "$.rows",
                updateMethod: "PUT"
            }
        ]
    }, null, 2));
    els.oaPreviewBox.classList.add("hidden");
    els.oaPreviewBox.innerHTML = "";
    if (els.oaAuthToken) {
        els.oaAuthToken.value = "";
    }
    state.selectedPreviewPaths = null;
    switchRestModalTab("openapi");
    openWorkspacePanel(els.restModal);
}

export function buildOpenApiRequestPayload() {
    const includePaths = state.selectedPreviewPaths
        ? Array.from(state.selectedPreviewPaths)
        : parseCommaList(els.oaIncludePaths.value);
    const payload = {
        id: els.oaId.value.trim(),
        baseUrl: els.oaBaseUrl.value.trim() || null,
        authType: els.oaAuthType.value,
        authToken: els.oaAuthToken.value.trim() || null,
        authHeader: els.oaAuthHeader.value.trim() || null,
        includeTags: parseCommaList(els.oaIncludeTags.value),
        includePaths
    };
    const specText = getOaSpecTextValue().trim();
    const specUrl = els.oaSpecUrl.value.trim();
    if (specText) {
        payload.specText = specText;
    } else if (specUrl) {
        payload.specUrl = specUrl;
    }
    return payload;
}

export async function previewOpenApiSpec() {
    state.selectedPreviewPaths = null;
    const payload = buildOpenApiRequestPayload();
    els.oaPreviewBox.classList.remove("hidden");
    els.oaPreviewBox.textContent = "Parsing OpenAPI specification…";
    const res = await apiJson("/api/v1/rest/preview-openapi", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: "Preview OpenAPI specification",
        retryFn: () => previewOpenApiSpec(),
        isMutation: false
    });
    if (!res.ok) {
        els.oaPreviewBox.textContent = `Preview failed: ${res.data.error || res.status}`;
        return;
    }
    const { title, version, baseUrl, tags, resources, operations } = res.data;
    const allPaths = new Set();
    for (const op of operations || []) {
        allPaths.add(op.pathTemplate);
    }
    state.selectedPreviewPaths = new Set(allPaths);

    els.oaPreviewBox.innerHTML = "";
    const summary = document.createElement("div");
    const titleEl = document.createElement("strong");
    titleEl.textContent = title || "OpenAPI Specification";
    summary.appendChild(titleEl);
    summary.appendChild(document.createTextNode(`${version ? ` v${version}` : ""} · Base: `));
    const baseCode = document.createElement("code");
    baseCode.textContent = baseUrl || "(specify override)";
    summary.appendChild(baseCode);
    summary.appendChild(document.createTextNode(` · ${(resources || []).length} virtual table(s), ${(operations || []).length} callable operation(s)`));
    els.oaPreviewBox.appendChild(summary);

    if ((tags || []).length > 0) {
        const tagLine = document.createElement("div");
        tagLine.className = "form-hint";
        tagLine.textContent = `Tags: ${tags.join(", ")}`;
        els.oaPreviewBox.appendChild(tagLine);
    }

    const list = document.createElement("div");
    list.className = "preview-list";
    for (const op of operations || []) {
        const item = document.createElement("label");
        item.className = "preview-item";
        const cb = document.createElement("input");
        cb.type = "checkbox";
        cb.checked = true;
        cb.addEventListener("change", () => {
            if (cb.checked) state.selectedPreviewPaths.add(op.pathTemplate);
            else state.selectedPreviewPaths.delete(op.pathTemplate);
        });
        const badge = document.createElement("span");
        badge.className = `method-badge ${op.method}`;
        badge.textContent = op.method;
        const text = document.createElement("span");
        text.textContent = `${op.pathTemplate}${op.description ? " — " + op.description : ""}`;
        item.append(cb, badge, text);
        list.appendChild(item);
    }
    els.oaPreviewBox.appendChild(list);
}

export async function submitLinkRest() {
    if (state.restModalTab === "openapi") {
        const payload = buildOpenApiRequestPayload();
        const res = await apiJson("/api/v1/rest/import-openapi", {
            method: "POST",
            body: JSON.stringify(payload),
            actionLabel: `Link OpenAPI datasource${payload.id ? ` '${payload.id}'` : ""}`,
            retryFn: () => submitLinkRest(),
            isMutation: true
        });
        if (!res.ok) {
            if (!res.networkError) {
                showBanner("error", `OpenAPI link failed: ${res.data.error || res.status}`);
            }
            return;
        }
        closeWorkspacePanel(els.restModal);
        await loadCellInfo();
        const linked = (state.cellInfo?.restDatasources || []).find(r => r.id === res.data.id);
        if (linked && (linked.operations || []).length > 0) {
            openRestOperationsGrid(linked);
        }
        showBanner("ok", `Linked '${res.data.datasourceId}' (${(res.data.resources || []).length} table(s), ${(res.data.operations || []).length} callable operation(s)).`);
        return;
    }

    try {
        const cfg = JSON.parse(getRestConfigValue());
        const res = await apiJson("/api/v1/rest", {
            method: "POST",
            body: JSON.stringify(cfg),
            actionLabel: `Link REST datasource${cfg?.id ? ` '${cfg.id}'` : ""}`,
            retryFn: () => submitLinkRest(),
            isMutation: true
        });
        if (!res.ok) {
            if (!res.networkError) {
                showBanner("error", `Link REST failed: ${res.data.error || res.status}`);
            }
            return;
        }
        closeWorkspacePanel(els.restModal);
        await loadCellInfo();
        showBanner("ok", `Linked external REST datasource '${res.data.datasourceId}' with ${(res.data.resources || []).length} virtual table(s).`);
    } catch (err) {
        showBanner("error", `Invalid REST config JSON: ${err.message}`);
    }
}

export function setEditRestError(msg = "") {
    if (!els.editRestError) return;
    if (!msg) {
        els.editRestError.textContent = "";
        els.editRestError.classList.add("hidden");
    } else {
        els.editRestError.textContent = msg;
        els.editRestError.classList.remove("hidden");
    }
}

export async function openEditRestModal(restId) {
    if (!els.editRestModal) return;
    const res = await apiJson(`/api/v1/rest/${encodeURIComponent(restId)}/config`, {
        actionLabel: `Load config for rest:${restId}`,
        retryFn: () => openEditRestModal(restId),
        isMutation: false
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to load REST config: ${res.data?.error || res.status}`);
        }
        return;
    }
    const cfg = res.data;
    state.restEditingId = cfg.id;
    if (els.editRestTitle) els.editRestTitle.textContent = `Edit REST Datasource · rest:${cfg.id}`;
    if (els.editRestRenameInput) els.editRestRenameInput.value = cfg.id || "";
    els.editRestBaseUrl.value = cfg.baseUrl || "";
    els.editRestAuthType.value = cfg.authType || "NONE";
    els.editRestAuthToken.value = cfg.hasAuthToken ? "***" : "";
    els.editRestAuthHeader.value = cfg.authHeader || "";
    els.editRestReadonly.checked = Boolean(cfg.readOnly);
    setEditRestResourcesValue(JSON.stringify({
        resources: cfg.resources || [],
        operations: cfg.operations || []
    }, null, 2));
    setEditRestError("");
    openWorkspacePanel(els.editRestModal);
}

export async function renameRestDatasource() {
    const restId = state.restEditingId;
    if (!restId) return;
    const newId = (els.editRestRenameInput?.value || "").trim();
    setEditRestError("");
    if (!newId) {
        setEditRestError("Enter a new REST datasource name before renaming.");
        return;
    }
    const wasActive = state.activeView && (state.activeView.kind === "rest" || state.activeView.kind === "rest-ops") && state.activeView.id === restId;
    const prevKind = state.activeView?.kind || null;
    const prevTable = state.activeView?.table || null;
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/rest/${encodeURIComponent(restId)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename rest:${restId} to rest:${newId}`,
        retryFn: () => renameRestDatasource(),
        isMutation: true
    }));
    if (!res.ok) {
        setEditRestError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["rest", "rest-ops"], restId, finalId);
    closeWorkspacePanel(els.editRestModal);
    await loadCellInfo({ autoOpenDefault: !wasActive });
    if (wasActive) {
        const updated = (state.cellInfo?.restDatasources || []).find(r => r.id === finalId);
        if (updated) {
            if (prevKind === "rest") {
                const matchRes = (updated.resources || []).find(r => r.name === prevTable) || (updated.resources || [])[0];
                if (matchRes) {
                    await openRestResource(finalId, matchRes);
                } else {
                    openRestOperationsGrid(updated);
                }
            } else {
                openRestOperationsGrid(updated);
            }
        }
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed REST datasource 'rest:${restId}' to 'rest:${finalId}' (${refsTotal} internal reference(s) updated).`);
}

export async function submitEditRest() {
    const restId = state.restEditingId;
    if (!restId) return;
    setEditRestError("");

    let parsed;
    try {
        parsed = JSON.parse(getEditRestResourcesValue());
    } catch (err) {
        setEditRestError(`Invalid JSON: ${err.message}`);
        return;
    }
    const resources = Array.isArray(parsed) ? parsed : (parsed.resources || []);
    const operations = Array.isArray(parsed) ? undefined : parsed.operations;
    const tokenVal = els.editRestAuthToken.value;
    const payload = {
        baseUrl: els.editRestBaseUrl.value.trim(),
        authType: els.editRestAuthType.value,
        authHeader: els.editRestAuthHeader.value.trim() || null,
        readOnly: Boolean(els.editRestReadonly.checked),
        resources
    };
    if (operations !== undefined) {
        payload.operations = operations;
    }
    if (tokenVal === "") {
        payload.clearAuthToken = true;
    } else if (tokenVal !== "***") {
        payload.authToken = tokenVal;
    }

    const res = await apiJson(`/api/v1/rest/${encodeURIComponent(restId)}`, {
        method: "PATCH",
        body: JSON.stringify(payload),
        actionLabel: `Update rest:${restId}`,
        retryFn: () => submitEditRest(),
        isMutation: true
    });
    if (!res.ok) {
        setEditRestError(res.data?.error || `Update REST failed (${res.status})`);
        return;
    }
    closeWorkspacePanel(els.editRestModal);
    await loadCellInfo();
    if (state.activeView && (state.activeView.kind === "rest" || state.activeView.kind === "rest-ops") && state.activeView.id === restId) {
        const updated = (state.cellInfo?.restDatasources || []).find(r => r.id === restId);
        if (state.activeView.kind === "rest" && updated) {
            const matchRes = (updated.resources || []).find(r => r.name === state.activeView.table);
            if (matchRes) {
                state.activeView.meta = matchRes;
                await reloadActiveViewRows();
            } else {
                clearWorkspaceGrid({ clearLastDisplayed: true });
            }
        } else if (updated) {
            openRestOperationsGrid(updated);
        }
    }
    showBanner("ok", `Updated REST datasource rest:${restId}.`);
}

export async function deleteRestDatasource() {
    const restId = state.restEditingId;
    if (!restId) return;
    if (!confirmDestructiveAction(`Unlink external REST datasource 'rest:${restId}' from this Datasheet?`)) {
        return;
    }
    setEditRestError("");
    const res = await apiJson(`/api/v1/rest/${encodeURIComponent(restId)}`, {
        method: "DELETE",
        actionLabel: `Unlink rest:${restId}`,
        retryFn: () => deleteRestDatasource(),
        isMutation: true
    });
    if (!res.ok) {
        setEditRestError(res.data?.error || `Unlink failed (${res.status})`);
        return;
    }
    closeWorkspacePanel(els.editRestModal);
    if (state.activeView && (state.activeView.kind === "rest" || state.activeView.kind === "rest-ops") && state.activeView.id === restId) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadCellInfo({ autoOpenDefault: false });
    showBanner("ok", `Unlinked REST datasource rest:${restId}.`);
}

export function wireRestModalsEvents() {
    ensureOaSpecEditor();
    ensureRestConfigCmEditor();
    ensureEditRestResourcesEditor();
    // Edit REST modal events
    if (els.editRestClose) els.editRestClose.addEventListener("click", () => closeWorkspacePanel(els.editRestModal));
    if (els.editRestRenameBtn) els.editRestRenameBtn.addEventListener("click", () => void renameRestDatasource());
    if (els.editRestSubmit) els.editRestSubmit.addEventListener("click", () => void submitEditRest());
    if (els.editRestDeleteBtn) els.editRestDeleteBtn.addEventListener("click", () => void deleteRestDatasource());
    // REST / OpenAPI modal events
    els.restModalClose.addEventListener("click", () => closeWorkspacePanel(els.restModal));
    els.restTabBtnOpenApi.addEventListener("click", () => switchRestModalTab("openapi"));
    els.restTabBtnManual.addEventListener("click", () => switchRestModalTab("manual"));
    els.oaPresetOpenAi.addEventListener("click", () => {
        els.oaId.value = "openai";
        els.oaBaseUrl.value = "";
        els.oaAuthType.value = "BEARER";
        els.oaAuthToken.value = "${OPENAI_API_KEY}";
        els.oaSpecUrl.value = "";
        setOaSpecTextValue(OPENAI_OPENAPI_PRESET_YAML);
        els.oaIncludeTags.value = "";
        els.oaIncludePaths.value = "";
        state.selectedPreviewPaths = null;
    });
    els.oaPresetSelf.addEventListener("click", () => {
        els.oaId.value = "self-openapi";
        els.oaBaseUrl.value = "";
        els.oaAuthType.value = "NONE";
        els.oaAuthToken.value = "";
        setOaSpecTextValue("");
        els.oaSpecUrl.value = `${window.location.origin}${dsUrl("/api/v1/endpoints/openapi.json")}`;
        els.oaIncludeTags.value = "";
        els.oaIncludePaths.value = "";
        state.selectedPreviewPaths = null;
    });
    els.oaFileInput.addEventListener("change", async () => {
        const file = els.oaFileInput.files && els.oaFileInput.files[0];
        if (!file) return;
        setOaSpecTextValue(await file.text());
        els.oaSpecUrl.value = "";
        if (!els.oaId.value.trim()) {
            els.oaId.value = file.name.replace(/\.(json|ya?ml)$/i, "").replace(/[^a-zA-Z0-9_-]/g, "-");
        }
        state.selectedPreviewPaths = null;
    });
    els.oaPreviewBtn.addEventListener("click", previewOpenApiSpec);
    els.restLinkSubmit.addEventListener("click", submitLinkRest);
}
