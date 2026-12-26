import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { actions as appActions } from "./actions.js";
import { state } from "./state.js";
import { confirmDestructiveAction, escapeHtml, populateDatasheetTypeSelect } from "./utils.js";
import { apiJson } from "./api.js";
import { loadSiteInfo } from "./sidebar.js";

export function setTypesStatus(kind, message) {
    if (!els.typesStatus) return;
    if (!message) {
        els.typesStatus.className = "inline-status hidden";
        els.typesStatus.textContent = "";
        return;
    }
    els.typesStatus.className = `inline-status ${kind || ""}`.trim();
    els.typesStatus.textContent = message;
}

export function renderDatasheetTypesPanel() {
    if (!els.typesList) return;
    const types = state.datasheetTypes || [];
    els.typesList.innerHTML = "";
    for (const t of types) {
        const card = document.createElement("div");
        card.className = "type-card";
        card.dataset.typeName = t.name;

        const info = document.createElement("div");
        info.className = "type-card-info";
        const badges = [`<span class="ds-badge">${escapeHtml(t.baseType || "STRING")}</span>`];
        if (t.builtIn) badges.push(`<span class="ds-badge">Built-in</span>`);
        else if (t.sourceUri && (t.sourceSiteId || t.sourceCellId) && (t.sourceSiteId || t.sourceCellId) !== state.siteInfo?.siteId) badges.push(`<span class="ds-badge ok">Linked ds://</span>`);
        else if (t.pluginRef) badges.push(`<span class="ds-badge ok">Plugin</span>`);
        else badges.push(`<span class="ds-badge">Declarative</span>`);
        if (t.shareable) badges.push(`<span class="ds-badge ok">Shared</span>`);

        const pluginLabel = t.pluginName ? (t.runtime ? `${t.runtime}:${t.pluginName}` : t.pluginName) : "";
        info.innerHTML = `
            <div class="type-card-title"><strong>${escapeHtml(t.name)}</strong> ${badges.join(" ")}</div>
            <div class="form-hint">${escapeHtml(t.description || "")}${t.sourceUri ? ` · <code>${escapeHtml(t.sourceUri)}</code>` : ""}${pluginLabel ? ` · plugin: <code>${escapeHtml(pluginLabel)}</code>` : ""}</div>
        `;
        card.appendChild(info);

        const actions = document.createElement("div");
        actions.className = "type-card-actions";
        if (!t.builtIn) {
            const shareBtn = document.createElement("button");
            shareBtn.type = "button";
            shareBtn.className = "btn-mini";
            shareBtn.textContent = t.shareable ? "Unshare" : "Share ds://";
            shareBtn.addEventListener("click", () => void toggleShareDatasheetType(t.name, !t.shareable));
            actions.appendChild(shareBtn);

            const delBtn = document.createElement("button");
            delBtn.type = "button";
            delBtn.className = "btn-danger-mini";
            delBtn.textContent = "Remove";
            delBtn.addEventListener("click", () => void removeDatasheetType(t.name));
            actions.appendChild(delBtn);
        }
        card.appendChild(actions);
        els.typesList.appendChild(card);
    }

    if (els.typeTestSelect) {
        const prev = els.typeTestSelect.value;
        populateDatasheetTypeSelect(els.typeTestSelect, prev || (types.find(t => !t.builtIn)?.name || "STRING"));
    }
}

export async function refreshDatasheetTypes() {
    const res = await apiJson("/api/v1/types", {
        actionLabel: "Load Datasheet types",
        retryFn: () => refreshDatasheetTypes(),
        isMutation: false
    });
    if (!res.ok) {
        setTypesStatus("error", res.data?.error || `Failed to load types (${res.status})`);
        return;
    }
    state.datasheetTypes = Array.isArray(res.data?.types) ? res.data.types : [];
    renderDatasheetTypesPanel();
}

export async function openTypesModal() {
    if (!els.typesModal) return;
    setTypesStatus("", "");
    if (els.typeTestResult) {
        els.typeTestResult.className = "inline-status hidden";
        els.typeTestResult.textContent = "";
    }
    openWorkspacePanel(els.typesModal);
    await refreshDatasheetTypes();
}

