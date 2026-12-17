import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import {
    confirmDestructiveAction,
    copyText,
    escapeHtml,
    formatApiErrorMessage,
    migrateDatasourceViewStateKeys,
    showBanner
} from "./utils.js";
import { apiJson, fetchTablesForDatasource } from "./api.js";
import { updateContextualControls, updatePaginationBar } from "./view-state.js";
import { openDsTable, reloadActiveViewRows } from "./views-loader.js";
import { clearWorkspaceGrid, loadCellInfo } from "./sidebar.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";

export function defaultResourceNameForDatasource(dsId) {
    return String(dsId || "").replace(/:/g, "-");
}

export function setExposeReadOnly(readOnly) {
    state.exposeReadOnly = Boolean(readOnly);
    if (els.exposeModeRw) els.exposeModeRw.classList.toggle("active", !state.exposeReadOnly);
    if (els.exposeModeRo) els.exposeModeRo.classList.toggle("active", state.exposeReadOnly);
}

export function datasourceSupportsSqlQuery(datasourceId, kind) {
    if (kind === "SQL" || kind === "VIEW") return true;
    if (kind === "DS") {
        const bare = String(datasourceId || "").replace(/^ds:/i, "");
        const ds = (state.cellInfo?.dsDatasources || []).find(
            d => String(d.id || "").toLowerCase() === bare.toLowerCase()
        );
        return Boolean(ds && ds.allowQuery);
    }
    if (kind === "PROGRAMMATIC") {
        const bare = String(datasourceId || "").replace(/^prog:/i, "");
        const prog = (state.cellInfo?.programmaticDatasources || []).find(
            p => String(p.id || "").toLowerCase() === bare.toLowerCase()
        );
        return Boolean(prog && prog.supportsQuery);
    }
    return false;
}

export function updateExposeQueryToggle(datasourceId, kind, explicitChecked = null) {
    const supported = datasourceSupportsSqlQuery(datasourceId, kind);
    if (els.exposeAllowQuery) {
        els.exposeAllowQuery.disabled = !supported;
        els.exposeAllowQuery.checked = supported ? (explicitChecked != null ? Boolean(explicitChecked) : true) : false;
    }
    if (els.exposeAllowQueryWrap) {
        els.exposeAllowQueryWrap.classList.toggle("is-disabled", !supported);
        els.exposeAllowQueryWrap.title = supported
            ? "Allow parameterized SQL queries against this ds:// resource"
            : `SQL queries are not supported by ${kind} datasources`;
    }
}

export function updateExposeUriPreview() {
    if (!els.exposeUriPreview) return;
    const cellId = state.cellInfo?.cellId || "cell";
    const name = els.exposeResourceName.value.trim()
        || defaultResourceNameForDatasource(els.exposeDatasourceSelect.value)
        || "resource";
    const canonicalUri = `ds://${cellId}/resources/${name}`;
    els.exposeUriPreview.textContent = canonicalUri;

    if (els.exposeScopedHint) {
        const selected = Array.from(state.exposeSelectedTables);
        if (selected.length === 1) {
            els.exposeScopedHint.textContent = `Table-scoped URI: ${canonicalUri}/${selected[0]}`;
            els.exposeScopedHint.classList.remove("hidden");
        } else {
            els.exposeScopedHint.textContent = "";
            els.exposeScopedHint.classList.add("hidden");
        }
    }
}

export function renderExposeTableChips() {
    if (!els.exposeTablesPicker) return;
    els.exposeTablesPicker.innerHTML = "";

    const allChip = document.createElement("button");
    allChip.type = "button";
    allChip.className = `table-chip${state.exposeSelectedTables.size === 0 ? " active" : ""}`;
    allChip.dataset.table = "__all__";
    allChip.textContent = state.exposeAvailableTables.length > 0
        ? `All tables (${state.exposeAvailableTables.length})`
        : "All tables";
    allChip.addEventListener("click", () => {
        state.exposeSelectedTables.clear();
        renderExposeTableChips();
        updateExposeUriPreview();
    });
    els.exposeTablesPicker.appendChild(allChip);

    for (const table of state.exposeAvailableTables) {
        const chip = document.createElement("button");
        chip.type = "button";
        const isSelected = state.exposeSelectedTables.has(table);
        chip.className = `table-chip${isSelected ? " active" : ""}`;
        chip.dataset.table = table;
        chip.textContent = isSelected ? `✓ ${table}` : table;
        chip.addEventListener("click", () => {
            if (state.exposeSelectedTables.has(table)) {
                state.exposeSelectedTables.delete(table);
            } else {
                state.exposeSelectedTables.add(table);
            }
            renderExposeTableChips();
            updateExposeUriPreview();
        });
        els.exposeTablesPicker.appendChild(chip);
    }
}

