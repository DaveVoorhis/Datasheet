import { actions as appActions } from "./actions.js";
import { apiJson } from "./api.js";
import { els } from "./dom.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";
import {
    createForeignKeyEditorRow,
    previewSqlTypeForActiveDatasource,
    readForeignKeyEditorRow
} from "./sql-modals.js";
import { state } from "./state.js";
import {
    confirmDestructiveAction,
    getCustomTypeDef,
    populateDatasheetTypeSelect,
    showBanner
} from "./utils.js";

const VALID_BUILTIN_SELECT_TYPES = new Set([
    "STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "UUID", "JSON"
]);

/** @type {{datasourceId: string, model: any, mode: "existing"|"new-column", fkRow: any, userEditedNewColName: boolean, userEditedNewColType: boolean}|null} */
let fkModalState = null;

export function canEditErdModel(model) {
    return Boolean(model && !model.readOnly && model.canEdit !== false);
}

export function getBaseTableEntities(model) {
    return (model?.entities || []).filter(e => String(e?.tableType || "TABLE").toUpperCase() !== "VIEW");
}

export function getEditableTableEntities(model) {
    return getBaseTableEntities(model).filter(e => e.canAlter !== false);
}

function findEntityByName(model, name) {
    if (!model || !name) return null;
    const target = String(name).toLowerCase();
    return (model.entities || []).find(e => String(e?.name || "").toLowerCase() === target) || null;
}

function toSnakeSingular(name) {
    const raw = String(name || "")
        .replace(/([a-z0-9])([A-Z])/g, "$1_$2")
        .replace(/[^A-Za-z0-9]+/g, "_")
        .replace(/^_+|_+$/g, "")
        .toLowerCase();
    if (!raw) return "ref";
    if (raw.length > 3 && raw.endsWith("ies")) {
        return raw.slice(0, -3) + "y";
    }
    if (raw.length > 3 && raw.endsWith("ses")) {
        return raw.slice(0, -2);
    }
    if (raw.length > 2 && raw.endsWith("s") && !raw.endsWith("ss")) {
        return raw.slice(0, -1);
    }
    return raw;
}

export function suggestFkColumnName(parentTableName, refColName = "id", existingColNames = []) {
    const parentPart = toSnakeSingular(parentTableName);
    const colPart = String(refColName || "id")
        .replace(/([a-z0-9])([A-Z])/g, "$1_$2")
        .replace(/[^A-Za-z0-9]+/g, "_")
        .replace(/^_+|_+$/g, "")
        .toLowerCase() || "id";
    const base = colPart.startsWith(parentPart + "_") ? colPart : `${parentPart}_${colPart}`;
    const existingLower = new Set((existingColNames || []).map(c => String(c || "").toLowerCase()));
    if (!existingLower.has(base.toLowerCase())) {
        return base;
    }
    let idx = 2;
    while (existingLower.has(`${base}_${idx}`.toLowerCase())) {
        idx++;
    }
    return `${base}_${idx}`;
}

export function resolveColumnDatasheetType(col) {
    if (!col) return "INTEGER";
    const dataType = String(col.dataType || "").trim();
    if (dataType) {
        const customMatch = (state.datasheetTypes || []).find(
            t => !t.builtIn && t.name && String(t.name).toUpperCase() === dataType.toUpperCase()
        );
        if (customMatch) {
            return customMatch.name;
        }
    }
    const base = String(col.datasheetType || "").trim().toUpperCase();
    if (VALID_BUILTIN_SELECT_TYPES.has(base)) {
        return base;
    }
    return "STRING";
}

