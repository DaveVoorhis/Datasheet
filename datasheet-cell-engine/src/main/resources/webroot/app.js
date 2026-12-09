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

const VIRTUAL_ROW_HEIGHT = 36;
const VIRTUAL_OVERSCAN = 12;

function readStorage(key, fallback) {
    try {
        return window.localStorage.getItem(key) || fallback;
    } catch {
        return fallback;
    }
}

function writeStorage(key, value) {
    try {
        window.localStorage.setItem(key, String(value));
    } catch {
        // Ignore storage errors in restricted contexts
    }
}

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
    sortSpecs: [], // Array of { col: string, dir: 'asc'|'desc' }
    colFilters: {}, // Record<string, string>
    globalFilter: "",
    showFilterRow: true,
    colWidths: {}, // Record<viewKey, Record<colName, number>>
    activeCell: null, // { rowIdx: number, colName: string, isNew?: boolean }
    selectedRowIdx: null,
    // Pagination & virtual scrolling
    paginationMode: readStorage("datasheet.paginationMode", "pages") === "infinite" ? "infinite" : "pages",
    pageSize: Math.max(25, Math.min(500, parseInt(readStorage("datasheet.pageSize", "100"), 10) || 100)),
    /** @type {any} */
    pageInfo: null,
    currentPageIndex: 1,
    currentCursor: null,
    loadingMore: false,
    virtualStart: 0,
    virtualEnd: 0,
    scrollRafId: null,
    serverFilterTimer: null,
    fetchSeq: 0,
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
    gridContainer: document.getElementById("grid-container"),
    dataGrid: document.getElementById("data-grid"),
    gridColgroup: document.getElementById("grid-colgroup"),
    gridHead: document.getElementById("grid-head"),
    gridBody: document.getElementById("grid-body"),
    gridBar: document.getElementById("grid-bar"),
    gridSearchInput: document.getElementById("grid-search-input"),
    gridSearchClear: document.getElementById("grid-search-clear"),
    toggleFiltersBtn: document.getElementById("toggle-filters-btn"),
    clearFiltersBtn: document.getElementById("clear-filters-btn"),
    gridStats: document.getElementById("grid-stats"),
    gridActiveCell: document.getElementById("grid-active-cell"),
    paginationModeToggle: document.getElementById("pagination-mode-toggle"),
    modePagesBtn: document.getElementById("mode-pages-btn"),
    modeInfiniteBtn: document.getElementById("mode-infinite-btn"),
    paginationBar: document.getElementById("pagination-bar"),
    paginationSummary: document.getElementById("pagination-summary"),
    paginationModeBadge: document.getElementById("pagination-mode-badge"),
    explicitPageControls: document.getElementById("explicit-page-controls"),
    pageFirstBtn: document.getElementById("page-first-btn"),
    pagePrevBtn: document.getElementById("page-prev-btn"),
    pageIndicator: document.getElementById("page-indicator"),
    pageNextBtn: document.getElementById("page-next-btn"),
    infiniteScrollControls: document.getElementById("infinite-scroll-controls"),
    infiniteStatus: document.getElementById("infinite-status"),
    infiniteLoadMoreBtn: document.getElementById("infinite-load-more-btn"),
    pageSizeCaption: document.getElementById("page-size-caption"),
    pageSizeSelect: document.getElementById("page-size-select"),
    banner: document.getElementById("banner"),
    pluginStrip: document.getElementById("plugin-strip"),
    paramsBar: document.getElementById("params-bar"),
    addColumnBtn: document.getElementById("add-column-btn"),
    addRowBtn: document.getElementById("add-row-btn"),
    refreshBtn: document.getElementById("refresh-btn"),
    discardBtn: document.getElementById("discard-btn"),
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

function isServerPaginatedView() {
    return Boolean(state.activeView && (state.activeView.kind === "sql" || state.activeView.kind === "rest"));
}

function isFullyLoadedLocally() {
    if (!isServerPaginatedView()) return true;
    const pi = state.pageInfo;
    if (!pi) return true;
    return !pi.hasMore && !pi.hasPrev && state.currentPageIndex === 1 && !pi.filter;
}

function isSimpleServerFilterExpr(raw) {
    const trimmed = String(raw ?? "").trim();
    if (!trimmed) return false;
    if (/^(>=|<=|!=|>|<|=|!|is:|not:)/i.test(trimmed)) return false;
    return !trimmed.includes("..");
}

function buildServerRowsQuery(cursor, includeTotal, restMeta = null) {
    const params = new URLSearchParams();
    if (restMeta) {
        for (const qp of restMeta.queryParams || []) {
            const val = state.restParamValues[qp.name] ?? qp.defaultValue ?? "";
            if (val !== "") {
                params.set(qp.name, val);
            }
        }
    }
    params.set("limit", String(state.pageSize));
    if (cursor) {
        params.set("cursor", cursor);
    }
    if (!includeTotal) {
        params.set("includeTotal", "false");
    }
    if (state.sortSpecs.length > 0) {
        params.set("sortBy", state.sortSpecs[0].col);
        params.set("sortDir", state.sortSpecs[0].dir.toUpperCase());
    }
    const globalTrim = state.globalFilter.trim();
    if (globalTrim) {
        params.set("filter", globalTrim);
    } else {
        const activeColEntries = Object.entries(state.colFilters)
            .filter(([, v]) => String(v ?? "").trim() !== "");
        if (activeColEntries.length === 1 && isSimpleServerFilterExpr(activeColEntries[0][1])) {
            params.set("filterColumn", activeColEntries[0][0]);
            params.set("filter", String(activeColEntries[0][1]).trim());
        }
    }
    return `?${params.toString()}`;
}

function resetPaginationState() {
    state.pageInfo = null;
    state.currentPageIndex = 1;
    state.currentCursor = null;
    state.loadingMore = false;
    state.virtualStart = 0;
    state.virtualEnd = 0;
    if (els.gridContainer) {
        els.gridContainer.scrollTop = 0;
    }
}

function resetViewGridState() {
    state.sortSpecs = [];
    state.colFilters = {};
    state.globalFilter = "";
    state.activeCell = null;
    state.selectedRowIdx = null;
    resetPaginationState();
    els.gridSearchInput.value = "";
    updateFilterBarControls();
}

function formatCount(count, estimated = false) {
    if (count == null) return "";
    return `${estimated ? "~" : ""}${Number(count).toLocaleString()}`;
}

