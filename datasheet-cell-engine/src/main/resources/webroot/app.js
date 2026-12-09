const state = {
    /** @type {any} */
    cellInfo: null,
    activeView: null, // { kind: 'sql'|'rest'|'endpoints'|'git', id, table, meta }
    /** @type {any} */
    schema: null,
    rows: [],
    dirtyEdits: new Map(), // key: `${pk}::${col}` -> { pk, col, value }
    modalMode: null, // 'git' | 'json-cell' | 'openapi' | 'new-endpoint'
    modalContext: null,
    tryEndpoint: null,
    restParamValues: {}
};

const els = {
    cellBadge: document.getElementById("cell-badge"),
    sqlNav: document.getElementById("sql-nav"),
    restNav: document.getElementById("rest-nav"),
    endpointsNav: document.getElementById("endpoints-nav"),
    gitNav: document.getElementById("git-nav"),
    hooksList: document.getElementById("hooks-list"),
    gridTitle: document.getElementById("grid-title"),
    gridSubtitle: document.getElementById("grid-subtitle"),
    gridHead: document.getElementById("grid-head"),
    gridBody: document.getElementById("grid-body"),
    banner: document.getElementById("banner"),
    pluginStrip: document.getElementById("plugin-strip"),
    paramsBar: document.getElementById("params-bar"),
    refreshBtn: document.getElementById("refresh-btn"),
    commitBtn: document.getElementById("commit-btn"),
    openapiBtn: document.getElementById("openapi-btn"),
    newEndpointBtn: document.getElementById("new-endpoint-btn"),
    mountRestBtn: document.getElementById("mount-rest-btn"),
    codeModal: document.getElementById("code-modal"),
    modalFilePath: document.getElementById("modal-file-path"),
    modalCodeEditor: document.getElementById("modal-code-editor"),
    modalFooter: document.getElementById("modal-footer"),
    modalCommitMsg: document.getElementById("modal-commit-msg"),
    modalClose: document.getElementById("modal-close"),
    modalCommitBtn: document.getElementById("modal-commit-btn"),
    restModal: document.getElementById("rest-modal"),
    restModalClose: document.getElementById("rest-modal-close"),
    restConfigEditor: document.getElementById("rest-config-editor"),
    restMountSubmit: document.getElementById("rest-mount-submit"),
    tryDrawer: document.getElementById("try-drawer"),
    tryMethodBadge: document.getElementById("try-method-badge"),
    tryUrlInput: document.getElementById("try-url-input"),
    tryRequestBody: document.getElementById("try-request-body"),
    tryResponseBody: document.getElementById("try-response-body"),
    tryStatusBadge: document.getElementById("try-status-badge"),
    trySendBtn: document.getElementById("try-send-btn"),
    tryCloseBtn: document.getElementById("try-close-btn")
};

function showBanner(type, text) {
    els.banner.className = `banner ${type}`;
    els.banner.textContent = text;
}

function clearBanner() {
    els.banner.className = "banner hidden";
    els.banner.textContent = "";
}

/**
 * @param {string} url
 * @param {RequestInit} [options]
 * @returns {Promise<{ok: boolean, status: number, data: any}>}
 */
async function apiJson(url, options = {}) {
    const res = await fetch(url, {
        headers: { "Content-Type": "application/json", ...(options.headers || {}) },
        ...options
    });
    const text = await res.text();
    let data;
    try {
        data = text ? JSON.parse(text) : {};
    } catch {
        data = { raw: text };
    }
    return { ok: res.ok, status: res.status, data };
}