export function buildChildTableDefaults(parentEntity) {
    if (!parentEntity || String(parentEntity.tableType || "TABLE").toUpperCase() === "VIEW") {
        return {};
    }
    const cols = [];
    const usedNames = new Set();
    cols.push({ name: "id", datasheetType: "INTEGER", primaryKey: true, autoIncrement: true, nullable: false });
    usedNames.add("id");

    const parentPkCols = Array.isArray(parentEntity.primaryKeyColumns) ? parentEntity.primaryKeyColumns : [];
    const fkCols = [];
    const refCols = [];
    for (const pkName of parentPkCols) {
        const pkMeta = (parentEntity.columns || []).find(
            c => String(c?.name || "").toLowerCase() === String(pkName || "").toLowerCase()
        );
        const colName = suggestFkColumnName(parentEntity.name, pkMeta?.name || pkName, Array.from(usedNames));
        usedNames.add(colName.toLowerCase());
        cols.push({
            name: colName,
            datasheetType: resolveColumnDatasheetType(pkMeta),
            primaryKey: false,
            autoIncrement: false,
            nullable: false
        });
        fkCols.push(colName);
        refCols.push(pkMeta?.name || pkName);
    }

    if (!usedNames.has("name")) {
        cols.push({ name: "name", datasheetType: "STRING", primaryKey: false, autoIncrement: false, nullable: false });
    }

    const defaultForeignKeys = fkCols.length > 0
        ? [{
            columns: fkCols,
            referencedTable: parentEntity.name,
            referencedColumns: refCols,
            onDelete: "CASCADE",
            onUpdate: "CASCADE"
        }]
        : [];

    return {
        title: `Create Child Table Referencing '${parentEntity.name}'`,
        defaultColumns: cols,
        defaultForeignKeys
    };
}

export function openErdCreateTable(datasourceId, { parentEntity = null } = {}) {
    if (!datasourceId) return;
    const childDefaults = parentEntity ? buildChildTableDefaults(parentEntity) : {};
    appActions.openCreateTableModal?.(datasourceId, {
        stayInErd: true,
        ...childDefaults
    });
}

function setFkModalError(msg = "") {
    if (!els.erdFkError) return;
    if (!msg) {
        els.erdFkError.textContent = "";
        els.erdFkError.classList.add("hidden");
    } else {
        els.erdFkError.textContent = msg;
        els.erdFkError.classList.remove("hidden");
    }
}

function populateNewRefColumns(refTableName, preferredCol = null) {
    if (!els.erdFkNewRefCol || !fkModalState) return;
    const targetEnt = findEntityByName(fkModalState.model, refTableName);
    els.erdFkNewRefCol.innerHTML = "";
    const blank = document.createElement("option");
    blank.value = "";
    blank.textContent = "(Ref col…)";
    els.erdFkNewRefCol.appendChild(blank);
    if (!targetEnt) return;
    const pks = Array.isArray(targetEnt.primaryKeyColumns) ? targetEnt.primaryKeyColumns : [];
    const autoCol = preferredCol || (pks.length === 1 ? pks[0] : (targetEnt.columns?.[0]?.name || null));
    for (const col of targetEnt.columns || []) {
        const opt = document.createElement("option");
        opt.value = col.name;
        opt.textContent = col.primaryKey ? `${col.name} (PK)` : col.name;
        if (autoCol && col.name.toLowerCase() === String(autoCol).toLowerCase()) {
            opt.selected = true;
        }
        els.erdFkNewRefCol.appendChild(opt);
    }
}

function applyNewColSuggestions() {
    if (!fkModalState) return;
    const sourceTable = els.erdFkSourceTable?.value || "";
    const sourceEnt = findEntityByName(fkModalState.model, sourceTable);
    const refTable = els.erdFkNewRefTable?.value || "";
    const refEnt = findEntityByName(fkModalState.model, refTable);
    const refCol = els.erdFkNewRefCol?.value || "";
    const refColObj = refEnt
        ? (refEnt.columns || []).find(c => String(c.name).toLowerCase() === String(refCol).toLowerCase())
        : null;

    if (!fkModalState.userEditedNewColName && refTable && els.erdFkNewColName) {
        const existingNames = (sourceEnt?.columns || []).map(c => c.name);
        els.erdFkNewColName.value = suggestFkColumnName(refTable, refCol || "id", existingNames);
    }
    if (!fkModalState.userEditedNewColType && refColObj && els.erdFkNewColType) {
        els.erdFkNewColType.value = resolveColumnDatasheetType(refColObj);
    }
}