export async function registerCustomTypeFromUi() {
    const name = (els.typeNameInput?.value || "").trim().toUpperCase();
    if (!name) {
        setTypesStatus("error", "Type name is required.");
        return;
    }
    const enumRaw = (els.typeEnumInput?.value || "").trim();
    const enumValues = enumRaw ? enumRaw.split(",").map(s => s.trim()).filter(Boolean) : [];
    let pattern = (els.typePatternInput?.value || "").trim() || null;
    if (!pattern && enumValues.length > 0) {
        const escaped = enumValues.map(v => v.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"));
        pattern = `^(${escaped.join("|")})$`;
    }
    const pluginRaw = (els.typePluginInput?.value || "").trim();
    let runtime = null;
    let pluginName = null;
    if (pluginRaw) {
        const colonIdx = pluginRaw.indexOf(":");
        if (colonIdx > 0) {
            runtime = pluginRaw.slice(0, colonIdx).trim();
            pluginName = pluginRaw.slice(colonIdx + 1).trim() || null;
        } else {
            pluginName = pluginRaw;
        }
    }
    const payload = {
        name,
        baseType: els.typeBaseSelect?.value || "STRING",
        description: (els.typeDescInput?.value || "").trim() || null,
        pattern,
        runtime,
        pluginName,
        placeholder: (els.typePlaceholderInput?.value || "").trim() || null,
        shareable: Boolean(els.typeShareableInput?.checked)
    };
    const res = await apiJson("/api/v1/types", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Register Datasheet type '${name}'`,
        retryFn: () => registerCustomTypeFromUi(),
        isMutation: true
    });
    if (!res.ok) {
        setTypesStatus("error", res.data?.error || `Failed to register type (${res.status})`);
        return;
    }
    if (els.typeNameInput) els.typeNameInput.value = "";
    if (els.typeDescInput) els.typeDescInput.value = "";
    if (els.typePatternInput) els.typePatternInput.value = "";
    if (els.typePluginInput) els.typePluginInput.value = "";
    if (els.typeEnumInput) els.typeEnumInput.value = "";
    if (els.typePlaceholderInput) els.typePlaceholderInput.value = "";
    setTypesStatus("ok", `Registered Datasheet type '${res.data?.type?.name || name}'.`);
    await Promise.all([refreshDatasheetTypes(), loadSiteInfo({ autoOpenDefault: false })]);
}

export async function toggleShareDatasheetType(name, shareable) {
    const res = await apiJson(`/api/v1/types/${encodeURIComponent(name)}/share`, {
        method: "POST",
        body: JSON.stringify({ shareable }),
        actionLabel: `Update sharing for type '${name}'`,
        retryFn: () => toggleShareDatasheetType(name, shareable),
        isMutation: true
    });
    if (!res.ok) {
        setTypesStatus("error", res.data?.error || `Failed to update sharing (${res.status})`);
        return;
    }
    setTypesStatus("ok", `${shareable ? "Shared" : "Unshared"} type '${name}'.`);
    await Promise.all([refreshDatasheetTypes(), loadSiteInfo({ autoOpenDefault: false })]);
}

export async function removeDatasheetType(name) {
    if (!confirmDestructiveAction(`Remove custom Datasheet type '${name}'?`)) {
        return;
    }
    const res = await apiJson(`/api/v1/types/${encodeURIComponent(name)}`, {
        method: "DELETE",
        actionLabel: `Remove Datasheet type '${name}'`,
        retryFn: () => removeDatasheetType(name),
        isMutation: true
    });
    if (!res.ok) {
        setTypesStatus("error", res.data?.error || `Failed to remove type (${res.status})`);
        return;
    }
    setTypesStatus("ok", `Removed Datasheet type '${name}'.`);
    await Promise.all([refreshDatasheetTypes(), loadSiteInfo({ autoOpenDefault: false })]);
}

export async function testCustomTypeValueFromUi() {
    const name = els.typeTestSelect?.value || "";
    if (!name || !els.typeTestResult) return;
    const value = els.typeTestValue?.value ?? "";
    const res = await apiJson(`/api/v1/types/${encodeURIComponent(name)}/validate`, {
        method: "POST",
        body: JSON.stringify({ value }),
        actionLabel: `Validate value for '${name}'`,
        retryFn: () => testCustomTypeValueFromUi(),
        isMutation: false
    });
    if (res.ok && res.data?.valid) {
        els.typeTestResult.className = "inline-status ok";
        els.typeTestResult.textContent = `Valid! Normalized: ${JSON.stringify(res.data.normalizedValue)} · Formatted: ${res.data.formattedValue ?? ""}`;
    } else {
        els.typeTestResult.className = "inline-status error";
        els.typeTestResult.textContent = res.data?.error || "Invalid value";
    }
}

export async function discoverPeerTypesFromUi() {
    const peerBaseUrl = (els.typePeerUrl?.value || "").trim();
    if (!peerBaseUrl || !els.typePeerDiscovered) return;
    const res = await apiJson("/api/v1/types/discover", {
        method: "POST",
        body: JSON.stringify({ peerBaseUrl }),
        actionLabel: `Discover types from ${peerBaseUrl}`,
        retryFn: () => discoverPeerTypesFromUi(),
        isMutation: false
    });
    if (!res.ok) {
        setTypesStatus("error", res.data?.error || `Discover failed (${res.status})`);
        return;
    }
    const discovered = res.data?.types || [];
    els.typePeerDiscovered.innerHTML = "";
    if (discovered.length === 0) {
        els.typePeerDiscovered.innerHTML = `<div class="form-hint">No shared types published by peer.</div>`;
        return;
    }
    for (const t of discovered) {
        const chip = document.createElement("button");
        chip.type = "button";
        chip.className = "btn-mini";
        chip.textContent = `Use ${t.name} (${t.baseType})`;
        chip.addEventListener("click", () => {
            if (els.typeLinkUri) els.typeLinkUri.value = t.sourceUri || `ds://${t.sourceSiteId || t.sourceCellId}/types/${t.name}`;
        });
        els.typePeerDiscovered.appendChild(chip);
    }
    setTypesStatus("ok", `Discovered ${discovered.length} shared type(s) from peer.`);
}

