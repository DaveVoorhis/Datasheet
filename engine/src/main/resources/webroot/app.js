import { DerivedGraphEditor } from "./derived-graph-editor.js";
import { DerivedQbeEditor } from "./derived-qbe-editor.js";
import { TxtEditorController } from "./txt-editor-tools.js";
import { FormsController } from "./forms-ui.js";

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

function readStorageSet(key) {
    try {
        const raw = window.localStorage.getItem(key);
        if (!raw) return new Set();
        const parsed = JSON.parse(raw);
        return Array.isArray(parsed) ? new Set(parsed.map(String)) : new Set();
    } catch {
        return new Set();
    }
}

function writeStorageSet(key, setVal) {
    try {
        window.localStorage.setItem(key, JSON.stringify(Array.from(setVal)));
    } catch {
        // Ignore storage errors in restricted contexts
    }
}

const state = {
    /** @type {any} */
    cellInfo: null,
    /** @type {any} */
    activeView: null, // { kind: 'sql'|'rest'|'rest-ops'|'endpoints'|'system'|'git'|'ds', id, table, meta }
    showSystemDatasources: readStorage("datasheet.showSystemDatasources", "false") === "true",
    collapsedTreeSections: readStorageSet("datasheet.collapsedTreeSections"),
    collapsedTreeGroups: readStorageSet("datasheet.collapsedTreeGroups"),
    sidebarCollapsed: readStorage("datasheet.sidebarCollapsed", "false") === "true",
    sidebarWidth: parseInt(readStorage("datasheet.sidebarWidth", "290"), 10) || 290,
    /** @type {any} */
    schema: null,
    rows: [],
    fileRowKeyMap: new WeakMap(),
    dirtyEdits: new Map(), // key: `${pk}::${col}` -> { pk, col, value }
    pendingInserts: [], // Array of { tempId: number, values: Record<string, any>, touched: Set<string> }
    nextTempRowId: 1,
    sortSpecs: [], // Array of { col: string, dir: 'asc'|'desc' }
    colFilters: {}, // Record<string, string>
    globalFilter: "",
    showFilterRow: true,
    colWidths: {}, // Record<viewKey, Record<colName, number>>
    colOrders: {}, // Record<viewKey, string[]>
    activeCell: null, // { rowIdx: number, colName: string, isNew?: boolean }
    selectedRowIdx: null,
    selectedRowPks: new Map(), // String(pk) -> pkVal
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
    selectedPreviewPaths: null,
    // ds:// Share & Link modal state
    exposeEditingName: null,
    exposeReadOnly: false,
    /** @type {string[]} */
    exposeAvailableTables: [],
    /** @type {Set<string>} */
    exposeSelectedTables: new Set(),
    /** @type {any} */
    dsDiscoveredPeer: null,
    // Datasheet, Derived, Edit & Schema state
    sqlEditingId: null,
    sqlDiscoveredTables: [],
    sqlSelectedTables: new Set(),
    restEditingId: null,
    dsEditingId: null,
    progEditingId: null,
    fileEditingId: null,
    fileUploadPayload: null,
    txtEditorOriginal: "",
    txtEditorMeta: null,
    textCellContext: null,
    deriveEditingId: null,
    deriveMode: "SQL",
    viewParamValues: {},
    viewParamsPromptContext: null,
    dsWsTab: "workspaces",
    datasheetTypes: [],
    typesEditingName: null,
    // Active per-view grid state preservation + Schema tabs + Lookup picker state
    viewStates: {}, // Record<fullViewKey, { sortSpecs, colFilters, globalFilter, showFilterRow, currentPageIndex, currentCursor, scrollTop, scrollLeft, activeCell, selectedRowIdx, selectedRowPks }>
    schemaModalTab: "structure",
    lookupOptionsCache: {}, // Record<cacheKey, LookupOption[]>
    activeLookupDropdown: null, // { el, inputEl, tr, cleanup }
    // IAM Auth & Live Streaming
    authToken: readStorage("datasheet.authToken", ""),
    iamStatus: null,
    liveStreamEnabled: readStorage("datasheet.liveStream", "true") !== "false",
    /** @type {WebSocket|null} */
    wsConn: null,
    /** @type {EventSource|null} */
    sseConn: null,
    streamTransport: "connecting",
    /** @type {number|null} */
    streamRefreshTimer: null,
    streamEventCount: 0,
    unloading: false,
    navHistory: [], // Array of { uri: string, datasheetId: string }
    navHistoryIndex: -1,
    isApplyingHistoryNav: false
};

const els = {
    appShell: document.getElementById("app-shell"),
    sidebar: document.getElementById("sidebar"),
    sidebarResizer: document.getElementById("sidebar-resizer"),
    sidebarToggleBtn: document.getElementById("sidebar-toggle-btn"),
    locBackBtn: document.getElementById("loc-back-btn"),
    locForwardBtn: document.getElementById("loc-forward-btn"),
    locHomeBtn: document.getElementById("loc-home-btn"),
    dsLocationForm: document.getElementById("ds-location-form"),
    dsLocationInput: document.getElementById("ds-location-input"),
    dsLocationDatalist: document.getElementById("ds-location-datalist"),
    dsLocationCopyBtn: document.getElementById("ds-location-copy-btn"),
    dsLocationGoBtn: document.getElementById("ds-location-go-btn"),
    cellBadge: document.getElementById("cell-badge"),
    authStatusBtn: document.getElementById("auth-status-btn"),
    datasheetSelect: document.getElementById("datasheet-select"),
    newDatasheetBtn: document.getElementById("new-datasheet-btn"),
    manageDatasheetBtn: document.getElementById("manage-datasheet-btn"),
    sqlNav: document.getElementById("sql-nav"),
    restNav: document.getElementById("rest-nav"),
    dsNav: document.getElementById("ds-nav"),
    progNav: document.getElementById("prog-nav"),
    fileNav: document.getElementById("file-nav"),
    derivedNav: document.getElementById("derived-nav"),
    formsNav: document.getElementById("forms-nav"),
    addFormBtn: document.getElementById("add-form-btn"),
    editFormBtn: document.getElementById("edit-form-btn"),
    formRuntimeView: document.getElementById("form-runtime-view"),
    exposedResourcesNav: document.getElementById("exposed-resources-nav"),
    endpointsNav: document.getElementById("endpoints-nav"),
    gitNav: document.getElementById("git-nav"),
    logicRuntimeBtn: document.getElementById("logic-runtime-btn"),
    typesBtn: document.getElementById("types-btn"),
    hooksList: document.getElementById("hooks-list"),
    systemNav: document.getElementById("system-nav"),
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
    arrangeSortColsBtn: document.getElementById("arrange-sort-cols-btn"),
    createFormFromGridBtn: document.getElementById("create-form-from-grid-btn"),
    rowSelectionControls: document.getElementById("row-selection-controls"),
    selectAllRowsBtn: document.getElementById("select-all-rows-btn"),
    clearSelectedRowsBtn: document.getElementById("clear-selected-rows-btn"),
    deleteSelectedBtn: document.getElementById("delete-selected-btn"),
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
    shareActiveDsBtn: document.getElementById("share-active-ds-btn"),
    editRestBtn: document.getElementById("edit-rest-btn"),
    refreshDsBtn: document.getElementById("refresh-ds-btn"),
    editDsBtn: document.getElementById("edit-ds-btn"),
    editProgBtn: document.getElementById("edit-prog-btn"),
    txtViewModeToggle: document.getElementById("txt-view-mode-toggle"),
    txtModeRowsBtn: document.getElementById("txt-mode-rows-btn"),
    txtModeTextBtn: document.getElementById("txt-mode-text-btn"),
    editFileBtn: document.getElementById("edit-file-btn"),
    refreshDerivedBtn: document.getElementById("refresh-derived-btn"),
    editDerivedBtn: document.getElementById("edit-derived-btn"),
    editGitBtn: document.getElementById("edit-git-btn"),
    openExposedBtn: document.getElementById("open-exposed-btn"),
    editExposedBtn: document.getElementById("edit-exposed-btn"),
    toggleExposedBtn: document.getElementById("toggle-exposed-btn"),
    deleteExposedBtn: document.getElementById("delete-exposed-btn"),
    exposedResourceView: document.getElementById("exposed-resource-view"),
    exposedDetailDot: document.getElementById("exposed-detail-dot"),
    exposedDetailName: document.getElementById("exposed-detail-name"),
    exposedDetailDesc: document.getElementById("exposed-detail-desc"),
    exposedDetailBadges: document.getElementById("exposed-detail-badges"),
    exposedDetailUri: document.getElementById("exposed-detail-uri"),
    exposedDetailCopyBtn: document.getElementById("exposed-detail-copy-btn"),
    exposedDetailSource: document.getElementById("exposed-detail-source"),
    exposedDetailMode: document.getElementById("exposed-detail-mode"),
    exposedDetailQuery: document.getElementById("exposed-detail-query"),
    exposedDetailStatus: document.getElementById("exposed-detail-status"),
    exposedDetailTablesLabel: document.getElementById("exposed-detail-tables-label"),
    exposedDetailTables: document.getElementById("exposed-detail-tables"),
    txtEditorView: document.getElementById("txt-editor-view"),
    txtEditorPath: document.getElementById("txt-editor-path"),
    txtEditorStats: document.getElementById("txt-editor-stats"),
    txtEditorCursor: document.getElementById("txt-editor-cursor"),
    txtUndoBtn: document.getElementById("txt-undo-btn"),
    txtRedoBtn: document.getElementById("txt-redo-btn"),
    txtFindBtn: document.getElementById("txt-find-btn"),
    txtReplaceBtn: document.getElementById("txt-replace-btn"),
    txtGotoBtn: document.getElementById("txt-goto-btn"),
    txtWrapBtn: document.getElementById("txt-wrap-btn"),
    txtLinenumsBtn: document.getElementById("txt-linenums-btn"),
    txtToolsBtn: document.getElementById("txt-tools-btn"),
    txtToolsMenu: document.getElementById("txt-tools-menu"),
    txtFindBar: document.getElementById("txt-find-bar"),
    txtFindInput: document.getElementById("txt-find-input"),
    txtFindCase: document.getElementById("txt-find-case"),
    txtFindWord: document.getElementById("txt-find-word"),
    txtFindRegex: document.getElementById("txt-find-regex"),
    txtFindCount: document.getElementById("txt-find-count"),
    txtFindPrevBtn: document.getElementById("txt-find-prev-btn"),
    txtFindNextBtn: document.getElementById("txt-find-next-btn"),
    txtFindToggleReplaceBtn: document.getElementById("txt-find-toggle-replace-btn"),
    txtFindCloseBtn: document.getElementById("txt-find-close-btn"),
    txtReplaceRow: document.getElementById("txt-replace-row"),
    txtReplaceInput: document.getElementById("txt-replace-input"),
    txtReplaceInSel: document.getElementById("txt-replace-in-sel"),
    txtReplaceOneBtn: document.getElementById("txt-replace-one-btn"),
    txtReplaceAllBtn: document.getElementById("txt-replace-all-btn"),
    txtReplaceStatus: document.getElementById("txt-replace-status"),
    txtGotoBar: document.getElementById("txt-goto-bar"),
    txtGotoInput: document.getElementById("txt-goto-input"),
    txtGotoSubmitBtn: document.getElementById("txt-goto-submit-btn"),
    txtGotoCloseBtn: document.getElementById("txt-goto-close-btn"),
    txtGotoHint: document.getElementById("txt-goto-hint"),
    txtEditorGutter: document.getElementById("txt-editor-gutter"),
    txtEditorStage: document.getElementById("txt-editor-stage"),
    txtEditorHighlights: document.getElementById("txt-editor-highlights"),
    txtEditorTextarea: document.getElementById("txt-editor-textarea"),
    manageSchemaBtn: document.getElementById("manage-schema-btn"),
    sqlSessionBtn: document.getElementById("sql-session-btn"),
    workspaceEl: document.querySelector(".workspace"),
    addColumnBtn: document.getElementById("add-column-btn"),
    addRowBtn: document.getElementById("add-row-btn"),
    refreshBtn: document.getElementById("refresh-btn"),
    discardBtn: document.getElementById("discard-btn"),
    commitBtn: document.getElementById("commit-btn"),
    openapiBtn: document.getElementById("openapi-btn"),
    newEndpointBtn: document.getElementById("new-endpoint-btn"),
    connectSqlBtn: document.getElementById("connect-sql-btn"),
    linkRestBtn: document.getElementById("link-rest-btn"),
    linkDsBtn: document.getElementById("link-ds-btn"),
    linkProgBtn: document.getElementById("link-prog-btn"),
    linkFileBtn: document.getElementById("link-file-btn"),
    deriveDsBtn: document.getElementById("derive-ds-btn"),
    exposeResourceBtn: document.getElementById("expose-resource-btn"),
    codeModal: document.getElementById("code-modal"),
    modalFilePath: document.getElementById("modal-file-path"),
    modalCodeEditor: document.getElementById("modal-code-editor"),
    modalFooter: document.getElementById("modal-footer"),
    modalCommitMsg: document.getElementById("modal-commit-msg"),
    modalClose: document.getElementById("modal-close"),
    modalCommitBtn: document.getElementById("modal-commit-btn"),
    // SQL Connect / Edit Modal
    sqlModal: document.getElementById("sql-modal"),
    sqlModalTitle: document.getElementById("sql-modal-title"),
    sqlPresetRow: document.getElementById("sql-preset-row"),
    sqlModalClose: document.getElementById("sql-modal-close"),
    sqlPresetSqlite: document.getElementById("sql-preset-sqlite"),
    sqlPresetPg: document.getElementById("sql-preset-pg"),
    sqlPresetMysql: document.getElementById("sql-preset-mysql"),
    sqlPresetMariadb: document.getElementById("sql-preset-mariadb"),
    sqlPresetOracle: document.getElementById("sql-preset-oracle"),
    sqlPresetSybase: document.getElementById("sql-preset-sybase"),
    sqlPresetSqlserver: document.getElementById("sql-preset-sqlserver"),
    sqlId: document.getElementById("sql-id"),
    sqlRenameWrap: document.getElementById("sql-rename-wrap"),
    sqlRenameInput: document.getElementById("sql-rename-input"),
    sqlRenameBtn: document.getElementById("sql-rename-btn"),
    sqlDriver: document.getElementById("sql-driver"),
    sqlJdbcUrl: document.getElementById("sql-jdbc-url"),
    sqlUser: document.getElementById("sql-user"),
    sqlPass: document.getElementById("sql-pass"),
    sqlReadonly: document.getElementById("sql-readonly"),
    sqlAutoIncludeTables: document.getElementById("sql-auto-include-tables"),
    sqlTablesWrap: document.getElementById("sql-tables-wrap"),
    sqlDiscoverTablesBtn: document.getElementById("sql-discover-tables-btn"),
    sqlIncludeAllBtn: document.getElementById("sql-include-all-btn"),
    sqlTablesList: document.getElementById("sql-tables-list"),
    sqlTestResult: document.getElementById("sql-test-result"),
    sqlDeleteBtn: document.getElementById("sql-delete-btn"),
    sqlTestBtn: document.getElementById("sql-test-btn"),
    sqlConnectSubmit: document.getElementById("sql-connect-submit"),
    // Create Table Modal
    tableModal: document.getElementById("table-modal"),
    tableModalTitle: document.getElementById("table-modal-title"),
    tableModalClose: document.getElementById("table-modal-close"),
    tableNameInput: document.getElementById("table-name-input"),
    tableAddColBtn: document.getElementById("table-add-col-btn"),
    tableColumnsList: document.getElementById("table-columns-list"),
    tableAddFkBtn: document.getElementById("table-add-fk-btn"),
    tableFksList: document.getElementById("table-fks-list"),
    tableCreateError: document.getElementById("table-create-error"),
    tableCreateSubmit: document.getElementById("table-create-submit"),
    // Add Column Modal
    addColModal: document.getElementById("add-column-modal"),
    addColModalTitle: document.getElementById("add-col-modal-title"),
    addColModalClose: document.getElementById("add-col-modal-close"),
    addColName: document.getElementById("add-col-name"),
    addColTypeWrap: document.getElementById("add-col-type-wrap"),
    addColType: document.getElementById("add-col-type"),
    addColNullableWrap: document.getElementById("add-col-nullable-wrap"),
    addColNullable: document.getElementById("add-col-nullable"),
    addColDefaultLabel: document.getElementById("add-col-default-label"),
    addColDefault: document.getElementById("add-col-default"),
    addColFkWrap: document.getElementById("add-col-fk-wrap"),
    addColFkTable: document.getElementById("add-col-fk-table"),
    addColFkColumn: document.getElementById("add-col-fk-column"),
    addColFkColsList: document.getElementById("add-col-fk-cols-list"),
    addColFkOnDelete: document.getElementById("add-col-fk-on-delete"),
    addColFkName: document.getElementById("add-col-fk-name"),
    addColFkOnUpdate: document.getElementById("add-col-fk-on-update"),
    addColDdlWrap: document.getElementById("add-col-ddl-wrap"),
    addColDdlPreview: document.getElementById("add-col-ddl-preview"),
    addColError: document.getElementById("add-col-error"),
    addColFooterHint: document.getElementById("add-col-footer-hint"),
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
    restLinkSubmit: document.getElementById("rest-link-submit"),
    // Share / Edit ds:// Resource Modal
    exposeModal: document.getElementById("expose-resource-modal"),
    exposeModalTitle: document.getElementById("expose-modal-title"),
    exposeModalClose: document.getElementById("expose-modal-close"),
    exposeDatasourceSelect: document.getElementById("expose-datasource-select"),
    exposeResourceName: document.getElementById("expose-resource-name"),
    exposeUriPreview: document.getElementById("expose-uri-preview"),
    exposeCopyUriBtn: document.getElementById("expose-copy-uri-btn"),
    exposeScopedHint: document.getElementById("expose-scoped-hint"),
    exposeTablesPicker: document.getElementById("expose-tables-picker"),
    exposeModeRw: document.getElementById("expose-mode-rw"),
    exposeModeRo: document.getElementById("expose-mode-ro"),
    exposeAllowQueryWrap: document.getElementById("expose-allow-query-wrap"),
    exposeAllowQuery: document.getElementById("expose-allow-query"),
    exposeEnabled: document.getElementById("expose-enabled"),
    exposeDescription: document.getElementById("expose-description"),
    exposeError: document.getElementById("expose-error"),
    exposeDeleteBtn: document.getElementById("expose-delete-btn"),
    exposeFooterHint: document.getElementById("expose-footer-hint"),
    exposeSubmit: document.getElementById("expose-submit"),
    // Link External ds:// Resource Modal
    dsModal: document.getElementById("link-ds-modal"),
    dsModalClose: document.getElementById("ds-modal-close"),
    dsPeerPills: document.getElementById("ds-peer-pills"),
    dsDiscoverInput: document.getElementById("ds-discover-input"),
    dsDiscoverBtn: document.getElementById("ds-discover-btn"),
    dsDiscoveredList: document.getElementById("ds-discovered-list"),
    dsResourceUri: document.getElementById("ds-resource-uri"),
    dsPeerUrlLabel: document.getElementById("ds-peer-url-label"),
    dsPeerBaseUrl: document.getElementById("ds-peer-base-url"),
    dsLocalId: document.getElementById("ds-local-id"),
    dsDescription: document.getElementById("ds-description"),
    dsReadonly: document.getElementById("ds-readonly"),
    dsPreviewBox: document.getElementById("ds-preview-box"),
    dsError: document.getElementById("ds-error"),
    dsPreviewBtn: document.getElementById("ds-preview-btn"),
    dsLinkSubmit: document.getElementById("ds-link-submit"),
    // Datasheet Workspaces Modal
    datasheetModal: document.getElementById("datasheet-modal"),
    dsWsModalClose: document.getElementById("ds-ws-modal-close"),
    dsWsTabBtnWorkspaces: document.getElementById("ds-ws-tab-btn-workspaces"),
    dsWsTabBtnCreate: document.getElementById("ds-ws-tab-btn-create"),
    dsWsTabBtnImport: document.getElementById("ds-ws-tab-btn-import"),
    dsWsTabWorkspaces: document.getElementById("ds-ws-tab-workspaces"),
    dsWsTabCreate: document.getElementById("ds-ws-tab-create"),
    dsWsTabImport: document.getElementById("ds-ws-tab-import"),
    dsWsSaveSnapshotBtn: document.getElementById("ds-ws-save-snapshot-btn"),
    dsWsEditName: document.getElementById("ds-ws-edit-name"),
    dsWsEditDesc: document.getElementById("ds-ws-edit-desc"),
    dsWsSaveMetaBtn: document.getElementById("ds-ws-save-meta-btn"),
    dsWsList: document.getElementById("ds-ws-list"),
    dsWsRenamesList: document.getElementById("ds-ws-renames-list"),
    dsWsCreateId: document.getElementById("ds-ws-create-id"),
    dsWsCreateName: document.getElementById("ds-ws-create-name"),
    dsWsCreateDesc: document.getElementById("ds-ws-create-desc"),
    dsWsCreateDir: document.getElementById("ds-ws-create-dir"),
    dsWsCloneActive: document.getElementById("ds-ws-clone-active"),
    dsWsCreateSubmit: document.getElementById("ds-ws-create-submit"),
    dsWsExportBtn: document.getElementById("ds-ws-export-btn"),
    dsWsImportJson: document.getElementById("ds-ws-import-json"),
    dsWsImportOverwrite: document.getElementById("ds-ws-import-overwrite"),
    dsWsImportSubmit: document.getElementById("ds-ws-import-submit"),
    dsWsError: document.getElementById("ds-ws-error"),
    // Derived Datasource Modal
    deriveModal: document.getElementById("derive-modal"),
    deriveModalTitle: document.getElementById("derive-modal-title"),
    deriveModalClose: document.getElementById("derive-modal-close"),
    deriveModeBtnSql: document.getElementById("derive-mode-btn-sql"),
    deriveModeBtnGraph: document.getElementById("derive-mode-btn-graph"),
    deriveModeBtnQbe: document.getElementById("derive-mode-btn-qbe"),
    derivePaneSql: document.getElementById("derive-pane-sql"),
    derivePaneGraph: document.getElementById("derive-pane-graph"),
    derivePaneQbe: document.getElementById("derive-pane-qbe"),
    deriveModeWarning: document.getElementById("derive-mode-warning"),
    deriveGraphPalette: document.getElementById("derive-graph-palette"),
    deriveGraphCanvasWrap: document.getElementById("derive-graph-canvas-wrap"),
    deriveGraphCanvas: document.getElementById("derive-graph-canvas"),
    deriveGraphWires: document.getElementById("derive-graph-wires"),
    deriveGraphNodes: document.getElementById("derive-graph-nodes"),
    deriveGraphInspector: document.getElementById("derive-graph-inspector"),
    deriveGraphTutorialD: document.getElementById("derive-graph-tutoriald"),
    deriveGraphAutoLayoutBtn: document.getElementById("derive-graph-autolayout-btn"),
    deriveGraphNodePreview: document.getElementById("derive-graph-node-preview"),
    deriveQbeRoot: document.getElementById("derive-qbe-root"),
    deriveId: document.getElementById("derive-id"),
    deriveRenameWrap: document.getElementById("derive-rename-wrap"),
    deriveRenameInput: document.getElementById("derive-rename-input"),
    deriveRenameBtn: document.getElementById("derive-rename-btn"),
    deriveKind: document.getElementById("derive-kind"),
    deriveSingleSourceWrap: document.getElementById("derive-single-source-wrap"),
    deriveSourceDs: document.getElementById("derive-source-ds"),
    deriveInputsWrap: document.getElementById("derive-inputs-wrap"),
    deriveAddInputBtn: document.getElementById("derive-add-input-btn"),
    deriveInputsList: document.getElementById("derive-inputs-list"),
    deriveSql: document.getElementById("derive-sql"),
    deriveParamsWrap: document.getElementById("derive-params-wrap"),
    deriveParamsList: document.getElementById("derive-params-list"),
    deriveAddParamBtn: document.getElementById("derive-add-param-btn"),
    deriveDetectParamsBtn: document.getElementById("derive-detect-params-btn"),
    derivePk: document.getElementById("derive-pk"),
    deriveDescription: document.getElementById("derive-description"),
    deriveMaterialized: document.getElementById("derive-materialized"),
    deriveEditableWrap: document.getElementById("derive-editable-wrap"),
    deriveEditable: document.getElementById("derive-editable"),
    deriveReadonly: document.getElementById("derive-readonly"),
    derivePreviewBox: document.getElementById("derive-preview-box"),
    deriveError: document.getElementById("derive-error"),
    deriveDeleteBtn: document.getElementById("derive-delete-btn"),
    derivePreviewBtn: document.getElementById("derive-preview-btn"),
    deriveSubmit: document.getElementById("derive-submit"),
    // Schema Management Modal (3 tabs)
    schemaModal: document.getElementById("schema-modal"),
    schemaModalTitle: document.getElementById("schema-modal-title"),
    schemaModalClose: document.getElementById("schema-modal-close"),
    schemaTabBtnStructure: document.getElementById("schema-tab-btn-structure"),
    schemaTabBtnLookups: document.getElementById("schema-tab-btn-lookups"),
    schemaTabBtnMigrations: document.getElementById("schema-tab-btn-migrations"),
    schemaTabStructure: document.getElementById("schema-tab-structure"),
    schemaTabLookups: document.getElementById("schema-tab-lookups"),
    schemaTabMigrations: document.getElementById("schema-tab-migrations"),
    schemaRenameTableInput: document.getElementById("schema-rename-table-input"),
    schemaRenameTableSubmit: document.getElementById("schema-rename-table-submit"),
    schemaColumnsList: document.getElementById("schema-columns-list"),
    schemaFksList: document.getElementById("schema-fks-list"),
    schemaFkBuilder: document.getElementById("schema-fk-builder"),
    schemaLookupsList: document.getElementById("schema-lookups-list"),
    schemaLkpColumn: document.getElementById("schema-lkp-column"),
    schemaLkpType: document.getElementById("schema-lkp-type"),
    schemaLkpAllowCustom: document.getElementById("schema-lkp-allow-custom"),
    schemaLkpStaticWrap: document.getElementById("schema-lkp-static-wrap"),
    schemaLkpStaticText: document.getElementById("schema-lkp-static-text"),
    schemaLkpTableWrap: document.getElementById("schema-lkp-table-wrap"),
    schemaLkpTargetDs: document.getElementById("schema-lkp-target-ds"),
    schemaLkpTargetTable: document.getElementById("schema-lkp-target-table"),
    schemaLkpValueCol: document.getElementById("schema-lkp-value-col"),
    schemaLkpDisplayCols: document.getElementById("schema-lkp-display-cols"),
    schemaLkpCodeWrap: document.getElementById("schema-lkp-code-wrap"),
    schemaLkpPlugin: document.getElementById("schema-lkp-plugin"),
    schemaLkpPluginsList: document.getElementById("schema-lkp-plugins-list"),
    schemaLkpRuntime: document.getElementById("schema-lkp-runtime"),
    schemaLkpGitRepo: document.getElementById("schema-lkp-git-repo"),
    schemaLkpGitRef: document.getElementById("schema-lkp-git-ref"),
    schemaLkpPreviewBtn: document.getElementById("schema-lkp-preview-btn"),
    schemaLkpSaveBtn: document.getElementById("schema-lkp-save-btn"),
    schemaLkpPreviewBox: document.getElementById("schema-lkp-preview-box"),
    schemaMigAuditBox: document.getElementById("schema-mig-audit-box"),
    schemaMigRefreshBtn: document.getElementById("schema-mig-refresh-btn"),
    schemaMigPruneBtn: document.getElementById("schema-mig-prune-btn"),
    schemaMigAuditSummary: document.getElementById("schema-mig-audit-summary"),
    schemaMigAuditIssues: document.getElementById("schema-mig-audit-issues"),
    schemaMigHistoryList: document.getElementById("schema-mig-history-list"),
    schemaMigExportDialect: document.getElementById("schema-mig-export-dialect"),
    schemaMigExportBtn: document.getElementById("schema-mig-export-btn"),
    schemaMigDeployTarget: document.getElementById("schema-mig-deploy-target"),
    schemaMigDeployPrune: document.getElementById("schema-mig-deploy-prune"),
    schemaMigDeployBtn: document.getElementById("schema-mig-deploy-btn"),
    schemaMigXmlPreview: document.getElementById("schema-mig-xml-preview"),
    schemaError: document.getElementById("schema-error"),
    schemaStatusOk: document.getElementById("schema-status-ok"),
    schemaDropTableBtn: document.getElementById("schema-drop-table-btn"),
    // Edit REST Modal
    editRestModal: document.getElementById("edit-rest-modal"),
    editRestTitle: document.getElementById("edit-rest-title"),
    editRestClose: document.getElementById("edit-rest-close"),
    editRestRenameWrap: document.getElementById("edit-rest-rename-wrap"),
    editRestRenameInput: document.getElementById("edit-rest-rename-input"),
    editRestRenameBtn: document.getElementById("edit-rest-rename-btn"),
    editRestBaseUrl: document.getElementById("edit-rest-base-url"),
    editRestAuthType: document.getElementById("edit-rest-auth-type"),
    editRestAuthToken: document.getElementById("edit-rest-auth-token"),
    editRestAuthHeader: document.getElementById("edit-rest-auth-header"),
    editRestReadonly: document.getElementById("edit-rest-readonly"),
    editRestResourcesJson: document.getElementById("edit-rest-resources-json"),
    editRestError: document.getElementById("edit-rest-error"),
    editRestDeleteBtn: document.getElementById("edit-rest-delete-btn"),
    editRestSubmit: document.getElementById("edit-rest-submit"),
    // Edit Linked ds:// Modal
    editDsModal: document.getElementById("edit-ds-modal"),
    editDsTitle: document.getElementById("edit-ds-title"),
    editDsClose: document.getElementById("edit-ds-close"),
    editDsRenameWrap: document.getElementById("edit-ds-rename-wrap"),
    editDsRenameInput: document.getElementById("edit-ds-rename-input"),
    editDsRenameBtn: document.getElementById("edit-ds-rename-btn"),
    editDsUri: document.getElementById("edit-ds-uri"),
    editDsPeerUrl: document.getElementById("edit-ds-peer-url"),
    editDsDescription: document.getElementById("edit-ds-description"),
    editDsReadonly: document.getElementById("edit-ds-readonly"),
    editDsRefresh: document.getElementById("edit-ds-refresh"),
    editDsError: document.getElementById("edit-ds-error"),
    editDsDeleteBtn: document.getElementById("edit-ds-delete-btn"),
    editDsSubmit: document.getElementById("edit-ds-submit"),
    // Mount / Edit Programmatic Datasource Panel
    progModal: document.getElementById("prog-modal"),
    progModalTitle: document.getElementById("prog-modal-title"),
    progModalClose: document.getElementById("prog-modal-close"),
    progRenameWrap: document.getElementById("prog-rename-wrap"),
    progRenameInput: document.getElementById("prog-rename-input"),
    progRenameBtn: document.getElementById("prog-rename-btn"),
    progId: document.getElementById("prog-id"),
    progPlugin: document.getElementById("prog-plugin"),
    progPluginDatalist: document.getElementById("prog-plugin-datalist"),
    progRuntime: document.getElementById("prog-runtime"),
    progDescription: document.getElementById("prog-description"),
    progGitRepo: document.getElementById("prog-git-repo"),
    progGitCommit: document.getElementById("prog-git-commit"),
    progReadonly: document.getElementById("prog-readonly"),
    progConfigJson: document.getElementById("prog-config-json"),
    progError: document.getElementById("prog-error"),
    progDeleteBtn: document.getElementById("prog-delete-btn"),
    progSubmit: document.getElementById("prog-submit"),
    // Mount / Edit CSV & Excel File Datasource Panel
    fileModal: document.getElementById("file-modal"),
    fileModalTitle: document.getElementById("file-modal-title"),
    fileModalClose: document.getElementById("file-modal-close"),
    fileRenameWrap: document.getElementById("file-rename-wrap"),
    fileRenameInput: document.getElementById("file-rename-input"),
    fileRenameBtn: document.getElementById("file-rename-btn"),
    fileId: document.getElementById("file-id"),
    fileFormat: document.getElementById("file-format"),
    filePath: document.getElementById("file-path"),
    fileChoosePathBtn: document.getElementById("file-choose-path-btn"),
    fileUploadInput: document.getElementById("file-upload-input"),
    fileExcelSheetsWrap: document.getElementById("file-excel-sheets-wrap"),
    fileSheetsDetectedHint: document.getElementById("file-sheets-detected-hint"),
    fileSheetModeRow: document.getElementById("file-sheet-mode-row"),
    fileSheetMode: document.getElementById("file-sheet-mode"),
    fileSheetSingleWrap: document.getElementById("file-sheet-single-wrap"),
    fileSheetSelect: document.getElementById("file-sheet-select"),
    fileSheetOffsetsWrap: document.getElementById("file-sheet-offsets-wrap"),
    fileSheetOffsetsList: document.getElementById("file-sheet-offsets-list"),
    fileExcelStartWrap: document.getElementById("file-excel-start-wrap"),
    fileStartRow: document.getElementById("file-start-row"),
    fileStartCol: document.getElementById("file-start-col"),
    fileTxtModeWrap: document.getElementById("file-txt-mode-wrap"),
    fileTxtMode: document.getElementById("file-txt-mode"),
    fileCsvOptionsWrap: document.getElementById("file-csv-options-wrap"),
    fileHasHeaderWrap: document.getElementById("file-has-header-wrap"),
    fileBrowserModal: document.getElementById("file-browser-modal"),
    fileBrowserClose: document.getElementById("file-browser-close"),
    fileBrowserDirInput: document.getElementById("file-browser-dir-input"),
    fileBrowserGoBtn: document.getElementById("file-browser-go-btn"),
    fileBrowserUpBtn: document.getElementById("file-browser-up-btn"),
    fileBrowserBaseBtn: document.getElementById("file-browser-base-btn"),
    fileBrowserHomeBtn: document.getElementById("file-browser-home-btn"),
    fileBrowserList: document.getElementById("file-browser-list"),
    fileBrowserError: document.getElementById("file-browser-error"),
    fileBrowserSelectedHint: document.getElementById("file-browser-selected-hint"),
    fileBrowserSelectBtn: document.getElementById("file-browser-select-btn"),
    fileCreateWrap: document.getElementById("file-create-wrap"),
    fileCreateMissing: document.getElementById("file-create-missing"),
    fileCreateFields: document.getElementById("file-create-fields"),
    fileInitColumns: document.getElementById("file-init-columns"),
    fileInitSheet: document.getElementById("file-init-sheet"),
    filePkCol: document.getElementById("file-pk-col"),
    fileTableName: document.getElementById("file-table-name"),
    fileDelimiter: document.getElementById("file-delimiter"),
    fileCharset: document.getElementById("file-charset"),
    fileDescription: document.getElementById("file-description"),
    fileReadonly: document.getElementById("file-readonly"),
    fileHasHeader: document.getElementById("file-has-header"),
    fileError: document.getElementById("file-error"),
    fileDeleteBtn: document.getElementById("file-delete-btn"),
    fileSubmit: document.getElementById("file-submit"),
    // Edit Git Repo Panel
    editGitModal: document.getElementById("edit-git-modal"),
    editGitTitle: document.getElementById("edit-git-title"),
    editGitClose: document.getElementById("edit-git-close"),
    editGitId: document.getElementById("edit-git-id"),
    editGitRenameInput: document.getElementById("edit-git-rename-input"),
    editGitRenameBtn: document.getElementById("edit-git-rename-btn"),
    editGitError: document.getElementById("edit-git-error"),
    // Try Drawer
    tryDrawer: document.getElementById("try-drawer"),
    tryMethodBadge: document.getElementById("try-method-badge"),
    tryUrlInput: document.getElementById("try-url-input"),
    tryRequestBody: document.getElementById("try-request-body"),
    tryResponseBody: document.getElementById("try-response-body"),
    tryStatusBadge: document.getElementById("try-status-badge"),
    trySendBtn: document.getElementById("try-send-btn"),
    tryCloseBtn: document.getElementById("try-close-btn"),
    // Server Connection Error Modal
    connectionModal: document.getElementById("connection-modal"),
    connModalTitle: document.getElementById("conn-modal-title"),
    connModalSubtitle: document.getElementById("conn-modal-subtitle"),
    connErrorSummary: document.getElementById("conn-error-summary"),
    connPendingWarning: document.getElementById("conn-pending-warning"),
    connDetailOrigin: document.getElementById("conn-detail-origin"),
    connDetailRequest: document.getElementById("conn-detail-request"),
    connDetailReason: document.getElementById("conn-detail-reason"),
    connDetailTime: document.getElementById("conn-detail-time"),
    connRetryStatus: document.getElementById("conn-retry-status"),
    connAutoRetry: document.getElementById("conn-auto-retry"),
    connDismissBtn: document.getElementById("conn-dismiss-btn"),
    connReloadBtn: document.getElementById("conn-reload-btn"),
    connRetryBtn: document.getElementById("conn-retry-btn"),
    // Live Stream, IAM Auth & Polyglot Logic Modals
    streamStatusPill: document.getElementById("stream-status-pill"),
    authModal: document.getElementById("auth-modal"),
    authModalClose: document.getElementById("auth-modal-close"),
    authStatusSummary: document.getElementById("auth-status-summary"),
    authTokenInput: document.getElementById("auth-token-input"),
    authModalStatus: document.getElementById("auth-modal-status"),
    authSignoutBtn: document.getElementById("auth-signout-btn"),
    authSaveBtn: document.getElementById("auth-save-btn"),
    logicModal: document.getElementById("logic-modal"),
    logicModalClose: document.getElementById("logic-modal-close"),
    logicPluginsList: document.getElementById("logic-plugins-list"),
    logicWorkersList: document.getElementById("logic-workers-list"),
    workerRegRuntime: document.getElementById("worker-reg-runtime"),
    workerRegId: document.getElementById("worker-reg-id"),
    workerRegUrl: document.getElementById("worker-reg-url"),
    workerRegSubmit: document.getElementById("worker-reg-submit"),
    artifactGitRepo: document.getElementById("artifact-git-repo"),
    artifactGitRef: document.getElementById("artifact-git-ref"),
    artifactRuntime: document.getElementById("artifact-runtime"),
    artifactBuildSubmit: document.getElementById("artifact-build-submit"),
    logicModalStatus: document.getElementById("logic-modal-status"),
    logicRefreshBtn: document.getElementById("logic-refresh-btn"),
    typesModal: document.getElementById("types-modal"),
    typesModalClose: document.getElementById("types-modal-close"),
    typesRefreshBtn: document.getElementById("types-refresh-btn"),
    typesList: document.getElementById("types-list"),
    typeNameInput: document.getElementById("type-name-input"),
    typeBaseSelect: document.getElementById("type-base-select"),
    typeDescInput: document.getElementById("type-desc-input"),
    typePatternInput: document.getElementById("type-pattern-input"),
    typePluginInput: document.getElementById("type-plugin-input"),
    typeEnumInput: document.getElementById("type-enum-input"),
    typePlaceholderInput: document.getElementById("type-placeholder-input"),
    typeShareableInput: document.getElementById("type-shareable-input"),
    typeRegisterBtn: document.getElementById("type-register-btn"),
    typeTestSelect: document.getElementById("type-test-select"),
    typeTestValue: document.getElementById("type-test-value"),
    typeTestBtn: document.getElementById("type-test-btn"),
    typeTestResult: document.getElementById("type-test-result"),
    typePeerUrl: document.getElementById("type-peer-url"),
    typeDiscoverPeerBtn: document.getElementById("type-discover-peer-btn"),
    typePeerDiscovered: document.getElementById("type-peer-discovered"),
    typeLinkUri: document.getElementById("type-link-uri"),
    typeLinkLocalName: document.getElementById("type-link-local-name"),
    typeLinkBtn: document.getElementById("type-link-btn"),
    typesStatus: document.getElementById("types-status"),
    // Interactive SQL Session Panel
    sqlSessionPanel: document.getElementById("sql-session-panel"),
    sqlSessionTitle: document.getElementById("sql-session-title"),
    sqlSessionMeta: document.getElementById("sql-session-meta"),
    sqlSessionTxBadge: document.getElementById("sql-session-tx-badge"),
    sqlSessionRoBadge: document.getElementById("sql-session-ro-badge"),
    sqlSessionDbSelect: document.getElementById("sql-session-db-select"),
    sqlSessionCommitBtn: document.getElementById("sql-session-commit-btn"),
    sqlSessionRollbackBtn: document.getElementById("sql-session-rollback-btn"),
    sqlSessionReconnectBtn: document.getElementById("sql-session-reconnect-btn"),
    sqlSessionCloseBtn: document.getElementById("sql-session-close-btn"),
    sqlSessionTablesStrip: document.getElementById("sql-session-tables-strip"),
    sqlSessionEditor: document.getElementById("sql-session-editor"),
    sqlSessionRunBtn: document.getElementById("sql-session-run-btn"),
    sqlSessionRunSelBtn: document.getElementById("sql-session-run-sel-btn"),
    sqlSessionClearBtn: document.getElementById("sql-session-clear-btn"),
    sqlSessionMaxRows: document.getElementById("sql-session-max-rows"),
    sqlSessionHistorySelect: document.getElementById("sql-session-history-select"),
    sqlSessionStatus: document.getElementById("sql-session-status"),
    sqlSessionStmtTabs: document.getElementById("sql-session-stmt-tabs"),
    sqlSessionResultBar: document.getElementById("sql-session-result-bar"),
    sqlSessionResultFilter: document.getElementById("sql-session-result-filter"),
    sqlSessionResultStats: document.getElementById("sql-session-result-stats"),
    sqlSessionCopyCsvBtn: document.getElementById("sql-session-copy-csv-btn"),
    sqlSessionGridContainer: document.getElementById("sql-session-grid-container"),
    sqlSessionResultHead: document.getElementById("sql-session-result-head"),
    sqlSessionResultBody: document.getElementById("sql-session-result-body"),
    sqlSessionMessageBox: document.getElementById("sql-session-message-box"),
    // String cell popup text editor modal
    textCellModal: document.getElementById("text-cell-modal"),
    textCellModalCard: document.getElementById("text-cell-modal-card"),
    textCellResizeHandle: document.getElementById("text-cell-resize-handle"),
    textCellModalTitle: document.getElementById("text-cell-modal-title"),
    textCellStats: document.getElementById("text-cell-stats"),
    textCellCursor: document.getElementById("text-cell-cursor"),
    textCellClose: document.getElementById("text-cell-close"),
    textCellCancelBtn: document.getElementById("text-cell-cancel-btn"),
    textCellApplyBtn: document.getElementById("text-cell-apply-btn"),
    textCellFooterHint: document.getElementById("text-cell-footer-hint"),
    textCellUndoBtn: document.getElementById("text-cell-undo-btn"),
    textCellRedoBtn: document.getElementById("text-cell-redo-btn"),
    textCellFindBtn: document.getElementById("text-cell-find-btn"),
    textCellReplaceBtn: document.getElementById("text-cell-replace-btn"),
    textCellGotoBtn: document.getElementById("text-cell-goto-btn"),
    textCellWrapBtn: document.getElementById("text-cell-wrap-btn"),
    textCellLinenumsBtn: document.getElementById("text-cell-linenums-btn"),
    textCellToolsBtn: document.getElementById("text-cell-tools-btn"),
    textCellToolsMenu: document.getElementById("text-cell-tools-menu"),
    textCellFindBar: document.getElementById("text-cell-find-bar"),
    textCellFindInput: document.getElementById("text-cell-find-input"),
    textCellFindCase: document.getElementById("text-cell-find-case"),
    textCellFindWord: document.getElementById("text-cell-find-word"),
    textCellFindRegex: document.getElementById("text-cell-find-regex"),
    textCellFindCount: document.getElementById("text-cell-find-count"),
    textCellFindPrevBtn: document.getElementById("text-cell-find-prev-btn"),
    textCellFindNextBtn: document.getElementById("text-cell-find-next-btn"),
    textCellFindToggleReplaceBtn: document.getElementById("text-cell-find-toggle-replace-btn"),
    textCellFindCloseBtn: document.getElementById("text-cell-find-close-btn"),
    textCellReplaceRow: document.getElementById("text-cell-replace-row"),
    textCellReplaceInput: document.getElementById("text-cell-replace-input"),
    textCellReplaceInSel: document.getElementById("text-cell-replace-in-sel"),
    textCellReplaceOneBtn: document.getElementById("text-cell-replace-one-btn"),
    textCellReplaceAllBtn: document.getElementById("text-cell-replace-all-btn"),
    textCellReplaceStatus: document.getElementById("text-cell-replace-status"),
    textCellGotoBar: document.getElementById("text-cell-goto-bar"),
    textCellGotoInput: document.getElementById("text-cell-goto-input"),
    textCellGotoSubmitBtn: document.getElementById("text-cell-goto-submit-btn"),
    textCellGotoCloseBtn: document.getElementById("text-cell-goto-close-btn"),
    textCellGotoHint: document.getElementById("text-cell-goto-hint"),
    textCellGutter: document.getElementById("text-cell-gutter"),
    textCellStage: document.getElementById("text-cell-stage"),
    textCellHighlights: document.getElementById("text-cell-highlights"),
    textCellTextarea: document.getElementById("text-cell-textarea"),
    // Parameterized view prompt modal
    viewParamsModal: document.getElementById("view-params-modal"),
    viewParamsTitle: document.getElementById("view-params-title"),
    viewParamsDesc: document.getElementById("view-params-desc"),
    viewParamsFields: document.getElementById("view-params-fields"),
    viewParamsError: document.getElementById("view-params-error"),
    viewParamsClose: document.getElementById("view-params-close"),
    viewParamsCancel: document.getElementById("view-params-cancel"),
    viewParamsSubmit: document.getElementById("view-params-submit"),
    // Form Editor Panel
    formEditorPanel: document.getElementById("form-editor-panel"),
    formEditorTitle: document.getElementById("form-editor-title"),
    formEditorClose: document.getElementById("form-editor-close"),
    formEditorModeVisualBtn: document.getElementById("form-editor-mode-visual-btn"),
    formEditorModePreviewBtn: document.getElementById("form-editor-mode-preview-btn"),
    formEditorModeJsonBtn: document.getElementById("form-editor-mode-json-btn"),
    formEditorRenameWrap: document.getElementById("form-editor-rename-wrap"),
    formEditorRenameInput: document.getElementById("form-editor-rename-input"),
    formEditorRenameBtn: document.getElementById("form-editor-rename-btn"),
    formEditorVisualPane: document.getElementById("form-editor-visual-pane"),
    formEditorPreviewPane: document.getElementById("form-editor-preview-pane"),
    formEditorPreviewHost: document.getElementById("form-editor-preview-host"),
    formEditorPreviewRefreshBtn: document.getElementById("form-editor-preview-refresh-btn"),
    formEditorJsonPane: document.getElementById("form-editor-json-pane"),
    formEditorId: document.getElementById("form-editor-id"),
    formEditorTitleInput: document.getElementById("form-editor-title-input"),
    formEditorDesc: document.getElementById("form-editor-desc"),
    formEditorPopulateLayout: document.getElementById("form-editor-populate-layout"),
    formEditorUseActiveBtn: document.getElementById("form-editor-use-active-btn"),
    formEditorPopulateBtn: document.getElementById("form-editor-populate-btn"),
    formEditorDs: document.getElementById("form-editor-ds"),
    formEditorTable: document.getElementById("form-editor-table"),
    formEditorReadonly: document.getElementById("form-editor-readonly"),
    formEditorAllowFilter: document.getElementById("form-editor-allow-filter"),
    formEditorAllowSort: document.getElementById("form-editor-allow-sort"),
    formEditorGapPx: document.getElementById("form-editor-gap-px"),
    formEditorPaddingPx: document.getElementById("form-editor-padding-px"),
    formEditorMaxWidthPx: document.getElementById("form-editor-max-width-px"),
    formEditorRecordLabel: document.getElementById("form-editor-record-label"),
    formEditorUndoBtn: document.getElementById("form-editor-undo-btn"),
    formEditorRedoBtn: document.getElementById("form-editor-redo-btn"),
    formEditorSelBadge: document.getElementById("form-editor-sel-badge"),
    formEditorMergeBtn: document.getElementById("form-editor-merge-btn"),
    formEditorUnmergeBtn: document.getElementById("form-editor-unmerge-btn"),
    formEditorAddRowBtn: document.getElementById("form-editor-add-row-btn"),
    formEditorRemRowBtn: document.getElementById("form-editor-rem-row-btn"),
    formEditorAddColBtn: document.getElementById("form-editor-add-col-btn"),
    formEditorRemColBtn: document.getElementById("form-editor-rem-col-btn"),
    formEditorPalette: document.getElementById("form-editor-palette"),
    formEditorTrackBar: document.getElementById("form-editor-track-bar"),
    formEditorGridCanvas: document.getElementById("form-editor-grid-canvas"),
    formEditorCellInspector: document.getElementById("form-editor-cell-inspector"),
    formEditorJsonTextarea: document.getElementById("form-editor-json-textarea"),
    formEditorError: document.getElementById("form-editor-error"),
    formEditorDeleteBtn: document.getElementById("form-editor-delete-btn"),
    formEditorDuplicateBtn: document.getElementById("form-editor-duplicate-btn"),
    formEditorOpenDsBtn: document.getElementById("form-editor-open-ds-btn"),
    formEditorCancelBtn: document.getElementById("form-editor-cancel-btn"),
    formEditorSubmitBtn: document.getElementById("form-editor-submit-btn"),
    formEditorViewOptions: document.getElementById("form-editor-view-options"),
    formEditorViewSummary: document.getElementById("form-editor-view-summary"),
    formEditorViewParams: document.getElementById("form-editor-view-params"),
    formEditorWriteTargetsDetails: document.getElementById("form-editor-write-targets-details"),
    formEditorDetectTargetsBtn: document.getElementById("form-editor-detect-targets-btn"),
    formEditorAddTargetBtn: document.getElementById("form-editor-add-target-btn"),
    formEditorWriteTargetsList: document.getElementById("form-editor-write-targets-list"),
    formEditorCodebehindDetails: document.getElementById("form-editor-codebehind-details"),
    formEditorCbEnabled: document.getElementById("form-editor-cb-enabled"),
    formEditorCbRuntime: document.getElementById("form-editor-cb-runtime"),
    formEditorCbPlugin: document.getElementById("form-editor-cb-plugin"),
    formEditorCbPluginList: document.getElementById("form-editor-cb-plugin-list"),
    formEditorCbRefreshBtn: document.getElementById("form-editor-cb-refresh-btn"),
    formEditorCbInspectBtn: document.getElementById("form-editor-cb-inspect-btn"),
    formEditorCbGitRepo: document.getElementById("form-editor-cb-git-repo"),
    formEditorCbGitCommit: document.getElementById("form-editor-cb-git-commit"),
    formEditorCbSourcePath: document.getElementById("form-editor-cb-source-path"),
    formEditorCbEvents: document.getElementById("form-editor-cb-events"),
    formEditorCbFields: document.getElementById("form-editor-cb-fields"),
    formEditorCbConfig: document.getElementById("form-editor-cb-config"),
    formEditorCbScaffoldBtn: document.getElementById("form-editor-cb-scaffold-btn"),
    formEditorCbEditBtn: document.getElementById("form-editor-cb-edit-btn"),
    formEditorCbInfo: document.getElementById("form-editor-cb-info")
};

function getActiveBindableTarget() {
    if (!state.activeView) return null;
    const { kind, id, table } = state.activeView;
    if (kind === "sql" && id && table) return { datasourceId: id, tableName: table };
    if (kind === "rest" && id && table) return { datasourceId: `rest:${id}`, tableName: table };
    if (kind === "ds" && id && table) return { datasourceId: `ds:${id}`, tableName: table };
    if (kind === "prog" && id && table) return { datasourceId: `prog:${id}`, tableName: table };
    if (kind === "file" && id && table) return { datasourceId: `file:${id}`, tableName: table };
    if (kind === "derived" && (table || id)) return { datasourceId: "views", tableName: table || id };
    return null;
}

const formsController = new FormsController({
    els,
    apiJson,
    formatApiErrorMessage,
    getCellInfo: () => state.cellInfo,
    getActiveBindableTarget,
    openWorkspacePanel,
    closeWorkspacePanel,
    loadCellInfo,
    openFormView: (form, opts) => openFormView(form, opts),
    openFormWithFilter: async (form, filterText) => {
        await openFormView(form);
        if (filterText) {
            await formsController.applyExternalGlobalFilter(filterText);
        }
    },
    openFormDatasource: (formId) => openFormDatasourceTable(`form:${formId}`, "Cells"),
    navigateToUri: (uri) => navigateToDsUri(uri),
    showBanner: (type, msg) => showBanner(type, msg),
    matchesColumnFilter,
    compareGridValues,
    valueToFilterString,
    isSimpleServerFilterExpr,
    clearWorkspaceGridIfActiveForm: (formId) => {
        if (state.activeView?.kind === "form"
                && String(state.activeView.id || "").toLowerCase() === String(formId || "").toLowerCase()) {
            clearWorkspaceGrid();
        }
    },
    openTextCellModal: (opts) => openTextCellModal(opts),
    openViewParamsModal: (viewSummary, opts) => openViewParamsModal(viewSummary, opts),
    openGitFileEditorByPath: (repo, path, content) => openGitFileEditorByPath(repo, path, content),
    getTextPopupIconSvg: () => TEXT_POPUP_ICON_SVG
});

const txtEditor = new TxtEditorController({
    els,
    isActive: () => isTxtEditorActive(),
    isReadOnly: () => Boolean(state.txtEditorMeta?.readOnly ?? state.activeView?.meta?.readOnly),
    getFilename: () => {
        const fp = state.txtEditorMeta?.filePath || state.activeView?.meta?.filePath || "";
        const base = fp.split(/[\\/]/).pop();
        return base || `${state.activeView?.id || "notes"}.txt`;
    },
    onChanged: () => updateTxtEditorControls(),
    onSave: () => {
        if (isTxtEditorDirty() && isEditableView()) {
            void saveTxtEditorContent();
        }
    },
    onShowBanner: (type, msg) => showBanner(type, msg),
    readStorage,
    writeStorage
});

function isTextCellModalOpen() {
    return Boolean(els.textCellModal && !els.textCellModal.classList.contains("hidden"));
}

const textCellEditor = new TxtEditorController({
    els: {
        txtEditorCursor: els.textCellCursor,
        txtUndoBtn: els.textCellUndoBtn,
        txtRedoBtn: els.textCellRedoBtn,
        txtFindBtn: els.textCellFindBtn,
        txtReplaceBtn: els.textCellReplaceBtn,
        txtGotoBtn: els.textCellGotoBtn,
        txtWrapBtn: els.textCellWrapBtn,
        txtLinenumsBtn: els.textCellLinenumsBtn,
        txtToolsBtn: els.textCellToolsBtn,
        txtToolsMenu: els.textCellToolsMenu,
        txtFindBar: els.textCellFindBar,
        txtFindInput: els.textCellFindInput,
        txtFindCase: els.textCellFindCase,
        txtFindWord: els.textCellFindWord,
        txtFindRegex: els.textCellFindRegex,
        txtFindCount: els.textCellFindCount,
        txtFindPrevBtn: els.textCellFindPrevBtn,
        txtFindNextBtn: els.textCellFindNextBtn,
        txtFindToggleReplaceBtn: els.textCellFindToggleReplaceBtn,
        txtFindCloseBtn: els.textCellFindCloseBtn,
        txtReplaceRow: els.textCellReplaceRow,
        txtReplaceInput: els.textCellReplaceInput,
        txtReplaceInSel: els.textCellReplaceInSel,
        txtReplaceOneBtn: els.textCellReplaceOneBtn,
        txtReplaceAllBtn: els.textCellReplaceAllBtn,
        txtReplaceStatus: els.textCellReplaceStatus,
        txtGotoBar: els.textCellGotoBar,
        txtGotoInput: els.textCellGotoInput,
        txtGotoSubmitBtn: els.textCellGotoSubmitBtn,
        txtGotoCloseBtn: els.textCellGotoCloseBtn,
        txtGotoHint: els.textCellGotoHint,
        txtEditorGutter: els.textCellGutter,
        txtEditorStage: els.textCellStage,
        txtEditorHighlights: els.textCellHighlights,
        txtEditorTextarea: els.textCellTextarea
    },
    isActive: () => isTextCellModalOpen(),
    isReadOnly: () => Boolean(state.textCellContext?.readOnly),
    getFilename: () => `${state.textCellContext?.col?.name || "cell"}.txt`,
    onChanged: () => updateTextCellModalStats(),
    onSave: () => {
        if (!state.textCellContext?.readOnly) {
            applyTextCellModalEdit();
        }
    },
    onShowBanner: (type, msg) => showBanner(type, msg),
    readStorage,
    writeStorage,
    wrapStorageKey: "datasheet.textCellEditor.wordWrap",
    lineNumsStorageKey: "datasheet.textCellEditor.showLineNumbers"
});

const connectionState = {
    disconnected: false,
    modalOpen: false,
    dismissed: false,
    retrying: false,
    serverOnline: false,
    attemptCount: 0,
    lastFailureAt: 0,
    lastError: null,
    pendingRetryFn: null,
    autoRetryTimer: null
};

function escapeHtml(text) {
    return String(text ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;")
        .replace(/'/g, "&#39;");
}

function formatClockTime(date = new Date()) {
    return date.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" });
}

function isConnectionModalOpen() {
    return Boolean(els.connectionModal && !els.connectionModal.classList.contains("hidden"));
}

function showBanner(type, text) {
    els.banner.className = `banner ${type}`;
    els.banner.textContent = text;
}

function showDisconnectedBanner(reason = null) {
    if (!els.banner) return;
    els.banner.className = "banner error banner-with-action";
    els.banner.innerHTML = "";
    const msg = document.createElement("span");
    const suffix = reason ? ` (${reason})` : "";
    msg.textContent = `Disconnected from Cell Engine${suffix}. Server interactions are unavailable until connection is restored.`;
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "btn-mini banner-action-btn";
    btn.textContent = "Reconnect";
    btn.addEventListener("click", () => {
        renderConnectionModal();
        openConnectionModal();
        void retryConnection();
    });
    els.banner.append(msg, btn);
}

function clearBanner() {
    if (connectionState.disconnected) {
        showDisconnectedBanner(connectionState.lastError?.reason || null);
        return;
    }
    els.banner.className = "banner hidden";
    els.banner.textContent = "";
}

function confirmDestructiveAction(message) {
    return window.confirm(message);
}

const HEARTBEAT_INTERVAL_MS = 2500;
const HEARTBEAT_TIMEOUT_MS = 2000;
const WS_CLOSE_PROBE_DELAY_MS = 850;

function generateUuidV4() {
    if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
        return crypto.randomUUID().toLowerCase();
    }
    if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
        const bytes = new Uint8Array(16);
        crypto.getRandomValues(bytes);
        bytes[6] = (bytes[6] & 0x0f) | 0x40;
        bytes[8] = (bytes[8] & 0x3f) | 0x80;
        const hex = Array.from(bytes, b => b.toString(16).padStart(2, "0"));
        return `${hex.slice(0, 4).join("")}-${hex.slice(4, 6).join("")}-${hex.slice(6, 8).join("")}-${hex.slice(8, 10).join("")}-${hex.slice(10, 16).join("")}`;
    }
    return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, c => {
        const r = (Math.random() * 16) | 0;
        const v = c === "x" ? r : ((r & 0x3) | 0x8);
        return v.toString(16);
    });
}

function createFrontendClientId() {
    return generateUuidV4();
}

let frontendClientId = createFrontendClientId();
let frontendCloseBeaconSent = false;
/** @type {number|null} */
let authKeepaliveTimerId = null;

function stopAuthKeepaliveLoop() {
    if (authKeepaliveTimerId !== null) {
        window.clearInterval(authKeepaliveTimerId);
        authKeepaliveTimerId = null;
    }
}

function startAuthKeepaliveLoop() {
    if (authKeepaliveTimerId !== null) return;
    authKeepaliveTimerId = window.setInterval(() => {
        if (state.unloading) return;
        void fetch(`/api/v1/heartbeat?clientId=${encodeURIComponent(frontendClientId)}`, {
            method: "GET",
            cache: "no-store"
        }).catch(() => {});
    }, 15000);
}

async function notifyFrontendOpened() {
    if (state.unloading) return;
    try {
        await fetch(`/api/v1/frontend/open?clientId=${encodeURIComponent(frontendClientId)}`, {
            method: "POST",
            cache: "no-store"
        });
    } catch {
        // ignore; heartbeat or websocket will register once reachable
    }
}

function notifyFrontendClosed() {
    if (frontendCloseBeaconSent) return;
    frontendCloseBeaconSent = true;
    const url = `/api/v1/frontend/close?clientId=${encodeURIComponent(frontendClientId)}`;
    try {
        if (typeof navigator !== "undefined" && typeof navigator.sendBeacon === "function") {
            if (navigator.sendBeacon(url)) {
                return;
            }
        }
    } catch {
        // fall back to keepalive fetch
    }
    try {
        void fetch(url, { method: "POST", keepalive: true, cache: "no-store" });
    } catch {
        // ignore during unload
    }
}

const heartbeatState = {
    /** @type {number|null} */
    timerId: null,
    /** @type {number|null} */
    wsCloseProbeTimerId: null,
    /** @type {number|null} */
    pendingWsPongTimerId: null,
    inFlight: false,
    lastOkAt: 0,
    lastMode: "http"
};

function clearPendingWsPong() {
    if (heartbeatState.pendingWsPongTimerId !== null) {
        window.clearTimeout(heartbeatState.pendingWsPongTimerId);
        heartbeatState.pendingWsPongTimerId = null;
    }
}

function clearWsCloseProbeTimer() {
    if (heartbeatState.wsCloseProbeTimerId !== null) {
        window.clearTimeout(heartbeatState.wsCloseProbeTimerId);
        heartbeatState.wsCloseProbeTimerId = null;
    }
}

function onHeartbeatPong() {
    clearPendingWsPong();
    heartbeatState.lastOkAt = Date.now();
    heartbeatState.lastMode = "ws";
    updateCellBadgeConnectionState();
}

function stopHeartbeatLoop() {
    if (heartbeatState.timerId !== null) {
        window.clearInterval(heartbeatState.timerId);
        heartbeatState.timerId = null;
    }
    clearPendingWsPong();
    clearWsCloseProbeTimer();
}

async function probeHeartbeatHttp() {
    let controller = null;
    let timerId = null;
    if (typeof AbortController !== "undefined") {
        const ac = new AbortController();
        controller = ac;
        timerId = window.setTimeout(() => ac.abort(), HEARTBEAT_TIMEOUT_MS);
    }
    try {
        const res = await fetch(`/api/v1/heartbeat?clientId=${encodeURIComponent(frontendClientId)}`, {
            method: "GET",
            cache: "no-store",
            ...(controller ? { signal: controller.signal } : {})
        });
        if (res.status === 502 || res.status === 503 || res.status === 504) {
            return { reachable: false, reason: `HTTP ${res.status}` };
        }
        return { reachable: true, reason: null };
    } catch (err) {
        const reason = err?.name === "AbortError"
            ? "Heartbeat request timed out"
            : (err?.message || "Heartbeat connection failed");
        return { reachable: false, reason };
    } finally {
        if (timerId !== null) window.clearTimeout(timerId);
    }
}

async function verifyHttpHeartbeatAndReport(defaultReason = "Cell Engine heartbeat did not respond") {
    if (state.unloading || connectionState.disconnected || heartbeatState.inFlight) {
        return false;
    }
    heartbeatState.inFlight = true;
    try {
        const { reachable, reason } = await probeHeartbeatHttp();
        if (reachable) {
            heartbeatState.lastOkAt = Date.now();
            heartbeatState.lastMode = state.wsConn?.readyState === WebSocket.OPEN ? "ws" : "http";
            updateCellBadgeConnectionState();
            return true;
        }
        if (!state.unloading && !connectionState.disconnected) {
            reportConnectionFailure({
                url: "/api/v1/heartbeat",
                method: "GET",
                actionLabel: "Backend heartbeat",
                reason: reason || defaultReason,
                retryFn: null,
                isMutation: false
            });
        }
        return false;
    } finally {
        heartbeatState.inFlight = false;
    }
}

function runHeartbeatCheck() {
    if (state.unloading || connectionState.disconnected || heartbeatState.inFlight) {
        return;
    }
    if (state.wsConn && state.wsConn.readyState === WebSocket.OPEN) {
        try {
            state.wsConn.send(JSON.stringify({ type: "ping" }));
            if (heartbeatState.pendingWsPongTimerId === null) {
                heartbeatState.pendingWsPongTimerId = window.setTimeout(() => {
                    heartbeatState.pendingWsPongTimerId = null;
                    void verifyHttpHeartbeatAndReport("WebSocket heartbeat timed out");
                }, HEARTBEAT_TIMEOUT_MS);
            }
            return;
        } catch {
            clearPendingWsPong();
        }
    }
    void verifyHttpHeartbeatAndReport("Cell Engine heartbeat did not respond");
}

function startHeartbeatLoop() {
    if (heartbeatState.timerId !== null) return;
    heartbeatState.timerId = window.setInterval(runHeartbeatCheck, HEARTBEAT_INTERVAL_MS);
}

function updateCellBadgeConnectionState() {
    if (!els.cellBadge) return;
    if (connectionState.disconnected) {
        els.cellBadge.textContent = state.cellInfo?.cellId
            ? `${state.cellInfo.cellId} · Offline`
            : "Server Unreachable";
        els.cellBadge.classList.add("badge-error", "badge-clickable");
        els.cellBadge.title = "Connection to Cell Engine lost — click to open retry dialog";
        return;
    }
    els.cellBadge.classList.remove("badge-error", "badge-clickable");
    if (state.cellInfo) {
        els.cellBadge.textContent = `${state.cellInfo.cellId} · ${state.cellInfo.runtimeMode}`;
        els.cellBadge.title = heartbeatState.lastOkAt > 0
            ? `Connected (heartbeat active via ${heartbeatState.lastMode === "ws" ? "WebSocket" : "HTTP"})`
            : "Connected to Cell Engine";
    } else {
        els.cellBadge.textContent = "Connecting…";
        els.cellBadge.title = "";
    }
}

function stopAutoRetryTimer() {
    if (connectionState.autoRetryTimer !== null) {
        window.clearInterval(connectionState.autoRetryTimer);
        connectionState.autoRetryTimer = null;
    }
}

function startAutoRetryTimer() {
    stopAutoRetryTimer();
    if (!els.connAutoRetry?.checked) return;
    connectionState.autoRetryTimer = window.setInterval(() => {
        void runBackgroundHealthCheck();
    }, 5000);
}

function renderConnectionModal() {
    if (!els.connectionModal) return;
    const err = connectionState.lastError || {};
    const hasConnectedBefore = Boolean(state.cellInfo);

    els.connModalTitle.textContent = hasConnectedBefore
        ? "Connection to Cell Engine Lost"
        : "Unable to Reach Cell Engine";
    els.connModalSubtitle.textContent = hasConnectedBefore
        ? `Cell '${state.cellInfo.cellId}' is not responding.`
        : "Could not establish a connection to the Cell Engine server.";

    const actionText = err.actionLabel ? `"${err.actionLabel}"` : "the requested action";
    els.connErrorSummary.textContent =
        `Could not complete ${actionText} because the Cell Engine server did not respond. ` +
        `Check that the server process is running and reachable, then retry.`;

    const pendingGridCount = state.dirtyEdits.size + getDirtyPendingInserts().length;
    const hasOpenEditorEdits = (state.modalMode === "git" || state.modalMode === "new-endpoint")
        && els.codeModal && !els.codeModal.classList.contains("hidden");
    if (pendingGridCount > 0 || hasOpenEditorEdits) {
        const parts = [];
        if (pendingGridCount > 0) parts.push(`${pendingGridCount} unsaved grid change(s)`);
        if (hasOpenEditorEdits) parts.push("unsaved editor content");
        els.connPendingWarning.textContent =
            `You have ${parts.join(" and ")}. They are preserved in your browser — click Retry once the server is back instead of reloading the page.`;
        els.connPendingWarning.className = "inline-status warn";
    } else {
        els.connPendingWarning.className = "inline-status warn hidden";
        els.connPendingWarning.textContent = "";
    }

    els.connDetailOrigin.textContent = window.location.origin;
    els.connDetailRequest.textContent = `${err.method || "GET"} ${err.url || "/api/v1/health"}`;
    els.connDetailReason.textContent = err.reason || "Connection failed";
    els.connDetailTime.textContent = `${err.timestamp || formatClockTime()} (attempt #${Math.max(1, connectionState.attemptCount)})`;

    if (connectionState.retrying) {
        els.connRetryStatus.className = "inline-status info";
        els.connRetryStatus.textContent = "Checking server availability…";
    } else if (connectionState.serverOnline) {
        els.connRetryStatus.className = "inline-status ok";
        els.connRetryStatus.textContent = "Server is back online! Click Retry to re-run your action or Dismiss to continue.";
    } else if (connectionState.attemptCount > 1) {
        els.connRetryStatus.className = "inline-status error";
        els.connRetryStatus.textContent = `Server is still unreachable at ${window.location.origin} (attempt #${connectionState.attemptCount}).`;
    } else {
        els.connRetryStatus.className = "inline-status error hidden";
        els.connRetryStatus.textContent = "";
    }

    if (els.connRetryBtn) {
        els.connRetryBtn.disabled = connectionState.retrying;
        if (connectionState.retrying) {
            els.connRetryBtn.textContent = "Checking…";
        } else if (connectionState.serverOnline && connectionState.pendingRetryFn) {
            els.connRetryBtn.textContent = "Retry Action";
        } else if (connectionState.pendingRetryFn) {
            els.connRetryBtn.textContent = "Retry";
        } else {
            els.connRetryBtn.textContent = "Reconnect";
        }
    }
}

function openConnectionModal() {
    if (!els.connectionModal) return;
    connectionState.modalOpen = true;
    connectionState.dismissed = false;
    els.connectionModal.classList.remove("hidden");
    if (els.connRetryBtn && !els.connRetryBtn.disabled) {
        els.connRetryBtn.focus();
    }
}

function dismissConnectionModal() {
    if (!els.connectionModal) return;
    if (connectionState.serverOnline) {
        markConnectionRestored({ showOkBanner: true });
        return;
    }
    connectionState.modalOpen = false;
    connectionState.dismissed = true;
    els.connectionModal.classList.add("hidden");
    showDisconnectedBanner(connectionState.lastError?.reason || null);
}

function markConnectionRestored({ showOkBanner = false } = {}) {
    stopAutoRetryTimer();
    clearWsCloseProbeTimer();
    clearPendingWsPong();
    heartbeatState.lastOkAt = Date.now();
    connectionState.disconnected = false;
    connectionState.modalOpen = false;
    connectionState.dismissed = false;
    connectionState.retrying = false;
    connectionState.serverOnline = false;
    connectionState.attemptCount = 0;
    connectionState.lastError = null;
    connectionState.pendingRetryFn = null;
    if (els.connectionModal) {
        els.connectionModal.classList.add("hidden");
    }
    updateCellBadgeConnectionState();
    clearBanner();
    if (showOkBanner) {
        showBanner("ok", "Reconnected to Cell Engine.");
    }
    void notifyFrontendOpened();
    if (state.liveStreamEnabled && !state.wsConn && !state.sseConn) {
        connectLiveStream();
    }
}

function reportConnectionFailure({ url, method = "GET", actionLabel = null, reason = "Unable to connect", retryFn = null, isMutation = false }) {
    const now = Date.now();
    // Deduplicate parallel requests (e.g. schema + rows) failing simultaneously
    if (connectionState.disconnected && connectionState.modalOpen && (now - connectionState.lastFailureAt) < 500) {
        if (!connectionState.pendingRetryFn && retryFn) {
            connectionState.pendingRetryFn = retryFn;
            renderConnectionModal();
        }
        return;
    }

    const wasDisconnected = connectionState.disconnected;
    connectionState.disconnected = true;
    connectionState.serverOnline = false;
    connectionState.lastFailureAt = now;
    if (!wasDisconnected) {
        connectionState.attemptCount = 1;
    } else if (!connectionState.modalOpen) {
        connectionState.attemptCount += 1;
    }
    connectionState.lastError = {
        url,
        method: String(method || "GET").toUpperCase(),
        actionLabel: actionLabel || `${String(method || "GET").toUpperCase()} ${url}`,
        reason,
        timestamp: formatClockTime(),
        isMutation: Boolean(isMutation)
    };
    if (retryFn) {
        connectionState.pendingRetryFn = retryFn;
    }

    updateCellBadgeConnectionState();
    showDisconnectedBanner(reason);
    renderConnectionModal();
    openConnectionModal();
    startAutoRetryTimer();
}

async function probeServerHealth() {
    const res = await apiJson("/api/v1/health", {
        method: "GET",
        timeoutMs: 3500,
        skipDisconnectModal: true
    });
    return { reachable: Boolean(res.ok && !res.networkError), res };
}

async function retryConnection() {
    if (connectionState.retrying) return false;
    connectionState.retrying = true;
    renderConnectionModal();

    const { reachable } = await probeServerHealth();
    connectionState.retrying = false;

    if (!reachable) {
        connectionState.serverOnline = false;
        connectionState.attemptCount += 1;
        if (connectionState.lastError) {
            connectionState.lastError.timestamp = formatClockTime();
        }
        renderConnectionModal();
        startAutoRetryTimer();
        return false;
    }

    const retryFn = connectionState.pendingRetryFn;
    markConnectionRestored({ showOkBanner: true });
    if (retryFn) {
        await retryFn();
        if (!connectionState.disconnected && !state.cellInfo) {
            await loadCellInfo();
        }
    } else {
        await loadCellInfo();
        if (!connectionState.disconnected && state.activeView) {
            await reloadActiveViewRows();
        }
    }
    return true;
}

async function runBackgroundHealthCheck() {
    if (!connectionState.disconnected || connectionState.retrying || !els.connAutoRetry?.checked) {
        return;
    }
    const { reachable } = await probeServerHealth();
    if (!connectionState.disconnected) return;

    if (!reachable) {
        connectionState.serverOnline = false;
        if (connectionState.lastError) {
            connectionState.lastError.timestamp = formatClockTime();
        }
        if (connectionState.modalOpen) {
            els.connDetailTime.textContent = `${connectionState.lastError?.timestamp || formatClockTime()} (attempt #${Math.max(1, connectionState.attemptCount)})`;
            els.connRetryStatus.className = "inline-status error";
            els.connRetryStatus.textContent = `Auto-checked at ${formatClockTime()} — server is still unreachable.`;
        }
        return;
    }

    stopAutoRetryTimer();
    if (connectionState.modalOpen && connectionState.lastError?.isMutation) {
        connectionState.serverOnline = true;
        renderConnectionModal();
        return;
    }

    const retryFn = connectionState.pendingRetryFn;
    markConnectionRestored({ showOkBanner: true });
    if (retryFn) {
        await retryFn();
        if (!connectionState.disconnected && !state.cellInfo) {
            await loadCellInfo();
        }
    } else if (!state.cellInfo) {
        await loadCellInfo();
    }
}

/**
 * @param {string} url
 * @param {RequestInit & {timeoutMs?: number, actionLabel?: string, retryFn?: (() => Promise<any>), isMutation?: boolean, skipDisconnectModal?: boolean}} [options]
 * @returns {Promise<{ok: boolean, status: number, networkError?: boolean, data: any}>}
 */
async function apiJson(url, options = {}) {
    const {
        timeoutMs = 0,
        actionLabel = null,
        retryFn = null,
        isMutation = null,
        skipDisconnectModal = false,
        headers = {},
        ...fetchOptions
    } = options;

    const method = String(fetchOptions.method || "GET").toUpperCase();
    const effectiveIsMutation = isMutation !== null
        ? Boolean(isMutation)
        : (method !== "GET" && method !== "HEAD");

    let controller = null;
    let timerId = null;
    const effectiveSignal = fetchOptions.signal || (() => {
        if (timeoutMs > 0 && typeof AbortController !== "undefined") {
            controller = new AbortController();
            timerId = window.setTimeout(() => controller.abort(), timeoutMs);
            return controller.signal;
        }
        return undefined;
    })();

    let res;
    const reqHeaders = { "Content-Type": "application/json", ...headers };
    if (state.authToken && !reqHeaders.Authorization && !reqHeaders.authorization) {
        reqHeaders.Authorization = `Bearer ${state.authToken}`;
    }
    try {
        res = await fetch(url, {
            headers: reqHeaders,
            ...fetchOptions,
            ...(effectiveSignal ? { signal: effectiveSignal } : {})
        });
    } catch (err) {
        if (timerId !== null) window.clearTimeout(timerId);
        const reason = err?.name === "AbortError"
            ? "Request timed out"
            : (err?.message || "Network connection failed");
        if (!skipDisconnectModal) {
            reportConnectionFailure({
                url,
                method,
                actionLabel,
                reason,
                retryFn,
                isMutation: effectiveIsMutation
            });
        }
        return {
            ok: false,
            status: 0,
            networkError: true,
            data: { error: `Unable to reach Cell Engine server (${reason})` }
        };
    }

    if (timerId !== null) {
        window.clearTimeout(timerId);
    }

    let text = "";
    try {
        text = await res.text();
    } catch (err) {
        const reason = err?.message || "Connection interrupted while reading response";
        if (!skipDisconnectModal) {
            reportConnectionFailure({
                url,
                method,
                actionLabel,
                reason,
                retryFn,
                isMutation: effectiveIsMutation
            });
        }
        return {
            ok: false,
            status: 0,
            networkError: true,
            data: { error: `Unable to reach Cell Engine server (${reason})` }
        };
    }

    let data;
    let parsedJson = false;
    try {
        data = text ? JSON.parse(text) : {};
        parsedJson = Boolean(text);
    } catch {
        data = { raw: text };
    }

    if ((res.status === 502 || res.status === 503 || res.status === 504) && !parsedJson) {
        const reason = `HTTP ${res.status}${res.statusText ? " " + res.statusText : ""}`;
        if (!skipDisconnectModal) {
            reportConnectionFailure({
                url,
                method,
                actionLabel,
                reason,
                retryFn,
                isMutation: effectiveIsMutation
            });
        }
        return {
            ok: false,
            status: res.status,
            networkError: true,
            data: { error: `Cell Engine server unavailable (${reason})` }
        };
    }

    if (res.ok && connectionState.disconnected && !skipDisconnectModal) {
        markConnectionRestored({ showOkBanner: false });
    }

    if (res.status === 401 && !skipDisconnectModal) {
        openAuthModal(data.error || "Authentication required. Provide a Bearer JWT token.");
    }

    return { ok: res.ok, status: res.status, networkError: false, data };
}

function formatApiErrorMessage(data, fallbackStatus = "") {
    if (!data || typeof data !== "object") {
        return fallbackStatus ? `Request failed (${fallbackStatus})` : "Request failed";
    }
    const base = data.error || (fallbackStatus ? `Request failed (${fallbackStatus})` : "Request failed");
    if (data.code === "DATASOURCE_RENAMED" && data.advice && !String(base).includes(data.advice)) {
        return `${base} — ${data.advice}`;
    }
    return base;
}

function getWorkspacePanels() {
    return [
        els.codeModal, els.sqlModal, els.tableModal,
        els.restModal, els.exposeModal, els.dsModal,
        els.datasheetModal, els.deriveModal, els.schemaModal,
        els.editRestModal, els.editDsModal, els.progModal, els.fileModal, els.editGitModal,
        els.logicModal, els.typesModal, els.sqlSessionPanel, els.formEditorPanel
    ].filter(Boolean);
}

function syncWorkspacePanelClass() {
    if (!els.workspaceEl) return;
    const anyOpen = getWorkspacePanels().some(p => !p.classList.contains("hidden"));
    els.workspaceEl.classList.toggle("has-workspace-panel", anyOpen);
}

function closeAllWorkspacePanels(exceptPanel = null) {
    for (const panel of getWorkspacePanels()) {
        if (panel !== exceptPanel && !panel.classList.contains("hidden")) {
            if (panel === els.deriveModal && typeof clearPendingModeSwitch === "function") {
                clearPendingModeSwitch();
            }
            panel.classList.add("hidden");
        }
    }
    syncWorkspacePanelClass();
}

function openWorkspacePanel(panelEl) {
    if (!panelEl) return;
    closeAllWorkspacePanels(panelEl);
    panelEl.classList.remove("hidden");
    syncWorkspacePanelClass();
    if (els.workspaceEl) {
        els.workspaceEl.scrollTop = 0;
    }
}

function closeWorkspacePanel(panelEl) {
    if (!panelEl) return;
    if (panelEl === els.deriveModal && typeof clearPendingModeSwitch === "function") {
        clearPendingModeSwitch();
    }
    panelEl.classList.add("hidden");
    syncWorkspacePanelClass();
}

function isWorkspacePanelOpen() {
    return getWorkspacePanels().some(p => !p.classList.contains("hidden"));
}

function migrateDatasourceViewStateKeys(kinds, oldId, newId) {
    const wsId = state.cellInfo?.activeDatasheet?.id || "default";
    for (const k of kinds) {
        const prefix = `${wsId}::${k}:${oldId}:`;
        for (const key of Object.keys(state.viewStates || {})) {
            if (key.startsWith(prefix)) {
                const suffix = key.slice(prefix.length);
                const targetTable = (k === "derived" && suffix === oldId) ? newId : suffix;
                state.viewStates[`${wsId}::${k}:${newId}:${targetTable}`] = state.viewStates[key];
                delete state.viewStates[key];
            }
        }
    }
}

async function copyText(text) {
    try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
            await navigator.clipboard.writeText(text);
            return true;
        }
    } catch {
        // Fall through
    }
    return false;
}

function getActiveDatasourceId() {
    if (!state.activeView) return null;
    const { kind, id } = state.activeView;
    if (kind === "sql") return id;
    if (kind === "rest" || kind === "rest-ops") return `rest:${id}`;
    if (kind === "ds") return `ds:${id}`;
    if (kind === "prog") return `prog:${id}`;
    if (kind === "file") return `file:${id}`;
    if (kind === "derived") return "views";
    if (kind === "form") return `form:${id}`;
    if (kind === "form-ds") return id;
    if (kind === "git") return `git:${id}`;
    if (kind === "endpoints" || kind === "system") return "cell:system";
    return null;
}

function clearWorkspaceGrid(options = {}) {
    const { syncLocation = true } = options;
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    state.activeView = null;
    state.schema = null;
    state.rows = [];
    resetPendingChanges();
    resetViewGridState();
    highlightActiveNav();
    const wsName = state.cellInfo?.activeDatasheet?.name;
    els.gridTitle.textContent = wsName ? `${wsName} — Select a datasource` : "Select a table";
    els.gridSubtitle.textContent = "Uniform Cell Grid · Connect or derive a datasource to get started";
    els.gridHead.innerHTML = "";
    els.gridBody.innerHTML = "";
    els.gridBar.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    updateContextualControls();
    updateRowSelectionControls([]);
    updatePaginationBar();
    if (syncLocation && typeof syncLocationBar === "function") {
        syncLocationBar();
    }
}

function renderDatasheetSwitcher(info) {
    if (!els.datasheetSelect) return;
    const active = info.activeDatasheet || null;
    const list = info.datasheets || [];
    els.datasheetSelect.innerHTML = "";
    for (const item of list) {
        const opt = document.createElement("option");
        opt.value = item.id;
        opt.textContent = item.name && item.name !== item.id ? `${item.name} (${item.id})` : item.id;
        els.datasheetSelect.appendChild(opt);
    }
    const activeId = active?.id || list.find(d => d.active)?.id || "default";
    if (activeId) {
        els.datasheetSelect.value = activeId;
        if (info.cellId) {
            els.datasheetSelect.title = active?.uri || `ds://${info.cellId}/datasheets/${activeId}`;
        }
    }
}

function findExposedForDatasource(datasourceId, tableName = null) {
    if (!datasourceId) return [];
    const target = datasourceId.toLowerCase();
    return (state.cellInfo?.exposedResources || []).filter(r => {
        if (String(r.datasourceId || "").toLowerCase() !== target) return false;
        if (!tableName) return true;
        const included = Array.isArray(r.includedTables) ? r.includedTables : [];
        return included.length === 0 || included.some(t => String(t).toLowerCase() === String(tableName).toLowerCase());
    });
}

async function loadCellInfo(options = {}) {
    const { autoOpenDefault = true } = options;
    const { ok, networkError, data } = await apiJson("/api/v1/cell/info", {
        actionLabel: "Load Cell Engine info",
        retryFn: () => loadCellInfo(options),
        isMutation: false
    });
    if (!ok) {
        if (!networkError) {
            showBanner("error", "Unable to reach Cell Engine API.");
        }
        return false;
    }
    state.cellInfo = data;
    state.datasheetTypes = Array.isArray(data.datasheetTypes) ? data.datasheetTypes : [];
    updateCellBadgeConnectionState();
    await renderSidebar(data);
    if (els.sqlSessionPanel && !els.sqlSessionPanel.classList.contains("hidden")) {
        syncSqlSessionUiFromCellInfo();
    }

    if (state.activeView && state.activeView.kind === "derived") {
        const updated = (data.derivedDatasources || []).find(d => d.id === state.activeView.id);
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
        }
    }
    if (state.activeView && state.activeView.kind === "form") {
        const updated = (data.forms || []).find(
            f => String(f.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
        } else {
            clearWorkspaceGrid();
        }
    }
    if (state.activeView && state.activeView.kind === "exposed") {
        const updated = (data.exposedResources || []).find(
            r => String(r.resourceName || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.resourceName;
            renderExposedResourceView(updated);
        } else {
            clearWorkspaceGrid();
        }
    }

    updateContextualControls();
    if (state.activeView) {
        updateActiveSubtitle();
        if (typeof syncLocationBar === "function") {
            syncLocationBar({ force: false, recordHistory: false });
        }
    }

    if (!state.activeView && autoOpenDefault) {
        let opened = false;
        if (data.datasources && data.datasources.length > 0) {
            const preferredId = data.activeDatasheet?.defaultDatasourceId;
            const firstDs = (preferredId && data.datasources.find(d => d.id === preferredId)?.id)
                || data.datasources[0].id;
            const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(firstDs)}/tables`, {
                actionLabel: `Load tables for ${firstDs}`,
                retryFn: () => loadCellInfo(options),
                isMutation: false
            });
            if (tRes.ok && tRes.data.tables.length > 0) {
                await openSqlTable(firstDs, tRes.data.tables[0], { revealNav: false });
                opened = true;
            }
        }
        if (!opened && data.derivedDatasources && data.derivedDatasources.length > 0) {
            await openDerivedTable(data.derivedDatasources[0], { revealNav: false });
            opened = true;
        }
        if (!opened && data.restDatasources && data.restDatasources.length > 0) {
            const firstRest = data.restDatasources[0];
            if (firstRest.resources && firstRest.resources.length > 0) {
                await openRestResource(firstRest.id, firstRest.resources[0], { revealNav: false });
                opened = true;
            }
        }
        if (!opened) {
            clearWorkspaceGrid();
        }
    } else if (!state.activeView && typeof syncLocationBar === "function") {
        syncLocationBar({ force: false, recordHistory: false });
    }
    return true;
}

function getActiveDatasheetIdForTree() {
    return state.cellInfo?.activeDatasheet?.id
        || state.cellInfo?.datasheets?.find(d => d.active)?.id
        || els.datasheetSelect?.value
        || "default";
}

function treeGroupStorageKey(groupKey) {
    return `${getActiveDatasheetIdForTree()}::${groupKey}`;
}

function isTreeGroupCollapsed(groupKey) {
    return state.collapsedTreeGroups.has(treeGroupStorageKey(groupKey));
}

function setTreeGroupCollapsed(groupKey, collapsed) {
    const fullKey = treeGroupStorageKey(groupKey);
    if (collapsed) {
        state.collapsedTreeGroups.add(fullKey);
    } else {
        state.collapsedTreeGroups.delete(fullKey);
    }
    writeStorageSet("datasheet.collapsedTreeGroups", state.collapsedTreeGroups);
}

function applyTreeGroupState(groupEl, toggleBtn, childrenEl, collapsed) {
    groupEl.classList.toggle("is-collapsed", collapsed);
    toggleBtn.setAttribute("aria-expanded", String(!collapsed));
    childrenEl.classList.toggle("hidden", collapsed);
}

/**
 * Renders a collapsible parent node in the sidebar tree for any multi-item source or repo.
 */
function buildCollapsibleNavGroup({ groupKey, titleText, titleAttr = null, badges = [], actions = [], children = [] }) {
    const group = document.createElement("div");
    group.className = "tree-group";
    group.dataset.groupKey = groupKey;

    const header = document.createElement("div");
    header.className = "nav-group-header";

    const toggleBtn = document.createElement("button");
    toggleBtn.type = "button";
    toggleBtn.className = "nav-group-toggle";

    const caret = document.createElement("span");
    caret.className = "tree-caret";
    caret.setAttribute("aria-hidden", "true");
    caret.textContent = "▾";
    toggleBtn.appendChild(caret);

    const title = document.createElement("span");
    title.className = "nav-group-title";
    title.textContent = titleText;
    if (titleAttr) {
        title.title = titleAttr;
    }
    toggleBtn.appendChild(title);
    header.appendChild(toggleBtn);

    if (badges.length > 0 || actions.length > 0) {
        const actionsWrap = document.createElement("div");
        actionsWrap.className = "nav-group-actions";
        for (const el of badges) actionsWrap.appendChild(el);
        for (const el of actions) actionsWrap.appendChild(el);
        header.appendChild(actionsWrap);
    }
    group.appendChild(header);

    const childrenEl = document.createElement("div");
    childrenEl.className = "nav-group-children tree-children";
    for (const child of children) {
        childrenEl.appendChild(child);
    }
    group.appendChild(childrenEl);

    const initialCollapsed = isTreeGroupCollapsed(groupKey);
    applyTreeGroupState(group, toggleBtn, childrenEl, initialCollapsed);

    toggleBtn.addEventListener("click", () => {
        const nextCollapsed = !group.classList.contains("is-collapsed");
        setTreeGroupCollapsed(groupKey, nextCollapsed);
        applyTreeGroupState(group, toggleBtn, childrenEl, nextCollapsed);
    });

    return group;
}

function setTreeSectionCollapsed(sectionKey, collapsed) {
    if (sectionKey === "system") {
        state.showSystemDatasources = !collapsed;
        writeStorage("datasheet.showSystemDatasources", String(state.showSystemDatasources));
        syncSystemDatasourcesVisibility();
        return;
    }
    if (collapsed) {
        state.collapsedTreeSections.add(sectionKey);
    } else {
        state.collapsedTreeSections.delete(sectionKey);
    }
    writeStorageSet("datasheet.collapsedTreeSections", state.collapsedTreeSections);
    syncTreeSectionsVisibility();
}

function syncTreeSectionsVisibility() {
    document.querySelectorAll(".nav-section[data-section-key]").forEach(section => {
        const key = section.dataset.sectionKey;
        if (!key || key === "system") return;
        const collapsed = state.collapsedTreeSections.has(key);
        section.classList.toggle("is-collapsed", collapsed);
        const toggleBtn = section.querySelector(".nav-section-toggle");
        if (toggleBtn) {
            toggleBtn.setAttribute("aria-expanded", String(!collapsed));
        }
        const body = section.querySelector(".nav-section-body");
        if (body) {
            body.classList.toggle("hidden", collapsed);
        }
    });
}

async function renderSidebar(info) {
    renderDatasheetSwitcher(info);

    // 1. SQL Datasources
    els.sqlNav.innerHTML = "";
    const sqlSources = info.datasources || [];
    if (sqlSources.length === 0) {
        const empty = document.createElement("div");
        empty.className = "nav-empty";
        empty.textContent = "No SQL databases connected — click + Connect";
        els.sqlNav.appendChild(empty);
    }
    for (const ds of sqlSources) {
        const actions = [];
        const sqlBtn = document.createElement("button");
        sqlBtn.className = "btn-mini sql-session-open-btn";
        sqlBtn.textContent = "SQL";
        sqlBtn.title = `Open interactive SQL session for ${ds.id}`;
        sqlBtn.addEventListener("click", () => void openSqlSessionPanel(ds.id));
        actions.push(sqlBtn);
        if (!ds.readOnly) {
            const addTableBtn = document.createElement("button");
            addTableBtn.className = "btn-mini";
            addTableBtn.textContent = "+ Table";
            addTableBtn.title = `Create a new table in ${ds.id}`;
            addTableBtn.addEventListener("click", () => openCreateTableModal(ds.id));
            actions.push(addTableBtn);
        }
        const editDbBtn = document.createElement("button");
        editDbBtn.className = "btn-mini sql-edit-btn";
        editDbBtn.textContent = "Edit";
        editDbBtn.title = `Edit SQL connection, tables, or remove ${ds.id}`;
        editDbBtn.addEventListener("click", () => void openEditSqlModal(ds.id));
        actions.push(editDbBtn);

        const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(ds.id)}/tables`, {
            actionLabel: `List tables for ${ds.id}`,
            retryFn: () => loadCellInfo(),
            isMutation: false
        });
        const tables = (tRes.ok && tRes.data.tables) ? tRes.data.tables : [];
        ds.tables = tables;

        const children = [];
        if (tables.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = tRes.networkError ? "Unavailable (offline)" : "No tables yet — click + Table";
            children.push(empty);
        }
        for (const table of tables) {
            const btn = document.createElement("button");
            btn.className = "nav-item";
            btn.dataset.navKey = `sql:${ds.id}:${table}`;
            btn.innerHTML = `<span>${escapeHtml(table)}</span><span class="col-type">SQL</span>`;
            btn.addEventListener("click", () => openSqlTable(ds.id, table));
            children.push(btn);
        }
        els.sqlNav.appendChild(buildCollapsibleNavGroup({
            groupKey: `sql:${ds.id}`,
            titleText: `${ds.id} (${ds.databaseProduct})`,
            titleAttr: `${ds.id} (${ds.databaseProduct})`,
            actions,
            children
        }));
    }

    // 2. External REST Datasources
    els.restNav.innerHTML = "";
    const restSources = info.restDatasources || [];
    if (restSources.length === 0) {
        const empty = document.createElement("div");
        empty.className = "nav-empty";
        empty.textContent = "No external REST APIs linked";
        els.restNav.appendChild(empty);
    } else {
        for (const rs of restSources) {
            const children = [];
            for (const res of rs.resources || []) {
                const btn = document.createElement("button");
                btn.className = "nav-item";
                btn.dataset.navKey = `rest:${rs.id}:${res.name}`;
                btn.innerHTML = `<span>${escapeHtml(res.name)}</span><span class="col-type">REST</span>`;
                btn.addEventListener("click", () => openRestResource(rs.id, res));
                children.push(btn);
            }

            if ((rs.operations || []).length > 0) {
                const opsBtn = document.createElement("button");
                opsBtn.className = "nav-item";
                opsBtn.dataset.navKey = `rest-ops:${rs.id}:Operations`;
                opsBtn.innerHTML = `<span>Operations</span><span class="col-type">${rs.operations.length} ops</span>`;
                opsBtn.addEventListener("click", () => openRestOperationsGrid(rs));
                children.push(opsBtn);
            }

            if (children.length === 0) {
                const empty = document.createElement("div");
                empty.className = "nav-empty";
                empty.textContent = "No resources defined";
                children.push(empty);
            }

            els.restNav.appendChild(buildCollapsibleNavGroup({
                groupKey: `rest:${rs.id}`,
                titleText: `rest:${rs.id}`,
                titleAttr: `rest:${rs.id}`,
                children
            }));
        }
    }

    // 3. Linked External ds:// Sources
    if (els.dsNav) {
        els.dsNav.innerHTML = "";
        const dsSources = info.dsDatasources || [];
        if (dsSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No linked ds:// sources — click + Link";
            els.dsNav.appendChild(empty);
        } else {
            for (const ds of dsSources) {
                const badges = [];
                if (ds.readOnly) {
                    const roBadge = document.createElement("span");
                    roBadge.className = "ds-badge ro";
                    roBadge.textContent = "RO";
                    badges.push(roBadge);
                }

                const children = [];
                if (ds.resourceUri) {
                    const subUri = document.createElement("button");
                    subUri.type = "button";
                    subUri.className = "nav-suburi";
                    subUri.textContent = ds.resourceUri;
                    subUri.title = `Click to copy ${ds.resourceUri}`;
                    subUri.addEventListener("click", async () => {
                        await copyText(ds.resourceUri);
                        showBanner("ok", `Copied ${ds.resourceUri}`);
                    });
                    children.push(subUri);
                }

                const tables = ds.tables || [];
                if (tables.length === 0) {
                    const empty = document.createElement("div");
                    empty.className = "nav-empty";
                    empty.textContent = "No tables available";
                    children.push(empty);
                }
                for (const table of tables) {
                    const btn = document.createElement("button");
                    btn.className = "nav-item";
                    btn.dataset.navKey = `ds:${ds.id}:${table}`;
                    btn.innerHTML = `<span>${escapeHtml(table)}</span><span class="col-type">DS</span>`;
                    btn.addEventListener("click", () => openDsTable(ds, table));
                    children.push(btn);
                }
                els.dsNav.appendChild(buildCollapsibleNavGroup({
                    groupKey: `ds:${ds.id}`,
                    titleText: ds.datasourceId || `ds:${ds.id}`,
                    titleAttr: `${ds.datasourceId || "ds:" + ds.id}${ds.resourceUri ? " · " + ds.resourceUri : ""}`,
                    badges,
                    children
                }));
            }
        }
    }

    // 3a. Programmatic Datasources (prog:<id>)
    if (els.progNav) {
        els.progNav.innerHTML = "";
        const progSources = info.programmaticDatasources || [];
        if (progSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No programmatic sources — click + Mount";
            els.progNav.appendChild(empty);
        } else {
            for (const prog of progSources) {
                const rwBadge = document.createElement("span");
                rwBadge.className = `ds-badge ${prog.readOnly ? "ro" : "ok"}`;
                rwBadge.textContent = prog.readOnly ? "RO" : "RW";

                const tRes = await apiJson(`/api/v1/programmatic/${encodeURIComponent(prog.id)}/tables`, {
                    actionLabel: `List tables for prog:${prog.id}`,
                    retryFn: () => loadCellInfo(),
                    isMutation: false
                });
                const tables = (tRes.ok && Array.isArray(tRes.data?.tables)) ? tRes.data.tables : [];
                prog.tables = tables;
                if (tRes.ok && typeof tRes.data?.readOnly === "boolean") {
                    prog.readOnly = tRes.data.readOnly;
                    rwBadge.className = `ds-badge ${prog.readOnly ? "ro" : "ok"}`;
                    rwBadge.textContent = prog.readOnly ? "RO" : "RW";
                }

                const children = [];
                if (tables.length === 0) {
                    const empty = document.createElement("div");
                    empty.className = "nav-empty";
                    empty.textContent = tRes.ok ? "No tables exposed" : "Plugin unavailable";
                    children.push(empty);
                }
                for (const table of tables) {
                    const btn = document.createElement("button");
                    btn.className = "nav-item";
                    btn.dataset.navKey = `prog:${prog.id}:${table}`;
                    btn.innerHTML = `<span>${escapeHtml(table)}</span><span class="col-type">${prog.readOnly ? "RO" : "RW"}</span>`;
                    btn.addEventListener("click", () => openProgTable(prog, table));
                    children.push(btn);
                }
                els.progNav.appendChild(buildCollapsibleNavGroup({
                    groupKey: `prog:${prog.id}`,
                    titleText: `${prog.datasourceId || "prog:" + prog.id} (${prog.pluginName})`,
                    titleAttr: `${prog.datasourceId || "prog:" + prog.id} · ${prog.pluginName} (${prog.runtime || "jvm-inprocess"})`,
                    badges: [rwBadge],
                    children
                }));
            }
        }
    }

    // 3b0. File Datasources (file:<id>)
    if (els.fileNav) {
        els.fileNav.innerHTML = "";
        const fileSources = info.fileDatasources || [];
        if (fileSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No files — click + File";
            els.fileNav.appendChild(empty);
        } else {
            for (const f of fileSources) {
                const rwBadge = document.createElement("span");
                rwBadge.className = `ds-badge ${f.readOnly ? "ro" : "ok"}`;
                rwBadge.textContent = f.readOnly ? "RO" : "RW";

                let tables = Array.isArray(f.tables) ? f.tables : null;
                if (!tables) {
                    const tRes = await apiJson(`/api/v1/files/${encodeURIComponent(f.id)}/tables`, {
                        actionLabel: `List tables for file:${f.id}`,
                        retryFn: () => loadCellInfo(),
                        isMutation: false
                    });
                    tables = (tRes.ok && Array.isArray(tRes.data?.tables)) ? tRes.data.tables : [];
                    f.tables = tables;
                    if (tRes.ok && typeof tRes.data?.readOnly === "boolean") {
                        f.readOnly = tRes.data.readOnly;
                        rwBadge.className = `ds-badge ${f.readOnly ? "ro" : "ok"}`;
                        rwBadge.textContent = f.readOnly ? "RO" : "RW";
                    }
                }

                const fmtLabel = f.format || f.configuredFormat || "FILE";
                const displayName = f.id;
                const fullId = f.datasourceId || `file:${f.id}`;
                const isMultiTabExcel = (fmtLabel === "XLS" || fmtLabel === "XLSX") && tables.length > 1;

                if (!isMultiTabExcel) {
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = `nav-item${tables.length === 0 ? " is-disabled" : ""}`;
                    const singleTable = tables.length === 1 ? tables[0] : (f.tableName || f.id);
                    if (tables.length === 1) {
                        btn.dataset.navKey = `file:${f.id}:${singleTable}`;
                    }
                    btn.title = f.probeError
                        ? `${fullId} · ${f.filePath} (${f.probeError})`
                        : `${fullId} · ${f.filePath}`;
                    const rwBadgeHtml = `<span class="ds-badge ${f.readOnly ? "ro" : "ok"}">${f.readOnly ? "RO" : "RW"}</span>`;
                    const errBadgeHtml = tables.length === 0 && f.probeError
                        ? `<span class="ds-badge ro">ERR</span>`
                        : "";
                    btn.innerHTML = `<span class="nav-item-text">${escapeHtml(displayName)}</span><span class="nav-item-badges">${errBadgeHtml}${rwBadgeHtml}<span class="col-type">${escapeHtml(fmtLabel)}</span></span>`;
                    btn.addEventListener("click", () => {
                        if (tables.length === 1) {
                            void openFileTable(f, singleTable);
                        } else {
                            openFileModal(f);
                        }
                    });
                    els.fileNav.appendChild(btn);
                } else {
                    const children = [];
                    for (const table of tables) {
                        const btn = document.createElement("button");
                        btn.type = "button";
                        btn.className = "nav-item";
                        btn.dataset.navKey = `file:${f.id}:${table}`;
                        btn.innerHTML = `<span class="nav-item-text">${escapeHtml(table)}</span><span class="col-type">${escapeHtml(fmtLabel)}</span>`;
                        btn.addEventListener("click", () => openFileTable(f, table));
                        children.push(btn);
                    }
                    const fmtBadge = document.createElement("span");
                    fmtBadge.className = "col-type";
                    fmtBadge.textContent = fmtLabel;
                    els.fileNav.appendChild(buildCollapsibleNavGroup({
                        groupKey: `file:${f.id}`,
                        titleText: displayName,
                        titleAttr: `${fullId} · ${f.filePath}`,
                        badges: [rwBadge, fmtBadge],
                        children
                    }));
                }
            }
        }
    }

    // 3b. Views (views/<id>)
    if (els.derivedNav) {
        els.derivedNav.innerHTML = "";
        const derivedSources = info.derivedDatasources || [];
        if (derivedSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No views — click + View";
            els.derivedNav.appendChild(empty);
        } else {
            for (const d of derivedSources) {
                const btn = document.createElement("button");
                btn.className = "nav-item";
                btn.dataset.navKey = `views:${d.id}`;
                const paramNames = (d.parameters || []).map(p => `:${p.name}`).join(", ");
                btn.title = [d.description || d.sql || d.id, paramNames ? `Parameters: ${paramNames}` : ""].filter(Boolean).join(" · ");
                const matBadgeText = d.materialized
                    ? (d.editable && !d.readOnly ? "MAT·RW" : "MAT")
                    : "LIVE";
                const matBadgeCls = `ds-badge${d.materialized && d.editable && !d.readOnly ? " ok" : ""}`;
                const modeLabel = (d.definitionMode && d.definitionMode !== "SQL")
                    ? d.definitionMode
                    : (d.kind === "CROSS_SOURCE_SQL" ? "X-SQL" : "VIEW");
                const paramBadge = (d.parameters || []).length > 0 ? `<span class="ds-badge">PARAM</span>` : "";
                btn.innerHTML = `<span>${escapeHtml(d.id)}</span><span class="nav-item-badges">${paramBadge}<span class="${matBadgeCls}">${matBadgeText}</span><span class="col-type">${escapeHtml(modeLabel)}</span></span>`;
                btn.addEventListener("click", () => void openDerivedTable(d));
                els.derivedNav.appendChild(btn);
            }
        }
    }

    // 3c. Forms (forms/<id>)
    if (els.formsNav) {
        els.formsNav.innerHTML = "";
        const formsList = info.forms || [];
        if (formsList.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No forms — click + Form";
            els.formsNav.appendChild(empty);
        } else {
            for (const f of formsList) {
                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "nav-item";
                btn.dataset.navKey = `forms:${f.id}`;
                const isBound = Boolean(f.datasourceId && f.tableName);
                const isReadOnly = Boolean(f.readOnly);
                const hasCodeBehind = Boolean(f.codeBehind && f.codeBehind.enabled !== false && f.codeBehind.pluginName);
                const hasSubforms = Array.isArray(f.cells) && f.cells.some(c => c && (c.contentKind === "SUBFORM" || c.subform));
                const bindingHint = isBound ? `${f.datasourceId}.${f.tableName}` : "Unbound";
                btn.title = [
                    f.title || f.id,
                    f.description,
                    bindingHint,
                    hasCodeBehind ? `Code-Behind: ${f.codeBehind.pluginName}` : ""
                ].filter(Boolean).join(" · ");
                const badges = [];
                if (hasCodeBehind) badges.push(`<span class="ds-badge">CB</span>`);
                if (hasSubforms) badges.push(`<span class="ds-badge sys">SUB</span>`);
                if (isReadOnly) badges.push(`<span class="ds-badge ro">RO</span>`);
                if (!isBound) badges.push(`<span class="ds-badge off">UNBOUND</span>`);
                const badgesHtml = badges.length > 0 ? `<span class="nav-item-badges">${badges.join("")}</span>` : "";
                const displayText = f.title && f.title !== f.id ? f.title : f.id;
                btn.innerHTML = `<span class="nav-item-text">${escapeHtml(displayText)}</span>${badgesHtml}`;
                btn.addEventListener("click", () => void openFormView(f));
                els.formsNav.appendChild(btn);
            }
        }
    }

    // 4. Shared via ds:// Resources
    if (els.exposedResourcesNav) {
        els.exposedResourcesNav.innerHTML = "";
        const exposed = info.exposedResources || [];
        if (exposed.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "Nothing shared yet — click + Share";
            els.exposedResourcesNav.appendChild(empty);
        } else {
            for (const res of exposed) {
                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = `nav-item${res.enabled ? "" : " is-disabled"}`;
                btn.dataset.navKey = `exposed:${res.resourceName}:${res.resourceName}`;
                btn.dataset.resourceName = res.resourceName;
                btn.title = res.description
                    ? `${res.resourceUri} — ${res.description}`
                    : `${res.resourceUri} (${res.datasourceId})`;

                const modeText = `${res.sourceKind || "SQL"} · ${res.readOnly ? "RO" : "RW"}`;
                const statusBadge = res.enabled ? "" : `<span class="ds-badge ro">OFF</span>`;
                btn.innerHTML = `<span class="nav-item-label"><span class="status-dot ${res.enabled ? "on" : "off"}"></span><span class="nav-item-text">${escapeHtml(res.resourceName)}</span></span><span class="nav-item-badges">${statusBadge}<span class="col-type">${escapeHtml(modeText)}</span></span>`;
                btn.addEventListener("click", () => void openExposedResourceView(res));
                els.exposedResourcesNav.appendChild(btn);
            }
        }
    }

    // 5. Hosted REST Endpoints
    els.endpointsNav.innerHTML = "";
    const epBtn = document.createElement("button");
    epBtn.className = "nav-item";
    epBtn.dataset.navKey = "endpoints:cell:system:Endpoints";
    epBtn.innerHTML = `<span>Endpoints</span><span class="col-type">${(info.endpoints || []).length} routes</span>`;
    epBtn.addEventListener("click", () => openEndpointsGrid());
    els.endpointsNav.appendChild(epBtn);

    // 6. Git-as-a-Database
    els.gitNav.innerHTML = "";
    for (const repo of info.gitRepos || []) {
        const children = [];
        for (const vTable of ["Commits", "Branches", "Source_Files"]) {
            const btn = document.createElement("button");
            btn.className = "nav-item";
            btn.dataset.navKey = `git:${repo}:${vTable}`;
            btn.innerHTML = `<span>${vTable}</span><span class="col-type">GIT</span>`;
            btn.addEventListener("click", () => openGitTable(repo, vTable));
            children.push(btn);
        }
        els.gitNav.appendChild(buildCollapsibleNavGroup({
            groupKey: `git:${repo}`,
            titleText: `git:${repo}`,
            titleAttr: `git:${repo}`,
            children
        }));
    }

    // 7. Active Cell Logic Hooks
    els.hooksList.innerHTML = "";
    for (const hook of info.hooks || []) {
        const card = document.createElement("div");
        card.className = "hook-card";
        const shortHash = hook.gitCommitHash ? hook.gitCommitHash.slice(0, 8) : "HEAD";
        const runtimeLabel = hook.runtime || info.runtimeMode || "jvm-inprocess";
        card.innerHTML = `
            <div><strong>${escapeHtml(hook.pluginName)}</strong> <span class="ds-badge">${escapeHtml(runtimeLabel)}</span></div>
            <div>Target: <code>${escapeHtml(hook.datasourceId)}.${escapeHtml(hook.tableName)}${hook.columnName ? "." + escapeHtml(hook.columnName) : ""}</code></div>
            <div>Git: <code>${escapeHtml(hook.gitRepo || "-")}@${escapeHtml(shortHash)}</code></div>
        `;
        els.hooksList.appendChild(card);
    }

    // 8. System Datasources (cell:system, toggleable)
    if (els.systemNav) {
        els.systemNav.innerHTML = "";
        const sys = info.systemDatasource;
        if (sys) {
            const sysBadge = document.createElement("span");
            sysBadge.className = "ds-badge sys";
            sysBadge.textContent = "SYS";

            const children = [];
            for (const tableMeta of sys.tables || []) {
                const tableName = tableMeta.name;
                const isEndpointsTable = tableName === "Endpoints";
                const btn = document.createElement("button");
                btn.className = "nav-item";
                btn.dataset.navKey = isEndpointsTable
                    ? "endpoints:cell:system:Endpoints"
                    : `system:cell:system:${tableName}`;
                const badgeText = tableMeta.readOnly ? "SYS · RO" : "SYS";
                btn.innerHTML = `<span>${escapeHtml(tableName)}</span><span class="col-type">${badgeText}</span>`;
                btn.addEventListener("click", () => {
                    if (isEndpointsTable) {
                        void openEndpointsGrid();
                    } else {
                        void openSystemTable(tableName, tableMeta);
                    }
                });
                children.push(btn);
            }
            els.systemNav.appendChild(buildCollapsibleNavGroup({
                groupKey: "system:cell:system",
                titleText: sys.id || "cell:system",
                titleAttr: "Internal Cell system structures exposed as a datasource",
                badges: [sysBadge],
                children
            }));
        }
        syncSystemDatasourcesVisibility();
    }

    syncTreeSectionsVisibility();
    highlightActiveNav(false);
    if (typeof renderLocationDatalist === "function") {
        renderLocationDatalist(info);
    }
}

function syncSystemDatasourcesVisibility() {
    if (!els.systemNav) return;
    const visible = Boolean(state.showSystemDatasources);
    els.systemNav.classList.toggle("hidden", !visible);
    const systemSection = document.getElementById("system-section");
    if (systemSection) {
        systemSection.classList.toggle("is-collapsed", !visible);
        const sectionToggle = systemSection.querySelector(".nav-section-toggle");
        if (sectionToggle) {
            sectionToggle.setAttribute("aria-expanded", String(visible));
        }
    }
}

function highlightActiveNav(reveal = false) {
    const key = state.activeView
        ? (state.activeView.kind === "derived"
            ? `views:${state.activeView.id}`
            : (state.activeView.kind === "form"
                ? `forms:${state.activeView.id}`
                : `${state.activeView.kind}:${state.activeView.id}:${state.activeView.table}`))
        : "";
    let matchedBtn = null;
    document.querySelectorAll(".nav-item").forEach(btn => {
        const isActive = Boolean(key) && btn.dataset.navKey === key;
        btn.classList.toggle("active", isActive);
        if (isActive) {
            matchedBtn = btn;
        }
    });
    if (reveal && matchedBtn) {
        const groupEl = matchedBtn.closest(".tree-group[data-group-key]");
        if (groupEl && groupEl.classList.contains("is-collapsed")) {
            const gKey = groupEl.dataset.groupKey;
            setTreeGroupCollapsed(gKey, false);
            const gToggle = groupEl.querySelector(".nav-group-toggle");
            const gChildren = groupEl.querySelector(".nav-group-children");
            if (gToggle && gChildren) {
                applyTreeGroupState(groupEl, gToggle, gChildren, false);
            }
        }
        const sectionEl = matchedBtn.closest(".nav-section[data-section-key]");
        if (sectionEl && sectionEl.classList.contains("is-collapsed")) {
            const sKey = sectionEl.dataset.sectionKey;
            if (sKey) {
                setTreeSectionCollapsed(sKey, false);
            }
        }
    }
}

function canInsertOrDeleteRows() {
    if (!state.activeView) return false;
    if (state.activeView.kind === "sql") {
        const ds = (state.cellInfo?.datasources || []).find(d => d.id === state.activeView.id);
        if (ds && ds.readOnly) return false;
        return !(state.schema && String(state.schema.tableType || "").toUpperCase() === "VIEW");
    }
    if (state.activeView.kind === "derived") {
        const meta = state.activeView.meta;
        if (!meta || !meta.materialized || !meta.editable || meta.readOnly) return false;
        return Boolean(state.schema && Array.isArray(state.schema.primaryKeyColumns) && state.schema.primaryKeyColumns.length > 0);
    }
    if (state.activeView.kind === "rest") {
        return !state.activeView.meta?.readOnly;
    }
    if (state.activeView.kind === "ds" || state.activeView.kind === "prog") {
        if (state.activeView.meta?.readOnly) return false;
        if (state.schema && Array.isArray(state.schema.columns) && state.schema.columns.length > 0) {
            return state.schema.columns.some(c => c.editable);
        }
        return true;
    }
    if (state.activeView.kind === "file") {
        return !state.activeView.meta?.readOnly;
    }
    if (state.activeView.kind === "endpoints" || state.activeView.kind === "form-ds") {
        return true;
    }
    if (state.activeView.kind === "system") {
        if (state.activeView.meta?.readOnly) return false;
        if (state.schema && Array.isArray(state.schema.columns) && state.schema.columns.length > 0) {
            return state.schema.columns.some(c => c.editable);
        }
        return true;
    }
    return false;
}

function isTxtFileMeta(meta) {
    if (!meta) return false;
    return String(meta.format || meta.configuredFormat || "").toUpperCase() === "TXT";
}

function isTxtTextMode(meta) {
    return isTxtFileMeta(meta) && String(meta.txtMode || "ROWS").toUpperCase() === "TEXT";
}

function getEffectiveTxtViewMode() {
    if (!state.activeView || state.activeView.kind !== "file" || !isTxtFileMeta(state.activeView.meta)) {
        return null;
    }
    if (state.activeView.txtViewMode === "TEXT" || state.activeView.txtViewMode === "ROWS") {
        return state.activeView.txtViewMode;
    }
    return isTxtTextMode(state.activeView.meta) ? "TEXT" : "ROWS";
}

function isTxtEditorActive() {
    return getEffectiveTxtViewMode() === "TEXT";
}

function isTxtEditorDirty() {
    if (!isTxtEditorActive() || !els.txtEditorTextarea) return false;
    return els.txtEditorTextarea.value !== state.txtEditorOriginal;
}

function updateTxtEditorControls() {
    if (!els.txtEditorTextarea) return;
    const active = isTxtEditorActive();
    const ro = Boolean(state.txtEditorMeta?.readOnly ?? state.activeView?.meta?.readOnly);
    const current = els.txtEditorTextarea.value || "";
    const dirty = active && current !== state.txtEditorOriginal;
    els.txtEditorTextarea.readOnly = ro;
    if (els.txtEditorStats) {
        const lineCount = current.length === 0 ? 0 : current.split(/\r?\n/).length - (current.endsWith("\n") ? 1 : 0);
        const chars = current.length;
        els.txtEditorStats.textContent = `${lineCount} line${lineCount === 1 ? "" : "s"} · ${chars} chars${dirty ? " · Unsaved changes" : ""}`;
    }
    txtEditor.syncControls();
    updateCommitButton();
}

function canAddColumns() {
    if (isTxtEditorActive()) return false;
    const kind = state.activeView?.kind;
    return Boolean((kind === "sql" || kind === "file") && state.schema && state.schema.canAddColumns);
}

function updateContextualControls() {
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const isRest = state.activeView && state.activeView.kind === "rest";
    const isDs = Boolean(state.activeView && state.activeView.kind === "ds");
    const isProg = Boolean(state.activeView && state.activeView.kind === "prog");
    const isFile = Boolean(state.activeView && state.activeView.kind === "file");
    const isTxtFile = isFile && isTxtFileMeta(state.activeView?.meta);
    const txtMode = isTxtFile ? getEffectiveTxtViewMode() : null;
    const isTxtEditor = txtMode === "TEXT";
    const isDerived = Boolean(state.activeView && state.activeView.kind === "derived");
    const isForm = Boolean(state.activeView && state.activeView.kind === "form");
    const isGit = Boolean(state.activeView && state.activeView.kind === "git");
    const isExposed = Boolean(state.activeView && state.activeView.kind === "exposed");
    if (els.editRestBtn) {
        els.editRestBtn.classList.toggle("hidden", !(isRest || isRestOps));
    }
    if (els.refreshDsBtn) {
        els.refreshDsBtn.classList.toggle("hidden", !isDs);
    }
    if (els.editDsBtn) {
        els.editDsBtn.classList.toggle("hidden", !isDs);
    }
    if (els.editProgBtn) {
        els.editProgBtn.classList.toggle("hidden", !isProg);
    }
    if (els.txtViewModeToggle) {
        els.txtViewModeToggle.classList.toggle("hidden", !isTxtFile);
    }
    if (els.txtModeRowsBtn) {
        els.txtModeRowsBtn.classList.toggle("active", txtMode === "ROWS");
    }
    if (els.txtModeTextBtn) {
        els.txtModeTextBtn.classList.toggle("active", txtMode === "TEXT");
    }
    if (els.editFileBtn) {
        els.editFileBtn.classList.toggle("hidden", !isFile);
    }
    els.openapiBtn.classList.toggle("hidden", !isEndpoints);
    els.newEndpointBtn.classList.toggle("hidden", !isEndpoints);
    if (els.refreshDerivedBtn) {
        els.refreshDerivedBtn.classList.toggle("hidden", !isDerived);
    }
    if (els.editDerivedBtn) {
        els.editDerivedBtn.classList.toggle("hidden", !isDerived);
    }
    if (els.editFormBtn) {
        els.editFormBtn.classList.toggle("hidden", !isForm);
    }
    if (els.editGitBtn) {
        els.editGitBtn.classList.toggle("hidden", !isGit);
    }
    if (els.openExposedBtn) {
        els.openExposedBtn.classList.toggle("hidden", !isExposed);
    }
    if (els.editExposedBtn) {
        els.editExposedBtn.classList.toggle("hidden", !isExposed);
    }
    if (els.toggleExposedBtn) {
        els.toggleExposedBtn.classList.toggle("hidden", !isExposed);
        if (isExposed) {
            const enabled = state.activeView?.meta?.enabled !== false;
            els.toggleExposedBtn.textContent = enabled ? "Disable" : "Enable";
            els.toggleExposedBtn.title = enabled ? "Disable ds:// resource" : "Enable ds:// resource";
        }
    }
    if (els.deleteExposedBtn) {
        els.deleteExposedBtn.classList.toggle("hidden", !isExposed);
    }
    if (els.exposedResourceView) {
        els.exposedResourceView.classList.toggle("hidden", !isExposed);
    }
    if (els.formRuntimeView) {
        els.formRuntimeView.classList.toggle("hidden", !isForm);
    }
    if (els.txtEditorView) {
        els.txtEditorView.classList.toggle("hidden", !isTxtEditor);
    }
    if (els.gridContainer) {
        els.gridContainer.classList.toggle("hidden", isExposed || isTxtEditor || isForm);
    }
    if (els.gridBar && (isExposed || isTxtEditor || isForm)) {
        els.gridBar.classList.add("hidden");
    }
    if (els.createFormFromGridBtn) {
        const bindable = getActiveBindableTarget();
        els.createFormFromGridBtn.classList.toggle("hidden", !bindable || isTxtEditor);
    }
    if (els.paginationBar && (isExposed || isTxtEditor || isForm)) {
        els.paginationBar.classList.add("hidden");
    }
    if (els.refreshBtn) {
        els.refreshBtn.classList.toggle("hidden", isExposed || isForm);
    }
    if (els.commitBtn) {
        els.commitBtn.classList.toggle("hidden", isExposed || isForm);
    }
    const isSql = Boolean(state.activeView && state.activeView.kind === "sql");
    if (els.manageSchemaBtn) {
        els.manageSchemaBtn.classList.toggle("hidden", !(isSql && canAddColumns()));
    }
    if (els.sqlSessionBtn) {
        els.sqlSessionBtn.classList.toggle("hidden", !isSql);
    }
    els.addColumnBtn.classList.toggle("hidden", !canAddColumns());
    const showAddRow = canInsertOrDeleteRows();
    els.addRowBtn.classList.toggle("hidden", !showAddRow);
    els.addRowBtn.disabled = isTxtEditor;
    els.addRowBtn.title = isTxtEditor
        ? "Switch to Row View to insert rows"
        : "Insert a new row inline in the grid";
    updateCommitButton();

    if (els.shareActiveDsBtn) {
        const activeDs = getActiveDatasourceId();
        const showShare = Boolean(activeDs);
        els.shareActiveDsBtn.classList.toggle("hidden", !showShare);
        if (showShare) {
            const exposed = findExposedForDatasource(activeDs, state.activeView?.table);
            const activeExposed = exposed.find(r => r.enabled) || exposed[0] || null;
            els.shareActiveDsBtn.classList.toggle("is-shared", Boolean(activeExposed && activeExposed.enabled));
            if (activeExposed) {
                els.shareActiveDsBtn.innerHTML = `<span class="status-dot ${activeExposed.enabled ? "on" : "off"}"></span> Shared ds://`;
                els.shareActiveDsBtn.title = `Manage ${activeExposed.resourceUri}`;
            } else {
                els.shareActiveDsBtn.textContent = "Share ds://";
                els.shareActiveDsBtn.title = `Share ${activeDs} as a named ds:// URI resource`;
            }
        }
    }

    if (!isEndpoints && !isRestOps && !isRest) {
        els.tryDrawer.classList.add("hidden");
    }
}

function isPendingInsertDirty(pending) {
    return Boolean(pending && pending.touched && pending.touched.size > 0);
}

function getDirtyPendingInserts() {
    return state.pendingInserts.filter(isPendingInsertDirty);
}

function createBlankPendingInsert(schema = state.schema) {
    const values = {};
    for (const col of (schema?.columns || [])) {
        if (col.datasheetType === "BOOLEAN") {
            const def = String(col.defaultValue ?? "").trim().toLowerCase();
            values[col.name] = def === "true" || def === "1";
        } else if (col.datasheetType === "JSON") {
            values[col.name] = undefined;
        } else {
            values[col.name] = "";
        }
    }
    return {
        tempId: state.nextTempRowId++,
        values,
        touched: new Set()
    };
}

function canHaveTrailingBlankRow() {
    return Boolean(
        state.activeView &&
        state.schema &&
        canInsertOrDeleteRows() &&
        Array.isArray(state.schema.columns) &&
        state.schema.columns.length > 0
    );
}

function ensureTrailingBlankRow() {
    if (!canHaveTrailingBlankRow()) {
        state.pendingInserts = state.pendingInserts.filter(isPendingInsertDirty);
        return null;
    }
    const dirty = state.pendingInserts.filter(isPendingInsertDirty);
    const last = state.pendingInserts[state.pendingInserts.length - 1];
    if (last && !isPendingInsertDirty(last)) {
        state.pendingInserts = [...dirty, last];
        return last;
    }
    const blank = createBlankPendingInsert(state.schema);
    state.pendingInserts = [...dirty, blank];
    return blank;
}

function resetPendingChanges() {
    state.dirtyEdits.clear();
    state.pendingInserts = [];
    state.txtEditorOriginal = "";
    state.txtEditorMeta = null;
    txtEditor.clear();
    updateCommitButton();
}

function isServerPaginatedView() {
    if (isTxtEditorActive()) return false;
    return Boolean(state.activeView && (
        state.activeView.kind === "sql" ||
        state.activeView.kind === "derived" ||
        state.activeView.kind === "rest" ||
        state.activeView.kind === "ds" ||
        state.activeView.kind === "prog" ||
        state.activeView.kind === "file" ||
        state.activeView.kind === "form-ds" ||
        state.activeView.kind === "endpoints" ||
        state.activeView.kind === "system"
    ));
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
        params.set("sortBy", state.sortSpecs.map(s => s.col).join(","));
        params.set("sortDir", state.sortSpecs.map(s => s.dir.toUpperCase()).join(","));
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
    state.selectedRowPks.clear();
    if (els.gridContainer) {
        els.gridContainer.scrollTop = 0;
    }
}

function resetViewGridState() {
    state.sortSpecs = [];
    state.colFilters = {};
    state.globalFilter = "";
    state.showFilterRow = true;
    state.activeCell = null;
    state.selectedRowIdx = null;
    state.selectedRowPks.clear();
    resetPaginationState();
    els.gridSearchInput.value = "";
    updateFilterBarControls();
}

function fullViewStateKey(view = state.activeView) {
    if (!view) return null;
    const wsId = state.cellInfo?.activeDatasheet?.id || "default";
    return `${wsId}::${view.kind}:${view.id}:${view.table}`;
}

function saveCurrentViewState() {
    const key = fullViewStateKey(state.activeView);
    if (!key) return;
    state.viewStates[key] = {
        sortSpecs: Array.isArray(state.sortSpecs) ? state.sortSpecs.map(s => ({ ...s })) : [],
        colFilters: { ...(state.colFilters || {}) },
        globalFilter: state.globalFilter || "",
        showFilterRow: Boolean(state.showFilterRow),
        currentPageIndex: state.currentPageIndex || 1,
        currentCursor: state.currentCursor || null,
        scrollTop: els.gridContainer ? els.gridContainer.scrollTop : 0,
        scrollLeft: els.gridContainer ? els.gridContainer.scrollLeft : 0,
        activeCell: state.activeCell ? { ...state.activeCell } : null,
        selectedRowIdx: state.selectedRowIdx,
        selectedRowPks: Array.from(state.selectedRowPks.entries()),
        restParamValues: state.activeView?.kind === "rest" ? { ...(state.restParamValues || {}) } : null
    };
}

function restoreViewStateOrDefault(view = state.activeView) {
    const key = fullViewStateKey(view);
    const saved = key ? state.viewStates[key] : null;
    if (!saved) {
        resetViewGridState();
        return null;
    }
    state.sortSpecs = Array.isArray(saved.sortSpecs) ? saved.sortSpecs.map(s => ({ ...s })) : [];
    state.colFilters = { ...(saved.colFilters || {}) };
    state.globalFilter = saved.globalFilter || "";
    state.showFilterRow = saved.showFilterRow !== undefined ? Boolean(saved.showFilterRow) : true;
    state.pageInfo = null;
    state.currentPageIndex = Math.max(1, saved.currentPageIndex || 1);
    state.currentCursor = saved.currentCursor || null;
    state.loadingMore = false;
    state.virtualStart = 0;
    state.virtualEnd = 0;
    state.activeCell = saved.activeCell ? { ...saved.activeCell } : null;
    state.selectedRowIdx = saved.selectedRowIdx ?? null;
    state.selectedRowPks = new Map(Array.isArray(saved.selectedRowPks) ? saved.selectedRowPks : []);
    if (view?.kind === "rest" && saved.restParamValues) {
        state.restParamValues = { ...saved.restParamValues };
    }
    els.gridSearchInput.value = state.globalFilter;
    updateFilterBarControls();
    return { scrollTop: saved.scrollTop || 0, scrollLeft: saved.scrollLeft || 0 };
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

function createSubtitleUriChip(uri, titlePrefix = "Click to copy") {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "subtitle-uri-chip";
    btn.textContent = uri;
    btn.title = `${titlePrefix} ${uri}`;
    btn.addEventListener("click", async () => {
        await copyText(uri);
        btn.classList.add("copied");
        window.setTimeout(() => btn.classList.remove("copied"), 1200);
        showBanner("ok", `Copied ${uri}`);
    });
    return btn;
}

function updateActiveSubtitle() {
    if (!state.activeView || !state.cellInfo) return;
    const { kind, id, table, meta } = state.activeView;
    const pi = state.pageInfo;
    const countText = pi && pi.totalCount != null
        ? `${formatCount(pi.totalCount, pi.totalCountEstimated)} rows`
        : `${state.rows.length}${pi?.hasMore ? "+" : ""} rows`;

    els.gridSubtitle.innerHTML = "";
    const appendText = (text) => {
        const span = document.createElement("span");
        span.textContent = text;
        els.gridSubtitle.appendChild(span);
    };

    if (kind === "sql") {
        const exposed = findExposedForDatasource(id, table).find(r => r.enabled);
        const directUri = `ds://${state.cellInfo.cellId}/${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        appendText(`· ${countText}`);
        const ds = (state.cellInfo?.datasources || []).find(d => d.id === id);
        if (ds?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "derived") {
        const exposed = findExposedForDatasource("views", id).find(r => r.enabled);
        const directUri = `ds://${state.cellInfo.cellId}/views/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${id}` : directUri));
        appendText(`· ${countText}`);
        const modeBadge = document.createElement("span");
        modeBadge.className = "ds-badge";
        modeBadge.textContent = meta?.materialized ? "Materialized" : "Live Virtual";
        els.gridSubtitle.appendChild(modeBadge);
        const rwBadge = document.createElement("span");
        rwBadge.className = `ds-badge ${meta?.readOnly ? "ro" : "ok"}`;
        rwBadge.textContent = meta?.readOnly ? "Read-Only" : "Editable";
        els.gridSubtitle.appendChild(rwBadge);
    } else if (kind === "rest") {
        const exposed = findExposedForDatasource(`rest:${id}`, meta.name).find(r => r.enabled);
        const directUri = `ds://${state.cellInfo.cellId}/rest:${id}/${meta.name}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${meta.name}` : directUri));
        appendText(`· ${countText} (${meta.updateMethod || "PATCH"})`);
    } else if (kind === "rest-ops") {
        const directUri = `ds://${state.cellInfo.cellId}/rest:${id}/Operations`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        appendText(`· ${meta?.baseUrl || ""} · ${state.rows.length} callable operation(s) (${meta?.authType || "NONE"})`);
    } else if (kind === "ds") {
        const sourceUri = meta?.resourceUri || `ds://${id}/${table}`;
        appendText(`External ds:// from ${meta?.cellId || "peer"}`);
        els.gridSubtitle.appendChild(createSubtitleUriChip(sourceUri, "Copy source URI"));
        appendText(`· ${countText}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "prog") {
        const exposed = findExposedForDatasource(`prog:${id}`, table).find(r => r.enabled);
        const directUri = `ds://${state.cellInfo.cellId}/prog:${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        appendText(`· ${meta?.pluginName || "Plugin"} (${meta?.runtime || "jvm-inprocess"}) · ${countText}`);
        const rwBadge = document.createElement("span");
        rwBadge.className = `ds-badge ${meta?.readOnly ? "ro" : "ok"}`;
        rwBadge.textContent = meta?.readOnly ? "Read-Only" : "Update-able";
        els.gridSubtitle.appendChild(rwBadge);
    } else if (kind === "file") {
        const exposed = findExposedForDatasource(`file:${id}`, table).find(r => r.enabled);
        const directUri = `ds://${state.cellInfo.cellId}/file:${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        const fileCountText = isTxtEditorActive()
            ? (() => {
                const lc = state.txtEditorMeta?.lineCount ?? 0;
                return `${lc} ${lc === 1 ? "row" : "rows"}`;
            })()
            : countText;
        appendText(`· ${meta?.format || "FILE"} (${meta?.filePath || ""}) · ${fileCountText}`);
        const rwBadge = document.createElement("span");
        rwBadge.className = `ds-badge ${meta?.readOnly ? "ro" : "ok"}`;
        rwBadge.textContent = meta?.readOnly ? "Read-Only" : "Update-able";
        els.gridSubtitle.appendChild(rwBadge);
    } else if (kind === "endpoints") {
        const exposed = findExposedForDatasource("cell:system", "Endpoints").find(r => r.enabled);
        const directUri = `ds://${state.cellInfo.cellId}/cell:system/Endpoints`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/Endpoints` : directUri));
        appendText(`· ${countText} (hosted REST routes)`);
    } else if (kind === "system") {
        const exposed = findExposedForDatasource("cell:system", table).find(r => r.enabled);
        const directUri = `ds://${state.cellInfo.cellId}/cell:system/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        appendText(`· ${countText}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        } else {
            const sysBadge = document.createElement("span");
            sysBadge.className = "ds-badge sys";
            sysBadge.textContent = "System";
            els.gridSubtitle.appendChild(sysBadge);
        }
    } else if (kind === "git") {
        const exposed = findExposedForDatasource(`git:${id}`, table).find(r => r.enabled);
        const directUri = `ds://${state.cellInfo.cellId}/git:${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        appendText(`· Git-as-a-Database · ${state.rows.length} rows`);
    } else if (kind === "form") {
        const directUri = `ds://${state.cellInfo.cellId}/forms/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        const rCount = (meta?.rows || []).length;
        const cCount = (meta?.columns || []).length;
        const bindLabel = (meta?.datasourceId && meta?.tableName)
            ? `· ${meta.datasourceId} / ${meta.tableName}`
            : "· Unbound Form";
        appendText(`· ${rCount}×${cCount} Grid ${bindLabel}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
        if (String(meta?.datasourceId || "").toLowerCase() === "views" && meta?.tableName) {
            const vDef = (state.cellInfo?.derivedDatasources || []).find(
                d => String(d.id || "").toLowerCase() === String(meta.tableName).toLowerCase()
            );
            if (vDef && Array.isArray(vDef.parameters) && vDef.parameters.length > 0) {
                const pBadge = document.createElement("span");
                pBadge.className = "ds-badge";
                pBadge.textContent = "Parametric View";
                els.gridSubtitle.appendChild(pBadge);
            }
        }
        const enabledTargets = (meta?.writeTargets || []).filter(t => t && t.enabled !== false);
        if (enabledTargets.length > 0) {
            const wtBadge = document.createElement("span");
            wtBadge.className = "ds-badge ok";
            wtBadge.textContent = `${enabledTargets.length} Write Target${enabledTargets.length === 1 ? "" : "s"}`;
            els.gridSubtitle.appendChild(wtBadge);
        }
        if (meta?.codeBehind?.enabled && meta?.codeBehind?.pluginName) {
            const cbBadge = document.createElement("span");
            cbBadge.className = "ds-badge";
            cbBadge.textContent = `Code-Behind: ${meta.codeBehind.pluginName}`;
            els.gridSubtitle.appendChild(cbBadge);
        }
    } else if (kind === "form-ds") {
        const directUri = `ds://${state.cellInfo.cellId}/${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        appendText(`· Form Definition Datasource · ${countText}`);
    } else if (kind === "exposed") {
        const res = meta || {};
        const uri = res.resourceUri || `ds://${state.cellInfo.cellId}/resources/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(uri));
        appendText(`· ${res.datasourceId || ""} · ${res.sourceKind || "SQL"} · ${res.readOnly ? "RO" : "RW"}`);
        const statusBadge = document.createElement("span");
        statusBadge.className = `ds-badge ${res.enabled ? "ok" : "ro"}`;
        statusBadge.textContent = res.enabled ? "Active" : "Disabled";
        els.gridSubtitle.appendChild(statusBadge);
    }
    if (typeof syncLocationBar === "function") {
        syncLocationBar({ force: false });
    }
}

let pendingScrollRestoreRaf = null;

function applyRestoredScroll(restoreScroll) {
    if (pendingScrollRestoreRaf !== null) {
        window.cancelAnimationFrame(pendingScrollRestoreRaf);
        pendingScrollRestoreRaf = null;
    }
    if (!restoreScroll || !els.gridContainer) return;
    const targetTop = restoreScroll.scrollTop || 0;
    const targetLeft = restoreScroll.scrollLeft || 0;
    els.gridContainer.scrollTop = targetTop;
    els.gridContainer.scrollLeft = targetLeft;
    if (targetTop === 0 && targetLeft === 0) {
        return;
    }
    const appliedTop = els.gridContainer.scrollTop;
    const appliedLeft = els.gridContainer.scrollLeft;
    pendingScrollRestoreRaf = window.requestAnimationFrame(() => {
        pendingScrollRestoreRaf = null;
        if (!els.gridContainer) return;
        if (els.gridContainer.scrollTop === appliedTop) {
            els.gridContainer.scrollTop = targetTop;
        }
        if (els.gridContainer.scrollLeft === appliedLeft) {
            els.gridContainer.scrollLeft = targetLeft;
        }
    });
}

async function openSqlTable(datasourceId, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "sql",
        id: datasourceId,
        table: tableName,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll });
}

function extractSqlParamNamesClient(sql) {
    if (!sql || typeof sql !== "string") return [];
    const names = [];
    const seen = new Set();
    const n = sql.length;
    let i = 0;
    while (i < n) {
        const ch = sql[i];
        if (ch === "-" && i + 1 < n && sql[i + 1] === "-") {
            const nl = sql.indexOf("\n", i + 2);
            i = nl < 0 ? n : nl + 1;
            continue;
        }
        if (ch === "/" && i + 1 < n && sql[i + 1] === "*") {
            const end = sql.indexOf("*/", i + 2);
            i = end < 0 ? n : end + 2;
            continue;
        }
        if (ch === "'") {
            i++;
            while (i < n) {
                if (sql[i] === "'") {
                    if (i + 1 < n && sql[i + 1] === "'") { i += 2; }
                    else { i++; break; }
                } else { i++; }
            }
            continue;
        }
        if (ch === '"' || ch === "`" || ch === "[") {
            const close = ch === "[" ? "]" : ch;
            i++;
            while (i < n) {
                if (sql[i] === close) {
                    if (close === '"' && i + 1 < n && sql[i + 1] === '"') { i += 2; }
                    else { i++; break; }
                } else { i++; }
            }
            continue;
        }
        if (ch === ":" && i + 1 < n && sql[i + 1] === ":") {
            i += 2;
            continue;
        }
        if (ch === ":" && i + 1 < n && /[A-Za-z_]/.test(sql[i + 1])) {
            let j = i + 2;
            while (j < n && /[A-Za-z0-9_]/.test(sql[j])) j++;
            const name = sql.slice(i + 1, j);
            const lower = name.toLowerCase();
            if (!seen.has(lower)) {
                seen.add(lower);
                names.push(name);
            }
            i = j;
            continue;
        }
        i++;
    }
    return names;
}

function getEffectiveViewParameters(derivedSummary) {
    if (!derivedSummary) return [];
    const declared = Array.isArray(derivedSummary.parameters) ? derivedSummary.parameters : [];
    const seen = new Set(declared.map(p => String(p.name || "").toLowerCase()));
    const merged = [...declared];
    for (const name of extractSqlParamNamesClient(derivedSummary.sql || "")) {
        if (!seen.has(name.toLowerCase())) {
            seen.add(name.toLowerCase());
            merged.push({ name, type: "STRING", required: true });
        }
    }
    return merged;
}

function getEffectiveViewParamValues(viewId, params) {
    const stored = (viewId && state.viewParamValues[viewId]) ? state.viewParamValues[viewId] : {};
    const out = {};
    for (const p of params) {
        const key = p.name;
        if (stored[key] !== undefined && stored[key] !== null && String(stored[key]) !== "") {
            out[key] = String(stored[key]);
        } else if (p.defaultValue !== undefined && p.defaultValue !== null && String(p.defaultValue) !== "") {
            out[key] = String(p.defaultValue);
        } else {
            out[key] = "";
        }
    }
    return out;
}

function hasAllRequiredViewParams(params, values) {
    for (const p of params) {
        if (p.required === false) continue;
        const val = values ? values[p.name] : null;
        if (val == null || String(val).trim() === "") {
            return false;
        }
    }
    return true;
}

function buildViewParamQuerySuffix(viewId, params, hasExistingQuery = true) {
    if (!params || params.length === 0) return "";
    const vals = getEffectiveViewParamValues(viewId, params);
    const parts = [];
    for (const p of params) {
        const v = vals[p.name];
        if (v != null && String(v) !== "") {
            parts.push(`${encodeURIComponent(`param.${p.name}`)}=${encodeURIComponent(String(v))}`);
        }
    }
    if (parts.length === 0) return "";
    return (hasExistingQuery ? "&" : "?") + parts.join("&");
}

function renderViewParamsBar(derivedSummary) {
    const params = getEffectiveViewParameters(derivedSummary);
    if (params.length === 0) {
        els.paramsBar.classList.add("hidden");
        return;
    }
    const viewId = derivedSummary.id;
    const vals = getEffectiveViewParamValues(viewId, params);
    if (!state.viewParamValues[viewId]) {
        state.viewParamValues[viewId] = { ...vals };
    }
    els.paramsBar.classList.remove("hidden");
    els.paramsBar.innerHTML = "";

    const barLabel = document.createElement("span");
    barLabel.className = "params-bar-label";
    barLabel.textContent = "View Params:";
    els.paramsBar.appendChild(barLabel);

    for (const p of params) {
        const wrap = document.createElement("div");
        wrap.className = "param-field";
        const label = document.createElement("label");
        label.textContent = `${p.label || p.name}:`;
        const input = document.createElement("input");
        input.dataset.viewParam = p.name;
        input.value = vals[p.name] ?? "";
        input.placeholder = p.description || p.type || p.name;
        input.addEventListener("input", () => {
            if (!state.viewParamValues[viewId]) state.viewParamValues[viewId] = {};
            state.viewParamValues[viewId][p.name] = input.value;
        });
        input.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                void runActiveParameterizedView(derivedSummary);
            }
        });
        wrap.append(label, input);
        els.paramsBar.appendChild(wrap);
    }

    const runBtn = document.createElement("button");
    runBtn.type = "button";
    runBtn.id = "view-params-bar-run-btn";
    runBtn.className = "btn btn-primary";
    runBtn.textContent = "Run View";
    runBtn.addEventListener("click", () => void runActiveParameterizedView(derivedSummary));
    els.paramsBar.appendChild(runBtn);

    const promptBtn = document.createElement("button");
    promptBtn.type = "button";
    promptBtn.id = "view-params-bar-prompt-btn";
    promptBtn.className = "btn btn-secondary";
    promptBtn.textContent = "Parameters…";
    promptBtn.addEventListener("click", () => {
        openViewParamsModal(derivedSummary, { mode: "open" });
    });
    els.paramsBar.appendChild(promptBtn);
}

async function runActiveParameterizedView(derivedSummary, options = {}) {
    const params = getEffectiveViewParameters(derivedSummary);
    const vals = getEffectiveViewParamValues(derivedSummary.id, params);
    if (!hasAllRequiredViewParams(params, vals)) {
        openViewParamsModal(derivedSummary, { mode: "open", restoreScroll: options.restoreScroll || null });
        return false;
    }
    resetPaginationState();
    if (derivedSummary.materialized) {
        const ok = await refreshDerivedDatasource(derivedSummary.id, { paramValues: vals, quiet: true });
        if (!ok) return false;
    }
    return await reloadActiveViewRows({ restoreScroll: options.restoreScroll || null });
}

function setViewParamsError(msg = "") {
    if (!els.viewParamsError) return;
    if (!msg) {
        els.viewParamsError.textContent = "";
        els.viewParamsError.classList.add("hidden");
    } else {
        els.viewParamsError.textContent = msg;
        els.viewParamsError.classList.remove("hidden");
    }
}

function validateViewParamInput(param, rawStr) {
    const trimmed = rawStr == null ? "" : String(rawStr).trim();
    if (trimmed === "") {
        if (param.required !== false) {
            return `Parameter '${param.label || param.name}' is required.`;
        }
        return null;
    }
    const t = String(param.type || "STRING").toUpperCase();
    if (t === "INTEGER" && !/^-?\d+$/.test(trimmed)) {
        return `Parameter '${param.label || param.name}' must be an integer.`;
    }
    if (t === "DECIMAL" && !Number.isFinite(Number(trimmed))) {
        return `Parameter '${param.label || param.name}' must be a decimal number.`;
    }
    if (t === "BOOLEAN" && !["true", "false", "1", "0", "yes", "no"].includes(trimmed.toLowerCase())) {
        return `Parameter '${param.label || param.name}' must be true or false.`;
    }
    if (t === "UUID" && !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(trimmed)) {
        return `Parameter '${param.label || param.name}' must be a valid UUID.`;
    }
    return null;
}

function openViewParamsModal(derivedSummary, options = {}) {
    if (!els.viewParamsModal || !derivedSummary) return;
    const params = getEffectiveViewParameters(derivedSummary);
    const mode = options.mode || "open";
    const viewId = derivedSummary.id;
    const baseVals = getEffectiveViewParamValues(viewId, params);
    const initialVals = (options.initialValues && typeof options.initialValues === "object")
        ? { ...baseVals, ...options.initialValues }
        : baseVals;

    state.viewParamsPromptContext = {
        derivedSummary,
        params,
        mode,
        restoreScroll: options.restoreScroll || null,
        onConfirm: options.onConfirm || null
    };

    if (els.viewParamsTitle) {
        els.viewParamsTitle.textContent = options.title || (mode === "preview"
            ? `Preview Parameters · ${viewId}`
            : `Parameters · View ${viewId}`);
    }
    if (els.viewParamsDesc) {
        els.viewParamsDesc.textContent = derivedSummary.description || "";
        els.viewParamsDesc.classList.toggle("hidden", !derivedSummary.description);
    }
    if (els.viewParamsSubmit) {
        els.viewParamsSubmit.textContent = options.submitLabel || (mode === "preview" ? "Preview with Parameters" : "Run View");
    }
    setViewParamsError("");

    els.viewParamsFields.innerHTML = "";
    let firstInput = null;
    for (const p of params) {
        const field = document.createElement("div");
        field.className = "view-param-prompt-field";

        const header = document.createElement("div");
        header.className = "view-param-header";

        const labelEl = document.createElement("label");
        labelEl.className = "view-param-label-text";
        labelEl.htmlFor = `vp-input-${p.name}`;
        labelEl.textContent = p.label || p.name;
        header.appendChild(labelEl);

        const typeBadge = document.createElement("span");
        typeBadge.className = "ds-badge";
        typeBadge.textContent = p.type || "STRING";
        header.appendChild(typeBadge);

        field.appendChild(header);

        if (p.description) {
            const hint = document.createElement("div");
            hint.className = "form-hint";
            hint.textContent = p.description;
            field.appendChild(hint);
        }

        const t = String(p.type || "STRING").toUpperCase();
        let control;
        if (t === "BOOLEAN") {
            control = document.createElement("select");
            control.id = `vp-input-${p.name}`;
            for (const [val, text] of [["", "-- Select --"], ["true", "true"], ["false", "false"]]) {
                const opt = document.createElement("option");
                opt.value = val;
                opt.textContent = text;
                control.appendChild(opt);
            }
            control.value = initialVals[p.name] || "";
        } else if (t === "TEXT") {
            control = document.createElement("textarea");
            control.id = `vp-input-${p.name}`;
            control.rows = 3;
            control.value = initialVals[p.name] || "";
            control.placeholder = p.defaultValue ? `Default: ${p.defaultValue}` : `Enter ${p.label || p.name}`;
        } else {
            control = document.createElement("input");
            control.type = "text";
            control.id = `vp-input-${p.name}`;
            if (t === "INTEGER") control.inputMode = "numeric";
            else if (t === "DECIMAL") control.inputMode = "decimal";
            else if (t === "UUID") control.spellcheck = false;
            control.value = initialVals[p.name] || "";
            control.placeholder = p.defaultValue ? `Default: ${p.defaultValue}` : `Enter ${p.label || p.name}`;
            control.addEventListener("keydown", (e) => {
                if (e.key === "Enter") {
                    e.preventDefault();
                    void submitViewParamsModal();
                }
            });
        }
        control.dataset.paramName = p.name;
        if (!firstInput) firstInput = control;
        field.appendChild(control);
        els.viewParamsFields.appendChild(field);
    }

    els.viewParamsModal.classList.remove("hidden");
    if (firstInput) {
        firstInput.focus();
        if (typeof firstInput.select === "function") {
            firstInput.select();
        }
    }
}

function closeViewParamsModal(submitted = false) {
    if (!els.viewParamsModal) return;
    const ctx = state.viewParamsPromptContext;
    els.viewParamsModal.classList.add("hidden");
    state.viewParamsPromptContext = null;
    if (!submitted && ctx && ctx.mode === "open" && state.activeView?.kind === "derived" && state.activeView.id === ctx.derivedSummary.id && !state.schema) {
        els.gridTitle.textContent = `View: ${ctx.derivedSummary.id}`;
        updateActiveSubtitle();
        renderPluginStrip([]);
        state.rows = [];
        state.pageInfo = null;
        els.gridBar.classList.remove("hidden");
        els.gridHead.innerHTML = "";
        els.gridBody.innerHTML = `<tr class="grid-empty-row"><td>Enter parameter values above and click Run View.</td></tr>`;
        els.paginationBar.classList.add("hidden");
    }
}

async function submitViewParamsModal() {
    const ctx = state.viewParamsPromptContext;
    if (!ctx) return;
    const { derivedSummary, params, mode, restoreScroll, onConfirm } = ctx;
    const values = {};
    for (const p of params) {
        const el = els.viewParamsFields.querySelector(`[data-param-name="${CSS.escape(p.name)}"]`);
        const raw = el ? el.value : "";
        const err = validateViewParamInput(p, raw);
        if (err) {
            setViewParamsError(err);
            el?.focus();
            return;
        }
        values[p.name] = raw;
    }

    state.viewParamValues[derivedSummary.id] = { ...values };
    closeViewParamsModal(true);

    if (typeof onConfirm === "function") {
        await onConfirm(values);
        return;
    }

    if (mode === "refresh") {
        await refreshDerivedDatasource(derivedSummary.id, { paramValues: values });
        return;
    }

    renderViewParamsBar(derivedSummary);
    if (derivedSummary.materialized) {
        const ok = await refreshDerivedDatasource(derivedSummary.id, { paramValues: values, quiet: true });
        if (!ok) return;
    }
    await reloadActiveViewRows({ restoreScroll });
}

async function openDerivedTable(derivedSummary, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "derived",
        id: derivedSummary.id,
        table: derivedSummary.id,
        meta: derivedSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();

    const params = getEffectiveViewParameters(derivedSummary);
    if (params.length > 0) {
        if (options.queryParams && typeof options.queryParams === "object") {
            const existing = state.viewParamValues[derivedSummary.id] || {};
            state.viewParamValues[derivedSummary.id] = { ...existing, ...options.queryParams };
        }
        renderViewParamsBar(derivedSummary);
        const vals = getEffectiveViewParamValues(derivedSummary.id, params);
        const suppliedAllRequiredViaUri = Boolean(
            options.queryParams
            && Object.keys(options.queryParams).length > 0
            && hasAllRequiredViewParams(params, vals)
        );
        if (suppliedAllRequiredViaUri) {
            if (derivedSummary.materialized) {
                await refreshDerivedDatasource(derivedSummary.id, { paramValues: vals, quiet: true });
            }
            return reloadActiveViewRows({ restoreScroll });
        }
        openViewParamsModal(derivedSummary, { mode: "open", restoreScroll });
        return true;
    }

    els.paramsBar.classList.add("hidden");
    return reloadActiveViewRows({ restoreScroll });
}

async function openRestResource(restId, resourceMeta, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "rest",
        id: restId,
        table: resourceMeta.name,
        meta: resourceMeta,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();

    return reloadActiveViewRows({ restoreScroll });
}

async function openDsTable(dsSummary, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "ds",
        id: dsSummary.id,
        table: tableName,
        meta: dsSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll });
}

async function openProgTable(progSummary, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "prog",
        id: progSummary.id,
        table: tableName,
        meta: progSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll });
}

async function openFileTable(fileSummary, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "file",
        id: fileSummary.id,
        table: tableName,
        meta: fileSummary,
        txtViewMode: isTxtFileMeta(fileSummary)
            ? (options.txtViewMode || (isTxtTextMode(fileSummary) ? "TEXT" : "ROWS"))
            : null,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll });
}

function renderExposedResourceView(res) {
    if (!res) return;
    els.gridTitle.textContent = `Shared ds:// · ${res.resourceName}`;
    if (els.exposedDetailDot) {
        els.exposedDetailDot.className = `status-dot ${res.enabled ? "on" : "off"}`;
    }
    if (els.exposedDetailName) {
        els.exposedDetailName.textContent = res.resourceName;
    }
    if (els.exposedDetailDesc) {
        els.exposedDetailDesc.textContent = res.description || "No description provided.";
    }
    if (els.exposedDetailBadges) {
        els.exposedDetailBadges.innerHTML = "";
        const kindBadge = document.createElement("span");
        kindBadge.className = "ds-badge";
        kindBadge.textContent = `${res.sourceKind || "SQL"} · ${res.readOnly ? "RO" : "RW"}`;
        els.exposedDetailBadges.appendChild(kindBadge);

        const statusBadge = document.createElement("span");
        statusBadge.className = `ds-badge ${res.enabled ? "ok" : "ro"}`;
        statusBadge.textContent = res.enabled ? "Active" : "Disabled";
        els.exposedDetailBadges.appendChild(statusBadge);
    }
    if (els.exposedDetailUri) {
        els.exposedDetailUri.textContent = res.resourceUri || "";
    }
    if (els.exposedDetailSource) {
        els.exposedDetailSource.textContent = res.datasourceId || "-";
    }
    if (els.exposedDetailMode) {
        els.exposedDetailMode.textContent = res.readOnly ? "Read-Only" : "Read & Write";
    }
    if (els.exposedDetailQuery) {
        els.exposedDetailQuery.textContent = res.allowQuery ? "Allowed" : "Disabled";
    }
    if (els.exposedDetailStatus) {
        els.exposedDetailStatus.textContent = res.enabled ? "Active (discoverable & addressable)" : "Disabled";
    }
    if (els.exposedDetailTablesLabel) {
        const hasSubset = Array.isArray(res.includedTables) && res.includedTables.length > 0;
        els.exposedDetailTablesLabel.textContent = hasSubset
            ? "Included Tables"
            : "Included Tables (All tables in datasource)";
    }
    if (els.exposedDetailTables) {
        els.exposedDetailTables.innerHTML = "";
        const tables = (Array.isArray(res.includedTables) && res.includedTables.length > 0)
            ? res.includedTables
            : (Array.isArray(res.tables) ? res.tables : []);
        if (tables.length === 0) {
            const hint = document.createElement("span");
            hint.className = "form-hint";
            hint.textContent = `No tables available in ${res.datasourceId || "datasource"}.`;
            els.exposedDetailTables.appendChild(hint);
        } else {
            for (const table of tables) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "table-chip";
                chip.textContent = table;
                chip.title = `Open ${res.resourceUri}/${table}`;
                chip.addEventListener("click", () => {
                    if (typeof navigateToDsUri === "function") {
                        void navigateToDsUri(`${res.resourceUri}/${table}`);
                    }
                });
                els.exposedDetailTables.appendChild(chip);
            }
        }
    }
}

async function openExposedResourceView(resourceSummary, options = {}) {
    if (!resourceSummary) return false;
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "exposed",
        id: resourceSummary.resourceName,
        table: resourceSummary.resourceName,
        meta: resourceSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    state.pageInfo = null;
    resetPendingChanges();
    resetViewGridState();
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.gridBar.classList.add("hidden");
    els.paginationBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    renderExposedResourceView(resourceSummary);
    updateActiveSubtitle();
    return true;
}

async function openFormView(formSummary, options = {}) {
    if (!formSummary) return false;
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "form",
        id: formSummary.id,
        table: formSummary.id,
        meta: formSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    state.pageInfo = null;
    resetPendingChanges();
    resetViewGridState();
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.gridBar.classList.add("hidden");
    els.paginationBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    els.gridTitle.textContent = formSummary.title && formSummary.title !== formSummary.id
        ? `Form: ${formSummary.title} (${formSummary.id})`
        : `Form: ${formSummary.id}`;
    updateActiveSubtitle();
    await formsController.renderRuntimeView(formSummary, options);
    return true;
}

async function openFormDatasourceTable(dsId, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "form-ds",
        id: dsId,
        table: tableName,
        meta: null,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");
    return reloadActiveViewRows({ restoreScroll });
}

async function reloadActiveViewRows(options = {}) {
    if (!state.activeView) return false;
    const { kind, id, table, meta } = state.activeView;
    const { cursor = state.currentCursor, preserveSchema = false, preserveFilterFocus = false, restoreScroll = null, preserveScroll = false, skipIfEditing = false } = options;
    const isEditingBlocked = () => skipIfEditing && (state.dirtyEdits.size > 0 || getDirtyPendingInserts().length > 0 || Boolean(state.activeLookupDropdown) || isTxtEditorDirty() || formsController.isRuntimeDirty());
    if (isEditingBlocked()) return false;
    const renderAndRestore = (useFilterBody = false) => {
        const scrollTarget = restoreScroll || (preserveScroll && els.gridContainer
            ? { scrollTop: els.gridContainer.scrollTop, scrollLeft: els.gridContainer.scrollLeft }
            : null);
        if (useFilterBody) {
            renderGridBody();
        } else {
            renderGrid();
        }
        updatePaginationBar();
        applyRestoredScroll(scrollTarget);
    };
    if (!preserveSchema) {
        state.lookupOptionsCache = {};
    }
    const reqSeq = ++state.fetchSeq;
    const retryAction = () => reloadActiveViewRows(options);
    const reqMeta = (label) => ({ actionLabel: label, retryFn: retryAction, isMutation: false });

    if (kind === "sql") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load ${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for ${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                showBanner("error", `Failed to load SQL table: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "derived") {
        const viewParams = getEffectiveViewParameters(meta);
        if (viewParams.length > 0) {
            renderViewParamsBar(meta);
            const vals = getEffectiveViewParamValues(id, viewParams);
            if (!hasAllRequiredViewParams(viewParams, vals)) {
                openViewParamsModal(meta, { mode: "open", restoreScroll });
                return false;
            }
        }
        const qs = buildServerRowsQuery(cursor, true);
        const paramRowsSuffix = buildViewParamQuerySuffix(id, viewParams, Boolean(qs));
        const paramSchemaSuffix = buildViewParamQuerySuffix(id, viewParams, false);
        const rowsPromise = apiJson(`/api/v1/views/${encodeURIComponent(id)}/rows${qs}${paramRowsSuffix}`, reqMeta(`Load view ${id}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/views/${encodeURIComponent(id)}/schema${paramSchemaSuffix}`, reqMeta(`Load schema for view ${id}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (rowsRes.status === 400 && rowsRes.data?.code === "MISSING_VIEW_PARAMETERS") {
                openViewParamsModal(meta, { mode: "open", restoreScroll });
                return false;
            }
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                showBanner("error", `Failed to load view: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `View: ${id}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "ds") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/ds/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load ds:${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/ds/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for ds:${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                showBanner("error", `Failed to load ds:// resource: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `ds:${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "prog") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/programmatic/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load prog:${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/programmatic/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for prog:${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                showBanner("error", `Failed to load programmatic datasource: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `prog:${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "file") {
        if (isTxtEditorActive()) {
            const textRes = await apiJson(`/api/v1/files/${encodeURIComponent(id)}/text`, reqMeta(`Load text for file:${id}`));
            if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;
            if (!textRes.ok) {
                if (!textRes.networkError) {
                    showBanner("error", `Failed to load text file: ${formatApiErrorMessage(textRes.data, textRes.status)}`);
                }
                return false;
            }
            const content = typeof textRes.data?.content === "string" ? textRes.data.content : "";
            state.schema = null;
            state.rows = [];
            state.pageInfo = null;
            state.txtEditorOriginal = content;
            state.txtEditorMeta = textRes.data;
            if (els.txtEditorPath) {
                els.txtEditorPath.textContent = `${textRes.data?.filePath || meta?.filePath || ""} (${textRes.data?.charset || "UTF-8"})`;
            }
            els.gridTitle.textContent = `file:${id} / ${table}`;
            els.pluginStrip.classList.add("hidden");
            updateContextualControls();
            updateActiveSubtitle();
            txtEditor.load(content);
            updateTxtEditorControls();
            return true;
        }
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load file:${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for file:${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                showBanner("error", `Failed to load file datasource: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `file:${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "rest") {
        const qs = buildServerRowsQuery(cursor, true, meta);
        const rowsPromise = apiJson(`/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/rows${qs}`, reqMeta(`Load rest:${id} / ${meta.name}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/schema`, reqMeta(`Load schema for rest:${id} / ${meta.name}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                showBanner("error", `Failed to load REST resource: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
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
        applyRestoredScroll(restoreScroll);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "endpoints") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/system/tables/Endpoints/rows${qs}`, reqMeta("Load Hosted Endpoints"));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson("/api/v1/system/tables/Endpoints/schema", reqMeta("Load Endpoints schema"));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                showBanner("error", `Failed to load Hosted Endpoints grid: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = "cell:system / Endpoints";
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "system") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/system/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load cell:system / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/system/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for cell:system / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                showBanner("error", `Failed to load system table: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `cell:system / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "git") {
        const endpointMap = {
            Commits: "commits",
            Branches: "branches",
            Source_Files: "files"
        };
        const [schemaRes, rowsRes] = await Promise.all([
            apiJson(`/api/v1/logic/repos/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load git:${id} / ${table}`)),
            apiJson(`/api/v1/logic/repos/${encodeURIComponent(id)}/${endpointMap[table]}`, reqMeta(`Load git:${id} / ${table}`))
        ]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                showBanner("error", `Failed to load Git virtual table: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        state.pageInfo = null;
        els.gridTitle.textContent = `git:${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip([]);
        renderAndRestore(false);
        return true;
    } else if (kind === "rest-ops") {
        updateActiveSubtitle();
        state.pageInfo = null;
        renderAndRestore(false);
        return true;
    } else if (kind === "form") {
        const latest = (state.cellInfo?.forms || []).find(
            f => String(f.id || "").toLowerCase() === String(id || "").toLowerCase()
        ) || meta;
        if (latest) {
            state.activeView.meta = latest;
            els.gridTitle.textContent = latest.title && latest.title !== latest.id
                ? `Form: ${latest.title} (${latest.id})`
                : `Form: ${latest.id}`;
            updateActiveSubtitle();
            await formsController.renderRuntimeView(latest);
        }
        return true;
    } else if (kind === "form-ds") {
        const qs = buildServerRowsQuery(cursor, true);
        const isCatalog = String(id).toLowerCase() === "forms";
        const basePath = isCatalog
            ? `/api/v1/forms/tables/${encodeURIComponent(table)}`
            : `/api/v1/forms/${encodeURIComponent(String(id).slice(5))}/tables/${encodeURIComponent(table)}`;
        const rowsPromise = apiJson(`${basePath}/rows${qs}`, reqMeta(`Load ${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`${basePath}/schema`, reqMeta(`Load schema for ${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;
        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                showBanner("error", `Failed to load form datasource: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            }
            return false;
        }
        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "exposed") {
        const latest = (state.cellInfo?.exposedResources || []).find(
            r => String(r.resourceName || "").toLowerCase() === String(id || "").toLowerCase()
        ) || meta;
        if (latest) {
            state.activeView.meta = latest;
            renderExposedResourceView(latest);
        }
        updateActiveSubtitle();
        return true;
    }
    return false;
}

async function navigatePage(direction) {
    if (!isServerPaginatedView() || state.paginationMode !== "pages") return;
    const pi = state.pageInfo;
    const prevPageIndex = state.currentPageIndex;
    const prevCursor = state.currentCursor;
    let nextPageIndex = prevPageIndex;
    let nextCursor = prevCursor;

    if (direction === "first") {
        nextPageIndex = 1;
        nextCursor = null;
    } else if (direction === "next") {
        if (!pi?.hasMore || !pi.nextCursor) return;
        nextPageIndex = prevPageIndex + 1;
        nextCursor = pi.nextCursor;
    } else if (direction === "prev") {
        if (!pi?.hasPrev || !pi.prevCursor) return;
        nextPageIndex = Math.max(1, prevPageIndex - 1);
        nextCursor = pi.prevCursor;
    }

    state.currentPageIndex = nextPageIndex;
    state.currentCursor = nextCursor;
    const loaded = await reloadActiveViewRows({ cursor: nextCursor, preserveSchema: true });
    if (!loaded) {
        state.currentPageIndex = prevPageIndex;
        state.currentCursor = prevCursor;
        if (connectionState.disconnected) {
            connectionState.pendingRetryFn = () => navigatePage(direction);
        }
        return;
    }
    state.activeCell = null;
    state.selectedRowIdx = null;
    if (els.gridContainer) {
        els.gridContainer.scrollTop = 0;
    }
}

async function loadNextInfiniteChunk() {
    if (!isServerPaginatedView() || state.paginationMode !== "infinite") return;
    if (isConnectionModalOpen()) return;
    if (state.loadingMore || !state.pageInfo?.hasMore || !state.pageInfo?.nextCursor) return;

    const { kind, id, table, meta } = state.activeView;
    const reqSeq = state.fetchSeq;
    const prevTotal = state.pageInfo.totalCount;
    const prevEstimated = state.pageInfo.totalCountEstimated;
    state.loadingMore = true;
    updatePaginationBar();

    try {
        const qs = buildServerRowsQuery(state.pageInfo.nextCursor, false, kind === "rest" ? meta : null);
        let url;
        if (kind === "sql") {
            url = `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "derived") {
            url = `/api/v1/views/${encodeURIComponent(id)}/rows${qs}`;
        } else if (kind === "ds") {
            url = `/api/v1/ds/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "prog") {
            url = `/api/v1/programmatic/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "file") {
            url = `/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "form-ds") {
            url = String(id).toLowerCase() === "forms"
                ? `/api/v1/forms/tables/${encodeURIComponent(table)}/rows${qs}`
                : `/api/v1/forms/${encodeURIComponent(String(id).slice(5))}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "endpoints" || kind === "system") {
            url = `/api/v1/system/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else {
            url = `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/rows${qs}`;
        }
        const rowsRes = await apiJson(url, {
            actionLabel: `Load more rows for ${table}`,
            retryFn: () => loadNextInfiniteChunk(),
            isMutation: false
        });
        if (reqSeq !== state.fetchSeq) return;

        if (!rowsRes.ok) {
            if (!rowsRes.networkError) {
                showBanner("error", `Failed to load next chunk: ${rowsRes.data?.error || rowsRes.status}`);
            }
            return;
        }
        const nextRows = rowsRes.data.rows || [];
        if (nextRows.length > 0) {
            state.rows = state.rows.concat(nextRows);
            if (kind === "file") {
                registerFileRowKeys(nextRows, rowsRes.data.rowKeys, true);
            }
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

function openRestOperationsGrid(restSource, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "rest-ops",
        id: restSource.id,
        table: "Operations",
        meta: restSource,
        displayUri: options.displayUri || null
    };
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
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
    updateActiveSubtitle();
    renderPluginStrip([]);
    renderGrid();
    updatePaginationBar();
    applyRestoredScroll(restoreScroll);
    return true;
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
        const lkp = typeof findColumnLookup === "function" ? findColumnLookup(qp.name) : null;
        if (lkp && typeof attachDatalistForLookup === "function") {
            attachDatalistForLookup(input, qp.name, lkp, `rest-param-${qp.name}`);
        }
        input.addEventListener("input", () => {
            state.restParamValues[qp.name] = input.value;
        });
        input.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                resetPaginationState();
                void reloadActiveViewRows({ preserveSchema: true });
            }
        });
        wrap.appendChild(label);
        wrap.appendChild(input);
        els.paramsBar.appendChild(wrap);
    }

    if (queryParams.length > 0) {
        const runBtn = document.createElement("button");
        runBtn.className = "btn btn-secondary";
        runBtn.textContent = "Query REST";
        runBtn.addEventListener("click", () => {
            resetPaginationState();
            void reloadActiveViewRows({ preserveSchema: true });
        });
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

async function openEndpointsGrid(options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "endpoints",
        id: "cell:system",
        table: "Endpoints",
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll });
}

async function openSystemTable(tableName, tableMeta = null, options = {}) {
    if (tableName === "Endpoints") {
        return await openEndpointsGrid(options);
    }
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    const resolvedMeta = tableMeta
        || (state.cellInfo?.systemDatasource?.tables || []).find(t => t.name === tableName)
        || { name: tableName, readOnly: false };
    state.activeView = {
        kind: "system",
        id: "cell:system",
        table: tableName,
        meta: resolvedMeta,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll });
}

async function openGitTable(repoName, virtualTable, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "git",
        id: repoName,
        table: virtualTable,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll });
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
    if (!state.activeView) return false;
    if (state.activeView.kind === "sql") {
        const ds = (state.cellInfo?.datasources || []).find(d => d.id === state.activeView.id);
        return !(ds && ds.readOnly);
    }
    if (state.activeView.kind === "derived") {
        const meta = state.activeView.meta;
        return Boolean(meta && meta.materialized && meta.editable && !meta.readOnly);
    }
    return (
        state.activeView.kind === "rest" ||
        (state.activeView.kind === "ds" && !state.activeView.meta?.readOnly) ||
        (state.activeView.kind === "prog" && !state.activeView.meta?.readOnly) ||
        (state.activeView.kind === "file" && !state.activeView.meta?.readOnly) ||
        state.activeView.kind === "endpoints" ||
        state.activeView.kind === "form-ds" ||
        (state.activeView.kind === "system" && !state.activeView.meta?.readOnly)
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
    if (col.datasheetType === "UUID") return 285;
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

function getOrderedColumns(schema = state.schema) {
    const cols = Array.isArray(schema?.columns) ? schema.columns : [];
    const key = activeViewKey();
    const savedOrder = key ? state.colOrders[key] : null;
    if (!Array.isArray(savedOrder) || savedOrder.length === 0) {
        return cols;
    }
    const byName = new Map(cols.map(c => [c.name, c]));
    const ordered = [];
    const seen = new Set();
    for (const name of savedOrder) {
        const col = byName.get(name);
        if (col && !seen.has(name)) {
            ordered.push(col);
            seen.add(name);
        }
    }
    for (const col of cols) {
        if (!seen.has(col.name)) {
            ordered.push(col);
            seen.add(col.name);
        }
    }
    return ordered;
}

function arrangeColumnsBySortPrecedence() {
    if (!state.schema || !Array.isArray(state.schema.columns) || state.sortSpecs.length <= 1) {
        return;
    }
    const key = activeViewKey();
    if (!key) return;
    const currentOrdered = getOrderedColumns(state.schema);
    const currentNames = new Set(currentOrdered.map(c => c.name));
    const sortedNames = state.sortSpecs
        .map(s => s.col)
        .filter(name => currentNames.has(name));
    const sortedSet = new Set(sortedNames);
    const remainingNames = currentOrdered
        .filter(c => !sortedSet.has(c.name))
        .map(c => c.name);
    state.colOrders[key] = [...sortedNames, ...remainingNames];
    renderGrid();
    if (els.gridContainer) {
        els.gridContainer.scrollLeft = 0;
    }
}

function registerFileRowKeys(rows, rowKeys, append = false) {
    if (!append || !(state.fileRowKeyMap instanceof WeakMap)) {
        state.fileRowKeyMap = new WeakMap();
    }
    if (!Array.isArray(rows) || !Array.isArray(rowKeys)) return;
    for (let i = 0; i < rows.length; i++) {
        if (rows[i] && rowKeys[i] != null) {
            state.fileRowKeyMap.set(rows[i], String(rowKeys[i]));
        }
    }
}

function getRowKey(row, schema = state.schema) {
    if (!row) return null;
    const pkCol = (schema?.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;
    if (pkCol) {
        return row[pkCol] ?? null;
    }
    if (state.activeView?.kind === "file" && state.fileRowKeyMap instanceof WeakMap) {
        const mapped = state.fileRowKeyMap.get(row);
        if (mapped != null) return mapped;
    }
    return null;
}

function hasRowIdentity(schema = state.schema) {
    const pkCol = (schema?.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;
    return Boolean(pkCol || state.activeView?.kind === "file");
}

function getEffectiveCellValue(row, colName) {
    const pkVal = getRowKey(row);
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
    } else if (col.datasheetType === "UUID") {
        cmp = valueToFilterString(a).toLowerCase().localeCompare(valueToFilterString(b).toLowerCase());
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

function toggleColumnSort(colName) {
    const idx = state.sortSpecs.findIndex(s => s.col === colName);
    if (idx === -1) {
        state.sortSpecs.push({ col: colName, dir: "asc" });
    } else if (state.sortSpecs[idx].dir === "asc") {
        state.sortSpecs[idx].dir = "desc";
    } else {
        state.sortSpecs.splice(idx, 1);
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
    if (els.arrangeSortColsBtn) {
        const canArrange = state.sortSpecs.length > 1 && (state.schema?.columns?.length || 0) > 1;
        els.arrangeSortColsBtn.disabled = !canArrange;
    }
}

function canMultiSelectRows() {
    return Boolean(state.activeView && state.schema && canInsertOrDeleteRows() && hasRowIdentity(state.schema));
}

function pruneSelectedRowPks(visibleRows) {
    if (!canMultiSelectRows()) {
        state.selectedRowPks.clear();
        return;
    }
    const visibleKeys = new Set();
    for (const row of visibleRows) {
        const pkVal = getRowKey(row);
        if (pkVal != null) {
            visibleKeys.add(String(pkVal));
        }
    }
    for (const key of state.selectedRowPks.keys()) {
        if (!visibleKeys.has(key)) {
            state.selectedRowPks.delete(key);
        }
    }
}

function updateRowSelectionControls(visibleRows = getProcessedRows()) {
    if (!els.rowSelectionControls) return;
    const enabled = canMultiSelectRows();
    els.rowSelectionControls.classList.toggle("hidden", !enabled);
    if (!enabled) return;

    const selectableCount = visibleRows.reduce((acc, row) => acc + (getRowKey(row) != null ? 1 : 0), 0);
    const selectedCount = state.selectedRowPks.size;

    if (els.selectAllRowsBtn) {
        els.selectAllRowsBtn.disabled = selectableCount === 0 || selectedCount >= selectableCount;
    }
    if (els.clearSelectedRowsBtn) {
        els.clearSelectedRowsBtn.disabled = selectedCount === 0;
    }
    if (els.deleteSelectedBtn) {
        els.deleteSelectedBtn.disabled = selectedCount === 0;
        els.deleteSelectedBtn.textContent = selectedCount > 0
            ? `Delete selected (${selectedCount})`
            : "Delete selected";
    }
}

function selectAllVisibleRows() {
    if (!canMultiSelectRows()) return;
    const visibleRows = getProcessedRows();
    for (const row of visibleRows) {
        const pkVal = getRowKey(row);
        if (pkVal != null) {
            state.selectedRowPks.set(String(pkVal), pkVal);
        }
    }
    els.gridBody.querySelectorAll("tr[data-pk-key]").forEach(tr => {
        tr.classList.add("row-multi-selected");
        const cb = tr.querySelector("input.row-select-cb");
        if (cb) cb.checked = true;
    });
    updateRowSelectionControls(visibleRows);
}

function clearSelectedRows() {
    state.selectedRowPks.clear();
    els.gridBody.querySelectorAll("tr.row-multi-selected").forEach(tr => tr.classList.remove("row-multi-selected"));
    els.gridBody.querySelectorAll("input.row-select-cb").forEach(cb => {
        cb.checked = false;
    });
    updateRowSelectionControls();
}

function clearAllFilters() {
    state.globalFilter = "";
    state.colFilters = {};
    state.sortSpecs = [];
    state.selectedRowIdx = null;
    state.activeCell = null;
    const key = fullViewStateKey(state.activeView);
    if (key) delete state.viewStates[key];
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
    const dirtyInsertsCount = getDirtyPendingInserts().length;
    if (dirtyInsertsCount > 0) {
        parts.push(`${dirtyInsertsCount} new`);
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

const ROW_DELETE_SVG = `<svg viewBox="0 0 12 12" width="10" height="10" aria-hidden="true"><path d="M2.5 2.5L9.5 9.5M9.5 2.5L2.5 9.5" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>`;
const ROW_CHECK_SVG = `<svg viewBox="0 0 12 12" width="10" height="10" aria-hidden="true"><path d="M2 6.5L4.8 9.2L10 3" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" fill="none"/></svg>`;

function renderGrid() {
    const schema = state.schema;
    if (!schema) return;
    ensureTrailingBlankRow();
    els.gridBar.classList.remove("hidden");

    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;
    const showAddCol = canAddColumns();
    const showDeleteCol = canInsertOrDeleteRows() && hasRowIdentity(schema);
    const showRowActionCol = showDeleteCol || state.pendingInserts.length > 0;
    const gutterWidth = (showAddCol || showRowActionCol) ? 84 : 46;

    const orderedColumns = getOrderedColumns(schema);

    if (els.dataGrid) {
        els.dataGrid.style.setProperty("--row-gutter-width", `${gutterWidth}px`);
        els.dataGrid.style.minWidth = orderedColumns.length === 0 ? "100%" : "";
    }

    // 1. Colgroup for predictable, resizable column widths
    els.gridColgroup.innerHTML = "";
    const colElements = new Map();

    const colGutter = document.createElement("col");
    colGutter.style.width = `${gutterWidth}px`;
    els.gridColgroup.appendChild(colGutter);

    if (showTryCol) {
        const cTry = document.createElement("col");
        cTry.style.width = "60px";
        els.gridColgroup.appendChild(cTry);
    }
    for (const col of orderedColumns) {
        const c = document.createElement("col");
        c.style.width = `${getColWidth(col)}px`;
        els.gridColgroup.appendChild(c);
        colElements.set(col.name, c);
    }

    // 2. Table Header Row (with sort + column resizers)
    els.gridHead.innerHTML = "";
    const trHead = document.createElement("tr");
    trHead.className = "header-row";

    const thGutter = document.createElement("th");
    thGutter.className = "row-gutter-th";
    if (showAddCol) {
        thGutter.classList.add("has-add-col");
        const headWrap = document.createElement("div");
        headWrap.className = "row-gutter-head";

        const label = document.createElement("span");
        label.className = "row-gutter-label";
        label.textContent = "#";
        label.title = "Row number and row operations";

        const addColBtn = document.createElement("button");
        addColBtn.type = "button";
        addColBtn.className = "btn-add-col-header";
        addColBtn.textContent = "+ Col";
        addColBtn.title = `Add a new column to ${state.activeView.table}`;
        addColBtn.setAttribute("aria-label", "Add Column");
        addColBtn.addEventListener("click", openAddColumnModal);

        headWrap.append(label, addColBtn);
        thGutter.appendChild(headWrap);
    } else {
        thGutter.innerHTML = `#<span class="col-type">ROW</span>`;
    }
    trHead.appendChild(thGutter);

    if (showTryCol) {
        const thAction = document.createElement("th");
        thAction.innerHTML = `Try<span class="col-type">ACTION</span>`;
        trHead.appendChild(thAction);
    }

    for (const col of orderedColumns) {
        const th = document.createElement("th");
        th.className = "sortable-col";
        const sortIdx = state.sortSpecs.findIndex(s => s.col === col.name);
        const sortSpec = sortIdx >= 0 ? state.sortSpecs[sortIdx] : null;
        if (sortSpec) {
            th.classList.add("is-sorted");
        }

        const titleRow = document.createElement("div");
        titleRow.className = "th-title-row";

        const customDef = getCustomTypeDef(col.customType);
        const displayType = col.customType ? `${col.customType} (${col.datasheetType})` : col.datasheetType;

        const nameSpan = document.createElement("span");
        nameSpan.className = "th-name";
        nameSpan.textContent = `${col.name}${col.primaryKey ? " (PK)" : ""}`;
        nameSpan.title = `${col.name} (${displayType})${customDef?.description ? ` — ${customDef.description}` : ""} — Click to cycle sort (asc → desc → off); multiple columns stay active`;

        const sortSpan = document.createElement("span");
        sortSpan.className = "sort-indicator";
        if (sortSpec) {
            const glyphSpan = document.createElement("span");
            glyphSpan.className = "sort-glyph";
            glyphSpan.textContent = sortSpec.dir === "asc" ? "▲" : "▼";
            sortSpan.appendChild(glyphSpan);
            if (state.sortSpecs.length > 1) {
                const rankSpan = document.createElement("span");
                rankSpan.className = "sort-rank";
                rankSpan.textContent = String(sortIdx + 1);
                rankSpan.title = `Sort priority ${sortIdx + 1}`;
                sortSpan.appendChild(rankSpan);
            }
        } else {
            sortSpan.textContent = "⇅";
        }

        titleRow.append(nameSpan, sortSpan);

        const typeSpan = document.createElement("span");
        typeSpan.className = col.customType ? "col-type col-type-custom" : "col-type";
        typeSpan.textContent = col.customType || col.datasheetType;
        if (customDef) {
            typeSpan.title = `Custom type '${col.customType}' (stored as ${col.datasheetType})${customDef.description ? `: ${customDef.description}` : ""}`;
        }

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
        th.addEventListener("click", () => toggleColumnSort(col.name));
        trHead.appendChild(th);
    }

    els.gridHead.appendChild(trHead);

    // 3. Per-column Filter Row (preserved while typing into filter inputs)
    if (state.showFilterRow && orderedColumns.length > 0) {
        const trFilter = document.createElement("tr");
        trFilter.className = "filter-row";

        const thGutterFilter = document.createElement("th");
        thGutterFilter.className = "row-gutter-th row-gutter-filter-th";
        thGutterFilter.title = "Per-column filter row";
        thGutterFilter.textContent = "⌕";
        trFilter.appendChild(thGutterFilter);

        if (showTryCol) {
            trFilter.appendChild(document.createElement("th"));
        }

        for (const col of orderedColumns) {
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
                fInput.dataset.colName = col.name;
                fInput.ariaLabel = `Filter ${col.name}`;
                fInput.placeholder = isNumericType(col.datasheetType) ? "e.g. >50, 10..99" : "Filter…";
                fInput.title = "Filter by substring, !exclude, =null, !null, or > / >= / < / <= / min..max";
                fInput.value = currentVal;
                if (currentVal) fInput.classList.add("has-filter");
                const filterLkp = findColumnLookup(col.name);
                if (filterLkp) {
                    attachDatalistForLookup(fInput, col.name, filterLkp, `col-filter-dl-${col.name}`);
                }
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

function findColumnLookup(colName) {
    if (!colName || !state.schema || !Array.isArray(state.schema.lookups)) return null;
    const target = String(colName).toLowerCase();
    return state.schema.lookups.find(l => l.columnName && l.columnName.toLowerCase() === target) || null;
}

function collectRowContextFromTr(tr) {
    const ctx = {};
    if (!tr) return ctx;
    tr.querySelectorAll("[data-col-name]").forEach(el => {
        const name = el.dataset.colName;
        if (!name) return;
        if (el.type === "checkbox") {
            ctx[name] = Boolean(el.checked);
        } else {
            ctx[name] = el.value === "" ? null : el.value;
        }
    });
    return ctx;
}

async function fetchLookupOptions(colName, query = "", rowContext = {}, adhocLookup = null, bypassCache = false) {
    if (!state.activeView && !adhocLookup) return [];
    const dsId = getActiveDatasourceId() || state.activeView?.id;
    const tableName = state.activeView?.table;
    const ctxKey = adhocLookup?.sourceType === "CODE" ? JSON.stringify(rowContext || {}) : "";
    const cacheKey = `${dsId || ""}::${tableName || ""}::${colName}::${query || ""}::${ctxKey}`;
    if (!adhocLookup && !bypassCache && Array.isArray(state.lookupOptionsCache[cacheKey])) {
        return state.lookupOptionsCache[cacheKey];
    }
    const res = await apiJson("/api/v1/lookups/options", {
        method: "POST",
        body: JSON.stringify({
            datasourceId: dsId,
            tableName,
            columnName: colName,
            query: query || "",
            limit: 100,
            rowContext: rowContext || {},
            lookup: adhocLookup || null
        }),
        skipDisconnectModal: true,
        isMutation: false
    });
    if (!res.ok) return [];
    const opts = Array.isArray(res.data?.options) ? res.data.options : [];
    if (!adhocLookup) {
        state.lookupOptionsCache[cacheKey] = opts;
    }
    return opts;
}

function attachDatalistForLookup(inputEl, colName, lookup, rawId) {
    const dlId = `dl-${String(rawId).replace(/[^a-zA-Z0-9_-]/g, "_")}`;
    let dl = document.getElementById(dlId);
    if (!dl) {
        dl = document.createElement("datalist");
        dl.id = dlId;
        document.body.appendChild(dl);
    }
    inputEl.setAttribute("list", dlId);
    const loadList = async () => {
        if (lookup.sourceType === "STATIC" && Array.isArray(lookup.staticOptions)) {
            dl.innerHTML = "";
            for (const opt of lookup.staticOptions) {
                const o = document.createElement("option");
                o.value = opt.value ?? "";
                o.label = opt.label || String(opt.value ?? "");
                dl.appendChild(o);
            }
            return;
        }
        const opts = await fetchLookupOptions(colName, "", {});
        dl.innerHTML = "";
        for (const opt of opts) {
            const o = document.createElement("option");
            o.value = opt.value ?? "";
            o.label = opt.label || String(opt.value ?? "");
            dl.appendChild(o);
        }
    };
    inputEl.addEventListener("focus", () => { void loadList(); }, { once: true });
}

function closeLookupDropdown() {
    if (!state.activeLookupDropdown) return;
    const { el, cleanup } = state.activeLookupDropdown;
    state.activeLookupDropdown = null;
    if (typeof cleanup === "function") cleanup();
    if (el && el.parentNode) el.parentNode.removeChild(el);
}

function resolveLiveLookupTarget(tr, mainInputEl, rowMeta) {
    if (mainInputEl && mainInputEl.isConnected && (!tr || tr.isConnected)) {
        return { tr, inputEl: mainInputEl };
    }
    if (!els.gridBody || !rowMeta) {
        return { tr, inputEl: mainInputEl };
    }
    let liveTr = null;
    if (rowMeta.isNew && rowMeta.tempId != null && rowMeta.tempId !== "") {
        liveTr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${CSS.escape(String(rowMeta.tempId))}"]`);
    } else if (rowMeta.pkKey != null && rowMeta.pkKey !== "") {
        liveTr = els.gridBody.querySelector(`tr[data-pk-key="${CSS.escape(String(rowMeta.pkKey))}"]`);
    } else if (rowMeta.rowIdx != null && rowMeta.rowIdx !== "") {
        const match = els.gridBody.querySelector(
            `[data-row-idx="${CSS.escape(String(rowMeta.rowIdx))}"][data-col-name="${CSS.escape(String(rowMeta.colName))}"]`
        );
        liveTr = match ? match.closest("tr") : null;
    }
    const targetTr = liveTr || (tr && tr.isConnected ? tr : null) || tr;
    let liveInput = mainInputEl && mainInputEl.isConnected ? mainInputEl : null;
    if (!liveInput && targetTr && rowMeta.colName) {
        liveInput = Array.from(targetTr.querySelectorAll("[data-col-name]"))
            .find(el => el.dataset.colName && el.dataset.colName.toLowerCase() === String(rowMeta.colName).toLowerCase()) || null;
    }
    return { tr: targetTr, inputEl: liveInput || mainInputEl };
}

function applyLookupOptionToRow(opt, tr, mainInputEl, colName, rowMeta = null) {
    const resolved = resolveLiveLookupTarget(tr, mainInputEl, rowMeta);
    const liveTr = resolved.tr;
    const liveMainInput = resolved.inputEl;
    if (liveMainInput) {
        liveMainInput.value = opt.value == null ? "" : String(opt.value);
        liveMainInput.dispatchEvent(new Event("input", { bubbles: true }));
    }

    const mapped = opt.values || {};
    for (const [targetCol, mappedVal] of Object.entries(mapped)) {
        if (!targetCol || targetCol.toLowerCase() === String(colName).toLowerCase()) continue;
        if (!liveTr) continue;
        const sibling = Array.from(liveTr.querySelectorAll("[data-col-name]"))
            .find(el => el.dataset.colName && el.dataset.colName.toLowerCase() === targetCol.toLowerCase());
        if (!sibling) continue;
        if (sibling.type === "checkbox") {
            sibling.checked = Boolean(mappedVal);
            sibling.dispatchEvent(new Event("change", { bubbles: true }));
        } else {
            sibling.value = mappedVal == null ? "" : String(mappedVal);
            sibling.dispatchEvent(new Event("input", { bubbles: true }));
        }
    }
}

async function openLookupDropdown(inputEl, tr, col, lookup) {
    const rowMeta = {
        isNew: Boolean(tr && tr.classList.contains("new-row")),
        tempId: tr?.dataset?.tempId ?? null,
        pkKey: tr?.dataset?.pkKey ?? null,
        rowIdx: inputEl?.dataset?.rowIdx ?? null,
        colName: col.name
    };
    const currentLive = resolveLiveLookupTarget(tr, inputEl, rowMeta);
    const activeInputEl = currentLive.inputEl || inputEl;
    const activeTr = currentLive.tr || tr;

    if (state.activeLookupDropdown && state.activeLookupDropdown.inputEl === activeInputEl) {
        closeLookupDropdown();
        return;
    }
    closeLookupDropdown();

    const rect = activeInputEl.getBoundingClientRect();
    const dropdown = document.createElement("div");
    dropdown.className = "lookup-dropdown";
    dropdown.dataset.colName = col.name;
    const width = Math.max(260, Math.min(440, rect.width + 80));
    const spaceBelow = window.innerHeight - rect.bottom;
    dropdown.style.width = `${width}px`;
    dropdown.style.left = `${Math.max(8, Math.min(rect.left, window.innerWidth - width - 8))}px`;
    if (spaceBelow < 220 && rect.top > 240) {
        dropdown.style.bottom = `${window.innerHeight - rect.top + 4}px`;
    } else {
        dropdown.style.top = `${Math.min(window.innerHeight - 60, rect.bottom + 2)}px`;
    }

    const head = document.createElement("div");
    head.className = "lookup-dropdown-head";
    const searchInput = document.createElement("input");
    searchInput.type = "text";
    searchInput.className = "lookup-search-input";
    searchInput.placeholder = lookup.sourceType === "FOREIGN_KEY"
        ? `Search ${lookup.targetTable || col.name}…`
        : `Search ${col.name} (${lookup.sourceType})…`;
    head.appendChild(searchInput);

    const listEl = document.createElement("div");
    listEl.className = "lookup-options-list";
    listEl.innerHTML = `<div class="lookup-empty">Loading options…</div>`;

    dropdown.append(head, listEl);
    document.body.appendChild(dropdown);

    const onOutsideClick = (e) => {
        const live = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
        if (dropdown.contains(e.target) || e.target === live.inputEl || e.target.closest(".lookup-picker-btn")) {
            return;
        }
        closeLookupDropdown();
    };
    const onEscape = (e) => {
        if (e.key === "Escape") {
            const live = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
            closeLookupDropdown();
            if (live.inputEl) live.inputEl.focus();
        }
    };
    window.addEventListener("mousedown", onOutsideClick, true);
    window.addEventListener("keydown", onEscape, true);

    state.activeLookupDropdown = {
        el: dropdown,
        inputEl: activeInputEl,
        tr: activeTr,
        cleanup: () => {
            window.removeEventListener("mousedown", onOutsideClick, true);
            window.removeEventListener("keydown", onEscape, true);
        }
    };

    let fetchSeq = 0;
    const renderOptions = async (queryText) => {
        const seq = ++fetchSeq;
        const liveBefore = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
        const rowContext = collectRowContextFromTr(liveBefore.tr);
        const options = await fetchLookupOptions(col.name, queryText, rowContext, null, lookup.sourceType === "CODE");
        if (seq !== fetchSeq) return;
        if (!state.activeLookupDropdown || state.activeLookupDropdown.el !== dropdown) return;
        listEl.innerHTML = "";
        if (!options.length) {
            listEl.innerHTML = `<div class="lookup-empty">No matching options</div>`;
            return;
        }
        const liveNow = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
        const currentVal = String(liveNow.inputEl?.value ?? "");
        for (const opt of options) {
            const btn = document.createElement("button");
            btn.type = "button";
            btn.className = "lookup-option-item";
            const optValStr = opt.value == null ? "" : String(opt.value);
            btn.dataset.value = optValStr;
            if (currentVal !== "" && currentVal === optValStr) {
                btn.classList.add("is-selected");
            }
            const labelSpan = document.createElement("span");
            labelSpan.className = "lookup-opt-label";
            labelSpan.textContent = opt.label || optValStr;
            const valSpan = document.createElement("span");
            valSpan.className = "lookup-opt-val";
            valSpan.textContent = optValStr;
            btn.append(labelSpan, valSpan);
            btn.addEventListener("click", (e) => {
                e.preventDefault();
                e.stopPropagation();
                const liveTarget = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
                applyLookupOptionToRow(opt, liveTarget.tr, liveTarget.inputEl, col.name, rowMeta);
                closeLookupDropdown();
                if (liveTarget.inputEl) liveTarget.inputEl.focus();
            });
            listEl.appendChild(btn);
        }
    };

    let debounceTimer = null;
    searchInput.addEventListener("input", () => {
        if (debounceTimer) window.clearTimeout(debounceTimer);
        debounceTimer = window.setTimeout(() => { void renderOptions(searchInput.value); }, 140);
    });
    searchInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            const firstOpt = listEl.querySelector(".lookup-option-item");
            if (firstOpt) {
                e.preventDefault();
                firstOpt.click();
            }
        }
    });

    searchInput.focus({ preventScroll: true });
    await renderOptions("");
}

function appendCellInputWithOptionalLookup(td, tr, col, inputEl) {
    const lookup = findColumnLookup(col.name);
    if (!lookup) {
        td.appendChild(inputEl);
        return;
    }
    const wrap = document.createElement("div");
    wrap.className = "cell-lookup-wrap";
    const pickerBtn = document.createElement("button");
    pickerBtn.type = "button";
    pickerBtn.className = "lookup-picker-btn";
    pickerBtn.tabIndex = -1;
    pickerBtn.textContent = "▾";
    pickerBtn.title = lookup.sourceType === "FOREIGN_KEY"
        ? `Pick ${col.name} from ${lookup.targetTable} (FK)`
        : `Pick ${col.name} (${lookup.sourceType} lookup)`;
    pickerBtn.setAttribute("aria-label", `Lookup options for ${col.name}`);
    pickerBtn.addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        void openLookupDropdown(inputEl, tr, col, lookup);
    });
    inputEl.addEventListener("keydown", (e) => {
        if (e.altKey && e.key === "ArrowDown") {
            e.preventDefault();
            void openLookupDropdown(inputEl, tr, col, lookup);
        }
    });
    wrap.append(inputEl, pickerBtn);
    td.appendChild(wrap);
}

const TEXT_POPUP_ICON_SVG = `<svg viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9.5 3.5H12.5V6.5"/><path d="M6.5 12.5H3.5V9.5"/><path d="M12.5 3.5L8.75 7.25"/><path d="M3.5 12.5L7.25 8.75"/></svg>`;

function isStringAttributeColumn(col) {
    const t = String(col?.datasheetType || "").toUpperCase();
    return t === "STRING" || t === "TEXT" || t === "UNKNOWN";
}

function defaultTooltipForCellInput(col) {
    const customDef = getCustomTypeDef(col?.customType);
    return customDef?.inputHint || customDef?.description || "";
}

function applyStringValueToCellInput(input, rawVal, col = null) {
    if (!input) return;
    const str = rawVal == null ? "" : String(rawVal);
    input.dataset.rawValue = str;
    if (/[\r\n]/.test(str)) {
        input.value = str.replace(/\r?\n/g, " ⏎ ");
        input.readOnly = true;
        input.classList.add("is-multiline");
        input.title = "Multi-line text — click the popup text editor button (or press F2) to edit";
    } else {
        input.value = str;
        input.readOnly = false;
        input.classList.remove("is-multiline");
        input.title = defaultTooltipForCellInput(col);
    }
}

function attachCellTextPopupButton(td, col, input, openFn) {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "cell-text-edit-btn";
    btn.tabIndex = -1;
    btn.innerHTML = TEXT_POPUP_ICON_SVG;
    btn.title = `Edit ${col.name} in text editor popup (F2)`;
    btn.setAttribute("aria-label", `Edit ${col.name} in text editor popup`);
    btn.addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        openFn();
    });
    input.addEventListener("keydown", (e) => {
        if (e.key === "F2" || (e.altKey && e.key === "Enter")) {
            e.preventDefault();
            e.stopPropagation();
            openFn();
        }
    });
    input.addEventListener("dblclick", (e) => {
        if (input.classList.contains("is-multiline")) {
            e.preventDefault();
            openFn();
        }
    });

    const existingWrap = td.querySelector(".cell-lookup-wrap, .cell-uuid-wrap");
    if (existingWrap) {
        existingWrap.appendChild(btn);
    } else {
        const wrap = document.createElement("div");
        wrap.className = "cell-text-wrap";
        input.replaceWith(wrap);
        wrap.append(input, btn);
    }
}

function renderGridBody() {
    const schema = state.schema;
    if (!schema) return;
    ensureTrailingBlankRow();

    const prevActiveEl = document.activeElement;
    const activeNewRow = prevActiveEl && els.gridBody.contains(prevActiveEl) ? prevActiveEl.closest("tr.new-row") : null;
    const restoreTempId = activeNewRow ? activeNewRow.dataset.tempId : null;
    const restoreColName = activeNewRow ? prevActiveEl.dataset.colName : null;

    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;
    const showDeleteCol = canInsertOrDeleteRows() && hasRowIdentity(schema);
    const orderedColumns = getOrderedColumns(schema);
    const colSpan = 1 + (showTryCol ? 1 : 0) + orderedColumns.length;

    const visibleRows = getProcessedRows();
    pruneSelectedRowPks(visibleRows);
    updateGridStats(visibleRows);
    updateRowSelectionControls(visibleRows);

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
            : "No rows to display.";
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
        const pkVal = getRowKey(row, schema);
        const pkKey = pkVal != null ? String(pkVal) : null;
        if (showDeleteCol && pkKey !== null) {
            tr.dataset.pkKey = pkKey;
            if (state.selectedRowPks.has(pkKey)) {
                tr.classList.add("row-multi-selected");
            }
        }

        // Anchored left-side view: multi-select checkbox + row number + row operations
        const tdGutter = document.createElement("td");
        tdGutter.className = "row-gutter-td";
        tdGutter.addEventListener("click", (e) => {
            if (e.target.closest("button, input")) return;
            state.selectedRowIdx = state.selectedRowIdx === rowIdx ? null : rowIdx;
            els.gridBody.querySelectorAll("tr.row-selected").forEach(el => el.classList.remove("row-selected"));
            if (state.selectedRowIdx === rowIdx) {
                tr.classList.add("row-selected");
            }
        });
        const rowNumText = String(rowNumberOffset + rowIdx + 1);
        if (showDeleteCol && pkVal !== null) {
            tdGutter.classList.add("has-row-ops");
            tdGutter.title = "Check to select row or click row number to highlight";
            const content = document.createElement("div");
            content.className = "row-gutter-content";

            const selectCb = document.createElement("input");
            selectCb.type = "checkbox";
            selectCb.className = "row-select-cb";
            selectCb.checked = state.selectedRowPks.has(pkKey);
            selectCb.title = `Select row ${pkVal}`;
            selectCb.setAttribute("aria-label", `Select row ${pkVal}`);
            selectCb.addEventListener("click", (e) => e.stopPropagation());
            selectCb.addEventListener("change", () => {
                if (selectCb.checked) {
                    state.selectedRowPks.set(pkKey, pkVal);
                    tr.classList.add("row-multi-selected");
                } else {
                    state.selectedRowPks.delete(pkKey);
                    tr.classList.remove("row-multi-selected");
                }
                updateRowSelectionControls(visibleRows);
            });

            const numSpan = document.createElement("span");
            numSpan.className = "row-gutter-num";
            numSpan.textContent = rowNumText;

            const delBtn = document.createElement("button");
            delBtn.type = "button";
            delBtn.className = "btn-danger-mini row-op-btn";
            delBtn.title = `Delete row ${pkVal}`;
            delBtn.setAttribute("aria-label", `Delete row ${pkVal}`);
            delBtn.innerHTML = ROW_DELETE_SVG;
            delBtn.addEventListener("click", (e) => {
                e.stopPropagation();
                void deleteRow(pkVal);
            });

            content.append(selectCb, numSpan, delBtn);
            tdGutter.appendChild(content);
        } else {
            tdGutter.textContent = rowNumText;
            tdGutter.title = "Click to select row";
        }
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

        for (const col of orderedColumns) {
            const td = document.createElement("td");
            if (isNumericType(col.datasheetType)) {
                td.classList.add("num-cell");
            } else if (col.datasheetType === "UUID") {
                td.classList.add("uuid-cell");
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
                else if (col.datasheetType === "UUID") input.spellcheck = false;
                const customDef = getCustomTypeDef(col.customType);
                if (customDef?.placeholder) input.placeholder = customDef.placeholder;
                if (customDef?.inputHint || customDef?.description) {
                    input.title = customDef.inputHint || customDef.description;
                }
                const isStrCol = isStringAttributeColumn(col);
                const rawOriginal = val == null ? "" : String(val);
                const rawDisplay = displayVal == null ? "" : String(displayVal);
                input.dataset.original = rawOriginal;
                if (isStrCol) {
                    applyStringValueToCellInput(input, rawDisplay, col);
                } else {
                    input.value = rawDisplay;
                }
                input.addEventListener("focus", () => setActiveCell(tr, td, rowIdx, col.name, false));
                input.addEventListener("input", () => {
                    if (isStrCol && input.readOnly) return;
                    if (isStrCol) input.dataset.rawValue = input.value;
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
                        const curRaw = isStrCol ? (input.dataset.rawValue ?? input.value) : input.value;
                        if (curRaw !== input.dataset.original) {
                            if (isStrCol) {
                                const key = `${pkVal}::${col.name}`;
                                state.dirtyEdits.delete(key);
                                td.classList.remove("dirty");
                                applyStringValueToCellInput(input, input.dataset.original, col);
                                updateCommitButton();
                                updateGridStats(visibleRows);
                            } else {
                                input.value = input.dataset.original;
                                input.dispatchEvent(new Event("input"));
                            }
                        } else {
                            input.blur();
                        }
                    }
                });
                appendCellInputWithOptionalLookup(td, tr, col, input);
                if (isStrCol) {
                    attachCellTextPopupButton(td, col, input, () => {
                        setActiveCell(tr, td, rowIdx, col.name, false);
                        const latest = editKey && state.dirtyEdits.has(editKey)
                            ? state.dirtyEdits.get(editKey).value
                            : val;
                        openTextCellModal({
                            pkVal,
                            col,
                            value: latest == null ? "" : String(latest),
                            originalValue: rawOriginal,
                            readOnly: false,
                            td,
                            input
                        });
                    });
                }
            } else if ((isEndpoints || isRestOps) && col.name === "method") {
                const badge = document.createElement("span");
                badge.className = `method-badge ${val || "GET"}`;
                badge.textContent = val || "GET";
                td.appendChild(badge);
            } else {
                td.classList.add("cell-readonly");
                const text = val == null ? "" : (typeof val === "object" ? JSON.stringify(val) : String(val));
                td.textContent = text;
                td.title = isStringAttributeColumn(col)
                    ? (text ? `${text}\n(Double-click to view in text editor)` : "Double-click to view in text editor")
                    : text;
                td.addEventListener("click", () => setActiveCell(tr, td, rowIdx, col.name, false));
                if (isStringAttributeColumn(col)) {
                    td.classList.add("cell-readonly-string");
                    td.addEventListener("dblclick", () => {
                        setActiveCell(tr, td, rowIdx, col.name, false);
                        openTextCellModal({
                            pkVal,
                            col,
                            value: text,
                            originalValue: text,
                            readOnly: true,
                            td,
                            input: null
                        });
                    });
                }
            }
            tr.appendChild(td);
        }

        fragment.appendChild(tr);
    }

    if (isVirtualized && endIdx < visibleRows.length) {
        fragment.appendChild(createVirtualSpacerRow(colSpan, (visibleRows.length - endIdx) * VIRTUAL_ROW_HEIGHT));
    }

    if (visibleRows.length === 0 && (state.rows.length > 0 || hasActiveFiltersOrSort())) {
        const trEmpty = document.createElement("tr");
        trEmpty.className = "grid-empty-row";
        const tdEmpty = document.createElement("td");
        tdEmpty.colSpan = colSpan;
        tdEmpty.textContent = "No rows match the active filter(s). Click Clear to show all rows.";
        trEmpty.appendChild(tdEmpty);
        fragment.appendChild(trEmpty);
    }

    state.pendingInserts.forEach((pending, idx) => {
        const navRowIdx = visibleRows.length + idx;
        fragment.appendChild(
            renderPendingInsertRow(pending, schema, showTryCol, navRowIdx, visibleRows)
        );
    });

    els.gridBody.replaceChildren(fragment);
    if (prevScrollTop !== null && els.gridContainer && Math.abs(els.gridContainer.scrollTop - prevScrollTop) > 1) {
        els.gridContainer.scrollTop = prevScrollTop;
    }
    if (restoreTempId && restoreColName) {
        const escapedTemp = CSS.escape(restoreTempId);
        const escapedCol = CSS.escape(restoreColName);
        const restored = els.gridBody.querySelector(`tr.new-row[data-temp-id="${escapedTemp}"] [data-col-name="${escapedCol}"]`);
        if (restored && document.activeElement !== restored) {
            restored.focus({ preventScroll: true });
        }
    }
    updatePaginationBar(visibleRows.length);
}

function placeholderForNewCell(col) {
    if (col.primaryKey && col.datasheetType === "INTEGER") return "(auto)";
    if (col.primaryKey && col.datasheetType === "UUID" && col.autoGenerated) return "(auto UUID)";
    if (col.primaryKey && col.datasheetType === "UUID") return "PK (UUID required)";
    if (col.primaryKey) return "PK (required)";
    const customDef = getCustomTypeDef(col.customType);
    if (customDef?.placeholder) return customDef.placeholder;
    if (col.defaultValue != null && col.defaultValue !== "") return `default: ${col.defaultValue}`;
    return col.nullable ? "NULL" : "required";
}

function createPendingDiscardBtn(pending) {
    const discardBtn = document.createElement("button");
    discardBtn.type = "button";
    discardBtn.className = "btn-danger-mini row-op-btn";
    discardBtn.title = "Cancel this pending insert";
    discardBtn.setAttribute("aria-label", "Discard unsaved row");
    discardBtn.innerHTML = ROW_DELETE_SVG;
    discardBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        discardPendingInsert(pending.tempId);
    });
    return discardBtn;
}

function syncPendingInsertRowActionsDom(pending) {
    if (!pending || !els.gridBody) return;
    const escapedTemp = CSS.escape(String(pending.tempId));
    const tr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${escapedTemp}"]`);
    if (!tr) return;
    const actions = tr.querySelector(".row-actions");
    if (!actions) return;
    const existingDiscard = actions.querySelector("button.btn-danger-mini");
    const dirty = isPendingInsertDirty(pending);
    if (dirty && !existingDiscard) {
        actions.appendChild(createPendingDiscardBtn(pending));
    } else if (!dirty && existingDiscard) {
        existingDiscard.remove();
    }
}

function syncTrailingBlankRowDom(editedPending, visibleRows = getProcessedRows()) {
    if (editedPending) {
        syncPendingInsertRowActionsDom(editedPending);
    }
    if (!canHaveTrailingBlankRow()) return;
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;

    if (editedPending && !isPendingInsertDirty(editedPending)) {
        const idx = state.pendingInserts.indexOf(editedPending);
        if (idx >= 0) {
            const trailingRows = state.pendingInserts.slice(idx + 1);
            if (trailingRows.length > 0 && trailingRows.every(p => !isPendingInsertDirty(p))) {
                for (const extra of trailingRows) {
                    const extraTr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${extra.tempId}"]`);
                    if (extraTr) extraTr.remove();
                }
                state.pendingInserts.length = idx + 1;
            }
        }
    }

    const last = state.pendingInserts[state.pendingInserts.length - 1];
    if (!last || isPendingInsertDirty(last)) {
        const blank = createBlankPendingInsert(state.schema);
        state.pendingInserts.push(blank);
        const navRowIdx = visibleRows.length + state.pendingInserts.length - 1;
        const tr = renderPendingInsertRow(blank, state.schema, showTryCol, navRowIdx, visibleRows);
        els.gridBody.appendChild(tr);
    }
}

function renderPendingInsertRow(pending, schema, showTryCol, navRowIdx, visibleRows) {
    const tr = document.createElement("tr");
    tr.className = "new-row";
    tr.dataset.tempId = String(pending.tempId);

    const tdGutter = document.createElement("td");
    tdGutter.className = "row-gutter-td has-row-ops";
    tdGutter.title = "Unsaved new row";

    const content = document.createElement("div");
    content.className = "row-gutter-content";

    const numSpan = document.createElement("span");
    numSpan.className = "row-gutter-num";
    numSpan.textContent = "+";

    const actions = document.createElement("div");
    actions.className = "row-actions";

    const saveBtn = document.createElement("button");
    saveBtn.type = "button";
    saveBtn.className = "btn-ok-mini row-op-btn";
    saveBtn.title = "Insert this row now";
    saveBtn.setAttribute("aria-label", "Insert this row now");
    saveBtn.innerHTML = ROW_CHECK_SVG;
    saveBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        void commitSingleInsert(pending.tempId);
    });

    actions.append(saveBtn);
    if (isPendingInsertDirty(pending)) {
        actions.append(createPendingDiscardBtn(pending));
    }
    content.append(numSpan, actions);
    tdGutter.appendChild(content);
    tr.appendChild(tdGutter);

    if (showTryCol) {
        tr.appendChild(document.createElement("td"));
    }

    for (const col of getOrderedColumns(schema)) {
        const td = document.createElement("td");
        td.className = "new-row-cell";
        if (isNumericType(col.datasheetType)) {
            td.classList.add("num-cell");
        } else if (col.datasheetType === "UUID") {
            td.classList.add("uuid-cell");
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
                updateCommitButton();
                updateGridStats(visibleRows);
                syncTrailingBlankRowDom(pending, visibleRows);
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
            input.dataset.autoPk = String(Boolean(
                col.primaryKey && (col.datasheetType === "INTEGER" || (col.datasheetType === "UUID" && col.autoGenerated))
            ));
            if (col.datasheetType === "INTEGER") {
                input.inputMode = "numeric";
            } else if (col.datasheetType === "DECIMAL") {
                input.inputMode = "decimal";
            } else if (col.datasheetType === "UUID") {
                input.spellcheck = false;
            }
            const isStrCol = isStringAttributeColumn(col);
            input.placeholder = placeholderForNewCell(col);
            if (isStrCol) {
                applyStringValueToCellInput(input, val == null ? "" : String(val), col);
            } else {
                input.value = val ?? "";
            }
            input.addEventListener("focus", () => setActiveCell(tr, td, navRowIdx, col.name, true));
            input.addEventListener("input", () => {
                if (isStrCol && input.readOnly) return;
                if (isStrCol) input.dataset.rawValue = input.value;
                pending.values[col.name] = input.value;
                if (input.value !== "") {
                    pending.touched.add(col.name);
                } else {
                    pending.touched.delete(col.name);
                }
                td.classList.toggle("dirty", input.value !== "");
                updateCommitButton();
                updateGridStats(visibleRows);
                syncTrailingBlankRowDom(pending, visibleRows);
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
                    const curRaw = isStrCol ? (input.dataset.rawValue ?? input.value) : input.value;
                    if (curRaw !== "") {
                        if (isStrCol) {
                            pending.values[col.name] = "";
                            pending.touched.delete(col.name);
                            td.classList.remove("dirty");
                            applyStringValueToCellInput(input, "", col);
                            updateCommitButton();
                            updateGridStats(visibleRows);
                            syncTrailingBlankRowDom(pending, visibleRows);
                        } else {
                            input.value = "";
                            input.dispatchEvent(new Event("input"));
                        }
                    } else {
                        input.blur();
                    }
                }
            });
            appendCellInputWithOptionalLookup(td, tr, col, input);
            if (isStrCol) {
                attachCellTextPopupButton(td, col, input, () => {
                    setActiveCell(tr, td, navRowIdx, col.name, true);
                    const latest = pending.values[col.name];
                    openTextCellModal({
                        pkVal: null,
                        col,
                        pendingInsert: pending,
                        value: latest == null ? "" : String(latest),
                        originalValue: "",
                        readOnly: false,
                        td,
                        input
                    });
                });
            }
            if (col.primaryKey && col.datasheetType === "UUID") {
                const genBtn = document.createElement("button");
                genBtn.type = "button";
                genBtn.className = "cell-uuid-gen-btn";
                genBtn.tabIndex = -1;
                genBtn.textContent = "Gen";
                genBtn.title = col.autoGenerated
                    ? "Generate UUID v4 now (or leave blank to auto-generate on insert)"
                    : "Generate a random UUID v4 primary key";
                genBtn.setAttribute("aria-label", `Generate UUID for ${col.name}`);
                genBtn.addEventListener("click", (e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    input.value = generateUuidV4();
                    input.dispatchEvent(new Event("input"));
                    input.focus();
                });
                const existingWrap = td.querySelector(".cell-lookup-wrap");
                if (existingWrap) {
                    existingWrap.appendChild(genBtn);
                } else {
                    const wrap = document.createElement("div");
                    wrap.className = "cell-uuid-wrap";
                    input.replaceWith(wrap);
                    wrap.append(input, genBtn);
                }
            }
        }

        tr.appendChild(td);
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

    const pending = ensureTrailingBlankRow();
    if (!pending) return;

    let tr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${pending.tempId}"]`);
    if (!tr) {
        renderGridBody();
        tr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${pending.tempId}"]`);
    }
    if (tr) {
        const focusTarget =
            tr.querySelector('input.cell-input[data-auto-pk="false"], input[type="checkbox"]') ||
            tr.querySelector("input.cell-input");
        if (focusTarget) {
            focusTarget.focus({ preventScroll: true });
        }
        tr.scrollIntoView({ block: "nearest", inline: "nearest" });
        if (focusTarget) {
            focusTarget.scrollIntoView({ block: "nearest", inline: "nearest" });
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
    if (isTxtEditorActive()) {
        if (!isTxtEditorDirty() || !els.txtEditorTextarea) return;
        txtEditor.resetToOriginal(state.txtEditorOriginal);
        clearBanner();
        updateTxtEditorControls();
        return;
    }
    if (state.dirtyEdits.size === 0 && getDirtyPendingInserts().length === 0) return;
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
        } else if (col.datasheetType === "UUID") {
            const trimmed = str.trim();
            if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(trimmed)) {
                throw new Error(`Column '${col.name}' must be a valid UUID.`);
            }
            payload[col.name] = trimmed.toLowerCase();
        } else {
            payload[col.name] = str;
        }
    }

    if (Object.keys(payload).length === 0) {
        throw new Error("Enter at least one column value before inserting the row.");
    }
    return payload;
}

function buildMutationRowUrl(kind, id, table, pk = null) {
    const pkSuffix = pk != null ? `/${encodeURIComponent(pk)}` : "";
    if (kind === "sql") {
        return `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "derived") {
        return `/api/v1/views/${encodeURIComponent(id)}/rows${pkSuffix}`;
    }
    if (kind === "ds") {
        return `/api/v1/ds/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "prog") {
        return `/api/v1/programmatic/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "file") {
        return `/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "rest") {
        return `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "endpoints" || kind === "system") {
        return `/api/v1/system/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "form-ds") {
        return String(id).toLowerCase() === "forms"
            ? `/api/v1/forms/tables/${encodeURIComponent(table)}/rows${pkSuffix}`
            : `/api/v1/forms/${encodeURIComponent(String(id).slice(5))}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    return null;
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
    const url = buildMutationRowUrl(kind, id, table);
    const res = await apiJson(url, {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Insert row into ${id} / ${table}`,
        retryFn: () => commitSingleInsert(tempId),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Insert rejected: ${res.data.reason || res.data.error || res.status}`);
        }
        return;
    }

    state.pendingInserts = state.pendingInserts.filter(p => p.tempId !== tempId);
    updateCommitButton();
    if (kind === "system" || kind === "endpoints" || kind === "form-ds") {
        await loadCellInfo();
    }
    await reloadActiveViewRows();
    showBanner("ok", `Inserted row into ${id} / ${table}.`);
}

async function executeDeleteRow(pkVal) {
    if (!state.activeView) return;
    const { kind, id, table } = state.activeView;
    const url = buildMutationRowUrl(kind, id, table, pkVal);
    const res = await apiJson(url, {
        method: "DELETE",
        actionLabel: `Delete row '${pkVal}' from ${table}`,
        retryFn: () => executeDeleteRow(pkVal),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Delete rejected: ${res.data.reason || res.data.error || res.status}`);
        }
        return;
    }
    state.selectedRowPks.delete(String(pkVal));
    for (const [key, edit] of state.dirtyEdits.entries()) {
        if (edit.pk === pkVal) {
            state.dirtyEdits.delete(key);
        }
    }
    updateCommitButton();
    if (kind === "system" || kind === "endpoints" || kind === "form-ds") {
        await loadCellInfo();
    }
    await reloadActiveViewRows();
    showBanner("ok", `Deleted row '${pkVal}'.`);
}

async function deleteRow(pkVal) {
    if (!state.activeView) return;
    if (!confirmDestructiveAction(`Delete row '${pkVal}' from ${state.activeView.table}?`)) {
        return;
    }
    await executeDeleteRow(pkVal);
}

async function deleteSelectedRows() {
    if (!state.activeView || !canMultiSelectRows()) return;
    const pkCol = (state.schema?.primaryKeyColumns && state.schema.primaryKeyColumns[0]) || null;
    const pks = Array.from(state.selectedRowPks.values());
    if (pks.length === 0) return;
    if (!pkCol || pkCol === "_row" || pkCol === "_ds_row") {
        pks.sort((a, b) => Number(b) - Number(a));
    }

    const { kind, id, table } = state.activeView;
    if (!confirmDestructiveAction(`Delete ${pks.length} selected row${pks.length === 1 ? "" : "s"} from ${table}?`)) {
        return;
    }

    clearBanner();
    const errors = [];
    let deletedCount = 0;
    let networkFailed = false;

    for (const pkVal of pks) {
        const url = buildMutationRowUrl(kind, id, table, pkVal);
        const res = await apiJson(url, {
            method: "DELETE",
            actionLabel: `Delete selected row '${pkVal}' from ${table}`,
            retryFn: () => deleteSelectedRows(),
            isMutation: true
        });
        if (res.networkError) {
            networkFailed = true;
            break;
        }
        if (!res.ok) {
            errors.push(`Row ${pkVal}: ${res.data.reason || res.data.error || res.status}`);
        } else {
            deletedCount++;
            state.selectedRowPks.delete(String(pkVal));
            for (const [key, edit] of state.dirtyEdits.entries()) {
                if (edit.pk === pkVal) {
                    state.dirtyEdits.delete(key);
                }
            }
        }
    }

    updateCommitButton();
    if (networkFailed) {
        return;
    }

    if ((kind === "system" || kind === "endpoints" || kind === "form-ds") && deletedCount > 0) {
        await loadCellInfo();
    }
    await reloadActiveViewRows();

    if (errors.length > 0) {
        const prefix = deletedCount > 0 ? `Deleted ${deletedCount} row(s), but failed on: ` : "Delete rejected: ";
        showBanner("error", `${prefix}${errors.join("; ")}`);
    } else {
        showBanner("ok", `Deleted ${deletedCount} selected row${deletedCount === 1 ? "" : "s"} from ${table}.`);
    }
}

function updateCommitButton() {
    const count = isTxtEditorActive()
        ? (isTxtEditorDirty() ? 1 : 0)
        : (state.dirtyEdits.size + getDirtyPendingInserts().length);
    els.commitBtn.textContent = `Commit Changes (${count})`;
    els.commitBtn.disabled = count === 0;
    if (els.discardBtn) {
        els.discardBtn.classList.toggle("hidden", count === 0);
        els.discardBtn.textContent = `Discard (${count})`;
    }
}

async function commitDirtyEdits() {
    if (isTxtEditorActive()) {
        if (!isTxtEditorDirty() || !isEditableView()) {
            return;
        }
        clearBanner();
        await saveTxtEditorContent();
        return;
    }
    const dirtyInserts = getDirtyPendingInserts();
    if ((state.dirtyEdits.size === 0 && dirtyInserts.length === 0) || !isEditableView()) {
        return;
    }
    clearBanner();

    const preparedInserts = [];
    for (const pending of dirtyInserts) {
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
    let networkFailed = false;

    for (const [pk, entry] of byPk.entries()) {
        const url = buildMutationRowUrl(kind, id, table, pk);
        const res = await apiJson(url, {
            method: "PATCH",
            body: JSON.stringify(entry.patch),
            actionLabel: `Commit changes to ${id} / ${table}`,
            retryFn: () => commitDirtyEdits(),
            isMutation: true
        });
        if (res.networkError) {
            networkFailed = true;
            break;
        }
        if (!res.ok) {
            errors.push(`Row ${pk}: ${res.data.reason || res.data.error || "Rejected"}`);
        } else {
            updatedCount++;
            for (const key of entry.keys) {
                state.dirtyEdits.delete(key);
            }
        }
    }

    if (!networkFailed) {
        for (const { pending, payload } of preparedInserts) {
            const url = buildMutationRowUrl(kind, id, table);
            const res = await apiJson(url, {
                method: "POST",
                body: JSON.stringify(payload),
                actionLabel: `Commit new row to ${id} / ${table}`,
                retryFn: () => commitDirtyEdits(),
                isMutation: true
            });
            if (res.networkError) {
                networkFailed = true;
                break;
            }
            if (!res.ok) {
                errors.push(`New row: ${res.data.reason || res.data.error || res.status}`);
            } else {
                insertedCount++;
                state.pendingInserts = state.pendingInserts.filter(p => p.tempId !== pending.tempId);
            }
        }
    }

    updateCommitButton();
    if (networkFailed) {
        return;
    }

    if ((kind === "system" || kind === "endpoints" || kind === "form-ds") && (updatedCount > 0 || insertedCount > 0)) {
        await loadCellInfo();
    }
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
            }),
            actionLabel: `Proxy ${method} ${pathPart || "/"}`,
            retryFn: () => sendTryRequest(),
            isMutation: method !== "GET" && method !== "HEAD"
        });
        if (res.networkError) {
            els.tryStatusBadge.textContent = "Disconnected";
            els.tryStatusBadge.className = "status-badge err";
            els.tryResponseBody.textContent = res.data?.error || "Unable to reach Cell Engine server.";
            return;
        }
        const upstreamStatus = res.data?.statusCode ?? res.status;
        const ok = res.data?.success ?? res.ok;
        els.tryStatusBadge.textContent = `HTTP ${upstreamStatus}`;
        els.tryStatusBadge.className = `status-badge ${ok ? "ok" : "err"}`;
        els.tryResponseBody.textContent = JSON.stringify(res.data?.body ?? res.data, null, 2);
        return;
    }

    const opts = {
        method,
        actionLabel: `Invoke ${method} ${rawInput}`,
        retryFn: () => sendTryRequest(),
        isMutation: method !== "GET" && method !== "HEAD"
    };
    if (method !== "GET" && method !== "HEAD" && els.tryRequestBody.value.trim()) {
        opts.body = els.tryRequestBody.value;
    }
    const res = await apiJson(rawInput, opts);
    if (res.networkError) {
        els.tryStatusBadge.textContent = "Disconnected";
        els.tryStatusBadge.className = "status-badge err";
        els.tryResponseBody.textContent = res.data?.error || "Unable to reach Cell Engine server.";
        return;
    }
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
    openWorkspacePanel(els.codeModal);
}

async function openGitFileEditorByPath(repoName, filePath, initialContent = null) {
    if (!repoName || !filePath) {
        showBanner("error", "Git repo and source file path are required.");
        return false;
    }
    let content = initialContent;
    if (content == null) {
        const res = await apiJson(`/api/v1/logic/repos/${encodeURIComponent(repoName)}/files`, {
            actionLabel: `Open ${repoName}/${filePath}`,
            isMutation: false
        });
        const rows = Array.isArray(res.data?.rows) ? res.data.rows : (Array.isArray(res.data) ? res.data : []);
        const match = rows.find(r => String(r?.path || "") === String(filePath));
        content = match && typeof match.content === "string" ? match.content : "";
    }
    state.modalMode = "git";
    state.modalContext = { repo: repoName, path: filePath };
    els.modalFilePath.textContent = `${repoName} :: ${filePath}`;
    els.modalCodeEditor.value = content;
    els.modalCodeEditor.readOnly = false;
    els.modalCommitMsg.classList.remove("hidden");
    els.modalCommitMsg.value = `Update ${filePath} via Datasheet Form Editor`;
    els.modalCommitBtn.textContent = "Commit to Git";
    els.modalCommitBtn.classList.remove("hidden");
    openWorkspacePanel(els.codeModal);
    return true;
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
    openWorkspacePanel(els.codeModal);
}

function updateTextCellModalStats() {
    if (!els.textCellStats || !els.textCellTextarea) return;
    const current = els.textCellTextarea.value || "";
    const lineCount = current.length === 0 ? 0 : current.split(/\r?\n/).length;
    const chars = current.length;
    const ctx = state.textCellContext;
    const dirty = Boolean(ctx && !ctx.readOnly && current !== (ctx.initialValue ?? ""));
    els.textCellStats.textContent = `${lineCount} line${lineCount === 1 ? "" : "s"} · ${chars} chars${dirty ? " · Modified" : ""}`;
}

const TEXT_CELL_MODAL_MIN_W = 480;
const TEXT_CELL_MODAL_MIN_H = 360;
const TEXT_CELL_WIDTH_STORAGE_KEY = "datasheet.textCellModal.width";
const TEXT_CELL_HEIGHT_STORAGE_KEY = "datasheet.textCellModal.height";
let suppressTextCellBackdropClose = false;

function clampTextCellModalWidth(w) {
    const maxW = Math.max(TEXT_CELL_MODAL_MIN_W, Math.floor(window.innerWidth * 0.96));
    return Math.round(Math.max(TEXT_CELL_MODAL_MIN_W, Math.min(maxW, Number(w) || 0)));
}

function clampTextCellModalHeight(h) {
    const maxH = Math.max(TEXT_CELL_MODAL_MIN_H, Math.floor(window.innerHeight * 0.94));
    return Math.round(Math.max(TEXT_CELL_MODAL_MIN_H, Math.min(maxH, Number(h) || 0)));
}

function applyTextCellModalSize(widthPx, heightPx, { persist = false } = {}) {
    const card = els.textCellModalCard;
    if (!card) return;
    if (widthPx != null) {
        const w = clampTextCellModalWidth(widthPx);
        card.style.width = `${w}px`;
        if (persist) writeStorage(TEXT_CELL_WIDTH_STORAGE_KEY, String(w));
    }
    if (heightPx != null) {
        const h = clampTextCellModalHeight(heightPx);
        card.style.height = `${h}px`;
        if (persist) writeStorage(TEXT_CELL_HEIGHT_STORAGE_KEY, String(h));
    }
    if (isTextCellModalOpen()) {
        textCellEditor.syncHighlightBoxSize();
        textCellEditor.renderGutter();
    }
}

function restoreTextCellModalSize() {
    const card = els.textCellModalCard;
    if (!card) return;
    const savedW = Number(readStorage(TEXT_CELL_WIDTH_STORAGE_KEY, ""));
    const savedH = Number(readStorage(TEXT_CELL_HEIGHT_STORAGE_KEY, ""));
    card.style.width = Number.isFinite(savedW) && savedW > 0 ? `${clampTextCellModalWidth(savedW)}px` : "";
    card.style.height = Number.isFinite(savedH) && savedH > 0 ? `${clampTextCellModalHeight(savedH)}px` : "";
}

function resetTextCellModalSize() {
    const card = els.textCellModalCard;
    if (!card) return;
    card.style.width = "";
    card.style.height = "";
    writeStorage(TEXT_CELL_WIDTH_STORAGE_KEY, "");
    writeStorage(TEXT_CELL_HEIGHT_STORAGE_KEY, "");
    if (isTextCellModalOpen()) {
        textCellEditor.syncHighlightBoxSize();
        textCellEditor.renderGutter();
    }
}

function openTextCellModal({ pkVal = null, col, pendingInsert = null, value = "", originalValue = "", readOnly = false, td = null, input = null, title = null, footerHint = null, onApply = null }) {
    if (!els.textCellModal || !els.textCellTextarea) return;
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    restoreTextCellModalSize();
    const initialValue = value == null ? "" : String(value);
    const effectiveRo = Boolean(readOnly);
    state.textCellContext = {
        pkVal,
        col,
        pendingInsert,
        initialValue,
        originalValue: originalValue == null ? "" : String(originalValue),
        readOnly: effectiveRo,
        td,
        input,
        onApply: typeof onApply === "function" ? onApply : null
    };
    const typeLabel = col?.customType ? `${col.customType} (${col.datasheetType})` : (col?.datasheetType || "STRING");
    const rowLabel = pendingInsert ? "New Row" : `Row ${pkVal ?? "-"}`;
    if (els.textCellModalTitle) {
        els.textCellModalTitle.textContent = title || (effectiveRo
            ? `${col?.name || "String"} (${typeLabel} · ${rowLabel} · Read-Only)`
            : `${col?.name || "String"} (${typeLabel} · ${rowLabel})`);
    }
    if (els.textCellApplyBtn) {
        els.textCellApplyBtn.classList.toggle("hidden", effectiveRo);
    }
    if (els.textCellCancelBtn) {
        els.textCellCancelBtn.textContent = effectiveRo ? "Close" : "Cancel";
    }
    if (els.textCellFooterHint) {
        els.textCellFooterHint.textContent = footerHint || (effectiveRo
            ? "Read-only string inspection (Find, Go to Line, Copy & Download available)."
            : "Stages edit into the grid cell (Cmd/Ctrl+S to apply).");
    }
    els.textCellModal.classList.remove("hidden");
    textCellEditor.load(initialValue);
    updateTextCellModalStats();
    window.requestAnimationFrame(() => {
        if (isTextCellModalOpen()) {
            textCellEditor.syncControls();
            els.textCellTextarea.focus();
        }
    });
}

function closeTextCellModal({ restoreFocus = true } = {}) {
    if (!els.textCellModal) return;
    const prevInput = state.textCellContext?.input;
    els.textCellModal.classList.add("hidden");
    textCellEditor.clear();
    state.textCellContext = null;
    if (restoreFocus && prevInput && prevInput.isConnected) {
        prevInput.focus();
    }
}

function applyTextCellModalEdit() {
    const ctx = state.textCellContext;
    if (!ctx || ctx.readOnly || !els.textCellTextarea) return;
    const nextVal = els.textCellTextarea.value;
    if (typeof ctx.onApply === "function") {
        ctx.onApply(nextVal);
        closeTextCellModal({ restoreFocus: true });
        return;
    }
    const { pkVal, col, pendingInsert, originalValue, td, input } = ctx;
    if (pendingInsert) {
        pendingInsert.values[col.name] = nextVal;
        if (nextVal !== "") {
            pendingInsert.touched.add(col.name);
        } else {
            pendingInsert.touched.delete(col.name);
        }
        if (td && td.isConnected) {
            td.classList.toggle("dirty", nextVal !== "");
        }
        if (input && input.isConnected) {
            applyStringValueToCellInput(input, nextVal, col);
        }
        updateCommitButton();
        updateGridStats(getProcessedRows());
        syncTrailingBlankRowDom(pendingInsert);
    } else {
        const key = `${pkVal}::${col.name}`;
        if (nextVal === originalValue) {
            state.dirtyEdits.delete(key);
            if (td && td.isConnected) {
                td.classList.remove("dirty");
            }
        } else {
            state.dirtyEdits.set(key, { pk: pkVal, col: col.name, value: nextVal });
            if (td && td.isConnected) {
                td.classList.add("dirty");
            }
        }
        if (input && input.isConnected) {
            applyStringValueToCellInput(input, nextVal, col);
        }
        updateCommitButton();
        updateGridStats(getProcessedRows());
    }
    closeTextCellModal({ restoreFocus: true });
}

async function openOpenApiModal() {
    const res = await apiJson("/api/v1/endpoints/openapi.json", {
        actionLabel: "Load OpenAPI 3.1 specification",
        retryFn: () => openOpenApiModal(),
        isMutation: false
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to load OpenAPI spec: ${res.data?.error || res.status}`);
        }
        return;
    }
    state.modalMode = "openapi";
    state.modalContext = null;
    els.modalFilePath.textContent = "OpenAPI 3.1.0 Specification (/api/v1/endpoints/openapi.json)";
    els.modalCodeEditor.value = JSON.stringify(res.data, null, 2);
    els.modalCodeEditor.readOnly = true;
    els.modalCommitMsg.classList.add("hidden");
    els.modalCommitBtn.classList.add("hidden");
    openWorkspacePanel(els.codeModal);
}

function openNewEndpointModal() {
    state.modalMode = "new-endpoint";
    state.modalContext = null;
    els.modalFilePath.textContent = "Register New Hosted REST Endpoint";
    els.modalCodeEditor.readOnly = false;
    const activeDs = getActiveDatasourceId() || state.cellInfo?.datasources?.[0]?.id || "datasource-id";
    const activeTable = (state.activeView?.kind === "sql" && state.activeView?.table)
        ? state.activeView.table
        : "TableName";
    els.modalCodeEditor.value = JSON.stringify({
        endpointId: "ep-example",
        method: "GET",
        pathTemplate: "/items/:id",
        handlerKind: "SQL",
        datasourceId: activeDs,
        sqlTemplate: `SELECT * FROM ${activeTable} WHERE id = :id`,
        description: `Query ${activeTable} by id`
    }, null, 2);
    els.modalCommitMsg.classList.add("hidden");
    els.modalCommitBtn.textContent = "Register Endpoint";
    els.modalCommitBtn.classList.remove("hidden");
    openWorkspacePanel(els.codeModal);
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
            }),
            actionLabel: `Commit ${path} to Git`,
            retryFn: () => handleModalSave(),
            isMutation: true
        });
        if (!res.ok) {
            if (!res.networkError) {
                closeWorkspacePanel(els.codeModal);
                showBanner("error", `Git commit failed: ${formatApiErrorMessage(res.data, res.status)}`);
            }
            return;
        }
        closeWorkspacePanel(els.codeModal);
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
            updateGridStats(getProcessedRows());
            if (pendingInsert) {
                syncTrailingBlankRowDom(pendingInsert);
            }
            closeWorkspacePanel(els.codeModal);
        } catch (err) {
            showBanner("error", `Invalid JSON: ${err.message}`);
        }
    } else if (state.modalMode === "new-endpoint") {
        try {
            const payload = JSON.parse(els.modalCodeEditor.value);
            const res = await apiJson("/api/v1/endpoints", {
                method: "POST",
                body: JSON.stringify(payload),
                actionLabel: "Register hosted endpoint",
                retryFn: () => handleModalSave(),
                isMutation: true
            });
            if (!res.ok) {
                if (!res.networkError) {
                    showBanner("error", `Failed to register endpoint: ${formatApiErrorMessage(res.data, res.status)}`);
                }
                return;
            }
            closeWorkspacePanel(els.codeModal);
            await loadCellInfo();
            await openEndpointsGrid();
            showBanner("ok", `Registered hosted endpoint ${res.data.method} ${res.data.pathTemplate}`);
        } catch (err) {
            showBanner("error", `Invalid endpoint JSON: ${err.message}`);
        }
    }
}

// ==================== Connect / Edit SQL Database Modal ====================

function getCustomTypeDef(typeName) {
    if (!typeName) return null;
    const upper = String(typeName).trim().toUpperCase();
    return (state.datasheetTypes || []).find(t => String(t.name || "").toUpperCase() === upper) || null;
}

function populateDatasheetTypeSelect(selectEl, selectedValue = "STRING") {
    if (!selectEl) return;
    const builtins = ["STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "UUID", "JSON"];
    const customs = (state.datasheetTypes || []).filter(t => !t.builtIn && t.name);
    selectEl.innerHTML = "";
    for (const t of builtins) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        selectEl.appendChild(opt);
    }
    if (customs.length > 0) {
        const grp = document.createElement("optgroup");
        grp.label = "Custom / Shared Types";
        for (const t of customs) {
            const opt = document.createElement("option");
            opt.value = t.name;
            opt.textContent = `${t.name} (${t.baseType})`;
            grp.appendChild(opt);
        }
        selectEl.appendChild(grp);
    }
    if (selectedValue) {
        selectEl.value = selectedValue;
    }
}

function renderSqlTablesPicker() {
    if (!els.sqlTablesWrap || !els.sqlTablesList || !els.sqlAutoIncludeTables) return;
    const autoInclude = Boolean(els.sqlAutoIncludeTables.checked);
    const isEditing = Boolean(state.sqlEditingId);
    const shouldShowWrap = isEditing || !autoInclude || state.sqlDiscoveredTables.length > 0;
    els.sqlTablesWrap.classList.toggle("hidden", !shouldShowWrap);
    els.sqlTablesList.innerHTML = "";
    if (!state.sqlDiscoveredTables || state.sqlDiscoveredTables.length === 0) {
        const hint = document.createElement("div");
        hint.className = "form-hint";
        hint.textContent = autoInclude
            ? "All database tables are automatically included. Click Discover Tables to inspect or uncheck automatic inclusion to choose specific tables."
            : "Click Discover Tables to load available tables from this database.";
        els.sqlTablesList.appendChild(hint);
        return;
    }
    for (const table of state.sqlDiscoveredTables) {
        const label = document.createElement("label");
        label.className = "form-check sql-table-choice";
        const cb = document.createElement("input");
        cb.type = "checkbox";
        cb.value = table;
        cb.checked = autoInclude || state.sqlSelectedTables.has(table);
        cb.disabled = autoInclude;
        cb.addEventListener("change", () => {
            if (cb.checked) state.sqlSelectedTables.add(table);
            else state.sqlSelectedTables.delete(table);
        });
        const span = document.createElement("span");
        span.textContent = table;
        label.append(cb, span);
        els.sqlTablesList.appendChild(label);
    }
}

async function discoverSqlTables() {
    if (state.sqlEditingId) {
        const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(state.sqlEditingId)}/tables?discover=true`, {
            actionLabel: `Discover tables in '${state.sqlEditingId}'`,
            retryFn: () => discoverSqlTables(),
            isMutation: false
        });
        if (!res.ok) {
            els.sqlTestResult.className = "inline-status error";
            els.sqlTestResult.textContent = res.data?.error || `Failed to discover tables (${res.status})`;
            return;
        }
        state.sqlDiscoveredTables = res.data.allTables || res.data.tables || [];
        if (state.sqlSelectedTables.size === 0) {
            for (const t of (res.data.tables || state.sqlDiscoveredTables)) {
                state.sqlSelectedTables.add(t);
            }
        }
        renderSqlTablesPicker();
        return;
    }
    const payload = readSqlModalPayload();
    const res = await apiJson("/api/v1/datasources/test", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: "Discover tables for SQL connection",
        retryFn: () => discoverSqlTables(),
        isMutation: false
    });
    if (!res.ok) {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = res.data?.error || `Connection failed (${res.status})`;
        return;
    }
    state.sqlDiscoveredTables = res.data.tables || [];
    if (state.sqlSelectedTables.size === 0) {
        for (const t of state.sqlDiscoveredTables) {
            state.sqlSelectedTables.add(t);
        }
    }
    renderSqlTablesPicker();
}

async function includeAllSqlTables() {
    if (els.sqlAutoIncludeTables) {
        els.sqlAutoIncludeTables.checked = true;
    }
    state.sqlSelectedTables = new Set(state.sqlDiscoveredTables || []);
    if (state.sqlEditingId) {
        const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(state.sqlEditingId)}/tables/sync`, {
            method: "POST",
            body: JSON.stringify({ autoIncludeTables: true }),
            actionLabel: `Include all tables for '${state.sqlEditingId}'`,
            retryFn: () => includeAllSqlTables(),
            isMutation: true
        });
        if (res.ok) {
            state.sqlDiscoveredTables = res.data.allTables || res.data.tables || [];
            state.sqlSelectedTables = new Set(res.data.tables || state.sqlDiscoveredTables);
            els.sqlTestResult.className = "inline-status ok";
            els.sqlTestResult.textContent = `Automatically including all ${state.sqlDiscoveredTables.length} existing table(s).`;
            await loadCellInfo();
        } else {
            els.sqlTestResult.className = "inline-status error";
            els.sqlTestResult.textContent = res.data?.error || `Sync failed (${res.status})`;
        }
    }
    renderSqlTablesPicker();
}

function openConnectSqlModal() {
    state.sqlEditingId = null;
    state.sqlDiscoveredTables = [];
    state.sqlSelectedTables = new Set();
    if (els.sqlModalTitle) els.sqlModalTitle.textContent = "Connect SQL / JDBC Database";
    if (els.sqlPresetRow) els.sqlPresetRow.classList.remove("hidden");
    if (els.sqlDeleteBtn) els.sqlDeleteBtn.classList.add("hidden");
    if (els.sqlRenameWrap) els.sqlRenameWrap.classList.add("hidden");
    if (els.sqlRenameInput) els.sqlRenameInput.value = "";
    els.sqlConnectSubmit.textContent = "Connect Database";
    els.sqlId.disabled = false;
    els.sqlId.value = "";
    els.sqlJdbcUrl.value = "";
    els.sqlDriver.value = "";
    els.sqlUser.value = "";
    els.sqlPass.value = "";
    els.sqlPass.placeholder = "Optional";
    els.sqlReadonly.checked = false;
    if (els.sqlAutoIncludeTables) els.sqlAutoIncludeTables.checked = true;
    renderSqlTablesPicker();
    els.sqlTestResult.className = "inline-status hidden";
    els.sqlTestResult.textContent = "";
    openWorkspacePanel(els.sqlModal);
}

async function openEditSqlModal(datasourceId) {
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/config`, {
        actionLabel: `Load config for '${datasourceId}'`,
        retryFn: () => openEditSqlModal(datasourceId),
        isMutation: false
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to load SQL config: ${formatApiErrorMessage(res.data, res.status)}`);
        }
        return;
    }
    const cfg = res.data;
    state.sqlEditingId = cfg.id;
    state.sqlDiscoveredTables = [];
    state.sqlSelectedTables = new Set(Array.isArray(cfg.includedTables) ? cfg.includedTables : []);
    if (els.sqlModalTitle) els.sqlModalTitle.textContent = `Edit SQL Database · ${cfg.id}`;
    if (els.sqlPresetRow) els.sqlPresetRow.classList.add("hidden");
    if (els.sqlDeleteBtn) els.sqlDeleteBtn.classList.remove("hidden");
    if (els.sqlRenameWrap) els.sqlRenameWrap.classList.remove("hidden");
    if (els.sqlRenameInput) els.sqlRenameInput.value = cfg.id || "";
    els.sqlConnectSubmit.textContent = "Save Changes";
    els.sqlId.value = cfg.id || "";
    els.sqlId.disabled = true;
    els.sqlJdbcUrl.value = cfg.jdbcUrl || "";
    els.sqlDriver.value = cfg.driverClassName || "";
    els.sqlUser.value = cfg.username || "";
    els.sqlPass.value = "";
    els.sqlPass.placeholder = cfg.hasPassword ? "(unchanged — enter to replace)" : "Optional";
    els.sqlReadonly.checked = Boolean(cfg.readOnly);
    if (els.sqlAutoIncludeTables) {
        els.sqlAutoIncludeTables.checked = cfg.autoIncludeTables !== false;
    }
    els.sqlTestResult.className = "inline-status hidden";
    els.sqlTestResult.textContent = "";

    const tablesRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables?discover=true`, {
        actionLabel: `Discover tables for '${datasourceId}'`,
        retryFn: () => openEditSqlModal(datasourceId),
        isMutation: false
    });
    if (tablesRes.ok) {
        state.sqlDiscoveredTables = tablesRes.data.allTables || tablesRes.data.tables || [];
        if (cfg.autoIncludeTables === false && Array.isArray(cfg.includedTables)) {
            state.sqlSelectedTables = new Set(cfg.includedTables);
        } else {
            state.sqlSelectedTables = new Set(tablesRes.data.tables || state.sqlDiscoveredTables);
        }
    }
    renderSqlTablesPicker();
    openWorkspacePanel(els.sqlModal);
}

async function renameSqlDatasource() {
    const editingId = state.sqlEditingId;
    if (!editingId) return;
    const newId = (els.sqlRenameInput?.value || "").trim();
    if (!newId) {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = "Enter a new datasource ID before renaming.";
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "sql" && state.activeView.id === editingId;
    const activeTable = wasActive ? state.activeView.table : null;
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/datasources/${encodeURIComponent(editingId)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename SQL datasource '${editingId}' to '${newId}'`,
        retryFn: () => renameSqlDatasource(),
        isMutation: true
    }));
    if (!res.ok) {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = formatApiErrorMessage(res.data, res.status);
        return;
    }
    const finalId = res.data.bareNewId || res.data.newId || newId;
    migrateDatasourceViewStateKeys(["sql"], editingId, finalId);
    closeWorkspacePanel(els.sqlModal);
    await loadCellInfo({ autoOpenDefault: !wasActive });
    if (wasActive && activeTable) {
        await openSqlTable(finalId, activeTable);
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed SQL datasource '${editingId}' to '${finalId}' (${refsTotal} internal reference(s) updated).`);
}

function readSqlModalPayload() {
    const autoIncludeTables = els.sqlAutoIncludeTables ? Boolean(els.sqlAutoIncludeTables.checked) : true;
    const payload = {
        id: els.sqlId.value.trim(),
        jdbcUrl: els.sqlJdbcUrl.value.trim(),
        driverClassName: els.sqlDriver.value.trim() || null,
        username: els.sqlUser.value.trim() || null,
        readOnly: els.sqlReadonly.checked,
        autoIncludeTables,
        includedTables: autoIncludeTables ? [] : Array.from(state.sqlSelectedTables)
    };
    if (els.sqlPass.value) {
        payload.password = els.sqlPass.value;
    } else if (!state.sqlEditingId) {
        payload.password = null;
    }
    return payload;
}

async function testSqlConnection() {
    const payload = readSqlModalPayload();
    els.sqlTestResult.className = "inline-status";
    els.sqlTestResult.textContent = "Testing connection…";
    const res = await apiJson("/api/v1/datasources/test", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: "Test SQL connection",
        retryFn: () => testSqlConnection(),
        isMutation: false
    });
    if (res.ok) {
        state.sqlDiscoveredTables = res.data.tables || state.sqlDiscoveredTables;
        if (state.sqlSelectedTables.size === 0) {
            for (const t of (res.data.tables || [])) {
                state.sqlSelectedTables.add(t);
            }
        }
        renderSqlTablesPicker();
        els.sqlTestResult.className = "inline-status ok";
        els.sqlTestResult.textContent = `Connected to ${res.data.databaseProduct} (${res.data.tableCount} existing table(s)).`;
    } else {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = res.data.error || `Connection failed (${res.status})`;
    }
}

async function submitConnectSql() {
    const payload = readSqlModalPayload();
    const editingId = state.sqlEditingId;
    const res = editingId
        ? await apiJson(`/api/v1/datasources/${encodeURIComponent(editingId)}`, {
            method: "PATCH",
            body: JSON.stringify(payload),
            actionLabel: `Update SQL database '${editingId}'`,
            retryFn: () => submitConnectSql(),
            isMutation: true
        })
        : await apiJson("/api/v1/datasources", {
            method: "POST",
            body: JSON.stringify(payload),
            actionLabel: `Connect SQL database${payload.id ? ` '${payload.id}'` : ""}`,
            retryFn: () => submitConnectSql(),
            isMutation: true
        });
    if (!res.ok) {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = res.data.error || `Failed to save (${res.status})`;
        return;
    }
    closeWorkspacePanel(els.sqlModal);
    await loadCellInfo();
    if (editingId && state.activeView && state.activeView.kind === "sql" && state.activeView.id === editingId) {
        await reloadActiveViewRows();
    }
    showBanner("ok", editingId
        ? `Updated SQL database '${editingId}'.`
        : `Connected SQL database '${payload.id}'.`);
}

async function disconnectSqlDatasource() {
    const editingId = state.sqlEditingId;
    if (!editingId) return;
    if (!confirmDestructiveAction(`Remove SQL database connection '${editingId}' from this Datasheet?`)) {
        return;
    }
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(editingId)}`, {
        method: "DELETE",
        actionLabel: `Remove SQL database connection '${editingId}'`,
        retryFn: () => disconnectSqlDatasource(),
        isMutation: true
    });
    if (!res.ok) {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = res.data?.error || `Remove failed (${res.status})`;
        return;
    }
    closeWorkspacePanel(els.sqlModal);
    if (state.activeView && state.activeView.kind === "sql" && state.activeView.id === editingId) {
        clearWorkspaceGrid();
    }
    await loadCellInfo();
    showBanner("ok", `Removed SQL database connection '${editingId}'.`);
}

// ==================== Create SQL Table Modal ====================

const FK_ACTION_OPTIONS = ["NO ACTION", "CASCADE", "SET NULL", "RESTRICT", "SET DEFAULT"];

function getSqlDatasourceTables(datasourceId) {
    const ds = (state.cellInfo?.datasources || []).find(d => d.id === datasourceId);
    return Array.isArray(ds?.tables) ? ds.tables : [];
}

function buildFkActionSelect(className, defaultVal = "NO ACTION") {
    const sel = document.createElement("select");
    if (className) sel.className = className;
    for (const act of FK_ACTION_OPTIONS) {
        const opt = document.createElement("option");
        opt.value = act;
        opt.textContent = act;
        if (act === defaultVal) opt.selected = true;
        sel.appendChild(opt);
    }
    return sel;
}

async function fetchSqlTableSchemaCached(datasourceId, tableName) {
    if (!datasourceId || !tableName) return null;
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(tableName)}/schema`,
        { skipDisconnectModal: true, isMutation: false }
    );
    return res.ok ? res.data : null;
}

async function populateReferencedColumnsDatalist(datasourceId, tableName, datalistEl, refInputEl = null, autoFill = false) {
    if (!datalistEl) return;
    datalistEl.innerHTML = "";
    if (!datasourceId || !tableName) return;
    const schema = await fetchSqlTableSchemaCached(datasourceId, tableName);
    if (!schema || !Array.isArray(schema.columns)) return;
    for (const col of schema.columns) {
        const opt = document.createElement("option");
        opt.value = col.name;
        opt.label = col.primaryKey ? `${col.name} (PK)` : col.name;
        datalistEl.appendChild(opt);
    }
    if (autoFill && refInputEl && !refInputEl.value.trim() && Array.isArray(schema.primaryKeyColumns) && schema.primaryKeyColumns.length > 0) {
        refInputEl.value = schema.primaryKeyColumns.join(", ");
    }
}

function getCreateTableColumnNames() {
    if (!els.tableColumnsList) return [];
    const seen = new Set();
    const names = [];
    for (const input of els.tableColumnsList.querySelectorAll(".col-spec-row .col-name")) {
        const name = input.value.trim();
        const key = name.toLowerCase();
        if (name && !seen.has(key)) {
            seen.add(key);
            names.push(name);
        }
    }
    return names;
}

function populateFkLocalSelect(selectEl, localColumns = [], preferredValue = null) {
    if (!selectEl) return;
    const prev = preferredValue !== null ? preferredValue : selectEl.value;
    selectEl.innerHTML = "";
    const blankOpt = document.createElement("option");
    blankOpt.value = "";
    blankOpt.textContent = "(Local col…)";
    selectEl.appendChild(blankOpt);
    for (const colName of localColumns) {
        const opt = document.createElement("option");
        opt.value = colName;
        opt.textContent = colName;
        if (prev && colName.toLowerCase() === prev.toLowerCase()) {
            opt.selected = true;
        }
        selectEl.appendChild(opt);
    }
}

function refreshCreateTableFkLocalSelects() {
    if (!els.tableFksList) return;
    for (const row of els.tableFksList.querySelectorAll(".fk-spec-row")) {
        row._refreshLocalSelects?.();
    }
}

function populateFkRefTableSelect(selectEl, tables = [], selectedTable = "") {
    if (!selectEl) return;
    selectEl.innerHTML = "";
    const blankOpt = document.createElement("option");
    blankOpt.value = "";
    blankOpt.textContent = "(Ref table…)";
    selectEl.appendChild(blankOpt);
    for (const t of tables) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        if (selectedTable && t.toLowerCase() === selectedTable.toLowerCase()) {
            opt.selected = true;
        }
        selectEl.appendChild(opt);
    }
}

function populateFkRefSelect(selectEl, schema, preferredValue = null, pairIndex = 0) {
    if (!selectEl) return;
    selectEl.innerHTML = "";
    const blankOpt = document.createElement("option");
    blankOpt.value = "";
    blankOpt.textContent = "(Ref col…)";
    selectEl.appendChild(blankOpt);
    if (!schema || !Array.isArray(schema.columns)) return;
    const pks = Array.isArray(schema.primaryKeyColumns) ? schema.primaryKeyColumns : [];
    const autoTarget = preferredValue
        || (pks.length === 1 ? pks[0] : (pks.length > 1 && pairIndex < pks.length ? pks[pairIndex] : null));
    for (const col of schema.columns) {
        const opt = document.createElement("option");
        opt.value = col.name;
        opt.textContent = col.primaryKey ? `${col.name} (PK)` : col.name;
        if (autoTarget && col.name.toLowerCase() === autoTarget.toLowerCase()) {
            opt.selected = true;
        }
        selectEl.appendChild(opt);
    }
}

function syncFkPairRemoveButtons(fkRow) {
    if (!fkRow?._pairsList) return;
    const buttons = fkRow._pairsList.querySelectorAll(".fk-pair-remove");
    const disable = buttons.length <= 1;
    for (const btn of buttons) {
        btn.disabled = disable;
    }
}

function addFkPairRow(fkRow, defaults = {}) {
    if (!fkRow?._pairsList) return;
    const pairIndex = fkRow._pairsList.querySelectorAll(".fk-pair-row").length;
    const pairRow = document.createElement("div");
    pairRow.className = "fk-pair-row";

    const localSel = document.createElement("select");
    localSel.className = "fk-local-col";
    localSel.setAttribute("aria-label", "Local column");
    const localCols = fkRow._getLocalColumns ? fkRow._getLocalColumns() : [];
    populateFkLocalSelect(localSel, localCols, defaults.localCol ?? "");

    const arrow = document.createElement("span");
    arrow.className = "fk-pair-arrow";
    arrow.textContent = "→";
    arrow.setAttribute("aria-hidden", "true");

    const refSel = document.createElement("select");
    refSel.className = "fk-ref-col";
    refSel.setAttribute("aria-label", "Referenced column");
    populateFkRefSelect(refSel, fkRow._refSchema || null, defaults.refCol ?? null, pairIndex);

    const removePairBtn = document.createElement("button");
    removePairBtn.type = "button";
    removePairBtn.className = "btn-danger-mini fk-pair-remove";
    removePairBtn.textContent = "×";
    removePairBtn.title = "Remove column pair";
    removePairBtn.addEventListener("click", () => {
        if (fkRow._pairsList.querySelectorAll(".fk-pair-row").length <= 1) return;
        pairRow.remove();
        syncFkPairRemoveButtons(fkRow);
    });

    pairRow.append(localSel, arrow, refSel, removePairBtn);
    fkRow._pairsList.appendChild(pairRow);
    syncFkPairRemoveButtons(fkRow);
}

/**
 * Builds a reusable foreign-key editor row (shared by Create Table and Manage Schema)
 * with `<select>` local/referenced column pair rows and an optional constraint name input.
 */
function createForeignKeyEditorRow(options = {}) {
    const {
        getDatasourceId = () => "",
        getLocalColumns = () => [],
        defaults = {},
        removable = true,
        nameInputId = "",
        footerAction = null
    } = options;

    const row = document.createElement("div");
    row.className = "fk-spec-row";
    row._refSchema = null;
    row._getLocalColumns = getLocalColumns;

    const header = document.createElement("div");
    header.className = "fk-spec-header";

    const refTableSel = document.createElement("select");
    refTableSel.className = "fk-ref-table";
    refTableSel.setAttribute("aria-label", "Referenced table");
    populateFkRefTableSelect(
        refTableSel,
        getSqlDatasourceTables(getDatasourceId()),
        defaults.referencedTable || ""
    );

    const onDeleteSel = buildFkActionSelect("fk-on-delete", defaults.onDelete || "NO ACTION");
    onDeleteSel.title = "ON DELETE action";
    const onUpdateSel = buildFkActionSelect("fk-on-update", defaults.onUpdate || "NO ACTION");
    onUpdateSel.title = "ON UPDATE action";

    const addPairBtn = document.createElement("button");
    addPairBtn.type = "button";
    addPairBtn.className = "btn-mini fk-add-pair-btn";
    addPairBtn.textContent = "+ Column";
    addPairBtn.title = "Add another column to make a composite foreign key";
    addPairBtn.addEventListener("click", () => addFkPairRow(row));

    header.append(refTableSel, onDeleteSel, onUpdateSel, addPairBtn);
    if (removable) {
        const removeBtn = document.createElement("button");
        removeBtn.type = "button";
        removeBtn.className = "btn-danger-mini";
        removeBtn.textContent = "×";
        removeBtn.title = "Remove foreign key";
        removeBtn.addEventListener("click", () => row.remove());
        header.appendChild(removeBtn);
    }

    const pairsList = document.createElement("div");
    pairsList.className = "fk-pairs-list";
    row._pairsList = pairsList;

    const footer = document.createElement("div");
    footer.className = "fk-spec-footer";

    const nameInput = document.createElement("input");
    nameInput.type = "text";
    nameInput.className = "fk-name";
    if (nameInputId) nameInput.id = nameInputId;
    nameInput.placeholder = "Constraint name (optional)";
    nameInput.setAttribute("aria-label", "Constraint name");
    nameInput.value = defaults.name || "";
    footer.appendChild(nameInput);

    if (footerAction) {
        const actionBtn = document.createElement("button");
        actionBtn.type = "button";
        if (footerAction.id) actionBtn.id = footerAction.id;
        actionBtn.className = footerAction.className || "btn btn-primary";
        actionBtn.textContent = footerAction.label;
        actionBtn.addEventListener("click", () => footerAction.onClick?.(row));
        footer.appendChild(actionBtn);
    }

    async function loadRefSchema(selectedTable, defaultRefCols = []) {
        row._refSchema = null;
        if (!selectedTable) {
            const pairs = pairsList.querySelectorAll(".fk-pair-row");
            pairs.forEach((pair, idx) => {
                populateFkRefSelect(pair.querySelector(".fk-ref-col"), null, null, idx);
            });
            return;
        }
        const dsId = getDatasourceId();
        const schema = await fetchSqlTableSchemaCached(dsId, selectedTable);
        if (refTableSel.value !== selectedTable) return;
        row._refSchema = schema;
        const pairs = pairsList.querySelectorAll(".fk-pair-row");
        pairs.forEach((pair, idx) => {
            const refSel = pair.querySelector(".fk-ref-col");
            const preferred = defaultRefCols[idx] || null;
            populateFkRefSelect(refSel, schema, preferred, idx);
        });
    }

    refTableSel.addEventListener("change", () => void loadRefSchema(refTableSel.value));

    row._refreshLocalSelects = () => {
        const cols = getLocalColumns();
        for (const sel of pairsList.querySelectorAll(".fk-local-col")) {
            populateFkLocalSelect(sel, cols);
        }
    };

    row._refreshRefTables = () => {
        const prev = refTableSel.value;
        const tables = getSqlDatasourceTables(getDatasourceId());
        const stillPresent = prev && tables.some(t => t.toLowerCase() === prev.toLowerCase());
        populateFkRefTableSelect(refTableSel, tables, stillPresent ? prev : "");
        if (prev && !stillPresent) {
            void loadRefSchema("");
        }
    };

    row._reset = () => {
        row._refSchema = null;
        populateFkRefTableSelect(refTableSel, getSqlDatasourceTables(getDatasourceId()), "");
        onDeleteSel.value = "NO ACTION";
        onUpdateSel.value = "NO ACTION";
        nameInput.value = "";
        pairsList.innerHTML = "";
        addFkPairRow(row);
    };

    row.append(header, pairsList, footer);

    const defaultLocalCols = Array.isArray(defaults.columns)
        ? defaults.columns
        : parseCommaList(defaults.columns);
    const defaultRefCols = Array.isArray(defaults.referencedColumns)
        ? defaults.referencedColumns
        : parseCommaList(defaults.referencedColumns);
    if (defaultLocalCols.length > 0) {
        defaultLocalCols.forEach((col, idx) => {
            addFkPairRow(row, { localCol: col, refCol: defaultRefCols[idx] || null });
        });
    } else {
        addFkPairRow(row);
    }
    if (defaults.referencedTable) {
        void loadRefSchema(defaults.referencedTable, defaultRefCols);
    }

    return row;
}

function readForeignKeyEditorRow(row) {
    if (!row) return { ok: true, empty: true, value: null };
    const refTable = row.querySelector(".fk-ref-table")?.value || "";
    const name = (row.querySelector(".fk-name")?.value || "").trim() || null;
    const pairRows = Array.from(row.querySelectorAll(".fk-pair-row"));
    const localCols = [];
    const refCols = [];
    let anyLocal = false;
    let anyRef = false;
    let missingLocal = false;
    let missingRef = false;
    let refSelectHasOptions = false;

    for (const pair of pairRows) {
        const localCol = pair.querySelector(".fk-local-col")?.value || "";
        const refSel = pair.querySelector(".fk-ref-col");
        const refCol = refSel?.value || "";
        if (refSel && refSel.options.length > 1) {
            refSelectHasOptions = true;
        }
        if (localCol) {
            anyLocal = true;
            localCols.push(localCol);
        } else {
            missingLocal = true;
        }
        if (refCol) {
            anyRef = true;
            refCols.push(refCol);
        } else {
            missingRef = true;
        }
    }

    if (!refTable && !anyLocal && !anyRef && !name) {
        return { ok: true, empty: true, value: null };
    }
    if (!refTable || missingLocal) {
        return { ok: false, error: "Each Foreign Key requires local column(s) and a referenced table." };
    }
    if (missingRef && (anyRef || refSelectHasOptions)) {
        return { ok: false, error: "Please select a referenced column for each Foreign Key column pair." };
    }
    if (new Set(localCols.map(c => c.toLowerCase())).size !== localCols.length) {
        return { ok: false, error: "A Foreign Key cannot reference the same local column more than once." };
    }
    if (refCols.length > 0 && new Set(refCols.map(c => c.toLowerCase())).size !== refCols.length) {
        return { ok: false, error: "A Foreign Key cannot reference the same target column more than once." };
    }

    return {
        ok: true,
        empty: false,
        value: {
            name,
            columns: localCols,
            referencedTable: refTable,
            referencedColumns: refCols,
            onDelete: row.querySelector(".fk-on-delete")?.value || "NO ACTION",
            onUpdate: row.querySelector(".fk-on-update")?.value || "NO ACTION"
        }
    };
}

function addTableFkRow(defaults = {}) {
    if (!els.tableFksList) return;
    const row = createForeignKeyEditorRow({
        getDatasourceId: () => state.tableTargetDatasource,
        getLocalColumns: getCreateTableColumnNames,
        defaults,
        removable: true
    });
    els.tableFksList.appendChild(row);
}

function openCreateTableModal(datasourceId) {
    state.tableTargetDatasource = datasourceId;
    els.tableModalTitle.textContent = `Create Table in '${datasourceId}'`;
    els.tableNameInput.value = "";
    els.tableColumnsList.innerHTML = "";
    if (els.tableFksList) els.tableFksList.innerHTML = "";
    if (els.tableCreateError) {
        els.tableCreateError.classList.add("hidden");
        els.tableCreateError.textContent = "";
    }
    addTableColumnRow({ name: "id", datasheetType: "INTEGER", primaryKey: true, autoIncrement: true, nullable: false });
    addTableColumnRow({ name: "name", datasheetType: "STRING", primaryKey: false, autoIncrement: false, nullable: false });
    openWorkspacePanel(els.tableModal);
}

function addTableColumnRow(defaults = {}) {
    const row = document.createElement("div");
    row.className = "col-spec-row";

    const nameInput = document.createElement("input");
    nameInput.type = "text";
    nameInput.className = "col-name";
    nameInput.placeholder = "column_name";
    nameInput.value = defaults.name || "";
    nameInput.addEventListener("input", () => refreshCreateTableFkLocalSelects());

    const typeSelect = document.createElement("select");
    typeSelect.className = "col-type-select";
    populateDatasheetTypeSelect(typeSelect, defaults.datasheetType || "STRING");

    const pkLabel = document.createElement("label");
    const pkCb = document.createElement("input");
    pkCb.type = "checkbox";
    pkCb.className = "col-pk";
    pkCb.checked = Boolean(defaults.primaryKey);
    pkLabel.append(pkCb, "PK");

    const aiLabel = document.createElement("label");
    aiLabel.className = "col-ai-label";
    const aiCb = document.createElement("input");
    aiCb.type = "checkbox";
    aiCb.className = "col-ai";
    aiCb.checked = Boolean(defaults.autoIncrement);
    const aiText = document.createElement("span");
    aiText.className = "col-ai-text";
    aiLabel.append(aiCb, aiText);

    const syncAutoGenUi = () => {
        const selectedType = typeSelect.value;
        const baseType = getCustomTypeDef(selectedType)?.baseType || selectedType;
        const supportsAuto = pkCb.checked && (baseType === "INTEGER" || baseType === "UUID");
        aiText.textContent = baseType === "UUID" ? "AutoGen" : "AutoInc";
        aiLabel.title = baseType === "UUID"
            ? "Auto-generate UUID v4 primary key values on insert"
            : "Auto-increment integer primary key";
        aiCb.disabled = !supportsAuto;
        if (!supportsAuto) {
            aiCb.checked = false;
        }
    };
    typeSelect.addEventListener("change", syncAutoGenUi);
    pkCb.addEventListener("change", syncAutoGenUi);
    syncAutoGenUi();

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
    removeBtn.addEventListener("click", () => {
        row.remove();
        refreshCreateTableFkLocalSelects();
    });

    row.append(nameInput, typeSelect, pkLabel, aiLabel, nullLabel, removeBtn);
    els.tableColumnsList.appendChild(row);
    refreshCreateTableFkLocalSelects();
}

function parseCommaList(text) {
    return String(text || "")
        .split(",")
        .map(s => s.trim())
        .filter(Boolean);
}

async function submitCreateTable() {
    const dsId = state.tableTargetDatasource;
    const tableName = els.tableNameInput.value.trim();
    if (els.tableCreateError) {
        els.tableCreateError.classList.add("hidden");
        els.tableCreateError.textContent = "";
    }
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
    const foreignKeys = [];
    if (els.tableFksList) {
        for (const row of els.tableFksList.querySelectorAll(".fk-spec-row")) {
            const parsed = readForeignKeyEditorRow(row);
            if (!parsed.ok) {
                if (els.tableCreateError) {
                    els.tableCreateError.textContent = parsed.error;
                    els.tableCreateError.classList.remove("hidden");
                }
                return;
            }
            if (!parsed.empty && parsed.value) {
                foreignKeys.push(parsed.value);
            }
        }
    }

    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(dsId)}/tables`, {
        method: "POST",
        body: JSON.stringify({ tableName, columns, foreignKeys }),
        actionLabel: `Create table '${tableName}' in '${dsId}'`,
        retryFn: () => submitCreateTable(),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            const msg = res.data?.error || `Create table failed (${res.status})`;
            if (els.tableCreateError) {
                els.tableCreateError.textContent = msg;
                els.tableCreateError.classList.remove("hidden");
            }
            showBanner("error", `Create table failed: ${msg}`);
        }
        return;
    }
    closeWorkspacePanel(els.tableModal);
    await loadCellInfo();
    await openSqlTable(dsId, tableName);
    showBanner("ok", `Created table '${tableName}' in '${dsId}'.`);
}

// ==================== Add Column (ALTER TABLE) Modal ====================

function openAddColumnModal() {
    if (!canAddColumns()) return;
    const { kind, id, table } = state.activeView;
    const isFile = kind === "file";
    els.addColModalTitle.textContent = isFile
        ? `Add Column to 'file:${id} / ${table}'`
        : `Add Column to '${id} / ${table}'`;
    els.addColName.value = "";
    els.addColDefault.value = "";
    if (els.addColTypeWrap) els.addColTypeWrap.classList.toggle("hidden", isFile);
    if (els.addColNullableWrap) els.addColNullableWrap.classList.toggle("hidden", isFile);
    if (els.addColFkWrap) els.addColFkWrap.classList.toggle("hidden", isFile);
    if (els.addColDdlWrap) els.addColDdlWrap.classList.toggle("hidden", isFile);
    if (els.addColDefaultLabel) {
        els.addColDefaultLabel.textContent = isFile
            ? "Default Value (optional, applied to existing rows)"
            : "Default Value (optional when nullable; required when NOT NULL)";
    }
    if (els.addColFooterHint) {
        els.addColFooterHint.textContent = isFile
            ? "Appends the column to the file and refreshes the grid."
            : "Executes via Liquibase changelog and refreshes the grid.";
    }
    if (!isFile) {
        populateDatasheetTypeSelect(els.addColType, "STRING");
        els.addColNullable.checked = true;
        if (els.addColFkTable) {
            const tables = getSqlDatasourceTables(id);
            els.addColFkTable.innerHTML = `<option value="">(None)</option>`;
            for (const t of tables) {
                const opt = document.createElement("option");
                opt.value = t;
                opt.textContent = t;
                els.addColFkTable.appendChild(opt);
            }
            els.addColFkTable.value = "";
        }
        if (els.addColFkColumn) els.addColFkColumn.value = "";
        if (els.addColFkColsList) els.addColFkColsList.innerHTML = "";
        if (els.addColFkOnDelete) els.addColFkOnDelete.value = "NO ACTION";
        if (els.addColFkOnUpdate) els.addColFkOnUpdate.value = "NO ACTION";
        if (els.addColFkName) els.addColFkName.value = "";
        updateAddColumnPreview();
    }
    els.addColError.classList.add("hidden");
    els.addColError.textContent = "";
    els.addColModal.classList.remove("hidden");
    els.addColName.focus();
}

function previewSqlTypeForActiveDatasource(datasheetType) {
    const customDef = getCustomTypeDef(datasheetType);
    const effectiveType = customDef?.baseType || datasheetType;
    const ds = (state.cellInfo?.datasources || []).find(d => d.id === state.activeView?.id);
    const product = String(ds?.databaseProduct || "").toLowerCase();
    const sqlite = product.includes("sqlite");
    const postgres = product.includes("postgresql");
    switch (effectiveType) {
        case "INTEGER": return sqlite ? "INTEGER" : "BIGINT";
        case "DECIMAL": return sqlite ? "REAL" : "DOUBLE PRECISION";
        case "BOOLEAN": return sqlite ? "INTEGER" : "BOOLEAN";
        case "DATE": return sqlite ? "TEXT" : "DATE";
        case "TIMESTAMP": return sqlite ? "TEXT" : "TIMESTAMP";
        case "UUID": return "UUID";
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
    const effectiveType = getCustomTypeDef(dsType)?.baseType || dsType;
    const sqlType = previewSqlTypeForActiveDatasource(dsType);
    const nullable = els.addColNullable.checked;
    const defVal = els.addColDefault.value.trim();

    let ddl = `ALTER TABLE "${table}" ADD COLUMN "${colName}" ${sqlType}`;
    if (!nullable) {
        ddl += " NOT NULL";
    }
    if (defVal !== "") {
        const literal = (effectiveType === "INTEGER" || effectiveType === "DECIMAL")
            ? defVal
            : `'${defVal.replace(/'/g, "''")}'`;
        ddl += ` DEFAULT ${literal}`;
    }
    const fkTable = els.addColFkTable?.value || "";
    if (fkTable) {
        const fkCol = els.addColFkColumn?.value.trim() || "id";
        const onDel = els.addColFkOnDelete?.value || "NO ACTION";
        const onUpd = els.addColFkOnUpdate?.value || "NO ACTION";
        ddl += ` REFERENCES "${fkTable}"("${fkCol}") ON DELETE ${onDel} ON UPDATE ${onUpd}`;
    }
    els.addColDdlPreview.textContent = ddl;
}

async function submitAddColumn() {
    if (!canAddColumns()) return;
    const { kind, id, table } = state.activeView;
    const isFile = kind === "file";
    const name = els.addColName.value.trim();
    const defaultValue = els.addColDefault.value.trim();

    els.addColError.classList.add("hidden");
    els.addColError.textContent = "";

    if (!name) {
        els.addColError.textContent = "Column name is required.";
        els.addColError.classList.remove("hidden");
        return;
    }

    if (isFile) {
        const res = await apiJson(
            `/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/columns`,
            {
                method: "POST",
                body: JSON.stringify({
                    name,
                    defaultValue: defaultValue || null
                }),
                actionLabel: `Add column '${name}' to file:${id} / ${table}`,
                retryFn: () => submitAddColumn(),
                isMutation: true
            }
        );
        if (!res.ok) {
            els.addColError.textContent = res.data.error || `Add column failed (${res.status})`;
            els.addColError.classList.remove("hidden");
            return;
        }
        els.addColModal.classList.add("hidden");
        await reloadActiveViewRows();
        showBanner("ok", `Added column '${name}' to file:${id} / ${table}.`);
        return;
    }

    const datasheetType = els.addColType.value;
    const nullable = els.addColNullable.checked;

    if (!nullable && !defaultValue) {
        els.addColError.textContent = "A default value is required when adding a NOT NULL column.";
        els.addColError.classList.remove("hidden");
        return;
    }

    const fkTable = els.addColFkTable?.value || "";
    const fkCol = els.addColFkColumn?.value.trim() || "";
    const fkName = els.addColFkName?.value.trim() || "";
    const foreignKey = fkTable
        ? {
            name: fkName || null,
            columns: [name],
            referencedTable: fkTable,
            referencedColumns: fkCol ? [fkCol] : [],
            onDelete: els.addColFkOnDelete?.value || "NO ACTION",
            onUpdate: els.addColFkOnUpdate?.value || "NO ACTION"
        }
        : null;

    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/columns`,
        {
            method: "POST",
            body: JSON.stringify({
                name,
                datasheetType,
                nullable,
                defaultValue: defaultValue || null,
                foreignKey
            }),
            actionLabel: `Add column '${name}' to ${id} / ${table}`,
            retryFn: () => submitAddColumn(),
            isMutation: true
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

// ==================== Link REST / OpenAPI Modal ====================

function switchRestModalTab(tab) {
    state.restModalTab = tab;
    const isOpenApi = tab === "openapi";
    els.restTabBtnOpenApi.classList.toggle("active", isOpenApi);
    els.restTabBtnManual.classList.toggle("active", !isOpenApi);
    els.restTabOpenApi.classList.toggle("hidden", !isOpenApi);
    els.restTabManual.classList.toggle("hidden", isOpenApi);
    els.oaPreviewBtn.classList.toggle("hidden", !isOpenApi);
    els.restLinkSubmit.textContent = isOpenApi ? "Link REST API" : "Link REST Datasource";
}

function openLinkRestModal() {
    els.restConfigEditor.value = JSON.stringify({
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
    }, null, 2);
    els.oaPreviewBox.classList.add("hidden");
    els.oaPreviewBox.innerHTML = "";
    state.selectedPreviewPaths = null;
    switchRestModalTab("openapi");
    openWorkspacePanel(els.restModal);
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

async function submitLinkRest() {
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
        const cfg = JSON.parse(els.restConfigEditor.value);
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

// ==================== Share / Edit ds:// Resource ====================

function defaultResourceNameForDatasource(dsId) {
    return String(dsId || "").replace(/:/g, "-");
}

function setExposeReadOnly(readOnly) {
    state.exposeReadOnly = Boolean(readOnly);
    if (els.exposeModeRw) els.exposeModeRw.classList.toggle("active", !state.exposeReadOnly);
    if (els.exposeModeRo) els.exposeModeRo.classList.toggle("active", state.exposeReadOnly);
}

function datasourceSupportsSqlQuery(datasourceId, kind) {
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

function updateExposeQueryToggle(datasourceId, kind, explicitChecked = null) {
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

function updateExposeUriPreview() {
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

async function fetchTablesForDatasource(datasourceId, preselectedTables = []) {
    if (!datasourceId) return [];
    const lower = datasourceId.toLowerCase();
    if (lower === "cell:system") {
        return (state.cellInfo?.systemDatasource?.tables || []).map(t => t.name);
    }
    if (lower === "views") {
        return (state.cellInfo?.derivedDatasources || []).map(d => d.id);
    }
    if (lower.startsWith("rest:")) {
        const bare = datasourceId.slice(5);
        const rs = (state.cellInfo?.restDatasources || []).find(r => r.id.toLowerCase() === bare.toLowerCase());
        return (rs?.resources || []).map(r => r.name);
    }
    if (lower.startsWith("ds:")) {
        const bare = datasourceId.slice(3);
        const ds = (state.cellInfo?.dsDatasources || []).find(d => d.id.toLowerCase() === bare.toLowerCase());
        return ds?.tables || [];
    }
    if (lower.startsWith("prog:")) {
        const bare = datasourceId.slice(5);
        const prog = (state.cellInfo?.programmaticDatasources || []).find(p => p.id.toLowerCase() === bare.toLowerCase());
        if (prog && Array.isArray(prog.tables)) {
            return prog.tables;
        }
        const res = await apiJson(`/api/v1/programmatic/${encodeURIComponent(bare)}/tables`, {
            actionLabel: `Load tables for 'prog:${bare}'`,
            isMutation: false
        });
        return (res.ok && Array.isArray(res.data?.tables)) ? res.data.tables : [];
    }
    if (lower.startsWith("file:")) {
        const bare = datasourceId.slice(5);
        const f = (state.cellInfo?.fileDatasources || []).find(x => x.id.toLowerCase() === bare.toLowerCase());
        if (f && Array.isArray(f.tables)) {
            return f.tables;
        }
        const res = await apiJson(`/api/v1/files/${encodeURIComponent(bare)}/tables`, {
            actionLabel: `Load tables for 'file:${bare}'`,
            isMutation: false
        });
        return (res.ok && Array.isArray(res.data?.tables)) ? res.data.tables : [];
    }
    if (lower.startsWith("git:")) {
        return ["Commits", "Branches", "Source_Files"];
    }
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables`, {
        actionLabel: `Load tables for '${datasourceId}'`,
        retryFn: () => loadExposeTables(datasourceId, preselectedTables),
        isMutation: false
    });
    return (res.ok && Array.isArray(res.data?.tables)) ? res.data.tables : [];
}

function renderExposeTableChips() {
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

async function loadExposeTables(datasourceId, preselectedTables = []) {
    if (els.exposeTablesPicker) {
        els.exposeTablesPicker.innerHTML = `<span class="form-hint">Loading tables…</span>`;
    }
    const tables = await fetchTablesForDatasource(datasourceId, preselectedTables);
    state.exposeAvailableTables = tables;
    state.exposeSelectedTables = new Set(
        (preselectedTables || [])
            .map(req => tables.find(t => t.toLowerCase() === String(req).toLowerCase()) || req)
            .filter(Boolean)
    );
    renderExposeTableChips();
    updateExposeUriPreview();
}

function populateExposeDatasourceSelect(defaultDatasourceId = null) {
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

async function openExposeResourceModal(defaultDatasourceId = null, preselectedTables = []) {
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

async function openEditExposedResourceModal(resourceSummary) {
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

async function submitExposeResource() {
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

async function toggleExposedResourceEnabled(resourceSummary) {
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

async function unexposeResource(resourceName) {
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

// ==================== Link External ds:// Resource ====================

function knownPeersForDiscovery() {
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

function updatePeerUrlHint() {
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

function renderPeerPills(activeTarget = null) {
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

async function discoverPeerResources(explicitTarget = null) {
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

function openLinkDsModal() {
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

async function previewExternalDs() {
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

async function submitLinkExternalDs() {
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

async function refreshExternalDs(id) {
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

async function unlinkExternalDs(id) {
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

// ==================== Datasheet Workspace Manager ====================

function switchDsWsTab(tab) {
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

function setDsWsError(msg = "") {
    if (!els.dsWsError) return;
    if (!msg) {
        els.dsWsError.textContent = "";
        els.dsWsError.classList.add("hidden");
    } else {
        els.dsWsError.textContent = msg;
        els.dsWsError.classList.remove("hidden");
    }
}

function renderDatasheetModalList() {
    if (!els.dsWsList) return;
    const info = state.cellInfo || {};
    const active = info.activeDatasheet || {};
    if (els.dsWsEditName) els.dsWsEditName.value = active.name || active.id || "";
    if (els.dsWsEditDesc) els.dsWsEditDesc.value = active.description || "";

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

function renderDatasourceRenamesList(renames) {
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

async function openDatasheetModal(initialTab = "workspaces") {
    if (!els.datasheetModal) return;
    setDsWsError("");
    if (els.dsWsCreateId) els.dsWsCreateId.value = "";
    if (els.dsWsCreateName) els.dsWsCreateName.value = "";
    if (els.dsWsCreateDesc) els.dsWsCreateDesc.value = "";
    if (els.dsWsCreateDir) els.dsWsCreateDir.value = "";
    if (els.dsWsCloneActive) els.dsWsCloneActive.checked = false;
    if (els.dsWsImportOverwrite) els.dsWsImportOverwrite.checked = false;
    renderDatasheetModalList();
    switchDsWsTab(initialTab);
    openWorkspacePanel(els.datasheetModal);
    if (initialTab === "create" && els.dsWsCreateId) {
        els.dsWsCreateId.focus();
    }
}

async function activateDatasheet(id, options = {}) {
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

async function submitCreateDatasheet() {
    const id = (els.dsWsCreateId?.value || "").trim();
    const name = (els.dsWsCreateName?.value || "").trim() || null;
    const description = (els.dsWsCreateDesc?.value || "").trim() || null;
    const dataDir = (els.dsWsCreateDir?.value || "").trim() || null;
    const cloneActive = Boolean(els.dsWsCloneActive?.checked);

    setDsWsError("");
    if (!id) {
        setDsWsError("Datasheet ID is required (letters, numbers, '-', '_').");
        return;
    }

    const payload = { id, name, description, cloneActive, activate: true };
    if (dataDir) payload.dataDir = dataDir;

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

async function submitUpdateDatasheetMeta() {
    const activeId = state.cellInfo?.activeDatasheet?.id || "default";
    const name = (els.dsWsEditName?.value || "").trim();
    const description = els.dsWsEditDesc?.value ?? "";
    setDsWsError("");
    if (!name) {
        setDsWsError("Datasheet name must not be blank.");
        return;
    }
    const res = await apiJson(`/api/v1/datasheets/${encodeURIComponent(activeId)}`, {
        method: "PATCH",
        body: JSON.stringify({ name, description }),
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

async function saveActiveDatasheetSnapshot() {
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

async function exportDatasheetManifest(targetId = null) {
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
    if (els.dsWsImportJson) {
        els.dsWsImportJson.value = jsonText;
    }
    switchDsWsTab("import");
    await copyText(jsonText);
    showBanner("ok", `Exported Datasheet '${id}' manifest (secrets redacted).`);
}

async function importDatasheetJson() {
    setDsWsError("");
    const raw = (els.dsWsImportJson?.value || "").trim();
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

async function executeDeleteDatasheetById(id) {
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

async function deleteDatasheetById(id, name = null) {
    const label = name && name !== id ? `${name} (${id})` : id;
    if (!confirmDestructiveAction(`Delete Datasheet workspace '${label}'?`)) {
        return;
    }
    await executeDeleteDatasheetById(id);
}

// ==================== Views Modal ====================

function listAllDatasourcesForDerivation(excludeDerivedId = null) {
    const info = state.cellInfo || {};
    const items = [];
    for (const ds of info.datasources || []) {
        items.push({ id: ds.id, label: `${ds.id} (SQL)`, queryable: true });
    }
    for (const rs of info.restDatasources || []) {
        items.push({ id: `rest:${rs.id}`, label: `rest:${rs.id} (REST)`, queryable: false });
    }
    for (const ds of info.dsDatasources || []) {
        items.push({
            id: ds.datasourceId || `ds:${ds.id}`,
            label: `${ds.datasourceId || "ds:" + ds.id} (ds://)`,
            queryable: Boolean(ds.allowQuery)
        });
    }
    for (const prog of info.programmaticDatasources || []) {
        items.push({
            id: prog.datasourceId || `prog:${prog.id}`,
            label: `${prog.datasourceId || "prog:" + prog.id} (Programmatic)`,
            queryable: Boolean(prog.supportsQuery)
        });
    }
    for (const f of info.fileDatasources || []) {
        items.push({
            id: f.datasourceId || `file:${f.id}`,
            label: `${f.datasourceId || "file:" + f.id} (${f.format || "FILE"})`,
            queryable: false
        });
    }
    const viewNames = (info.derivedDatasources || []).filter(
        d => !excludeDerivedId || d.id.toLowerCase() !== excludeDerivedId.toLowerCase()
    );
    if (viewNames.length > 0) {
        items.push({
            id: "views",
            label: "views (Views)",
            queryable: true
        });
    }
    for (const repo of info.gitRepos || []) {
        items.push({ id: `git:${repo}`, label: `git:${repo} (Git)`, queryable: false });
    }
    if (info.systemDatasource) {
        items.push({ id: info.systemDatasource.id || "cell:system", label: "cell:system (System)", queryable: true });
    }
    return items;
}

function populateDeriveSingleSourceSelect(selectedId = null) {
    if (!els.deriveSourceDs) return;
    const sources = listAllDatasourcesForDerivation(state.deriveEditingId).filter(s => s.queryable);
    els.deriveSourceDs.innerHTML = "";
    for (const s of sources) {
        const opt = document.createElement("option");
        opt.value = s.id;
        opt.textContent = s.label;
        els.deriveSourceDs.appendChild(opt);
    }
    if (selectedId && sources.some(s => s.id === selectedId)) {
        els.deriveSourceDs.value = selectedId;
    }
}

function syncDeriveKindAndEditableUi() {
    const kind = els.deriveKind?.value || "CROSS_SOURCE_SQL";
    const isSingle = kind === "SQL_QUERY";
    if (els.deriveSingleSourceWrap) els.deriveSingleSourceWrap.classList.toggle("hidden", !isSingle);
    if (els.deriveInputsWrap) els.deriveInputsWrap.classList.toggle("hidden", isSingle);

    const mat = Boolean(els.deriveMaterialized?.checked);
    const ro = Boolean(els.deriveReadonly?.checked);
    const canEdit = mat && !ro;
    if (els.deriveEditable) {
        els.deriveEditable.disabled = !canEdit;
        if (!canEdit) els.deriveEditable.checked = false;
    }
    if (els.deriveEditableWrap) {
        els.deriveEditableWrap.classList.toggle("is-disabled", !canEdit);
    }
}

function setDeriveError(msg = "") {
    if (!els.deriveError) return;
    if (!msg) {
        els.deriveError.textContent = "";
        els.deriveError.classList.add("hidden");
    } else {
        els.deriveError.textContent = msg;
        els.deriveError.classList.remove("hidden");
    }
}

async function addDeriveInputRow(defaults = {}) {
    if (!els.deriveInputsList) return;
    const row = document.createElement("div");
    row.className = "derive-input-row";

    const aliasInput = document.createElement("input");
    aliasInput.type = "text";
    aliasInput.className = "derive-in-alias";
    aliasInput.placeholder = "alias";
    aliasInput.value = defaults.alias || "";

    const dsSelect = document.createElement("select");
    dsSelect.className = "derive-in-ds";
    const sources = listAllDatasourcesForDerivation(state.deriveEditingId);
    for (const s of sources) {
        const opt = document.createElement("option");
        opt.value = s.id;
        opt.textContent = s.label;
        dsSelect.appendChild(opt);
    }
    if (defaults.datasourceId && sources.some(s => s.id === defaults.datasourceId)) {
        dsSelect.value = defaults.datasourceId;
    }

    const tableSelect = document.createElement("select");
    tableSelect.className = "derive-in-table";

    const loadTablesForRow = async (preferredTable = null) => {
        const dsId = dsSelect.value;
        let tables = await fetchTablesForDatasource(dsId, []);
        if (dsId.toLowerCase() === "views" && state.deriveEditingId) {
            tables = tables.filter(t => t.toLowerCase() !== state.deriveEditingId.toLowerCase());
        }
        tableSelect.innerHTML = "";
        for (const t of tables) {
            const opt = document.createElement("option");
            opt.value = t;
            opt.textContent = t;
            tableSelect.appendChild(opt);
        }
        if (preferredTable && tables.includes(preferredTable)) {
            tableSelect.value = preferredTable;
        }
        if (!aliasInput.value.trim() || aliasInput.dataset.autoAlias === aliasInput.value.trim()) {
            const chosen = tableSelect.value || "src";
            const slug = chosen.toLowerCase().replace(/[^a-z0-9_]+/g, "_");
            aliasInput.value = slug;
            aliasInput.dataset.autoAlias = slug;
        }
    };

    dsSelect.addEventListener("change", () => void loadTablesForRow(null));
    tableSelect.addEventListener("change", () => {
        if (!aliasInput.value.trim() || aliasInput.dataset.autoAlias === aliasInput.value.trim()) {
            const slug = (tableSelect.value || "src").toLowerCase().replace(/[^a-z0-9_]+/g, "_");
            aliasInput.value = slug;
            aliasInput.dataset.autoAlias = slug;
        }
    });

    const removeBtn = document.createElement("button");
    removeBtn.type = "button";
    removeBtn.className = "btn-danger-mini";
    removeBtn.textContent = "×";
    removeBtn.title = "Remove input";
    removeBtn.addEventListener("click", () => row.remove());

    row.append(aliasInput, dsSelect, tableSelect, removeBtn);
    els.deriveInputsList.appendChild(row);
    await loadTablesForRow(defaults.tableName || null);
}

const deriveSchemaCache = new Map();
let deriveGraphSyncTimer = null;
let deriveNodePreviewSeq = 0;
let deriveNodePreviewTimer = null;

async function fetchColumnsForDatasourceTable(datasourceId, tableName) {
    if (!datasourceId || !tableName) return [];
    const key = `${datasourceId}::${tableName}`;
    if (deriveSchemaCache.has(key)) return deriveSchemaCache.get(key);

    const lower = datasourceId.toLowerCase();
    let url = null;
    if (lower === "cell:system") {
        url = `/api/v1/system/tables/${encodeURIComponent(tableName)}/schema`;
    } else if (lower === "views") {
        url = `/api/v1/views/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("rest:")) {
        url = `/api/v1/rest/${encodeURIComponent(datasourceId.slice(5))}/resources/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("ds:")) {
        url = `/api/v1/ds/${encodeURIComponent(datasourceId.slice(3))}/tables/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("prog:")) {
        url = `/api/v1/programmatic/${encodeURIComponent(datasourceId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("file:")) {
        url = `/api/v1/files/${encodeURIComponent(datasourceId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("git:")) {
        url = `/api/v1/logic/repos/${encodeURIComponent(datasourceId.slice(4))}/tables/${encodeURIComponent(tableName)}/schema`;
    } else {
        url = `/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(tableName)}/schema`;
    }
    const res = await apiJson(url, { actionLabel: `Inspect schema for ${datasourceId}/${tableName}`, isMutation: false });
    const cols = (res.ok && Array.isArray(res.data?.columns))
        ? res.data.columns.map(c => c.name).filter(Boolean)
        : [];
    if (cols.length > 0) deriveSchemaCache.set(key, cols);
    return cols;
}

const deriveGraphEditor = new DerivedGraphEditor({
    paletteEl: els.deriveGraphPalette,
    canvasWrapEl: els.deriveGraphCanvasWrap,
    canvasEl: els.deriveGraphCanvas,
    wiresSvgEl: els.deriveGraphWires,
    nodesLayerEl: els.deriveGraphNodes,
    inspectorEl: els.deriveGraphInspector,
    tutorialDEl: els.deriveGraphTutorialD,
    autoLayoutBtn: els.deriveGraphAutoLayoutBtn,
    getDatasources: () => listAllDatasourcesForDerivation(state.deriveEditingId),
    fetchTables: async (dsId) => {
        let tables = await fetchTablesForDatasource(dsId, []);
        if (String(dsId || "").toLowerCase() === "views" && state.deriveEditingId) {
            tables = tables.filter(t => t.toLowerCase() !== state.deriveEditingId.toLowerCase());
        }
        return tables;
    },
    fetchColumns: fetchColumnsForDatasourceTable,
    onChange: () => {
        if (state.deriveMode !== "GRAPH") return;
        if (pendingModeSwitch) {
            clearPendingModeSwitch();
            setDeriveModeWarning([]);
        }
        deriveGraphEditor.markPreviewsStale();
        window.clearTimeout(deriveGraphSyncTimer);
        deriveGraphSyncTimer = window.setTimeout(() => void refreshDerivedGraphMetadata(), 220);
        if (els.deriveGraphNodePreview && !els.deriveGraphNodePreview.classList.contains("hidden") && deriveGraphEditor.previewNodeId) {
            window.clearTimeout(deriveNodePreviewTimer);
            deriveNodePreviewTimer = window.setTimeout(() => {
                const pid = deriveGraphEditor.previewNodeId;
                const node = pid ? deriveGraphEditor.getSpec().nodes.find(n => n.id === pid) : null;
                if (node && deriveGraphEditor.isNodeConfigured(node)) {
                    void previewDerivedGraphNode(pid);
                }
            }, 350);
        }
    },
    onPreviewNode: (nodeId) => {
        void previewDerivedGraphNode(nodeId);
    },
    onSelectNode: (node) => {
        if (!els.deriveGraphNodePreview || els.deriveGraphNodePreview.classList.contains("hidden")) return;
        if (!node) return;
        if (deriveGraphEditor.isNodeConfigured(node)) {
            void previewDerivedGraphNode(node.id);
        } else {
            const meta = deriveGraphEditor.getNodeMeta(node.op) || { title: node.op, glyph: "?", color: "#64748b" };
            deriveGraphEditor.setPreviewState(node.id, null);
            els.deriveGraphNodePreview.innerHTML = `
                <div class="dgraph-node-preview-header">
                    <div class="dgraph-node-preview-title">
                        <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                        <strong>${escapeHtml(node.label || meta.title)}</strong>
                        <span class="form-hint">(${escapeHtml(node.id)})</span>
                    </div>
                    <div class="dgraph-node-preview-actions">
                        <button type="button" class="btn-mini" data-node-prev-close>Close</button>
                    </div>
                </div>
                <div class="form-hint">Connect upstream inputs or configure this node to preview its results.</div>
            `;
            els.deriveGraphNodePreview.querySelector("[data-node-prev-close]")?.addEventListener("click", clearDerivedGraphNodePreview);
        }
    }
});

function extractPreviewColumnsAndRows(previewData) {
    const schemaCols = Array.isArray(previewData?.schema?.columns) ? previewData.schema.columns : [];
    const cols = schemaCols.length > 0
        ? schemaCols.map(c => ({ name: c.name, datasheetType: c.datasheetType || "" }))
        : (previewData?.columns || []).map(c => typeof c === "string"
            ? { name: c, datasheetType: "" }
            : { name: c?.name || "", datasheetType: c?.datasheetType || "" });
    const rows = previewData?.rows || [];
    const total = previewData?.rowCount ?? rows.length;
    return { cols, rows, total };
}

function renderPreviewTableHtml(cols, rows, maxRows = 5) {
    if (cols.length === 0) {
        return `<div class="form-hint">No columns returned.</div>`;
    }
    const headHtml = cols.map(c =>
        `<th>${escapeHtml(c.name)}${c.datasheetType ? ` <small>(${escapeHtml(c.datasheetType)})</small>` : ""}</th>`
    ).join("");
    const sample = rows.slice(0, maxRows);
    const bodyHtml = sample.length === 0
        ? `<tr><td colspan="${cols.length}" class="form-hint">Query returned 0 rows.</td></tr>`
        : sample.map(r =>
            `<tr>${cols.map(c => `<td>${escapeHtml(r[c.name] == null ? "" : String(r[c.name]))}</td>`).join("")}</tr>`
        ).join("");
    return `<table class="preview-mini-table"><thead><tr>${headHtml}</tr></thead><tbody>${bodyHtml}</tbody></table>`;
}

function clearDerivedGraphNodePreview() {
    deriveNodePreviewSeq++;
    window.clearTimeout(deriveNodePreviewTimer);
    if (els.deriveGraphNodePreview) {
        els.deriveGraphNodePreview.classList.add("hidden");
        els.deriveGraphNodePreview.innerHTML = "";
    }
    deriveGraphEditor.clearPreviews();
}

async function previewDerivedGraphNode(nodeId) {
    if (!nodeId || !els.deriveGraphNodePreview) return;
    const graph = deriveGraphEditor.getSpec();
    const node = (graph.nodes || []).find(n => n.id === nodeId);
    if (!node) {
        clearDerivedGraphNodePreview();
        return;
    }
    const seq = ++deriveNodePreviewSeq;
    const meta = deriveGraphEditor.getNodeMeta(node.op) || { title: node.op, glyph: "?", color: "#64748b" };
    const nodeTitle = escapeHtml(node.label || meta.title);
    const isOut = graph.outputNodeId === nodeId;

    els.deriveGraphNodePreview.classList.remove("hidden");
    els.deriveGraphNodePreview.innerHTML = `
        <div class="dgraph-node-preview-header">
            <div class="dgraph-node-preview-title">
                <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                <strong>${nodeTitle}</strong>
                <span class="form-hint">(${escapeHtml(nodeId)})</span>
                <span class="form-hint">Evaluating node…</span>
            </div>
            <div class="dgraph-node-preview-actions">
                <button type="button" class="btn-mini" data-node-prev-close>Close</button>
            </div>
        </div>
    `;
    els.deriveGraphNodePreview.querySelector("[data-node-prev-close]")?.addEventListener("click", clearDerivedGraphNodePreview);

    const payload = {
        id: els.deriveId?.value.trim() || state.deriveEditingId || "preview-node",
        kind: els.deriveKind?.value || "CROSS_SOURCE_SQL",
        sourceDatasourceId: els.deriveKind?.value === "SQL_QUERY" ? (els.deriveSourceDs?.value || null) : null,
        definitionMode: "GRAPH",
        graph: { ...graph, outputNodeId: nodeId }
    };

    const res = await apiJson("/api/v1/views/preview", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Preview graph node ${nodeId}`,
        isMutation: false
    });
    if (seq !== deriveNodePreviewSeq) return;

    if (!res.ok) {
        deriveGraphEditor.setPreviewState(nodeId, null);
        els.deriveGraphNodePreview.innerHTML = `
            <div class="dgraph-node-preview-header">
                <div class="dgraph-node-preview-title">
                    <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                    <strong>${nodeTitle}</strong>
                    <span class="form-hint">(${escapeHtml(nodeId)})</span>
                </div>
                <div class="dgraph-node-preview-actions">
                    <button type="button" class="btn-mini" data-node-prev-refresh>Refresh</button>
                    <button type="button" class="btn-mini" data-node-prev-close>Close</button>
                </div>
            </div>
            <div class="inline-status error">${escapeHtml(res.data?.error || `Node preview failed (${res.status})`)}</div>
        `;
        els.deriveGraphNodePreview.querySelector("[data-node-prev-refresh]")?.addEventListener("click", () => void previewDerivedGraphNode(nodeId));
        els.deriveGraphNodePreview.querySelector("[data-node-prev-close]")?.addEventListener("click", clearDerivedGraphNodePreview);
        return;
    }

    const { cols, rows, total } = extractPreviewColumnsAndRows(res.data);
    const maxRows = 25;
    const compiledSql = res.data.compiledSql || "";
    deriveGraphEditor.setPreviewState(nodeId, { rowCount: total, colCount: cols.length, stale: false });

    els.deriveGraphNodePreview.innerHTML = `
        <div class="dgraph-node-preview-header">
            <div class="dgraph-node-preview-title">
                <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                <strong>${nodeTitle}</strong>
                <span class="form-hint">(${escapeHtml(nodeId)})</span>
                <span class="dgraph-node-preview-stats">${total} row(s), ${cols.length} column(s)${rows.length > maxRows ? ` (showing first ${maxRows})` : ""}</span>
            </div>
            <div class="dgraph-node-preview-actions">
                ${isOut ? "" : `<button type="button" class="btn-mini" data-node-prev-output>Set Output</button>`}
                <button type="button" class="btn-mini" data-node-prev-refresh>Refresh</button>
                <button type="button" class="btn-mini" data-node-prev-close>Close</button>
            </div>
        </div>
        ${compiledSql ? `<div class="dgraph-node-preview-sql" title="${escapeHtml(compiledSql)}"><code>${escapeHtml(compiledSql)}</code></div>` : ""}
        <div class="dgraph-node-preview-table-wrap">${renderPreviewTableHtml(cols, rows, maxRows)}</div>
    `;
    els.deriveGraphNodePreview.querySelector("[data-node-prev-output]")?.addEventListener("click", () => {
        const cur = deriveGraphEditor.getSpec();
        cur.outputNodeId = nodeId;
        deriveGraphEditor.setSpec(cur, deriveGraphEditor.nodeSchemas, els.deriveGraphTutorialD?.textContent || "");
        deriveGraphEditor.setPreviewState(nodeId, { rowCount: total, colCount: cols.length, stale: false });
        void refreshDerivedGraphMetadata();
        void previewDerivedGraphNode(nodeId);
    });
    els.deriveGraphNodePreview.querySelector("[data-node-prev-refresh]")?.addEventListener("click", () => void previewDerivedGraphNode(nodeId));
    els.deriveGraphNodePreview.querySelector("[data-node-prev-close]")?.addEventListener("click", clearDerivedGraphNodePreview);
}

const deriveQbeEditor = new DerivedQbeEditor({
    rootEl: els.deriveQbeRoot,
    getDatasources: () => listAllDatasourcesForDerivation(state.deriveEditingId),
    fetchTables: async (dsId) => {
        let tables = await fetchTablesForDatasource(dsId, []);
        if (String(dsId || "").toLowerCase() === "views" && state.deriveEditingId) {
            tables = tables.filter(t => t.toLowerCase() !== state.deriveEditingId.toLowerCase());
        }
        return tables;
    },
    fetchColumns: fetchColumnsForDatasourceTable,
    onChange: () => {
        if (pendingModeSwitch) {
            clearPendingModeSwitch();
            setDeriveModeWarning([]);
        }
    }
});

let pendingModeSwitch = null;

function deriveModeLabel(mode) {
    switch (mode) {
        case "SQL": return "SQL";
        case "GRAPH": return "Relational Graph";
        case "QBE": return "Query-by-Example (QBE)";
        default: return mode;
    }
}

function clearPendingModeSwitch() {
    pendingModeSwitch = null;
}

function setDeriveModeWarning(warnings = [], confirmState = null) {
    if (!els.deriveModeWarning) return;
    if ((!warnings || warnings.length === 0) && !confirmState) {
        els.deriveModeWarning.innerHTML = "";
        els.deriveModeWarning.classList.add("hidden");
        return;
    }
    els.deriveModeWarning.innerHTML = "";
    const msgDiv = document.createElement("div");
    msgDiv.className = "derive-mode-warn-text";
    msgDiv.textContent = warnings.join(" ");
    els.deriveModeWarning.appendChild(msgDiv);

    if (confirmState) {
        const actions = document.createElement("div");
        actions.className = "derive-mode-warn-actions";

        const proceedBtn = document.createElement("button");
        proceedBtn.type = "button";
        proceedBtn.id = "derive-mode-confirm-btn";
        proceedBtn.className = "btn btn-primary btn-sm";
        proceedBtn.textContent = `Enter ${deriveModeLabel(confirmState.targetMode)} Anyway`;
        proceedBtn.addEventListener("click", () => void confirmPendingModeSwitch());

        const cancelBtn = document.createElement("button");
        cancelBtn.type = "button";
        cancelBtn.id = "derive-mode-cancel-btn";
        cancelBtn.className = "btn btn-secondary btn-sm";
        cancelBtn.textContent = `Stay in ${deriveModeLabel(state.deriveMode)}`;
        cancelBtn.addEventListener("click", () => {
            clearPendingModeSwitch();
            setDeriveModeWarning([]);
        });

        actions.append(proceedBtn, cancelBtn);
        els.deriveModeWarning.appendChild(actions);
    }
    els.deriveModeWarning.classList.remove("hidden");
}

function setDeriveModeUi(mode) {
    state.deriveMode = mode;
    if (els.deriveModeBtnSql) els.deriveModeBtnSql.classList.toggle("active", mode === "SQL");
    if (els.deriveModeBtnGraph) els.deriveModeBtnGraph.classList.toggle("active", mode === "GRAPH");
    if (els.deriveModeBtnQbe) els.deriveModeBtnQbe.classList.toggle("active", mode === "QBE");
    if (els.derivePaneSql) els.derivePaneSql.classList.toggle("hidden", mode !== "SQL");
    if (els.derivePaneGraph) els.derivePaneGraph.classList.toggle("hidden", mode !== "GRAPH");
    if (els.derivePaneQbe) els.derivePaneQbe.classList.toggle("hidden", mode !== "QBE");
    if (mode !== "GRAPH") {
        clearDerivedGraphNodePreview();
    }
}

async function applyTranslatedSourceAndInputs(translated) {
    if (!translated) return;
    if (translated.kind && els.deriveKind) {
        els.deriveKind.value = translated.kind;
    }
    if (translated.sourceDatasourceId && els.deriveSourceDs) {
        populateDeriveSingleSourceSelect(translated.sourceDatasourceId);
    }
    if (Array.isArray(translated.inputs) && els.deriveInputsList) {
        els.deriveInputsList.innerHTML = "";
        for (const inp of translated.inputs) {
            await addDeriveInputRow(inp);
        }
        if (translated.inputs.length === 0 && els.deriveKind?.value === "CROSS_SOURCE_SQL") {
            await addDeriveInputRow({});
        }
    }
    if (typeof translated.sql === "string" && els.deriveSql) {
        els.deriveSql.value = translated.sql;
    }
    syncDeriveKindAndEditableUi();
}

async function refreshDerivedGraphMetadata() {
    const graph = deriveGraphEditor.getSpec();
    if (!graph.nodes || graph.nodes.length === 0) {
        deriveGraphEditor.setTutorialD("");
        return;
    }
    const res = await apiJson("/api/v1/views/translate", {
        method: "POST",
        body: JSON.stringify({
            sourceMode: "GRAPH",
            targetMode: "GRAPH",
            kind: els.deriveKind?.value || "CROSS_SOURCE_SQL",
            sourceDatasourceId: els.deriveSourceDs?.value || null,
            graph
        }),
        actionLabel: "Sync relational graph",
        isMutation: false
    });
    if (res.ok && res.data) {
        deriveGraphEditor.setTutorialD(res.data.tutorialD || "");
        deriveGraphEditor.setNodeSchemas(res.data.nodeSchemas || {});
        if (typeof res.data.sql === "string" && els.deriveSql) {
            els.deriveSql.value = res.data.sql;
        }
    }
}

async function enterDeriveModeWithTranslation(targetMode, tr, warnings = []) {
    await applyTranslatedSourceAndInputs(tr);
    if (targetMode === "GRAPH") {
        deriveGraphEditor.setSpec(tr.graph, tr.nodeSchemas || {}, tr.tutorialD || "");
    } else if (targetMode === "QBE") {
        await deriveQbeEditor.setSpec(tr.qbe);
    }
    setDeriveModeUi(targetMode);
    setDeriveModeWarning(warnings);
}

async function confirmPendingModeSwitch() {
    if (!pendingModeSwitch) return;
    const { targetMode, translated, warnings } = pendingModeSwitch;
    clearPendingModeSwitch();
    if (translated) {
        await enterDeriveModeWithTranslation(targetMode, translated, warnings);
    } else {
        setDeriveModeUi(targetMode);
        setDeriveModeWarning([]);
    }
}

async function switchDeriveMode(targetMode) {
    if (!targetMode || targetMode === state.deriveMode) {
        clearPendingModeSwitch();
        setDeriveModeWarning([]);
        return;
    }
    setDeriveError("");
    clearPendingModeSwitch();
    setDeriveModeWarning([]);

    const payload = readDerivedPayload();
    const isEmptySource = (state.deriveMode === "GRAPH" && (payload.graph?.nodes?.length || 0) === 0)
        || (state.deriveMode === "QBE" && (payload.qbe?.tables?.length || 0) === 0)
        || (state.deriveMode === "SQL" && !payload.sql);
    if (isEmptySource) {
        setDeriveModeUi(targetMode);
        return;
    }

    const res = await apiJson("/api/v1/views/translate", {
        method: "POST",
        body: JSON.stringify({
            sourceMode: state.deriveMode,
            targetMode,
            kind: payload.kind,
            sourceDatasourceId: payload.sourceDatasourceId,
            inputs: payload.inputs,
            sql: payload.sql,
            graph: payload.graph,
            qbe: payload.qbe
        }),
        actionLabel: `Switch view mode to ${targetMode}`,
        isMutation: false
    });
    if (!res.ok) {
        const errMsg = res.data?.error || `Translation failed (${res.status})`;
        pendingModeSwitch = { targetMode, translated: null, warnings: [] };
        setDeriveModeWarning(
            [`Cannot translate your ${deriveModeLabel(state.deriveMode)} definition to ${deriveModeLabel(targetMode)}: ${errMsg}. Switching now will lose unsaved edits in ${deriveModeLabel(state.deriveMode)}. Are you OK entering ${deriveModeLabel(targetMode)} mode, or would you like to choose another mode?`],
            { targetMode }
        );
        return;
    }
    const tr = res.data;
    const warnings = Array.isArray(tr.warnings) ? tr.warnings.filter(Boolean) : [];
    const hasLoss = tr.lossless === false || warnings.length > 0;
    if (hasLoss) {
        pendingModeSwitch = { targetMode, translated: tr, warnings };
        const detail = warnings.length > 0
            ? warnings.join(" ")
            : `Some parts of the current ${deriveModeLabel(state.deriveMode)} definition cannot be represented losslessly.`;
        setDeriveModeWarning(
            [`Switching to ${deriveModeLabel(targetMode)} will result in lost definition: ${detail} Are you OK entering ${deriveModeLabel(targetMode)} mode, or would you like to choose another mode?`],
            { targetMode }
        );
        return;
    }
    await enterDeriveModeWithTranslation(targetMode, tr, []);
}

async function openCreateDerivedModal() {
    if (!els.deriveModal) return;
    deriveSchemaCache.clear();
    clearPendingModeSwitch();
    state.deriveEditingId = null;
    if (els.deriveModalTitle) els.deriveModalTitle.textContent = "Create View";
    els.deriveId.value = "";
    els.deriveId.disabled = false;
    if (els.deriveRenameWrap) els.deriveRenameWrap.classList.add("hidden");
    if (els.deriveRenameInput) els.deriveRenameInput.value = "";
    els.deriveKind.value = "CROSS_SOURCE_SQL";
    populateDeriveSingleSourceSelect(getActiveDatasourceId() || null);
    els.deriveInputsList.innerHTML = "";

    const defaultDs = getActiveDatasourceId() || (state.cellInfo?.datasources?.[0]?.id || "");
    const defaultTable = state.activeView?.table || null;
    if (defaultDs) {
        const rawAlias = (defaultTable || "src").toLowerCase().replace(/[^a-z0-9_]+/g, "_");
        await addDeriveInputRow({
            alias: /^[a-z_]/.test(rawAlias) ? rawAlias : `t_${rawAlias}`,
            datasourceId: defaultDs,
            tableName: defaultTable
        });
    } else {
        await addDeriveInputRow({});
    }
    const firstAlias = els.deriveInputsList.querySelector(".derive-in-alias")?.value || "src";
    els.deriveSql.value = `SELECT * FROM ${firstAlias}`;
    if (els.deriveParamsList) els.deriveParamsList.innerHTML = "";
    els.derivePk.value = "";
    els.deriveDescription.value = "";
    els.deriveMaterialized.checked = false;
    els.deriveEditable.checked = false;
    els.deriveReadonly.checked = false;
    if (els.deriveDeleteBtn) els.deriveDeleteBtn.classList.add("hidden");
    els.deriveSubmit.textContent = "Create View";
    els.derivePreviewBox.classList.add("hidden");
    els.derivePreviewBox.innerHTML = "";
    clearDerivedGraphNodePreview();
    setDeriveError("");
    setDeriveModeWarning([]);
    deriveGraphEditor.setSpec({ nodes: [], edges: [], outputNodeId: null }, {}, "");
    await deriveQbeEditor.setSpec({ tables: [], computedColumns: [], conditionBox: [], distinct: false, limit: null });
    setDeriveModeUi("SQL");
    syncDeriveKindAndEditableUi();
    openWorkspacePanel(els.deriveModal);
    els.deriveId.focus();
}

async function openEditDerivedModal(derivedSummary) {
    if (!els.deriveModal || !derivedSummary) return;
    deriveSchemaCache.clear();
    clearPendingModeSwitch();
    state.deriveEditingId = derivedSummary.id;
    if (els.deriveModalTitle) els.deriveModalTitle.textContent = `Edit View · ${derivedSummary.id}`;
    els.deriveId.value = derivedSummary.id;
    els.deriveId.disabled = true;
    if (els.deriveRenameWrap) els.deriveRenameWrap.classList.remove("hidden");
    if (els.deriveRenameInput) els.deriveRenameInput.value = derivedSummary.id || "";
    els.deriveKind.value = derivedSummary.kind || "CROSS_SOURCE_SQL";
    populateDeriveSingleSourceSelect(derivedSummary.sourceDatasourceId || null);
    els.deriveInputsList.innerHTML = "";
    for (const inp of derivedSummary.inputs || []) {
        await addDeriveInputRow(inp);
    }
    if ((derivedSummary.inputs || []).length === 0 && els.deriveKind.value === "CROSS_SOURCE_SQL") {
        await addDeriveInputRow({});
    }
    els.deriveSql.value = derivedSummary.sql || "";
    if (els.deriveParamsList) {
        els.deriveParamsList.innerHTML = "";
        for (const p of derivedSummary.parameters || []) {
            addDeriveParamRow(p);
        }
    }
    els.derivePk.value = derivedSummary.primaryKeyColumn || "";
    els.deriveDescription.value = derivedSummary.description || "";
    els.deriveMaterialized.checked = Boolean(derivedSummary.materialized);
    els.deriveReadonly.checked = Boolean(derivedSummary.configuredReadOnly);
    els.deriveEditable.checked = Boolean(derivedSummary.editable);
    if (els.deriveDeleteBtn) els.deriveDeleteBtn.classList.remove("hidden");
    els.deriveSubmit.textContent = "Save View Changes";
    els.derivePreviewBox.classList.add("hidden");
    els.derivePreviewBox.innerHTML = "";
    clearDerivedGraphNodePreview();
    setDeriveError("");
    setDeriveModeWarning([]);
    syncDeriveKindAndEditableUi();

    const mode = (derivedSummary.definitionMode || "SQL").toUpperCase();
    if (mode === "GRAPH" && derivedSummary.graph) {
        deriveGraphEditor.setSpec(derivedSummary.graph, {}, "");
        setDeriveModeUi("GRAPH");
        void refreshDerivedGraphMetadata();
    } else if (mode === "QBE" && derivedSummary.qbe) {
        await deriveQbeEditor.setSpec(derivedSummary.qbe);
        setDeriveModeUi("QBE");
    } else {
        setDeriveModeUi("SQL");
    }
    openWorkspacePanel(els.deriveModal);
}

async function renameDerivedView() {
    const editingId = state.deriveEditingId;
    if (!editingId) return;
    const newId = (els.deriveRenameInput?.value || "").trim();
    setDeriveError("");
    if (!newId) {
        setDeriveError("Enter a new View name before renaming.");
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "derived" && state.activeView.id === editingId;
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/views/${encodeURIComponent(editingId)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename View '${editingId}' to '${newId}'`,
        retryFn: () => renameDerivedView(),
        isMutation: true
    }));
    if (!res.ok) {
        setDeriveError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["derived"], editingId, finalId);
    closeWorkspacePanel(els.deriveModal);
    await loadCellInfo({ autoOpenDefault: !wasActive });
    const saved = (state.cellInfo?.derivedDatasources || []).find(d => d.id === finalId);
    if (saved && (wasActive || !state.activeView)) {
        await openDerivedTable(saved);
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed View '${editingId}' to '${finalId}' (${refsTotal} internal reference(s) updated).`);
}

function addDeriveParamRow(param = {}) {
    if (!els.deriveParamsList) return;
    const row = document.createElement("div");
    row.className = "derive-param-row";

    const nameInput = document.createElement("input");
    nameInput.type = "text";
    nameInput.className = "derive-param-name";
    nameInput.placeholder = "param_name";
    nameInput.value = param.name || "";
    nameInput.setAttribute("aria-label", "Parameter name");

    const typeSelect = document.createElement("select");
    typeSelect.className = "derive-param-type";
    typeSelect.setAttribute("aria-label", "Parameter type");
    for (const t of ["STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "UUID"]) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        typeSelect.appendChild(opt);
    }
    typeSelect.value = (param.type || "STRING").toUpperCase();

    const labelInput = document.createElement("input");
    labelInput.type = "text";
    labelInput.className = "derive-param-label";
    labelInput.placeholder = "Prompt label (opt)";
    labelInput.value = param.label || "";
    labelInput.setAttribute("aria-label", "Parameter label");

    const defaultInput = document.createElement("input");
    defaultInput.type = "text";
    defaultInput.className = "derive-param-default";
    defaultInput.placeholder = "Default (opt)";
    defaultInput.value = param.defaultValue ?? "";
    defaultInput.setAttribute("aria-label", "Parameter default value");

    const reqLabel = document.createElement("label");
    reqLabel.className = "derive-param-req-label";
    reqLabel.title = "Require a value when opening or invoking this View";
    const reqCb = document.createElement("input");
    reqCb.type = "checkbox";
    reqCb.className = "derive-param-required";
    reqCb.checked = param.required !== false;
    reqLabel.append(reqCb, "Req");

    const rmBtn = document.createElement("button");
    rmBtn.type = "button";
    rmBtn.className = "btn-danger-mini";
    rmBtn.textContent = "×";
    rmBtn.title = "Remove parameter";
    rmBtn.addEventListener("click", () => row.remove());

    row.append(nameInput, typeSelect, labelInput, defaultInput, reqLabel, rmBtn);
    els.deriveParamsList.appendChild(row);
}

function readDeriveParameters() {
    if (!els.deriveParamsList) return [];
    const params = [];
    const seen = new Set();
    for (const row of els.deriveParamsList.querySelectorAll(".derive-param-row")) {
        let name = (row.querySelector(".derive-param-name")?.value || "").trim();
        if (name.startsWith(":")) name = name.slice(1).trim();
        if (!name || seen.has(name.toLowerCase())) continue;
        seen.add(name.toLowerCase());
        const type = row.querySelector(".derive-param-type")?.value || "STRING";
        const label = (row.querySelector(".derive-param-label")?.value || "").trim() || null;
        const defaultRaw = row.querySelector(".derive-param-default")?.value ?? "";
        const defaultValue = defaultRaw === "" ? null : defaultRaw;
        const required = Boolean(row.querySelector(".derive-param-required")?.checked);
        params.push({ name, type, label, defaultValue, required });
    }
    return params;
}

async function detectDeriveParametersFromQuery() {
    setDeriveError("");
    const payload = readDerivedPayload();
    let sql = payload.sql;
    if (payload.definitionMode !== "SQL") {
        const compiled = await compileActiveModeIntoPayload(payload);
        if (!compiled.ok) {
            setDeriveError(compiled.error);
            return;
        }
        sql = compiled.payload.sql;
    }
    const found = extractSqlParamNamesClient(sql);
    const existing = new Set(readDeriveParameters().map(p => p.name.toLowerCase()));
    let added = 0;
    for (const name of found) {
        if (!existing.has(name.toLowerCase())) {
            addDeriveParamRow({ name, type: "STRING", required: true });
            existing.add(name.toLowerCase());
            added++;
        }
    }
    if (found.length === 0) {
        showBanner("ok", "No :parameter placeholders found in query.");
    } else if (added > 0) {
        showBanner("ok", `Added ${added} parameter(s) detected from query.`);
    }
}

function readDerivedPayload() {
    const id = els.deriveId.value.trim();
    const kind = els.deriveKind.value;
    const sourceDatasourceId = kind === "SQL_QUERY" ? (els.deriveSourceDs.value || null) : null;
    const inputs = [];
    if (kind === "CROSS_SOURCE_SQL") {
        for (const row of els.deriveInputsList.querySelectorAll(".derive-input-row")) {
            const alias = row.querySelector(".derive-in-alias").value.trim();
            const datasourceId = row.querySelector(".derive-in-ds").value;
            const table = row.querySelector(".derive-in-table").value;
            if (alias && datasourceId && table) {
                inputs.push({ alias, datasourceId, tableName: table });
            }
        }
    }
    const mode = state.deriveMode || "SQL";
    return {
        id: id || (state.deriveEditingId || ""),
        kind,
        sourceDatasourceId,
        inputs,
        sql: els.deriveSql.value.trim(),
        definitionMode: mode,
        graph: mode === "GRAPH" ? deriveGraphEditor.getSpec() : null,
        qbe: mode === "QBE" ? deriveQbeEditor.getSpec() : null,
        parameters: readDeriveParameters(),
        primaryKeyColumn: els.derivePk.value.trim() || null,
        materialized: Boolean(els.deriveMaterialized.checked),
        editable: Boolean(els.deriveMaterialized.checked && els.deriveEditable.checked && !els.deriveReadonly.checked),
        readOnly: Boolean(els.deriveReadonly.checked),
        description: els.deriveDescription.value.trim() || null
    };
}

async function compileActiveModeIntoPayload(payload) {
    if (payload.definitionMode === "SQL") {
        if (!payload.sql) {
            return { ok: false, error: "SQL query is required." };
        }
        return { ok: true, payload };
    }
    const res = await apiJson("/api/v1/views/translate", {
        method: "POST",
        body: JSON.stringify({
            sourceMode: payload.definitionMode,
            targetMode: payload.definitionMode,
            kind: payload.kind,
            sourceDatasourceId: payload.sourceDatasourceId,
            inputs: payload.inputs,
            sql: payload.sql,
            graph: payload.graph,
            qbe: payload.qbe
        }),
        actionLabel: `Compile ${payload.definitionMode} derivation`,
        isMutation: false
    });
    if (!res.ok) {
        return { ok: false, error: res.data?.error || `Failed compiling ${payload.definitionMode} definition` };
    }
    const tr = res.data;
    await applyTranslatedSourceAndInputs(tr);
    if (payload.definitionMode === "GRAPH") {
        deriveGraphEditor.setTutorialD(tr.tutorialD || "");
        deriveGraphEditor.setNodeSchemas(tr.nodeSchemas || {});
    }
    return {
        ok: true,
        payload: {
            ...payload,
            kind: tr.kind || payload.kind,
            sourceDatasourceId: tr.sourceDatasourceId ?? payload.sourceDatasourceId,
            inputs: tr.inputs || payload.inputs,
            sql: tr.sql || payload.sql
        }
    };
}

async function runPreviewDerivedWithParams(payload, paramValues = {}) {
    els.derivePreviewBox.classList.remove("hidden");
    els.derivePreviewBox.innerHTML = `<span class="form-hint">Running derivation preview…</span>`;
    const res = await apiJson("/api/v1/views/preview", {
        method: "POST",
        body: JSON.stringify({ ...payload, paramValues }),
        actionLabel: "Preview view",
        retryFn: () => runPreviewDerivedWithParams(payload, paramValues),
        isMutation: false
    });
    if (!res.ok) {
        els.derivePreviewBox.classList.add("hidden");
        setDeriveError(res.data?.error || `Preview failed (${res.status})`);
        return;
    }
    const { cols, rows, total } = extractPreviewColumnsAndRows(res.data);
    els.derivePreviewBox.innerHTML = `
        <div><strong>Preview:</strong> ${total} row(s), ${cols.length} column(s)${rows.length > 5 ? " (showing first 5)" : ""}</div>
        <div style="overflow-x:auto">${renderPreviewTableHtml(cols, rows, 5)}</div>
    `;
}

async function previewDerivedDatasource() {
    setDeriveError("");
    const rawPayload = readDerivedPayload();
    if (!rawPayload.id) rawPayload.id = "preview-temp";
    const compiled = await compileActiveModeIntoPayload(rawPayload);
    if (!compiled.ok) {
        setDeriveError(compiled.error);
        return;
    }
    const payload = compiled.payload;
    const params = getEffectiveViewParameters(payload);
    if (params.length > 0) {
        const vals = getEffectiveViewParamValues(payload.id, params);
        if (!hasAllRequiredViewParams(params, vals)) {
            openViewParamsModal(payload, {
                mode: "preview",
                onConfirm: async (entered) => {
                    await runPreviewDerivedWithParams(payload, entered);
                }
            });
            return;
        }
        await runPreviewDerivedWithParams(payload, vals);
        return;
    }
    await runPreviewDerivedWithParams(payload, {});
}

async function submitDerivedDatasource() {
    setDeriveError("");
    const rawPayload = readDerivedPayload();
    const editingId = state.deriveEditingId;
    if (!editingId && !rawPayload.id) {
        setDeriveError("View name is required.");
        return;
    }
    const compiled = await compileActiveModeIntoPayload(rawPayload);
    if (!compiled.ok) {
        setDeriveError(compiled.error);
        return;
    }
    const payload = compiled.payload;
    const params = getEffectiveViewParameters(payload);
    const paramValues = params.length > 0 ? getEffectiveViewParamValues(payload.id, params) : {};
    const res = editingId
        ? await apiJson(`/api/v1/views/${encodeURIComponent(editingId)}`, {
            method: "PATCH",
            body: JSON.stringify({ ...payload, refresh: true, paramValues }),
            actionLabel: `Update view ${editingId}`,
            retryFn: () => submitDerivedDatasource(),
            isMutation: true
        })
        : await apiJson("/api/v1/views", {
            method: "POST",
            body: JSON.stringify({ ...payload, refresh: true, paramValues }),
            actionLabel: `Create view ${payload.id}`,
            retryFn: () => submitDerivedDatasource(),
            isMutation: true
        });
    if (!res.ok) {
        setDeriveError(res.data?.error || `Save view failed (${res.status})`);
        return;
    }
    clearPendingModeSwitch();
    closeWorkspacePanel(els.deriveModal);
    await loadCellInfo();
    const saved = (state.cellInfo?.derivedDatasources || []).find(d => d.id === res.data.id);
    if (saved) {
        await openDerivedTable(saved);
    }
    showBanner("ok", editingId
        ? `Updated view '${editingId}'.`
        : `Created view '${res.data.id}'.`);
}

async function refreshDerivedDatasource(id, options = {}) {
    const derivedSummary = (state.cellInfo?.derivedDatasources || []).find(d => d.id === id)
        || (state.activeView?.kind === "derived" && state.activeView.id === id ? state.activeView.meta : null);
    const viewParams = getEffectiveViewParameters(derivedSummary);
    let paramValues = options.paramValues || null;
    if (!paramValues && viewParams.length > 0) {
        paramValues = getEffectiveViewParamValues(id, viewParams);
        if (!hasAllRequiredViewParams(viewParams, paramValues)) {
            openViewParamsModal(derivedSummary, { mode: "refresh" });
            return false;
        }
    }
    const res = await apiJson(`/api/v1/views/${encodeURIComponent(id)}/refresh`, {
        method: "POST",
        body: paramValues ? JSON.stringify({ paramValues }) : undefined,
        actionLabel: `Recompute view ${id}`,
        retryFn: () => refreshDerivedDatasource(id, options),
        isMutation: true
    });
    if (!res.ok) {
        if (res.status === 400 && res.data?.code === "MISSING_VIEW_PARAMETERS" && derivedSummary) {
            openViewParamsModal(derivedSummary, { mode: "refresh" });
            return false;
        }
        if (!res.networkError) {
            showBanner("error", `Failed to recompute view '${id}': ${res.data?.error || res.status}`);
        }
        return false;
    }
    await loadCellInfo();
    if (state.activeView && state.activeView.kind === "derived" && state.activeView.id === id) {
        const updated = (state.cellInfo?.derivedDatasources || []).find(d => d.id === id);
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
        }
        if (!options.quiet) {
            await reloadActiveViewRows();
        }
    }
    if (!options.quiet) {
        showBanner("ok", `Recomputed view '${id}' (${res.data.lastRowCount ?? 0} row(s)).`);
    }
    return true;
}

async function deleteDerivedDatasource(id) {
    if (!confirmDestructiveAction(`Permanently delete View '${id}'?`)) {
        return;
    }
    const res = await apiJson(`/api/v1/views/${encodeURIComponent(id)}`, {
        method: "DELETE",
        actionLabel: `Delete view ${id}`,
        retryFn: () => deleteDerivedDatasource(id),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to delete view '${id}': ${res.data?.error || res.status}`);
        }
        return;
    }
    if (els.deriveModal && !els.deriveModal.classList.contains("hidden") && state.deriveEditingId === id) {
        closeWorkspacePanel(els.deriveModal);
    }
    if (state.activeView && state.activeView.kind === "derived" && state.activeView.id === id) {
        clearWorkspaceGrid();
    }
    await loadCellInfo();
    showBanner("ok", `Deleted view '${id}'.`);
}

// ==================== SQL Schema Management Modal ====================

function setSchemaError(msg = "") {
    if (!els.schemaError) return;
    if (!msg) {
        els.schemaError.textContent = "";
        els.schemaError.classList.add("hidden");
    } else {
        els.schemaError.textContent = msg;
        els.schemaError.classList.remove("hidden");
    }
}

function setSchemaOk(msg = "") {
    if (!els.schemaStatusOk) return;
    if (!msg) {
        els.schemaStatusOk.textContent = "";
        els.schemaStatusOk.classList.add("hidden");
    } else {
        els.schemaStatusOk.textContent = msg;
        els.schemaStatusOk.classList.remove("hidden");
    }
}

function switchSchemaTab(tab = "structure") {
    state.schemaModalTab = tab;
    const isStruct = tab === "structure";
    const isLkp = tab === "lookups";
    const isMig = tab === "migrations";
    if (els.schemaTabBtnStructure) els.schemaTabBtnStructure.classList.toggle("active", isStruct);
    if (els.schemaTabBtnLookups) els.schemaTabBtnLookups.classList.toggle("active", isLkp);
    if (els.schemaTabBtnMigrations) els.schemaTabBtnMigrations.classList.toggle("active", isMig);
    if (els.schemaTabStructure) els.schemaTabStructure.classList.toggle("hidden", !isStruct);
    if (els.schemaTabLookups) els.schemaTabLookups.classList.toggle("hidden", !isLkp);
    if (els.schemaTabMigrations) els.schemaTabMigrations.classList.toggle("hidden", !isMig);

    if (isLkp) {
        void renderSchemaLookupsTab();
    } else if (isMig) {
        void loadSchemaMigrationsTab();
    }
}

function renderSchemaColumnsEditor() {
    if (!els.schemaColumnsList || !state.schema) return;
    els.schemaColumnsList.innerHTML = "";
    const cols = state.schema.columns || [];
    for (const col of cols) {
        const row = document.createElement("div");
        row.className = "schema-col-row";
        row.dataset.columnName = col.name;

        const nameSpan = document.createElement("div");
        nameSpan.className = "schema-col-name";
        nameSpan.textContent = col.name;
        nameSpan.title = col.name;

        const typeSpan = document.createElement("span");
        typeSpan.className = "ds-badge";
        const baseLabel = col.customType ? `${col.customType} (${col.datasheetType})` : col.datasheetType;
        typeSpan.textContent = col.primaryKey
            ? `${baseLabel}·PK${col.datasheetType === "UUID" && col.autoGenerated ? "·Auto" : ""}`
            : baseLabel;

        const customSelect = document.createElement("select");
        customSelect.className = "schema-col-custom-type-select";
        customSelect.setAttribute("aria-label", `Custom Datasheet type for column ${col.name}`);
        const baseOpt = document.createElement("option");
        baseOpt.value = "";
        baseOpt.textContent = `(${col.datasheetType})`;
        customSelect.appendChild(baseOpt);
        for (const t of (state.datasheetTypes || []).filter(t => !t.builtIn)) {
            const opt = document.createElement("option");
            opt.value = t.name;
            opt.textContent = t.name;
            customSelect.appendChild(opt);
        }
        customSelect.value = col.customType || "";
        customSelect.addEventListener("change", () => void updateSchemaColumnType(col.name, customSelect.value));

        const renameInput = document.createElement("input");
        renameInput.type = "text";
        renameInput.className = "schema-col-rename-input";
        renameInput.value = col.name;
        renameInput.setAttribute("aria-label", `New name for column ${col.name}`);

        const renameBtn = document.createElement("button");
        renameBtn.type = "button";
        renameBtn.className = "btn-mini";
        renameBtn.textContent = "Rename";
        renameBtn.addEventListener("click", () => void submitRenameColumn(col.name, renameInput.value));

        const dropBtn = document.createElement("button");
        dropBtn.type = "button";
        dropBtn.className = "btn-danger-mini";
        dropBtn.textContent = "Drop";
        dropBtn.disabled = Boolean(col.primaryKey || cols.length <= 1);
        dropBtn.title = col.primaryKey ? "Cannot drop primary key column" : "Drop column";
        dropBtn.addEventListener("click", () => void submitDropColumn(col.name));

        row.append(nameSpan, typeSpan, customSelect, renameInput, renameBtn);
        if (col.primaryKey && col.datasheetType === "UUID") {
            const autoLabel = document.createElement("label");
            autoLabel.className = "schema-col-autogen";
            autoLabel.title = "Automatically generate UUID v4 values for this primary key on insert";
            const autoCb = document.createElement("input");
            autoCb.type = "checkbox";
            autoCb.className = "schema-col-autogen-cb";
            autoCb.checked = Boolean(col.autoGenerated);
            autoCb.setAttribute("aria-label", `Auto-generate UUID for ${col.name}`);
            autoCb.addEventListener("change", () => void updateSchemaColumnAutoGenerated(col.name, autoCb.checked));
            autoLabel.append(autoCb, "Auto UUID");
            row.appendChild(autoLabel);
        }
        row.appendChild(dropBtn);
        els.schemaColumnsList.appendChild(row);
    }
}

async function updateSchemaColumnAutoGenerated(columnName, autoGenerated) {
    if (!state.activeView || state.activeView.kind !== "sql") return;
    const { id, table } = state.activeView;
    setSchemaError("");
    setSchemaOk("");
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/columns/${encodeURIComponent(columnName)}/auto-generate`,
        {
            method: "PATCH",
            body: JSON.stringify({ autoGenerated: Boolean(autoGenerated) }),
            actionLabel: `Toggle auto-generated UUID for '${columnName}'`,
            retryFn: () => updateSchemaColumnAutoGenerated(columnName, autoGenerated),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Failed to update auto-generation (${res.status})`);
        renderSchemaColumnsEditor();
        return;
    }
    await reloadActiveViewRows();
    renderSchemaColumnsEditor();
    setSchemaOk(
        autoGenerated
            ? `Enabled automatic UUID generation for '${columnName}'.`
            : `Disabled automatic UUID generation for '${columnName}'.`
    );
    showBanner("ok", autoGenerated
        ? `Auto-generated UUID enabled on '${table}.${columnName}'.`
        : `Auto-generated UUID disabled on '${table}.${columnName}'.`);
}

async function updateSchemaColumnType(columnName, typeName) {
    if (!state.activeView || state.activeView.kind !== "sql") return;
    const { id, table } = state.activeView;
    const isClear = !typeName;
    const res = await apiJson("/api/v1/types/columns", {
        method: isClear ? "DELETE" : "PUT",
        body: JSON.stringify({
            datasourceId: id,
            tableName: table,
            columnName,
            typeName: typeName || null
        }),
        actionLabel: `Update Datasheet type for '${columnName}'`,
        retryFn: () => updateSchemaColumnType(columnName, typeName),
        isMutation: true
    });
    if (!res.ok) {
        setSchemaError(res.data?.error || `Failed to bind type (${res.status})`);
        return;
    }
    setSchemaError("");
    setSchemaOk(isClear ? `Reset column '${columnName}' to base type.` : `Bound '${columnName}' to Datasheet type '${typeName}'.`);
    await openSqlTable(id, table);
    renderSchemaColumnsEditor();
}

function ensureSchemaFkBuilderRow(resetIfTargetChanged = false) {
    if (!els.schemaFkBuilder || !state.activeView) return null;
    const { id, table } = state.activeView;
    const targetKey = `${id}::${table}`;
    let builderRow = els.schemaFkBuilder.querySelector(".fk-spec-row");
    if (!builderRow) {
        builderRow = createForeignKeyEditorRow({
            getDatasourceId: () => state.activeView?.id,
            getLocalColumns: () => (state.schema?.columns || []).map(c => c.name),
            removable: false,
            nameInputId: "schema-fk-name",
            footerAction: {
                id: "schema-fk-add-btn",
                label: "+ Add Foreign Key",
                className: "btn btn-primary",
                onClick: () => void submitAddSchemaForeignKey()
            }
        });
        builderRow.dataset.targetKey = targetKey;
        els.schemaFkBuilder.appendChild(builderRow);
    } else if (resetIfTargetChanged && builderRow.dataset.targetKey !== targetKey) {
        builderRow.dataset.targetKey = targetKey;
        builderRow._reset();
    } else {
        builderRow._refreshRefTables();
        builderRow._refreshLocalSelects();
    }
    return builderRow;
}

function renderSchemaForeignKeys() {
    if (!els.schemaFksList || !state.schema || !state.activeView) return;
    const fks = state.schema.foreignKeys || [];
    els.schemaFksList.innerHTML = "";
    if (!fks.length) {
        const hint = document.createElement("div");
        hint.className = "form-hint";
        hint.textContent = "No foreign keys defined on this table.";
        els.schemaFksList.appendChild(hint);
    } else {
        for (const fk of fks) {
            const card = document.createElement("div");
            card.className = "fk-card";
            card.dataset.fkName = fk.name;

            const info = document.createElement("div");
            info.className = "fk-card-info";

            const title = document.createElement("div");
            title.className = "fk-card-title";
            title.innerHTML = `<span>${escapeHtml(fk.name)}</span><span class="ds-badge">FK</span>`;

            const meta = document.createElement("div");
            meta.className = "fk-card-meta";
            const localCols = (fk.columns || []).join(", ");
            const refCols = (fk.referencedColumns || []).join(", ");
            meta.textContent = `(${localCols}) → ${fk.referencedTable}(${refCols}) · ON DELETE ${fk.onDelete || "NO ACTION"} · ON UPDATE ${fk.onUpdate || "NO ACTION"}`;

            info.append(title, meta);

            const dropBtn = document.createElement("button");
            dropBtn.type = "button";
            dropBtn.className = "btn-danger-mini";
            dropBtn.textContent = "Drop FK";
            dropBtn.addEventListener("click", () => void submitDropSchemaForeignKey(fk.name));

            card.append(info, dropBtn);
            els.schemaFksList.appendChild(card);
        }
    }

    ensureSchemaFkBuilderRow(false);
}

async function submitAddSchemaForeignKey() {
    if (!canAddColumns()) return;
    const { id, table } = state.activeView;
    setSchemaError("");
    setSchemaOk("");
    const builderRow = els.schemaFkBuilder?.querySelector(".fk-spec-row");
    const parsed = readForeignKeyEditorRow(builderRow);
    if (!parsed.ok) {
        setSchemaError(parsed.error);
        return;
    }
    if (parsed.empty || !parsed.value) {
        setSchemaError("Local column(s) and referenced table are required.");
        return;
    }

    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/foreign-keys`,
        {
            method: "POST",
            body: JSON.stringify(parsed.value),
            actionLabel: `Add FK on ${table} → ${parsed.value.referencedTable}`,
            retryFn: () => submitAddSchemaForeignKey(),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Add foreign key failed (${res.status})`);
        return;
    }
    builderRow?._reset();
    await reloadActiveViewRows();
    renderSchemaColumnsEditor();
    renderSchemaForeignKeys();
    setSchemaOk(`Added foreign key → ${parsed.value.referencedTable}.`);
    showBanner("ok", `Added foreign key on ${id} / ${table} → ${parsed.value.referencedTable}.`);
}

async function submitDropSchemaForeignKey(fkName) {
    if (!canAddColumns() || !fkName) return;
    const { id, table } = state.activeView;
    if (!confirmDestructiveAction(`Drop foreign key constraint '${fkName}' from table '${table}'?`)) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/foreign-keys/${encodeURIComponent(fkName)}`,
        {
            method: "DELETE",
            actionLabel: `Drop FK '${fkName}' from ${table}`,
            retryFn: () => submitDropSchemaForeignKey(fkName),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Drop foreign key failed (${res.status})`);
        return;
    }
    await reloadActiveViewRows();
    renderSchemaColumnsEditor();
    renderSchemaForeignKeys();
    setSchemaOk(`Dropped foreign key '${fkName}'.`);
    showBanner("ok", `Dropped foreign key '${fkName}' from ${table}.`);
}

function getAllDatasourcesForLookupConfig() {
    const out = [];
    const info = state.cellInfo || {};
    for (const ds of (info.datasources || [])) {
        out.push({ id: ds.id, label: `SQL: ${ds.id}`, tables: ds.tables || [] });
    }
    if ((info.derivedDatasources || []).length > 0) {
        out.push({
            id: "views",
            label: "Views: views",
            tables: info.derivedDatasources.map(d => d.id)
        });
    }
    for (const r of (info.restDatasources || [])) {
        out.push({ id: `rest:${r.id}`, label: `REST: rest:${r.id}`, tables: (r.resources || []).map(res => res.name) });
    }
    for (const ext of (info.externalDatasources || [])) {
        out.push({ id: `ds:${ext.id}`, label: `ds:// ${ext.id}`, tables: ext.tables || [] });
    }
    for (const prog of (info.programmaticDatasources || [])) {
        out.push({ id: `prog:${prog.id}`, label: `Programmatic: prog:${prog.id}`, tables: prog.tables || [] });
    }
    for (const f of (info.fileDatasources || [])) {
        out.push({ id: `file:${f.id}`, label: `${f.format || "File"}: file:${f.id}`, tables: f.tables || [] });
    }
    if (info.systemDatasource) {
        out.push({
            id: info.systemDatasource.id || "cell:system",
            label: "System: cell:system",
            tables: (info.systemDatasource.tables || []).map(t => t.name)
        });
    }
    return out;
}

function syncSchemaLookupTypeUi() {
    const type = els.schemaLkpType?.value || "STATIC";
    if (els.schemaLkpStaticWrap) els.schemaLkpStaticWrap.classList.toggle("hidden", type !== "STATIC");
    if (els.schemaLkpTableWrap) els.schemaLkpTableWrap.classList.toggle("hidden", type !== "TABLE");
    if (els.schemaLkpCodeWrap) els.schemaLkpCodeWrap.classList.toggle("hidden", type !== "CODE");
}

function populateSchemaLookupTargetTables(selectedTable = "") {
    if (!els.schemaLkpTargetDs || !els.schemaLkpTargetTable) return;
    const dsId = els.schemaLkpTargetDs.value;
    const entry = getAllDatasourcesForLookupConfig().find(d => d.id === dsId);
    const tables = entry ? entry.tables : [];
    els.schemaLkpTargetTable.innerHTML = "";
    for (const t of tables) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        if (selectedTable && t.toLowerCase() === selectedTable.toLowerCase()) opt.selected = true;
        els.schemaLkpTargetTable.appendChild(opt);
    }
}

function loadLookupIntoForm(lkp) {
    if (!lkp) return;
    if (els.schemaLkpColumn && lkp.columnName) els.schemaLkpColumn.value = lkp.columnName;
    if (els.schemaLkpType) {
        els.schemaLkpType.value = (lkp.sourceType && lkp.sourceType !== "FOREIGN_KEY") ? lkp.sourceType : "TABLE";
    }
    if (els.schemaLkpAllowCustom) els.schemaLkpAllowCustom.checked = Boolean(lkp.allowCustomValue);
    syncSchemaLookupTypeUi();

    if (lkp.sourceType === "STATIC" && els.schemaLkpStaticText) {
        els.schemaLkpStaticText.value = (lkp.staticOptions || [])
            .map(o => (o.label && o.label !== String(o.value ?? "")) ? `${o.value}|${o.label}` : String(o.value ?? ""))
            .join("\n");
    } else if ((lkp.sourceType === "TABLE" || lkp.sourceType === "FOREIGN_KEY") && els.schemaLkpTargetDs) {
        if (lkp.targetDatasourceId) els.schemaLkpTargetDs.value = lkp.targetDatasourceId;
        populateSchemaLookupTargetTables(lkp.targetTable || "");
        if (els.schemaLkpValueCol) els.schemaLkpValueCol.value = lkp.valueColumn || "";
        if (els.schemaLkpDisplayCols) els.schemaLkpDisplayCols.value = (lkp.displayColumns || []).join(", ");
    } else if (lkp.sourceType === "CODE") {
        if (els.schemaLkpPlugin) els.schemaLkpPlugin.value = lkp.pluginName || "";
        if (els.schemaLkpRuntime) els.schemaLkpRuntime.value = lkp.runtime || "jvm-inprocess";
        if (els.schemaLkpGitRepo) els.schemaLkpGitRepo.value = lkp.gitRepo || "";
        if (els.schemaLkpGitRef) els.schemaLkpGitRef.value = lkp.gitCommitHash || "";
    }
}

function parseStaticLookupOptionsText(rawText) {
    const trimmed = String(rawText || "").trim();
    if (!trimmed) return [];
    if (trimmed.startsWith("[")) {
        const arr = JSON.parse(trimmed);
        return arr.map(item => (typeof item === "object" && item !== null)
            ? { value: item.value ?? "", label: item.label ?? String(item.value ?? "") }
            : { value: item, label: String(item) });
    }
    const out = [];
    for (const line of trimmed.split(/\r?\n/)) {
        const clean = line.trim();
        if (!clean) continue;
        const pipeIdx = clean.indexOf("|");
        if (pipeIdx >= 0) {
            const val = clean.slice(0, pipeIdx).trim();
            const lbl = clean.slice(pipeIdx + 1).trim();
            out.push({ value: val, label: lbl || val });
        } else {
            out.push({ value: clean, label: clean });
        }
    }
    return out;
}

function readSchemaLookupPayload() {
    const { id, table } = state.activeView;
    const columnName = els.schemaLkpColumn?.value || "";
    const sourceType = els.schemaLkpType?.value || "STATIC";
    const allowCustomValue = Boolean(els.schemaLkpAllowCustom?.checked);
    const payload = {
        datasourceId: id,
        tableName: table,
        columnName,
        sourceType,
        allowCustomValue
    };
    if (sourceType === "STATIC") {
        payload.staticOptions = parseStaticLookupOptionsText(els.schemaLkpStaticText?.value || "");
    } else if (sourceType === "TABLE") {
        payload.targetDatasourceId = els.schemaLkpTargetDs?.value || id;
        payload.targetTable = els.schemaLkpTargetTable?.value || "";
        payload.valueColumn = (els.schemaLkpValueCol?.value || "").trim() || null;
        payload.displayColumns = parseCommaList(els.schemaLkpDisplayCols?.value || "");
    } else if (sourceType === "CODE") {
        payload.pluginName = (els.schemaLkpPlugin?.value || "").trim();
        payload.runtime = els.schemaLkpRuntime?.value || "jvm-inprocess";
        payload.gitRepo = (els.schemaLkpGitRepo?.value || "").trim() || null;
        payload.gitCommitHash = (els.schemaLkpGitRef?.value || "").trim() || null;
    }
    return payload;
}

async function renderSchemaLookupsTab() {
    if (!state.schema || !state.activeView) return;
    const { id } = state.activeView;
    if (els.schemaLkpPreviewBox) {
        els.schemaLkpPreviewBox.classList.add("hidden");
        els.schemaLkpPreviewBox.innerHTML = "";
    }

    if (els.schemaLookupsList) {
        const lookups = state.schema.lookups || [];
        els.schemaLookupsList.innerHTML = "";
        if (!lookups.length) {
            const hint = document.createElement("div");
            hint.className = "form-hint";
            hint.textContent = "No lookups active yet. Add a Foreign Key or configure a STATIC / TABLE / CODE lookup below.";
            els.schemaLookupsList.appendChild(hint);
        } else {
            for (const lkp of lookups) {
                const card = document.createElement("div");
                card.className = "lookup-card";
                card.dataset.columnName = lkp.columnName;

                const info = document.createElement("div");
                info.className = "lookup-card-info";
                const title = document.createElement("div");
                title.className = "lookup-card-title";
                const badgeClass = lkp.automatic ? "ds-badge" : "ds-badge ok";
                const kindLabel = lkp.automatic ? "Automatic FK" : `Manual ${lkp.sourceType}`;
                title.innerHTML = `<span>${escapeHtml(lkp.columnName)}</span><span class="${badgeClass}">${escapeHtml(kindLabel)}</span>`;

                const meta = document.createElement("div");
                meta.className = "lookup-card-meta";
                if (lkp.sourceType === "STATIC") {
                    meta.textContent = `${(lkp.staticOptions || []).length} static option(s)`;
                } else if (lkp.sourceType === "TABLE" || lkp.sourceType === "FOREIGN_KEY") {
                    meta.textContent = `→ ${lkp.targetDatasourceId || id}.${lkp.targetTable} (${lkp.valueColumn || "PK"})`;
                } else if (lkp.sourceType === "CODE") {
                    meta.textContent = `Plugin: ${lkp.pluginName || "-"} (${lkp.runtime || "jvm-inprocess"})`;
                }
                info.append(title, meta);

                const actions = document.createElement("div");
                actions.style.display = "flex";
                actions.style.gap = "5px";

                const editBtn = document.createElement("button");
                editBtn.type = "button";
                editBtn.className = "btn-mini";
                editBtn.textContent = lkp.automatic ? "Override" : "Edit";
                editBtn.addEventListener("click", () => loadLookupIntoForm(lkp));
                actions.appendChild(editBtn);

                if (!lkp.automatic) {
                    const delBtn = document.createElement("button");
                    delBtn.type = "button";
                    delBtn.className = "btn-danger-mini";
                    delBtn.textContent = "Remove";
                    delBtn.addEventListener("click", () => void deleteSchemaLookup(lkp.columnName));
                    actions.appendChild(delBtn);
                }

                card.append(info, actions);
                els.schemaLookupsList.appendChild(card);
            }
        }
    }

    if (els.schemaLkpColumn) {
        const prevCol = els.schemaLkpColumn.value;
        els.schemaLkpColumn.innerHTML = "";
        for (const col of (state.schema.columns || [])) {
            const opt = document.createElement("option");
            opt.value = col.name;
            opt.textContent = col.name;
            els.schemaLkpColumn.appendChild(opt);
        }
        if (prevCol && Array.from(els.schemaLkpColumn.options).some(o => o.value === prevCol)) {
            els.schemaLkpColumn.value = prevCol;
        }
    }

    if (els.schemaLkpTargetDs) {
        const sources = getAllDatasourcesForLookupConfig();
        const prevDs = els.schemaLkpTargetDs.value || id;
        els.schemaLkpTargetDs.innerHTML = "";
        for (const s of sources) {
            const opt = document.createElement("option");
            opt.value = s.id;
            opt.textContent = s.label;
            els.schemaLkpTargetDs.appendChild(opt);
        }
        if (sources.some(s => s.id === prevDs)) {
            els.schemaLkpTargetDs.value = prevDs;
        }
        populateSchemaLookupTargetTables();
    }

    syncSchemaLookupTypeUi();

    if (els.schemaLkpPluginsList) {
        const pRes = await apiJson("/api/v1/logic/plugins", { skipDisconnectModal: true, isMutation: false });
        if (pRes.ok && Array.isArray(pRes.data?.plugins)) {
            els.schemaLkpPluginsList.innerHTML = "";
            for (const pName of pRes.data.plugins) {
                const opt = document.createElement("option");
                opt.value = pName;
                els.schemaLkpPluginsList.appendChild(opt);
            }
        }
    }
}

async function testPreviewSchemaLookup() {
    setSchemaError("");
    setSchemaOk("");
    let payload;
    try {
        payload = readSchemaLookupPayload();
    } catch (err) {
        setSchemaError(`Invalid lookup options: ${err.message}`);
        return;
    }
    if (!payload.columnName) {
        setSchemaError("Select a column first.");
        return;
    }
    if (els.schemaLkpPreviewBox) {
        els.schemaLkpPreviewBox.classList.remove("hidden");
        els.schemaLkpPreviewBox.innerHTML = `<span class="form-hint">Resolving lookup preview…</span>`;
    }
    const opts = await fetchLookupOptions(payload.columnName, "", {}, payload, true);
    if (!els.schemaLkpPreviewBox) return;
    if (!opts.length) {
        els.schemaLkpPreviewBox.innerHTML = `<span class="form-hint">0 option(s) returned.</span>`;
        return;
    }
    const rowsHtml = opts.slice(0, 10)
        .map(o => `<tr><td><code>${escapeHtml(String(o.value ?? ""))}</code></td><td>${escapeHtml(String(o.label ?? ""))}</td></tr>`)
        .join("");
    els.schemaLkpPreviewBox.innerHTML = `
        <div><strong>Preview:</strong> ${opts.length} option(s)${opts.length > 10 ? " (showing first 10)" : ""}</div>
        <table class="preview-mini-table"><thead><tr><th>Value</th><th>Label</th></tr></thead><tbody>${rowsHtml}</tbody></table>
    `;
}

async function saveSchemaLookup() {
    if (!canAddColumns()) return;
    setSchemaError("");
    setSchemaOk("");
    let payload;
    try {
        payload = readSchemaLookupPayload();
    } catch (err) {
        setSchemaError(`Invalid lookup configuration: ${err.message}`);
        return;
    }
    if (!payload.columnName) {
        setSchemaError("Column is required.");
        return;
    }
    const res = await apiJson("/api/v1/lookups", {
        method: "PUT",
        body: JSON.stringify(payload),
        actionLabel: `Save lookup on ${payload.tableName}.${payload.columnName}`,
        retryFn: () => saveSchemaLookup(),
        isMutation: true
    });
    if (!res.ok) {
        setSchemaError(res.data?.error || `Save lookup failed (${res.status})`);
        return;
    }
    await reloadActiveViewRows();
    await renderSchemaLookupsTab();
    setSchemaOk(`Saved ${payload.sourceType} lookup on '${payload.columnName}'.`);
    showBanner("ok", `Saved ${payload.sourceType} lookup on ${payload.tableName}.${payload.columnName}.`);
}

async function deleteSchemaLookup(colName) {
    if (!canAddColumns() || !colName) return;
    const { id, table } = state.activeView;
    if (!confirmDestructiveAction(`Remove lookup configuration from '${table}.${colName}'?`)) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    const res = await apiJson(
        `/api/v1/lookups?datasourceId=${encodeURIComponent(id)}&tableName=${encodeURIComponent(table)}&columnName=${encodeURIComponent(colName)}`,
        {
            method: "DELETE",
            actionLabel: `Remove lookup on ${table}.${colName}`,
            retryFn: () => deleteSchemaLookup(colName),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Remove lookup failed (${res.status})`);
        return;
    }
    await reloadActiveViewRows();
    await renderSchemaLookupsTab();
    setSchemaOk(`Removed manual lookup from '${colName}'.`);
}

function renderMigrationDataIntoTab(data) {
    const audit = data.audit || {};
    const history = data.history || [];

    if (els.schemaMigAuditSummary) {
        const statusBadge = audit.safeToDeploy
            ? `<span class="ds-badge ok">SAFE TO DEPLOY</span>`
            : `<span class="ds-badge warn">BLOCKED: ${audit.destructiveReversionRisks || 0} DATA-LOSS RISK(S)</span>`;
        els.schemaMigAuditSummary.innerHTML =
            `${statusBadge} Total changes: <strong>${audit.totalChanges ?? history.length}</strong> · Active: <strong>${audit.activeChanges ?? 0}</strong> · Reversion risks: <strong>${audit.destructiveReversionRisks ?? 0}</strong> · No-op pairs: <strong>${audit.noopPairs ?? 0}</strong>${audit.recommendedAction ? ` — ${escapeHtml(audit.recommendedAction)}` : ""}`;
    }

    if (els.schemaMigAuditIssues) {
        const issues = audit.issues || [];
        els.schemaMigAuditIssues.innerHTML = "";
        if (!issues.length) {
            const okHint = document.createElement("div");
            okHint.className = "form-hint";
            okHint.textContent = "No cancelled or destructive reversion pairs detected in changelog.";
            els.schemaMigAuditIssues.appendChild(okHint);
        } else {
            for (const iss of issues) {
                const card = document.createElement("div");
                card.className = "migration-card";
                const info = document.createElement("div");
                info.className = "migration-card-info";
                const sevClass = iss.severity === "ERROR" || iss.issueCode === "REVERSION_DATA_LOSS_RISK" ? "ro" : "warn";
                info.innerHTML = `
                    <div class="migration-card-title">
                        <span class="ds-badge ${sevClass}">${escapeHtml(iss.issueCode || iss.severity)}</span>
                        <span>${escapeHtml(iss.operationSummary || iss.tableName || "")}</span>
                    </div>
                    <div class="migration-card-meta">${escapeHtml(iss.message || "")} (${escapeHtml(iss.originalChangeId)} ↔ ${escapeHtml(iss.revertingChangeId)})</div>
                `;
                card.appendChild(info);
                els.schemaMigAuditIssues.appendChild(card);
            }
        }
    }

    if (els.schemaMigHistoryList) {
        els.schemaMigHistoryList.innerHTML = "";
        if (!history.length) {
            const emptyHint = document.createElement("div");
            emptyHint.className = "form-hint";
            emptyHint.textContent = "No Liquibase schema migrations recorded yet for this datasource.";
            els.schemaMigHistoryList.appendChild(emptyHint);
        } else {
            for (const rec of [...history].reverse()) {
                const card = document.createElement("div");
                card.className = "migration-card";
                if (rec.pruned) card.classList.add("is-pruned");
                if (rec.reverted) card.classList.add("is-reverted");
                card.dataset.changeSetId = rec.id;

                const info = document.createElement("div");
                info.className = "migration-card-info";
                const badges = [
                    `<span class="ds-badge">${escapeHtml(rec.operation)}</span>`
                ];
                if (rec.archiveFile) badges.push(`<span class="ds-badge ok">Archived</span>`);
                if (rec.reverted) badges.push(`<span class="ds-badge warn">Reverted</span>`);
                if (rec.pruned) badges.push(`<span class="ds-badge">Pruned</span>`);
                if (rec.revertsChangeId) badges.push(`<span class="ds-badge">Revert</span>`);

                info.innerHTML = `
                    <div class="migration-card-title"><code>${escapeHtml(rec.id)}</code> ${badges.join(" ")}</div>
                    <div class="migration-card-meta">${escapeHtml(rec.summary || "")} · ${escapeHtml(rec.timestamp || "")}</div>
                `;
                card.appendChild(info);

                if (!rec.reverted && !rec.pruned && !rec.revertsChangeId) {
                    const revertBtn = document.createElement("button");
                    revertBtn.type = "button";
                    revertBtn.className = "btn-mini";
                    revertBtn.textContent = rec.archiveFile ? "Revert (Restore)" : "Revert";
                    revertBtn.title = "Revert this changeSet locally (restores archived column/table data if available)";
                    revertBtn.addEventListener("click", () => void revertSchemaChangeSet(rec.id));
                    card.appendChild(revertBtn);
                }

                els.schemaMigHistoryList.appendChild(card);
            }
        }
    }

    if (els.schemaMigDeployTarget && state.activeView) {
        const currentId = state.activeView.id;
        const prevTarget = els.schemaMigDeployTarget.value;
        els.schemaMigDeployTarget.innerHTML = "";
        const targets = (state.cellInfo?.datasources || []).filter(ds => !ds.readOnly && ds.id !== currentId);
        if (!targets.length) {
            const opt = document.createElement("option");
            opt.value = "";
            opt.textContent = "(No other writable SQL datasource)";
            els.schemaMigDeployTarget.appendChild(opt);
        } else {
            for (const ds of targets) {
                const opt = document.createElement("option");
                opt.value = ds.id;
                opt.textContent = `${ds.id} (${ds.databaseProduct || "SQL"})`;
                els.schemaMigDeployTarget.appendChild(opt);
            }
            if (prevTarget && targets.some(t => t.id === prevTarget)) {
                els.schemaMigDeployTarget.value = prevTarget;
            }
        }
    }
}

async function loadSchemaMigrationsTab() {
    if (!state.activeView) return;
    const { id } = state.activeView;
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/migrations`, {
        actionLabel: `Load Liquibase migrations for '${id}'`,
        retryFn: () => loadSchemaMigrationsTab(),
        isMutation: false
    });
    if (!res.ok) {
        setSchemaError(res.data?.error || `Failed to load migrations (${res.status})`);
        return;
    }
    renderMigrationDataIntoTab(res.data || {});
}

async function revertSchemaChangeSet(changeSetId) {
    if (!state.activeView || !changeSetId) return;
    const { id } = state.activeView;
    if (!confirmDestructiveAction(
        `Revert Liquibase changeSet '${changeSetId}' on '${id}'? This will execute schema rollback DDL locally.`
    )) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/migrations/${encodeURIComponent(changeSetId)}/revert`,
        {
            method: "POST",
            actionLabel: `Revert changeSet '${changeSetId}'`,
            retryFn: () => revertSchemaChangeSet(changeSetId),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Revert failed (${res.status})`);
        return;
    }
    const restored = res.data?.restoredRowCount ?? res.data?.restoredRows ?? 0;
    await loadCellInfo();
    await reloadActiveViewRows();
    renderSchemaColumnsEditor();
    renderSchemaForeignKeys();
    await loadSchemaMigrationsTab();
    setSchemaOk(`Reverted '${changeSetId}' (${restored} archived row(s) restored).`);
    showBanner("ok", `Reverted '${changeSetId}' on '${id}' (restored ${restored} row(s)).`);
}

async function pruneSchemaReversions() {
    if (!state.activeView) return;
    const { id } = state.activeView;
    if (!confirmDestructiveAction(
        `Prune cancelled reversion pairs in '${id}'? This permanently removes cancelled changeSets and their archived pre-drop snapshots.`
    )) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/migrations/prune-reversions`, {
        method: "POST",
        actionLabel: `Prune cancelled reversions in '${id}'`,
        retryFn: () => pruneSchemaReversions(),
        isMutation: true
    });
    if (!res.ok) {
        setSchemaError(res.data?.error || `Prune reversions failed (${res.status})`);
        return;
    }
    if (els.schemaMigXmlPreview && res.data?.changelogXml) {
        els.schemaMigXmlPreview.value = res.data.changelogXml;
        els.schemaMigXmlPreview.classList.remove("hidden");
    }
    await loadSchemaMigrationsTab();
    setSchemaOk(`Pruned ${res.data?.prunedCount ?? 0} cancelled changeSet(s).`);
}

async function exportSchemaMigrations() {
    if (!state.activeView) return;
    const { id } = state.activeView;
    setSchemaError("");
    setSchemaOk("");
    const dialect = els.schemaMigExportDialect?.value || "auto";
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/migrations/export?targetDbms=${encodeURIComponent(dialect)}&pruneReversions=true`,
        {
            actionLabel: `Export clean Liquibase XML for '${id}'`,
            retryFn: () => exportSchemaMigrations(),
            isMutation: false
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Export failed (${res.status})`);
        return;
    }
    if (els.schemaMigXmlPreview) {
        els.schemaMigXmlPreview.value = res.data?.changelogXml || "";
        els.schemaMigXmlPreview.classList.remove("hidden");
    }
    setSchemaOk(`Exported clean ${res.data?.dialect || dialect} changelog (${res.data?.changeSetCount ?? 0} changeSet(s)).`);
}

async function deploySchemaMigrations() {
    if (!state.activeView) return;
    const { id } = state.activeView;
    const targetDatasourceId = els.schemaMigDeployTarget?.value || "";
    const pruneReversions = Boolean(els.schemaMigDeployPrune?.checked);
    setSchemaError("");
    setSchemaOk("");
    if (!targetDatasourceId) {
        setSchemaError("Select a writable target SQL datasource before deploying.");
        return;
    }
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/migrations/deploy`, {
        method: "POST",
        body: JSON.stringify({ targetDatasourceId, pruneReversions, force: false }),
        actionLabel: `Deploy migrations from '${id}' to '${targetDatasourceId}'`,
        retryFn: () => deploySchemaMigrations(),
        isMutation: true
    });
    if (!res.ok) {
        setSchemaError(res.data?.error || `Deploy blocked/failed (${res.status})`);
        return;
    }
    await loadCellInfo();
    await loadSchemaMigrationsTab();
    setSchemaOk(`Deployed ${res.data?.deployedChangeSetCount ?? res.data?.deployedChangeSets ?? 0} changeSet(s) cleanly to '${targetDatasourceId}'.`);
    showBanner("ok", `Deployed Liquibase migrations from '${id}' to '${targetDatasourceId}'.`);
}

function openSchemaModal(initialTab = "structure") {
    if (!canAddColumns() || !els.schemaModal) return;
    const { id, table } = state.activeView;
    setSchemaError("");
    setSchemaOk("");
    if (els.schemaModalTitle) els.schemaModalTitle.textContent = `Manage Schema · ${id} / ${table}`;
    if (els.schemaRenameTableInput) els.schemaRenameTableInput.value = table;
    if (els.schemaMigXmlPreview) {
        els.schemaMigXmlPreview.value = "";
        els.schemaMigXmlPreview.classList.add("hidden");
    }
    renderSchemaColumnsEditor();
    ensureSchemaFkBuilderRow(true);
    renderSchemaForeignKeys();
    switchSchemaTab(typeof initialTab === "string" ? initialTab : "structure");
    openWorkspacePanel(els.schemaModal);
}

async function submitRenameTable() {
    if (!canAddColumns()) return;
    const { id, table } = state.activeView;
    const newTableName = (els.schemaRenameTableInput?.value || "").trim();
    setSchemaError("");
    setSchemaOk("");
    if (!newTableName) {
        setSchemaError("New table name is required.");
        return;
    }
    const oldViewKey = fullViewStateKey(state.activeView);
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}`,
        {
            method: "PATCH",
            body: JSON.stringify({ newTableName }),
            actionLabel: `Rename table '${table}' to '${newTableName}'`,
            retryFn: () => submitRenameTable(),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Rename table failed (${res.status})`);
        return;
    }
    const finalName = res.data.tableName || newTableName;
    if (oldViewKey && state.viewStates[oldViewKey]) {
        const wsId = state.cellInfo?.activeDatasheet?.id || "default";
        const newViewKey = `${wsId}::sql:${id}:${finalName}`;
        state.viewStates[newViewKey] = state.viewStates[oldViewKey];
        delete state.viewStates[oldViewKey];
    }
    closeWorkspacePanel(els.schemaModal);
    await loadCellInfo();
    await openSqlTable(id, finalName);
    showBanner("ok", `Renamed table '${table}' to '${finalName}'.`);
}

async function submitRenameColumn(oldName, newNameRaw) {
    if (!canAddColumns()) return;
    const { id, table } = state.activeView;
    const newName = String(newNameRaw || "").trim();
    setSchemaError("");
    setSchemaOk("");
    if (!newName || newName === oldName) {
        setSchemaError("Enter a different column name before renaming.");
        return;
    }
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/columns/${encodeURIComponent(oldName)}`,
        {
            method: "PATCH",
            body: JSON.stringify({ newName }),
            actionLabel: `Rename column '${oldName}' to '${newName}'`,
            retryFn: () => submitRenameColumn(oldName, newNameRaw),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Rename column failed (${res.status})`);
        return;
    }
    await reloadActiveViewRows();
    renderSchemaColumnsEditor();
    renderSchemaForeignKeys();
    showBanner("ok", `Renamed column '${oldName}' to '${newName}'.`);
}

async function submitDropColumn(colName) {
    if (!canAddColumns()) return;
    const { id, table } = state.activeView;
    if (!confirmDestructiveAction(
        `Drop column '${colName}' from table '${table}'? A pre-drop archive will be saved in Liquibase migrations.`
    )) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/columns/${encodeURIComponent(colName)}`,
        {
            method: "DELETE",
            actionLabel: `Drop column '${colName}' from ${table}`,
            retryFn: () => submitDropColumn(colName),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Drop column failed (${res.status})`);
        return;
    }
    await reloadActiveViewRows();
    renderSchemaColumnsEditor();
    renderSchemaForeignKeys();
    showBanner("ok", `Dropped column '${colName}' from ${table}.`);
}

async function submitDropTable() {
    if (!canAddColumns()) return;
    const { id, table } = state.activeView;
    if (!confirmDestructiveAction(
        `Permanently drop table '${table}' from '${id}'? A pre-drop archive will be saved in Liquibase migrations.`
    )) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    const oldViewKey = fullViewStateKey(state.activeView);
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}`,
        {
            method: "DELETE",
            actionLabel: `Drop table '${table}' from '${id}'`,
            retryFn: () => submitDropTable(),
            isMutation: true
        }
    );
    if (!res.ok) {
        setSchemaError(res.data?.error || `Drop table failed (${res.status})`);
        return;
    }
    if (oldViewKey) delete state.viewStates[oldViewKey];
    closeWorkspacePanel(els.schemaModal);
    clearWorkspaceGrid();
    await loadCellInfo();
    showBanner("ok", `Dropped table '${table}' from '${id}'.`);
}

// ==================== Edit REST & Edit ds:// Modals ====================

function setEditRestError(msg = "") {
    if (!els.editRestError) return;
    if (!msg) {
        els.editRestError.textContent = "";
        els.editRestError.classList.add("hidden");
    } else {
        els.editRestError.textContent = msg;
        els.editRestError.classList.remove("hidden");
    }
}

async function openEditRestModal(restId) {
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
    els.editRestResourcesJson.value = JSON.stringify({
        resources: cfg.resources || [],
        operations: cfg.operations || []
    }, null, 2);
    setEditRestError("");
    openWorkspacePanel(els.editRestModal);
}

async function renameRestDatasource() {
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

async function submitEditRest() {
    const restId = state.restEditingId;
    if (!restId) return;
    setEditRestError("");

    let parsed;
    try {
        parsed = JSON.parse(els.editRestResourcesJson.value);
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
                clearWorkspaceGrid();
            }
        } else if (updated) {
            openRestOperationsGrid(updated);
        }
    }
    showBanner("ok", `Updated REST datasource rest:${restId}.`);
}

async function deleteRestDatasource() {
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
        clearWorkspaceGrid();
    }
    await loadCellInfo();
    showBanner("ok", `Unlinked REST datasource rest:${restId}.`);
}

function setEditDsError(msg = "") {
    if (!els.editDsError) return;
    if (!msg) {
        els.editDsError.textContent = "";
        els.editDsError.classList.add("hidden");
    } else {
        els.editDsError.textContent = msg;
        els.editDsError.classList.remove("hidden");
    }
}

function openEditDsModal(dsSummary) {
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

async function renameExternalDsDatasource() {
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

async function submitEditDs() {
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

function setProgError(msg = "") {
    if (!els.progError) return;
    if (!msg) {
        els.progError.textContent = "";
        els.progError.classList.add("hidden");
    } else {
        els.progError.textContent = msg;
        els.progError.classList.remove("hidden");
    }
}

function populateProgPluginDatalist() {
    if (!els.progPluginDatalist) return;
    const names = state.cellInfo?.plugins || [];
    els.progPluginDatalist.innerHTML = "";
    for (const name of names) {
        const opt = document.createElement("option");
        opt.value = name;
        els.progPluginDatalist.appendChild(opt);
    }
}

function openProgModal(progSummary = null) {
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
    if (els.progConfigJson) {
        const cfgObj = editing && progSummary.config ? progSummary.config : {};
        els.progConfigJson.value = JSON.stringify(cfgObj, null, 2);
    }
    if (els.progDeleteBtn) {
        els.progDeleteBtn.classList.toggle("hidden", !editing);
    }
    if (els.progSubmit) {
        els.progSubmit.textContent = editing ? "Save Changes" : "Mount Datasource";
    }
    setProgError("");
    openWorkspacePanel(els.progModal);
}

async function submitProgModal() {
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
    const rawConfig = (els.progConfigJson?.value || "").trim();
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
    await loadCellInfo({ autoOpenDefault: false });
    const saved = (state.cellInfo?.programmaticDatasources || []).find(p => p.id === (res.data?.id || id));
    if (saved && Array.isArray(saved.tables) && saved.tables.length > 0) {
        const targetTable = (editingId && state.activeView?.kind === "prog" && state.activeView.id === editingId)
            ? (state.activeView.table || saved.tables[0])
            : saved.tables[0];
        await openProgTable(saved, targetTable);
    }
    showBanner("ok", `${editingId ? "Updated" : "Mounted"} programmatic datasource prog:${id}.`);
}

async function renameProgDatasource() {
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
    await loadCellInfo({ autoOpenDefault: !wasActive });
    if (wasActive) {
        const updated = (state.cellInfo?.programmaticDatasources || []).find(p => p.id === finalId);
        if (updated) {
            const targetTable = prevTable || (updated.tables || [])[0];
            if (targetTable) await openProgTable(updated, targetTable);
        }
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed programmatic datasource 'prog:${id}' to 'prog:${finalId}' (${refsTotal} internal reference(s) updated).`);
}

async function deleteProgDatasource() {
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
    await loadCellInfo({ autoOpenDefault: wasActive });
    if (wasActive && !state.activeView) {
        clearWorkspaceGrid();
    }
    showBanner("ok", `Unmounted programmatic datasource prog:${id}.`);
}

const fileBrowserState = {
    currentDir: null,
    parentDir: null,
    baseDir: null,
    homeDir: null,
    selectedEntry: null,
    requestSeq: 0
};

const fileSheetProbeState = {
    seq: 0,
    sheets: [],
    modeTouched: false,
    debounceTimer: null,
    lastTargetKey: null,
    offsetsDraft: {},
    editingSingleSheet: null,
    fallbackStartRow: null,
    fallbackStartColumn: null,
    fallbackHasHeader: true
};

function isTxtFormatInModal() {
    const format = (els.fileFormat?.value || "AUTO").trim().toUpperCase();
    if (format === "TXT") return true;
    if (format !== "AUTO") return false;
    const target = (state.fileUploadPayload?.fileName || els.filePath?.value || "").trim().toLowerCase();
    return target.endsWith(".txt");
}

function isExcelFormatInModal() {
    const format = (els.fileFormat?.value || "AUTO").trim().toUpperCase();
    if (format === "XLS" || format === "XLSX") return true;
    if (format !== "AUTO") return false;
    const target = (state.fileUploadPayload?.fileName || els.filePath?.value || "").trim().toLowerCase();
    if (target.endsWith(".xls") || target.endsWith(".xlsx") || target.endsWith(".xlsm")) {
        return true;
    }
    return Boolean(state.fileEditingId && (state.fileEditingFormat === "XLS" || state.fileEditingFormat === "XLSX"));
}

function parseOptionalStartRow(raw, label = "Start row") {
    const trimmed = String(raw ?? "").trim();
    if (!trimmed) return null;
    if (!/^\d+$/.test(trimmed)) {
        throw new Error(`${label} must be a whole number >= 1.`);
    }
    const n = Number.parseInt(trimmed, 10);
    if (!Number.isFinite(n) || n < 1) {
        throw new Error(`${label} must be >= 1.`);
    }
    return n;
}

function parseOptionalStartColumn(raw, label = "Start column") {
    const trimmed = String(raw ?? "").trim();
    if (!trimmed) return null;
    if (/^\d+$/.test(trimmed)) {
        const n = Number.parseInt(trimmed, 10);
        if (!Number.isFinite(n) || n < 1) {
            throw new Error(`${label} must be >= 1.`);
        }
        return n;
    }
    if (/^[A-Za-z]+$/.test(trimmed)) {
        return trimmed.toUpperCase();
    }
    throw new Error(`${label} must be a 1-based column number or Excel column letters (e.g. A, B, AA).`);
}

function lookupOffsetDraft(sheetName) {
    if (!sheetName) return null;
    if (Object.prototype.hasOwnProperty.call(fileSheetProbeState.offsetsDraft, sheetName)) {
        return fileSheetProbeState.offsetsDraft[sheetName];
    }
    const lower = String(sheetName).toLowerCase();
    for (const [k, v] of Object.entries(fileSheetProbeState.offsetsDraft)) {
        if (String(k).toLowerCase() === lower) {
            return v;
        }
    }
    return null;
}

function captureCurrentFileSheetOffsetsDraft() {
    if (!els.fileSheetOffsetsList) return;
    const rows = els.fileSheetOffsetsList.querySelectorAll(".file-sheet-offset-row");
    for (const row of rows) {
        const sheet = row.dataset.sheetName;
        if (!sheet) continue;
        const rowVal = (row.querySelector("input[data-field='startRow']")?.value || "").trim();
        const colVal = (row.querySelector("input[data-field='startColumn']")?.value || "").trim();
        const hasHdrEl = row.querySelector("input[data-field='hasHeader']");
        const hasHdrVal = hasHdrEl ? Boolean(hasHdrEl.checked) : fileSheetProbeState.fallbackHasHeader;
        if (rowVal || colVal || hasHdrVal !== fileSheetProbeState.fallbackHasHeader) {
            fileSheetProbeState.offsetsDraft[sheet] = { startRow: rowVal, startColumn: colVal, hasHeader: hasHdrVal };
        } else {
            delete fileSheetProbeState.offsetsDraft[sheet];
        }
    }
}

function renderFileSheetOffsetsList(sheets) {
    if (!els.fileSheetOffsetsList) return;
    els.fileSheetOffsetsList.innerHTML = "";
    if (!Array.isArray(sheets) || sheets.length <= 1) return;

    const header = document.createElement("div");
    header.className = "file-sheet-offset-header";
    const hTab = document.createElement("span");
    hTab.textContent = "Tab";
    const hRow = document.createElement("span");
    hRow.textContent = "Start Row";
    const hCol = document.createElement("span");
    hCol.textContent = "Start Column";
    const hHdr = document.createElement("span");
    hHdr.className = "file-sheet-offset-header-center";
    hHdr.textContent = "Headers";
    hHdr.title = "First row (at Start Row) contains column headers";
    header.append(hTab, hRow, hCol, hHdr);
    els.fileSheetOffsetsList.appendChild(header);

    for (const tab of sheets) {
        const row = document.createElement("div");
        row.className = "file-sheet-offset-row";
        row.dataset.sheetName = tab;

        const tabLabel = document.createElement("span");
        tabLabel.className = "file-sheet-offset-tab";
        tabLabel.textContent = tab;
        tabLabel.title = tab;

        const saved = lookupOffsetDraft(tab);
        const startRowInput = document.createElement("input");
        startRowInput.type = "number";
        startRowInput.min = "1";
        startRowInput.placeholder = "1";
        startRowInput.dataset.sheetName = tab;
        startRowInput.dataset.field = "startRow";
        startRowInput.setAttribute("aria-label", `${tab} start row`);
        const initRow = saved?.startRow ?? fileSheetProbeState.fallbackStartRow;
        if (initRow !== null && initRow !== undefined && String(initRow).trim() !== "") {
            startRowInput.value = String(initRow);
        }

        const startColInput = document.createElement("input");
        startColInput.type = "text";
        startColInput.placeholder = "1 or A";
        startColInput.dataset.sheetName = tab;
        startColInput.dataset.field = "startColumn";
        startColInput.setAttribute("aria-label", `${tab} start column`);
        const initCol = saved?.startColumn ?? fileSheetProbeState.fallbackStartColumn;
        if (initCol !== null && initCol !== undefined && String(initCol).trim() !== "") {
            startColInput.value = String(initCol);
        }

        const hasHdrWrap = document.createElement("label");
        hasHdrWrap.className = "file-sheet-offset-check";
        hasHdrWrap.title = "First row (at Start Row) contains column headers";
        const hasHdrCheck = document.createElement("input");
        hasHdrCheck.type = "checkbox";
        hasHdrCheck.dataset.sheetName = tab;
        hasHdrCheck.dataset.field = "hasHeader";
        hasHdrCheck.setAttribute("aria-label", `${tab} first row contains column headers`);
        hasHdrCheck.checked = (saved && saved.hasHeader !== undefined && saved.hasHeader !== null)
            ? Boolean(saved.hasHeader)
            : Boolean(fileSheetProbeState.fallbackHasHeader);
        hasHdrWrap.appendChild(hasHdrCheck);

        row.append(tabLabel, startRowInput, startColInput, hasHdrWrap);
        els.fileSheetOffsetsList.appendChild(row);
    }
}

function syncFileFormatFieldsUi() {
    const isTxt = isTxtFormatInModal();
    if (els.fileTxtModeWrap) {
        els.fileTxtModeWrap.classList.toggle("hidden", !isTxt);
    }
    if (els.fileCsvOptionsWrap) {
        // Charset applies to TXT too; hide only CSV delimiter when editing TXT.
        const delimiterField = els.fileDelimiter?.closest(".form-field");
        if (delimiterField) {
            delimiterField.classList.toggle("hidden", isTxt);
        }
    }
    if (els.fileHasHeaderWrap) {
        els.fileHasHeaderWrap.classList.toggle("hidden", isTxt);
    }
    if (els.fileCreateFields && isTxt) {
        els.fileCreateFields.classList.add("hidden");
    } else if (els.fileCreateFields && els.fileCreateMissing?.checked && !isTxt) {
        els.fileCreateFields.classList.remove("hidden");
    }
    syncFileExcelSheetModeUi();
}

async function switchActiveTxtViewMode(nextMode) {
    if (!state.activeView || state.activeView.kind !== "file" || !isTxtFileMeta(state.activeView.meta)) return;
    const target = nextMode === "TEXT" ? "TEXT" : "ROWS";
    if (getEffectiveTxtViewMode() === target) return;
    const hasDirtyGrid = state.dirtyEdits.size > 0 || getDirtyPendingInserts().length > 0;
    if ((hasDirtyGrid || isTxtEditorDirty()) && !confirmDestructiveAction("Discard unsaved edits and switch view mode?")) {
        return;
    }
    state.activeView.txtViewMode = target;
    resetPendingChanges();
    await reloadActiveViewRows({ preserveSchema: false });
}

async function saveTxtEditorContent() {
    if (!isTxtEditorActive() || !els.txtEditorTextarea) return false;
    const { id } = state.activeView;
    const content = els.txtEditorTextarea.value;
    const res = await apiJson(`/api/v1/files/${encodeURIComponent(id)}/text`, {
        method: "PUT",
        body: JSON.stringify({ content }),
        actionLabel: `Save text for file:${id}`,
        retryFn: () => saveTxtEditorContent(),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to save text file: ${formatApiErrorMessage(res.data, res.status)}`);
        }
        return false;
    }
    state.txtEditorOriginal = content;
    state.txtEditorMeta = res.data;
    updateActiveSubtitle();
    updateTxtEditorControls();
    showBanner("ok", `Saved ${res.data?.lineCount ?? 0} line(s) to file:${id}.`);
    return true;
}

function syncFileExcelSheetModeUi() {
    const isExcel = isExcelFormatInModal();
    const editing = Boolean(state.fileEditingId);
    const creating = !editing && Boolean(els.fileCreateMissing?.checked);
    const editingSingle = editing && Boolean(fileSheetProbeState.editingSingleSheet);
    const sheets = fileSheetProbeState.sheets || [];
    const hasMultiSheets = isExcel && !creating && !editingSingle && sheets.length > 1;
    const mode = els.fileSheetMode?.value || "WORKBOOK";
    const showSingleSelect = hasMultiSheets && !editing && mode === "SINGLE";
    const showPerTabOffsets = hasMultiSheets && (editing || mode === "WORKBOOK" || mode === "SPLIT");

    if (els.fileExcelSheetsWrap) {
        els.fileExcelSheetsWrap.classList.toggle("hidden", !hasMultiSheets);
    }
    if (els.fileSheetModeRow) {
        els.fileSheetModeRow.classList.toggle("hidden", !hasMultiSheets || editing);
    }
    if (els.fileSheetSingleWrap) {
        els.fileSheetSingleWrap.classList.toggle("hidden", !showSingleSelect);
    }
    if (els.fileSheetOffsetsWrap) {
        els.fileSheetOffsetsWrap.classList.toggle("hidden", !showPerTabOffsets);
    }
    if (els.fileExcelStartWrap) {
        els.fileExcelStartWrap.classList.toggle("hidden", !isExcel || showPerTabOffsets);
    }
    if (els.fileHasHeaderWrap) {
        els.fileHasHeaderWrap.classList.toggle("hidden", isTxtFormatInModal() || showPerTabOffsets);
    }
}

async function probeFileSheetsForModal() {
    if (!els.fileExcelSheetsWrap) {
        return [];
    }
    const editing = Boolean(state.fileEditingId);
    if (!editing && els.fileCreateMissing?.checked) {
        fileSheetProbeState.sheets = [];
        syncFileExcelSheetModeUi();
        return [];
    }
    if (editing && fileSheetProbeState.editingSingleSheet) {
        fileSheetProbeState.sheets = [fileSheetProbeState.editingSingleSheet];
        syncFileExcelSheetModeUi();
        return fileSheetProbeState.sheets;
    }
    const filePath = (els.filePath?.value || "").trim();
    const format = (els.fileFormat?.value || "AUTO").trim();
    const upload = state.fileUploadPayload;
    if (!filePath && !upload) {
        fileSheetProbeState.sheets = [];
        fileSheetProbeState.lastTargetKey = null;
        syncFileExcelSheetModeUi();
        return [];
    }
    const lowerTarget = (upload?.fileName || filePath).toLowerCase();
    const looksLikeExcel = format === "XLS" || format === "XLSX"
        || (format === "AUTO" && (lowerTarget.endsWith(".xls") || lowerTarget.endsWith(".xlsx") || lowerTarget.endsWith(".xlsm")));
    if (!looksLikeExcel) {
        fileSheetProbeState.sheets = [];
        fileSheetProbeState.lastTargetKey = null;
        syncFileExcelSheetModeUi();
        return [];
    }
    const targetKey = `${format}|${upload ? `upload:${upload.fileName}:${upload.contentBase64?.length || 0}` : filePath}`;
    if (targetKey === fileSheetProbeState.lastTargetKey && fileSheetProbeState.sheets.length > 0) {
        syncFileExcelSheetModeUi();
        return fileSheetProbeState.sheets;
    }
    captureCurrentFileSheetOffsetsDraft();
    const seq = ++fileSheetProbeState.seq;
    const res = await apiJson("/api/v1/files/probe", {
        method: "POST",
        body: JSON.stringify({
            filePath: upload ? null : filePath,
            format,
            fileName: upload?.fileName || null,
            contentBase64: upload?.contentBase64 || null
        }),
        actionLabel: "Inspect workbook tabs",
        retryFn: () => probeFileSheetsForModal(),
        isMutation: false
    });
    if (seq !== fileSheetProbeState.seq) return [];
    const sheets = (res.ok && Array.isArray(res.data?.sheets)) ? res.data.sheets : [];
    if (res.ok) {
        fileSheetProbeState.lastTargetKey = targetKey;
    }
    if (sheets.length > 0 || !editing) {
        fileSheetProbeState.sheets = sheets;
    }
    if (fileSheetProbeState.sheets.length <= 1) {
        syncFileExcelSheetModeUi();
        return fileSheetProbeState.sheets;
    }
    if (els.fileSheetsDetectedHint) {
        els.fileSheetsDetectedHint.textContent = `Detected ${fileSheetProbeState.sheets.length} tabs: ${fileSheetProbeState.sheets.join(", ")}`;
    }
    if (els.fileSheetSelect && !editing) {
        const prev = els.fileSheetSelect.value;
        els.fileSheetSelect.innerHTML = "";
        for (const tab of fileSheetProbeState.sheets) {
            const opt = document.createElement("option");
            opt.value = tab;
            opt.textContent = tab;
            els.fileSheetSelect.appendChild(opt);
        }
        els.fileSheetSelect.value = fileSheetProbeState.sheets.includes(prev) ? prev : fileSheetProbeState.sheets[0];
    }
    if (!editing && els.fileSheetMode && !fileSheetProbeState.modeTouched) {
        els.fileSheetMode.value = "WORKBOOK";
    }
    captureCurrentFileSheetOffsetsDraft();
    const renderedTabs = Array.from(els.fileSheetOffsetsList?.querySelectorAll(".file-sheet-offset-row") || [])
        .map(row => row.dataset.sheetName);
    const tabsChanged = renderedTabs.length !== fileSheetProbeState.sheets.length
        || renderedTabs.some((tab, idx) => tab !== fileSheetProbeState.sheets[idx]);
    if (tabsChanged) {
        renderFileSheetOffsetsList(fileSheetProbeState.sheets);
    }
    syncFileExcelSheetModeUi();
    return fileSheetProbeState.sheets;
}

function scheduleFileSheetProbe() {
    if (fileSheetProbeState.debounceTimer) {
        clearTimeout(fileSheetProbeState.debounceTimer);
    }
    fileSheetProbeState.debounceTimer = setTimeout(() => {
        fileSheetProbeState.debounceTimer = null;
        void probeFileSheetsForModal();
    }, 150);
}

function suggestFileIdFromName(fileName) {
    const stem = String(fileName || "")
        .replace(/\.[^.]+$/, "")
        .replace(/[^A-Za-z0-9._-]+/g, "-")
        .replace(/^-+|-+$/g, "");
    return stem || "file-ds";
}

function setFileBrowserError(msg = "") {
    if (!els.fileBrowserError) return;
    if (!msg) {
        els.fileBrowserError.textContent = "";
        els.fileBrowserError.classList.add("hidden");
    } else {
        els.fileBrowserError.textContent = msg;
        els.fileBrowserError.classList.remove("hidden");
    }
}

function applySelectedFileBrowserEntry(entry) {
    if (!entry) return;
    const chosenPath = entry.relativePath || entry.path || "";
    if (els.filePath) {
        els.filePath.value = chosenPath;
    }
    state.fileUploadPayload = null;
    if (els.fileUploadInput) {
        els.fileUploadInput.value = "";
    }
    if (els.fileId && !els.fileId.disabled && !els.fileId.value.trim()) {
        els.fileId.value = suggestFileIdFromName(entry.name);
    }
    if (els.fileBrowserModal) {
        els.fileBrowserModal.classList.add("hidden");
    }
    fileSheetProbeState.modeTouched = false;
    syncFileFormatFieldsUi();
    void probeFileSheetsForModal();
    if (els.filePath) {
        els.filePath.focus();
    }
}

function formatBrowserFileSize(bytes) {
    if (typeof bytes !== "number" || Number.isNaN(bytes)) return "";
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function renderFileBrowserEntries(entries) {
    if (!els.fileBrowserList) return;
    els.fileBrowserList.innerHTML = "";
    fileBrowserState.selectedEntry = null;
    if (els.fileBrowserSelectBtn) els.fileBrowserSelectBtn.disabled = true;
    if (els.fileBrowserSelectedHint) {
        els.fileBrowserSelectedHint.textContent = "Select a .csv, .txt, .xls, or .xlsx file (double-click to choose immediately).";
    }
    if (!Array.isArray(entries) || entries.length === 0) {
        const empty = document.createElement("div");
        empty.className = "file-browser-empty";
        empty.textContent = "No folders or .csv/.txt/.xls/.xlsx files in this directory.";
        els.fileBrowserList.appendChild(empty);
        return;
    }
    for (const entry of entries) {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "file-browser-entry";
        btn.setAttribute("role", "option");
        btn.setAttribute("aria-selected", "false");
        btn.dataset.entryType = entry.type;
        btn.dataset.entryPath = entry.relativePath || entry.path;

        const main = document.createElement("span");
        main.className = "file-browser-entry-main";
        const badge = document.createElement("span");
        badge.className = "file-browser-badge";
        const ext = String(entry.name || "").split(".").pop()?.toUpperCase() || "FILE";
        badge.textContent = entry.type === "dir" ? "DIR" : ext;
        const nameSpan = document.createElement("span");
        nameSpan.className = "file-browser-entry-name";
        nameSpan.textContent = entry.type === "dir" ? `${entry.name}/` : entry.name;
        main.append(badge, nameSpan);

        const meta = document.createElement("span");
        meta.className = "form-hint";
        meta.textContent = entry.type === "file" ? formatBrowserFileSize(entry.size) : "";
        btn.append(main, meta);

        if (entry.type === "dir") {
            btn.addEventListener("click", () => void loadFileBrowserDirectory(entry.path));
        } else {
            btn.addEventListener("click", () => {
                els.fileBrowserList.querySelectorAll(".file-browser-entry.is-selected").forEach(el => {
                    el.classList.remove("is-selected");
                    el.setAttribute("aria-selected", "false");
                });
                btn.classList.add("is-selected");
                btn.setAttribute("aria-selected", "true");
                fileBrowserState.selectedEntry = entry;
                if (els.fileBrowserSelectBtn) els.fileBrowserSelectBtn.disabled = false;
                if (els.fileBrowserSelectedHint) {
                    els.fileBrowserSelectedHint.textContent = entry.relativePath || entry.path;
                }
            });
            btn.addEventListener("dblclick", () => applySelectedFileBrowserEntry(entry));
        }
        els.fileBrowserList.appendChild(btn);
    }
}

async function loadFileBrowserDirectory(dirPath = "", fallbackToDefault = false) {
    const seq = ++fileBrowserState.requestSeq;
    setFileBrowserError("");
    const qs = dirPath ? `?dir=${encodeURIComponent(dirPath)}` : "";
    const res = await apiJson(`/api/v1/files/browse${qs}`, {
        actionLabel: "Browse server files",
        retryFn: () => loadFileBrowserDirectory(dirPath, fallbackToDefault),
        isMutation: false
    });
    if (seq !== fileBrowserState.requestSeq) return false;
    if (!res.ok) {
        if (fallbackToDefault && dirPath) {
            return loadFileBrowserDirectory("", false);
        }
        if (!res.networkError) {
            setFileBrowserError(formatApiErrorMessage(res.data, res.status));
        }
        return false;
    }
    fileBrowserState.currentDir = res.data.currentDir || "";
    fileBrowserState.parentDir = res.data.parentDir || null;
    fileBrowserState.baseDir = res.data.baseDir || null;
    fileBrowserState.homeDir = res.data.homeDir || null;
    if (els.fileBrowserDirInput) els.fileBrowserDirInput.value = fileBrowserState.currentDir;
    if (els.fileBrowserUpBtn) els.fileBrowserUpBtn.disabled = !fileBrowserState.parentDir;
    renderFileBrowserEntries(res.data.entries || []);
    return true;
}

async function openFilePathBrowser() {
    if (!els.fileBrowserModal) return;
    setFileBrowserError("");
    els.fileBrowserModal.classList.remove("hidden");
    const initial = (els.filePath?.value || "").trim();
    await loadFileBrowserDirectory(initial, Boolean(initial));
}

function setFileError(msg = "") {
    if (!els.fileError) return;
    if (!msg) {
        els.fileError.textContent = "";
        els.fileError.classList.add("hidden");
    } else {
        els.fileError.textContent = msg;
        els.fileError.classList.remove("hidden");
    }
}

function openFileModal(fileSummary = null) {
    if (!els.fileModal) return;
    const editing = Boolean(fileSummary && fileSummary.id);
    state.fileEditingId = editing ? fileSummary.id : null;
    state.fileEditingFormat = editing ? (fileSummary.format || fileSummary.configuredFormat || null) : null;
    state.fileUploadPayload = null;

    if (els.fileModalTitle) {
        els.fileModalTitle.textContent = editing
            ? `Edit File Datasource · file:${fileSummary.id}`
            : "Add File Datasource";
    }
    if (els.fileRenameWrap) els.fileRenameWrap.classList.toggle("hidden", !editing);
    if (els.fileRenameInput) els.fileRenameInput.value = editing ? fileSummary.id : "";
    if (els.fileId) {
        els.fileId.value = editing ? fileSummary.id : "";
        els.fileId.disabled = editing;
    }
    if (els.fileFormat) els.fileFormat.value = editing ? (fileSummary.configuredFormat || "AUTO") : "AUTO";
    if (els.filePath) els.filePath.value = editing ? (fileSummary.filePath || "") : "";
    if (els.fileUploadInput) els.fileUploadInput.value = "";
    fileSheetProbeState.seq++;
    fileSheetProbeState.sheets = [];
    fileSheetProbeState.modeTouched = false;
    fileSheetProbeState.lastTargetKey = null;
    fileSheetProbeState.offsetsDraft = {};
    fileSheetProbeState.editingSingleSheet = editing ? (fileSummary.sheetName || null) : null;
    fileSheetProbeState.fallbackStartRow = editing && fileSummary.startRow != null ? fileSummary.startRow : null;
    fileSheetProbeState.fallbackStartColumn = editing && fileSummary.startColumn != null ? fileSummary.startColumn : null;
    fileSheetProbeState.fallbackHasHeader = editing ? (fileSummary.hasHeader !== false) : true;
    if (editing && fileSummary.sheetOffsets && typeof fileSummary.sheetOffsets === "object") {
        for (const [tab, off] of Object.entries(fileSummary.sheetOffsets)) {
            if (!off || typeof off !== "object") continue;
            fileSheetProbeState.offsetsDraft[tab] = {
                startRow: off.startRow != null ? String(off.startRow) : "",
                startColumn: off.startColumn != null ? String(off.startColumn) : "",
                hasHeader: (off.hasHeader !== null && off.hasHeader !== undefined)
                    ? Boolean(off.hasHeader)
                    : fileSheetProbeState.fallbackHasHeader
            };
        }
    }
    if (els.fileSheetMode) els.fileSheetMode.value = "WORKBOOK";
    if (els.fileSheetOffsetsList) els.fileSheetOffsetsList.innerHTML = "";
    if (els.fileStartRow) {
        els.fileStartRow.value = editing && fileSummary.startRow != null ? String(fileSummary.startRow) : "";
    }
    if (els.fileStartCol) {
        els.fileStartCol.value = editing && fileSummary.startColumn != null ? String(fileSummary.startColumn) : "";
    }
    if (els.fileExcelSheetsWrap) els.fileExcelSheetsWrap.classList.add("hidden");
    if (editing && !fileSummary.sheetName && Array.isArray(fileSummary.tables) && fileSummary.tables.length > 1
            && (fileSummary.format === "XLS" || fileSummary.format === "XLSX")) {
        fileSheetProbeState.sheets = [...fileSummary.tables];
        if (els.fileSheetsDetectedHint) {
            els.fileSheetsDetectedHint.textContent = `Detected ${fileSheetProbeState.sheets.length} tabs: ${fileSheetProbeState.sheets.join(", ")}`;
        }
        renderFileSheetOffsetsList(fileSheetProbeState.sheets);
    }
    if (els.fileTxtMode) {
        els.fileTxtMode.value = editing && fileSummary.txtMode === "TEXT" ? "TEXT" : "ROWS";
    }
    if (els.fileCreateWrap) els.fileCreateWrap.classList.toggle("hidden", editing);
    if (els.fileCreateMissing) els.fileCreateMissing.checked = false;
    if (els.fileCreateFields) els.fileCreateFields.classList.add("hidden");
    if (els.fileInitColumns) els.fileInitColumns.value = "";
    if (els.fileInitSheet) els.fileInitSheet.value = "";
    if (els.filePkCol) els.filePkCol.value = editing ? (fileSummary.primaryKeyColumn || "") : "";
    if (els.fileTableName) els.fileTableName.value = editing ? (fileSummary.tableName || "") : "";
    if (els.fileDelimiter) {
        els.fileDelimiter.value = editing && fileSummary.delimiter ? (fileSummary.delimiter === "\t" ? "\\t" : fileSummary.delimiter) : ",";
    }
    if (els.fileCharset) els.fileCharset.value = editing ? (fileSummary.charset || "UTF-8") : "UTF-8";
    if (els.fileDescription) els.fileDescription.value = editing ? (fileSummary.description || "") : "";
    if (els.fileReadonly) {
        els.fileReadonly.checked = editing ? Boolean(fileSummary.configuredReadOnly ?? fileSummary.readOnly) : false;
    }
    if (els.fileHasHeader) {
        els.fileHasHeader.checked = editing ? (fileSummary.hasHeader !== false) : true;
    }
    if (els.fileDeleteBtn) els.fileDeleteBtn.classList.toggle("hidden", !editing);
    if (els.fileSubmit) els.fileSubmit.textContent = editing ? "Save Changes" : "Add File Datasource";
    syncFileFormatFieldsUi();
    setFileError("");
    openWorkspacePanel(els.fileModal);
    if (editing && !fileSummary.sheetName && (fileSummary.format === "XLS" || fileSummary.format === "XLSX")) {
        void probeFileSheetsForModal();
    }
}

async function submitFileModal() {
    setFileError("");
    const id = (state.fileEditingId || els.fileId?.value || "").trim().replace(/^file:/i, "");
    const filePath = (els.filePath?.value || "").trim();
    const format = (els.fileFormat?.value || "AUTO").trim();
    const readOnly = Boolean(els.fileReadonly?.checked);
    const hasHeader = els.fileHasHeader ? Boolean(els.fileHasHeader.checked) : true;
    const delimiter = els.fileDelimiter?.value || ",";
    const charset = (els.fileCharset?.value || "UTF-8").trim();
    const primaryKeyColumn = (els.filePkCol?.value || "").trim();
    const tableName = (els.fileTableName?.value || "").trim();
    const description = (els.fileDescription?.value || "").trim();
    const txtMode = isTxtFormatInModal() ? (els.fileTxtMode?.value || "ROWS") : null;
    const editingId = state.fileEditingId;
    const createIfMissing = !editingId && Boolean(els.fileCreateMissing?.checked);
    const isExcel = isExcelFormatInModal();

    if (!id) {
        setFileError("Datasource ID is required.");
        return;
    }
    if (!filePath && !state.fileUploadPayload) {
        setFileError("Provide a file path or choose a local .csv/.txt/.xls/.xlsx file to upload.");
        return;
    }

    const body = {
        id,
        filePath: filePath || null,
        format,
        readOnly,
        hasHeader,
        delimiter,
        charset: charset || "UTF-8",
        primaryKeyColumn: primaryKeyColumn || null,
        tableName: tableName || null,
        txtMode,
        description: description || null
    };
    if (state.fileUploadPayload) {
        body.fileName = state.fileUploadPayload.fileName;
        body.contentBase64 = state.fileUploadPayload.contentBase64;
    }
    let preProbeStartRow = null;
    let preProbeStartCol = null;
    if (!editingId && isExcel && fileSheetProbeState.sheets.length === 0) {
        try {
            preProbeStartRow = parseOptionalStartRow(els.fileStartRow?.value, "Start row");
            preProbeStartCol = parseOptionalStartColumn(els.fileStartCol?.value, "Start column");
        } catch (err) {
            setFileError(err.message || String(err));
            return;
        }
    }

    if (createIfMissing) {
        body.createIfMissing = true;
        const rawCols = (els.fileInitColumns?.value || "").trim();
        if (rawCols) {
            body.columns = rawCols.split(",").map(c => c.trim()).filter(Boolean);
        }
        const sheetName = (els.fileInitSheet?.value || "").trim();
        if (sheetName) {
            body.sheetName = sheetName;
        }
    } else if (!editingId) {
        let sheets = fileSheetProbeState.sheets;
        if (sheets.length === 0 && isExcel) {
            sheets = await probeFileSheetsForModal();
        }
        if (sheets.length > 1) {
            const mode = els.fileSheetMode?.value || "WORKBOOK";
            if (mode === "SPLIT") {
                body.splitSheets = true;
            } else if (mode === "SINGLE") {
                const chosenSheet = els.fileSheetSelect?.value || sheets[0];
                if (chosenSheet) {
                    body.sheetName = chosenSheet;
                }
            }
        }
    }

    if (isExcel) {
        const showPerTabOffsets = els.fileSheetOffsetsWrap && !els.fileSheetOffsetsWrap.classList.contains("hidden");
        try {
            if (showPerTabOffsets) {
                captureCurrentFileSheetOffsetsDraft();
                const tabConfigs = [];
                const rows = els.fileSheetOffsetsList?.querySelectorAll(".file-sheet-offset-row") || [];
                for (const row of rows) {
                    const tab = row.dataset.sheetName;
                    if (!tab) continue;
                    const sRow = parseOptionalStartRow(
                        row.querySelector("input[data-field='startRow']")?.value,
                        `Tab '${tab}' start row`);
                    const sCol = parseOptionalStartColumn(
                        row.querySelector("input[data-field='startColumn']")?.value,
                        `Tab '${tab}' start column`);
                    const hasHdrEl = row.querySelector("input[data-field='hasHeader']");
                    const sHdr = hasHdrEl ? Boolean(hasHdrEl.checked) : true;
                    tabConfigs.push({ tab, sRow, sCol, sHdr });
                }
                const allSameHasHeader = tabConfigs.length > 0 && tabConfigs.every(t => t.sHdr === tabConfigs[0].sHdr);
                if (allSameHasHeader) {
                    body.hasHeader = tabConfigs[0].sHdr;
                } else {
                    body.hasHeader = true;
                }
                const parsedOffsets = {};
                for (const t of tabConfigs) {
                    const entry = {};
                    if (t.sRow !== null) entry.startRow = t.sRow;
                    if (t.sCol !== null) entry.startColumn = t.sCol;
                    if (!allSameHasHeader) {
                        entry.hasHeader = t.sHdr;
                    }
                    if (Object.keys(entry).length > 0) {
                        parsedOffsets[t.tab] = entry;
                    }
                }
                body.sheetOffsets = Object.keys(parsedOffsets).length > 0 ? parsedOffsets : null;
                body.startRow = body.sheetOffsets ? null : preProbeStartRow;
                body.startColumn = body.sheetOffsets ? null : preProbeStartCol;
            } else {
                body.startRow = parseOptionalStartRow(els.fileStartRow?.value, "Start row");
                body.startColumn = parseOptionalStartColumn(els.fileStartCol?.value, "Start column");
                body.sheetOffsets = null;
            }
        } catch (err) {
            setFileError(err.message || String(err));
            return;
        }
    }

    const res = editingId
        ? await apiJson(`/api/v1/files/${encodeURIComponent(editingId)}`, {
            method: "PATCH",
            body: JSON.stringify(body),
            actionLabel: `Update file:${editingId}`,
            retryFn: () => submitFileModal(),
            isMutation: true
        })
        : await apiJson("/api/v1/files", {
            method: "POST",
            body: JSON.stringify(body),
            actionLabel: `Add file:${id}`,
            retryFn: () => submitFileModal(),
            isMutation: true
        });

    if (!res.ok) {
        setFileError(formatApiErrorMessage(res.data, res.status));
        return;
    }

    state.fileUploadPayload = null;
    closeWorkspacePanel(els.fileModal);
    await loadCellInfo({ autoOpenDefault: false });
    const createdList = (res.data?.splitSheets && Array.isArray(res.data?.fileDatasources))
        ? res.data.fileDatasources
        : null;
    const targetId = createdList && createdList.length > 0 ? createdList[0].id : (res.data?.id || id);
    const saved = (state.cellInfo?.fileDatasources || []).find(f => f.id === targetId);
    if (saved && Array.isArray(saved.tables) && saved.tables.length > 0) {
        const targetTable = (editingId && state.activeView?.kind === "file" && state.activeView.id === editingId && saved.tables.includes(state.activeView.table))
            ? state.activeView.table
            : saved.tables[0];
        await openFileTable(saved, targetTable);
    }
    if (createdList && createdList.length > 1) {
        const names = createdList.map(d => d.datasourceId || `file:${d.id}`).join(", ");
        showBanner("ok", `Added ${createdList.length} file datasources: ${names}.`);
    } else {
        showBanner("ok", `${editingId ? "Updated" : "Added"} file datasource file:${targetId}.`);
    }
}

async function renameFileDatasource() {
    const id = state.fileEditingId;
    if (!id) return;
    const newId = (els.fileRenameInput?.value || "").trim().replace(/^file:/i, "");
    setFileError("");
    if (!newId) {
        setFileError("Enter a new file datasource ID before renaming.");
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "file" && state.activeView.id === id;
    const prevTable = state.activeView?.table || null;
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/files/${encodeURIComponent(id)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename file:${id} to file:${newId}`,
        retryFn: () => renameFileDatasource(),
        isMutation: true
    }));
    if (!res.ok) {
        setFileError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["file"], id, finalId);
    closeWorkspacePanel(els.fileModal);
    await loadCellInfo({ autoOpenDefault: !wasActive });
    if (wasActive) {
        const updated = (state.cellInfo?.fileDatasources || []).find(f => f.id === finalId);
        if (updated) {
            const targetTable = prevTable || (updated.tables || [])[0];
            if (targetTable) await openFileTable(updated, targetTable);
        }
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed file datasource 'file:${id}' to 'file:${finalId}' (${refsTotal} internal reference(s) updated).`);
}

async function deleteFileDatasource() {
    const id = state.fileEditingId;
    if (!id) return;
    if (!confirmDestructiveAction(`Unmount file datasource 'file:${id}' from this Datasheet?`)) {
        return;
    }
    setFileError("");
    const res = await apiJson(`/api/v1/files/${encodeURIComponent(id)}`, {
        method: "DELETE",
        actionLabel: `Unmount file:${id}`,
        retryFn: () => deleteFileDatasource(),
        isMutation: true
    });
    if (!res.ok) {
        setFileError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    closeWorkspacePanel(els.fileModal);
    const wasActive = state.activeView && state.activeView.kind === "file" && state.activeView.id === id;
    await loadCellInfo({ autoOpenDefault: wasActive });
    if (wasActive && !state.activeView) {
        clearWorkspaceGrid();
    }
    showBanner("ok", `Unmounted file datasource file:${id}.`);
}

function setEditGitError(msg = "") {
    if (!els.editGitError) return;
    if (!msg) {
        els.editGitError.textContent = "";
        els.editGitError.classList.add("hidden");
    } else {
        els.editGitError.textContent = msg;
        els.editGitError.classList.remove("hidden");
    }
}

function openEditGitModal(repoName) {
    if (!els.editGitModal || !repoName) return;
    state.gitEditingRepo = repoName;
    if (els.editGitTitle) els.editGitTitle.textContent = `Edit Git Repository · git:${repoName}`;
    if (els.editGitId) els.editGitId.value = repoName;
    if (els.editGitRenameInput) els.editGitRenameInput.value = repoName;
    setEditGitError("");
    openWorkspacePanel(els.editGitModal);
}

async function renameGitRepository() {
    const repoName = state.gitEditingRepo;
    if (!repoName) return;
    const newId = (els.editGitRenameInput?.value || "").trim();
    setEditGitError("");
    if (!newId) {
        setEditGitError("Enter a new repository name before renaming.");
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "git" && state.activeView.id === repoName;
    const prevTable = state.activeView?.table || "Source_Files";
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/logic/repos/${encodeURIComponent(repoName)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename git:${repoName} to git:${newId}`,
        retryFn: () => renameGitRepository(),
        isMutation: true
    }));
    if (!res.ok) {
        setEditGitError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["git"], repoName, finalId);
    closeWorkspacePanel(els.editGitModal);
    await loadCellInfo({ autoOpenDefault: !wasActive });
    if (wasActive) {
        await openGitTable(finalId, prevTable);
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed Git repository 'git:${repoName}' to 'git:${finalId}' (${refsTotal} internal reference(s) updated).`);
}

// ==================== Event Listeners ====================

els.refreshBtn.addEventListener("click", async () => {
    clearBanner();
    if (!state.activeView) {
        await loadCellInfo();
        return;
    }
    const hadPending = isTxtEditorActive()
        ? isTxtEditorDirty()
        : (state.dirtyEdits.size + getDirtyPendingInserts().length) > 0;
    if (isTxtEditorActive()) {
        if (hadPending && !confirmDestructiveAction("Discard unsaved text edits and reload from disk?")) {
            return;
        }
        await reloadActiveViewRows({ preserveSchema: true });
        return;
    }
    if (state.activeView.kind === "rest-ops") {
        const loaded = await loadCellInfo();
        if (!loaded) return;
        resetPendingChanges();
        const updated = (state.cellInfo?.restDatasources || []).find(r => r.id === state.activeView.id);
        if (updated) {
            state.activeView.meta = updated;
            state.rows = updated.operations || [];
            els.gridSubtitle.textContent = `${updated.baseUrl} · ${state.rows.length} callable operation(s) (${updated.authType})`;
        }
        renderGrid();
        return;
    }
    if (state.activeView.kind === "system" || state.activeView.kind === "endpoints") {
        const loaded = await loadCellInfo();
        if (!loaded) return;
    }
    let ok;
    if (isServerPaginatedView() && state.paginationMode === "infinite") {
        const prevCursor = state.currentCursor;
        const prevPageIdx = state.currentPageIndex;
        const prevPageInfo = state.pageInfo;
        resetPaginationState();
        ok = await reloadActiveViewRows();
        if (!ok) {
            state.currentCursor = prevCursor;
            state.currentPageIndex = prevPageIdx;
            state.pageInfo = prevPageInfo;
        }
    } else {
        ok = await reloadActiveViewRows({ cursor: state.currentCursor });
    }
    if (ok && hadPending) {
        resetPendingChanges();
        renderGrid();
    }
});
if (els.shareActiveDsBtn) {
    els.shareActiveDsBtn.addEventListener("click", () => {
        const activeDs = getActiveDatasourceId();
        if (!activeDs) return;
        const activeTable = state.activeView?.table || null;
        const exposed = findExposedForDatasource(activeDs, activeTable);
        const existing = exposed.find(r => r.enabled) || exposed[0];
        if (existing) {
            void openEditExposedResourceModal(existing);
        } else {
            void openExposeResourceModal(activeDs, activeDs === "views" && activeTable ? [activeTable] : []);
        }
    });
}
if (els.editRestBtn) {
    els.editRestBtn.addEventListener("click", () => {
        if (state.activeView && (state.activeView.kind === "rest" || state.activeView.kind === "rest-ops")) {
            void openEditRestModal(state.activeView.id);
        }
    });
}
if (els.refreshDsBtn) {
    els.refreshDsBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "ds") {
            void refreshExternalDs(state.activeView.id);
        }
    });
}
if (els.editDsBtn) {
    els.editDsBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "ds") {
            const current = (state.cellInfo?.dsDatasources || []).find(d => d.id === state.activeView.id) || state.activeView.meta;
            if (current) openEditDsModal(current);
        }
    });
}
if (els.editProgBtn) {
    els.editProgBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "prog") {
            const current = (state.cellInfo?.programmaticDatasources || []).find(p => p.id === state.activeView.id) || state.activeView.meta;
            if (current) openProgModal(current);
        }
    });
}
if (els.editFileBtn) {
    els.editFileBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "file") {
            const current = (state.cellInfo?.fileDatasources || []).find(f => f.id === state.activeView.id) || state.activeView.meta;
            if (current) openFileModal(current);
        }
    });
}
if (els.refreshDerivedBtn) {
    els.refreshDerivedBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "derived") {
            void refreshDerivedDatasource(state.activeView.id);
        }
    });
}
if (els.editDerivedBtn) {
    els.editDerivedBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "derived") {
            const current = (state.cellInfo?.derivedDatasources || []).find(d => d.id === state.activeView.id) || state.activeView.meta;
            if (current) void openEditDerivedModal(current);
        }
    });
}
if (els.editGitBtn) {
    els.editGitBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "git") {
            openEditGitModal(state.activeView.id);
        }
    });
}
if (els.openExposedBtn) {
    els.openExposedBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "exposed") {
            const current = (state.cellInfo?.exposedResources || []).find(
                r => String(r.resourceName || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (current && typeof navigateToDsUri === "function") {
                void navigateToDsUri(current.resourceUri);
            }
        }
    });
}
if (els.editExposedBtn) {
    els.editExposedBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "exposed") {
            const current = (state.cellInfo?.exposedResources || []).find(
                r => String(r.resourceName || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (current) void openEditExposedResourceModal(current);
        }
    });
}
if (els.toggleExposedBtn) {
    els.toggleExposedBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "exposed") {
            const current = (state.cellInfo?.exposedResources || []).find(
                r => String(r.resourceName || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (current) void toggleExposedResourceEnabled(current);
        }
    });
}
if (els.deleteExposedBtn) {
    els.deleteExposedBtn.addEventListener("click", () => {
        if (state.activeView && state.activeView.kind === "exposed") {
            void unexposeResource(state.activeView.id);
        }
    });
}
if (els.exposedDetailCopyBtn) {
    els.exposedDetailCopyBtn.addEventListener("click", async () => {
        const uri = els.exposedDetailUri?.textContent || "";
        if (!uri) return;
        await copyText(uri);
        els.exposedDetailCopyBtn.textContent = "Copied";
        window.setTimeout(() => {
            if (els.exposedDetailCopyBtn) {
                els.exposedDetailCopyBtn.textContent = "Copy";
            }
        }, 1200);
        showBanner("ok", `Copied ${uri}`);
    });
}
if (els.manageSchemaBtn) {
    els.manageSchemaBtn.addEventListener("click", () => openSchemaModal("structure"));
}
if (els.sqlSessionBtn) {
    els.sqlSessionBtn.addEventListener("click", () => {
        const dbId = state.activeView?.kind === "sql" ? state.activeView.id : null;
        void openSqlSessionPanel(dbId);
    });
}
els.addColumnBtn.addEventListener("click", openAddColumnModal);
els.addRowBtn.addEventListener("click", addPendingRow);
els.discardBtn.addEventListener("click", discardAllPendingChanges);
els.commitBtn.addEventListener("click", commitDirtyEdits);
els.openapiBtn.addEventListener("click", openOpenApiModal);
els.newEndpointBtn.addEventListener("click", openNewEndpointModal);
els.connectSqlBtn.addEventListener("click", openConnectSqlModal);
els.linkRestBtn.addEventListener("click", openLinkRestModal);
if (els.linkDsBtn) {
    els.linkDsBtn.addEventListener("click", openLinkDsModal);
}
if (els.linkProgBtn) {
    els.linkProgBtn.addEventListener("click", () => openProgModal(null));
}
if (els.linkFileBtn) {
    els.linkFileBtn.addEventListener("click", () => openFileModal(null));
}
if (els.deriveDsBtn) {
    els.deriveDsBtn.addEventListener("click", () => void openCreateDerivedModal());
}
if (els.exposeResourceBtn) {
    els.exposeResourceBtn.addEventListener("click", () => void openExposeResourceModal());
}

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
els.gridContainer.addEventListener("scroll", () => {
    closeLookupDropdown();
    handleGridContainerScroll();
}, { passive: true });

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
if (els.arrangeSortColsBtn) {
    els.arrangeSortColsBtn.addEventListener("click", arrangeColumnsBySortPrecedence);
}
if (els.selectAllRowsBtn) {
    els.selectAllRowsBtn.addEventListener("click", selectAllVisibleRows);
}
if (els.clearSelectedRowsBtn) {
    els.clearSelectedRowsBtn.addEventListener("click", clearSelectedRows);
}
if (els.deleteSelectedBtn) {
    els.deleteSelectedBtn.addEventListener("click", () => void deleteSelectedRows());
}

// Global keyboard shortcuts (Escape dismisses connection modal, Cmd/Ctrl+S commit, '/' focus search)
document.addEventListener("keydown", (e) => {
    if (isConnectionModalOpen()) {
        if (e.key === "Escape") {
            e.preventDefault();
            dismissConnectionModal();
        }
        return;
    }
    if (isTextCellModalOpen()) {
        if (textCellEditor.handleGlobalKeyDown(e)) {
            return;
        }
        if (e.key === "Escape") {
            e.preventDefault();
            closeTextCellModal();
        }
        return;
    }
    if (els.viewParamsModal && !els.viewParamsModal.classList.contains("hidden")) {
        if (e.key === "Escape") {
            e.preventDefault();
            closeViewParamsModal(false);
        }
        return;
    }
    if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "s") {
        e.preventDefault();
        if (isTxtEditorActive()) {
            if (isTxtEditorDirty() && isEditableView()) {
                void saveTxtEditorContent();
            }
        } else if (isEditableView() && (state.dirtyEdits.size + getDirtyPendingInserts().length) > 0) {
            void commitDirtyEdits();
        }
        return;
    }
    const anyOverlayModalOpen = [
        els.addColModal, els.connectionModal, els.authModal, els.textCellModal, els.viewParamsModal
    ].some(m => m && !m.classList.contains("hidden"));
    const anyModalOpen = anyOverlayModalOpen || isWorkspacePanelOpen();
    if (!anyModalOpen && isTxtEditorActive() && txtEditor.handleGlobalKeyDown(e)) {
        return;
    }
    if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "l" && !anyOverlayModalOpen && els.dsLocationInput) {
        e.preventDefault();
        els.dsLocationInput.focus();
        els.dsLocationInput.select();
        return;
    }
    const target = e.target;
    const tag = target && target.tagName ? target.tagName.toUpperCase() : "";
    const inEditable = tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || Boolean(target && target.isContentEditable);
    if (e.altKey && !e.metaKey && !e.ctrlKey && !inEditable && !anyModalOpen) {
        if (e.key === "ArrowLeft" && typeof navigateHistoryBy === "function") {
            e.preventDefault();
            void navigateHistoryBy(-1);
            return;
        }
        if (e.key === "ArrowRight" && typeof navigateHistoryBy === "function") {
            e.preventDefault();
            void navigateHistoryBy(1);
            return;
        }
    }
    if (e.key === "/" && !e.metaKey && !e.ctrlKey && !e.altKey && !inEditable && !anyModalOpen && !els.gridBar.classList.contains("hidden")) {
        e.preventDefault();
        els.gridSearchInput.focus();
        els.gridSearchInput.select();
    }
});

els.modalClose.addEventListener("click", () => closeWorkspacePanel(els.codeModal));
els.modalCommitBtn.addEventListener("click", handleModalSave);

// SQL Connect / Edit modal events
els.sqlModalClose.addEventListener("click", () => closeWorkspacePanel(els.sqlModal));
if (els.sqlRenameBtn) {
    els.sqlRenameBtn.addEventListener("click", () => void renameSqlDatasource());
}
els.sqlPresetSqlite.addEventListener("click", () => {
    els.sqlId.value = "extra-sqlite";
    els.sqlJdbcUrl.value = "jdbc:sqlite:db/extra.db";
    els.sqlDriver.value = "org.sqlite.JDBC";
    els.sqlUser.value = "";
    els.sqlPass.value = "";
});
els.sqlPresetPg.addEventListener("click", () => {
    els.sqlId.value = "analytics-pg";
    els.sqlJdbcUrl.value = "jdbc:postgresql://localhost:5432/analytics";
    els.sqlDriver.value = "org.postgresql.Driver";
    els.sqlUser.value = "${ANALYTICS_PG_DB_USERNAME}";
    els.sqlPass.value = "${ANALYTICS_PG_DB_PASSWORD}";
});
els.sqlPresetMysql.addEventListener("click", () => {
    els.sqlId.value = "orders-mysql";
    els.sqlJdbcUrl.value = "jdbc:mysql://localhost:3306/orders";
    els.sqlDriver.value = "com.mysql.cj.jdbc.Driver";
    els.sqlUser.value = "${ORDERS_MYSQL_DB_USERNAME}";
    els.sqlPass.value = "${ORDERS_MYSQL_DB_PASSWORD}";
});
if (els.sqlPresetMariadb) {
    els.sqlPresetMariadb.addEventListener("click", () => {
        els.sqlId.value = "orders-mariadb";
        els.sqlJdbcUrl.value = "jdbc:mariadb://localhost:3306/orders";
        els.sqlDriver.value = "org.mariadb.jdbc.Driver";
        els.sqlUser.value = "${ORDERS_MARIADB_DB_USERNAME}";
        els.sqlPass.value = "${ORDERS_MARIADB_DB_PASSWORD}";
    });
}
if (els.sqlPresetOracle) {
    els.sqlPresetOracle.addEventListener("click", () => {
        els.sqlId.value = "erp-oracle";
        els.sqlJdbcUrl.value = "jdbc:oracle:thin:@//localhost:1521/FREEPDB1";
        els.sqlDriver.value = "oracle.jdbc.OracleDriver";
        els.sqlUser.value = "${ERP_ORACLE_DB_USERNAME}";
        els.sqlPass.value = "${ERP_ORACLE_DB_PASSWORD}";
    });
}
if (els.sqlPresetSybase) {
    els.sqlPresetSybase.addEventListener("click", () => {
        els.sqlId.value = "legacy-sybase";
        els.sqlJdbcUrl.value = "jdbc:jtds:sybase://localhost:5000/mydb";
        els.sqlDriver.value = "net.sourceforge.jtds.jdbc.Driver";
        els.sqlUser.value = "${LEGACY_SYBASE_DB_USERNAME}";
        els.sqlPass.value = "${LEGACY_SYBASE_DB_PASSWORD}";
    });
}
if (els.sqlPresetSqlserver) {
    els.sqlPresetSqlserver.addEventListener("click", () => {
        els.sqlId.value = "reporting-mssql";
        els.sqlJdbcUrl.value = "jdbc:sqlserver://localhost:1433;databaseName=reporting;encrypt=true;trustServerCertificate=true";
        els.sqlDriver.value = "com.microsoft.sqlserver.jdbc.SQLServerDriver";
        els.sqlUser.value = "${REPORTING_MSSQL_DB_USERNAME}";
        els.sqlPass.value = "${REPORTING_MSSQL_DB_PASSWORD}";
    });
}
if (els.sqlAutoIncludeTables) {
    els.sqlAutoIncludeTables.addEventListener("change", () => renderSqlTablesPicker());
}
if (els.sqlDiscoverTablesBtn) {
    els.sqlDiscoverTablesBtn.addEventListener("click", () => void discoverSqlTables());
}
if (els.sqlIncludeAllBtn) {
    els.sqlIncludeAllBtn.addEventListener("click", () => void includeAllSqlTables());
}
if (els.sqlDeleteBtn) {
    els.sqlDeleteBtn.addEventListener("click", () => void disconnectSqlDatasource());
}
els.sqlTestBtn.addEventListener("click", testSqlConnection);
els.sqlConnectSubmit.addEventListener("click", submitConnectSql);

// Create Table modal events
els.tableModalClose.addEventListener("click", () => closeWorkspacePanel(els.tableModal));
els.tableAddColBtn.addEventListener("click", () => addTableColumnRow());
if (els.tableAddFkBtn) els.tableAddFkBtn.addEventListener("click", () => addTableFkRow());
els.tableCreateSubmit.addEventListener("click", submitCreateTable);

// Add Column modal events
els.addColModalClose.addEventListener("click", () => els.addColModal.classList.add("hidden"));
els.addColName.addEventListener("input", updateAddColumnPreview);
els.addColType.addEventListener("change", updateAddColumnPreview);
els.addColNullable.addEventListener("change", updateAddColumnPreview);
els.addColDefault.addEventListener("input", updateAddColumnPreview);
if (els.addColFkTable) {
    els.addColFkTable.addEventListener("change", async () => {
        if (els.addColFkColumn) els.addColFkColumn.value = "";
        await populateReferencedColumnsDatalist(
            state.activeView?.id,
            els.addColFkTable.value,
            els.addColFkColsList,
            els.addColFkColumn,
            true
        );
        updateAddColumnPreview();
    });
}
if (els.addColFkColumn) els.addColFkColumn.addEventListener("input", updateAddColumnPreview);
if (els.addColFkOnDelete) els.addColFkOnDelete.addEventListener("change", updateAddColumnPreview);
if (els.addColFkOnUpdate) els.addColFkOnUpdate.addEventListener("change", updateAddColumnPreview);
els.addColName.addEventListener("keydown", (e) => {
    if (e.key === "Enter") void submitAddColumn();
});
els.addColDefault.addEventListener("keydown", (e) => {
    if (e.key === "Enter") void submitAddColumn();
});
els.addColSubmit.addEventListener("click", submitAddColumn);

// Views modal events
if (els.deriveModalClose) {
    els.deriveModalClose.addEventListener("click", () => closeWorkspacePanel(els.deriveModal));
}
if (els.deriveRenameBtn) {
    els.deriveRenameBtn.addEventListener("click", () => void renameDerivedView());
}
if (els.deriveModeBtnSql) els.deriveModeBtnSql.addEventListener("click", () => void switchDeriveMode("SQL"));
if (els.deriveModeBtnGraph) els.deriveModeBtnGraph.addEventListener("click", () => void switchDeriveMode("GRAPH"));
if (els.deriveModeBtnQbe) els.deriveModeBtnQbe.addEventListener("click", () => void switchDeriveMode("QBE"));
if (els.deriveKind) els.deriveKind.addEventListener("change", syncDeriveKindAndEditableUi);
if (els.deriveSql) {
    els.deriveSql.addEventListener("input", () => {
        if (pendingModeSwitch) {
            clearPendingModeSwitch();
            setDeriveModeWarning([]);
        }
    });
}
if (els.deriveMaterialized) els.deriveMaterialized.addEventListener("change", syncDeriveKindAndEditableUi);
if (els.deriveReadonly) els.deriveReadonly.addEventListener("change", syncDeriveKindAndEditableUi);
if (els.deriveAddInputBtn) els.deriveAddInputBtn.addEventListener("click", () => void addDeriveInputRow({}));
if (els.deriveAddParamBtn) els.deriveAddParamBtn.addEventListener("click", () => addDeriveParamRow({}));
if (els.deriveDetectParamsBtn) els.deriveDetectParamsBtn.addEventListener("click", () => void detectDeriveParametersFromQuery());
if (els.derivePreviewBtn) els.derivePreviewBtn.addEventListener("click", () => void previewDerivedDatasource());
if (els.deriveSubmit) els.deriveSubmit.addEventListener("click", () => void submitDerivedDatasource());
if (els.deriveDeleteBtn) {
    els.deriveDeleteBtn.addEventListener("click", () => {
        if (state.deriveEditingId) void deleteDerivedDatasource(state.deriveEditingId);
    });
}

// String cell popup text editor modal events
if (els.textCellClose) els.textCellClose.addEventListener("click", () => closeTextCellModal());
if (els.textCellCancelBtn) els.textCellCancelBtn.addEventListener("click", () => closeTextCellModal());
if (els.textCellApplyBtn) els.textCellApplyBtn.addEventListener("click", () => applyTextCellModalEdit());
if (els.textCellModal) {
    els.textCellModal.addEventListener("click", (e) => {
        if (suppressTextCellBackdropClose) return;
        if (e.target === els.textCellModal) closeTextCellModal();
    });
}
if (els.textCellModalCard) {
    els.textCellModalCard.querySelectorAll("[data-resize-dir]").forEach((handleEl) => {
        handleEl.addEventListener("pointerdown", (e) => {
            if (e.button !== 0 || !els.textCellModalCard) return;
            const dir = handleEl.dataset.resizeDir || "";
            if (!dir) return;
            e.preventDefault();
            e.stopPropagation();
            const startX = e.clientX;
            const startY = e.clientY;
            const rect = els.textCellModalCard.getBoundingClientRect();
            const startW = rect.width;
            const startH = rect.height;
            const hasE = dir.includes("e");
            const hasW = dir.includes("w");
            const hasS = dir.includes("s");
            const hasN = dir.includes("n");
            let latestW = hasE || hasW ? startW : null;
            let latestH = hasS || hasN ? startH : null;

            suppressTextCellBackdropClose = true;
            els.textCellModal?.classList.add("is-resizing");

            const onMove = (ev) => {
                const dx = ev.clientX - startX;
                const dy = ev.clientY - startY;
                if (hasE) latestW = startW + dx * 2;
                else if (hasW) latestW = startW - dx * 2;
                if (hasS) latestH = startH + dy * 2;
                else if (hasN) latestH = startH - dy * 2;
                applyTextCellModalSize(latestW, latestH, { persist: false });
            };
            const onUp = () => {
                window.removeEventListener("pointermove", onMove);
                window.removeEventListener("pointerup", onUp);
                window.removeEventListener("pointercancel", onUp);
                els.textCellModal?.classList.remove("is-resizing");
                applyTextCellModalSize(latestW, latestH, { persist: true });
                window.setTimeout(() => {
                    suppressTextCellBackdropClose = false;
                }, 0);
            };
            window.addEventListener("pointermove", onMove);
            window.addEventListener("pointerup", onUp);
            window.addEventListener("pointercancel", onUp);
        });
    });
}
if (els.textCellResizeHandle) {
    els.textCellResizeHandle.addEventListener("dblclick", (e) => {
        e.preventDefault();
        resetTextCellModalSize();
    });
    els.textCellResizeHandle.addEventListener("keydown", (e) => {
        if (!els.textCellModalCard) return;
        const rect = els.textCellModalCard.getBoundingClientRect();
        const step = e.shiftKey ? 48 : 20;
        if (e.key === "ArrowRight") {
            e.preventDefault();
            applyTextCellModalSize(rect.width + step, null, { persist: true });
        } else if (e.key === "ArrowLeft") {
            e.preventDefault();
            applyTextCellModalSize(rect.width - step, null, { persist: true });
        } else if (e.key === "ArrowDown") {
            e.preventDefault();
            applyTextCellModalSize(null, rect.height + step, { persist: true });
        } else if (e.key === "ArrowUp") {
            e.preventDefault();
            applyTextCellModalSize(null, rect.height - step, { persist: true });
        } else if (e.key === "Enter") {
            e.preventDefault();
            resetTextCellModalSize();
        }
    });
}

// Parameterized view prompt modal events
if (els.viewParamsClose) els.viewParamsClose.addEventListener("click", () => closeViewParamsModal(false));
if (els.viewParamsCancel) els.viewParamsCancel.addEventListener("click", () => closeViewParamsModal(false));
if (els.viewParamsSubmit) els.viewParamsSubmit.addEventListener("click", () => void submitViewParamsModal());
if (els.viewParamsModal) {
    els.viewParamsModal.addEventListener("click", (e) => {
        if (e.target === els.viewParamsModal) closeViewParamsModal(false);
    });
}

// SQL Schema Management modal events
if (els.schemaModalClose) els.schemaModalClose.addEventListener("click", () => closeWorkspacePanel(els.schemaModal));
if (els.schemaTabBtnStructure) els.schemaTabBtnStructure.addEventListener("click", () => switchSchemaTab("structure"));
if (els.schemaTabBtnLookups) els.schemaTabBtnLookups.addEventListener("click", () => switchSchemaTab("lookups"));
if (els.schemaTabBtnMigrations) els.schemaTabBtnMigrations.addEventListener("click", () => switchSchemaTab("migrations"));
if (els.schemaRenameTableSubmit) els.schemaRenameTableSubmit.addEventListener("click", () => void submitRenameTable());
if (els.schemaDropTableBtn) els.schemaDropTableBtn.addEventListener("click", () => void submitDropTable());
if (els.schemaLkpColumn) {
    els.schemaLkpColumn.addEventListener("change", () => {
        const existing = findColumnLookup(els.schemaLkpColumn.value);
        if (existing) loadLookupIntoForm(existing);
    });
}
if (els.schemaLkpType) els.schemaLkpType.addEventListener("change", syncSchemaLookupTypeUi);
if (els.schemaLkpTargetDs) els.schemaLkpTargetDs.addEventListener("change", () => populateSchemaLookupTargetTables());
if (els.schemaLkpPreviewBtn) els.schemaLkpPreviewBtn.addEventListener("click", () => void testPreviewSchemaLookup());
if (els.schemaLkpSaveBtn) els.schemaLkpSaveBtn.addEventListener("click", () => void saveSchemaLookup());
if (els.schemaMigRefreshBtn) els.schemaMigRefreshBtn.addEventListener("click", () => void loadSchemaMigrationsTab());
if (els.schemaMigPruneBtn) els.schemaMigPruneBtn.addEventListener("click", () => void pruneSchemaReversions());
if (els.schemaMigExportBtn) els.schemaMigExportBtn.addEventListener("click", () => void exportSchemaMigrations());
if (els.schemaMigDeployBtn) els.schemaMigDeployBtn.addEventListener("click", () => void deploySchemaMigrations());

// Edit REST modal events
if (els.editRestClose) els.editRestClose.addEventListener("click", () => closeWorkspacePanel(els.editRestModal));
if (els.editRestRenameBtn) els.editRestRenameBtn.addEventListener("click", () => void renameRestDatasource());
if (els.editRestSubmit) els.editRestSubmit.addEventListener("click", () => void submitEditRest());
if (els.editRestDeleteBtn) els.editRestDeleteBtn.addEventListener("click", () => void deleteRestDatasource());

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

// Programmatic Datasource panel events
if (els.progModalClose) els.progModalClose.addEventListener("click", () => closeWorkspacePanel(els.progModal));
if (els.progSubmit) els.progSubmit.addEventListener("click", () => void submitProgModal());
if (els.progRenameBtn) els.progRenameBtn.addEventListener("click", () => void renameProgDatasource());
if (els.progDeleteBtn) els.progDeleteBtn.addEventListener("click", () => void deleteProgDatasource());

// CSV & Excel File Datasource panel events
if (els.fileModalClose) els.fileModalClose.addEventListener("click", () => closeWorkspacePanel(els.fileModal));
if (els.fileSubmit) els.fileSubmit.addEventListener("click", () => void submitFileModal());
if (els.fileRenameBtn) els.fileRenameBtn.addEventListener("click", () => void renameFileDatasource());
if (els.fileDeleteBtn) els.fileDeleteBtn.addEventListener("click", () => void deleteFileDatasource());
if (els.fileChoosePathBtn) els.fileChoosePathBtn.addEventListener("click", () => void openFilePathBrowser());
if (els.filePath) {
    els.filePath.addEventListener("input", () => {
        fileSheetProbeState.modeTouched = false;
        syncFileFormatFieldsUi();
        scheduleFileSheetProbe();
    });
    els.filePath.addEventListener("change", () => {
        syncFileFormatFieldsUi();
        void probeFileSheetsForModal();
    });
}
if (els.fileFormat) {
    els.fileFormat.addEventListener("change", () => {
        syncFileFormatFieldsUi();
        void probeFileSheetsForModal();
    });
}
if (els.txtModeRowsBtn) {
    els.txtModeRowsBtn.addEventListener("click", () => void switchActiveTxtViewMode("ROWS"));
}
if (els.txtModeTextBtn) {
    els.txtModeTextBtn.addEventListener("click", () => void switchActiveTxtViewMode("TEXT"));
}
if (els.fileSheetMode) {
    els.fileSheetMode.addEventListener("change", () => {
        fileSheetProbeState.modeTouched = true;
        syncFileExcelSheetModeUi();
    });
}
if (els.fileBrowserClose) els.fileBrowserClose.addEventListener("click", () => els.fileBrowserModal?.classList.add("hidden"));
if (els.fileBrowserGoBtn) {
    els.fileBrowserGoBtn.addEventListener("click", () => void loadFileBrowserDirectory((els.fileBrowserDirInput?.value || "").trim()));
}
if (els.fileBrowserDirInput) {
    els.fileBrowserDirInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            void loadFileBrowserDirectory((els.fileBrowserDirInput?.value || "").trim());
        }
    });
}
if (els.fileBrowserUpBtn) {
    els.fileBrowserUpBtn.addEventListener("click", () => {
        if (fileBrowserState.parentDir) void loadFileBrowserDirectory(fileBrowserState.parentDir);
    });
}
if (els.fileBrowserBaseBtn) {
    els.fileBrowserBaseBtn.addEventListener("click", () => {
        void loadFileBrowserDirectory(fileBrowserState.baseDir || "");
    });
}
if (els.fileBrowserHomeBtn) {
    els.fileBrowserHomeBtn.addEventListener("click", () => {
        void loadFileBrowserDirectory(fileBrowserState.homeDir || "~");
    });
}
if (els.fileBrowserSelectBtn) {
    els.fileBrowserSelectBtn.addEventListener("click", () => {
        if (fileBrowserState.selectedEntry) {
            applySelectedFileBrowserEntry(fileBrowserState.selectedEntry);
        }
    });
}
if (els.fileCreateMissing) {
    els.fileCreateMissing.addEventListener("change", () => {
        syncFileFormatFieldsUi();
        void probeFileSheetsForModal();
    });
}
if (els.fileUploadInput) {
    els.fileUploadInput.addEventListener("change", () => {
        const file = els.fileUploadInput.files && els.fileUploadInput.files[0];
        if (!file) {
            state.fileUploadPayload = null;
            syncFileFormatFieldsUi();
            void probeFileSheetsForModal();
            return;
        }
        const reader = new FileReader();
        reader.onload = () => {
            const result = typeof reader.result === "string" ? reader.result : "";
            const commaIdx = result.indexOf(",");
            const base64 = commaIdx >= 0 ? result.slice(commaIdx + 1) : result;
            state.fileUploadPayload = { fileName: file.name, contentBase64: base64 };
            if (els.filePath && !els.filePath.value.trim()) {
                els.filePath.value = `files/${file.name}`;
            }
            if (els.fileId && !els.fileId.disabled && !els.fileId.value.trim()) {
                els.fileId.value = suggestFileIdFromName(file.name);
            }
            fileSheetProbeState.modeTouched = false;
            syncFileFormatFieldsUi();
            void probeFileSheetsForModal();
        };
        reader.readAsDataURL(file);
    });
}

// Edit Git Repo panel events
if (els.editGitClose) els.editGitClose.addEventListener("click", () => closeWorkspacePanel(els.editGitModal));
if (els.editGitRenameBtn) els.editGitRenameBtn.addEventListener("click", () => void renameGitRepository());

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
els.restLinkSubmit.addEventListener("click", submitLinkRest);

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

if (els.addFormBtn) {
    els.addFormBtn.addEventListener("click", () => formsController.openEditor(null));
}
if (els.createFormFromGridBtn) {
    els.createFormFromGridBtn.addEventListener("click", () => {
        const target = getActiveBindableTarget();
        if (target) {
            void formsController.openEditorForTable(target.datasourceId, target.tableName);
        }
    });
}
if (els.editFormBtn) {
    els.editFormBtn.addEventListener("click", () => {
        if (state.activeView?.kind !== "form") return;
        const formObj = (state.cellInfo?.forms || []).find(
            f => String(f.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        ) || state.activeView.meta;
        if (formObj) {
            formsController.openEditor(formObj);
        }
    });
}

// Try drawer events
els.tryCloseBtn.addEventListener("click", () => els.tryDrawer.classList.add("hidden"));
els.trySendBtn.addEventListener("click", sendTryRequest);

document.querySelectorAll(".nav-section-toggle[data-section-key]").forEach(btn => {
    btn.addEventListener("click", () => {
        const key = btn.dataset.sectionKey;
        if (!key) return;
        if (key === "system") {
            setTreeSectionCollapsed("system", Boolean(state.showSystemDatasources));
        } else {
            setTreeSectionCollapsed(key, !state.collapsedTreeSections.has(key));
        }
    });
});
syncTreeSectionsVisibility();
syncSystemDatasourcesVisibility();

// Connection Recovery Modal & Offline Indicators
if (els.connRetryBtn) {
    els.connRetryBtn.addEventListener("click", () => void retryConnection());
}
if (els.connDismissBtn) {
    els.connDismissBtn.addEventListener("click", dismissConnectionModal);
}
if (els.connReloadBtn) {
    els.connReloadBtn.addEventListener("click", () => window.location.reload());
}
if (els.connAutoRetry) {
    els.connAutoRetry.addEventListener("change", () => {
        if (els.connAutoRetry.checked && connectionState.disconnected) {
            startAutoRetryTimer();
        } else {
            stopAutoRetryTimer();
        }
    });
}
if (els.cellBadge) {
    els.cellBadge.addEventListener("click", () => {
        if (!connectionState.disconnected) return;
        renderConnectionModal();
        openConnectionModal();
    });
}
window.addEventListener("offline", async () => {
    const { reachable } = await probeServerHealth();
    if (!reachable) {
        reportConnectionFailure({
            url: "/api/v1/health",
            method: "GET",
            actionLabel: "Network connection",
            reason: "Browser reported offline",
            retryFn: null,
            isMutation: false
        });
    }
});
window.addEventListener("online", () => {
    if (connectionState.disconnected) {
        void runBackgroundHealthCheck();
    }
});

// ==================== IAM Auth, Live Streaming (WS/SSE) & Polyglot Logic UI ====================

function updateAuthUi(iam) {
    if (iam) state.iamStatus = iam;
    const s = state.iamStatus;
    if (!els.authStatusBtn) return;
    els.authStatusBtn.classList.remove("auth-protected", "auth-signed-in");
    if (!s || !s.authEnabled) {
        els.authStatusBtn.textContent = s?.subject && s.subject !== "anonymous"
            ? `IAM: ${s.subject}`
            : "IAM: Open";
        return;
    }
    if (s.authenticated) {
        els.authStatusBtn.textContent = `IAM: ${s.subject || "Signed In"}`;
        els.authStatusBtn.classList.add("auth-signed-in");
    } else {
        els.authStatusBtn.textContent = "IAM: Sign In";
        els.authStatusBtn.classList.add("auth-protected");
    }
}

async function refreshIamStatus() {
    const res = await apiJson("/api/v1/iam/status", {
        skipDisconnectModal: true,
        isMutation: false
    });
    if (res.ok && res.data) {
        updateAuthUi(res.data);
    }
    return res.data || null;
}

function openAuthModal(message = null) {
    if (!els.authModal) return;
    const s = state.iamStatus || {};
    if (els.authStatusSummary) {
        const algos = Array.isArray(s.algorithms) ? s.algorithms.join(", ") : "HS256/RS256/ES256";
        const roles = Array.isArray(s.roles) ? s.roles.join(", ") : "-";
        els.authStatusSummary.innerHTML = `
            <div class="conn-detail-row"><span class="conn-detail-label">Auth Required</span><span class="conn-detail-val">${s.authEnabled ? "Yes (Bearer JWT)" : "No (Local Open Mode)"}</span></div>
            <div class="conn-detail-row"><span class="conn-detail-label">Subject</span><span class="conn-detail-val">${escapeHtml(s.subject || (s.authenticated ? "authenticated" : "anonymous"))}</span></div>
            <div class="conn-detail-row"><span class="conn-detail-label">Roles</span><span class="conn-detail-val">${escapeHtml(roles || "-")}</span></div>
            <div class="conn-detail-row"><span class="conn-detail-label">Algorithms</span><span class="conn-detail-val">${escapeHtml(algos)}</span></div>
        `;
    }
    if (els.authTokenInput) {
        els.authTokenInput.value = state.authToken || "";
    }
    if (els.authModalStatus) {
        if (message) {
            els.authModalStatus.className = "inline-status error";
            els.authModalStatus.textContent = message;
        } else {
            els.authModalStatus.className = "inline-status hidden";
            els.authModalStatus.textContent = "";
        }
    }
    els.authModal.classList.remove("hidden");
}

function updateStreamPill() {
    if (!els.streamStatusPill) return;
    els.streamStatusPill.classList.remove("live", "paused");
    if (!state.liveStreamEnabled) {
        els.streamStatusPill.textContent = "Stream: Paused";
        els.streamStatusPill.classList.add("paused");
        return;
    }
    const label = state.streamTransport === "ws"
        ? "Live: WS"
        : (state.streamTransport === "sse" ? "Live: SSE" : "Live: Connecting…");
    const suffix = state.streamEventCount > 0 ? ` (${state.streamEventCount})` : "";
    els.streamStatusPill.textContent = `${label}${suffix}`;
    if (state.streamTransport === "ws" || state.streamTransport === "sse") {
        els.streamStatusPill.classList.add("live");
    }
}

function closeLiveStream() {
    if (state.streamRefreshTimer !== null) {
        window.clearTimeout(state.streamRefreshTimer);
        state.streamRefreshTimer = null;
    }
    if (state.wsConn) {
        try {
            state.wsConn.onclose = null;
            state.wsConn.onerror = null;
            state.wsConn.onmessage = null;
            state.wsConn.close();
        } catch {
            // ignore
        }
        state.wsConn = null;
    }
    if (state.sseConn) {
        try {
            state.sseConn.close();
        } catch {
            // ignore
        }
        state.sseConn = null;
    }
}

function cancelPendingStreamRefresh() {
    if (state.streamRefreshTimer !== null) {
        window.clearTimeout(state.streamRefreshTimer);
        state.streamRefreshTimer = null;
    }
}

async function runWithRenameLiveGuard(task) {
    cancelPendingStreamRefresh();
    state.renameInFlight = true;
    try {
        return await task();
    } finally {
        cancelPendingStreamRefresh();
        state.renameInFlight = false;
    }
}

function handleIncomingStreamEvent(evt) {
    if (!evt || typeof evt !== "object") return;
    if (evt.eventType === "PONG" || evt.type === "pong") {
        onHeartbeatPong();
        return;
    }
    if (evt.eventType === "CONNECTED" || evt.eventType === "SUBSCRIBED" || evt.type === "subscribed") {
        return;
    }
    state.streamEventCount += 1;
    updateStreamPill();

    if (connectionState.disconnected || state.unloading || state.renameInFlight) return;
    const eventType = String(evt.eventType || "");
    if (eventType === "DATASOURCE_RENAMED") {
        if (state.streamRefreshTimer !== null) {
            window.clearTimeout(state.streamRefreshTimer);
        }
        state.streamRefreshTimer = window.setTimeout(() => {
            state.streamRefreshTimer = null;
            if (!state.renameInFlight) {
                void loadCellInfo({ autoOpenDefault: false });
            }
        }, 180);
        return;
    }
    const activeDs = getActiveDatasourceId();
    const matchesActiveDs = Boolean(
        activeDs && evt.datasourceId && String(evt.datasourceId).toLowerCase() === activeDs.toLowerCase()
    );
    const shouldRefreshGrid =
        matchesActiveDs ||
        eventType === "TX_COMMITTED" ||
        eventType === "DERIVED_REFRESHED";
    const shouldRefreshMeta =
        eventType === "ENDPOINTS_UPDATED" ||
        eventType === "GIT_COMMIT";

    if (!shouldRefreshGrid && !shouldRefreshMeta) return;
    if (state.dirtyEdits.size > 0 || getDirtyPendingInserts().length > 0 || state.activeLookupDropdown || isTxtEditorDirty() || formsController.isRuntimeDirty()) return;

    if (state.streamRefreshTimer !== null) {
        window.clearTimeout(state.streamRefreshTimer);
    }
    state.streamRefreshTimer = window.setTimeout(() => {
        state.streamRefreshTimer = null;
        if (shouldRefreshMeta) {
            void loadCellInfo();
        }
        if (state.dirtyEdits.size > 0 || getDirtyPendingInserts().length > 0 || state.activeLookupDropdown || isTxtEditorDirty() || formsController.isRuntimeDirty()) {
            return;
        }
        if (shouldRefreshGrid && state.activeView) {
            void reloadActiveViewRows({ preserveSchema: true, skipIfEditing: true, preserveScroll: true });
        }
    }, 180);
}

function connectSseFallback() {
    if (state.unloading || !state.liveStreamEnabled || connectionState.disconnected) return;
    closeLiveStream();
    if (typeof EventSource === "undefined") return;
    const params = new URLSearchParams();
    if (state.authToken) params.set("token", state.authToken);
    params.set("clientId", frontendClientId);
    const es = new EventSource(`/api/v1/stream/events?${params.toString()}`);
    state.sseConn = es;
    es.onopen = () => {
        state.streamTransport = "sse";
        updateStreamPill();
    };
    const onMsg = (e) => {
        if (!e?.data) return;
        try {
            handleIncomingStreamEvent(JSON.parse(e.data));
        } catch {
            // ignore keepalive/non-json frames
        }
    };
    es.onmessage = onMsg;
    es.addEventListener("ROW_INSERTED", onMsg);
    es.addEventListener("ROW_UPDATED", onMsg);
    es.addEventListener("ROW_DELETED", onMsg);
    es.addEventListener("TX_COMMITTED", onMsg);
    es.addEventListener("DERIVED_REFRESHED", onMsg);
    es.addEventListener("ENDPOINTS_UPDATED", onMsg);
    es.addEventListener("GIT_COMMIT", onMsg);
    es.onerror = () => {
        if (state.unloading || connectionState.disconnected) {
            closeLiveStream();
        }
    };
}

function connectLiveStream() {
    if (state.unloading || !state.liveStreamEnabled) {
        closeLiveStream();
        state.streamTransport = "paused";
        updateStreamPill();
        return;
    }
    if (state.iamStatus?.authEnabled && !state.iamStatus?.authenticated && !state.authToken) {
        closeLiveStream();
        state.streamTransport = "paused";
        updateStreamPill();
        return;
    }
    closeLiveStream();
    state.streamTransport = "connecting";
    updateStreamPill();

    if (typeof WebSocket === "undefined") {
        connectSseFallback();
        return;
    }

    const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
    const params = new URLSearchParams();
    if (state.authToken) params.set("token", state.authToken);
    params.set("clientId", frontendClientId);
    const wsUrl = `${proto}//${window.location.host}/api/v1/ws/grid?${params.toString()}`;
    let openedOnce = false;
    try {
        const ws = new WebSocket(wsUrl);
        state.wsConn = ws;
        ws.onopen = () => {
            openedOnce = true;
            clearWsCloseProbeTimer();
            clearPendingWsPong();
            heartbeatState.lastOkAt = Date.now();
            heartbeatState.lastMode = "ws";
            state.streamTransport = "ws";
            updateStreamPill();
            updateCellBadgeConnectionState();
            try {
                ws.send(JSON.stringify({ type: "subscribe", datasourceId: "*" }));
            } catch {
                // ignore
            }
        };
        ws.onmessage = (e) => {
            if (typeof e.data !== "string") return;
            try {
                handleIncomingStreamEvent(JSON.parse(e.data));
            } catch {
                // ignore non-json frames
            }
        };
        ws.onclose = () => {
            if (state.wsConn === ws) state.wsConn = null;
            clearPendingWsPong();
            if (state.unloading || !state.liveStreamEnabled || connectionState.disconnected) return;
            if (!openedOnce) {
                connectSseFallback();
            } else {
                clearWsCloseProbeTimer();
                heartbeatState.wsCloseProbeTimerId = window.setTimeout(() => {
                    heartbeatState.wsCloseProbeTimerId = null;
                    void (async () => {
                        const ok = await verifyHttpHeartbeatAndReport("WebSocket connection closed and server did not respond");
                        if (ok && state.liveStreamEnabled && !connectionState.disconnected && !state.wsConn) {
                            connectLiveStream();
                        }
                    })();
                }, WS_CLOSE_PROBE_DELAY_MS);
            }
        };
        ws.onerror = () => {
            // handled cleanly via onclose fallback without noisy errors
        };
    } catch {
        connectSseFallback();
    }
}

async function openLogicModal() {
    if (!els.logicModal) return;
    if (els.logicModalStatus) {
        els.logicModalStatus.className = "inline-status hidden";
        els.logicModalStatus.textContent = "";
    }
    openWorkspacePanel(els.logicModal);
    await refreshLogicModalData();
}

async function refreshLogicModalData() {
    const [pluginsRes, workersRes] = await Promise.all([
        apiJson("/api/v1/logic/plugins", { skipDisconnectModal: true, isMutation: false }),
        apiJson("/api/v1/logic/workers", { skipDisconnectModal: true, isMutation: false })
    ]);
    if (els.logicPluginsList) {
        els.logicPluginsList.innerHTML = "";
        const descriptors = pluginsRes.data?.pluginDescriptors
            || (pluginsRes.data?.plugins || []).map(p => ({ pluginName: p, runtime: "jvm-inprocess" }));
        if (descriptors.length === 0) {
            els.logicPluginsList.innerHTML = `<div class="nav-empty">No plugins loaded yet</div>`;
        } else {
            for (const d of descriptors) {
                const row = document.createElement("div");
                row.className = "ws-card";
                row.innerHTML = `
                    <div class="ws-card-info">
                        <div class="ws-card-title">${escapeHtml(d.pluginName)}</div>
                    </div>
                    <div class="ws-card-actions"><span class="ds-badge">${escapeHtml(d.runtime || "jvm")}</span></div>
                `;
                els.logicPluginsList.appendChild(row);
            }
        }
    }
    if (els.logicWorkersList) {
        els.logicWorkersList.innerHTML = "";
        const workers = workersRes.data?.workers || [];
        if (workers.length === 0) {
            els.logicWorkersList.innerHTML = `<div class="nav-empty">No external container/polyglot workers registered</div>`;
        } else {
            for (const w of workers) {
                const row = document.createElement("div");
                row.className = "ws-card";
                const loadedCount = Array.isArray(w.loadedArtifacts) ? w.loadedArtifacts.length : 0;
                row.innerHTML = `
                    <div class="ws-card-info">
                        <div class="ws-card-title">${escapeHtml(w.id)} <span class="ds-badge">${escapeHtml(w.runtime)}</span></div>
                        <div class="ws-card-meta">${escapeHtml(w.baseUrl)} · ${loadedCount} artifact(s) loaded</div>
                    </div>
                `;
                const delBtn = document.createElement("button");
                delBtn.type = "button";
                delBtn.className = "btn-icon danger";
                delBtn.textContent = "×";
                delBtn.title = `Remove worker ${w.id}`;
                delBtn.addEventListener("click", async () => {
                    if (!confirmDestructiveAction(`Remove worker '${w.id}' (${w.baseUrl})?`)) {
                        return;
                    }
                    await apiJson(`/api/v1/logic/workers/${encodeURIComponent(w.id)}`, { method: "DELETE" });
                    await refreshLogicModalData();
                    await loadCellInfo();
                });
                const actions = document.createElement("div");
                actions.className = "ws-card-actions";
                actions.appendChild(delBtn);
                row.appendChild(actions);
                els.logicWorkersList.appendChild(row);
            }
        }
    }
    if (els.artifactGitRepo && (state.cellInfo?.gitRepos || []).length > 0 && !els.artifactGitRepo.value.trim()) {
        els.artifactGitRepo.value = state.cellInfo.gitRepos[0];
    }
}

async function registerWorkerFromUi() {
    const runtime = els.workerRegRuntime?.value || "jvm-container";
    const id = els.workerRegId?.value?.trim() || null;
    const baseUrl = els.workerRegUrl?.value?.trim();
    if (!baseUrl) {
        if (els.logicModalStatus) {
            els.logicModalStatus.className = "inline-status error";
            els.logicModalStatus.textContent = "Worker Base URL is required";
        }
        return;
    }
    const res = await apiJson("/api/v1/logic/workers", {
        method: "POST",
        body: JSON.stringify({ id, runtime, baseUrl })
    });
    if (!res.ok) {
        if (els.logicModalStatus) {
            els.logicModalStatus.className = "inline-status error";
            els.logicModalStatus.textContent = res.data?.error || `Failed (${res.status})`;
        }
        return;
    }
    if (els.workerRegId) els.workerRegId.value = "";
    if (els.logicModalStatus) {
        els.logicModalStatus.className = "inline-status ok";
        els.logicModalStatus.textContent = `Registered ${res.data.runtime} worker ${res.data.id}`;
    }
    await refreshLogicModalData();
    await loadCellInfo();
}

async function buildArtifactFromUi() {
    const gitRepo = els.artifactGitRepo?.value?.trim() || state.cellInfo?.gitRepos?.[0]?.name || "";
    if (!gitRepo) {
        if (els.logicModalStatus) {
            els.logicModalStatus.className = "inline-status error";
            els.logicModalStatus.textContent = "Git repository name is required.";
        }
        return;
    }
    const commitHash = els.artifactGitRef?.value?.trim() || "HEAD";
    const runtime = els.artifactRuntime?.value || "jvm-inprocess";
    const res = await apiJson("/api/v1/logic/artifacts/build", {
        method: "POST",
        body: JSON.stringify({ gitRepo, commitHash, runtime, loadWorkers: true })
    });
    if (!res.ok) {
        if (els.logicModalStatus) {
            els.logicModalStatus.className = "inline-status error";
            els.logicModalStatus.textContent = res.data?.error || `Build failed (${res.status})`;
        }
        return;
    }
    const built = res.data?.artifact || {};
    if (els.logicModalStatus) {
        els.logicModalStatus.className = "inline-status ok";
        els.logicModalStatus.textContent =
            `Built ${built.artifactKey || gitRepo} (${built.sourceKind || "artifact"}): plugins=[${(built.pluginNames || []).join(", ")}]`;
    }
    await refreshLogicModalData();
    await loadCellInfo();
}

if (els.authStatusBtn) {
    els.authStatusBtn.addEventListener("click", async () => {
        await refreshIamStatus();
        openAuthModal();
    });
}
if (els.authModalClose) {
    els.authModalClose.addEventListener("click", () => els.authModal.classList.add("hidden"));
}
if (els.authSaveBtn) {
    els.authSaveBtn.addEventListener("click", async () => {
        const tok = (els.authTokenInput?.value || "").trim();
        state.authToken = tok;
        writeStorage("datasheet.authToken", tok);
        const status = await refreshIamStatus();
        if (status?.authEnabled && !status?.authenticated) {
            if (els.authModalStatus) {
                els.authModalStatus.className = "inline-status error";
                els.authModalStatus.textContent = "Token was rejected or missing.";
            }
            return;
        }
        els.authModal.classList.add("hidden");
        stopAuthKeepaliveLoop();
        await loadCellInfo();
        connectLiveStream();
        startHeartbeatLoop();
    });
}
if (els.authSignoutBtn) {
    els.authSignoutBtn.addEventListener("click", async () => {
        state.authToken = "";
        writeStorage("datasheet.authToken", "");
        if (els.authTokenInput) els.authTokenInput.value = "";
        await refreshIamStatus();
        els.authModal.classList.add("hidden");
        await loadCellInfo();
    });
}
if (els.streamStatusPill) {
    els.streamStatusPill.addEventListener("click", () => {
        state.liveStreamEnabled = !state.liveStreamEnabled;
        writeStorage("datasheet.liveStream", String(state.liveStreamEnabled));
        connectLiveStream();
    });
}
if (els.logicRuntimeBtn) {
    els.logicRuntimeBtn.addEventListener("click", () => void openLogicModal());
}
if (els.logicModalClose) {
    els.logicModalClose.addEventListener("click", () => closeWorkspacePanel(els.logicModal));
}
if (els.logicRefreshBtn) {
    els.logicRefreshBtn.addEventListener("click", () => void refreshLogicModalData());
}
if (els.workerRegSubmit) {
    els.workerRegSubmit.addEventListener("click", () => void registerWorkerFromUi());
}
if (els.artifactBuildSubmit) {
    els.artifactBuildSubmit.addEventListener("click", () => void buildArtifactFromUi());
}

// ==================== Datasheet Types Workbench ====================

function setTypesStatus(kind, message) {
    if (!els.typesStatus) return;
    if (!message) {
        els.typesStatus.className = "inline-status hidden";
        els.typesStatus.textContent = "";
        return;
    }
    els.typesStatus.className = `inline-status ${kind || ""}`.trim();
    els.typesStatus.textContent = message;
}

function renderDatasheetTypesPanel() {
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
        else if (t.sourceUri && t.sourceCellId && t.sourceCellId !== state.cellInfo?.cellId) badges.push(`<span class="ds-badge ok">Linked ds://</span>`);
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

async function refreshDatasheetTypes() {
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

async function openTypesModal() {
    if (!els.typesModal) return;
    setTypesStatus("", "");
    if (els.typeTestResult) {
        els.typeTestResult.className = "inline-status hidden";
        els.typeTestResult.textContent = "";
    }
    openWorkspacePanel(els.typesModal);
    await refreshDatasheetTypes();
}

async function registerCustomTypeFromUi() {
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
    await Promise.all([refreshDatasheetTypes(), loadCellInfo({ autoOpenDefault: false })]);
}

async function toggleShareDatasheetType(name, shareable) {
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
    await Promise.all([refreshDatasheetTypes(), loadCellInfo({ autoOpenDefault: false })]);
}

async function removeDatasheetType(name) {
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
    await Promise.all([refreshDatasheetTypes(), loadCellInfo({ autoOpenDefault: false })]);
}

async function testCustomTypeValueFromUi() {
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

async function discoverPeerTypesFromUi() {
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
            if (els.typeLinkUri) els.typeLinkUri.value = t.sourceUri || `ds://${t.sourceCellId}/types/${t.name}`;
        });
        els.typePeerDiscovered.appendChild(chip);
    }
    setTypesStatus("ok", `Discovered ${discovered.length} shared type(s) from peer.`);
}

async function linkPeerTypeFromUi() {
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
    await Promise.all([refreshDatasheetTypes(), loadCellInfo({ autoOpenDefault: false })]);
}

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

const SIDEBAR_DEFAULT_WIDTH = 290;
const SIDEBAR_MIN_WIDTH = 200;
const SIDEBAR_MIN_WORKSPACE_WIDTH = 360;

function getSidebarMaxWidth() {
    const viewportW = window.innerWidth || 1440;
    return Math.max(SIDEBAR_MIN_WIDTH, Math.min(640, viewportW - SIDEBAR_MIN_WORKSPACE_WIDTH));
}

function clampSidebarWidth(width) {
    const maxW = getSidebarMaxWidth();
    const numeric = Number(width);
    const base = Number.isFinite(numeric) && numeric > 0 ? numeric : SIDEBAR_DEFAULT_WIDTH;
    return Math.round(Math.max(SIDEBAR_MIN_WIDTH, Math.min(maxW, base)));
}

function applySidebarWidth(width, { persist = false } = {}) {
    const clamped = clampSidebarWidth(width);
    state.sidebarWidth = clamped;
    if (els.appShell) {
        els.appShell.style.setProperty("--sidebar-width", `${clamped}px`);
    }
    if (els.sidebarResizer) {
        els.sidebarResizer.setAttribute("aria-valuenow", String(clamped));
        els.sidebarResizer.setAttribute("aria-valuemin", String(SIDEBAR_MIN_WIDTH));
        els.sidebarResizer.setAttribute("aria-valuemax", String(getSidebarMaxWidth()));
    }
    if (persist) {
        writeStorage("datasheet.sidebarWidth", String(clamped));
    }
}

function applySidebarCollapsedState() {
    const collapsed = Boolean(state.sidebarCollapsed);
    if (els.appShell) {
        els.appShell.classList.toggle("sidebar-collapsed", collapsed);
    }
    if (els.sidebar) {
        els.sidebar.setAttribute("aria-hidden", collapsed ? "true" : "false");
    }
    if (els.sidebarToggleBtn) {
        els.sidebarToggleBtn.setAttribute("aria-expanded", collapsed ? "false" : "true");
        els.sidebarToggleBtn.setAttribute("aria-label", collapsed ? "Restore sidebar" : "Maximise grid area");
        els.sidebarToggleBtn.title = collapsed ? "Show sidebar" : "Hide sidebar to maximise grid";
    }
}

if (els.sidebarToggleBtn) {
    els.sidebarToggleBtn.addEventListener("click", () => {
        state.sidebarCollapsed = !state.sidebarCollapsed;
        writeStorage("datasheet.sidebarCollapsed", String(state.sidebarCollapsed));
        applySidebarCollapsedState();
    });
}

if (els.sidebarResizer) {
    els.sidebarResizer.addEventListener("pointerdown", (e) => {
        if (e.button !== 0 || state.sidebarCollapsed) return;
        e.preventDefault();
        const startX = e.clientX;
        const measuredWidth = els.sidebar ? els.sidebar.getBoundingClientRect().width : 0;
        const startWidth = measuredWidth > 0 ? measuredWidth : state.sidebarWidth;
        if (els.appShell) {
            els.appShell.classList.add("is-resizing-sidebar");
        }
        const onMove = (ev) => {
            applySidebarWidth(startWidth + (ev.clientX - startX), { persist: false });
        };
        const onUp = () => {
            window.removeEventListener("pointermove", onMove);
            window.removeEventListener("pointerup", onUp);
            window.removeEventListener("pointercancel", onUp);
            if (els.appShell) {
                els.appShell.classList.remove("is-resizing-sidebar");
            }
            applySidebarWidth(state.sidebarWidth, { persist: true });
        };
        window.addEventListener("pointermove", onMove);
        window.addEventListener("pointerup", onUp);
        window.addEventListener("pointercancel", onUp);
    });

    els.sidebarResizer.addEventListener("dblclick", () => {
        if (state.sidebarCollapsed) return;
        applySidebarWidth(SIDEBAR_DEFAULT_WIDTH, { persist: true });
    });

    els.sidebarResizer.addEventListener("keydown", (e) => {
        if (state.sidebarCollapsed) return;
        const step = e.shiftKey ? 48 : 16;
        if (e.key === "ArrowLeft") {
            e.preventDefault();
            applySidebarWidth(state.sidebarWidth - step, { persist: true });
        } else if (e.key === "ArrowRight") {
            e.preventDefault();
            applySidebarWidth(state.sidebarWidth + step, { persist: true });
        } else if (e.key === "Home") {
            e.preventDefault();
            applySidebarWidth(SIDEBAR_MIN_WIDTH, { persist: true });
        } else if (e.key === "End") {
            e.preventDefault();
            applySidebarWidth(getSidebarMaxWidth(), { persist: true });
        } else if (e.key === "Enter") {
            e.preventDefault();
            applySidebarWidth(SIDEBAR_DEFAULT_WIDTH, { persist: true });
        }
    });
}

window.addEventListener("resize", () => {
    applySidebarWidth(state.sidebarWidth, { persist: false });
    if (isTextCellModalOpen() && els.textCellModalCard) {
        const w = els.textCellModalCard.style.width ? parseFloat(els.textCellModalCard.style.width) : null;
        const h = els.textCellModalCard.style.height ? parseFloat(els.textCellModalCard.style.height) : null;
        if (w != null || h != null) {
            applyTextCellModalSize(w, h, { persist: false });
        }
    }
});

applySidebarWidth(state.sidebarWidth, { persist: false });
applySidebarCollapsedState();

// ==================== Interactive SQL Sessions ====================

const sqlSessionState = {
    /** @type {string|null} */
    datasourceId: null,
    /** @type {Record<string, any>} */
    sessionsByDb: {}, // datasourceId -> SessionInfo
    /** @type {Record<string, string[]>} */
    historyByDb: {}, // datasourceId -> string[]
    /** @type {any} */
    lastResponse: null,
    selectedStmtIdx: 0,
    /** @type {string|null} */
    sortCol: null,
    /** @type {"asc"|"desc"|null} */
    sortDir: null,
    filterText: "",
    executing: false,
    dataChangedSinceOpen: false
};

function resetSqlSessionCache() {
    sqlSessionState.sessionsByDb = {};
    sqlSessionState.lastResponse = null;
    sqlSessionState.selectedStmtIdx = 0;
    sqlSessionState.sortCol = null;
    sqlSessionState.sortDir = null;
    sqlSessionState.filterText = "";
    sqlSessionState.dataChangedSinceOpen = false;
    if (els.sqlSessionPanel && !els.sqlSessionPanel.classList.contains("hidden")) {
        closeWorkspacePanel(els.sqlSessionPanel);
    }
}

function setSqlSessionStatus(type, text) {
    if (!els.sqlSessionStatus) return;
    if (!text) {
        els.sqlSessionStatus.className = "inline-status hidden";
        els.sqlSessionStatus.textContent = "";
        return;
    }
    els.sqlSessionStatus.className = `inline-status ${type}`;
    els.sqlSessionStatus.textContent = text;
}

function updateSqlSessionHeaderUi(sessionInfo = null) {
    const dbId = sqlSessionState.datasourceId;
    const dsSummary = (state.cellInfo?.datasources || []).find(d => d.id === dbId) || null;
    const info = sessionInfo || (dbId ? sqlSessionState.sessionsByDb[dbId] : null);
    if (els.sqlSessionTitle) {
        els.sqlSessionTitle.textContent = dbId ? `SQL Session — ${dbId}` : "SQL Session";
    }
    if (els.sqlSessionMeta) {
        const product = info?.databaseProduct || dsSummary?.databaseProduct || "JDBC";
        const sid = info?.sessionId ? ` · ${info.sessionId}` : "";
        els.sqlSessionMeta.textContent = `${product}${sid}`;
    }
    const readOnly = Boolean(info?.readOnly ?? dsSummary?.readOnly);
    if (els.sqlSessionRoBadge) {
        els.sqlSessionRoBadge.classList.toggle("hidden", !readOnly);
    }
    const inTx = Boolean(info?.inTransaction);
    if (els.sqlSessionTxBadge) {
        els.sqlSessionTxBadge.classList.toggle("hidden", !inTx);
    }
    if (els.sqlSessionCommitBtn) {
        els.sqlSessionCommitBtn.classList.toggle("hidden", !inTx);
    }
    if (els.sqlSessionRollbackBtn) {
        els.sqlSessionRollbackBtn.classList.toggle("hidden", !inTx);
    }
}

function quoteSqlIdentifier(name) {
    return /^[A-Za-z_][A-Za-z0-9_]*$/.test(name) ? name : `"${String(name).replace(/"/g, '""')}"`;
}

function renderSqlSessionTablesStrip(dbId) {
    if (!els.sqlSessionTablesStrip) return;
    els.sqlSessionTablesStrip.innerHTML = "";
    const ds = (state.cellInfo?.datasources || []).find(d => d.id === dbId);
    const tables = ds?.tables || [];
    const label = document.createElement("span");
    label.className = "sql-session-tables-label";
    label.textContent = tables.length > 0 ? "Tables:" : "No tables";
    els.sqlSessionTablesStrip.appendChild(label);

    for (const tbl of tables) {
        const chip = document.createElement("button");
        chip.type = "button";
        chip.className = "sql-session-table-chip";
        chip.textContent = tbl;
        chip.title = `Insert SELECT * FROM "${tbl}" LIMIT 50;`;
        chip.addEventListener("click", () => {
            if (!els.sqlSessionEditor) return;
            const quoted = quoteSqlIdentifier(tbl);
            const sample = `SELECT * FROM ${quoted} LIMIT 50;`;
            const cur = els.sqlSessionEditor.value.trim();
            if (!cur || /^SELECT \* FROM .+ LIMIT 50;$/i.test(cur)) {
                els.sqlSessionEditor.value = sample;
            } else {
                const start = els.sqlSessionEditor.selectionStart;
                const end = els.sqlSessionEditor.selectionEnd;
                const val = els.sqlSessionEditor.value;
                els.sqlSessionEditor.value = val.slice(0, start) + quoted + val.slice(end);
            }
            els.sqlSessionEditor.focus();
        });
        els.sqlSessionTablesStrip.appendChild(chip);
    }
}

function renderSqlSessionHistorySelect(dbId) {
    if (!els.sqlSessionHistorySelect) return;
    const items = sqlSessionState.historyByDb[dbId] || [];
    els.sqlSessionHistorySelect.innerHTML = "";
    const first = document.createElement("option");
    first.value = "";
    first.textContent = `History (${items.length})`;
    els.sqlSessionHistorySelect.appendChild(first);
    items.forEach((sql, idx) => {
        const opt = document.createElement("option");
        opt.value = String(idx);
        const flat = sql.replace(/\s+/g, " ").trim();
        opt.textContent = flat.length > 56 ? `${flat.slice(0, 53)}…` : flat;
        els.sqlSessionHistorySelect.appendChild(opt);
    });
}

function syncSqlSessionUiFromCellInfo() {
    const dbList = state.cellInfo?.datasources || [];
    if (els.sqlSessionDbSelect) {
        els.sqlSessionDbSelect.innerHTML = "";
        for (const ds of dbList) {
            const opt = document.createElement("option");
            opt.value = ds.id;
            opt.textContent = `${ds.id} (${ds.databaseProduct})${ds.readOnly ? " [RO]" : ""}`;
            els.sqlSessionDbSelect.appendChild(opt);
        }
        if (sqlSessionState.datasourceId && dbList.some(d => d.id === sqlSessionState.datasourceId)) {
            els.sqlSessionDbSelect.value = sqlSessionState.datasourceId;
        }
    }
    if (sqlSessionState.datasourceId) {
        renderSqlSessionTablesStrip(sqlSessionState.datasourceId);
        updateSqlSessionHeaderUi();
    }
}

async function ensureSqlSessionForDb(datasourceId, { forceNew = false } = {}) {
    if (!datasourceId) return null;
    const existing = sqlSessionState.sessionsByDb[datasourceId];
    if (existing && !forceNew) {
        updateSqlSessionHeaderUi(existing);
        return existing;
    }
    if (existing) {
        void apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/sql-sessions/${encodeURIComponent(existing.sessionId)}`, {
            method: "DELETE",
            skipDisconnectModal: true
        });
        delete sqlSessionState.sessionsByDb[datasourceId];
    }
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/sql-sessions`, {
        method: "POST",
        body: JSON.stringify({}),
        actionLabel: `Open SQL session for ${datasourceId}`,
        retryFn: () => ensureSqlSessionForDb(datasourceId, { forceNew }),
        isMutation: true
    });
    if (!res.ok) {
        setSqlSessionStatus("error", formatApiErrorMessage(res.data, res.status));
        return null;
    }
    sqlSessionState.sessionsByDb[datasourceId] = res.data;
    updateSqlSessionHeaderUi(res.data);
    return res.data;
}

function formatSqlResultCellValue(val) {
    if (val === null || val === undefined) return "";
    if (typeof val === "object") return JSON.stringify(val);
    return String(val);
}

function compareSqlResultValues(a, b, colType) {
    const aNull = a === null || a === undefined;
    const bNull = b === null || b === undefined;
    if (aNull && bNull) return 0;
    if (aNull) return 1;
    if (bNull) return -1;
    if (colType === "INTEGER" || colType === "DECIMAL" || (typeof a === "number" && typeof b === "number")) {
        const na = Number(a);
        const nb = Number(b);
        if (!Number.isNaN(na) && !Number.isNaN(nb)) {
            return na - nb;
        }
    }
    if (colType === "UUID") {
        return String(a).toLowerCase().localeCompare(String(b).toLowerCase());
    }
    return String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: "base" });
}

function getActiveSqlStatementResult() {
    const resp = sqlSessionState.lastResponse;
    if (!resp || !Array.isArray(resp.results) || resp.results.length === 0) return null;
    const idx = Math.max(0, Math.min(sqlSessionState.selectedStmtIdx, resp.results.length - 1));
    return resp.results[idx];
}

function renderActiveSqlStatementResult() {
    const stmt = getActiveSqlStatementResult();
    if (!stmt) {
        if (els.sqlSessionStmtTabs) els.sqlSessionStmtTabs.classList.add("hidden");
        if (els.sqlSessionResultBar) els.sqlSessionResultBar.classList.add("hidden");
        if (els.sqlSessionGridContainer) els.sqlSessionGridContainer.classList.add("hidden");
        if (els.sqlSessionMessageBox) els.sqlSessionMessageBox.classList.add("hidden");
        return;
    }

    const allResults = sqlSessionState.lastResponse?.results || [];
    if (els.sqlSessionStmtTabs) {
        if (allResults.length > 1) {
            els.sqlSessionStmtTabs.classList.remove("hidden");
            els.sqlSessionStmtTabs.innerHTML = "";
            allResults.forEach((r, idx) => {
                const tab = document.createElement("button");
                tab.type = "button";
                tab.className = `sql-stmt-tab${idx === sqlSessionState.selectedStmtIdx ? " active" : ""}`;
                const tag = r.kind === "RESULT_SET" ? `${r.rowCount ?? 0} rows` : `${r.updateCount ?? 0} affected`;
                tab.textContent = `#${idx + 1} (${tag})`;
                tab.title = r.sql || "";
                tab.addEventListener("click", () => {
                    sqlSessionState.selectedStmtIdx = idx;
                    sqlSessionState.sortCol = null;
                    sqlSessionState.sortDir = null;
                    renderActiveSqlStatementResult();
                });
                els.sqlSessionStmtTabs.appendChild(tab);
            });
        } else {
            els.sqlSessionStmtTabs.classList.add("hidden");
            els.sqlSessionStmtTabs.innerHTML = "";
        }
    }

    if (stmt.kind !== "RESULT_SET") {
        if (els.sqlSessionResultBar) els.sqlSessionResultBar.classList.add("hidden");
        if (els.sqlSessionGridContainer) els.sqlSessionGridContainer.classList.add("hidden");
        if (els.sqlSessionMessageBox) {
            els.sqlSessionMessageBox.classList.remove("hidden");
            els.sqlSessionMessageBox.textContent = `${stmt.message || "Statement completed"} (${stmt.durationMs ?? 0} ms)`;
        }
        return;
    }

    if (els.sqlSessionMessageBox) els.sqlSessionMessageBox.classList.add("hidden");
    if (els.sqlSessionResultBar) els.sqlSessionResultBar.classList.remove("hidden");
    if (els.sqlSessionGridContainer) els.sqlSessionGridContainer.classList.remove("hidden");

    const cols = stmt.columns || [];
    const colTypes = stmt.columnTypes || [];
    const rawRows = stmt.rows || [];
    const needle = sqlSessionState.filterText.trim().toLowerCase();

    const visibleRows = needle
        ? rawRows.filter(r => cols.some(c => formatSqlResultCellValue(r[c]).toLowerCase().includes(needle)))
        : [...rawRows];

    if (sqlSessionState.sortCol && sqlSessionState.sortDir) {
        const sortCol = sqlSessionState.sortCol;
        const colIdx = cols.indexOf(sortCol);
        const colType = colIdx >= 0 ? colTypes[colIdx] : "STRING";
        const dirSign = sqlSessionState.sortDir === "desc" ? -1 : 1;
        visibleRows.sort((a, b) => compareSqlResultValues(a[sortCol], b[sortCol], colType) * dirSign);
    }

    if (els.sqlSessionResultStats) {
        const countLabel = needle
            ? `${visibleRows.length} of ${rawRows.length} row(s)`
            : `${rawRows.length} row(s)`;
        const truncLabel = stmt.truncated ? " (truncated)" : "";
        const sortLabel = sqlSessionState.sortCol
            ? ` · Sort: ${sqlSessionState.sortCol} ${sqlSessionState.sortDir === "desc" ? "▼" : "▲"}`
            : "";
        els.sqlSessionResultStats.textContent = `${countLabel}${truncLabel} · ${stmt.durationMs ?? 0} ms${sortLabel}`;
    }

    if (els.sqlSessionResultHead) {
        els.sqlSessionResultHead.innerHTML = "";
        const tr = document.createElement("tr");
        const numTh = document.createElement("th");
        numTh.className = "row-num-col";
        numTh.textContent = "#";
        tr.appendChild(numTh);

        cols.forEach((col, i) => {
            const th = document.createElement("th");
            th.className = "sql-res-sortable";
            const sortGlyph = sqlSessionState.sortCol === col
                ? (sqlSessionState.sortDir === "desc" ? " ▼" : " ▲")
                : "";
            const cType = colTypes[i] || "";
            th.innerHTML = `<span>${escapeHtml(col)}${escapeHtml(sortGlyph)}</span>${cType ? ` <span class="col-type">${escapeHtml(cType)}</span>` : ""}`;
            th.addEventListener("click", () => {
                if (sqlSessionState.sortCol !== col) {
                    sqlSessionState.sortCol = col;
                    sqlSessionState.sortDir = "asc";
                } else if (sqlSessionState.sortDir === "asc") {
                    sqlSessionState.sortDir = "desc";
                } else {
                    sqlSessionState.sortCol = null;
                    sqlSessionState.sortDir = null;
                }
                renderActiveSqlStatementResult();
            });
            tr.appendChild(th);
        });
        els.sqlSessionResultHead.appendChild(tr);
    }

    if (els.sqlSessionResultBody) {
        els.sqlSessionResultBody.innerHTML = "";
        if (visibleRows.length === 0) {
            const emptyTr = document.createElement("tr");
            const td = document.createElement("td");
            td.colSpan = cols.length + 1;
            td.className = "sql-cell-null";
            td.textContent = rawRows.length === 0 ? "Query returned 0 rows." : "No rows match filter.";
            emptyTr.appendChild(td);
            els.sqlSessionResultBody.appendChild(emptyTr);
            return;
        }
        visibleRows.forEach((row, rIdx) => {
            const tr = document.createElement("tr");
            const numTd = document.createElement("td");
            numTd.className = "row-num-cell";
            numTd.textContent = String(rIdx + 1);
            tr.appendChild(numTd);
            for (const col of cols) {
                const td = document.createElement("td");
                const val = row[col];
                if (val === null || val === undefined) {
                    td.className = "sql-cell-null";
                    td.textContent = "NULL";
                } else {
                    td.textContent = formatSqlResultCellValue(val);
                }
                tr.appendChild(td);
            }
            els.sqlSessionResultBody.appendChild(tr);
        });
    }
}

async function openSqlSessionPanel(datasourceId = null) {
    const dbList = state.cellInfo?.datasources || [];
    if (dbList.length === 0) {
        showBanner("error", "Connect a SQL database first before opening a SQL session.");
        return false;
    }
    const preferred = datasourceId
        || (state.activeView?.kind === "sql" ? state.activeView.id : null)
        || sqlSessionState.datasourceId
        || dbList[0].id;
    const matched = dbList.find(d => d.id.toLowerCase() === String(preferred).toLowerCase()) || dbList[0];

    sqlSessionState.datasourceId = matched.id;
    sqlSessionState.dataChangedSinceOpen = false;
    syncSqlSessionUiFromCellInfo();
    renderSqlSessionHistorySelect(matched.id);

    if (els.sqlSessionEditor && !els.sqlSessionEditor.value.trim()) {
        const firstTable = (matched.tables || [])[0];
        if (firstTable) {
            els.sqlSessionEditor.value = `SELECT * FROM ${quoteSqlIdentifier(firstTable)} LIMIT 50;`;
        }
    }

    setSqlSessionStatus("", "");
    openWorkspacePanel(els.sqlSessionPanel);
    const session = await ensureSqlSessionForDb(matched.id);
    syncLocationBar({ force: true, recordHistory: false });
    renderActiveSqlStatementResult();
    if (els.sqlSessionEditor) {
        els.sqlSessionEditor.focus();
    }
    return Boolean(session);
}

async function closeSqlSessionPanel() {
    closeWorkspacePanel(els.sqlSessionPanel);
    if (sqlSessionState.dataChangedSinceOpen && state.activeView) {
        sqlSessionState.dataChangedSinceOpen = false;
        await reloadActiveViewRows({ preserveSchema: false, preserveScroll: true });
    } else {
        syncLocationBar({ force: true, recordHistory: false });
    }
}

async function executeSqlSessionQuery({ selectionOnly = false } = {}) {
    if (sqlSessionState.executing) return;
    const dbId = sqlSessionState.datasourceId;
    if (!dbId) return;
    let sql = els.sqlSessionEditor?.value || "";
    if (selectionOnly && els.sqlSessionEditor) {
        const s = els.sqlSessionEditor.selectionStart;
        const e = els.sqlSessionEditor.selectionEnd;
        if (e > s) {
            sql = sql.slice(s, e);
        }
    }
    sql = sql.trim();
    if (!sql) {
        setSqlSessionStatus("error", "Enter a SQL query or statement to execute.");
        return;
    }

    sqlSessionState.executing = true;
    if (els.sqlSessionRunBtn) els.sqlSessionRunBtn.disabled = true;
    if (els.sqlSessionRunSelBtn) els.sqlSessionRunSelBtn.disabled = true;
    setSqlSessionStatus("info", "Executing SQL…");

    try {
        let session = await ensureSqlSessionForDb(dbId);
        if (!session) return;
        const maxRows = parseInt(els.sqlSessionMaxRows?.value || "1000", 10) || 1000;

        const runExec = (sessId) => apiJson(
            `/api/v1/datasources/${encodeURIComponent(dbId)}/sql-sessions/${encodeURIComponent(sessId)}/execute`,
            {
                method: "POST",
                body: JSON.stringify({ sql, maxRows }),
                actionLabel: `Execute SQL on ${dbId}`,
                retryFn: () => executeSqlSessionQuery({ selectionOnly }),
                isMutation: false
            }
        );

        let res = await runExec(session.sessionId);
        if (!res.ok && res.status === 400 && String(res.data?.error || "").includes("SQL session")) {
            session = await ensureSqlSessionForDb(dbId, { forceNew: true });
            if (session) {
                res = await runExec(session.sessionId);
            }
        }

        if (!res.ok) {
            setSqlSessionStatus("error", formatApiErrorMessage(res.data, res.status));
            return;
        }

        const data = res.data;
        if (sqlSessionState.sessionsByDb[dbId]) {
            sqlSessionState.sessionsByDb[dbId] = {
                ...sqlSessionState.sessionsByDb[dbId],
                inTransaction: Boolean(data.inTransaction)
            };
        }
        updateSqlSessionHeaderUi();

        const history = sqlSessionState.historyByDb[dbId] || [];
        sqlSessionState.historyByDb[dbId] = [sql, ...history.filter(h => h !== sql)].slice(0, 25);
        renderSqlSessionHistorySelect(dbId);

        sqlSessionState.lastResponse = data;
        sqlSessionState.sortCol = null;
        sqlSessionState.sortDir = null;
        const results = data.results || [];
        let defaultIdx = results.length - 1;
        for (let i = results.length - 1; i >= 0; i--) {
            if (results[i].kind === "RESULT_SET") {
                defaultIdx = i;
                break;
            }
        }
        sqlSessionState.selectedStmtIdx = Math.max(0, defaultIdx);

        if (data.dataChanged || data.schemaChanged) {
            sqlSessionState.dataChangedSinceOpen = true;
        }

        const activeStmt = results[sqlSessionState.selectedStmtIdx];
        const summary = results.length === 1 && activeStmt
            ? `${activeStmt.message} (${data.totalDurationMs ?? 0} ms)`
            : `Executed ${data.executedCount ?? results.length} statement(s) in ${data.totalDurationMs ?? 0} ms`;
        setSqlSessionStatus("ok", summary);
        renderActiveSqlStatementResult();

        if (data.schemaChanged) {
            await loadCellInfo({ autoOpenDefault: false });
        }
    } finally {
        sqlSessionState.executing = false;
        if (els.sqlSessionRunBtn) els.sqlSessionRunBtn.disabled = false;
        if (els.sqlSessionRunSelBtn) els.sqlSessionRunSelBtn.disabled = false;
    }
}

async function finishSqlSessionTx(action) {
    const dbId = sqlSessionState.datasourceId;
    if (!dbId) return;
    const session = sqlSessionState.sessionsByDb[dbId];
    if (!session) return;
    if (action === "rollback" && !confirmDestructiveAction(
        `Roll back uncommitted SQL transaction on '${dbId}'? All uncommitted changes in this session will be lost.`
    )) {
        return;
    }
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(dbId)}/sql-sessions/${encodeURIComponent(session.sessionId)}/${action}`,
        {
            method: "POST",
            body: JSON.stringify({}),
            actionLabel: `${action} SQL transaction on ${dbId}`,
            isMutation: true
        }
    );
    if (!res.ok) {
        setSqlSessionStatus("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    sqlSessionState.sessionsByDb[dbId] = res.data;
    updateSqlSessionHeaderUi(res.data);
    if (action === "commit") {
        sqlSessionState.dataChangedSinceOpen = true;
    }
    setSqlSessionStatus("ok", action === "commit" ? "Transaction committed." : "Transaction rolled back.");
}

if (els.sqlSessionCloseBtn) {
    els.sqlSessionCloseBtn.addEventListener("click", () => void closeSqlSessionPanel());
}
if (els.sqlSessionRunBtn) {
    els.sqlSessionRunBtn.addEventListener("click", () => void executeSqlSessionQuery({ selectionOnly: false }));
}
if (els.sqlSessionRunSelBtn) {
    els.sqlSessionRunSelBtn.addEventListener("click", () => void executeSqlSessionQuery({ selectionOnly: true }));
}
if (els.sqlSessionClearBtn) {
    els.sqlSessionClearBtn.addEventListener("click", () => {
        if (els.sqlSessionEditor) {
            els.sqlSessionEditor.value = "";
            els.sqlSessionEditor.focus();
        }
    });
}
if (els.sqlSessionReconnectBtn) {
    els.sqlSessionReconnectBtn.addEventListener("click", async () => {
        const dbId = sqlSessionState.datasourceId;
        if (!dbId) return;
        const existing = sqlSessionState.sessionsByDb[dbId];
        if (existing?.inTransaction && !confirmDestructiveAction(
            `Start a new SQL session for '${dbId}' and discard the uncommitted transaction?`
        )) {
            return;
        }
        const s = await ensureSqlSessionForDb(dbId, { forceNew: true });
        if (s) {
            setSqlSessionStatus("ok", `Started new SQL session ${s.sessionId}.`);
        }
    });
}
if (els.sqlSessionCommitBtn) {
    els.sqlSessionCommitBtn.addEventListener("click", () => void finishSqlSessionTx("commit"));
}
if (els.sqlSessionRollbackBtn) {
    els.sqlSessionRollbackBtn.addEventListener("click", () => void finishSqlSessionTx("rollback"));
}
if (els.sqlSessionDbSelect) {
    els.sqlSessionDbSelect.addEventListener("change", async () => {
        const nextDb = els.sqlSessionDbSelect.value;
        if (!nextDb) return;
        sqlSessionState.datasourceId = nextDb;
        sqlSessionState.lastResponse = null;
        sqlSessionState.sortCol = null;
        sqlSessionState.sortDir = null;
        renderSqlSessionTablesStrip(nextDb);
        renderSqlSessionHistorySelect(nextDb);
        setSqlSessionStatus("", "");
        await ensureSqlSessionForDb(nextDb);
        syncLocationBar({ force: true, recordHistory: false });
        renderActiveSqlStatementResult();
    });
}
if (els.sqlSessionHistorySelect) {
    els.sqlSessionHistorySelect.addEventListener("change", () => {
        const idx = parseInt(els.sqlSessionHistorySelect.value, 10);
        const dbId = sqlSessionState.datasourceId;
        const items = dbId ? (sqlSessionState.historyByDb[dbId] || []) : [];
        if (!Number.isNaN(idx) && items[idx] && els.sqlSessionEditor) {
            els.sqlSessionEditor.value = items[idx];
            els.sqlSessionEditor.focus();
        }
        els.sqlSessionHistorySelect.value = "";
    });
}
if (els.sqlSessionResultFilter) {
    els.sqlSessionResultFilter.addEventListener("input", () => {
        sqlSessionState.filterText = els.sqlSessionResultFilter.value || "";
        renderActiveSqlStatementResult();
    });
}
if (els.sqlSessionCopyCsvBtn) {
    els.sqlSessionCopyCsvBtn.addEventListener("click", async () => {
        const stmt = getActiveSqlStatementResult();
        if (!stmt || stmt.kind !== "RESULT_SET") return;
        const cols = stmt.columns || [];
        const rows = stmt.rows || [];
        const escCsv = (v) => {
            const s = formatSqlResultCellValue(v);
            return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
        };
        const csvLines = [
            cols.map(escCsv).join(","),
            ...rows.map(r => cols.map(c => escCsv(r[c])).join(","))
        ];
        await copyText(csvLines.join("\n"));
        setSqlSessionStatus("ok", `Copied ${rows.length} row(s) as CSV.`);
    });
}
if (els.sqlSessionEditor) {
    els.sqlSessionEditor.addEventListener("keydown", (e) => {
        if ((e.metaKey || e.ctrlKey) && e.key === "Enter") {
            e.preventDefault();
            const hasSelection = els.sqlSessionEditor.selectionEnd > els.sqlSessionEditor.selectionStart;
            void executeSqlSessionQuery({ selectionOnly: hasSelection });
        }
    });
}

window.addEventListener("beforeunload", () => {
    state.unloading = true;
    stopAuthKeepaliveLoop();
    stopHeartbeatLoop();
    closeLiveStream();
    notifyFrontendClosed();
});
window.addEventListener("pagehide", () => {
    state.unloading = true;
    stopAuthKeepaliveLoop();
    stopHeartbeatLoop();
    closeLiveStream();
    notifyFrontendClosed();
});
window.addEventListener("pageshow", (event) => {
    if (event.persisted) {
        state.unloading = false;
        frontendClientId = createFrontendClientId();
        frontendCloseBeaconSent = false;
        void notifyFrontendOpened();
        if (state.cellInfo) {
            connectLiveStream();
            startHeartbeatLoop();
        }
    }
});

// ==================== Browser-Style ds:// Location Bar & History ====================

function decodeUriSegmentSafe(seg) {
    try {
        return decodeURIComponent(seg);
    } catch {
        return seg;
    }
}

function parseDsUriString(raw) {
    const trimmed = String(raw || "").trim();
    if (!trimmed || !/^ds:\/\//i.test(trimmed)) return null;
    const withoutScheme = trimmed.slice(5);
    const hashIdx = withoutScheme.indexOf("#");
    const beforeHash = hashIdx >= 0 ? withoutScheme.slice(0, hashIdx) : withoutScheme;
    const qIdx = beforeHash.indexOf("?");
    const pathPart = qIdx >= 0 ? beforeHash.slice(0, qIdx) : beforeHash;
    const rawQuery = qIdx >= 0 ? beforeHash.slice(qIdx + 1) : "";

    const rawSegments = pathPart.split("/");
    const cellId = decodeUriSegmentSafe((rawSegments.shift() || "").trim());
    if (!cellId) return null;

    const segments = rawSegments
        .map(s => decodeUriSegmentSafe(s.trim()))
        .filter(s => s.length > 0);

    const queryParams = {};
    if (rawQuery) {
        const sp = new URLSearchParams(rawQuery);
        for (const [k, v] of sp.entries()) {
            queryParams[k] = v;
        }
    }

    const cleanUriNoQuery = segments.length > 0
        ? `ds://${cellId}/${segments.join("/")}`
        : `ds://${cellId}`;

    return {
        cellId,
        segments,
        queryParams,
        cleanUriNoQuery,
        raw: trimmed
    };
}

function getCurrentResourceUri() {
    if (!state.cellInfo) return "";
    const cellId = state.cellInfo.cellId;
    if (els.sqlSessionPanel && !els.sqlSessionPanel.classList.contains("hidden") && sqlSessionState.datasourceId) {
        return `ds://${cellId}/${sqlSessionState.datasourceId}/sql`;
    }
    if (!state.activeView) {
        const activeDsId = state.cellInfo.activeDatasheet?.id || "default";
        return state.cellInfo.activeDatasheet?.uri || `ds://${cellId}/datasheets/${activeDsId}`;
    }

    const { kind, id, table, meta, displayUri } = state.activeView;
    if (displayUri) return displayUri;

    if (kind === "sql") {
        const exposed = findExposedForDatasource(id, table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `ds://${cellId}/${id}/${table}`;
    }
    if (kind === "derived") {
        const exposed = findExposedForDatasource("views", id).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${id}` : `ds://${cellId}/views/${id}`;
    }
    if (kind === "rest") {
        const exposed = findExposedForDatasource(`rest:${id}`, meta?.name).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${meta.name}` : `ds://${cellId}/rest:${id}/${meta?.name || table}`;
    }
    if (kind === "rest-ops") {
        return `ds://${cellId}/rest:${id}/Operations`;
    }
    if (kind === "endpoints") {
        const exposed = findExposedForDatasource("cell:system", "Endpoints").find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/Endpoints` : `ds://${cellId}/cell:system/Endpoints`;
    }
    if (kind === "system") {
        const exposed = findExposedForDatasource("cell:system", table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `ds://${cellId}/cell:system/${table}`;
    }
    if (kind === "git") {
        const exposed = findExposedForDatasource(`git:${id}`, table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `ds://${cellId}/git:${id}/${table}`;
    }
    if (kind === "ds") {
        if (meta?.resourceUri) {
            const baseUri = String(meta.resourceUri).split(/[?#]/)[0].replace(/\/+$/, "");
            const parsed = parseDsUriString(baseUri);
            if (parsed && table) {
                const lastSeg = parsed.segments[parsed.segments.length - 1] || "";
                const isResRoot = parsed.segments.length === 2 && parsed.segments[0].toLowerCase() === "resources";
                const isDsRoot = parsed.segments.length === 1;
                if ((isResRoot || isDsRoot) && lastSeg.toLowerCase() !== String(table).toLowerCase()) {
                    return `${baseUri}/${table}`;
                }
            }
            return baseUri;
        }
        return `ds://${cellId}/ds:${id}/${table}`;
    }
    if (kind === "prog") {
        const exposed = findExposedForDatasource(`prog:${id}`, table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `ds://${cellId}/prog:${id}/${table}`;
    }
    if (kind === "file") {
        const exposed = findExposedForDatasource(`file:${id}`, table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `ds://${cellId}/file:${id}/${table}`;
    }
    if (kind === "form") {
        return `ds://${cellId}/forms/${id}`;
    }
    if (kind === "form-ds") {
        return `ds://${cellId}/${id}/${table}`;
    }
    if (kind === "exposed") {
        return meta?.resourceUri || `ds://${cellId}/resources/${id}`;
    }
    return `ds://${cellId}/datasheets/${state.cellInfo.activeDatasheet?.id || "default"}`;
}

function setLocationInvalid(invalid) {
    if (els.dsLocationForm) {
        els.dsLocationForm.classList.toggle("is-invalid", Boolean(invalid));
    }
}

function updateHistoryNavButtons() {
    if (els.locBackBtn) {
        els.locBackBtn.disabled = state.navHistoryIndex <= 0;
    }
    if (els.locForwardBtn) {
        els.locForwardBtn.disabled = state.navHistoryIndex < 0 || state.navHistoryIndex >= state.navHistory.length - 1;
    }
}

function syncLocationBar(options = {}) {
    const { force = false, recordHistory = true } = options;
    if (!els.dsLocationInput) return;

    const uri = getCurrentResourceUri();
    const isFocused = document.activeElement === els.dsLocationInput;
    if (uri) {
        if (force || !isFocused) {
            els.dsLocationInput.value = uri;
            setLocationInvalid(false);
        }
        els.dsLocationInput.title = uri;

        const activeDsId = state.cellInfo?.activeDatasheet?.id || "default";
        if (recordHistory && !state.isApplyingHistoryNav) {
            const currentEntry = state.navHistoryIndex >= 0 ? state.navHistory[state.navHistoryIndex] : null;
            if (!currentEntry || currentEntry.uri !== uri || currentEntry.datasheetId !== activeDsId) {
                const nextHistory = state.navHistory.slice(0, Math.max(0, state.navHistoryIndex + 1));
                nextHistory.push({ uri, datasheetId: activeDsId });
                if (nextHistory.length > 100) {
                    nextHistory.shift();
                }
                state.navHistory = nextHistory;
                state.navHistoryIndex = state.navHistory.length - 1;
            }
        }
    }
    updateHistoryNavButtons();
}

function renderLocationDatalist(info) {
    if (!els.dsLocationDatalist || !info || !info.cellId) return;
    const cellId = info.cellId;
    const seen = new Set();
    const frag = document.createDocumentFragment();
    const addOption = (uri, label = "") => {
        if (!uri || seen.has(uri)) return;
        seen.add(uri);
        const opt = document.createElement("option");
        opt.value = uri;
        if (label) opt.label = label;
        frag.appendChild(opt);
    };

    for (const d of info.datasheets || []) {
        const uri = d.uri || `ds://${cellId}/datasheets/${d.id}`;
        addOption(uri, `Datasheet: ${d.name || d.id}${d.active ? " (Active)" : ""}`);
    }
    for (const ds of info.datasources || []) {
        addOption(`ds://${cellId}/${ds.id}/sql`, `SQL Session: ${ds.id}`);
        for (const table of ds.tables || []) {
            addOption(`ds://${cellId}/${ds.id}/${table}`, `SQL: ${ds.id} / ${table}`);
        }
    }
    if ((info.derivedDatasources || []).length > 0) {
        addOption(`ds://${cellId}/views`, "Views");
    }
    for (const d of info.derivedDatasources || []) {
        addOption(`ds://${cellId}/views/${d.id}`, `View: ${d.id}`);
    }
    if ((info.forms || []).length > 0) {
        addOption(`ds://${cellId}/forms`, "Forms");
    }
    for (const f of info.forms || []) {
        addOption(`ds://${cellId}/forms/${f.id}`, `Form: ${f.title || f.id}`);
    }
    for (const rs of info.restDatasources || []) {
        for (const res of rs.resources || []) {
            addOption(`ds://${cellId}/rest:${rs.id}/${res.name}`, `REST: rest:${rs.id} / ${res.name}`);
        }
        if ((rs.operations || []).length > 0) {
            addOption(`ds://${cellId}/rest:${rs.id}/Operations`, `REST Ops: rest:${rs.id} / Operations`);
        }
    }
    for (const ds of info.dsDatasources || []) {
        for (const table of ds.tables || []) {
            addOption(`ds://${cellId}/ds:${ds.id}/${table}`, `Linked: ds:${ds.id} / ${table}`);
            if (ds.resourceUri) {
                const base = String(ds.resourceUri).split(/[?#]/)[0].replace(/\/+$/, "");
                const p = parseDsUriString(base);
                const last = p?.segments?.[p.segments.length - 1] || "";
                const targetUri = (p && (p.segments.length === 1 || (p.segments.length === 2 && p.segments[0].toLowerCase() === "resources")) && last.toLowerCase() !== table.toLowerCase())
                    ? `${base}/${table}`
                    : base;
                addOption(targetUri, `Peer ds:// (${ds.id}): ${table}`);
            }
        }
    }
    for (const prog of info.programmaticDatasources || []) {
        for (const table of prog.tables || []) {
            addOption(`ds://${cellId}/prog:${prog.id}/${table}`, `Programmatic: prog:${prog.id} / ${table}`);
        }
    }
    for (const f of info.fileDatasources || []) {
        for (const table of f.tables || []) {
            addOption(`ds://${cellId}/file:${f.id}/${table}`, `${f.format || "File"}: file:${f.id} / ${table}`);
        }
    }
    for (const res of info.exposedResources || []) {
        if (!res.enabled) continue;
        addOption(res.resourceUri, `Shared (${res.resourceName}): ${res.datasourceId}`);
        const tbls = (res.includedTables && res.includedTables.length > 0) ? res.includedTables : (res.tables || []);
        for (const t of tbls) {
            addOption(`${res.resourceUri}/${t}`, `Shared (${res.resourceName}): ${t}`);
        }
    }
    for (const repo of info.gitRepos || []) {
        for (const vTable of ["Commits", "Branches", "Source_Files"]) {
            addOption(`ds://${cellId}/git:${repo}/${vTable}`, `Git: git:${repo} / ${vTable}`);
        }
    }
    addOption(`ds://${cellId}/cell:system/Endpoints`, "Hosted REST Endpoints");
    addOption(`ds://${cellId}/endpoints`, "Hosted REST Endpoints (alias)");
    for (const t of info.systemDatasource?.tables || []) {
        addOption(`ds://${cellId}/cell:system/${t.name}`, `System: ${t.name}`);
    }

    els.dsLocationDatalist.innerHTML = "";
    els.dsLocationDatalist.appendChild(frag);
}

function findRecordedRenameAdvisory(candidateId) {
    const renames = state.cellInfo?.datasourceRenames || [];
    const target = String(candidateId || "").trim().toLowerCase();
    if (!target) return null;
    for (const rec of renames) {
        const oldId = String(rec.oldId || "").toLowerCase();
        if (oldId === target) return rec;
        if (rec.kind === "VIEW" && oldId === `views/${target}`) return rec;
    }
    return null;
}

async function openDatasourceTarget(dsIdArg, tableArg = null, options = {}) {
    const { displayUri = null, queryParams = null } = options;
    const info = state.cellInfo;
    if (!info) return { ok: false, error: "Cell info is not loaded yet." };

    const dsId = String(dsIdArg || "").trim();
    const dsLower = dsId.toLowerCase();
    const table = tableArg ? String(tableArg).trim() : null;

    if (dsLower === "cell:system") {
        const sysTables = info.systemDatasource?.tables || [];
        const targetName = table || "Datasheets";
        const matched = sysTables.find(t => String(t.name).toLowerCase() === targetName.toLowerCase());
        if (!matched) {
            return { ok: false, error: `System table 'cell:system/${targetName}' was not found.` };
        }
        const loaded = await openSystemTable(matched.name, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower === "views") {
        const viewsList = info.derivedDatasources || [];
        if (!table) {
            if (viewsList.length === 0) {
                return { ok: false, error: "No views are defined in this Datasheet yet." };
            }
            const loaded = await openDerivedTable(viewsList[0], { displayUri, queryParams });
            return { ok: Boolean(loaded) };
        }
        const derived = viewsList.find(d => String(d.id).toLowerCase() === table.toLowerCase());
        if (!derived) {
            const ren = findRecordedRenameAdvisory(`views/${table}`);
            if (ren) {
                return { ok: false, error: ren.advice || `View '${table}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `View '${table}' was not found in this Datasheet.` };
        }
        const loaded = await openDerivedTable(derived, { displayUri, queryParams });
        return { ok: Boolean(loaded) };
    }

    if (dsLower === "forms") {
        const catalogTables = ["Forms", "Form_Columns", "Form_Rows", "Form_Cells"];
        if (table && catalogTables.some(t => t.toLowerCase() === table.toLowerCase())) {
            const matched = catalogTables.find(t => t.toLowerCase() === table.toLowerCase());
            const loaded = await openFormDatasourceTable("forms", matched, { displayUri });
            return { ok: Boolean(loaded) };
        }
        const formsList = info.forms || [];
        const viewParams = (queryParams && typeof queryParams === "object" && Object.keys(queryParams).length > 0)
            ? { ...queryParams }
            : null;
        if (!table) {
            if (formsList.length === 0) {
                return { ok: false, error: "No forms are defined in this Datasheet yet." };
            }
            const loaded = await openFormView(formsList[0], { displayUri, viewParams });
            return { ok: Boolean(loaded) };
        }
        const matchedForm = formsList.find(f => String(f.id).toLowerCase() === table.toLowerCase());
        if (!matchedForm) {
            return { ok: false, error: `Form '${table}' was not found in this Datasheet.` };
        }
        const loaded = await openFormView(matchedForm, { displayUri, viewParams });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("form:")) {
        const formArg = dsId.slice("form:".length);
        const matchedForm = (info.forms || []).find(f => String(f.id).toLowerCase() === formArg.toLowerCase());
        if (!matchedForm) {
            return { ok: false, error: `Form '${formArg}' was not found in this Datasheet.` };
        }
        const tables = ["Form", "Columns", "Rows", "Cells"];
        const matchedTable = table
            ? tables.find(t => t.toLowerCase() === table.toLowerCase())
            : "Cells";
        if (!matchedTable) {
            return { ok: false, error: `Table '${table}' not found in form:${matchedForm.id}.` };
        }
        const loaded = await openFormDatasourceTable(`form:${matchedForm.id}`, matchedTable, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("rest:")) {
        const restId = dsId.slice("rest:".length);
        const rs = (info.restDatasources || []).find(r => String(r.id).toLowerCase() === restId.toLowerCase());
        if (!rs) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `REST datasource '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `REST datasource 'rest:${restId}' was not found in this Datasheet.` };
        }
        if (table && table.toLowerCase() === "operations" && (rs.operations || []).length > 0) {
            const loaded = openRestOperationsGrid(rs, { displayUri });
            return { ok: Boolean(loaded) };
        }
        const resources = rs.resources || [];
        let res = null;
        if (!table) {
            res = resources[0] || null;
            if (!res && (rs.operations || []).length > 0) {
                const loaded = openRestOperationsGrid(rs, { displayUri });
                return { ok: Boolean(loaded) };
            }
        } else {
            const tLower = table.toLowerCase();
            res = resources.find(r => String(r.name || "").toLowerCase() === tLower)
                || resources.find(r => String(r.path || "").replace(/^\/+/, "").toLowerCase() === tLower);
        }
        if (!res) {
            return { ok: false, error: table ? `REST resource '${table}' was not found on rest:${rs.id}.` : `REST datasource rest:${rs.id} has no resources.` };
        }
        if (queryParams && typeof queryParams === "object") {
            for (const [k, v] of Object.entries(queryParams)) {
                state.restParamValues[k] = v;
            }
        }
        const loaded = await openRestResource(rs.id, res, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("git:")) {
        const repoArg = dsId.slice("git:".length);
        const repo = (info.gitRepos || []).find(r => String(r).toLowerCase() === repoArg.toLowerCase());
        if (!repo) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `Git repository '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `Git repository 'git:${repoArg}' was not found.` };
        }
        const virtualTables = ["Commits", "Branches", "Source_Files"];
        const targetTable = table || "Commits";
        const matched = virtualTables.find(t => t.toLowerCase() === targetTable.toLowerCase());
        if (!matched) {
            return { ok: false, error: `Git virtual table '${targetTable}' was not found (expected Commits, Branches, or Source_Files).` };
        }
        const loaded = await openGitTable(repo, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("ds:")) {
        const linkArg = dsId.slice("ds:".length);
        const linked = (info.dsDatasources || []).find(
            d => String(d.id).toLowerCase() === linkArg.toLowerCase()
                || String(d.datasourceId || "").toLowerCase() === dsLower
        );
        if (!linked) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `Linked external datasource '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `Linked external datasource 'ds:${linkArg}' was not found in this Datasheet.` };
        }
        const tables = linked.tables || [];
        const matched = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!matched) {
            return { ok: false, error: table ? `Table '${table}' was not found in ds:${linked.id}.` : `Linked datasource ds:${linked.id} has no tables.` };
        }
        const loaded = await openDsTable(linked, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("prog:")) {
        const progArg = dsId.slice("prog:".length);
        const prog = (info.programmaticDatasources || []).find(
            p => String(p.id).toLowerCase() === progArg.toLowerCase()
                || String(p.datasourceId || "").toLowerCase() === dsLower
        );
        if (!prog) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `Programmatic datasource '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `Programmatic datasource 'prog:${progArg}' was not found in this Datasheet.` };
        }
        let tables = Array.isArray(prog.tables) ? prog.tables : null;
        if (!tables || (table && !tables.some(t => String(t).toLowerCase() === table.toLowerCase()))) {
            const tRes = await apiJson(`/api/v1/programmatic/${encodeURIComponent(prog.id)}/tables`, {
                actionLabel: `List tables for prog:${prog.id}`,
                isMutation: false
            });
            if (tRes.ok && Array.isArray(tRes.data?.tables)) {
                tables = tRes.data.tables;
                prog.tables = tables;
            }
        }
        tables = tables || [];
        const matched = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!matched) {
            return { ok: false, error: table ? `Table '${table}' was not found in prog:${prog.id}.` : `Programmatic datasource prog:${prog.id} has no tables.` };
        }
        const loaded = await openProgTable(prog, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("file:")) {
        const fileArg = dsId.slice("file:".length);
        const f = (info.fileDatasources || []).find(x => String(x.id).toLowerCase() === fileArg.toLowerCase());
        if (!f) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `File datasource '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `File datasource 'file:${fileArg}' was not found in this Datasheet.` };
        }
        let tables = Array.isArray(f.tables) ? f.tables : null;
        if (!tables || (table && !tables.some(t => String(t).toLowerCase() === table.toLowerCase()))) {
            const tRes = await apiJson(`/api/v1/files/${encodeURIComponent(f.id)}/tables`, {
                actionLabel: `List tables for file:${f.id}`,
                isMutation: false
            });
            if (tRes.ok && Array.isArray(tRes.data?.tables)) {
                tables = tRes.data.tables;
                f.tables = tables;
            }
        }
        tables = tables || [];
        const matched = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!matched) {
            return { ok: false, error: table ? `Table '${table}' was not found in file:${f.id}.` : `File datasource file:${f.id} has no tables.` };
        }
        const loaded = await openFileTable(f, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    const sqlDs = (info.datasources || []).find(d => String(d.id).toLowerCase() === dsLower);
    if (sqlDs) {
        let tables = Array.isArray(sqlDs.tables) ? sqlDs.tables : null;
        if (!tables || (table && !tables.some(t => String(t).toLowerCase() === table.toLowerCase()))) {
            const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(sqlDs.id)}/tables`, {
                actionLabel: `List tables for ${sqlDs.id}`,
                isMutation: false
            });
            if (tRes.ok && Array.isArray(tRes.data?.tables)) {
                tables = tRes.data.tables;
                sqlDs.tables = tables;
            }
        }
        tables = tables || [];
        const matched = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!matched && table && table.toLowerCase() === "sql") {
            const opened = await openSqlSessionPanel(sqlDs.id);
            return { ok: Boolean(opened) };
        }
        if (!matched) {
            return { ok: false, error: table ? `Table '${table}' was not found in SQL datasource '${sqlDs.id}'.` : `SQL datasource '${sqlDs.id}' has no tables.` };
        }
        const loaded = await openSqlTable(sqlDs.id, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    const ren = findRecordedRenameAdvisory(dsId);
    if (ren) {
        return { ok: false, error: ren.advice || `Datasource '${dsId}' was renamed to '${ren.newId}'.` };
    }
    return { ok: false, error: `Datasource '${dsId}' was not found in the active Datasheet.` };
}

async function resolveLocalResourceSegments(selfCellId, rawSegments, queryParams = {}, scopedDatasheetId = null) {
    const info = state.cellInfo;
    if (!info) return { ok: false, error: "Cell info is not loaded yet." };

    let segments = [...rawSegments];
    if (segments.length >= 3) {
        const last = segments[segments.length - 1].toLowerCase();
        if (last === "rows" || last === "schema") {
            segments = segments.slice(0, -1);
        }
    }

    if (segments.length === 0) {
        const loaded = await openSystemTable("Datasheets");
        return { ok: Boolean(loaded) };
    }

    const scopedPrefix = scopedDatasheetId ? `ds://${selfCellId}/datasheets/${scopedDatasheetId}` : null;
    const buildScopedDisplayUri = (suffixParts) => (
        scopedPrefix ? `${scopedPrefix}/${suffixParts.join("/")}` : null
    );

    const firstLower = segments[0].toLowerCase();

    if (firstLower === "views") {
        const optView = segments[1] || null;
        return await openDatasourceTarget("views", optView, {
            displayUri: optView ? buildScopedDisplayUri(["views", optView]) : null,
            queryParams
        });
    }

    if (firstLower === "forms") {
        const optForm = segments[1] || null;
        return openDatasourceTarget("forms", optForm, {
            displayUri: optForm ? buildScopedDisplayUri(["forms", optForm]) : null,
            queryParams
        });
    }

    if (firstLower === "endpoints") {
        const loaded = await openEndpointsGrid({
            displayUri: buildScopedDisplayUri(["endpoints"])
        });
        return { ok: Boolean(loaded) };
    }

    if (firstLower === "resources") {
        if (segments.length < 2) {
            const hasExposed = (info.systemDatasource?.tables || []).some(t => t.name === "Exposed_Resources");
            if (hasExposed) {
                const loaded = await openSystemTable("Exposed_Resources", null, {
                    displayUri: buildScopedDisplayUri(["resources"])
                });
                return { ok: Boolean(loaded) };
            }
            return { ok: false, error: "Specify a shared resource name after /resources/." };
        }
        const resName = segments[1];
        const optTable = segments[2] || null;
        const exposed = (info.exposedResources || []).find(
            r => String(r.resourceName || "").toLowerCase() === resName.toLowerCase()
        );
        if (!exposed) {
            return { ok: false, error: `Shared resource 'resources/${resName}' was not found on cell '${selfCellId}'.` };
        }
        const included = Array.isArray(exposed.includedTables) ? exposed.includedTables : [];
        const fallbackTables = (included.length > 0 ? included : (exposed.tables || []));
        let chosenTable = optTable;
        if (chosenTable) {
            if (included.length > 0) {
                const incMatch = included.find(t => String(t).toLowerCase() === chosenTable.toLowerCase());
                if (!incMatch) {
                    return { ok: false, error: `Table '${chosenTable}' is not exposed by '${exposed.resourceName}'.` };
                }
                chosenTable = incMatch;
            }
        } else {
            chosenTable = fallbackTables[0] || null;
        }
        const displayUri = scopedPrefix
            ? (chosenTable ? `${scopedPrefix}/resources/${exposed.resourceName}/${chosenTable}` : `${scopedPrefix}/resources/${exposed.resourceName}`)
            : null;
        return await openDatasourceTarget(exposed.datasourceId, chosenTable, { displayUri, queryParams });
    }

    if (firstLower.startsWith("rest:") && segments.length > 2) {
        const restPath = segments.slice(1).join("/");
        return await openDatasourceTarget(segments[0], restPath, {
            displayUri: buildScopedDisplayUri(segments),
            queryParams
        });
    }

    const dsCandidate = segments[0];
    const tableCandidate = segments[1] || null;
    const directRes = await openDatasourceTarget(dsCandidate, tableCandidate, {
        displayUri: buildScopedDisplayUri(segments),
        queryParams
    });
    if (directRes.ok) return directRes;

    // Fallback: match bare shared resource name if unique (e.g. ds://cell/<resourceName>[/<table>])
    if (!dsCandidate.includes(":")) {
        const exposed = (info.exposedResources || []).find(
            r => String(r.resourceName || "").toLowerCase() === dsCandidate.toLowerCase()
        );
        if (exposed) {
            return await resolveLocalResourceSegments(
                selfCellId,
                ["resources", exposed.resourceName, ...(tableCandidate ? [tableCandidate] : [])],
                queryParams,
                scopedDatasheetId
            );
        }
    }

    return directRes;
}

async function navigateLocalDsSegments(selfCellId, rawSegments, queryParams = {}) {
    const info = state.cellInfo;
    if (!info) return { ok: false, error: "Cell info is not loaded yet." };

    if (!rawSegments || rawSegments.length === 0) {
        const loaded = await openSystemTable("Datasheets");
        return { ok: Boolean(loaded) };
    }

    if (rawSegments[0].toLowerCase() === "datasheets") {
        if (rawSegments.length === 1) {
            const loaded = await openSystemTable("Datasheets");
            return { ok: Boolean(loaded) };
        }
        const targetWsArg = rawSegments[1];
        const ws = (info.datasheets || []).find(d => String(d.id).toLowerCase() === targetWsArg.toLowerCase());
        if (!ws) {
            return { ok: false, error: `Datasheet '${targetWsArg}' was not found on cell '${selfCellId}'.` };
        }

        const innerSegments = rawSegments.slice(2);
        const currentWsId = info.activeDatasheet?.id || "default";

        if (innerSegments.length === 0) {
            if (ws.id !== currentWsId) {
                const switched = await activateDatasheet(ws.id, { autoOpenDefault: true });
                if (!switched) return { ok: false, error: `Failed to activate Datasheet '${ws.id}'.` };
                return { ok: true };
            }
            if (!state.activeView) {
                return { ok: true };
            }
            if (state.activeView.kind === "system" || state.activeView.kind === "endpoints") {
                saveCurrentViewState();
                clearWorkspaceGrid({ syncLocation: false });
                await loadCellInfo({ autoOpenDefault: true });
                return { ok: true };
            }
            return { ok: true };
        }

        if (ws.id !== currentWsId) {
            const switched = await activateDatasheet(ws.id, { autoOpenDefault: false });
            if (!switched) return { ok: false, error: `Failed to activate Datasheet '${ws.id}'.` };
        }
        return await resolveLocalResourceSegments(selfCellId, innerSegments, queryParams, ws.id);
    }

    return await resolveLocalResourceSegments(selfCellId, rawSegments, queryParams, null);
}

function findMatchingLinkedDs(cleanUriNoQuery, targetCellId, segments) {
    const linkedList = state.cellInfo?.dsDatasources || [];
    const targetClean = cleanUriNoQuery.replace(/\/+$/, "").toLowerCase();

    for (const ds of linkedList) {
        const dsUriClean = String(ds.resourceUri || "").split(/[?#]/)[0].replace(/\/+$/, "").toLowerCase();
        if (!dsUriClean) continue;
        if (dsUriClean === targetClean) {
            return { ds, table: null };
        }
        if (targetClean.startsWith(`${dsUriClean}/`)) {
            const remainder = cleanUriNoQuery.slice(dsUriClean.length + 1).split("/").filter(Boolean);
            return { ds, table: remainder[0] || null };
        }
    }

    if (segments.length >= 2) {
        const resName = segments[0].toLowerCase() === "resources" ? segments[1] : segments[0];
        const tableHint = segments[0].toLowerCase() === "resources" ? (segments[2] || null) : (segments[1] || null);
        const byCell = linkedList.find(ds => {
            if (!ds.cellId || String(ds.cellId).toLowerCase() !== targetCellId.toLowerCase()) return false;
            const parsedLinked = parseDsUriString(ds.resourceUri);
            if (!parsedLinked) return false;
            const linkedName = parsedLinked.segments[0]?.toLowerCase() === "resources"
                ? parsedLinked.segments[1]
                : parsedLinked.segments[0];
            return linkedName && linkedName.toLowerCase() === resName.toLowerCase();
        });
        if (byCell) {
            return { ds: byCell, table: tableHint };
        }
    }
    return null;
}

function pickUniqueLinkedDsId(suggestedId, targetCellId, segments) {
    const rawBase = suggestedId || (segments[0]?.toLowerCase() === "resources" ? segments[1] : segments[0]) || targetCellId || "external";
    const base = String(rawBase).replace(/[^a-zA-Z0-9_-]/g, "-").replace(/^-+|-+$/g, "") || "external";
    const existingIds = new Set((state.cellInfo?.dsDatasources || []).map(d => String(d.id).toLowerCase()));
    if (!existingIds.has(base.toLowerCase())) return base;
    let idx = 2;
    while (existingIds.has(`${base}-${idx}`.toLowerCase())) {
        idx += 1;
    }
    return `${base}-${idx}`;
}

async function navigateRemoteDsUri(parsed) {
    const { cellId: targetCellId, segments, cleanUriNoQuery, raw } = parsed;
    const existingMatch = findMatchingLinkedDs(cleanUriNoQuery, targetCellId, segments);
    if (existingMatch) {
        const { ds, table } = existingMatch;
        const tables = ds.tables || [];
        const resolvedTable = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!resolvedTable) {
            return { ok: false, error: table ? `Table '${table}' not found in linked datasource '${ds.datasourceId}'.` : `Linked datasource '${ds.datasourceId}' has no tables.` };
        }
        const loaded = await openDsTable(ds, resolvedTable, { displayUri: cleanUriNoQuery });
        return { ok: Boolean(loaded) };
    }

    const previewRes = await apiJson("/api/v1/ds/preview", {
        method: "POST",
        body: JSON.stringify({ resourceUri: cleanUriNoQuery }),
        actionLabel: `Resolve ${cleanUriNoQuery}`,
        isMutation: false
    });
    if (!previewRes.ok) {
        const peerMap = state.cellInfo?.peers || {};
        const knownPeer = Object.keys(peerMap).some(k => k.toLowerCase() === targetCellId.toLowerCase());
        const isRenamed = previewRes.status === 410 || previewRes.data?.code === "DATASOURCE_RENAMED";
        const errMsg = isRenamed
            ? formatApiErrorMessage(previewRes.data, previewRes.status)
            : (previewRes.data?.error || `Unable to resolve ${cleanUriNoQuery} (${previewRes.status}).`);
        if (!isRenamed && !knownPeer && typeof openLinkDsModal === "function") {
            openLinkDsModal();
            if (els.dsResourceUri) {
                els.dsResourceUri.value = raw;
                updatePeerUrlHint();
            }
            if (els.dsError) {
                els.dsError.textContent = `${errMsg} Enter the peer Cell Base URL to link it.`;
                els.dsError.classList.remove("hidden");
            }
            if (els.dsPeerBaseUrl) els.dsPeerBaseUrl.focus();
        }
        return { ok: false, error: errMsg };
    }

    const preview = previewRes.data || {};
    const linkId = pickUniqueLinkedDsId(preview.suggestedId, targetCellId, segments);
    const linkRes = await apiJson("/api/v1/ds", {
        method: "POST",
        body: JSON.stringify({ resourceUri: cleanUriNoQuery, id: linkId }),
        actionLabel: `Open external ${cleanUriNoQuery}`,
        isMutation: true
    });
    if (!linkRes.ok) {
        return { ok: false, error: linkRes.data?.error || `Failed to link ${cleanUriNoQuery} (${linkRes.status})` };
    }

    await loadCellInfo({ autoOpenDefault: false });
    const linked = (state.cellInfo?.dsDatasources || []).find(d => d.id === linkRes.data?.id);
    if (!linked || !Array.isArray(linked.tables) || linked.tables.length === 0) {
        return { ok: false, error: `Linked ${cleanUriNoQuery}, but it returned no tables.` };
    }

    const segTable = segments.length >= 3 && segments[0].toLowerCase() === "resources"
        ? segments[2]
        : (segments.length >= 2 && segments[0].toLowerCase() !== "resources" ? segments[1] : null);
    const resolvedTable = (segTable && linked.tables.find(t => String(t).toLowerCase() === segTable.toLowerCase()))
        || linked.tables[0];

    const loaded = await openDsTable(linked, resolvedTable, { displayUri: cleanUriNoQuery });
    if (loaded) {
        showBanner("ok", `Opened external ${cleanUriNoQuery} as ds:${linked.id}.`);
    }
    return { ok: Boolean(loaded) };
}

async function navigateToDsUri(rawUri, options = {}) {
    const { fromHistory = false, targetDatasheetId = null } = options;
    const parsed = parseDsUriString(rawUri);
    if (!parsed) {
        setLocationInvalid(true);
        showBanner("error", "Enter a valid ds:// URI (e.g. ds://<cellId>/datasheets/<id> or ds://<cellId>/<datasource>/<table>).");
        return false;
    }

    if (!state.cellInfo) {
        const infoOk = await loadCellInfo({ autoOpenDefault: false });
        if (!infoOk) return false;
    }

    if (fromHistory) {
        state.isApplyingHistoryNav = true;
    }

    try {
        const selfCellId = state.cellInfo?.cellId || "";
        const isSelf = !selfCellId || parsed.cellId.toLowerCase() === selfCellId.toLowerCase();

        if (fromHistory && targetDatasheetId) {
            const currentWs = state.cellInfo?.activeDatasheet?.id || "default";
            const isDatasheetRoute = isSelf && parsed.segments[0]?.toLowerCase() === "datasheets";
            if (!isDatasheetRoute && targetDatasheetId !== currentWs) {
                await activateDatasheet(targetDatasheetId, { autoOpenDefault: false });
            }
        }

        const result = isSelf
            ? await navigateLocalDsSegments(selfCellId, parsed.segments, parsed.queryParams)
            : await navigateRemoteDsUri(parsed);

        if (!result || !result.ok) {
            setLocationInvalid(true);
            if (result?.error) {
                showBanner("error", result.error);
            }
            return false;
        }

        setLocationInvalid(false);
        syncLocationBar({ force: true, recordHistory: !fromHistory });
        return true;
    } finally {
        if (fromHistory) {
            state.isApplyingHistoryNav = false;
            updateHistoryNavButtons();
        }
    }
}

async function navigateHistoryBy(delta) {
    const nextIndex = state.navHistoryIndex + delta;
    if (nextIndex < 0 || nextIndex >= state.navHistory.length) return false;
    const entry = state.navHistory[nextIndex];
    if (!entry || !entry.uri) return false;

    const prevIndex = state.navHistoryIndex;
    state.navHistoryIndex = nextIndex;
    updateHistoryNavButtons();

    const ok = await navigateToDsUri(entry.uri, {
        fromHistory: true,
        targetDatasheetId: entry.datasheetId || null
    });
    if (!ok) {
        state.navHistoryIndex = prevIndex;
        updateHistoryNavButtons();
    }
    return ok;
}

if (els.dsLocationForm) {
    els.dsLocationForm.addEventListener("submit", (e) => {
        e.preventDefault();
        void navigateToDsUri(els.dsLocationInput?.value || "");
    });
}
if (els.dsLocationInput) {
    els.dsLocationInput.addEventListener("input", () => {
        setLocationInvalid(false);
    });
    els.dsLocationInput.addEventListener("focus", () => {
        els.dsLocationInput.select();
    });
    els.dsLocationInput.addEventListener("keydown", (e) => {
        if (e.key === "Escape") {
            e.preventDefault();
            setLocationInvalid(false);
            els.dsLocationInput.value = getCurrentResourceUri();
            els.dsLocationInput.blur();
        }
    });
}
if (els.dsLocationCopyBtn) {
    els.dsLocationCopyBtn.addEventListener("click", async () => {
        const uri = getCurrentResourceUri() || (els.dsLocationInput?.value || "").trim();
        if (!uri) return;
        await copyText(uri);
        els.dsLocationCopyBtn.textContent = "Copied";
        els.dsLocationCopyBtn.classList.add("copied");
        window.setTimeout(() => {
            if (els.dsLocationCopyBtn) {
                els.dsLocationCopyBtn.textContent = "Copy";
                els.dsLocationCopyBtn.classList.remove("copied");
            }
        }, 1200);
        showBanner("ok", `Copied ${uri}`);
    });
}
if (els.locBackBtn) {
    els.locBackBtn.addEventListener("click", () => void navigateHistoryBy(-1));
}
if (els.locForwardBtn) {
    els.locForwardBtn.addEventListener("click", () => void navigateHistoryBy(1));
}
if (els.locHomeBtn) {
    els.locHomeBtn.addEventListener("click", () => {
        const cellId = state.cellInfo?.cellId || "cell";
        void navigateToDsUri(`ds://${cellId}/datasheets`);
    });
}

async function bootstrapApp() {
    void notifyFrontendOpened();
    const iam = await refreshIamStatus();
    if (iam?.authEnabled && !iam?.authenticated) {
        updateCellBadgeConnectionState();
        startAuthKeepaliveLoop();
        openAuthModal("Authentication required. Paste a valid Bearer JWT token to continue.");
        return;
    }
    stopAuthKeepaliveLoop();
    const loaded = await loadCellInfo();
    if (loaded) {
        connectLiveStream();
        startHeartbeatLoop();
    }
}

void bootstrapApp();