function updateFkModalDdlPreview() {
    if (!els.erdFkDdlPreview || !fkModalState) return;
    const sourceTable = els.erdFkSourceTable?.value || "<table_name>";
    if (fkModalState.mode === "new-column") {
        const colName = (els.erdFkNewColName?.value || "").trim() || "<column_name>";
        const dsType = els.erdFkNewColType?.value || "INTEGER";
        const effectiveType = getCustomTypeDef(dsType)?.baseType || dsType;
        const sqlType = previewSqlTypeForActiveDatasource(dsType, fkModalState.datasourceId);
        const nullable = Boolean(els.erdFkNewColNullable?.checked);
        const defVal = (els.erdFkNewColDefault?.value || "").trim();
        const refTable = els.erdFkNewRefTable?.value || "<ref_table>";
        const refCol = els.erdFkNewRefCol?.value || "id";
        const onDel = els.erdFkNewOnDelete?.value || "NO ACTION";
        const onUpd = els.erdFkNewOnUpdate?.value || "NO ACTION";
        const fkName = (els.erdFkNewConstraintName?.value || "").trim();
        let ddl = `ALTER TABLE "${sourceTable}" ADD COLUMN "${colName}" ${sqlType}`;
        if (!nullable) ddl += " NOT NULL";
        if (defVal !== "") {
            const literal = (effectiveType === "INTEGER" || effectiveType === "DECIMAL")
                ? defVal
                : `'${defVal.replace(/'/g, "''")}'`;
            ddl += ` DEFAULT ${literal}`;
        }
        if (fkName) {
            ddl += ` CONSTRAINT "${fkName}"`;
        }
        ddl += ` REFERENCES "${refTable}"("${refCol}") ON DELETE ${onDel} ON UPDATE ${onUpd}`;
        els.erdFkDdlPreview.textContent = ddl;
        return;
    }

    const row = fkModalState.fkRow;
    const refTable = row?.querySelector(".fk-ref-table")?.value || "<ref_table>";
    const name = (row?.querySelector(".fk-name")?.value || "").trim();
    const pairRows = row ? Array.from(row.querySelectorAll(".fk-pair-row")) : [];
    const localCols = pairRows.map(p => p.querySelector(".fk-local-col")?.value || "<col>").join('", "');
    const refCols = pairRows.map(p => p.querySelector(".fk-ref-col")?.value || "<ref_col>").join('", "');
    const onDel = row?.querySelector(".fk-on-delete")?.value || "NO ACTION";
    const onUpd = row?.querySelector(".fk-on-update")?.value || "NO ACTION";
    const constraintName = name || `fk_${sourceTable}_${pairRows.map(p => p.querySelector(".fk-local-col")?.value || "col").join("_")}`;
    els.erdFkDdlPreview.textContent =
        `ALTER TABLE "${sourceTable}" ADD CONSTRAINT "${constraintName}" FOREIGN KEY ("${localCols}") REFERENCES "${refTable}"("${refCols}") ON DELETE ${onDel} ON UPDATE ${onUpd}`;
}