async function loadCellInfo() {
    const { ok, data } = await apiJson("/api/v1/cell/info");
    if (!ok) {
        showBanner("error", "Unable to reach Cell Engine API.");
        return;
    }
    state.cellInfo = data;
    els.cellBadge.textContent = `${data.cellId} · ${data.runtimeMode}`;
    await renderSidebar(data);

    if (!state.activeView && data.datasources && data.datasources.length > 0) {
        const firstDs = data.datasources[0].id;
        const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(firstDs)}/tables`);
        if (tRes.ok && tRes.data.tables.length > 0) {
            await openSqlTable(firstDs, tRes.data.tables[0]);
        }
    }
}

async function renderSidebar(info) {
    // 1. SQL Datasources
    els.sqlNav.innerHTML = "";
    for (const ds of info.datasources || []) {
        const group = document.createElement("div");
        const title = document.createElement("div");
        title.className = "nav-group-title";
        title.textContent = `${ds.id} (${ds.databaseProduct})`;
        group.appendChild(title);

        const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(ds.id)}/tables`);
        for (const table of (tRes.data.tables || [])) {
            const btn = document.createElement("button");
            btn.className = "nav-item";
            btn.dataset.navKey = `sql:${ds.id}:${table}`;
            btn.innerHTML = `<span>${table}</span><span class="col-type">SQL</span>`;
            btn.addEventListener("click", () => openSqlTable(ds.id, table));
            group.appendChild(btn);
        }
        els.sqlNav.appendChild(group);
    }

    // 2. External REST Datasources
    els.restNav.innerHTML = "";
    const restSources = info.restDatasources || [];
    if (restSources.length === 0) {
        const empty = document.createElement("div");
        empty.className = "nav-empty";
        empty.textContent = "No external REST APIs mounted";
        els.restNav.appendChild(empty);
    } else {
        for (const rs of restSources) {
            const group = document.createElement("div");
            const title = document.createElement("div");
            title.className = "nav-group-title";
            title.textContent = `rest:${rs.id}`;
            group.appendChild(title);

            for (const res of rs.resources || []) {
                const btn = document.createElement("button");
                btn.className = "nav-item";
                btn.dataset.navKey = `rest:${rs.id}:${res.name}`;
                btn.innerHTML = `<span>${res.name}</span><span class="col-type">REST</span>`;
                btn.addEventListener("click", () => openRestResource(rs.id, res));
                group.appendChild(btn);
            }
            els.restNav.appendChild(group);
        }
    }

    // 3. Hosted REST Endpoints
    els.endpointsNav.innerHTML = "";
    const epBtn = document.createElement("button");
    epBtn.className = "nav-item";
    epBtn.dataset.navKey = "endpoints:cell:system:Endpoints";
    epBtn.innerHTML = `<span>Endpoints</span><span class="col-type">${(info.endpoints || []).length} routes</span>`;
    epBtn.addEventListener("click", () => openEndpointsGrid());
    els.endpointsNav.appendChild(epBtn);

    // 4. Git-as-a-Database
    els.gitNav.innerHTML = "";
    for (const repo of info.gitRepos || []) {
        const group = document.createElement("div");
        const title = document.createElement("div");
        title.className = "nav-group-title";
        title.textContent = `git:${repo}`;
        group.appendChild(title);

        for (const vTable of ["Commits", "Branches", "Source_Files"]) {
            const btn = document.createElement("button");
            btn.className = "nav-item";
            btn.dataset.navKey = `git:${repo}:${vTable}`;
            btn.innerHTML = `<span>${vTable}</span><span class="col-type">GIT</span>`;
            btn.addEventListener("click", () => openGitTable(repo, vTable));
            group.appendChild(btn);
        }
        els.gitNav.appendChild(group);
    }

    // 5. Active Cell Logic Hooks
    els.hooksList.innerHTML = "";
    for (const hook of info.hooks || []) {
        const card = document.createElement("div");
        card.className = "hook-card";
        const shortHash = hook.gitCommitHash ? hook.gitCommitHash.slice(0, 8) : "HEAD";
        card.innerHTML = `
            <div><strong>${hook.pluginName}</strong></div>
            <div>Target: <code>${hook.datasourceId}.${hook.tableName}${hook.columnName ? "." + hook.columnName : ""}</code></div>
            <div>Git: <code>${hook.gitRepo || "-"}@${shortHash}</code></div>
        `;
        els.hooksList.appendChild(card);
    }
    highlightActiveNav();
}