function updatePaginationBar(visibleRowsCount = null) {
    const paginated = isServerPaginatedView();
    els.paginationModeToggle.classList.toggle("hidden", !paginated);
    els.paginationBar.classList.toggle("hidden", !paginated);
    if (!paginated) return;

    const isInfinite = state.paginationMode === "infinite";
    els.modePagesBtn.classList.toggle("active", !isInfinite);
    els.modeInfiniteBtn.classList.toggle("active", isInfinite);
    els.explicitPageControls.classList.toggle("hidden", isInfinite);
    els.infiniteScrollControls.classList.toggle("hidden", !isInfinite);
    els.pageSizeCaption.textContent = isInfinite ? "Chunk size" : "Rows/page";
    els.pageSizeSelect.value = String(state.pageSize);

    const pi = state.pageInfo;
    const loadedCount = state.rows.length;
    const totalLabel = pi && pi.totalCount != null ? formatCount(pi.totalCount, pi.totalCountEstimated) : null;

    if (!isInfinite) {
        els.paginationModeBadge.textContent = "Cursor";
        if (loadedCount === 0) {
            els.paginationSummary.textContent = totalLabel != null ? `0 of ${totalLabel} rows` : "0 rows";
        } else {
            const startRow = (state.currentPageIndex - 1) * state.pageSize + 1;
            const endRow = startRow + loadedCount - 1;
            const rangeText = `Rows ${startRow.toLocaleString()}–${endRow.toLocaleString()}`;
            if (totalLabel != null) {
                els.paginationSummary.textContent = `${rangeText} of ${totalLabel}`;
            } else {
                els.paginationSummary.textContent = pi?.hasMore ? `${rangeText} (more available)` : rangeText;
            }
        }
        const totalPages = (pi && pi.totalCount != null && !pi.totalCountEstimated)
            ? Math.max(1, Math.ceil(pi.totalCount / state.pageSize))
            : null;
        els.pageIndicator.textContent = totalPages
            ? `Page ${state.currentPageIndex} / ${totalPages.toLocaleString()}`
            : `Page ${state.currentPageIndex}`;
        const hasPrev = Boolean(pi?.hasPrev) || state.currentPageIndex > 1;
        els.pageFirstBtn.disabled = !hasPrev;
        els.pagePrevBtn.disabled = !Boolean(pi?.hasPrev);
        els.pageNextBtn.disabled = !Boolean(pi?.hasMore);
    } else {
        els.paginationModeBadge.textContent = "Virtual Scroll";
        const domCount = Math.max(0, state.virtualEnd - state.virtualStart);
        const shownTotal = visibleRowsCount != null ? visibleRowsCount : loadedCount;
        const loadedPart = totalLabel != null
            ? `Loaded ${loadedCount.toLocaleString()} of ${totalLabel} rows`
            : `Loaded ${loadedCount.toLocaleString()} rows`;
        const virtualPart = shownTotal > 0 ? ` · ${domCount} DOM rows` : "";
        els.paginationSummary.textContent = `${loadedPart}${virtualPart}`;

        if (state.loadingMore) {
            els.infiniteStatus.textContent = "Loading next chunk…";
            els.infiniteLoadMoreBtn.classList.add("hidden");
        } else if (pi?.hasMore) {
            els.infiniteStatus.textContent = "Scroll down for more";
            els.infiniteLoadMoreBtn.classList.remove("hidden");
        } else {
            els.infiniteStatus.textContent = loadedCount > 0 ? "All rows loaded" : "No rows";
            els.infiniteLoadMoreBtn.classList.add("hidden");
        }
    }
}

function scheduleServerFilterReload() {
    if (!isServerPaginatedView() || isFullyLoadedLocally()) return;
    if (state.serverFilterTimer) {
        window.clearTimeout(state.serverFilterTimer);
    }
    state.serverFilterTimer = window.setTimeout(() => {
        state.serverFilterTimer = null;
        resetPaginationState();
        void reloadActiveViewRows({ preserveSchema: true, preserveFilterFocus: true });
    }, 260);
}

function updateActiveSubtitle() {
    if (!state.activeView) return;
    const { kind, id, table, meta } = state.activeView;
    const pi = state.pageInfo;
    const countText = pi && pi.totalCount != null
        ? `${formatCount(pi.totalCount, pi.totalCountEstimated)} rows`
        : `${state.rows.length}${pi?.hasMore ? "+" : ""} rows`;
    if (kind === "sql") {
        els.gridSubtitle.textContent = `ds://${state.cellInfo.cellId}/${id}/${table} · ${countText}`;
    } else if (kind === "rest") {
        els.gridSubtitle.textContent = `ds://${state.cellInfo.cellId}/rest:${id}/${meta.name} · ${countText} (${meta.updateMethod || "PATCH"})`;
    }
}

async function openSqlTable(datasourceId, tableName) {
    clearBanner();
    state.activeView = { kind: "sql", id: datasourceId, table: tableName };
    state.schema = null;
    resetPendingChanges();
    resetViewGridState();
    highlightActiveNav();
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    await reloadActiveViewRows();
}

async function openRestResource(restId, resourceMeta) {
    clearBanner();
    state.activeView = { kind: "rest", id: restId, table: resourceMeta.name, meta: resourceMeta };
    state.schema = null;
    resetPendingChanges();
    resetViewGridState();
    highlightActiveNav();
    updateContextualControls();

    await reloadActiveViewRows();
}