function setFkModalMode(nextMode, { carryOver = true } = {}) {
    if (!fkModalState) return;
    const mode = nextMode === "new-column" ? "new-column" : "existing";
    if (carryOver && fkModalState.mode !== mode) {
        if (mode === "new-column" && fkModalState.fkRow) {
            const refTable = fkModalState.fkRow.querySelector(".fk-ref-table")?.value || "";
            const refCol = fkModalState.fkRow.querySelector(".fk-ref-col")?.value || "";
            const onDel = fkModalState.fkRow.querySelector(".fk-on-delete")?.value || "NO ACTION";
            const onUpd = fkModalState.fkRow.querySelector(".fk-on-update")?.value || "NO ACTION";
            const name = fkModalState.fkRow.querySelector(".fk-name")?.value || "";
            if (refTable && els.erdFkNewRefTable) {
                els.erdFkNewRefTable.value = refTable;
                populateNewRefColumns(refTable, refCol || null);
            }
            if (els.erdFkNewOnDelete) els.erdFkNewOnDelete.value = onDel;
            if (els.erdFkNewOnUpdate) els.erdFkNewOnUpdate.value = onUpd;
            if (els.erdFkNewConstraintName) els.erdFkNewConstraintName.value = name;
            applyNewColSuggestions();
        } else if (mode === "existing" && fkModalState.fkRow) {
            const refTable = els.erdFkNewRefTable?.value || "";
            const refSel = fkModalState.fkRow.querySelector(".fk-ref-table");
            if (refSel && refTable && refSel.value !== refTable) {
                refSel.value = refTable;
                refSel.dispatchEvent(new Event("change"));
            }
            const onDelSel = fkModalState.fkRow.querySelector(".fk-on-delete");
            const onUpdSel = fkModalState.fkRow.querySelector(".fk-on-update");
            const nameIn = fkModalState.fkRow.querySelector(".fk-name");
            if (onDelSel && els.erdFkNewOnDelete) onDelSel.value = els.erdFkNewOnDelete.value;
            if (onUpdSel && els.erdFkNewOnUpdate) onUpdSel.value = els.erdFkNewOnUpdate.value;
            if (nameIn && els.erdFkNewConstraintName) nameIn.value = els.erdFkNewConstraintName.value;
        }
    }
    fkModalState.mode = mode;
    const isExisting = mode === "existing";
    if (els.erdFkModeExistingBtn) {
        els.erdFkModeExistingBtn.classList.toggle("active", isExisting);
        els.erdFkModeExistingBtn.setAttribute("aria-pressed", String(isExisting));
    }
    if (els.erdFkModeNewColBtn) {
        els.erdFkModeNewColBtn.classList.toggle("active", !isExisting);
        els.erdFkModeNewColBtn.setAttribute("aria-pressed", String(!isExisting));
    }
    if (els.erdFkExistingWrap) els.erdFkExistingWrap.classList.toggle("hidden", !isExisting);
    if (els.erdFkNewColWrap) els.erdFkNewColWrap.classList.toggle("hidden", isExisting);
    if (els.erdFkSubmitBtn) {
        els.erdFkSubmitBtn.textContent = isExisting ? "Add Foreign Key" : "Add Column & Foreign Key";
    }
    setFkModalError("");
    updateFkModalDdlPreview();
}

function findMatchingUnlinkedColumn(sourceEnt, targetTableName, targetEnt, toColumn) {
    if (!sourceEnt || !targetTableName) return null;
    const candidateNames = new Set();
    const refCol = toColumn || (targetEnt?.primaryKeyColumns?.length === 1 ? targetEnt.primaryKeyColumns[0] : "id");
    candidateNames.add(suggestFkColumnName(targetTableName, refCol, []));
    const simpleLower = String(targetTableName).replace(/[^A-Za-z0-9]+/g, "_").toLowerCase();
    candidateNames.add(`${simpleLower}_${String(refCol || "id").toLowerCase()}`);
    candidateNames.add(`${toSnakeSingular(targetTableName)}_id`);
    return (sourceEnt.columns || []).find(
        c => !c.foreignKey && candidateNames.has(String(c.name || "").toLowerCase())
    ) || null;
}

