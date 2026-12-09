const OPENAI_OPENAPI_PRESET_YAML = `openapi: 3.1.0
info:
  title: OpenAI API (Starter Spec)
  version: "1.0"
servers:
  - url: https://api.openai.com/v1
paths:
  /models:
    get:
      operationId: listModels
      summary: List available OpenAI models
      tags: [Models]
      responses:
        "200":
          description: Model list
          content:
            application/json:
              schema:
                type: object
                properties:
                  object:
                    type: string
                  data:
                    type: array
                    items:
                      type: object
                      properties:
                        id:
                          type: string
                        object:
                          type: string
                        created:
                          type: integer
                        owned_by:
                          type: string
  /responses:
    post:
      operationId: createResponse
      summary: Create a model response
      tags: [Responses]
      requestBody:
        required: true
        content:
          application/json:
            example:
              model: gpt-4.1-mini
              input: "Summarize why a uniform cell architecture simplifies enterprise data apps."
            schema:
              type: object
              required: [model, input]
              properties:
                model:
                  type: string
                input:
                  type: string
      responses:
        "200":
          description: Response object
  /chat/completions:
    post:
      operationId: createChatCompletion
      summary: Create a chat completion
      tags: [Chat]
      requestBody:
        required: true
        content:
          application/json:
            example:
              model: gpt-4o-mini
              messages:
                - role: user
                  content: "Hello from The Datasheet!"
            schema:
              type: object
              required: [model, messages]
              properties:
                model:
                  type: string
                messages:
                  type: array
                  items:
                    type: object
                    properties:
                      role:
                        type: string
                      content:
                        type: string
      responses:
        "200":
          description: Chat completion
  /embeddings:
    post:
      operationId: createEmbedding
      summary: Create vector embeddings for input text
      tags: [Embeddings]
      requestBody:
        required: true
        content:
          application/json:
            example:
              model: text-embedding-3-small
              input: "The Datasheet uniform cell model"
            schema:
              type: object
              required: [model, input]
              properties:
                model:
                  type: string
                input:
                  type: string
      responses:
        "200":
          description: Embedding vectors
`;