export async function loadExposeTables(datasourceId, preselectedTables = []) {
    if (els.exposeTablesPicker) {
        els.exposeTablesPicker.innerHTML = `<span class="form-hint">Loading tables…</span>`;
    }
    const tables = await fetchTablesForDatasource(datasourceId, () => loadExposeTables(datasourceId, preselectedTables));
    state.exposeAvailableTables = tables;
    state.exposeSelectedTables = new Set(
        (preselectedTables || [])
            .map(req => tables.find(t => t.toLowerCase() === String(req).toLowerCase()) || req)
            .filter(Boolean)
    );
    renderExposeTableChips();
    updateExposeUriPreview();
}

export function populateExposeDatasourceSelect(defaultDatasourceId = null) {
    const info = state.cellInfo || {};
    const options = [];
    for (const ds of info.datasources || []) {
        options.push({ value: ds.id, label: `${ds.id} (SQL · ${ds.databaseProduct})`, kind: "SQL" });
    }
    for (const rs of info.restDatasources || []) {
        options.push({ value: `rest:${rs.id}`, label: `rest:${rs.id} (REST)`, kind: "REST" });
    }
    for (const ds of info.dsDatasources || []) {
        options.push({
            value: ds.datasourceId || `ds:${ds.id}`,
            label: `${ds.datasourceId || "ds:" + ds.id} (ds:// · ${ds.cellId})`,
            kind: "DS"
        });
    }
    for (const prog of info.programmaticDatasources || []) {
        options.push({
            value: prog.datasourceId || `prog:${prog.id}`,
            label: `${prog.datasourceId || "prog:" + prog.id} (Programmatic · ${prog.pluginName})`,
            kind: "PROGRAMMATIC"
        });
    }
    for (const f of info.fileDatasources || []) {
        options.push({
            value: f.datasourceId || `file:${f.id}`,
            label: `${f.datasourceId || "file:" + f.id} (${f.format || "FILE"})`,
            kind: "FILE"
        });
    }
    if ((info.derivedDatasources || []).length > 0) {
        options.push({
            value: "views",
            label: `views (Views · ${info.derivedDatasources.length})`,
            kind: "VIEW"
        });
    }
    for (const repo of info.gitRepos || []) {
        options.push({ value: `git:${repo}`, label: `git:${repo} (Git)`, kind: "GIT" });
    }
    if (info.systemDatasource) {
        options.push({
            value: info.systemDatasource.id || "cell:system",
            label: `${info.systemDatasource.id || "cell:system"} (System)`,
            kind: "SYSTEM"
        });
    }
    for (const sysDs of info.systemDatasources || []) {
        if (!sysDs?.id || sysDs.id === "cell:system") continue;
        options.push({
            value: sysDs.id,
            label: `${sysDs.id} (System)`,
            kind: sysDs.kind || "SYSTEM"
        });
        for (const child of sysDs.children || []) {
            if (child?.id) {
                options.push({
                    value: child.id,
                    label: `${child.id} (System)`,
                    kind: child.kind || sysDs.kind || "SYSTEM"
                });
            }
        }
    }

    els.exposeDatasourceSelect.innerHTML = "";
    for (const optInfo of options) {
        const opt = document.createElement("option");
        opt.value = optInfo.value;
        opt.textContent = optInfo.label;
        opt.dataset.kind = optInfo.kind;
        els.exposeDatasourceSelect.appendChild(opt);
    }

    if (defaultDatasourceId && options.some(o => o.value === defaultDatasourceId)) {
        els.exposeDatasourceSelect.value = defaultDatasourceId;
    }
}