export function openErdFkModal({
    datasourceId,
    model,
    fromTable = null,
    fromColumn = null,
    toTable = null,
    toColumn = null,
    preferredMode = null
} = {}) {
    if (!datasourceId || !model || !els.erdFkModal) return false;
    const editableTables = getEditableTableEntities(model);
    if (editableTables.length === 0) {
        showBanner("error", "No editable base tables available to add a foreign key constraint.");
        return false;
    }
    const baseTables = getBaseTableEntities(model);
    const baseTableNames = baseTables.map(e => e.name);

    const chosenSource = editableTables.find(e => e.name.toLowerCase() === String(fromTable || "").toLowerCase())?.name
        || editableTables[0].name;
    const sourceEnt = findEntityByName(model, chosenSource);
    const targetEnt = toTable ? findEntityByName(model, toTable) : null;
    const targetTable = targetEnt && String(targetEnt.tableType || "TABLE").toUpperCase() !== "VIEW"
        ? targetEnt.name
        : "";
    const targetPks = targetEnt && Array.isArray(targetEnt.primaryKeyColumns) ? targetEnt.primaryKeyColumns : [];

    let initialMode = preferredMode || "existing";
    let matchedLocalCol = fromColumn || null;
    if (!preferredMode && targetTable) {
        if (fromColumn) {
            initialMode = "existing";
        } else {
            const matched = findMatchingUnlinkedColumn(sourceEnt, targetTable, targetEnt, toColumn);
            if (matched) {
                matchedLocalCol = matched.name;
                initialMode = "existing";
            } else if (toColumn || targetPks.length === 1) {
                initialMode = "new-column";
            } else {
                initialMode = "existing";
            }
        }
    }

    if (els.erdFkSourceTable) {
        els.erdFkSourceTable.innerHTML = "";
        for (const ent of editableTables) {
            const opt = document.createElement("option");
            opt.value = ent.name;
            opt.textContent = ent.name;
            els.erdFkSourceTable.appendChild(opt);
        }
        els.erdFkSourceTable.value = chosenSource;
    }

    if (els.erdFkNewRefTable) {
        els.erdFkNewRefTable.innerHTML = "";
        const blank = document.createElement("option");
        blank.value = "";
        blank.textContent = "(Ref table…)";
        els.erdFkNewRefTable.appendChild(blank);
        for (const t of baseTableNames) {
            const opt = document.createElement("option");
            opt.value = t;
            opt.textContent = t;
            els.erdFkNewRefTable.appendChild(opt);
        }
        els.erdFkNewRefTable.value = targetTable || (baseTableNames[0] || "");
    }

    if (els.erdFkNewColType) {
        populateDatasheetTypeSelect(els.erdFkNewColType, "INTEGER");
    }
    if (els.erdFkNewColName) els.erdFkNewColName.value = "";
    if (els.erdFkNewColNullable) els.erdFkNewColNullable.checked = true;
    if (els.erdFkNewColDefault) els.erdFkNewColDefault.value = "";
    if (els.erdFkNewOnDelete) els.erdFkNewOnDelete.value = "NO ACTION";
    if (els.erdFkNewOnUpdate) els.erdFkNewOnUpdate.value = "NO ACTION";
    if (els.erdFkNewConstraintName) els.erdFkNewConstraintName.value = "";

    const defaults = {
        referencedTable: targetTable,
        columns: matchedLocalCol ? [matchedLocalCol] : [],
        referencedColumns: toColumn ? [toColumn] : (targetPks.length > 0 ? targetPks : []),
        onDelete: "NO ACTION",
        onUpdate: "NO ACTION"
    };

    if (els.erdFkExistingHost) {
        els.erdFkExistingHost.innerHTML = "";
    }
    const fkRow = createForeignKeyEditorRow({
        getDatasourceId: () => fkModalState?.datasourceId || datasourceId,
        getLocalColumns: () => {
            const src = els.erdFkSourceTable?.value || chosenSource;
            const ent = findEntityByName(fkModalState?.model || model, src);
            return (ent?.columns || []).map(c => c.name);
        },
        getRefTables: () => getBaseTableEntities(fkModalState?.model || model).map(e => e.name),
        defaults,
        removable: false,
        nameInputId: "erd-fk-existing-name"
    });
    fkRow.addEventListener("input", () => updateFkModalDdlPreview());
    fkRow.addEventListener("change", () => updateFkModalDdlPreview());
    els.erdFkExistingHost?.appendChild(fkRow);

    fkModalState = {
        datasourceId,
        model,
        mode: initialMode,
        fkRow,
        userEditedNewColName: false,
        userEditedNewColType: false
    };

    populateNewRefColumns(els.erdFkNewRefTable?.value || "", toColumn || null);
    applyNewColSuggestions();
    setFkModalMode(initialMode, { carryOver: false });
    if (els.erdFkModalTitle) {
        els.erdFkModalTitle.textContent = targetTable
            ? `Add Foreign Key · ${chosenSource} → ${targetTable}`
            : `Add Foreign Key · ${datasourceId}`;
    }
    els.erdFkModal.classList.remove("hidden");
    if (initialMode === "new-column") {
        els.erdFkNewColName?.focus();
        els.erdFkNewColName?.select();
    } else {
        els.erdFkSourceTable?.focus();
    }
    return true;
}