function highlightActiveNav() {
    document.querySelectorAll(".nav-item").forEach(btn => {
        const key = state.activeView
            ? `${state.activeView.kind}:${state.activeView.id}:${state.activeView.table}`
            : "";
        btn.classList.toggle("active", btn.dataset.navKey === key);
    });
}

function updateContextualControls() {
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    els.openapiBtn.classList.toggle("hidden", !isEndpoints);
    els.newEndpointBtn.classList.toggle("hidden", !isEndpoints);
    if (!isEndpoints) {
        els.tryDrawer.classList.add("hidden");
    }
}

async function openSqlTable(datasourceId, tableName) {
    clearBanner();
    state.activeView = { kind: "sql", id: datasourceId, table: tableName };
    state.dirtyEdits.clear();
    updateCommitButton();
    highlightActiveNav();
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    const [schemaRes, rowsRes] = await Promise.all([
        apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(tableName)}/schema`),
        apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(tableName)}/rows`)
    ]);

    if (!schemaRes.ok || !rowsRes.ok) {
        showBanner("error", "Failed to load SQL table.");
        return;
    }

    state.schema = schemaRes.data;
    state.rows = rowsRes.data.rows || [];
    els.gridTitle.textContent = `${datasourceId} / ${tableName}`;
    els.gridSubtitle.textContent = `ds://${state.cellInfo.cellId}/${datasourceId}/${tableName} · ${state.rows.length} rows`;
    renderPluginStrip(state.schema.attachedPlugins || []);
    renderGrid();
}

async function openRestResource(restId, resourceMeta) {
    clearBanner();
    state.activeView = { kind: "rest", id: restId, table: resourceMeta.name, meta: resourceMeta };
    state.dirtyEdits.clear();
    updateCommitButton();
    highlightActiveNav();
    updateContextualControls();

    const params = new URLSearchParams();
    for (const qp of resourceMeta.queryParams || []) {
        const val = state.restParamValues[qp.name] ?? qp.defaultValue ?? "";
        if (val !== "") {
            params.set(qp.name, val);
        }
    }
    const qs = params.toString() ? `?${params.toString()}` : "";

    const [schemaRes, rowsRes] = await Promise.all([
        apiJson(`/api/v1/rest/${encodeURIComponent(restId)}/resources/${encodeURIComponent(resourceMeta.name)}/schema`),
        apiJson(`/api/v1/rest/${encodeURIComponent(restId)}/resources/${encodeURIComponent(resourceMeta.name)}/rows${qs}`)
    ]);

    if (!schemaRes.ok || !rowsRes.ok) {
        showBanner("error", `Failed to load REST resource: ${rowsRes.data.error || schemaRes.data.error || rowsRes.status}`);
        return;
    }

    state.schema = schemaRes.data;
    state.rows = rowsRes.data.rows || [];
    els.gridTitle.textContent = `rest:${restId} / ${resourceMeta.name}`;
    els.gridSubtitle.textContent = `ds://${state.cellInfo.cellId}/rest:${restId}/${resourceMeta.name} · ${state.rows.length} rows (${resourceMeta.updateMethod || "PATCH"})`;
    renderPluginStrip(state.schema.attachedPlugins || []);
    renderRestParamsBar(restId, resourceMeta);
    renderGrid();
}