async function reloadActiveViewRows(options = {}) {
    if (!state.activeView) return;
    const { kind, id, table, meta } = state.activeView;
    const { cursor = state.currentCursor, preserveSchema = false, preserveFilterFocus = false } = options;
    const reqSeq = ++state.fetchSeq;

    if (kind === "sql") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`);
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`);

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq) return;

        if (!schemaRes.ok || !rowsRes.ok) {
            showBanner("error", `Failed to load SQL table: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            return;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        if (preserveFilterFocus) {
            renderGridBody();
        } else {
            renderGrid();
        }
        updatePaginationBar();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
    } else if (kind === "rest") {
        const qs = buildServerRowsQuery(cursor, true, meta);
        const rowsPromise = apiJson(`/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/rows${qs}`);
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/schema`);

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq) return;

        if (!schemaRes.ok || !rowsRes.ok) {
            showBanner("error", `Failed to load REST resource: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            return;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        els.gridTitle.textContent = `rest:${id} / ${meta.name}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderRestParamsBar(id, meta);
        if (preserveFilterFocus) {
            renderGridBody();
        } else {
            renderGrid();
        }
        updatePaginationBar();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
    } else if (kind === "endpoints") {
        await loadCellInfo();
        const [schemaRes, rowsRes] = await Promise.all([
            apiJson("/api/v1/endpoints/schema"),
            apiJson("/api/v1/endpoints/rows")
        ]);
        if (reqSeq !== state.fetchSeq) return;

        if (!schemaRes.ok || !rowsRes.ok) {
            showBanner("error", "Failed to load Hosted Endpoints grid.");
            return;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        state.pageInfo = null;
        els.gridTitle.textContent = "cell:system / Endpoints";
        els.gridSubtitle.textContent = `ds://${state.cellInfo.cellId}/endpoints/* · ${state.rows.length} hosted REST route(s)`;
        renderPluginStrip([]);
        renderGrid();
        updatePaginationBar();
    } else if (kind === "git") {
        const endpointMap = {
            Commits: "commits",
            Branches: "branches",
            Source_Files: "files"
        };
        const [schemaRes, rowsRes] = await Promise.all([
            apiJson(`/api/v1/logic/repos/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`),
            apiJson(`/api/v1/logic/repos/${encodeURIComponent(id)}/${endpointMap[table]}`)
        ]);
        if (reqSeq !== state.fetchSeq) return;

        if (!schemaRes.ok || !rowsRes.ok) {
            showBanner("error", "Failed to load Git virtual table.");
            return;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        state.pageInfo = null;
        els.gridTitle.textContent = `git:${id} / ${table}`;
        els.gridSubtitle.textContent = `Git-as-a-Database · ${state.rows.length} rows`;
        renderPluginStrip([]);
        renderGrid();
        updatePaginationBar();
    } else if (kind === "rest-ops") {
        state.pageInfo = null;
        renderGrid();
        updatePaginationBar();
    }
}

async function navigatePage(direction) {
    if (!isServerPaginatedView() || state.paginationMode !== "pages") return;
    const pi = state.pageInfo;
    if (direction === "first") {
        state.currentPageIndex = 1;
        state.currentCursor = null;
    } else if (direction === "next") {
        if (!pi?.hasMore || !pi.nextCursor) return;
        state.currentPageIndex += 1;
        state.currentCursor = pi.nextCursor;
    } else if (direction === "prev") {
        if (!pi?.hasPrev || !pi.prevCursor) return;
        state.currentPageIndex = Math.max(1, state.currentPageIndex - 1);
        state.currentCursor = pi.prevCursor;
    }
    state.activeCell = null;
    state.selectedRowIdx = null;
    if (els.gridContainer) {
        els.gridContainer.scrollTop = 0;
    }
    await reloadActiveViewRows({ cursor: state.currentCursor, preserveSchema: true });
}

async function loadNextInfiniteChunk() {
    if (!isServerPaginatedView() || state.paginationMode !== "infinite") return;
    if (state.loadingMore || !state.pageInfo?.hasMore || !state.pageInfo?.nextCursor) return;

    const { kind, id, table, meta } = state.activeView;
    const reqSeq = state.fetchSeq;
    const prevTotal = state.pageInfo.totalCount;
    const prevEstimated = state.pageInfo.totalCountEstimated;
    state.loadingMore = true;
    updatePaginationBar();

    try {
        const qs = buildServerRowsQuery(state.pageInfo.nextCursor, false, kind === "rest" ? meta : null);
        const url = kind === "sql"
            ? `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`
            : `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/rows${qs}`;
        const rowsRes = await apiJson(url);
        if (reqSeq !== state.fetchSeq) return;

        if (!rowsRes.ok) {
            showBanner("error", `Failed to load next chunk: ${rowsRes.data?.error || rowsRes.status}`);
            return;
        }
        const nextRows = rowsRes.data.rows || [];
        if (nextRows.length > 0) {
            state.rows = state.rows.concat(nextRows);
        }
        const nextPi = rowsRes.data.pageInfo || null;
        if (nextPi) {
            state.pageInfo = {
                ...nextPi,
                totalCount: nextPi.totalCount != null ? nextPi.totalCount : prevTotal,
                totalCountEstimated: nextPi.totalCount != null ? nextPi.totalCountEstimated : prevEstimated
            };
        } else {
            state.pageInfo = { ...state.pageInfo, hasMore: false, nextCursor: null };
        }
        renderGridBody();
        updateActiveSubtitle();
    } finally {
        if (reqSeq === state.fetchSeq) {
            state.loadingMore = false;
            updatePaginationBar();
        }
    }
}

function maybePrefetchInfiniteIfUnderfilled() {
    if (!isServerPaginatedView() || state.paginationMode !== "infinite") return;
    if (state.loadingMore || !state.pageInfo?.hasMore) return;
    const el = els.gridContainer;
    if (!el) return;
    if (el.scrollHeight <= el.clientHeight + 40) {
        void loadNextInfiniteChunk();
    }
}

async function setPaginationMode(mode) {
    const normalized = mode === "infinite" ? "infinite" : "pages";
    if (state.paginationMode === normalized) return;
    state.paginationMode = normalized;
    writeStorage("datasheet.paginationMode", normalized);
    resetPaginationState();
    if (isServerPaginatedView()) {
        await reloadActiveViewRows({ preserveSchema: true });
    } else {
        updatePaginationBar();
    }
}

function handleGridContainerScroll() {
    if (!isServerPaginatedView() || state.paginationMode !== "infinite") return;
    if (state.scrollRafId !== null) return;
    state.scrollRafId = window.requestAnimationFrame(() => {
        state.scrollRafId = null;
        const el = els.gridContainer;
        const nearBottom = Boolean(el && (el.scrollTop + el.clientHeight >= el.scrollHeight - 320));
        const visibleRows = getProcessedRows();
        if (visibleRows.length > 0) {
            const { startIdx, endIdx } = computeVirtualWindow(visibleRows.length);
            if (startIdx !== state.virtualStart || endIdx !== state.virtualEnd) {
                renderGridBody();
            }
        }
        if (nearBottom || (el && (el.scrollTop + el.clientHeight >= el.scrollHeight - 320))) {
            void loadNextInfiniteChunk();
        }
    });
}

function computeVirtualWindow(totalRows) {
    const el = els.gridContainer;
    const scrollTop = el ? el.scrollTop : 0;
    const viewportHeight = (el && el.clientHeight > 0) ? el.clientHeight : 540;
    const startIdx = Math.max(0, Math.floor(scrollTop / VIRTUAL_ROW_HEIGHT) - VIRTUAL_OVERSCAN);
    const endIdx = Math.min(totalRows, Math.ceil((scrollTop + viewportHeight) / VIRTUAL_ROW_HEIGHT) + VIRTUAL_OVERSCAN);
    return { startIdx, endIdx };
}

function openRestOperationsGrid(restSource) {
    clearBanner();
    state.activeView = { kind: "rest-ops", id: restSource.id, table: "Operations", meta: restSource };
    resetPendingChanges();
    resetViewGridState();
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
    updatePaginationBar();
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
    resetViewGridState();
    highlightActiveNav();
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    await reloadActiveViewRows();
}

async function openGitTable(repoName, virtualTable) {
    clearBanner();
    state.activeView = { kind: "git", id: repoName, table: virtualTable };
    resetPendingChanges();
    resetViewGridState();
    highlightActiveNav();
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    await reloadActiveViewRows();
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

function activeViewKey() {
    if (!state.activeView) return "";
    return `${state.activeView.kind}:${state.activeView.id}:${state.activeView.table}`;
}

function isNumericType(dsType) {
    return dsType === "INTEGER" || dsType === "DECIMAL";
}

function defaultColWidth(col) {
    if (col.datasheetType === "BOOLEAN") return 92;
    if (col.datasheetType === "INTEGER") return 105;
    if (col.datasheetType === "DECIMAL") return 115;
    if (col.datasheetType === "JSON") return 210;
    if (col.name === "description" || col.name === "sqlTemplate" || col.name === "content") return 260;
    if (col.name === "name" || col.name === "pathTemplate" || col.name === "path") return 195;
    return 155;
}

function getColWidth(col) {
    const viewWidths = state.colWidths[activeViewKey()];
    if (viewWidths && typeof viewWidths[col.name] === "number") {
        return viewWidths[col.name];
    }
    return defaultColWidth(col);
}

function setColWidth(colName, widthPx) {
    const key = activeViewKey();
    if (!key) return;
    if (!state.colWidths[key]) {
        state.colWidths[key] = {};
    }
    state.colWidths[key][colName] = Math.max(70, Math.round(widthPx));
}

function getEffectiveCellValue(row, colName, pkCol) {
    const pkVal = pkCol ? row[pkCol] : null;
    if (pkVal !== null) {
        const edit = state.dirtyEdits.get(`${pkVal}::${colName}`);
        if (edit) return edit.value;
    }
    return row[colName];
}

function valueToFilterString(val) {
    if (val == null) return "";
    if (typeof val === "object") return JSON.stringify(val);
    return String(val);
}

function matchesColumnFilter(val, rawExpr, col) {
    const expr = String(rawExpr ?? "").trim();
    if (!expr) return true;

    if (col.datasheetType === "BOOLEAN") {
        const boolVal = val === true || val === 1 || String(val).toLowerCase() === "true";
        if (expr === "true") return boolVal;
        if (expr === "false") return !boolVal;
    }

    const lower = expr.toLowerCase();
    const isEmptyVal = val == null || String(val).trim() === "";
    if (lower === "=null" || lower === "is:null" || lower === "=empty") {
        return isEmptyVal;
    }
    if (lower === "!null" || lower === "not:null" || lower === "!empty") {
        return !isEmptyVal;
    }

    // Range syntax: min..max (supports decimals and dates)
    const rangeIdx = expr.indexOf("..");
    if (rangeIdx > 0 && rangeIdx < expr.length - 2 && expr.indexOf("..", rangeIdx + 2) === -1) {
        const loRaw = expr.slice(0, rangeIdx).trim();
        const hiRaw = expr.slice(rangeIdx + 2).trim();
        if (loRaw && hiRaw) {
            if (isEmptyVal) return false;
            if (isNumericType(col.datasheetType) || (!Number.isNaN(Number(loRaw)) && !Number.isNaN(Number(hiRaw)) && !Number.isNaN(Number(val)))) {
                const num = Number(val);
                const lo = Number(loRaw);
                const hi = Number(hiRaw);
                return Number.isFinite(num) && Number.isFinite(lo) && Number.isFinite(hi) && num >= lo && num <= hi;
            }
            const s = valueToFilterString(val).toLowerCase();
            return s >= loRaw.toLowerCase() && s <= hiRaw.toLowerCase();
        }
    }

    // Comparison operators: >=, <=, !=, >, <, =
    const opMatch = expr.match(/^(>=|<=|!=|>|<|=)\s*(.+)$/);
    if (opMatch) {
        const [, op, operand] = opMatch;
        const opLower = operand.trim().toLowerCase();
        if (isNumericType(col.datasheetType) && !isEmptyVal && !Number.isNaN(Number(operand)) && !Number.isNaN(Number(val))) {
            const left = Number(val);
            const right = Number(operand);
            switch (op) {
                case ">": return left > right;
                case ">=": return left >= right;
                case "<": return left < right;
                case "<=": return left <= right;
                case "=": return left === right;
                case "!=": return left !== right;
            }
        }
        const leftStr = valueToFilterString(val).trim().toLowerCase();
        switch (op) {
            case "=": return leftStr === opLower;
            case "!=": return leftStr !== opLower;
            case ">": return leftStr > opLower;
            case ">=": return leftStr >= opLower;
            case "<": return leftStr < opLower;
            case "<=": return leftStr <= opLower;
        }
    }

    // Negation prefix: !term
    if (expr.startsWith("!") && expr.length > 1) {
        const term = expr.slice(1).trim().toLowerCase();
        return !valueToFilterString(val).toLowerCase().includes(term);
    }

    return valueToFilterString(val).toLowerCase().includes(lower);
}

function matchesGlobalFilter(row, query, columns, pkCol) {
    const q = query.trim().toLowerCase();
    if (!q) return true;
    for (const col of columns) {
        const val = getEffectiveCellValue(row, col.name, pkCol);
        if (valueToFilterString(val).toLowerCase().includes(q)) {
            return true;
        }
    }
    return false;
}

function compareGridValues(a, b, col, dir) {
    const aEmpty = a == null || String(a).trim() === "";
    const bEmpty = b == null || String(b).trim() === "";
    if (aEmpty && bEmpty) return 0;
    if (aEmpty) return 1; // Keep blanks at bottom regardless of sort direction
    if (bEmpty) return -1;

    let cmp;
    if (isNumericType(col.datasheetType)) {
        const na = Number(a);
        const nb = Number(b);
        if (Number.isFinite(na) && Number.isFinite(nb)) {
            cmp = na - nb;
        } else {
            cmp = String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: "base" });
        }
    } else if (col.datasheetType === "BOOLEAN") {
        const ba = (a === true || a === 1 || String(a).toLowerCase() === "true") ? 1 : 0;
        const bb = (b === true || b === 1 || String(b).toLowerCase() === "true") ? 1 : 0;
        cmp = ba - bb;
    } else if (col.datasheetType === "DATE" || col.datasheetType === "TIMESTAMP") {
        const ta = Date.parse(String(a));
        const tb = Date.parse(String(b));
        if (!Number.isNaN(ta) && !Number.isNaN(tb)) {
            cmp = ta - tb;
        } else {
            cmp = String(a).localeCompare(String(b));
        }
    } else {
        cmp = valueToFilterString(a).localeCompare(valueToFilterString(b), undefined, { numeric: true, sensitivity: "base" });
    }
    return dir === "desc" ? -cmp : cmp;
}

function getProcessedRows() {
    const schema = state.schema;
    if (!schema) return [];
    const columns = schema.columns || [];
    const pkCol = (schema.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;

    let list = state.rows.filter(row => {
        if (!matchesGlobalFilter(row, state.globalFilter, columns, pkCol)) {
            return false;
        }
        for (const col of columns) {
            const f = state.colFilters[col.name];
            if (f && !matchesColumnFilter(getEffectiveCellValue(row, col.name, pkCol), f, col)) {
                return false;
            }
        }
        return true;
    });

    if (state.sortSpecs.length > 0) {
        const colByName = new Map(columns.map(c => [c.name, c]));
        list = [...list].sort((rowA, rowB) => {
            for (const spec of state.sortSpecs) {
                const col = colByName.get(spec.col);
                if (!col) continue;
                const cmp = compareGridValues(
                    getEffectiveCellValue(rowA, col.name, pkCol),
                    getEffectiveCellValue(rowB, col.name, pkCol),
                    col,
                    spec.dir
                );
                if (cmp !== 0) return cmp;
            }
            return 0;
        });
    }

    return list;
}

function toggleColumnSort(colName, multi) {
    const idx = state.sortSpecs.findIndex(s => s.col === colName);
    if (!multi) {
        if (idx === -1 || state.sortSpecs.length > 1) {
            state.sortSpecs = [{ col: colName, dir: "asc" }];
        } else if (state.sortSpecs[0].dir === "asc") {
            state.sortSpecs = [{ col: colName, dir: "desc" }];
        } else {
            state.sortSpecs = [];
        }
    } else {
        if (idx === -1) {
            state.sortSpecs.push({ col: colName, dir: "asc" });
        } else if (state.sortSpecs[idx].dir === "asc") {
            state.sortSpecs[idx].dir = "desc";
        } else {
            state.sortSpecs.splice(idx, 1);
        }
    }
    state.selectedRowIdx = null;
    state.activeCell = null;
    updateFilterBarControls();
    if (isServerPaginatedView() && !isFullyLoadedLocally()) {
        resetPaginationState();
        renderGrid();
        void reloadActiveViewRows({ preserveSchema: true });
    } else {
        renderGrid();
    }
}

function hasActiveFiltersOrSort() {
    if (state.globalFilter.trim() !== "") return true;
    if (state.sortSpecs.length > 0) return true;
    return Object.values(state.colFilters).some(v => String(v ?? "").trim() !== "");
}

function updateFilterBarControls() {
    if (!els.gridBar) return;
    els.gridSearchClear.classList.toggle("hidden", state.globalFilter === "");
    els.clearFiltersBtn.classList.toggle("hidden", !hasActiveFiltersOrSort());
    els.toggleFiltersBtn.classList.toggle("active", state.showFilterRow);
}

function clearAllFilters() {
    state.globalFilter = "";
    state.colFilters = {};
    state.sortSpecs = [];
    state.selectedRowIdx = null;
    state.activeCell = null;
    els.gridSearchInput.value = "";
    updateFilterBarControls();
    if (isServerPaginatedView() && !isFullyLoadedLocally()) {
        resetPaginationState();
        void reloadActiveViewRows({ preserveSchema: true });
    } else {
        renderGrid();
    }
}

function formatStatNum(n) {
    if (!Number.isFinite(n)) return "";
    return Number.isInteger(n) ? String(n) : n.toFixed(2).replace(/\.?0+$/, "");
}

function updateGridStats(visibleRows) {
    if (!state.schema) return;
    const loaded = state.rows.length;
    const shown = visibleRows.length;
    const pi = state.pageInfo;
    const parts = [];
    if (isServerPaginatedView() && pi && pi.totalCount != null) {
        const totalLabel = formatCount(pi.totalCount, pi.totalCountEstimated);
        if (shown !== loaded) {
            if (loaded >= pi.totalCount) {
                parts.push(`${shown.toLocaleString()} of ${totalLabel} rows`);
            } else {
                parts.push(`${shown.toLocaleString()} shown · ${loaded.toLocaleString()} of ${totalLabel} rows`);
            }
        } else if (loaded < pi.totalCount) {
            parts.push(`${loaded.toLocaleString()} of ${totalLabel} rows`);
        } else {
            parts.push(`${totalLabel} row${pi.totalCount === 1 ? "" : "s"}`);
        }
    } else if (shown !== loaded) {
        parts.push(`${shown} of ${loaded} rows`);
    } else {
        parts.push(`${loaded} row${loaded === 1 ? "" : "s"}`);
    }
    if (state.pendingInserts.length > 0) {
        parts.push(`${state.pendingInserts.length} new`);
    }
    if (state.sortSpecs.length > 0) {
        const sortDesc = state.sortSpecs.map(s => `${s.col} ${s.dir === "asc" ? "▲" : "▼"}`).join(", ");
        parts.push(`Sort: ${sortDesc}`);
    }
    els.gridStats.textContent = parts.join(" · ");

    if (!state.activeCell) {
        els.gridActiveCell.textContent = "";
        return;
    }

    const { rowIdx, colName, isNew } = state.activeCell;
    const col = (state.schema.columns || []).find(c => c.name === colName);
    if (!col) {
        els.gridActiveCell.textContent = "";
        return;
    }

    const pkCol = (state.schema.primaryKeyColumns && state.schema.primaryKeyColumns[0]) || null;
    let label = `${isNew ? "NEW" : `R${rowIdx + 1}`} · ${col.name} (${col.datasheetType})`;
    if (isNumericType(col.datasheetType) && visibleRows.length > 0) {
        let sum = 0;
        let count = 0;
        for (const r of visibleRows) {
            const v = getEffectiveCellValue(r, col.name, pkCol);
            if (v != null && String(v).trim() !== "") {
                const num = Number(v);
                if (Number.isFinite(num)) {
                    sum += num;
                    count++;
                }
            }
        }
        if (count > 0) {
            label += ` · Sum ${formatStatNum(sum)} · Avg ${formatStatNum(sum / count)}`;
        }
    }
    els.gridActiveCell.textContent = label;
}

function setActiveCell(tr, td, rowIdx, colName, isNew = false) {
    els.gridBody.querySelectorAll("tr.is-active-row").forEach(el => el.classList.remove("is-active-row"));
    els.gridBody.querySelectorAll("td.is-active-cell").forEach(el => el.classList.remove("is-active-cell"));
    if (tr) tr.classList.add("is-active-row");
    if (td) td.classList.add("is-active-cell");
    state.activeCell = { rowIdx, colName, isNew };
    updateGridStats(getProcessedRows());
}

function focusGridCell(rowIdx, colName) {
    const escapedCol = CSS.escape(colName);
    const target = els.gridBody.querySelector(`[data-row-idx="${rowIdx}"][data-col-name="${escapedCol}"]`);
    if (!target) return;
    target.focus();
    if (typeof target.select === "function" && target.tagName === "INPUT" && target.type !== "checkbox") {
        target.select();
    }
}

function startColumnResize(e, colName, colEl, thEl) {
    e.preventDefault();
    e.stopPropagation();
    const resizer = e.currentTarget;
    resizer.classList.add("resizing");
    const startX = e.clientX;
    const startWidth = thEl.getBoundingClientRect().width;

    const onMove = (moveEvent) => {
        const nextWidth = Math.max(70, Math.round(startWidth + (moveEvent.clientX - startX)));
        colEl.style.width = `${nextWidth}px`;
        setColWidth(colName, nextWidth);
    };

    const onUp = () => {
        resizer.classList.remove("resizing");
        document.removeEventListener("mousemove", onMove);
        document.removeEventListener("mouseup", onUp);
    };

    document.addEventListener("mousemove", onMove);
    document.addEventListener("mouseup", onUp);
}

function renderGrid() {
    const schema = state.schema;
    if (!schema) return;
    els.gridBar.classList.remove("hidden");

    const pkCol = (schema.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;
    const showAddCol = canAddColumns();
    const showDeleteCol = canInsertOrDeleteRows() && pkCol !== null;
    const showRowActionCol = showDeleteCol || state.pendingInserts.length > 0;

    // 1. Colgroup for predictable, resizable column widths
    els.gridColgroup.innerHTML = "";
    const colElements = new Map();

    const colGutter = document.createElement("col");
    colGutter.style.width = "44px";
    els.gridColgroup.appendChild(colGutter);

    if (showTryCol) {
        const cTry = document.createElement("col");
        cTry.style.width = "70px";
        els.gridColgroup.appendChild(cTry);
    }
    for (const col of schema.columns) {
        const c = document.createElement("col");
        c.style.width = `${getColWidth(col)}px`;
        els.gridColgroup.appendChild(c);
        colElements.set(col.name, c);
    }
    if (showAddCol) {
        const cAdd = document.createElement("col");
        cAdd.style.width = "96px";
        els.gridColgroup.appendChild(cAdd);
    }
    if (showRowActionCol) {
        const cAct = document.createElement("col");
        cAct.style.width = "76px";
        els.gridColgroup.appendChild(cAct);
    }

    // 2. Table Header Row (with sort + column resizers)
    els.gridHead.innerHTML = "";
    const trHead = document.createElement("tr");
    trHead.className = "header-row";

    const thGutter = document.createElement("th");
    thGutter.className = "row-gutter-th";
    thGutter.innerHTML = `#<span class="col-type">ROW</span>`;
    trHead.appendChild(thGutter);

    if (showTryCol) {
        const thAction = document.createElement("th");
        thAction.innerHTML = `Try<span class="col-type">ACTION</span>`;
        trHead.appendChild(thAction);
    }

    for (const col of schema.columns) {
        const th = document.createElement("th");
        th.className = "sortable-col";
        const sortIdx = state.sortSpecs.findIndex(s => s.col === col.name);
        const sortSpec = sortIdx >= 0 ? state.sortSpecs[sortIdx] : null;
        if (sortSpec) {
            th.classList.add("is-sorted");
        }

        const titleRow = document.createElement("div");
        titleRow.className = "th-title-row";

        const nameSpan = document.createElement("span");
        nameSpan.className = "th-name";
        nameSpan.textContent = `${col.name}${col.primaryKey ? " (PK)" : ""}`;
        nameSpan.title = `${col.name} (${col.datasheetType}) — Click to sort, Shift+Click for multi-sort`;

        const sortSpan = document.createElement("span");
        sortSpan.className = "sort-indicator";
        if (sortSpec) {
            const prefix = state.sortSpecs.length > 1 ? String(sortIdx + 1) : "";
            sortSpan.textContent = `${prefix}${sortSpec.dir === "asc" ? "▲" : "▼"}`;
        } else {
            sortSpan.textContent = "⇅";
        }

        titleRow.append(nameSpan, sortSpan);

        const typeSpan = document.createElement("span");
        typeSpan.className = "col-type";
        typeSpan.textContent = col.datasheetType;

        const resizer = document.createElement("div");
        resizer.className = "col-resizer";
        resizer.title = "Drag to resize column (double-click to reset)";
        resizer.addEventListener("mousedown", (e) => startColumnResize(e, col.name, colElements.get(col.name), th));
        resizer.addEventListener("click", (e) => e.stopPropagation());
        resizer.addEventListener("dblclick", (e) => {
            e.stopPropagation();
            const defWidth = defaultColWidth(col);
            colElements.get(col.name).style.width = `${defWidth}px`;
            setColWidth(col.name, defWidth);
        });

        th.append(titleRow, typeSpan, resizer);
        th.addEventListener("click", (e) => toggleColumnSort(col.name, e.shiftKey));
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

    // 3. Per-column Filter Row (preserved while typing into filter inputs)
    if (state.showFilterRow && schema.columns.length > 0) {
        const trFilter = document.createElement("tr");
        trFilter.className = "filter-row";

        const thGutterFilter = document.createElement("th");
        thGutterFilter.className = "row-gutter-th";
        thGutterFilter.title = "Per-column filter row";
        thGutterFilter.textContent = "⌕";
        trFilter.appendChild(thGutterFilter);

        if (showTryCol) {
            trFilter.appendChild(document.createElement("th"));
        }

        for (const col of schema.columns) {
            const thF = document.createElement("th");
            const currentVal = state.colFilters[col.name] ?? "";

            if (col.datasheetType === "BOOLEAN") {
                const sel = document.createElement("select");
                sel.className = "col-filter-select";
                sel.ariaLabel = `Filter ${col.name}`;
                if (currentVal) sel.classList.add("has-filter");
                for (const [val, label] of [["", "All"], ["true", "True"], ["false", "False"]]) {
                    const opt = document.createElement("option");
                    opt.value = val;
                    opt.textContent = label;
                    if (val === currentVal) opt.selected = true;
                    sel.appendChild(opt);
                }
                sel.addEventListener("change", () => {
                    if (sel.value) state.colFilters[col.name] = sel.value;
                    else delete state.colFilters[col.name];
                    state.selectedRowIdx = null;
                    state.activeCell = null;
                    sel.classList.toggle("has-filter", Boolean(sel.value));
                    updateFilterBarControls();
                    renderGridBody();
                    if (isServerPaginatedView()) {
                        scheduleServerFilterReload();
                    }
                });
                thF.appendChild(sel);
            } else {
                const fInput = document.createElement("input");
                fInput.type = "text";
                fInput.className = "col-filter-input";
                fInput.ariaLabel = `Filter ${col.name}`;
                fInput.placeholder = isNumericType(col.datasheetType) ? "e.g. >50, 10..99" : "Filter…";
                fInput.title = "Filter by substring, !exclude, =null, !null, or > / >= / < / <= / min..max";
                fInput.value = currentVal;
                if (currentVal) fInput.classList.add("has-filter");
                fInput.addEventListener("input", () => {
                    if (fInput.value) state.colFilters[col.name] = fInput.value;
                    else delete state.colFilters[col.name];
                    state.selectedRowIdx = null;
                    state.activeCell = null;
                    fInput.classList.toggle("has-filter", fInput.value !== "");
                    updateFilterBarControls();
                    renderGridBody();
                    if (isServerPaginatedView()) {
                        scheduleServerFilterReload();
                    }
                });
                fInput.addEventListener("keydown", (e) => {
                    if (e.key === "Escape") {
                        if (fInput.value !== "") {
                            fInput.value = "";
                            delete state.colFilters[col.name];
                            state.selectedRowIdx = null;
                            state.activeCell = null;
                            fInput.classList.remove("has-filter");
                            updateFilterBarControls();
                            renderGridBody();
                            if (isServerPaginatedView()) {
                                scheduleServerFilterReload();
                            }
                        } else {
                            fInput.blur();
                        }
                    } else if (e.key === "Enter" && isServerPaginatedView() && !isFullyLoadedLocally()) {
                        if (state.serverFilterTimer) {
                            window.clearTimeout(state.serverFilterTimer);
                            state.serverFilterTimer = null;
                        }
                        resetPaginationState();
                        void reloadActiveViewRows({ preserveSchema: true, preserveFilterFocus: true });
                    }
                });
                thF.appendChild(fInput);
            }
            trFilter.appendChild(thF);
        }

        if (showAddCol) {
            trFilter.appendChild(document.createElement("th"));
        }
        if (showRowActionCol) {
            trFilter.appendChild(document.createElement("th"));
        }
        els.gridHead.appendChild(trFilter);
    }

    updateFilterBarControls();
    renderGridBody();
}

function createVirtualSpacerRow(colSpan, heightPx) {
    const tr = document.createElement("tr");
    tr.className = "virtual-spacer";
    tr.setAttribute("aria-hidden", "true");
    const td = document.createElement("td");
    td.colSpan = colSpan;
    td.style.height = `${Math.max(0, Math.round(heightPx))}px`;
    tr.appendChild(td);
    return tr;
}

function renderGridBody() {
    const schema = state.schema;
    if (!schema) return;

    const pkCol = (schema.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;
    const showAddCol = canAddColumns();
    const showDeleteCol = canInsertOrDeleteRows() && pkCol !== null;
    const showRowActionCol = showDeleteCol || state.pendingInserts.length > 0;
    const colSpan = 1 + (showTryCol ? 1 : 0) + schema.columns.length + (showAddCol ? 1 : 0) + (showRowActionCol ? 1 : 0);

    const visibleRows = getProcessedRows();
    updateGridStats(visibleRows);

    const isServerPaged = isServerPaginatedView();
    const isVirtualized = isServerPaged && state.paginationMode === "infinite" && visibleRows.length > 0;
    const prevScrollTop = isVirtualized && els.gridContainer ? els.gridContainer.scrollTop : null;
    if (els.dataGrid) {
        els.dataGrid.classList.toggle("is-virtualized", isVirtualized);
    }

    if (visibleRows.length === 0 && state.pendingInserts.length === 0) {
        state.virtualStart = 0;
        state.virtualEnd = 0;
        const trEmpty = document.createElement("tr");
        trEmpty.className = "grid-empty-row";
        const tdEmpty = document.createElement("td");
        tdEmpty.colSpan = colSpan;
        tdEmpty.textContent = (state.rows.length > 0 || hasActiveFiltersOrSort())
            ? "No rows match the active filter(s). Click Clear to show all rows."
            : (canInsertOrDeleteRows()
                ? "No rows yet. Click + Add Row to insert a row inline."
                : "No rows to display.");
        trEmpty.appendChild(tdEmpty);
        els.gridBody.replaceChildren(trEmpty);
        updatePaginationBar(0);
        return;
    }

    let startIdx = 0;
    let endIdx = visibleRows.length;
    if (isVirtualized) {
        const win = computeVirtualWindow(visibleRows.length);
        startIdx = win.startIdx;
        endIdx = win.endIdx;
    }
    state.virtualStart = startIdx;
    state.virtualEnd = endIdx;

    const fragment = document.createDocumentFragment();
    if (isVirtualized && startIdx > 0) {
        fragment.appendChild(createVirtualSpacerRow(colSpan, startIdx * VIRTUAL_ROW_HEIGHT));
    }

    const rowNumberOffset = (isServerPaged && state.paginationMode === "pages")
        ? (state.currentPageIndex - 1) * state.pageSize
        : 0;

    for (let rowIdx = startIdx; rowIdx < endIdx; rowIdx++) {
        const row = visibleRows[rowIdx];
        const tr = document.createElement("tr");
        if (state.selectedRowIdx === rowIdx) {
            tr.classList.add("row-selected");
        }
        const pkVal = pkCol ? row[pkCol] : null;

        // Sticky row number gutter
        const tdGutter = document.createElement("td");
        tdGutter.className = "row-gutter-td";
        tdGutter.textContent = String(rowNumberOffset + rowIdx + 1);
        tdGutter.title = "Click to select row";
        tdGutter.addEventListener("click", () => {
            state.selectedRowIdx = state.selectedRowIdx === rowIdx ? null : rowIdx;
            els.gridBody.querySelectorAll("tr.row-selected").forEach(el => el.classList.remove("row-selected"));
            if (state.selectedRowIdx === rowIdx) {
                tr.classList.add("row-selected");
            }
        });
        tr.appendChild(tdGutter);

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
            if (isNumericType(col.datasheetType)) {
                td.classList.add("num-cell");
            }
            const val = row[col.name];
            const editKey = pkVal !== null ? `${pkVal}::${col.name}` : null;
            const pendingEdit = editKey ? state.dirtyEdits.get(editKey) : null;
            const displayVal = pendingEdit ? pendingEdit.value : val;
            if (pendingEdit) {
                td.classList.add("dirty");
            }
            if (state.activeCell && !state.activeCell.isNew && state.activeCell.rowIdx === rowIdx && state.activeCell.colName === col.name) {
                tr.classList.add("is-active-row");
                td.classList.add("is-active-cell");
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
                    setActiveCell(tr, td, rowIdx, col.name, false);
                    const latest = editKey && state.dirtyEdits.has(editKey) ? state.dirtyEdits.get(editKey).value : val;
                    openJsonCellModal(pkVal, col, latest, td, chip);
                });
                td.appendChild(chip);
            } else if (col.datasheetType === "BOOLEAN" && col.editable && isEditableView() && pkVal !== null) {
                td.classList.add("bool-cell");
                const cb = document.createElement("input");
                cb.type = "checkbox";
                cb.dataset.rowIdx = String(rowIdx);
                cb.dataset.colName = col.name;
                const original = Boolean(val);
                cb.checked = pendingEdit ? Boolean(pendingEdit.value) : original;
                cb.addEventListener("focus", () => setActiveCell(tr, td, rowIdx, col.name, false));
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
                    updateGridStats(visibleRows);
                });
                cb.addEventListener("keydown", (e) => {
                    if (e.key === "ArrowUp") {
                        e.preventDefault();
                        focusGridCell(rowIdx - 1, col.name);
                    } else if (e.key === "ArrowDown") {
                        e.preventDefault();
                        focusGridCell(rowIdx + 1, col.name);
                    }
                });
                td.addEventListener("click", (e) => {
                    if (e.target !== cb) {
                        cb.checked = !cb.checked;
                        cb.dispatchEvent(new Event("change"));
                        cb.focus();
                    }
                });
                td.appendChild(cb);
            } else if (col.editable && isEditableView() && pkVal !== null) {
                const input = document.createElement("input");
                input.className = "cell-input";
                input.dataset.rowIdx = String(rowIdx);
                input.dataset.colName = col.name;
                if (col.datasheetType === "INTEGER") input.inputMode = "numeric";
                else if (col.datasheetType === "DECIMAL") input.inputMode = "decimal";
                input.value = displayVal ?? "";
                input.dataset.original = val ?? "";
                input.addEventListener("focus", () => setActiveCell(tr, td, rowIdx, col.name, false));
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
                    updateGridStats(visibleRows);
                });
                input.addEventListener("keydown", (e) => {
                    if (e.key === "Enter" && e.shiftKey) {
                        e.preventDefault();
                        focusGridCell(rowIdx + 1, col.name);
                    } else if (e.key === "Enter") {
                        void commitDirtyEdits();
                    } else if (e.key === "ArrowUp") {
                        e.preventDefault();
                        focusGridCell(rowIdx - 1, col.name);
                    } else if (e.key === "ArrowDown") {
                        e.preventDefault();
                        focusGridCell(rowIdx + 1, col.name);
                    } else if (e.key === "Escape") {
                        if (input.value !== input.dataset.original) {
                            input.value = input.dataset.original;
                            input.dispatchEvent(new Event("input"));
                        } else {
                            input.blur();
                        }
                    }
                });
                td.appendChild(input);
            } else if ((isEndpoints || isRestOps) && col.name === "method") {
                const badge = document.createElement("span");
                badge.className = `method-badge ${val || "GET"}`;
                badge.textContent = val || "GET";
                td.appendChild(badge);
            } else {
                td.classList.add("cell-readonly");
                const text = val == null ? "" : (typeof val === "object" ? JSON.stringify(val) : String(val));
                td.textContent = text;
                td.title = text;
                td.addEventListener("click", () => setActiveCell(tr, td, rowIdx, col.name, false));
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

        fragment.appendChild(tr);
    }

    if (isVirtualized && endIdx < visibleRows.length) {
        fragment.appendChild(createVirtualSpacerRow(colSpan, (visibleRows.length - endIdx) * VIRTUAL_ROW_HEIGHT));
    }

    state.pendingInserts.forEach((pending, idx) => {
        const navRowIdx = visibleRows.length + idx;
        fragment.appendChild(
            renderPendingInsertRow(pending, schema, showTryCol, showAddCol, showRowActionCol, navRowIdx, visibleRows)
        );
    });

    els.gridBody.replaceChildren(fragment);
    if (prevScrollTop !== null && els.gridContainer && Math.abs(els.gridContainer.scrollTop - prevScrollTop) > 1) {
        els.gridContainer.scrollTop = prevScrollTop;
    }
    updatePaginationBar(visibleRows.length);
}