export function closeErdFkModal() {
    fkModalState = null;
    if (els.erdFkModal) {
        els.erdFkModal.classList.add("hidden");
    }
    if (els.erdFkExistingHost) {
        els.erdFkExistingHost.innerHTML = "";
    }
    setFkModalError("");
}

export async function submitErdFkModal() {
    if (!fkModalState) return;
    const { datasourceId, mode, fkRow } = fkModalState;
    const sourceTable = els.erdFkSourceTable?.value || "";
    setFkModalError("");
    if (!sourceTable) {
        setFkModalError("Select a child (referencing) table.");
        return;
    }

    if (mode === "new-column") {
        const colName = (els.erdFkNewColName?.value || "").trim();
        const datasheetType = els.erdFkNewColType?.value || "INTEGER";
        const nullable = Boolean(els.erdFkNewColNullable?.checked);
        const defaultValue = (els.erdFkNewColDefault?.value || "").trim();
        const refTable = els.erdFkNewRefTable?.value || "";
        const refCol = els.erdFkNewRefCol?.value || "";
        const fkName = (els.erdFkNewConstraintName?.value || "").trim() || null;
        const onDelete = els.erdFkNewOnDelete?.value || "NO ACTION";
        const onUpdate = els.erdFkNewOnUpdate?.value || "NO ACTION";

        if (!colName) {
            setFkModalError("New FK column name is required.");
            return;
        }
        if (!nullable && !defaultValue) {
            setFkModalError("A default value is required when adding a NOT NULL column.");
            return;
        }
        if (!refTable || !refCol) {
            setFkModalError("Select a referenced parent table and column.");
            return;
        }

        await runWithRenameLiveGuard(async () => {
            const res = await apiJson(
                `/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(sourceTable)}/columns`,
                {
                    method: "POST",
                    body: JSON.stringify({
                        name: colName,
                        datasheetType,
                        nullable,
                        defaultValue: defaultValue || null,
                        foreignKey: {
                            name: fkName,
                            columns: [colName],
                            referencedTable: refTable,
                            referencedColumns: [refCol],
                            onDelete,
                            onUpdate
                        }
                    }),
                    actionLabel: `Add FK column '${sourceTable}.${colName}' → ${refTable}`,
                    retryFn: () => submitErdFkModal(),
                    isMutation: true
                }
            );
            if (!res.ok) {
                setFkModalError(res.data?.error || `Add FK column failed (${res.status})`);
                return;
            }
            closeErdFkModal();
            await appActions.loadCellInfo?.({ autoOpenDefault: false, refreshErd: false });
            await appActions.refreshActiveErdView?.({
                preserveView: true,
                selectRelMatch: { fromTable: sourceTable, toTable: refTable, fromColumns: [colName] }
            });
            showBanner("ok", `Added column '${sourceTable}.${colName}' with foreign key → ${refTable}(${refCol}).`);
        });
        return;
    }

    const parsed = readForeignKeyEditorRow(fkRow);
    if (!parsed.ok) {
        setFkModalError(parsed.error);
        return;
    }
    if (parsed.empty || !parsed.value) {
        setFkModalError("Local column(s) and referenced table are required.");
        return;
    }

    await runWithRenameLiveGuard(async () => {
        const res = await apiJson(
            `/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(sourceTable)}/foreign-keys`,
            {
                method: "POST",
                body: JSON.stringify(parsed.value),
                actionLabel: `Add FK on ${sourceTable} → ${parsed.value.referencedTable}`,
                retryFn: () => submitErdFkModal(),
                isMutation: true
            }
        );
        if (!res.ok) {
            setFkModalError(res.data?.error || `Add foreign key failed (${res.status})`);
            return;
        }
        closeErdFkModal();
        await appActions.loadCellInfo?.({ autoOpenDefault: false, refreshErd: false });
        await appActions.refreshActiveErdView?.({
            preserveView: true,
            selectRelMatch: {
                fromTable: sourceTable,
                toTable: parsed.value.referencedTable,
                fromColumns: parsed.value.columns
            }
        });
        showBanner("ok", `Added foreign key on ${sourceTable}(${parsed.value.columns.join(", ")}) → ${parsed.value.referencedTable}.`);
    });
}