function renderRestParamsBar(restId, resourceMeta) {
    const queryParams = resourceMeta.queryParams || [];
    const actions = resourceMeta.actions || [];
    if (queryParams.length === 0 && actions.length === 0) {
        els.paramsBar.classList.add("hidden");
        return;
    }
    els.paramsBar.classList.remove("hidden");
    els.paramsBar.innerHTML = "";

    for (const qp of queryParams) {
        const wrap = document.createElement("div");
        wrap.className = "param-field";
        const label = document.createElement("label");
        label.textContent = `${qp.name}:`;
        const input = document.createElement("input");
        input.value = state.restParamValues[qp.name] ?? qp.defaultValue ?? "";
        input.placeholder = qp.description || qp.name;
        input.addEventListener("input", () => {
            state.restParamValues[qp.name] = input.value;
        });
        input.addEventListener("keydown", (e) => {
            if (e.key === "Enter") void openRestResource(restId, resourceMeta);
        });
        wrap.appendChild(label);
        wrap.appendChild(input);
        els.paramsBar.appendChild(wrap);
    }

    if (queryParams.length > 0) {
        const runBtn = document.createElement("button");
        runBtn.className = "btn btn-secondary";
        runBtn.textContent = "Query REST";
        runBtn.addEventListener("click", () => openRestResource(restId, resourceMeta));
        els.paramsBar.appendChild(runBtn);
    }

    for (const act of actions) {
        const btn = document.createElement("button");
        btn.className = "btn btn-secondary";
        btn.textContent = `${act.method} ${act.name}`;
        btn.addEventListener("click", async () => {
            const res = await apiJson(
                `/api/v1/rest/${encodeURIComponent(restId)}/resources/${encodeURIComponent(resourceMeta.name)}/actions/${encodeURIComponent(act.name)}`,
                { method: "POST", body: JSON.stringify({}) }
            );
            if (res.ok) {
                showBanner("ok", `Action '${act.name}' succeeded (${res.status}).`);
                await openRestResource(restId, resourceMeta);
            } else {
                showBanner("error", `Action '${act.name}' failed: ${res.data.error || res.status}`);
            }
        });
        els.paramsBar.appendChild(btn);
    }
}

async function openEndpointsGrid() {
    clearBanner();
    state.activeView = { kind: "endpoints", id: "cell:system", table: "Endpoints" };
    state.dirtyEdits.clear();
    updateCommitButton();
    highlightActiveNav();
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    const [schemaRes, rowsRes] = await Promise.all([
        apiJson("/api/v1/endpoints/schema"),
        apiJson("/api/v1/endpoints/rows")
    ]);

    if (!schemaRes.ok || !rowsRes.ok) {
        showBanner("error", "Failed to load Hosted Endpoints grid.");
        return;
    }

    state.schema = schemaRes.data;
    state.rows = rowsRes.data.rows || [];
    els.gridTitle.textContent = "cell:system / Endpoints";
    els.gridSubtitle.textContent = `ds://${state.cellInfo.cellId}/endpoints/* · ${state.rows.length} hosted REST route(s)`;
    renderPluginStrip([]);
    renderGrid();
}

async function openGitTable(repoName, virtualTable) {
    clearBanner();
    state.activeView = { kind: "git", id: repoName, table: virtualTable };
    state.dirtyEdits.clear();
    updateCommitButton();
    highlightActiveNav();
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    const endpointMap = {
        Commits: "commits",
        Branches: "branches",
        Source_Files: "files"
    };
    const [schemaRes, rowsRes] = await Promise.all([
        apiJson(`/api/v1/logic/repos/${encodeURIComponent(repoName)}/tables/${encodeURIComponent(virtualTable)}/schema`),
        apiJson(`/api/v1/logic/repos/${encodeURIComponent(repoName)}/${endpointMap[virtualTable]}`)
    ]);

    if (!schemaRes.ok || !rowsRes.ok) {
        showBanner("error", "Failed to load Git virtual table.");
        return;
    }

    state.schema = schemaRes.data;
    state.rows = rowsRes.data.rows || [];
    els.gridTitle.textContent = `git:${repoName} / ${virtualTable}`;
    els.gridSubtitle.textContent = `Git-as-a-Database · ${state.rows.length} rows`;
    renderPluginStrip([]);
    renderGrid();
}

function renderPluginStrip(plugins) {
    if (!plugins.length) {
        els.pluginStrip.classList.add("hidden");
        return;
    }
    els.pluginStrip.classList.remove("hidden");
    const items = plugins.map(p =>
        `${p.pluginId} on ${p.columnName || "*"} (${p.gitRepo || "local"}@${(p.gitCommitHash || "HEAD").slice(0, 8)})`
    );
    els.pluginStrip.textContent = `Attached Cell Logic: ${items.join(" | ")}`;
}

function isEditableView() {
    return state.activeView && (
        state.activeView.kind === "sql" ||
        state.activeView.kind === "rest" ||
        state.activeView.kind === "endpoints"
    );
}

