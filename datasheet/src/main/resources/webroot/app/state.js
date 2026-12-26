import { readStorage, readStorageJson, readStorageSet } from "./storage.js";

function loadPersistedColOrders() {
    const raw = readStorageJson("datasheet.colOrders", {});
    if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
        return {};
    }
    /** @type {Record<string, string[]>} */
    const cleaned = {};
    for (const [key, val] of Object.entries(raw)) {
        const k = String(key ?? "").trim();
        if (!k || !Array.isArray(val)) continue;
        const uniqueCols = Array.from(new Set(val.map(v => String(v ?? "").trim()).filter(Boolean)));
        if (uniqueCols.length > 0) {
            cleaned[k] = uniqueCols;
        }
    }
    return cleaned;
}

/** @type {import('./types.js').AppState} */
export const state = {
    currentDatasheetId: null,
    /** @type {any} */
    siteInfo: null,
    /** @type {any} */
    activeView: null, // { kind: 'sql'|'rest'|'rest-ops'|'endpoints'|'system'|'git'|'ds', id, table, meta }
    showSystemDatasources: readStorage("datasheet.showSystemDatasources", "false") === "true",
    collapsedTreeSections: readStorageSet("datasheet.collapsedTreeSections"),
    collapsedTreeGroups: readStorageSet("datasheet.collapsedTreeGroups"),
    expandedTreeGroups: readStorageSet("datasheet.expandedTreeGroups"),
    sidebarCollapsed: readStorage("datasheet.sidebarCollapsed", "false") === "true",
    sidebarWidth: parseInt(readStorage("datasheet.sidebarWidth", "290"), 10) || 290,
    sidebarSearchQuery: "",
    /** @type {any} */
    schema: null,
    rows: [],
    fileRowKeyMap: new WeakMap(),
    dirtyEdits: new Map(), // key: `${pk}::${col}` -> { pk, col, value, original? }
    rowEtags: new Map(), // String(pk) -> strong ETag
    staleRows: new Map(), // String(pk) -> { eventType, serverRow, detectedAt }
    remoteRowEditors: new Map(), // String(pk) -> Editor[]
    pendingInserts: [], // Array of { tempId: number, values: Record<string, any>, touched: Set<string> }
    nextTempRowId: 1,
    sortSpecs: [], // Array of { col: string, dir: 'asc'|'desc' }
    colFilters: {}, // Record<string, string>
    globalFilter: "",
    showFilterRow: true,
    colWidths: {}, // Record<viewKey, Record<colName, number>>
    colOrders: loadPersistedColOrders(), // Record<viewKey, string[]>
    activeCell: null, // { rowIdx: number, colName: string, isNew?: boolean }
    selectedRowIdx: null,
    selectedRowPks: new Map(), // String(pk) -> pkVal
    // Grid layout mode (horizontal record-per-row vs vertical record-per-screen)
    gridLayoutMode: readStorage("datasheet.gridLayoutMode", "grid") === "record" ? "record" : "grid",
    recordViewIndex: 0,
    recordViewNewTempId: null,
    recordLabelWidth: Math.max(140, Math.min(440, parseInt(readStorage("datasheet.recordLabelWidth", "230"), 10) || 230)),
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
    deriveTarget: { kind: "DATASHEET_VIEW", datasourceId: null, editingViewName: null },
    sqlProcEditing: null,
    updateEditingId: null,
    updateParamValues: {},
    lastUpdateResults: {},
    viewParamValues: {},
    viewParamsPromptContext: null,
    dsWsTab: "workspaces",
    dsWsTransferDir: "push",
    datasheetTypes: [],
    typesEditingName: null,
    codeWorkspace: null,
    appEditingId: null,
    appReleasingId: null,
    appDeployTab: "local",
    appUploadZipBase64: null,
    appUploadFileName: "",
    appEditorIcon: null,
    appEditorIconSeed: 0,
    reportEditingId: null,
    reportEditorDraft: null,
    reportEditorTab: "general",
    reportEditorMode: "STRUCTURED",
    reportRuntimeFilter: "",
    activeReportEvaluated: null,
    mountedReportCharts: [],
    plotlyLoadPromise: null,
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

/** @type {import('./types.js').ConnectionState} */
export const connectionState = {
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

/** @type {import('./types.js').HeartbeatState} */
export const heartbeatState = {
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