const state = {
    /** @type {any} */
    cellInfo: null,
    /** @type {any} */
    activeView: null, // { kind: 'sql'|'rest'|'rest-ops'|'endpoints'|'git', id, table, meta }
    /** @type {any} */
    schema: null,
    rows: [],
    dirtyEdits: new Map(), // key: `${pk}::${col}` -> { pk, col, value }
    pendingInserts: [], // Array of { tempId: number, values: Record<string, any>, touched: Set<string> }
    nextTempRowId: 1,
    modalMode: null, // 'git' | 'json-cell' | 'openapi' | 'new-endpoint'
    /** @type {any} */
    modalContext: null,
    /** @type {any} */
    tryTarget: null, // { mode: 'hosted'|'rest-proxy', restId?, method, pathTemplate, defaultParams?, sampleBody? }
    restParamValues: {},
    restModalTab: "openapi", // 'openapi' | 'manual'
    tableTargetDatasource: null,
    /** @type {Set<string>|null} */
    selectedPreviewPaths: null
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
    addColumnBtn: document.getElementById("add-column-btn"),
    addRowBtn: document.getElementById("add-row-btn"),
    refreshBtn: document.getElementById("refresh-btn"),
    commitBtn: document.getElementById("commit-btn"),
    openapiBtn: document.getElementById("openapi-btn"),
    newEndpointBtn: document.getElementById("new-endpoint-btn"),
    connectSqlBtn: document.getElementById("connect-sql-btn"),
    mountRestBtn: document.getElementById("mount-rest-btn"),
    codeModal: document.getElementById("code-modal"),
    modalFilePath: document.getElementById("modal-file-path"),
    modalCodeEditor: document.getElementById("modal-code-editor"),
    modalFooter: document.getElementById("modal-footer"),
    modalCommitMsg: document.getElementById("modal-commit-msg"),
    modalClose: document.getElementById("modal-close"),
    modalCommitBtn: document.getElementById("modal-commit-btn"),
    // SQL Connect Modal
    sqlModal: document.getElementById("sql-modal"),
    sqlModalClose: document.getElementById("sql-modal-close"),
    sqlPresetSqlite: document.getElementById("sql-preset-sqlite"),
    sqlPresetPg: document.getElementById("sql-preset-pg"),
    sqlPresetMysql: document.getElementById("sql-preset-mysql"),
    sqlId: document.getElementById("sql-id"),
    sqlDriver: document.getElementById("sql-driver"),
    sqlJdbcUrl: document.getElementById("sql-jdbc-url"),
    sqlUser: document.getElementById("sql-user"),
    sqlPass: document.getElementById("sql-pass"),
    sqlReadonly: document.getElementById("sql-readonly"),
    sqlTestResult: document.getElementById("sql-test-result"),
    sqlTestBtn: document.getElementById("sql-test-btn"),
    sqlConnectSubmit: document.getElementById("sql-connect-submit"),
    // Create Table Modal
    tableModal: document.getElementById("table-modal"),
    tableModalTitle: document.getElementById("table-modal-title"),
    tableModalClose: document.getElementById("table-modal-close"),
    tableNameInput: document.getElementById("table-name-input"),
    tableAddColBtn: document.getElementById("table-add-col-btn"),
    tableColumnsList: document.getElementById("table-columns-list"),
    tableCreateSubmit: document.getElementById("table-create-submit"),
    // Add Column Modal
    addColModal: document.getElementById("add-column-modal"),
    addColModalTitle: document.getElementById("add-col-modal-title"),
    addColModalClose: document.getElementById("add-col-modal-close"),
    addColName: document.getElementById("add-col-name"),
    addColType: document.getElementById("add-col-type"),
    addColNullable: document.getElementById("add-col-nullable"),
    addColDefault: document.getElementById("add-col-default"),
    addColDdlPreview: document.getElementById("add-col-ddl-preview"),
    addColError: document.getElementById("add-col-error"),
    addColSubmit: document.getElementById("add-col-submit"),
    // REST / OpenAPI Modal
    restModal: document.getElementById("rest-modal"),
    restModalClose: document.getElementById("rest-modal-close"),
    restTabBtnOpenApi: document.getElementById("rest-tab-btn-openapi"),
    restTabBtnManual: document.getElementById("rest-tab-btn-manual"),
    restTabOpenApi: document.getElementById("rest-tab-openapi"),
    restTabManual: document.getElementById("rest-tab-manual"),
    oaPresetOpenAi: document.getElementById("oa-preset-openai"),
    oaPresetSelf: document.getElementById("oa-preset-self"),
    oaFileInput: document.getElementById("oa-file-input"),
    oaId: document.getElementById("oa-id"),
    oaBaseUrl: document.getElementById("oa-base-url"),
    oaAuthType: document.getElementById("oa-auth-type"),
    oaAuthToken: document.getElementById("oa-auth-token"),
    oaAuthHeader: document.getElementById("oa-auth-header"),
    oaSpecUrl: document.getElementById("oa-spec-url"),
    oaSpecText: document.getElementById("oa-spec-text"),
    oaIncludeTags: document.getElementById("oa-include-tags"),
    oaIncludePaths: document.getElementById("oa-include-paths"),
    oaPreviewBox: document.getElementById("oa-preview-box"),
    oaPreviewBtn: document.getElementById("oa-preview-btn"),
    restConfigEditor: document.getElementById("rest-config-editor"),
    restMountSubmit: document.getElementById("rest-mount-submit"),
    // Try Drawer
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
        const header = document.createElement("div");
        header.className = "nav-group-header";

        const title = document.createElement("div");
        title.className = "nav-group-title";
        title.textContent = `${ds.id} (${ds.databaseProduct})`;
        header.appendChild(title);

        if (!ds.readOnly) {
            const addTableBtn = document.createElement("button");
            addTableBtn.className = "btn-mini";
            addTableBtn.textContent = "+ Table";
            addTableBtn.title = `Create a new table in ${ds.id}`;
            addTableBtn.addEventListener("click", () => openCreateTableModal(ds.id));
            header.appendChild(addTableBtn);
        }
        group.appendChild(header);

        const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(ds.id)}/tables`);
        const tables = (tRes.ok && tRes.data.tables) ? tRes.data.tables : [];
        if (tables.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No tables yet — click + Table";
            group.appendChild(empty);
        }
        for (const table of tables) {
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

            if ((rs.operations || []).length > 0) {
                const opsBtn = document.createElement("button");
                opsBtn.className = "nav-item";
                opsBtn.dataset.navKey = `rest-ops:${rs.id}:Operations`;
                opsBtn.innerHTML = `<span>Operations</span><span class="col-type">${rs.operations.length} ops</span>`;
                opsBtn.addEventListener("click", () => openRestOperationsGrid(rs));
                group.appendChild(opsBtn);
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

function canInsertOrDeleteRows() {
    if (!state.activeView) return false;
    if (state.activeView.kind === "sql") {
        const ds = (state.cellInfo?.datasources || []).find(d => d.id === state.activeView.id);
        if (ds && ds.readOnly) return false;
        return !(state.schema && String(state.schema.tableType || "").toUpperCase() === "VIEW");
    }
    if (state.activeView.kind === "rest") {
        return !state.activeView.meta?.readOnly;
    }
    return false;
}

function canAddColumns() {
    return Boolean(state.activeView && state.activeView.kind === "sql" && state.schema && state.schema.canAddColumns);
}

function updateContextualControls() {
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const isRest = state.activeView && state.activeView.kind === "rest";
    els.openapiBtn.classList.toggle("hidden", !isEndpoints);
    els.newEndpointBtn.classList.toggle("hidden", !isEndpoints);
    els.addColumnBtn.classList.toggle("hidden", !canAddColumns());
    els.addRowBtn.classList.toggle("hidden", !canInsertOrDeleteRows());
    if (!isEndpoints && !isRestOps && !isRest) {
        els.tryDrawer.classList.add("hidden");
    }
}

function resetPendingChanges() {
    state.dirtyEdits.clear();
    state.pendingInserts = [];
    updateCommitButton();
}

async function openSqlTable(datasourceId, tableName) {
    clearBanner();
    state.activeView = { kind: "sql", id: datasourceId, table: tableName };
    state.schema = null;
    resetPendingChanges();
    highlightActiveNav();
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    await reloadActiveViewRows();
}

async function openRestResource(restId, resourceMeta) {
    clearBanner();
    state.activeView = { kind: "rest", id: restId, table: resourceMeta.name, meta: resourceMeta };
    resetPendingChanges();
    highlightActiveNav();
    updateContextualControls();

    await reloadActiveViewRows();
}

async function reloadActiveViewRows() {
    if (!state.activeView) return;
    const { kind, id, table, meta } = state.activeView;

    if (kind === "sql") {
        const [schemaRes, rowsRes] = await Promise.all([
            apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`),
            apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows`)
        ]);

        if (!schemaRes.ok || !rowsRes.ok) {
            showBanner("error", "Failed to load SQL table.");
            return;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        updateContextualControls();
        els.gridTitle.textContent = `${id} / ${table}`;
        els.gridSubtitle.textContent = `ds://${state.cellInfo.cellId}/${id}/${table} · ${state.rows.length} rows`;
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderGrid();
    } else if (kind === "rest") {
        const params = new URLSearchParams();
        for (const qp of meta.queryParams || []) {
            const val = state.restParamValues[qp.name] ?? qp.defaultValue ?? "";
            if (val !== "") {
                params.set(qp.name, val);
            }
        }
        const qs = params.toString() ? `?${params.toString()}` : "";

        const [schemaRes, rowsRes] = await Promise.all([
            apiJson(`/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/schema`),
            apiJson(`/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/rows${qs}`)
        ]);

        if (!schemaRes.ok || !rowsRes.ok) {
            showBanner("error", `Failed to load REST resource: ${rowsRes.data.error || schemaRes.data.error || rowsRes.status}`);
            return;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        els.gridTitle.textContent = `rest:${id} / ${meta.name}`;
        els.gridSubtitle.textContent = `ds://${state.cellInfo.cellId}/rest:${id}/${meta.name} · ${state.rows.length} rows (${meta.updateMethod || "PATCH"})`;
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderRestParamsBar(id, meta);
        renderGrid();
    } else if (kind === "endpoints") {
        await loadCellInfo();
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
}

function openRestOperationsGrid(restSource) {
    clearBanner();
    state.activeView = { kind: "rest-ops", id: restSource.id, table: "Operations", meta: restSource };
    resetPendingChanges();
    highlightActiveNav();
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    state.schema = {
        primaryKeyColumns: ["name"],
        columns: [
            { name: "method", datasheetType: "STRING", primaryKey: false, editable: false },
            { name: "pathTemplate", datasheetType: "STRING", primaryKey: false, editable: false },
            { name: "name", datasheetType: "STRING", primaryKey: true, editable: false },
            { name: "description", datasheetType: "STRING", primaryKey: false, editable: false },
            { name: "sampleBody", datasheetType: "JSON", primaryKey: false, editable: false }
        ]
    };
    state.rows = restSource.operations || [];
    els.gridTitle.textContent = `rest:${restSource.id} / Operations`;
    els.gridSubtitle.textContent = `${restSource.baseUrl} · ${state.rows.length} callable operation(s) (${restSource.authType})`;
    renderPluginStrip([]);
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
        btn.title = act.description || act.pathTemplate;
        btn.addEventListener("click", () => openRestProxyTryDrawer(restId, act));
        els.paramsBar.appendChild(btn);
    }
}