export async function linkPeerTypeFromUi() {
    const typeUri = (els.typeLinkUri?.value || "").trim();
    if (!typeUri) {
        setTypesStatus("error", "Enter a ds:// type URI to link.");
        return;
    }
    const peerBaseUrl = (els.typePeerUrl?.value || "").trim() || null;
    const localName = (els.typeLinkLocalName?.value || "").trim() || null;
    const res = await apiJson("/api/v1/types/link", {
        method: "POST",
        body: JSON.stringify({ typeUri, peerBaseUrl, localName }),
        actionLabel: `Link peer Datasheet type ${typeUri}`,
        retryFn: () => linkPeerTypeFromUi(),
        isMutation: true
    });
    if (!res.ok) {
        setTypesStatus("error", res.data?.error || `Link failed (${res.status})`);
        return;
    }
    setTypesStatus("ok", `Linked remote type '${res.data?.type?.name}'.`);
    await Promise.all([refreshDatasheetTypes(), loadSiteInfo({ autoOpenDefault: false })]);
}

export function wireTypesModalEvents() {
    // Datasheet Types Workbench events
    if (els.typesBtn) {
        els.typesBtn.addEventListener("click", () => void openTypesModal());
    }
    if (els.typesModalClose) {
        els.typesModalClose.addEventListener("click", () => closeWorkspacePanel(els.typesModal));
    }
    if (els.typesRefreshBtn) {
        els.typesRefreshBtn.addEventListener("click", () => void refreshDatasheetTypes());
    }
    if (els.typeRegisterBtn) {
        els.typeRegisterBtn.addEventListener("click", () => void registerCustomTypeFromUi());
    }
    if (els.typeTestBtn) {
        els.typeTestBtn.addEventListener("click", () => void testCustomTypeValueFromUi());
    }
    if (els.typeDiscoverPeerBtn) {
        els.typeDiscoverPeerBtn.addEventListener("click", () => void discoverPeerTypesFromUi());
    }
    if (els.typeLinkBtn) {
        els.typeLinkBtn.addEventListener("click", () => void linkPeerTypeFromUi());
    }
    if (els.typeEditCodeBtn) {
        els.typeEditCodeBtn.addEventListener("click", () => {
            const raw = (els.typePluginInput?.value || "").trim();
            const colonIdx = raw.indexOf(":");
            const runtime = colonIdx > 0 ? raw.slice(0, colonIdx).trim().toLowerCase() : "";
            const pluginName = colonIdx > 0 ? raw.slice(colonIdx + 1).trim() : raw;
            appActions.openCodeForPlugin?.(pluginName, {
                kind: "TYPE",
                language: runtime.includes("python") ? "python" : (runtime === "js" ? "js" : "java"),
                pluginName: pluginName || (els.typeNameInput?.value || "").trim()
            });
        });
    }
}