function renderGrid() {
    const schema = state.schema;
    const pkCol = (schema.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";

    els.gridHead.innerHTML = "";
    const trHead = document.createElement("tr");
    if (isEndpoints) {
        const thAction = document.createElement("th");
        thAction.innerHTML = `Try<span class="col-type">ACTION</span>`;
        trHead.appendChild(thAction);
    }
    for (const col of schema.columns) {
        const th = document.createElement("th");
        th.innerHTML = `${col.name}${col.primaryKey ? " (PK)" : ""}<span class="col-type">${col.datasheetType}</span>`;
        trHead.appendChild(th);
    }
    els.gridHead.appendChild(trHead);

    els.gridBody.innerHTML = "";
    for (const row of state.rows) {
        const tr = document.createElement("tr");
        const pkVal = pkCol ? row[pkCol] : null;

        if (isEndpoints) {
            const tdAct = document.createElement("td");
            const tryBtn = document.createElement("button");
            tryBtn.className = "btn-mini";
            tryBtn.textContent = "Try";
            tryBtn.addEventListener("click", () => openTryDrawer(row));
            tdAct.appendChild(tryBtn);
            tr.appendChild(tdAct);
        }

        for (const col of schema.columns) {
            const td = document.createElement("td");
            const val = row[col.name];

            if (state.activeView.kind === "git" && state.activeView.table === "Source_Files" && col.name === "content") {
                const pre = document.createElement("div");
                pre.className = "code-preview";
                pre.textContent = val ?? "";
                pre.title = "Click to edit and commit to Git";
                pre.addEventListener("click", () => openGitEditor(row.path, val ?? ""));
                td.appendChild(pre);
            } else if (col.datasheetType === "JSON") {
                const chip = document.createElement("div");
                chip.className = "json-chip";
                const pretty = val == null ? "{}" : (typeof val === "string" ? val : JSON.stringify(val));
                chip.textContent = pretty.length > 60 ? pretty.slice(0, 60) + "…" : pretty;
                chip.title = col.editable && isEditableView() ? "Click to edit JSON cell" : "Click to inspect JSON";
                chip.addEventListener("click", () => openJsonCellModal(pkVal, col, val, td, chip));
                td.appendChild(chip);
            } else if (col.datasheetType === "BOOLEAN" && col.editable && isEditableView() && pkVal !== null) {
                const cb = document.createElement("input");
                cb.type = "checkbox";
                cb.checked = Boolean(val);
                const original = Boolean(val);
                cb.addEventListener("change", () => {
                    const key = `${pkVal}::${col.name}`;
                    if (cb.checked === original) {
                        state.dirtyEdits.delete(key);
                        td.classList.remove("dirty");
                    } else {
                        state.dirtyEdits.set(key, { pk: pkVal, col: col.name, value: cb.checked });
                        td.classList.add("dirty");
                    }
                    updateCommitButton();
                });
                td.appendChild(cb);
            } else if (col.editable && isEditableView() && pkVal !== null) {
                const input = document.createElement("input");
                input.className = "cell-input";
                input.value = val ?? "";
                input.dataset.original = val ?? "";
                input.addEventListener("input", () => {
                    const key = `${pkVal}::${col.name}`;
                    if (input.value === input.dataset.original) {
                        state.dirtyEdits.delete(key);
                        td.classList.remove("dirty");
                    } else {
                        state.dirtyEdits.set(key, { pk: pkVal, col: col.name, value: input.value });
                        td.classList.add("dirty");
                    }
                    updateCommitButton();
                });
                input.addEventListener("keydown", (e) => {
                    if (e.key === "Enter") {
                        void commitDirtyEdits();
                    }
                });
                td.appendChild(input);
            } else if (isEndpoints && col.name === "method") {
                const badge = document.createElement("span");
                badge.className = `method-badge ${val || "GET"}`;
                badge.textContent = val || "GET";
                td.appendChild(badge);
            } else {
                td.textContent = val == null ? "" : (typeof val === "object" ? JSON.stringify(val) : String(val));
            }
            tr.appendChild(td);
        }
        els.gridBody.appendChild(tr);
    }
}

function updateCommitButton() {
    const count = state.dirtyEdits.size;
    els.commitBtn.textContent = `Commit Changes (${count})`;
    els.commitBtn.disabled = count === 0;
}

async function commitDirtyEdits() {
    if (state.dirtyEdits.size === 0 || !isEditableView()) {
        return;
    }
    clearBanner();

    const byPk = new Map();
    for (const edit of state.dirtyEdits.values()) {
        if (!byPk.has(edit.pk)) {
            byPk.set(edit.pk, {});
        }
        byPk.get(edit.pk)[edit.col] = edit.value;
    }

    const { kind, id, table, meta } = state.activeView;
    const errors = [];
    for (const [pk, patch] of byPk.entries()) {
        let url;
        if (kind === "sql") {
            url = `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows/${encodeURIComponent(pk)}`;
        } else if (kind === "rest") {
            url = `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(table)}/rows/${encodeURIComponent(pk)}`;
        } else if (kind === "endpoints") {
            url = `/api/v1/endpoints/${encodeURIComponent(pk)}`;
        }
        const res = await apiJson(url, { method: "PATCH", body: JSON.stringify(patch) });
        if (!res.ok) {
            errors.push(`Row ${pk}: ${res.data.reason || res.data.error || "Rejected"}`);
        }
    }

    if (errors.length > 0) {
        showBanner("error", `Blocked by Cell Logic — ${errors.join("; ")}`);
    } else {
        if (kind === "sql") await openSqlTable(id, table);
        else if (kind === "rest") await openRestResource(id, meta);
        else if (kind === "endpoints") {
            await loadCellInfo();
            await openEndpointsGrid();
        }
        showBanner("ok", `Committed ${byPk.size} row update(s) through Cell Router.`);
    }
}

// ==================== Try / Invoke Drawer ====================

function openTryDrawer(endpointRow) {
    state.tryEndpoint = endpointRow;
    const method = (endpointRow.method || "GET").toUpperCase();
    els.tryMethodBadge.textContent = method;
    els.tryMethodBadge.className = `method-badge ${method}`;

    let samplePath = endpointRow.pathTemplate || "/";
    samplePath = samplePath.replace(/:sku\b|\{sku}/g, "SKU-1001")
        .replace(/:id\b|\{id}/g, "1");
    let qs = "";
    if (endpointRow.defaultParams && typeof endpointRow.defaultParams === "object") {
        const sp = new URLSearchParams();
        for (const [k, v] of Object.entries(endpointRow.defaultParams)) {
            sp.set(k, String(v));
        }
        if (sp.toString()) qs = "?" + sp.toString();
    }
    els.tryUrlInput.value = `/endpoints${samplePath}${qs}`;

    if (method === "POST" || method === "PUT" || method === "PATCH") {
        els.tryRequestBody.value = JSON.stringify(
            endpointRow.pathTemplate && endpointRow.pathTemplate.includes("price")
                ? { price: 48.0 }
                : { sku: "SKU-2001", name: "Laser Gauge", category: "Hardware", price: 65.0, stock: 30, status: "Active" },
            null, 2);
    } else {
        els.tryRequestBody.value = "";
    }
    els.tryStatusBadge.textContent = "Ready";
    els.tryStatusBadge.className = "status-badge";
    els.tryResponseBody.textContent = "Click \"Send Request\" to invoke this hosted Cell endpoint.";
    els.tryDrawer.classList.remove("hidden");
}

async function sendTryRequest() {
    if (!state.tryEndpoint) return;
    const method = (state.tryEndpoint.method || "GET").toUpperCase();
    const url = els.tryUrlInput.value.trim();
    const opts = { method };
    if (method !== "GET" && method !== "HEAD" && els.tryRequestBody.value.trim()) {
        opts.body = els.tryRequestBody.value;
    }
    const res = await apiJson(url, opts);
    els.tryStatusBadge.textContent = `HTTP ${res.status}`;
    els.tryStatusBadge.className = `status-badge ${res.ok ? "ok" : "err"}`;
    els.tryResponseBody.textContent = JSON.stringify(res.data, null, 2);
}

// ==================== Modals (Git, JSON Cell, OpenAPI, New Endpoint, Mount REST) ====================

function openGitEditor(filePath, content) {
    state.modalMode = "git";
    state.modalContext = { repo: state.activeView.id, path: filePath };
    els.modalFilePath.textContent = `${state.activeView.id} :: ${filePath}`;
    els.modalCodeEditor.value = content;
    els.modalCodeEditor.readOnly = false;
    els.modalCommitMsg.classList.remove("hidden");
    els.modalCommitMsg.value = `Update ${filePath} via Datasheet Grid`;
    els.modalCommitBtn.textContent = "Commit to Git";
    els.modalCommitBtn.classList.remove("hidden");
    els.codeModal.classList.remove("hidden");
}

function openJsonCellModal(pkVal, col, val, td, chip) {
    state.modalMode = "json-cell";
    state.modalContext = { pkVal, col, td, chip };
    const editable = col.editable && isEditableView() && pkVal !== null;
    els.modalFilePath.textContent = `${col.name} (JSON · Row ${pkVal ?? "-"})`;
    els.modalCodeEditor.value = val == null ? "{}" : JSON.stringify(val, null, 2);
    els.modalCodeEditor.readOnly = !editable;
    els.modalCommitMsg.classList.add("hidden");
    els.modalCommitBtn.textContent = "Stage JSON Edit";
    els.modalCommitBtn.classList.toggle("hidden", !editable);
    els.codeModal.classList.remove("hidden");
}

async function openOpenApiModal() {
    const res = await apiJson("/api/v1/endpoints/openapi.json");
    state.modalMode = "openapi";
    state.modalContext = null;
    els.modalFilePath.textContent = "OpenAPI 3.1.0 Specification (/api/v1/endpoints/openapi.json)";
    els.modalCodeEditor.value = JSON.stringify(res.data, null, 2);
    els.modalCodeEditor.readOnly = true;
    els.modalCommitMsg.classList.add("hidden");
    els.modalCommitBtn.classList.add("hidden");
    els.codeModal.classList.remove("hidden");
}

function openNewEndpointModal() {
    state.modalMode = "new-endpoint";
    state.modalContext = null;
    els.modalFilePath.textContent = "Register New Hosted REST Endpoint";
    els.modalCodeEditor.readOnly = false;
    els.modalCodeEditor.value = JSON.stringify({
        endpointId: "ep-by-category",
        method: "GET",
        pathTemplate: "/inventory/category/:category",
        handlerKind: "SQL",
        datasourceId: "demo-sqlite",
        sqlTemplate: "SELECT * FROM Inventory WHERE category = :category",
        description: "Filter Inventory rows by category"
    }, null, 2);
    els.modalCommitMsg.classList.add("hidden");
    els.modalCommitBtn.textContent = "Register Endpoint";
    els.modalCommitBtn.classList.remove("hidden");
    els.codeModal.classList.remove("hidden");
}

async function handleModalSave() {
    if (state.modalMode === "git") {
        const { repo, path } = state.modalContext;
        const encodedPath = path.split("/").map(encodeURIComponent).join("/");
        const res = await apiJson(`/api/v1/logic/repos/${encodeURIComponent(repo)}/files/${encodedPath}`, {
            method: "PUT",
            body: JSON.stringify({
                content: els.modalCodeEditor.value,
                message: els.modalCommitMsg.value
            })
        });
        els.codeModal.classList.add("hidden");
        if (!res.ok) {
            showBanner("error", `Git commit failed: ${res.data.error || res.status}`);
            return;
        }
        await loadCellInfo();
        await openGitTable(repo, "Source_Files");
        const extra = res.data.endpointsReloaded != null ? ` (hot-reloaded ${res.data.endpointsReloaded} endpoints)` : "";
        showBanner("ok", `Committed ${path} -> ${res.data.commitHash.slice(0, 8)}${extra}`);
    } else if (state.modalMode === "json-cell") {
        const { pkVal, col, td, chip } = state.modalContext;
        try {
            const parsed = JSON.parse(els.modalCodeEditor.value);
            const key = `${pkVal}::${col.name}`;
            state.dirtyEdits.set(key, { pk: pkVal, col: col.name, value: parsed });
            td.classList.add("dirty");
            const summary = JSON.stringify(parsed);
            chip.textContent = summary.length > 60 ? summary.slice(0, 60) + "…" : summary;
            updateCommitButton();
            els.codeModal.classList.add("hidden");
        } catch (err) {
            showBanner("error", `Invalid JSON: ${err.message}`);
        }
    } else if (state.modalMode === "new-endpoint") {
        try {
            const payload = JSON.parse(els.modalCodeEditor.value);
            const res = await apiJson("/api/v1/endpoints", { method: "POST", body: JSON.stringify(payload) });
            if (!res.ok) {
                showBanner("error", `Failed to register endpoint: ${res.data.error || res.status}`);
                return;
            }
            els.codeModal.classList.add("hidden");
            await loadCellInfo();
            await openEndpointsGrid();
            showBanner("ok", `Registered hosted endpoint ${res.data.method} ${res.data.pathTemplate}`);
        } catch (err) {
            showBanner("error", `Invalid endpoint JSON: ${err.message}`);
        }
    }
}

function openMountRestModal() {
    const base = window.location.origin;
    els.restConfigEditor.value = JSON.stringify({
        id: "self-inventory",
        baseUrl: `${base}/endpoints`,
        authType: "NONE",
        resources: [
            {
                name: "InventoryItems",
                listPath: "/inventory/items",
                itemPath: "/inventory/items/{id}",
                primaryKeyField: "id",
                itemsPointer: "$.rows",
                updateMethod: "PUT"
            },
            {
                name: "LowStock",
                listPath: "/inventory/low-stock",
                itemsPointer: "$.rows",
                readOnly: true,
                queryParams: [
                    { name: "threshold", defaultValue: "50", description: "Max stock level" }
                ]
            }
        ]
    }, null, 2);
    els.restModal.classList.remove("hidden");
}

async function submitMountRest() {
    try {
        const cfg = JSON.parse(els.restConfigEditor.value);
        const res = await apiJson("/api/v1/rest", { method: "POST", body: JSON.stringify(cfg) });
        if (!res.ok) {
            showBanner("error", `Mount REST failed: ${res.data.error || res.status}`);
            return;
        }
        els.restModal.classList.add("hidden");
        await loadCellInfo();
        showBanner("ok", `Mounted external REST datasource '${res.data.datasourceId}' with ${(res.data.resources || []).length} virtual table(s).`);
    } catch (err) {
        showBanner("error", `Invalid REST config JSON: ${err.message}`);
    }
}

// ==================== Event Listeners ====================

els.refreshBtn.addEventListener("click", () => {
    if (!state.activeView) return;
    if (state.activeView.kind === "sql") void openSqlTable(state.activeView.id, state.activeView.table);
    else if (state.activeView.kind === "rest") void openRestResource(state.activeView.id, state.activeView.meta);
    else if (state.activeView.kind === "endpoints") void openEndpointsGrid();
    else void openGitTable(state.activeView.id, state.activeView.table);
});
els.commitBtn.addEventListener("click", commitDirtyEdits);
els.openapiBtn.addEventListener("click", openOpenApiModal);
els.newEndpointBtn.addEventListener("click", openNewEndpointModal);
els.mountRestBtn.addEventListener("click", openMountRestModal);
els.modalClose.addEventListener("click", () => els.codeModal.classList.add("hidden"));
els.modalCommitBtn.addEventListener("click", handleModalSave);
els.restModalClose.addEventListener("click", () => els.restModal.classList.add("hidden"));
els.restMountSubmit.addEventListener("click", submitMountRest);
els.tryCloseBtn.addEventListener("click", () => els.tryDrawer.classList.add("hidden"));
els.trySendBtn.addEventListener("click", sendTryRequest);

void loadCellInfo();