async function openEndpointsGrid() {
    clearBanner();
    state.activeView = { kind: "endpoints", id: "cell:system", table: "Endpoints" };
    resetPendingChanges();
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
    resetPendingChanges();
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
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;
    const showAddCol = canAddColumns();
    const showDeleteCol = canInsertOrDeleteRows() && pkCol !== null;
    const showRowActionCol = showDeleteCol || state.pendingInserts.length > 0;

    els.gridHead.innerHTML = "";
    const trHead = document.createElement("tr");
    if (showTryCol) {
        const thAction = document.createElement("th");
        thAction.innerHTML = `Try<span class="col-type">ACTION</span>`;
        trHead.appendChild(thAction);
    }
    for (const col of schema.columns) {
        const th = document.createElement("th");
        th.innerHTML = `${col.name}${col.primaryKey ? " (PK)" : ""}<span class="col-type">${col.datasheetType}</span>`;
        trHead.appendChild(th);
    }
    if (showAddCol) {
        const thAddCol = document.createElement("th");
        thAddCol.className = "th-add-col";
        const addColBtn = document.createElement("button");
        addColBtn.type = "button";
        addColBtn.className = "btn-add-col-header";
        addColBtn.textContent = "+ Column";
        addColBtn.title = `Add a new column to ${state.activeView.table}`;
        addColBtn.addEventListener("click", openAddColumnModal);
        thAddCol.appendChild(addColBtn);
        trHead.appendChild(thAddCol);
    }
    if (showRowActionCol) {
        const thDel = document.createElement("th");
        const sub = state.pendingInserts.length > 0 ? (showDeleteCol ? "ACTION" : "NEW") : "DELETE";
        thDel.innerHTML = `Row<span class="col-type">${sub}</span>`;
        trHead.appendChild(thDel);
    }
    els.gridHead.appendChild(trHead);

    els.gridBody.innerHTML = "";
    for (const row of state.rows) {
        const tr = document.createElement("tr");
        const pkVal = pkCol ? row[pkCol] : null;

        if (showTryCol) {
            const tdAct = document.createElement("td");
            const tryBtn = document.createElement("button");
            tryBtn.className = "btn-mini";
            tryBtn.textContent = "Try";
            tryBtn.addEventListener("click", () => {
                if (isRestOps) {
                    openRestProxyTryDrawer(state.activeView.id, row);
                } else {
                    openHostedTryDrawer(row);
                }
            });
            tdAct.appendChild(tryBtn);
            tr.appendChild(tdAct);
        }

        for (const col of schema.columns) {
            const td = document.createElement("td");
            const val = row[col.name];
            const editKey = pkVal !== null ? `${pkVal}::${col.name}` : null;
            const pendingEdit = editKey ? state.dirtyEdits.get(editKey) : null;
            const displayVal = pendingEdit ? pendingEdit.value : val;
            if (pendingEdit) {
                td.classList.add("dirty");
            }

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
                const pretty = displayVal == null ? "{}" : (typeof displayVal === "string" ? displayVal : JSON.stringify(displayVal));
                chip.textContent = pretty.length > 60 ? pretty.slice(0, 60) + "…" : pretty;
                chip.title = col.editable && isEditableView() ? "Click to edit JSON cell" : "Click to inspect JSON";
                chip.addEventListener("click", () => {
                    const latest = editKey && state.dirtyEdits.has(editKey) ? state.dirtyEdits.get(editKey).value : val;
                    openJsonCellModal(pkVal, col, latest, td, chip);
                });
                td.appendChild(chip);
            } else if (col.datasheetType === "BOOLEAN" && col.editable && isEditableView() && pkVal !== null) {
                const cb = document.createElement("input");
                cb.type = "checkbox";
                const original = Boolean(val);
                cb.checked = pendingEdit ? Boolean(pendingEdit.value) : original;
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
                input.value = displayVal ?? "";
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
            } else if ((isEndpoints || isRestOps) && col.name === "method") {
                const badge = document.createElement("span");
                badge.className = `method-badge ${val || "GET"}`;
                badge.textContent = val || "GET";
                td.appendChild(badge);
            } else {
                td.textContent = val == null ? "" : (typeof val === "object" ? JSON.stringify(val) : String(val));
            }
            tr.appendChild(td);
        }

        if (showAddCol) {
            const tdSpacer = document.createElement("td");
            tdSpacer.className = "td-add-col-spacer";
            tr.appendChild(tdSpacer);
        }

        if (showRowActionCol) {
            const tdDel = document.createElement("td");
            if (showDeleteCol && pkVal !== null) {
                const delBtn = document.createElement("button");
                delBtn.className = "btn-danger-mini";
                delBtn.textContent = "×";
                delBtn.title = `Delete row ${pkVal}`;
                delBtn.addEventListener("click", () => void deleteRow(pkVal));
                tdDel.appendChild(delBtn);
            }
            tr.appendChild(tdDel);
        }

        els.gridBody.appendChild(tr);
    }

    for (const pending of state.pendingInserts) {
        els.gridBody.appendChild(renderPendingInsertRow(pending, schema, showTryCol, showAddCol, showRowActionCol));
    }
}

function placeholderForNewCell(col) {
    if (col.primaryKey && col.datasheetType === "INTEGER") return "(auto)";
    if (col.primaryKey) return "PK (required)";
    if (col.defaultValue != null && col.defaultValue !== "") return `default: ${col.defaultValue}`;
    return col.nullable ? "NULL" : "required";
}

