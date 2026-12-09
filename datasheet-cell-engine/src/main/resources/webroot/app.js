const state = {
    cellInfo: null,
    activeView: null, // { kind: 'sql'|'git', id, table }
    schema: null,
    rows: [],
    dirtyEdits: new Map(), // key: `${pk}::${col}` -> { pk, col, value }
    editingGitFile: null
};

const els = {
    cellBadge: document.getElementById("cell-badge"),
    sqlNav: document.getElementById("sql-nav"),
    gitNav: document.getElementById("git-nav"),
    hooksList: document.getElementById("hooks-list"),
    gridTitle: document.getElementById("grid-title"),
    gridSubtitle: document.getElementById("grid-subtitle"),
    gridHead: document.getElementById("grid-head"),
    gridBody: document.getElementById("grid-body"),
    banner: document.getElementById("banner"),
    pluginStrip: document.getElementById("plugin-strip"),
    refreshBtn: document.getElementById("refresh-btn"),
    commitBtn: document.getElementById("commit-btn"),
    codeModal: document.getElementById("code-modal"),
    modalFilePath: document.getElementById("modal-file-path"),
    modalCodeEditor: document.getElementById("modal-code-editor"),
    modalCommitMsg: document.getElementById("modal-commit-msg"),
    modalClose: document.getElementById("modal-close"),
    modalCommitBtn: document.getElementById("modal-commit-btn")
};

function showBanner(type, text) {
    els.banner.className = `banner ${type}`;
    els.banner.textContent = text;
}

function clearBanner() {
    els.banner.className = "banner hidden";
    els.banner.textContent = "";
}

async function apiJson(url, options = {}) {
    const res = await fetch(url, {
        headers: { "Content-Type": "application/json", ...(options.headers || {}) },
        ...options
    });
    const data = await res.json().catch(() => ({}));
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

    // Auto-select first SQL table on initial load
    if (!state.activeView && data.datasources && data.datasources.length > 0) {
        const firstDs = data.datasources[0].id;
        const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(firstDs)}/tables`);
        if (tRes.ok && tRes.data.tables.length > 0) {
            await openSqlTable(firstDs, tRes.data.tables[0]);
        }
    }
}

async function renderSidebar(info) {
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

async function openSqlTable(datasourceId, tableName) {
    clearBanner();
    state.activeView = { kind: "sql", id: datasourceId, table: tableName };
    state.dirtyEdits.clear();
    updateCommitButton();
    highlightActiveNav();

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

async function openGitTable(repoName, virtualTable) {
    clearBanner();
    state.activeView = { kind: "git", id: repoName, table: virtualTable };
    state.dirtyEdits.clear();
    updateCommitButton();
    highlightActiveNav();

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

function renderGrid() {
    const schema = state.schema;
    const pkCol = (schema.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;

    els.gridHead.innerHTML = "";
    const trHead = document.createElement("tr");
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
            } else if (col.editable && state.activeView.kind === "sql" && pkVal !== null) {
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
                        commitDirtyEdits();
                    }
                });
                td.appendChild(input);
            } else {
                td.textContent = val ?? "";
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
    if (state.dirtyEdits.size === 0 || !state.activeView || state.activeView.kind !== "sql") {
        return;
    }
    clearBanner();

    // Group dirty cell edits by primary key
    const byPk = new Map();
    for (const edit of state.dirtyEdits.values()) {
        if (!byPk.has(edit.pk)) {
            byPk.set(edit.pk, {});
        }
        byPk.get(edit.pk)[edit.col] = edit.value;
    }

    const { id, table } = state.activeView;
    const errors = [];
    for (const [pk, patch] of byPk.entries()) {
        const res = await apiJson(
            `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows/${encodeURIComponent(pk)}`,
            { method: "PATCH", body: JSON.stringify(patch) }
        );
        if (!res.ok) {
            errors.push(`Row ${pk}: ${res.data.reason || res.data.error || "Rejected"}`);
        }
    }

    if (errors.length > 0) {
        showBanner("error", `Blocked by Cell Logic — ${errors.join("; ")}`);
    } else {
        await openSqlTable(id, table);
        showBanner("ok", `Committed ${byPk.size} row update(s) through Cell Router.`);
    }
}

function openGitEditor(filePath, content) {
    state.editingGitFile = filePath;
    els.modalFilePath.textContent = `${state.activeView.id} :: ${filePath}`;
    els.modalCodeEditor.value = content;
    els.modalCommitMsg.value = `Update ${filePath} via Datasheet Grid`;
    els.codeModal.classList.remove("hidden");
}

async function saveGitFile() {
    const repo = state.activeView.id;
    const path = state.editingGitFile;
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
    await openGitTable(repo, "Source_Files");
    showBanner("ok", `Committed ${path} -> ${res.data.commitHash.slice(0, 8)}`);
}

els.refreshBtn.addEventListener("click", () => {
    if (!state.activeView) return;
    if (state.activeView.kind === "sql") {
        openSqlTable(state.activeView.id, state.activeView.table);
    } else {
        openGitTable(state.activeView.id, state.activeView.table);
    }
});
els.commitBtn.addEventListener("click", commitDirtyEdits);
els.modalClose.addEventListener("click", () => els.codeModal.classList.add("hidden"));
els.modalCommitBtn.addEventListener("click", saveGitFile);

loadCellInfo();