export async function openExposeResourceModal(defaultDatasourceId = null, preselectedTables = []) {
    if (!els.exposeModal) return;
    state.exposeEditingName = null;
    populateExposeDatasourceSelect(defaultDatasourceId);

    const dsId = els.exposeDatasourceSelect.value;
    const selectedKind = els.exposeDatasourceSelect.selectedOptions[0]?.dataset?.kind || "SQL";
    const slug = (dsId === "views" && Array.isArray(preselectedTables) && preselectedTables.length === 1)
        ? preselectedTables[0]
        : defaultResourceNameForDatasource(dsId);

    els.exposeModalTitle.textContent = "Share Datasource via ds://";
    els.exposeDatasourceSelect.disabled = false;
    els.exposeResourceName.disabled = false;
    els.exposeResourceName.value = slug;
    els.exposeResourceName.dataset.autoSlug = slug;
    els.exposeDescription.value = "";
    setExposeReadOnly(false);
    updateExposeQueryToggle(dsId, selectedKind, null);
    els.exposeEnabled.checked = true;
    els.exposeDeleteBtn.classList.add("hidden");
    els.exposeFooterHint.textContent = "Other Datasheet Cells can discover and link this URI.";
    els.exposeSubmit.textContent = "Share Resource";
    els.exposeError.classList.add("hidden");
    els.exposeError.textContent = "";

    updateExposeUriPreview();
    openWorkspacePanel(els.exposeModal);
    await loadExposeTables(dsId, preselectedTables);
}

export async function openEditExposedResourceModal(resourceSummary) {
    if (!els.exposeModal || !resourceSummary) return;
    state.exposeEditingName = resourceSummary.resourceName;
    populateExposeDatasourceSelect(resourceSummary.datasourceId);

    const dsId = resourceSummary.datasourceId;
    const selectedKind = resourceSummary.sourceKind
        || els.exposeDatasourceSelect.selectedOptions[0]?.dataset?.kind
        || "SQL";

    els.exposeModalTitle.textContent = `Edit ds:// Resource · ${resourceSummary.resourceName}`;
    els.exposeDatasourceSelect.disabled = true;
    els.exposeResourceName.disabled = true;
    els.exposeResourceName.value = resourceSummary.resourceName;
    els.exposeResourceName.dataset.autoSlug = resourceSummary.resourceName;
    els.exposeDescription.value = resourceSummary.description || "";
    setExposeReadOnly(Boolean(resourceSummary.configuredReadOnly ?? resourceSummary.readOnly));
    updateExposeQueryToggle(dsId, selectedKind, Boolean(resourceSummary.configuredAllowQuery ?? resourceSummary.allowQuery));
    els.exposeEnabled.checked = resourceSummary.enabled !== false;
    els.exposeDeleteBtn.classList.remove("hidden");
    els.exposeFooterHint.textContent = "Changes take effect immediately for all consumers.";
    els.exposeSubmit.textContent = "Save Changes";
    els.exposeError.classList.add("hidden");
    els.exposeError.textContent = "";

    updateExposeUriPreview();
    openWorkspacePanel(els.exposeModal);
    await loadExposeTables(dsId, resourceSummary.includedTables || []);
}

export async function submitExposeResource() {
    const datasourceId = els.exposeDatasourceSelect.value;
    const resourceName = els.exposeResourceName.value.trim();
    const description = els.exposeDescription.value.trim() || null;
    const includedTables = Array.from(state.exposeSelectedTables);
    const readOnly = state.exposeReadOnly;
    const allowQuery = Boolean(els.exposeAllowQuery && !els.exposeAllowQuery.disabled && els.exposeAllowQuery.checked);
    const enabled = els.exposeEnabled.checked;

    els.exposeError.classList.add("hidden");
    els.exposeError.textContent = "";

    const isEditing = Boolean(state.exposeEditingName);
    const res = isEditing
        ? await apiJson(`/api/v1/resources/${encodeURIComponent(state.exposeEditingName)}`, {
            method: "PATCH",
            body: JSON.stringify({ description, includedTables, readOnly, allowQuery, enabled }),
            actionLabel: `Update ds:// resource '${state.exposeEditingName}'`,
            retryFn: () => submitExposeResource(),
            isMutation: true
        })
        : await apiJson("/api/v1/resources", {
            method: "POST",
            body: JSON.stringify({
                datasourceId,
                resourceName: resourceName || null,
                description,
                includedTables,
                readOnly,
                allowQuery,
                enabled
            }),
            actionLabel: `Share '${datasourceId}' via ds://`,
            retryFn: () => submitExposeResource(),
            isMutation: true
        });

    if (!res.ok) {
        els.exposeError.textContent = res.data?.error || `Failed to save ds:// resource (${res.status})`;
        els.exposeError.classList.remove("hidden");
        return;
    }

    closeWorkspacePanel(els.exposeModal);
    await loadCellInfo();
    showBanner("ok", isEditing
        ? `Updated ${res.data.resourceUri}`
        : `Shared ${datasourceId} at ${res.data.resourceUri}`);
}