function renderPendingInsertRow(pending, schema, showTryCol, showAddCol, showRowActionCol) {
    const tr = document.createElement("tr");
    tr.className = "new-row";
    tr.dataset.tempId = String(pending.tempId);

    if (showTryCol) {
        tr.appendChild(document.createElement("td"));
    }

    for (const col of schema.columns) {
        const td = document.createElement("td");
        td.className = "new-row-cell";
        const val = pending.values[col.name];
        const isTouched = pending.touched.has(col.name);
        if (isTouched) {
            td.classList.add("dirty");
        }

        if (col.datasheetType === "JSON") {
            const chip = document.createElement("div");
            chip.className = "json-chip";
            const pretty = val == null ? "{}" : (typeof val === "string" ? val : JSON.stringify(val));
            chip.textContent = pretty.length > 60 ? pretty.slice(0, 60) + "…" : pretty;
            chip.title = "Click to edit JSON value for new row";
            chip.addEventListener("click", () => openJsonCellModal(null, col, pending.values[col.name] ?? {}, td, chip, pending));
            td.appendChild(chip);
        } else if (col.datasheetType === "BOOLEAN") {
            const cb = document.createElement("input");
            cb.type = "checkbox";
            cb.checked = Boolean(val);
            cb.addEventListener("change", () => {
                pending.values[col.name] = cb.checked;
                pending.touched.add(col.name);
                td.classList.add("dirty");
            });
            td.appendChild(cb);
        } else {
            const input = document.createElement("input");
            input.className = "cell-input";
            input.dataset.colName = col.name;
            input.dataset.autoPk = String(Boolean(col.primaryKey && col.datasheetType === "INTEGER"));
            if (col.datasheetType === "INTEGER") {
                input.inputMode = "numeric";
            } else if (col.datasheetType === "DECIMAL") {
                input.inputMode = "decimal";
            }
            input.placeholder = placeholderForNewCell(col);
            input.value = val ?? "";
            input.addEventListener("input", () => {
                pending.values[col.name] = input.value;
                if (input.value !== "") {
                    pending.touched.add(col.name);
                } else {
                    pending.touched.delete(col.name);
                }
                td.classList.toggle("dirty", input.value !== "");
            });
            input.addEventListener("keydown", (e) => {
                if (e.key === "Enter") {
                    e.preventDefault();
                    void commitDirtyEdits();
                }
            });
            td.appendChild(input);
        }

        tr.appendChild(td);
    }

    if (showAddCol) {
        const tdSpacer = document.createElement("td");
        tdSpacer.className = "td-add-col-spacer";
        tr.appendChild(tdSpacer);
    }

    if (showRowActionCol) {
        const tdAct = document.createElement("td");
        const actions = document.createElement("div");
        actions.className = "row-actions";

        const saveBtn = document.createElement("button");
        saveBtn.type = "button";
        saveBtn.className = "btn-ok-mini";
        saveBtn.textContent = "✓";
        saveBtn.title = "Insert this row now";
        saveBtn.addEventListener("click", () => void commitSingleInsert(pending.tempId));

        const discardBtn = document.createElement("button");
        discardBtn.type = "button";
        discardBtn.className = "btn-danger-mini";
        discardBtn.textContent = "×";
        discardBtn.title = "Discard unsaved row";
        discardBtn.addEventListener("click", () => discardPendingInsert(pending.tempId));

        actions.append(saveBtn, discardBtn);
        tdAct.appendChild(actions);
        tr.appendChild(tdAct);
    }

    return tr;
}

function addPendingRow() {
    if (!state.activeView || !state.schema || !canInsertOrDeleteRows()) return;
    if (!state.schema.columns || state.schema.columns.length === 0) {
        showBanner("error", "Cannot insert row: no columns are defined for this table.");
        return;
    }
    clearBanner();

    const values = {};
    for (const col of state.schema.columns) {
        if (col.datasheetType === "BOOLEAN") {
            const def = String(col.defaultValue ?? "").trim().toLowerCase();
            values[col.name] = def === "true" || def === "1";
        } else if (col.datasheetType === "JSON") {
            values[col.name] = undefined;
        } else {
            values[col.name] = "";
        }
    }

    const pending = {
        tempId: state.nextTempRowId++,
        values,
        touched: new Set()
    };
    state.pendingInserts.push(pending);
    updateCommitButton();
    renderGrid();

    const tr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${pending.tempId}"]`);
    if (tr) {
        tr.scrollIntoView({ block: "nearest" });
        const focusTarget =
            tr.querySelector('input.cell-input[data-auto-pk="false"]') ||
            tr.querySelector("input.cell-input") ||
            tr.querySelector('input[type="checkbox"]');
        if (focusTarget) {
            focusTarget.focus();
        }
    }
}

function discardPendingInsert(tempId) {
    state.pendingInserts = state.pendingInserts.filter(p => p.tempId !== tempId);
    updateCommitButton();
    renderGrid();
    clearBanner();
}

function buildInsertPayload(pending, schema) {
    const payload = {};
    for (const col of schema.columns || []) {
        const raw = pending.values[col.name];
        const isTouched = pending.touched.has(col.name);

        if (col.datasheetType === "BOOLEAN") {
            if (isTouched || !col.nullable || col.defaultValue != null) {
                payload[col.name] = Boolean(raw);
            }
            continue;
        }

        if (col.datasheetType === "JSON") {
            if (isTouched && raw !== undefined) {
                payload[col.name] = raw;
            } else if (!col.nullable && col.defaultValue == null) {
                payload[col.name] = raw ?? {};
            }
            continue;
        }

        const str = raw == null ? "" : String(raw);
        if (str.trim() === "") {
            continue;
        }

        if (col.datasheetType === "INTEGER") {
            const parsed = Number(str.trim());
            if (!Number.isInteger(parsed)) {
                throw new Error(`Column '${col.name}' must be an integer.`);
            }
            payload[col.name] = parsed;
        } else if (col.datasheetType === "DECIMAL") {
            const parsed = Number(str.trim());
            if (!Number.isFinite(parsed)) {
                throw new Error(`Column '${col.name}' must be a number.`);
            }
            payload[col.name] = parsed;
        } else {
            payload[col.name] = str;
        }
    }

    if (Object.keys(payload).length === 0) {
        throw new Error("Enter at least one column value before inserting the row.");
    }
    return payload;
}

