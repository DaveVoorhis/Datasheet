import { actions as appActions } from "./actions.js";
import { FK_ACTION_OPTIONS } from "./constants.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import {
    confirmDestructiveAction,
    formatApiErrorMessage,
    getCustomTypeDef,
    migrateDatasourceViewStateKeys,
    parseCommaList,
    populateDatasheetTypeSelect,
    showBanner
} from "./utils.js";
import { apiJson } from "./api.js";
import { canAddColumns } from "./view-state.js";
import { openSqlTable, reloadActiveViewRows } from "./views-loader.js";
import { clearWorkspaceGrid, loadCellInfo } from "./sidebar.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";

export function renderSqlTablesPicker() {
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

export async function discoverSqlTables() {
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

export async function includeAllSqlTables() {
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

export function openConnectSqlModal() {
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

export async function openEditSqlModal(datasourceId) {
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

export async function renameSqlDatasource() {
    const editingId = state.sqlEditingId;
    if (!editingId) return;
    const newId = (els.sqlRenameInput?.value || "").trim();
    if (!newId) {
        els.sqlTestResult.className = "inline-status error";
        els.sqlTestResult.textContent = "Enter a new datasource ID before renaming.";
        return;
    }
    const wasActiveSql = state.activeView && state.activeView.kind === "sql" && state.activeView.id === editingId;
    const wasActiveErd = state.activeView && state.activeView.kind === "erd" && state.activeView.id === editingId;
    const wasActive = wasActiveSql || wasActiveErd;
    const activeTable = wasActiveSql ? state.activeView.table : null;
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
    if (wasActiveSql && activeTable) {
        await openSqlTable(finalId, activeTable);
    } else if (wasActiveErd) {
        await appActions.openErdView?.(finalId);
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed SQL datasource '${editingId}' to '${finalId}' (${refsTotal} internal reference(s) updated).`);
}

export function readSqlModalPayload() {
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

export async function testSqlConnection() {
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

export async function submitConnectSql() {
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
    } else if (editingId && state.activeView && state.activeView.kind === "erd" && state.activeView.id === editingId) {
        await appActions.refreshActiveErdView?.({ preserveView: true });
    }
    showBanner("ok", editingId
        ? `Updated SQL database '${editingId}'.`
        : `Connected SQL database '${payload.id}'.`);
}

export async function disconnectSqlDatasource() {
    const editingId = state.sqlEditingId;
    if (!editingId) return;
    if (!confirmDestructiveAction(`Remove SQL database connection '${editingId}' from this Datasheet?`)) {
        return;
    }
    await runWithRenameLiveGuard(async () => {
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
        if (state.activeView && (state.activeView.kind === "sql" || state.activeView.kind === "erd") && state.activeView.id === editingId) {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
        await loadCellInfo({ autoOpenDefault: false });
        showBanner("ok", `Removed SQL database connection '${editingId}'.`);
    });
}

export function getSqlDatasourceTables(datasourceId) {
    const ds = (state.cellInfo?.datasources || []).find(d => d.id === datasourceId);
    return Array.isArray(ds?.tables) ? ds.tables : [];
}

export function buildFkActionSelect(className, defaultVal = "NO ACTION") {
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

export async function fetchSqlTableSchemaCached(datasourceId, tableName) {
    if (!datasourceId || !tableName) return null;
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(tableName)}/schema`,
        { skipDisconnectModal: true, isMutation: false }
    );
    return res.ok ? res.data : null;
}

export async function populateReferencedColumnsDatalist(datasourceId, tableName, datalistEl, refInputEl = null, autoFill = false) {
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

export function getCreateTableColumnNames() {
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

export function populateFkLocalSelect(selectEl, localColumns = [], preferredValue = null) {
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

export function refreshCreateTableFkLocalSelects() {
    if (!els.tableFksList) return;
    for (const row of els.tableFksList.querySelectorAll(".fk-spec-row")) {
        row._refreshLocalSelects?.();
    }
}

export function populateFkRefTableSelect(selectEl, tables = [], selectedTable = "") {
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

export function populateFkRefSelect(selectEl, schema, preferredValue = null, pairIndex = 0) {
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

export function syncFkPairRemoveButtons(fkRow) {
    if (!fkRow?._pairsList) return;
    const buttons = fkRow._pairsList.querySelectorAll(".fk-pair-remove");
    const disable = buttons.length <= 1;
    for (const btn of buttons) {
        btn.disabled = disable;
    }
}

export function addFkPairRow(fkRow, defaults = {}) {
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

let createTableOptions = null;
let addColumnTarget = null;

/**
 * Builds a reusable foreign-key editor row (shared by Create Table and Manage Schema)
 * with `<select>` local/referenced column pair rows and an optional constraint name input.
 */
export function createForeignKeyEditorRow(options = {}) {
    const {
        getDatasourceId = () => "",
        getLocalColumns = () => [],
        getRefTables = null,
        defaults = {},
        removable = true,
        nameInputId = "",
        footerAction = null
    } = options;
    const resolveRefTables = () => (typeof getRefTables === "function"
        ? getRefTables()
        : getSqlDatasourceTables(getDatasourceId()));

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
        resolveRefTables(),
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
        const tables = resolveRefTables();
        const stillPresent = prev && tables.some(t => t.toLowerCase() === prev.toLowerCase());
        populateFkRefTableSelect(refTableSel, tables, stillPresent ? prev : "");
        if (prev && !stillPresent) {
            void loadRefSchema("");
        }
    };

    row._reset = () => {
        row._refSchema = null;
        populateFkRefTableSelect(refTableSel, resolveRefTables(), "");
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
    } else if (defaultRefCols.length > 1) {
        defaultRefCols.forEach((refCol) => {
            addFkPairRow(row, { localCol: "", refCol });
        });
    } else {
        addFkPairRow(row);
    }
    if (defaults.referencedTable) {
        void loadRefSchema(defaults.referencedTable, defaultRefCols);
    }

    return row;
}

export function readForeignKeyEditorRow(row) {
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

export function addTableFkRow(defaults = {}) {
    if (!els.tableFksList) return;
    const row = createForeignKeyEditorRow({
        getDatasourceId: () => state.tableTargetDatasource,
        getLocalColumns: getCreateTableColumnNames,
        defaults,
        removable: true
    });
    els.tableFksList.appendChild(row);
}

export function openCreateTableModal(datasourceId, options = {}) {
    state.tableTargetDatasource = datasourceId;
    createTableOptions = options && typeof options === "object" ? { ...options } : null;
    els.tableModalTitle.textContent = options?.title || `Create Table in '${datasourceId}'`;
    els.tableNameInput.value = options?.initialTableName || "";
    els.tableColumnsList.innerHTML = "";
    if (els.tableFksList) els.tableFksList.innerHTML = "";
    if (els.tableCreateError) {
        els.tableCreateError.classList.add("hidden");
        els.tableCreateError.textContent = "";
    }
    const defaultCols = Array.isArray(options?.defaultColumns) && options.defaultColumns.length > 0
        ? options.defaultColumns
        : [
            { name: "id", datasheetType: "INTEGER", primaryKey: true, autoIncrement: true, nullable: false },
            { name: "name", datasheetType: "STRING", primaryKey: false, autoIncrement: false, nullable: false }
        ];
    for (const col of defaultCols) {
        addTableColumnRow(col);
    }
    if (Array.isArray(options?.defaultForeignKeys)) {
        for (const fk of options.defaultForeignKeys) {
            addTableFkRow(fk);
        }
    }
    openWorkspacePanel(els.tableModal);
}

export function addTableColumnRow(defaults = {}) {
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

export async function submitCreateTable() {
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

    await runWithRenameLiveGuard(async () => {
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
        const createdName = res.data?.tableName || tableName;
        const shouldStayInErd = Boolean(
            createTableOptions?.stayInErd
            || (state.activeView?.kind === "erd"
                && String(state.activeView.id || "").toLowerCase() === String(dsId || "").toLowerCase())
        );
        createTableOptions = null;
        closeWorkspacePanel(els.tableModal);
        if (shouldStayInErd) {
            await loadCellInfo({ autoOpenDefault: false, refreshErd: false });
            await appActions.refreshActiveErdView?.({ preserveView: false, selectEntity: createdName });
        } else {
            await loadCellInfo();
            await openSqlTable(dsId, createdName);
        }
        showBanner("ok", `Created table '${createdName}' in '${dsId}'.`);
    });
}

export function openAddColumnModal(target = null) {
    if (target && target.id && target.table) {
        addColumnTarget = {
            kind: target.kind || "sql",
            id: target.id,
            table: target.table,
            fromErd: Boolean(target.fromErd),
            refTables: Array.isArray(target.refTables) ? target.refTables : null
        };
    } else {
        if (!canAddColumns()) return;
        addColumnTarget = {
            kind: state.activeView.kind,
            id: state.activeView.id,
            table: state.activeView.table,
            fromErd: false,
            refTables: null
        };
    }
    const { kind, id, table, refTables } = addColumnTarget;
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
            const tables = refTables || getSqlDatasourceTables(id);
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

export function previewSqlTypeForActiveDatasource(datasheetType, datasourceId = state.activeView?.id) {
    const customDef = getCustomTypeDef(datasheetType);
    const effectiveType = customDef?.baseType || datasheetType;
    const ds = (state.cellInfo?.datasources || []).find(d => d.id === datasourceId);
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

export function updateAddColumnPreview() {
    const ctx = addColumnTarget || state.activeView;
    const table = ctx?.table || "";
    const colName = els.addColName.value.trim() || "<column_name>";
    const dsType = els.addColType.value;
    const effectiveType = getCustomTypeDef(dsType)?.baseType || dsType;
    const sqlType = previewSqlTypeForActiveDatasource(dsType, ctx?.id);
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

export async function submitAddColumn() {
    const ctx = addColumnTarget || state.activeView;
    if (!ctx || (!ctx.fromErd && !canAddColumns())) return;
    const { kind, id, table, fromErd } = ctx;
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
        addColumnTarget = null;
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

    addColumnTarget = null;
    els.addColModal.classList.add("hidden");
    if (fromErd) {
        await loadCellInfo({ autoOpenDefault: false, refreshErd: false });
        await appActions.refreshActiveErdView?.({ preserveView: true, selectEntity: table });
    } else {
        await openSqlTable(id, table);
    }
    showBanner("ok", `Added column '${name}' (${datasheetType}) to ${id} / ${table}.`);
}

export function wireSqlModalsEvents() {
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
    els.tableModalClose.addEventListener("click", () => {
        createTableOptions = null;
        closeWorkspacePanel(els.tableModal);
    });
    els.tableAddColBtn.addEventListener("click", () => addTableColumnRow());
    if (els.tableAddFkBtn) els.tableAddFkBtn.addEventListener("click", () => addTableFkRow());
    els.tableCreateSubmit.addEventListener("click", submitCreateTable);
    // Add Column modal events
    els.addColModalClose.addEventListener("click", () => {
        addColumnTarget = null;
        els.addColModal.classList.add("hidden");
    });
    els.addColName.addEventListener("input", updateAddColumnPreview);
    els.addColType.addEventListener("change", updateAddColumnPreview);
    els.addColNullable.addEventListener("change", updateAddColumnPreview);
    els.addColDefault.addEventListener("input", updateAddColumnPreview);
    if (els.addColFkTable) {
        els.addColFkTable.addEventListener("change", async () => {
            if (els.addColFkColumn) els.addColFkColumn.value = "";
            await populateReferencedColumnsDatalist(
                addColumnTarget?.id || state.activeView?.id,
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
}