export async function toggleExposedResourceEnabled(resourceSummary) {
    const res = await apiJson(`/api/v1/resources/${encodeURIComponent(resourceSummary.resourceName)}`, {
        method: "PATCH",
        body: JSON.stringify({ enabled: !resourceSummary.enabled }),
        actionLabel: `${resourceSummary.enabled ? "Disable" : "Enable"} ds:// resource '${resourceSummary.resourceName}'`,
        retryFn: () => toggleExposedResourceEnabled(resourceSummary),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to update exposed resource: ${res.data?.error || res.status}`);
        }
        return;
    }
    await loadCellInfo();
    showBanner("ok", `${res.data.resourceUri} is now ${res.data.enabled ? "enabled" : "disabled"}.`);
}

export async function unexposeResource(resourceName) {
    if (!confirmDestructiveAction(
        `Unshare ds:// resource '${resourceName}'? Peer Cells will no longer be able to access it.`
    )) {
        return;
    }
    const res = await apiJson(`/api/v1/resources/${encodeURIComponent(resourceName)}`, {
        method: "DELETE",
        actionLabel: `Unshare ds:// resource '${resourceName}'`,
        retryFn: () => unexposeResource(resourceName),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to unshare resource: ${res.data?.error || res.status}`);
        }
        return;
    }
    if (els.exposeModal && !els.exposeModal.classList.contains("hidden") && state.exposeEditingName === resourceName) {
        closeWorkspacePanel(els.exposeModal);
    }
    const wasActiveExposed = Boolean(
        state.activeView &&
        state.activeView.kind === "exposed" &&
        String(state.activeView.id || "").toLowerCase() === String(resourceName || "").toLowerCase()
    );
    if (wasActiveExposed) {
        clearWorkspaceGrid({ syncLocation: false });
    }
    await loadCellInfo({ autoOpenDefault: wasActiveExposed });
    showBanner("ok", `Unshared ds:// resource '${resourceName}'.`);
}

export function knownPeersForDiscovery() {
    const peers = [];
    const selfId = state.cellInfo?.cellId;
    const selfUrl = window.location.origin;
    if (selfId) {
        peers.push({ label: `This Cell (${selfId})`, cellId: selfId, target: selfUrl, isSelf: true });
    }
    const peerMap = state.cellInfo?.peers || {};
    for (const [peerId, baseUrl] of Object.entries(peerMap)) {
        if (selfId && peerId.toLowerCase() === selfId.toLowerCase()) continue;
        peers.push({ label: peerId, cellId: peerId, target: baseUrl || peerId, isSelf: false });
    }
    return peers;
}

export function updatePeerUrlHint() {
    if (!els.dsPeerUrlLabel) return;
    const raw = (els.dsResourceUri?.value || "").trim();
    const match = /^ds:\/\/([^/?#]+)/i.exec(raw);
    if (!match) {
        els.dsPeerUrlLabel.textContent = "Peer Cell Base URL (optional if peer cellId is known)";
        return;
    }
    const cellId = match[1];
    const selfId = state.cellInfo?.cellId;
    const peerMap = state.cellInfo?.peers || {};
    const known = (selfId && selfId.toLowerCase() === cellId.toLowerCase())
        || Object.keys(peerMap).some(k => k.toLowerCase() === cellId.toLowerCase());
    els.dsPeerUrlLabel.textContent = known
        ? `Peer Cell Base URL (auto-resolved for '${cellId}' — override optional)`
        : `Peer Cell Base URL (required for unknown peer '${cellId}')`;
}

export function renderPeerPills(activeTarget = null) {
    if (!els.dsPeerPills) return;
    els.dsPeerPills.innerHTML = "";
    for (const peer of knownPeersForDiscovery()) {
        const pill = document.createElement("button");
        pill.type = "button";
        pill.className = `peer-pill${activeTarget === peer.target ? " active" : ""}`;
        pill.dataset.peerId = peer.cellId;
        pill.textContent = peer.label;
        pill.title = `Discover shared ds:// resources on ${peer.cellId}`;
        pill.addEventListener("click", () => {
            els.dsDiscoverInput.value = peer.target;
            renderPeerPills(peer.target);
            void discoverPeerResources(peer.target);
        });
        els.dsPeerPills.appendChild(pill);
    }
}

export async function discoverPeerResources(explicitTarget = null) {
    const target = (explicitTarget ?? els.dsDiscoverInput.value).trim();
    els.dsError.classList.add("hidden");
    els.dsError.textContent = "";
    if (!target) {
        els.dsError.textContent = "Enter a peer Cell URL (e.g. http://127.0.0.1:8080) or registered cellId.";
        els.dsError.classList.remove("hidden");
        return;
    }

    els.dsDiscoveredList.classList.remove("hidden");
    els.dsDiscoveredList.innerHTML = `<div class="form-hint">Discovering ds:// resources on ${escapeHtml(target)}…</div>`;

    const res = await apiJson("/api/v1/ds/discover", {
        method: "POST",
        body: JSON.stringify({ peerBaseUrl: target }),
        actionLabel: `Discover ds:// resources on ${target}`,
        retryFn: () => discoverPeerResources(explicitTarget),
        isMutation: false
    });
    if (!res.ok) {
        els.dsDiscoveredList.classList.add("hidden");
        els.dsError.textContent = res.data?.error || `Peer discovery failed (${res.status})`;
        els.dsError.classList.remove("hidden");
        return;
    }

    state.dsDiscoveredPeer = res.data;
    const resources = res.data.exposedResources || [];
    els.dsDiscoveredList.innerHTML = "";

    if (resources.length === 0) {
        els.dsDiscoveredList.innerHTML = `<div class="form-hint">Cell <code>${escapeHtml(res.data.cellId || target)}</code> has no shared ds:// resources yet.</div>`;
        return;
    }

    for (const item of resources) {
        const card = document.createElement("button");
        card.type = "button";
        card.className = "discovered-card";
        card.dataset.resourceUri = item.resourceUri;
        card.disabled = item.enabled === false;
        const tables = (item.tables || []).length > 0 ? item.tables.join(", ") : "no tables";
        card.innerHTML = `
            <div class="discovered-card-top">
                <span class="discovered-card-name">${escapeHtml(item.resourceName)}</span>
                <span class="discovered-card-badges">
                    <span class="ds-badge">${escapeHtml(item.sourceKind || "SQL")}</span>
                    <span class="ds-badge ${item.readOnly ? "ro" : "ok"}">${item.readOnly ? "RO" : "RW"}</span>
                    ${item.enabled === false ? `<span class="ds-badge off">Disabled</span>` : ""}
                </span>
            </div>
            <div class="discovered-card-uri">${escapeHtml(item.resourceUri)}</div>
            <div class="discovered-card-tables">Tables: ${escapeHtml(tables)}${item.description ? ` · ${escapeHtml(item.description)}` : ""}</div>
        `;
        card.addEventListener("click", () => {
            els.dsDiscoveredList.querySelectorAll(".discovered-card").forEach(c => c.classList.remove("selected"));
            card.classList.add("selected");
            els.dsResourceUri.value = item.resourceUri;
            els.dsPeerBaseUrl.value = res.data.baseUrl || "";
            if (!els.dsLocalId.value.trim()) {
                els.dsLocalId.placeholder = item.resourceName;
            }
            updatePeerUrlHint();
            void previewExternalDs();
        });
        els.dsDiscoveredList.appendChild(card);
    }
}

export function openLinkDsModal() {
    if (!els.dsModal) return;
    state.dsDiscoveredPeer = null;
    els.dsDiscoverInput.value = "";
    els.dsDiscoveredList.classList.add("hidden");
    els.dsDiscoveredList.innerHTML = "";
    els.dsResourceUri.value = "";
    els.dsPeerBaseUrl.value = "";
    els.dsLocalId.value = "";
    els.dsLocalId.placeholder = "auto-from-uri";
    els.dsDescription.value = "";
    els.dsReadonly.checked = false;
    els.dsPreviewBox.classList.add("hidden");
    els.dsPreviewBox.innerHTML = "";
    els.dsError.classList.add("hidden");
    els.dsError.textContent = "";
    renderPeerPills();
    updatePeerUrlHint();
    openWorkspacePanel(els.dsModal);
    els.dsResourceUri.focus();
}

export async function previewExternalDs() {
    const resourceUri = els.dsResourceUri.value.trim();
    const peerBaseUrl = els.dsPeerBaseUrl.value.trim() || null;
    els.dsError.classList.add("hidden");
    els.dsError.textContent = "";

    if (!resourceUri) {
        els.dsError.textContent = "Enter a ds:// resource URI or select one from peer discovery above.";
        els.dsError.classList.remove("hidden");
        return;
    }

    els.dsPreviewBox.classList.remove("hidden");
    els.dsPreviewBox.innerHTML = `<span class="form-hint">Resolving ${escapeHtml(resourceUri)}…</span>`;
    const res = await apiJson("/api/v1/ds/preview", {
        method: "POST",
        body: JSON.stringify({ resourceUri, peerBaseUrl }),
        actionLabel: `Preview ${resourceUri}`,
        retryFn: () => previewExternalDs(),
        isMutation: false
    });
    if (!res.ok) {
        els.dsPreviewBox.classList.add("hidden");
        els.dsError.textContent = res.data?.error || `Preview failed (${res.status})`;
        els.dsError.classList.remove("hidden");
        return;
    }

    const p = res.data;
    if (!els.dsLocalId.value.trim() && p.suggestedId) {
        els.dsLocalId.placeholder = p.suggestedId;
    }
    const tableChips = (p.tables || []).map(t => `<span class="ds-preview-chip">${escapeHtml(t)}</span>`).join("")
        || `<span class="form-hint">none</span>`;
    const colChips = (p.columns || []).length > 0
        ? `<div class="form-hint">Columns: ${escapeHtml(p.columns.map(c => `${c.name}:${c.datasheetType}`).join(", "))}</div>`
        : "";

    els.dsPreviewBox.innerHTML = `
        <div class="ds-preview-header">
            <div><strong>${escapeHtml(p.targetKind)}</strong> · Cell <code>${escapeHtml(p.cellId)}</code> · Alias <code>ds:${escapeHtml(p.suggestedId)}</code></div>
            <div class="discovered-card-badges">
                <span class="ds-badge ${p.readOnly ? "ro" : "ok"}">${p.readOnly ? "Read-Only" : "Read/Write"}</span>
                ${p.allowQuery ? `<span class="ds-badge">SQL Query</span>` : ""}
            </div>
        </div>
        <div class="ds-preview-chips">${tableChips}</div>
        ${colChips}
    `;
}

export async function submitLinkExternalDs() {
    const resourceUri = els.dsResourceUri.value.trim();
    const peerBaseUrl = els.dsPeerBaseUrl.value.trim() || null;
    const id = els.dsLocalId.value.trim() || null;
    const description = els.dsDescription.value.trim() || null;
    const readOnly = els.dsReadonly.checked;

    els.dsError.classList.add("hidden");
    els.dsError.textContent = "";

    if (!resourceUri) {
        els.dsError.textContent = "Enter a ds:// resource URI to link.";
        els.dsError.classList.remove("hidden");
        return;
    }

    const res = await apiJson("/api/v1/ds", {
        method: "POST",
        body: JSON.stringify({ resourceUri, peerBaseUrl, id, description, readOnly }),
        actionLabel: `Link ${resourceUri}`,
        retryFn: () => submitLinkExternalDs(),
        isMutation: true
    });
    if (!res.ok) {
        els.dsError.textContent = res.data?.error || `Link failed (${res.status})`;
        els.dsError.classList.remove("hidden");
        return;
    }

    closeWorkspacePanel(els.dsModal);
    await loadCellInfo();
    const linked = (state.cellInfo?.dsDatasources || []).find(d => d.id === res.data.id);
    if (linked && Array.isArray(linked.tables) && linked.tables.length > 0) {
        await openDsTable(linked, linked.tables[0]);
    }
    showBanner("ok", `Linked external ds:// resource '${res.data.datasourceId}' (${(res.data.tables || []).length} table(s)).`);
}

export async function refreshExternalDs(id) {
    const res = await apiJson(`/api/v1/ds/${encodeURIComponent(id)}/refresh`, {
        method: "POST",
        actionLabel: `Sync ds:${id}`,
        retryFn: () => refreshExternalDs(id),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to sync ds:${id}: ${res.data?.error || res.status}`);
        }
        return;
    }
    await loadCellInfo();
    if (state.activeView && state.activeView.kind === "ds" && state.activeView.id === id) {
        const updated = (state.cellInfo?.dsDatasources || []).find(d => d.id === id);
        if (updated) {
            state.activeView.meta = updated;
        }
        await reloadActiveViewRows();
    }
    showBanner("ok", `Synced external ds:${id}.`);
}

export async function unlinkExternalDs(id) {
    if (!confirmDestructiveAction(`Unlink external datasource 'ds:${id}' from this Datasheet?`)) {
        return;
    }
    if (els.editDsModal && !els.editDsModal.classList.contains("hidden") && state.dsEditingId === id) {
        closeWorkspacePanel(els.editDsModal);
    }
    const res = await apiJson(`/api/v1/ds/${encodeURIComponent(id)}`, {
        method: "DELETE",
        actionLabel: `Unlink ds:${id}`,
        retryFn: () => unlinkExternalDs(id),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to unlink ds:${id}: ${res.data?.error || res.status}`);
        }
        return;
    }
    if (state.activeView && state.activeView.kind === "ds" && state.activeView.id === id) {
        state.activeView = null;
        state.schema = null;
        state.rows = [];
        els.gridTitle.textContent = "Select a table";
        els.gridSubtitle.textContent = "Uniform Cell Grid · Schema-Driven View";
        els.gridHead.innerHTML = "";
        els.gridBody.innerHTML = "";
        updateContextualControls();
        updatePaginationBar();
    }
    await loadCellInfo();
    showBanner("ok", `Unlinked external datasource ds:${id}.`);
}

export function setEditDsError(msg = "") {
    if (!els.editDsError) return;
    if (!msg) {
        els.editDsError.textContent = "";
        els.editDsError.classList.add("hidden");
    } else {
        els.editDsError.textContent = msg;
        els.editDsError.classList.remove("hidden");
    }
}

export function openEditDsModal(dsSummary) {
    if (!els.editDsModal || !dsSummary) return;
    state.dsEditingId = dsSummary.id;
    if (els.editDsTitle) els.editDsTitle.textContent = `Edit Linked ds:// · ${dsSummary.datasourceId || "ds:" + dsSummary.id}`;
    if (els.editDsRenameInput) els.editDsRenameInput.value = dsSummary.id || "";
    els.editDsUri.value = dsSummary.resourceUri || "";
    els.editDsPeerUrl.value = dsSummary.peerBaseUrl || "";
    els.editDsDescription.value = dsSummary.description || "";
    els.editDsReadonly.checked = Boolean(dsSummary.configuredReadOnly ?? dsSummary.readOnly);
    els.editDsRefresh.checked = true;
    setEditDsError("");
    openWorkspacePanel(els.editDsModal);
}

export async function renameExternalDsDatasource() {
    const id = state.dsEditingId;
    if (!id) return;
    const newId = (els.editDsRenameInput?.value || "").trim();
    setEditDsError("");
    if (!newId) {
        setEditDsError("Enter a new ds:// alias before renaming.");
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "ds" && state.activeView.id === id;
    const prevTable = state.activeView?.table || null;
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/ds/${encodeURIComponent(id)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename ds:${id} to ds:${newId}`,
        retryFn: () => renameExternalDsDatasource(),
        isMutation: true
    }));
    if (!res.ok) {
        setEditDsError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["ds"], id, finalId);
    closeWorkspacePanel(els.editDsModal);
    await loadCellInfo({ autoOpenDefault: !wasActive });
    if (wasActive) {
        const updated = (state.cellInfo?.dsDatasources || []).find(d => d.id === finalId);
        if (updated) {
            const targetTable = prevTable || (updated.tables || [])[0];
            if (targetTable) await openDsTable(updated, targetTable);
        }
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed linked ds:// datasource 'ds:${id}' to 'ds:${finalId}' (${refsTotal} internal reference(s) updated).`);
}

export async function submitEditDs() {
    const id = state.dsEditingId;
    if (!id) return;
    setEditDsError("");
    const res = await apiJson(`/api/v1/ds/${encodeURIComponent(id)}`, {
        method: "PATCH",
        body: JSON.stringify({
            peerBaseUrl: els.editDsPeerUrl.value.trim() || null,
            description: els.editDsDescription.value.trim(),
            readOnly: Boolean(els.editDsReadonly.checked),
            refresh: Boolean(els.editDsRefresh.checked)
        }),
        actionLabel: `Update ds:${id}`,
        retryFn: () => submitEditDs(),
        isMutation: true
    });
    if (!res.ok) {
        setEditDsError(res.data?.error || `Update ds:// failed (${res.status})`);
        return;
    }
    closeWorkspacePanel(els.editDsModal);
    await loadCellInfo();
    if (state.activeView && state.activeView.kind === "ds" && state.activeView.id === id) {
        const updated = (state.cellInfo?.dsDatasources || []).find(d => d.id === id);
        if (updated) state.activeView.meta = updated;
        await reloadActiveViewRows();
    }
    showBanner("ok", `Updated linked resource ds:${id}.`);
}

export function wireDsSharingEvents() {
    // Edit Linked ds:// modal events
    if (els.editDsClose) els.editDsClose.addEventListener("click", () => closeWorkspacePanel(els.editDsModal));
    if (els.editDsRenameBtn) els.editDsRenameBtn.addEventListener("click", () => void renameExternalDsDatasource());
    if (els.editDsSubmit) els.editDsSubmit.addEventListener("click", () => void submitEditDs());
    if (els.editDsDeleteBtn) {
        els.editDsDeleteBtn.addEventListener("click", () => {
            if (state.dsEditingId) {
                void unlinkExternalDs(state.dsEditingId);
            }
        });
    }
    // Share / Edit ds:// Resource modal events
    if (els.exposeModalClose) {
        els.exposeModalClose.addEventListener("click", () => closeWorkspacePanel(els.exposeModal));
    }
    if (els.exposeDatasourceSelect) {
        els.exposeDatasourceSelect.addEventListener("change", () => {
            const dsId = els.exposeDatasourceSelect.value;
            const kind = els.exposeDatasourceSelect.selectedOptions[0]?.dataset?.kind || "SQL";
            const newSlug = defaultResourceNameForDatasource(dsId);
            if (!els.exposeResourceName.value.trim() || els.exposeResourceName.value === els.exposeResourceName.dataset.autoSlug) {
                els.exposeResourceName.value = newSlug;
            }
            els.exposeResourceName.dataset.autoSlug = newSlug;
            updateExposeQueryToggle(dsId, kind, null);
            void loadExposeTables(dsId, []);
        });
    }
    if (els.exposeResourceName) {
        els.exposeResourceName.addEventListener("input", updateExposeUriPreview);
    }
    if (els.exposeCopyUriBtn) {
        els.exposeCopyUriBtn.addEventListener("click", async () => {
            const uri = els.exposeUriPreview?.textContent || "";
            if (!uri) return;
            await copyText(uri);
            els.exposeCopyUriBtn.textContent = "Copied";
            window.setTimeout(() => { els.exposeCopyUriBtn.textContent = "Copy"; }, 1200);
        });
    }
    if (els.exposeModeRw) {
        els.exposeModeRw.addEventListener("click", () => setExposeReadOnly(false));
    }
    if (els.exposeModeRo) {
        els.exposeModeRo.addEventListener("click", () => setExposeReadOnly(true));
    }
    if (els.exposeDeleteBtn) {
        els.exposeDeleteBtn.addEventListener("click", () => {
            if (state.exposeEditingName) {
                void unexposeResource(state.exposeEditingName);
            }
        });
    }
    if (els.exposeSubmit) {
        els.exposeSubmit.addEventListener("click", () => void submitExposeResource());
    }
    // Link External ds:// Resource modal events
    if (els.dsModalClose) {
        els.dsModalClose.addEventListener("click", () => closeWorkspacePanel(els.dsModal));
    }
    if (els.dsDiscoverBtn) {
        els.dsDiscoverBtn.addEventListener("click", () => void discoverPeerResources());
    }
    if (els.dsDiscoverInput) {
        els.dsDiscoverInput.addEventListener("keydown", (e) => {
            if (e.key === "Enter") void discoverPeerResources();
        });
    }
    if (els.dsResourceUri) {
        els.dsResourceUri.addEventListener("input", updatePeerUrlHint);
        els.dsResourceUri.addEventListener("keydown", (e) => {
            if (e.key === "Enter") void previewExternalDs();
        });
    }
    if (els.dsPreviewBtn) {
        els.dsPreviewBtn.addEventListener("click", () => void previewExternalDs());
    }
    if (els.dsLinkSubmit) {
        els.dsLinkSubmit.addEventListener("click", () => void submitLinkExternalDs());
    }
}