async function commitSingleInsert(tempId) {
    if (!state.activeView || !state.schema) return;
    const pending = state.pendingInserts.find(p => p.tempId === tempId);
    if (!pending) return;

    clearBanner();
    let payload;
    try {
        payload = buildInsertPayload(pending, state.schema);
    } catch (err) {
        showBanner("error", err.message);
        return;
    }

    const { kind, id, table } = state.activeView;
    const url = kind === "sql"
        ? `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows`
        : `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(table)}/rows`;
    const res = await apiJson(url, { method: "POST", body: JSON.stringify(payload) });
    if (!res.ok) {
        showBanner("error", `Insert rejected: ${res.data.reason || res.data.error || res.status}`);
        return;
    }

    state.pendingInserts = state.pendingInserts.filter(p => p.tempId !== tempId);
    updateCommitButton();
    await reloadActiveViewRows();
    showBanner("ok", `Inserted row into ${id} / ${table}.`);
}

async function deleteRow(pkVal) {
    if (!state.activeView) return;
    if (!window.confirm(`Delete row '${pkVal}' from ${state.activeView.table}?`)) {
        return;
    }
    const { kind, id, table } = state.activeView;
    const url = kind === "sql"
        ? `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows/${encodeURIComponent(pkVal)}`
        : `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(table)}/rows/${encodeURIComponent(pkVal)}`;
    const res = await apiJson(url, { method: "DELETE" });
    if (!res.ok) {
        showBanner("error", `Delete rejected: ${res.data.reason || res.data.error || res.status}`);
        return;
    }
    await reloadActiveViewRows();
    showBanner("ok", `Deleted row '${pkVal}'.`);
}

function updateCommitButton() {
    const count = state.dirtyEdits.size + state.pendingInserts.length;
    els.commitBtn.textContent = `Commit Changes (${count})`;
    els.commitBtn.disabled = count === 0;
}

async function commitDirtyEdits() {
    if ((state.dirtyEdits.size === 0 && state.pendingInserts.length === 0) || !isEditableView()) {
        return;
    }
    clearBanner();

    const preparedInserts = [];
    for (const pending of state.pendingInserts) {
        try {
            preparedInserts.push({ pending, payload: buildInsertPayload(pending, state.schema) });
        } catch (err) {
            showBanner("error", err.message);
            return;
        }
    }

    const byPk = new Map();
    for (const [key, edit] of state.dirtyEdits.entries()) {
        if (!byPk.has(edit.pk)) {
            byPk.set(edit.pk, { patch: {}, keys: [] });
        }
        const entry = byPk.get(edit.pk);
        entry.patch[edit.col] = edit.value;
        entry.keys.push(key);
    }

    const { kind, id, table } = state.activeView;
    const errors = [];
    let updatedCount = 0;
    let insertedCount = 0;

    for (const [pk, entry] of byPk.entries()) {
        let url;
        if (kind === "sql") {
            url = `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows/${encodeURIComponent(pk)}`;
        } else if (kind === "rest") {
            url = `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(table)}/rows/${encodeURIComponent(pk)}`;
        } else if (kind === "endpoints") {
            url = `/api/v1/endpoints/${encodeURIComponent(pk)}`;
        }
        const res = await apiJson(url, { method: "PATCH", body: JSON.stringify(entry.patch) });
        if (!res.ok) {
            errors.push(`Row ${pk}: ${res.data.reason || res.data.error || "Rejected"}`);
        } else {
            updatedCount++;
            for (const key of entry.keys) {
                state.dirtyEdits.delete(key);
            }
        }
    }

    for (const { pending, payload } of preparedInserts) {
        const url = kind === "sql"
            ? `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows`
            : `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(table)}/rows`;
        const res = await apiJson(url, { method: "POST", body: JSON.stringify(payload) });
        if (!res.ok) {
            errors.push(`New row: ${res.data.reason || res.data.error || res.status}`);
        } else {
            insertedCount++;
            state.pendingInserts = state.pendingInserts.filter(p => p.tempId !== pending.tempId);
        }
    }

    updateCommitButton();
    await reloadActiveViewRows();

    if (errors.length > 0) {
        showBanner("error", `Blocked by Cell Logic — ${errors.join("; ")}`);
    } else {
        const parts = [];
        if (updatedCount > 0) parts.push(`committed ${updatedCount} row update(s)`);
        if (insertedCount > 0) parts.push(`inserted ${insertedCount} row(s)`);
        const summary = parts.join(" and ");
        showBanner("ok", `${summary.charAt(0).toUpperCase() + summary.slice(1)} through Cell Router.`);
    }
}

// ==================== Try / Invoke Drawer (Hosted & External REST Proxy) ====================