function placeholderForNewCell(col) {
    if (col.primaryKey && col.datasheetType === "INTEGER") return "(auto)";
    if (col.primaryKey) return "PK (required)";
    if (col.defaultValue != null && col.defaultValue !== "") return `default: ${col.defaultValue}`;
    return col.nullable ? "NULL" : "required";
}

function renderPendingInsertRow(pending, schema, showTryCol, showAddCol, showRowActionCol, navRowIdx, visibleRows) {
    const tr = document.createElement("tr");
    tr.className = "new-row";
    tr.dataset.tempId = String(pending.tempId);

    const tdGutter = document.createElement("td");
    tdGutter.className = "row-gutter-td";
    tdGutter.textContent = "+";
    tdGutter.title = "Unsaved new row";
    tr.appendChild(tdGutter);

    if (showTryCol) {
        tr.appendChild(document.createElement("td"));
    }

    for (const col of schema.columns) {
        const td = document.createElement("td");
        td.className = "new-row-cell";
        if (isNumericType(col.datasheetType)) {
            td.classList.add("num-cell");
        }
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
            chip.addEventListener("click", () => {
                setActiveCell(tr, td, navRowIdx, col.name, true);
                openJsonCellModal(null, col, pending.values[col.name] ?? {}, td, chip, pending);
            });
            td.appendChild(chip);
        } else if (col.datasheetType === "BOOLEAN") {
            td.classList.add("bool-cell");
            const cb = document.createElement("input");
            cb.type = "checkbox";
            cb.dataset.rowIdx = String(navRowIdx);
            cb.dataset.colName = col.name;
            cb.checked = Boolean(val);
            cb.addEventListener("focus", () => setActiveCell(tr, td, navRowIdx, col.name, true));
            cb.addEventListener("change", () => {
                pending.values[col.name] = cb.checked;
                pending.touched.add(col.name);
                td.classList.add("dirty");
            });
            cb.addEventListener("keydown", (e) => {
                if (e.key === "ArrowUp") {
                    e.preventDefault();
                    focusGridCell(navRowIdx - 1, col.name);
                } else if (e.key === "ArrowDown") {
                    e.preventDefault();
                    focusGridCell(navRowIdx + 1, col.name);
                }
            });
            td.addEventListener("click", (e) => {
                if (e.target !== cb) {
                    cb.checked = !cb.checked;
                    cb.dispatchEvent(new Event("change"));
                    cb.focus();
                }
            });
            td.appendChild(cb);
        } else {
            const input = document.createElement("input");
            input.className = "cell-input";
            input.dataset.rowIdx = String(navRowIdx);
            input.dataset.colName = col.name;
            input.dataset.autoPk = String(Boolean(col.primaryKey && col.datasheetType === "INTEGER"));
            if (col.datasheetType === "INTEGER") {
                input.inputMode = "numeric";
            } else if (col.datasheetType === "DECIMAL") {
                input.inputMode = "decimal";
            }
            input.placeholder = placeholderForNewCell(col);
            input.value = val ?? "";
            input.addEventListener("focus", () => setActiveCell(tr, td, navRowIdx, col.name, true));
            input.addEventListener("input", () => {
                pending.values[col.name] = input.value;
                if (input.value !== "") {
                    pending.touched.add(col.name);
                } else {
                    pending.touched.delete(col.name);
                }
                td.classList.toggle("dirty", input.value !== "");
                updateGridStats(visibleRows);
            });
            input.addEventListener("keydown", (e) => {
                if (e.key === "Enter" && e.shiftKey) {
                    e.preventDefault();
                    focusGridCell(navRowIdx + 1, col.name);
                } else if (e.key === "Enter") {
                    e.preventDefault();
                    void commitDirtyEdits();
                } else if (e.key === "ArrowUp") {
                    e.preventDefault();
                    focusGridCell(navRowIdx - 1, col.name);
                } else if (e.key === "ArrowDown") {
                    e.preventDefault();
                    focusGridCell(navRowIdx + 1, col.name);
                } else if (e.key === "Escape") {
                    if (input.value !== "") {
                        input.value = "";
                        input.dispatchEvent(new Event("input"));
                    } else {
                        input.blur();
                    }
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

function discardAllPendingChanges() {
    if (state.dirtyEdits.size === 0 && state.pendingInserts.length === 0) return;
    resetPendingChanges();
    clearBanner();
    renderGrid();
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
    if (els.discardBtn) {
        els.discardBtn.classList.toggle("hidden", count === 0);
        els.discardBtn.textContent = `Discard (${count})`;
    }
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

els.refreshBtn.addEventListener("click", async () => {
    if (!state.activeView) return;
    clearBanner();
    resetPendingChanges();
    if (state.activeView.kind === "rest-ops") {
        await loadCellInfo();
        const updated = (state.cellInfo?.restDatasources || []).find(r => r.id === state.activeView.id);
        if (updated) {
            state.activeView.meta = updated;
            state.rows = updated.operations || [];
            els.gridSubtitle.textContent = `${updated.baseUrl} · ${state.rows.length} callable operation(s) (${updated.authType})`;
        }
        renderGrid();
        return;
    }
    if (isServerPaginatedView() && state.paginationMode === "infinite") {
        resetPaginationState();
        await reloadActiveViewRows();
    } else {
        await reloadActiveViewRows({ cursor: state.currentCursor });
    }
});
els.addColumnBtn.addEventListener("click", openAddColumnModal);
els.addRowBtn.addEventListener("click", addPendingRow);
els.discardBtn.addEventListener("click", discardAllPendingChanges);
els.commitBtn.addEventListener("click", commitDirtyEdits);
els.openapiBtn.addEventListener("click", openOpenApiModal);
els.newEndpointBtn.addEventListener("click", openNewEndpointModal);
els.connectSqlBtn.addEventListener("click", openConnectSqlModal);
els.mountRestBtn.addEventListener("click", openMountRestModal);

// Pagination mode toggle & cursor navigation events
els.modePagesBtn.addEventListener("click", () => void setPaginationMode("pages"));
els.modeInfiniteBtn.addEventListener("click", () => void setPaginationMode("infinite"));
els.pageFirstBtn.addEventListener("click", () => void navigatePage("first"));
els.pagePrevBtn.addEventListener("click", () => void navigatePage("prev"));
els.pageNextBtn.addEventListener("click", () => void navigatePage("next"));
els.infiniteLoadMoreBtn.addEventListener("click", () => void loadNextInfiniteChunk());
els.pageSizeSelect.value = String(state.pageSize);
els.pageSizeSelect.addEventListener("change", () => {
    const parsed = Number.parseInt(els.pageSizeSelect.value, 10);
    if (!Number.isFinite(parsed) || parsed <= 0) return;
    state.pageSize = parsed;
    writeStorage("datasheet.pageSize", String(parsed));
    resetPaginationState();
    if (isServerPaginatedView()) {
        void reloadActiveViewRows({ preserveSchema: true });
    } else {
        updatePaginationBar();
    }
});
els.gridContainer.addEventListener("scroll", handleGridContainerScroll, { passive: true });

// Grid search & filter bar events
els.gridSearchInput.addEventListener("input", () => {
    state.globalFilter = els.gridSearchInput.value;
    state.selectedRowIdx = null;
    state.activeCell = null;
    updateFilterBarControls();
    renderGridBody();
    if (isServerPaginatedView()) {
        scheduleServerFilterReload();
    }
});
els.gridSearchInput.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
        if (els.gridSearchInput.value !== "") {
            els.gridSearchInput.value = "";
            state.globalFilter = "";
            state.selectedRowIdx = null;
            state.activeCell = null;
            updateFilterBarControls();
            renderGridBody();
            if (isServerPaginatedView()) {
                scheduleServerFilterReload();
            }
        } else {
            els.gridSearchInput.blur();
        }
    } else if (e.key === "Enter" && isServerPaginatedView() && !isFullyLoadedLocally()) {
        if (state.serverFilterTimer) {
            window.clearTimeout(state.serverFilterTimer);
            state.serverFilterTimer = null;
        }
        resetPaginationState();
        void reloadActiveViewRows({ preserveSchema: true, preserveFilterFocus: true });
    }
});
els.gridSearchClear.addEventListener("click", () => {
    els.gridSearchInput.value = "";
    state.globalFilter = "";
    state.selectedRowIdx = null;
    state.activeCell = null;
    updateFilterBarControls();
    renderGridBody();
    if (isServerPaginatedView() && !isFullyLoadedLocally()) {
        if (state.serverFilterTimer) {
            window.clearTimeout(state.serverFilterTimer);
            state.serverFilterTimer = null;
        }
        resetPaginationState();
        void reloadActiveViewRows({ preserveSchema: true, preserveFilterFocus: true });
    }
    els.gridSearchInput.focus();
});
els.toggleFiltersBtn.addEventListener("click", () => {
    state.showFilterRow = !state.showFilterRow;
    renderGrid();
});
els.clearFiltersBtn.addEventListener("click", clearAllFilters);

// Global keyboard shortcuts (Cmd/Ctrl+S commit, '/' focus search)
document.addEventListener("keydown", (e) => {
    if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "s") {
        e.preventDefault();
        if (isEditableView() && (state.dirtyEdits.size + state.pendingInserts.length) > 0) {
            void commitDirtyEdits();
        }
        return;
    }
    const target = e.target;
    const tag = target && target.tagName ? target.tagName.toUpperCase() : "";
    const inEditable = tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || Boolean(target && target.isContentEditable);
    const anyModalOpen = [els.codeModal, els.sqlModal, els.tableModal, els.addColModal, els.restModal]
        .some(m => m && !m.classList.contains("hidden"));
    if (e.key === "/" && !e.metaKey && !e.ctrlKey && !e.altKey && !inEditable && !anyModalOpen && !els.gridBar.classList.contains("hidden")) {
        e.preventDefault();
        els.gridSearchInput.focus();
        els.gridSearchInput.select();
    }
});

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