export async function dropErdForeignKey(datasourceId, rel) {
    if (!datasourceId || !rel?.fromTable || !rel?.constraintName) return false;
    const prompt = `Drop foreign key constraint '${rel.constraintName}' on '${rel.fromTable}' → '${rel.toTable}'?`;
    if (!confirmDestructiveAction(prompt)) {
        return false;
    }
    let ok = false;
    await runWithRenameLiveGuard(async () => {
        const res = await apiJson(
            `/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(rel.fromTable)}/foreign-keys/${encodeURIComponent(rel.constraintName)}`,
            {
                method: "DELETE",
                actionLabel: `Drop FK '${rel.constraintName}' from ${rel.fromTable}`,
                retryFn: () => dropErdForeignKey(datasourceId, rel),
                isMutation: true
            }
        );
        if (!res.ok) {
            showBanner("error", res.data?.error || `Drop foreign key failed (${res.status})`);
            return;
        }
        ok = true;
        await appActions.loadCellInfo?.({ autoOpenDefault: false, refreshErd: false });
        await appActions.refreshActiveErdView?.({ preserveView: true });
        showBanner("ok", `Dropped foreign key '${rel.constraintName}' from ${rel.fromTable}.`);
    });
    return ok;
}

export function wireErdEditorModalEvents() {
    els.erdFkModalClose?.addEventListener("click", () => closeErdFkModal());
    els.erdFkModeExistingBtn?.addEventListener("click", () => setFkModalMode("existing"));
    els.erdFkModeNewColBtn?.addEventListener("click", () => setFkModalMode("new-column"));
    els.erdFkSourceTable?.addEventListener("change", () => {
        if (!fkModalState) return;
        fkModalState.fkRow?._refreshLocalSelects?.();
        applyNewColSuggestions();
        updateFkModalDdlPreview();
    });
    els.erdFkNewRefTable?.addEventListener("change", () => {
        if (!fkModalState) return;
        populateNewRefColumns(els.erdFkNewRefTable.value, null);
        applyNewColSuggestions();
        updateFkModalDdlPreview();
    });
    els.erdFkNewRefCol?.addEventListener("change", () => {
        if (!fkModalState) return;
        applyNewColSuggestions();
        updateFkModalDdlPreview();
    });
    els.erdFkNewColName?.addEventListener("input", () => {
        if (fkModalState) fkModalState.userEditedNewColName = true;
        updateFkModalDdlPreview();
    });
    els.erdFkNewColType?.addEventListener("change", () => {
        if (fkModalState) fkModalState.userEditedNewColType = true;
        updateFkModalDdlPreview();
    });
    els.erdFkNewColNullable?.addEventListener("change", () => updateFkModalDdlPreview());
    els.erdFkNewColDefault?.addEventListener("input", () => updateFkModalDdlPreview());
    els.erdFkNewOnDelete?.addEventListener("change", () => updateFkModalDdlPreview());
    els.erdFkNewOnUpdate?.addEventListener("change", () => updateFkModalDdlPreview());
    els.erdFkNewConstraintName?.addEventListener("input", () => updateFkModalDdlPreview());
    els.erdFkSubmitBtn?.addEventListener("click", () => void submitErdFkModal());
    for (const inp of [els.erdFkNewColName, els.erdFkNewColDefault, els.erdFkNewConstraintName]) {
        inp?.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                e.preventDefault();
                void submitErdFkModal();
            }
        });
    }
}