function openHostedTryDrawer(endpointRow) {
    const method = (endpointRow.method || "GET").toUpperCase();
    state.tryTarget = { mode: "hosted", method, row: endpointRow };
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

function openRestProxyTryDrawer(restId, operation) {
    const method = (operation.method || "POST").toUpperCase();
    state.tryTarget = { mode: "rest-proxy", restId, method, operation };
    els.tryMethodBadge.textContent = method;
    els.tryMethodBadge.className = `method-badge ${method}`;

    let path = operation.pathTemplate || "/";
    let qs = "";
    if (Array.isArray(operation.queryParams) && operation.queryParams.length > 0) {
        const sp = new URLSearchParams();
        for (const qp of operation.queryParams) {
            if (qp.defaultValue != null) {
                sp.set(qp.name, String(qp.defaultValue));
            }
        }
        if (sp.toString()) qs = "?" + sp.toString();
    }
    els.tryUrlInput.value = `${path}${qs}`;
    if (operation.sampleBody != null) {
        els.tryRequestBody.value = JSON.stringify(operation.sampleBody, null, 2);
    } else if (method === "POST" || method === "PUT" || method === "PATCH") {
        els.tryRequestBody.value = "{}";
    } else {
        els.tryRequestBody.value = "";
    }
    els.tryStatusBadge.textContent = `Proxy via rest:${restId}`;
    els.tryStatusBadge.className = "status-badge";
    els.tryResponseBody.textContent = `Click "Send Request" to proxy ${method} via rest:${restId} (server-side auth applied automatically).`;
    els.tryDrawer.classList.remove("hidden");
}

async function sendTryRequest() {
    if (!state.tryTarget) return;
    const method = state.tryTarget.method;
    const rawInput = els.tryUrlInput.value.trim();

    if (state.tryTarget.mode === "rest-proxy") {
        const [pathPart, queryPart] = rawInput.split("?", 2);
        const queryParams = {};
        if (queryPart) {
            for (const [k, v] of new URLSearchParams(queryPart).entries()) {
                queryParams[k] = v;
            }
        }
        let bodyPayload = null;
        if (method !== "GET" && method !== "HEAD" && els.tryRequestBody.value.trim()) {
            try {
                bodyPayload = JSON.parse(els.tryRequestBody.value);
            } catch (err) {
                els.tryStatusBadge.textContent = "Invalid JSON";
                els.tryStatusBadge.className = "status-badge err";
                els.tryResponseBody.textContent = err.message;
                return;
            }
        }
        els.tryStatusBadge.textContent = "Sending…";
        els.tryStatusBadge.className = "status-badge";
        const res = await apiJson(`/api/v1/rest/${encodeURIComponent(state.tryTarget.restId)}/proxy`, {
            method: "POST",
            body: JSON.stringify({
                method,
                path: pathPart || "/",
                queryParams,
                body: bodyPayload
            })
        });
        const upstreamStatus = res.data?.statusCode ?? res.status;
        const ok = res.data?.success ?? res.ok;
        els.tryStatusBadge.textContent = `HTTP ${upstreamStatus}`;
        els.tryStatusBadge.className = `status-badge ${ok ? "ok" : "err"}`;
        els.tryResponseBody.textContent = JSON.stringify(res.data?.body ?? res.data, null, 2);
        return;
    }

    const opts = { method };
    if (method !== "GET" && method !== "HEAD" && els.tryRequestBody.value.trim()) {
        opts.body = els.tryRequestBody.value;
    }
    const res = await apiJson(rawInput, opts);
    els.tryStatusBadge.textContent = `HTTP ${res.status}`;
    els.tryStatusBadge.className = `status-badge ${res.ok ? "ok" : "err"}`;
    els.tryResponseBody.textContent = JSON.stringify(res.data, null, 2);
}

// ==================== Code / JSON / Endpoint Modals ====================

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

function openJsonCellModal(pkVal, col, val, td, chip, pendingInsert = null) {
    state.modalMode = "json-cell";
    state.modalContext = { pkVal, col, td, chip, pendingInsert };
    const editable = pendingInsert ? true : (col.editable && isEditableView() && pkVal !== null);
    els.modalFilePath.textContent = pendingInsert
        ? `${col.name} (JSON · New Row)`
        : `${col.name} (JSON · Row ${pkVal ?? "-"})`;
    els.modalCodeEditor.value = val == null ? "{}" : (typeof val === "string" ? val : JSON.stringify(val, null, 2));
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
        const { pkVal, col, td, chip, pendingInsert } = state.modalContext;
        try {
            const parsed = JSON.parse(els.modalCodeEditor.value);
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

// ==================== Connect SQL Database Modal ====================

function openConnectSqlModal() {
    els.sqlId.value = "";
    els.sqlJdbcUrl.value = "";
    els.sqlDriver.value = "";
    els.sqlUser.value = "";
    els.sqlPass.value = "";
    els.sqlReadonly.checked = false;
    els.sqlTestResult.className = "inline-status hidden";
    els.sqlTestResult.textContent = "";
    els.sqlModal.classList.remove("hidden");
}

function readSqlModalPayload() {
    return {
        id: els.sqlId.value.trim(),
        jdbcUrl: els.sqlJdbcUrl.value.trim(),
        driverClassName: els.sqlDriver.value.trim() || null,
        username: els.sqlUser.value.trim() || null,
        password: els.sqlPass.value || null,
        readOnly: els.sqlReadonly.checked
    };
}

async function testSqlConnection() {
    const payload = readSqlModalPayload();
    els.sqlTestResult.className = "inline-status";
    els.sqlTestResult.textContent = "Testing connection…";
    const res = await apiJson("/api/v1/datasources/test", {
        method: "POST",
        body: JSON.stringify(payload)
    });
    if (res.ok) {
        els.sqlTestResult.className = "inline-status ok";
        els.sqlTestResult.textContent = `Connected to ${res.data.databaseProduct} (${res.data.tableCount} existing table(s)).`;
    } else {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = res.data.error || `Connection failed (${res.status})`;
    }
}

async function submitConnectSql() {
    const payload = readSqlModalPayload();
    const res = await apiJson("/api/v1/datasources", {
        method: "POST",
        body: JSON.stringify(payload)
    });
    if (!res.ok) {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = res.data.error || `Failed to connect (${res.status})`;
        return;
    }
    els.sqlModal.classList.add("hidden");
    await loadCellInfo();
    showBanner("ok", `Connected SQL datasource '${payload.id}'.`);
}

// ==================== Create SQL Table Modal ====================

function openCreateTableModal(datasourceId) {
    state.tableTargetDatasource = datasourceId;
    els.tableModalTitle.textContent = `Create Table in '${datasourceId}'`;
    els.tableNameInput.value = "";
    els.tableColumnsList.innerHTML = "";
    addTableColumnRow({ name: "id", datasheetType: "INTEGER", primaryKey: true, autoIncrement: true, nullable: false });
    addTableColumnRow({ name: "name", datasheetType: "STRING", primaryKey: false, autoIncrement: false, nullable: false });
    els.tableModal.classList.remove("hidden");
}

function addTableColumnRow(defaults = {}) {
    const row = document.createElement("div");
    row.className = "col-spec-row";

    const nameInput = document.createElement("input");
    nameInput.type = "text";
    nameInput.className = "col-name";
    nameInput.placeholder = "column_name";
    nameInput.value = defaults.name || "";

    const typeSelect = document.createElement("select");
    typeSelect.className = "col-type-select";
    for (const t of ["STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "JSON"]) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        if (t === (defaults.datasheetType || "STRING")) opt.selected = true;
        typeSelect.appendChild(opt);
    }

    const pkLabel = document.createElement("label");
    const pkCb = document.createElement("input");
    pkCb.type = "checkbox";
    pkCb.className = "col-pk";
    pkCb.checked = Boolean(defaults.primaryKey);
    pkLabel.append(pkCb, "PK");

    const aiLabel = document.createElement("label");
    const aiCb = document.createElement("input");
    aiCb.type = "checkbox";
    aiCb.className = "col-ai";
    aiCb.checked = Boolean(defaults.autoIncrement);
    aiLabel.append(aiCb, "AutoInc");

    const nullLabel = document.createElement("label");
    const nullCb = document.createElement("input");
    nullCb.type = "checkbox";
    nullCb.className = "col-nullable";
    nullCb.checked = defaults.nullable !== undefined ? Boolean(defaults.nullable) : true;
    nullLabel.append(nullCb, "Null");

    const removeBtn = document.createElement("button");
    removeBtn.type = "button";
    removeBtn.className = "btn-danger-mini";
    removeBtn.textContent = "×";
    removeBtn.title = "Remove column";
    removeBtn.addEventListener("click", () => row.remove());

    row.append(nameInput, typeSelect, pkLabel, aiLabel, nullLabel, removeBtn);
    els.tableColumnsList.appendChild(row);
}

async function submitCreateTable() {
    const dsId = state.tableTargetDatasource;
    const tableName = els.tableNameInput.value.trim();
    const columns = [];
    for (const row of els.tableColumnsList.querySelectorAll(".col-spec-row")) {
        const name = row.querySelector(".col-name").value.trim();
        if (!name) continue;
        columns.push({
            name,
            datasheetType: row.querySelector(".col-type-select").value,
            primaryKey: row.querySelector(".col-pk").checked,
            autoIncrement: row.querySelector(".col-ai").checked,
            nullable: row.querySelector(".col-nullable").checked
        });
    }
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(dsId)}/tables`, {
        method: "POST",
        body: JSON.stringify({ tableName, columns })
    });
    if (!res.ok) {
        showBanner("error", `Create table failed: ${res.data.error || res.status}`);
        return;
    }
    els.tableModal.classList.add("hidden");
    await loadCellInfo();
    await openSqlTable(dsId, tableName);
    showBanner("ok", `Created table '${tableName}' in '${dsId}'.`);
}

// ==================== Add Column (ALTER TABLE) Modal ====================

function openAddColumnModal() {
    if (!canAddColumns()) return;
    const { id, table } = state.activeView;
    els.addColModalTitle.textContent = `Add Column to '${id} / ${table}'`;
    els.addColName.value = "";
    els.addColType.value = "STRING";
    els.addColNullable.checked = true;
    els.addColDefault.value = "";
    els.addColError.classList.add("hidden");
    els.addColError.textContent = "";
    updateAddColumnPreview();
    els.addColModal.classList.remove("hidden");
    els.addColName.focus();
}

function previewSqlTypeForActiveDatasource(datasheetType) {
    const ds = (state.cellInfo?.datasources || []).find(d => d.id === state.activeView?.id);
    const product = String(ds?.databaseProduct || "").toLowerCase();
    const sqlite = product.includes("sqlite");
    const postgres = product.includes("postgresql");
    switch (datasheetType) {
        case "INTEGER": return sqlite ? "INTEGER" : "BIGINT";
        case "DECIMAL": return sqlite ? "REAL" : "DOUBLE PRECISION";
        case "BOOLEAN": return sqlite ? "INTEGER" : "BOOLEAN";
        case "DATE": return sqlite ? "TEXT" : "DATE";
        case "TIMESTAMP": return sqlite ? "TEXT" : "TIMESTAMP";
        case "TEXT": return "TEXT";
        case "JSON": return postgres ? "JSONB" : "TEXT";
        case "BINARY": return postgres ? "BYTEA" : "BLOB";
        default: return sqlite ? "TEXT" : "VARCHAR(255)";
    }
}

function updateAddColumnPreview() {
    const table = state.activeView?.table || "";
    const colName = els.addColName.value.trim() || "<column_name>";
    const dsType = els.addColType.value;
    const sqlType = previewSqlTypeForActiveDatasource(dsType);
    const nullable = els.addColNullable.checked;
    const defVal = els.addColDefault.value.trim();

    let ddl = `ALTER TABLE "${table}" ADD COLUMN "${colName}" ${sqlType}`;
    if (!nullable) {
        ddl += " NOT NULL";
    }
    if (defVal !== "") {
        const literal = (dsType === "INTEGER" || dsType === "DECIMAL")
            ? defVal
            : `'${defVal.replace(/'/g, "''")}'`;
        ddl += ` DEFAULT ${literal}`;
    }
    els.addColDdlPreview.textContent = ddl;
}

async function submitAddColumn() {
    if (!canAddColumns()) return;
    const { id, table } = state.activeView;
    const name = els.addColName.value.trim();
    const datasheetType = els.addColType.value;
    const nullable = els.addColNullable.checked;
    const defaultValue = els.addColDefault.value.trim();

    els.addColError.classList.add("hidden");
    els.addColError.textContent = "";

    if (!name) {
        els.addColError.textContent = "Column name is required.";
        els.addColError.classList.remove("hidden");
        return;
    }
    if (!nullable && !defaultValue) {
        els.addColError.textContent = "A default value is required when adding a NOT NULL column.";
        els.addColError.classList.remove("hidden");
        return;
    }

    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/columns`,
        {
            method: "POST",
            body: JSON.stringify({
                name,
                datasheetType,
                nullable,
                defaultValue: defaultValue || null
            })
        }
    );
    if (!res.ok) {
        els.addColError.textContent = res.data.error || `Add column failed (${res.status})`;
        els.addColError.classList.remove("hidden");
        return;
    }

    els.addColModal.classList.add("hidden");
    await openSqlTable(id, table);
    showBanner("ok", `Added column '${name}' (${datasheetType}) to ${id} / ${table}.`);
}

// ==================== Mount REST / Import OpenAPI Modal ====================

function switchRestModalTab(tab) {
    state.restModalTab = tab;
    const isOpenApi = tab === "openapi";
    els.restTabBtnOpenApi.classList.toggle("active", isOpenApi);
    els.restTabBtnManual.classList.toggle("active", !isOpenApi);
    els.restTabOpenApi.classList.toggle("hidden", !isOpenApi);
    els.restTabManual.classList.toggle("hidden", isOpenApi);
    els.oaPreviewBtn.classList.toggle("hidden", !isOpenApi);
    els.restMountSubmit.textContent = isOpenApi ? "Import & Mount REST API" : "Mount REST Datasource";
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
    els.oaPreviewBox.classList.add("hidden");
    els.oaPreviewBox.innerHTML = "";
    state.selectedPreviewPaths = null;
    switchRestModalTab("openapi");
    els.restModal.classList.remove("hidden");
}

function parseCommaList(text) {
    return text.split(",").map(s => s.trim()).filter(Boolean);
}

function buildOpenApiRequestPayload() {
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
    const specText = els.oaSpecText.value.trim();
    const specUrl = els.oaSpecUrl.value.trim();
    if (specText) {
        payload.specText = specText;
    } else if (specUrl) {
        payload.specUrl = specUrl;
    }
    return payload;
}

async function previewOpenApiSpec() {
    state.selectedPreviewPaths = null;
    const payload = buildOpenApiRequestPayload();
    els.oaPreviewBox.classList.remove("hidden");
    els.oaPreviewBox.textContent = "Parsing OpenAPI specification…";
    const res = await apiJson("/api/v1/rest/preview-openapi", {
        method: "POST",
        body: JSON.stringify(payload)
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
    summary.innerHTML = `<strong>${title}</strong> ${version ? `v${version}` : ""} · Base: <code>${baseUrl || "(specify override)"}</code> · ${(resources || []).length} virtual table(s), ${(operations || []).length} callable operation(s)`;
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

async function submitMountRest() {
    if (state.restModalTab === "openapi") {
        const payload = buildOpenApiRequestPayload();
        const res = await apiJson("/api/v1/rest/import-openapi", {
            method: "POST",
            body: JSON.stringify(payload)
        });
        if (!res.ok) {
            showBanner("error", `OpenAPI import failed: ${res.data.error || res.status}`);
            return;
        }
        els.restModal.classList.add("hidden");
        await loadCellInfo();
        const mounted = (state.cellInfo?.restDatasources || []).find(r => r.id === res.data.id);
        if (mounted && (mounted.operations || []).length > 0) {
            openRestOperationsGrid(mounted);
        }
        showBanner("ok", `Imported '${res.data.datasourceId}' (${(res.data.resources || []).length} table(s), ${(res.data.operations || []).length} callable operation(s)).`);
        return;
    }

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
    else if (state.activeView.kind === "rest-ops") openRestOperationsGrid(state.activeView.meta);
    else if (state.activeView.kind === "endpoints") void openEndpointsGrid();
    else void openGitTable(state.activeView.id, state.activeView.table);
});
els.addColumnBtn.addEventListener("click", openAddColumnModal);
els.addRowBtn.addEventListener("click", addPendingRow);
els.commitBtn.addEventListener("click", commitDirtyEdits);
els.openapiBtn.addEventListener("click", openOpenApiModal);
els.newEndpointBtn.addEventListener("click", openNewEndpointModal);
els.connectSqlBtn.addEventListener("click", openConnectSqlModal);
els.mountRestBtn.addEventListener("click", openMountRestModal);

els.modalClose.addEventListener("click", () => els.codeModal.classList.add("hidden"));
els.modalCommitBtn.addEventListener("click", handleModalSave);

// SQL Connect modal events
els.sqlModalClose.addEventListener("click", () => els.sqlModal.classList.add("hidden"));
els.sqlPresetSqlite.addEventListener("click", () => {
    els.sqlId.value = "extra-sqlite";
    els.sqlJdbcUrl.value = "jdbc:sqlite:./data/extra.db";
    els.sqlDriver.value = "org.sqlite.JDBC";
});
els.sqlPresetPg.addEventListener("click", () => {
    els.sqlId.value = "analytics-pg";
    els.sqlJdbcUrl.value = "jdbc:postgresql://localhost:5432/analytics";
    els.sqlDriver.value = "org.postgresql.Driver";
    els.sqlUser.value = "postgres";
    els.sqlPass.value = "${PG_PASSWORD}";
});
els.sqlPresetMysql.addEventListener("click", () => {
    els.sqlId.value = "orders-mysql";
    els.sqlJdbcUrl.value = "jdbc:mysql://localhost:3306/orders";
    els.sqlDriver.value = "com.mysql.cj.jdbc.Driver";
    els.sqlUser.value = "root";
    els.sqlPass.value = "${MYSQL_PASSWORD}";
});
els.sqlTestBtn.addEventListener("click", testSqlConnection);
els.sqlConnectSubmit.addEventListener("click", submitConnectSql);

// Create Table modal events
els.tableModalClose.addEventListener("click", () => els.tableModal.classList.add("hidden"));
els.tableAddColBtn.addEventListener("click", () => addTableColumnRow());
els.tableCreateSubmit.addEventListener("click", submitCreateTable);

// Add Column modal events
els.addColModalClose.addEventListener("click", () => els.addColModal.classList.add("hidden"));
els.addColName.addEventListener("input", updateAddColumnPreview);
els.addColType.addEventListener("change", updateAddColumnPreview);
els.addColNullable.addEventListener("change", updateAddColumnPreview);
els.addColDefault.addEventListener("input", updateAddColumnPreview);
els.addColName.addEventListener("keydown", (e) => {
    if (e.key === "Enter") void submitAddColumn();
});
els.addColDefault.addEventListener("keydown", (e) => {
    if (e.key === "Enter") void submitAddColumn();
});
els.addColSubmit.addEventListener("click", submitAddColumn);

// REST / OpenAPI modal events
els.restModalClose.addEventListener("click", () => els.restModal.classList.add("hidden"));
els.restTabBtnOpenApi.addEventListener("click", () => switchRestModalTab("openapi"));
els.restTabBtnManual.addEventListener("click", () => switchRestModalTab("manual"));
els.oaPresetOpenAi.addEventListener("click", () => {
    els.oaId.value = "openai";
    els.oaBaseUrl.value = "";
    els.oaAuthType.value = "BEARER";
    els.oaAuthToken.value = "${OPENAI_API_KEY}";
    els.oaSpecUrl.value = "";
    els.oaSpecText.value = OPENAI_OPENAPI_PRESET_YAML;
    els.oaIncludeTags.value = "";
    els.oaIncludePaths.value = "";
    state.selectedPreviewPaths = null;
});
els.oaPresetSelf.addEventListener("click", () => {
    els.oaId.value = "self-openapi";
    els.oaBaseUrl.value = "";
    els.oaAuthType.value = "NONE";
    els.oaAuthToken.value = "";
    els.oaSpecText.value = "";
    els.oaSpecUrl.value = `${window.location.origin}/api/v1/endpoints/openapi.json`;
    els.oaIncludeTags.value = "";
    els.oaIncludePaths.value = "";
    state.selectedPreviewPaths = null;
});
els.oaFileInput.addEventListener("change", async () => {
    const file = els.oaFileInput.files && els.oaFileInput.files[0];
    if (!file) return;
    els.oaSpecText.value = await file.text();
    els.oaSpecUrl.value = "";
    if (!els.oaId.value.trim()) {
        els.oaId.value = file.name.replace(/\.(json|ya?ml)$/i, "").replace(/[^a-zA-Z0-9_-]/g, "-");
    }
    state.selectedPreviewPaths = null;
});
els.oaPreviewBtn.addEventListener("click", previewOpenApiSpec);
els.restMountSubmit.addEventListener("click", submitMountRest);

// Try drawer events
els.tryCloseBtn.addEventListener("click", () => els.tryDrawer.classList.add("hidden"));
els.trySendBtn.addEventListener("click", sendTryRequest);

void loadCellInfo();
