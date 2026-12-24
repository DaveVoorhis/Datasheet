import { actions as appActions } from "./actions.js";
import { apiJson, fetchTablesForDatasource } from "./api.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { collectAllDatasources } from "../shared/datasource-meta.js";
import { state } from "./state.js";
import { clearWorkspaceGrid, loadCellInfo } from "./sidebar.js";
import {
    confirmDestructiveAction,
    copyText,
    escapeHtml,
    formatApiErrorMessage,
    showBanner
} from "./utils.js";
import { openDerivedTable, openFileTable, openSqlTable, reloadActiveViewRows } from "./views-loader.js";

const migratorState = {
    scope: "DATABASE",        // "DATABASE" | "TABLE"
    mode: "COPY",             // "COPY" | "MIGRATE"
    targetKind: "SQL_TABLE",  // "SQL_TABLE" | "NEW_SQL_DATABASE" | "FILE_DATASOURCE" | "SQL_VIEW" | "DATASHEET_VIEW"
    sourceDs: "",
    targetDs: "",
    sourceTable: "",
    targetTable: "",
    selectedTables: new Set(),
    sourceTablesCache: new Map(), // dsId -> string[]
    ifTableExists: "FAIL",
    copyData: true,
    includeForeignKeys: true,
    includeIndexes: true,
    includeSqlViews: false,
    copyMetadata: true,
    updateReferences: true,
    sourceAction: "KEEP",
    batchSize: 500,
    sourceParams: {},
    columnOverrides: new Map(), // sourceColumnLower -> { sourceColumn, targetName, datasheetType, nullable, primaryKey }
    lastPlan: null,
    lastResult: null,
    planSeq: 0,
    planTimer: null,
    executing: false
};

function getSqlDatasources() {
    return Array.isArray(state.cellInfo?.datasources) ? state.cellInfo.datasources : [];
}

function getAllSourceDatasources() {
    return collectAllDatasources(state.cellInfo, {
        includeGit: true,
        includeSystemChildren: false
    });
}

function isSqlDatasource(dsId) {
    return getSqlDatasources().some(d => String(d.id || "").toLowerCase() === String(dsId || "").toLowerCase());
}

function getCachedTablesForDatasource(dsId) {
    if (!dsId) return [];
    const sqlDs = getSqlDatasources().find(d => String(d.id || "").toLowerCase() === String(dsId).toLowerCase());
    if (sqlDs && Array.isArray(sqlDs.tables)) return sqlDs.tables;
    const entry = getAllSourceDatasources().find(d => String(d.id || "").toLowerCase() === String(dsId).toLowerCase());
    if (entry && Array.isArray(entry.tables) && entry.tables.length > 0) return entry.tables;
    return migratorState.sourceTablesCache.get(String(dsId).toLowerCase()) || [];
}

async function ensureTablesForDatasource(dsId) {
    if (!dsId) return [];
    const cached = getCachedTablesForDatasource(dsId);
    if (cached.length > 0 && isSqlDatasource(dsId)) return cached;
    const fetched = await fetchTablesForDatasource(dsId);
    if (Array.isArray(fetched)) {
        migratorState.sourceTablesCache.set(String(dsId).toLowerCase(), fetched);
        return fetched;
    }
    return cached;
}

function isDatasourceReadOnly(dsId) {
    const ds = getSqlDatasources().find(d => String(d.id || "").toLowerCase() === String(dsId || "").toLowerCase());
    return Boolean(ds?.readOnly);
}

function pickDefaultTarget(sourceDs) {
    const dbs = getSqlDatasources();
    const otherWritable = dbs.find(d => !d.readOnly && d.id !== sourceDs);
    if (otherWritable) return otherWritable.id;
    const otherAny = dbs.find(d => d.id !== sourceDs);
    if (otherAny) return otherAny.id;
    return "";
}

function setStatus(msg = "", kind = "") {
    if (!els.migratorStatus) return;
    els.migratorStatus.textContent = msg;
    els.migratorStatus.className = "migrator-status" + (kind ? ` is-${kind}` : "");
}

function setExecuteButtonLabel() {
    if (!els.migratorExecuteBtn) return;
    if (migratorState.executing) {
        els.migratorExecuteBtn.textContent = migratorState.mode === "MIGRATE" ? "Migrating…" : "Copying…";
        els.migratorExecuteBtn.disabled = true;
        return;
    }
    const verb = migratorState.mode === "MIGRATE" ? "Migrate" : "Copy";
    let noun;
    switch (migratorState.targetKind) {
        case "NEW_SQL_DATABASE": noun = "to New DB"; break;
        case "FILE_DATASOURCE": noun = "to File"; break;
        case "SQL_VIEW": noun = "to SQL View"; break;
        case "DATASHEET_VIEW": noun = "to Datasheet View"; break;
        default: noun = migratorState.scope === "TABLE" ? "Table" : "Database"; break;
    }
    els.migratorExecuteBtn.textContent = `${verb} ${noun}`;
    const canExec = Boolean(migratorState.lastPlan && migratorState.lastPlan.canExecute && !migratorState.executing);
    els.migratorExecuteBtn.disabled = !canExec;
}

function renderSourceParamsUi() {
    if (!els.migratorSourceParamsWrap || !els.migratorSourceParamsList) return;
    const isDerived = String(migratorState.sourceDs || "").toLowerCase() === "views";
    const viewDef = isDerived
        ? (state.cellInfo?.derivedDatasources || []).find(
            d => String(d.id || "").toLowerCase() === String(migratorState.sourceTable || "").toLowerCase()
        )
        : null;
    const params = Array.isArray(viewDef?.parameters) ? viewDef.parameters : [];
    if (!isDerived || params.length === 0) {
        els.migratorSourceParamsWrap.classList.add("hidden");
        els.migratorSourceParamsList.innerHTML = "";
        return;
    }
    els.migratorSourceParamsWrap.classList.remove("hidden");
    els.migratorSourceParamsList.innerHTML = "";
    for (const p of params) {
        const row = document.createElement("label");
        row.className = "form-field";
        const span = document.createElement("span");
        span.textContent = `${p.label || p.name} (${p.type || "STRING"}${p.required === false ? ", opt" : ""})`;
        const inp = document.createElement("input");
        inp.type = "text";
        inp.dataset.paramName = p.name;
        inp.value = migratorState.sourceParams[p.name] ?? p.defaultValue ?? "";
        inp.placeholder = p.defaultValue ? `Default: ${p.defaultValue}` : `Enter ${p.name}`;
        inp.addEventListener("input", () => {
            migratorState.sourceParams[p.name] = inp.value;
            schedulePlan();
        });
        row.append(span, inp);
        els.migratorSourceParamsList.appendChild(row);
    }
}

function renderScopeAndModeUi() {
    const kind = migratorState.targetKind || "SQL_TABLE";
    if (kind === "SQL_VIEW" || kind === "DATASHEET_VIEW") {
        migratorState.scope = "TABLE";
    }
    const isTable = migratorState.scope === "TABLE";
    const isMigrate = migratorState.mode === "MIGRATE";
    const needsExistingSqlTarget = kind === "SQL_TABLE" || kind === "SQL_VIEW";
    const isNewDb = kind === "NEW_SQL_DATABASE";
    const isNewFile = kind === "FILE_DATASOURCE";
    const isNewView = kind === "DATASHEET_VIEW";
    const isSqlTarget = kind === "SQL_TABLE" || kind === "NEW_SQL_DATABASE";

    if (els.migratorScopeDbBtn) {
        els.migratorScopeDbBtn.classList.toggle("active", !isTable);
        els.migratorScopeDbBtn.setAttribute("aria-pressed", String(!isTable));
        els.migratorScopeDbBtn.disabled = (kind === "SQL_VIEW" || kind === "DATASHEET_VIEW");
    }
    if (els.migratorScopeTableBtn) {
        els.migratorScopeTableBtn.classList.toggle("active", isTable);
        els.migratorScopeTableBtn.setAttribute("aria-pressed", String(isTable));
    }
    if (els.migratorModeCopyBtn) {
        els.migratorModeCopyBtn.classList.toggle("active", !isMigrate);
        els.migratorModeCopyBtn.setAttribute("aria-pressed", String(!isMigrate));
    }
    if (els.migratorModeMigrateBtn) {
        els.migratorModeMigrateBtn.classList.toggle("active", isMigrate);
        els.migratorModeMigrateBtn.setAttribute("aria-pressed", String(isMigrate));
    }
    if (els.migratorTargetKind) {
        els.migratorTargetKind.value = kind;
    }
    if (els.migratorTargetDsWrap) els.migratorTargetDsWrap.classList.toggle("hidden", !needsExistingSqlTarget);
    if (els.migratorNewDbFields) els.migratorNewDbFields.classList.toggle("hidden", !isNewDb);
    if (els.migratorNewFileFields) els.migratorNewFileFields.classList.toggle("hidden", !isNewFile);
    if (els.migratorNewViewFields) els.migratorNewViewFields.classList.toggle("hidden", !isNewView);
    if (els.migratorIncludeSqlViews) {
        const lbl = els.migratorIncludeSqlViews.closest("label");
        if (lbl) lbl.classList.toggle("hidden", !(isSqlTarget && !isTable));
    }
    if (els.migratorModeHint) {
        els.migratorModeHint.textContent = isMigrate
            ? "Migrates via Liquibase, optionally rewrites Datasheet references, and can drop/disconnect the source."
            : "Creates target objects (tables/views via Liquibase) while leaving the source untouched.";
    }
    if (els.migratorTitle) {
        els.migratorTitle.textContent = isTable
            ? `Table / Object Migrator${migratorState.sourceDs && migratorState.sourceTable ? ` · ${migratorState.sourceDs}.${migratorState.sourceTable}` : ""}`
            : `Database Migrator${migratorState.sourceDs ? ` · ${migratorState.sourceDs}` : ""}`;
    }
    if (els.migratorTableFields) els.migratorTableFields.classList.toggle("hidden", !isTable);
    if (els.migratorDbTablesWrap) els.migratorDbTablesWrap.classList.toggle("hidden", isTable);
    if (els.migratorMigrateOptions) els.migratorMigrateOptions.classList.toggle("hidden", !isMigrate);
    if (els.migratorColOverridesWrap) {
        els.migratorColOverridesWrap.classList.toggle("hidden", !(isTable && (isSqlTarget || isNewFile)));
    }

    if (els.migratorSourceAction) {
        const disconnectOpts = els.migratorSourceAction.querySelectorAll("option[data-db-only='true']");
        disconnectOpts.forEach(opt => {
            opt.disabled = isTable;
        });
        if (isTable && (migratorState.sourceAction === "DISCONNECT_SOURCE" || migratorState.sourceAction === "DROP_TABLES_AND_DISCONNECT")) {
            migratorState.sourceAction = "DROP_TABLES";
            els.migratorSourceAction.value = "DROP_TABLES";
        }
    }
    renderSourceParamsUi();
    setExecuteButtonLabel();
}

function populateDatasourceSelects() {
    const allSources = getAllSourceDatasources();
    const sqlDbs = getSqlDatasources();
    if (els.migratorSourceDs) {
        els.migratorSourceDs.innerHTML = "";
        for (const src of allSources) {
            const opt = document.createElement("option");
            opt.value = src.id;
            opt.textContent = src.label || src.id;
            els.migratorSourceDs.appendChild(opt);
        }
        if (migratorState.sourceDs && allSources.some(d => d.id.toLowerCase() === migratorState.sourceDs.toLowerCase())) {
            const match = allSources.find(d => d.id.toLowerCase() === migratorState.sourceDs.toLowerCase());
            migratorState.sourceDs = match.id;
            els.migratorSourceDs.value = match.id;
        } else if (sqlDbs.length > 0) {
            migratorState.sourceDs = sqlDbs[0].id;
            els.migratorSourceDs.value = sqlDbs[0].id;
        } else if (allSources.length > 0) {
            migratorState.sourceDs = allSources[0].id;
            els.migratorSourceDs.value = allSources[0].id;
        }
    }
    if (els.migratorTargetDs) {
        els.migratorTargetDs.innerHTML = "";
        const emptyOpt = document.createElement("option");
        emptyOpt.value = "";
        emptyOpt.textContent = sqlDbs.length > 0 ? "(Select target database…)" : "(No SQL databases connected)";
        els.migratorTargetDs.appendChild(emptyOpt);
        for (const ds of sqlDbs) {
            const opt = document.createElement("option");
            opt.value = ds.id;
            opt.textContent = `${ds.id} (${ds.databaseProduct || "SQL"}${ds.readOnly ? " · RO" : ""})`;
            els.migratorTargetDs.appendChild(opt);
        }
        if (migratorState.targetDs && sqlDbs.some(d => d.id === migratorState.targetDs)) {
            els.migratorTargetDs.value = migratorState.targetDs;
        } else {
            els.migratorTargetDs.value = "";
        }
    }
}

function populateSourceTableSelect() {
    const tables = getCachedTablesForDatasource(migratorState.sourceDs);
    if (els.migratorSourceTable) {
        els.migratorSourceTable.innerHTML = "";
        for (const t of tables) {
            const opt = document.createElement("option");
            opt.value = t;
            opt.textContent = t;
            els.migratorSourceTable.appendChild(opt);
        }
        if (migratorState.sourceTable && tables.some(t => t.toLowerCase() === migratorState.sourceTable.toLowerCase())) {
            const match = tables.find(t => t.toLowerCase() === migratorState.sourceTable.toLowerCase());
            migratorState.sourceTable = match;
            els.migratorSourceTable.value = match;
        } else if (tables.length > 0) {
            migratorState.sourceTable = tables[0];
            els.migratorSourceTable.value = tables[0];
            if (!migratorState.targetTable) {
                migratorState.targetTable = tables[0];
            }
        } else {
            migratorState.sourceTable = "";
        }
    }
    if (els.migratorTargetTable && document.activeElement !== els.migratorTargetTable) {
        els.migratorTargetTable.value = migratorState.targetTable || migratorState.sourceTable || "";
    }
}

function renderDbTablesPicker() {
    if (!els.migratorDbTablesList) return;
    const tables = getCachedTablesForDatasource(migratorState.sourceDs);
    els.migratorDbTablesList.innerHTML = "";

    if (tables.length === 0) {
        const empty = document.createElement("div");
        empty.className = "form-hint";
        empty.textContent = "No tables found in the selected source datastore.";
        els.migratorDbTablesList.appendChild(empty);
    } else {
        for (const tbl of tables) {
            const label = document.createElement("label");
            label.className = "form-check migrator-table-choice";
            const cb = document.createElement("input");
            cb.type = "checkbox";
            cb.value = tbl;
            cb.checked = migratorState.selectedTables.has(tbl);
            cb.addEventListener("change", () => {
                if (cb.checked) migratorState.selectedTables.add(tbl);
                else migratorState.selectedTables.delete(tbl);
                updateTablesCountBadge();
                schedulePlan();
            });
            const span = document.createElement("span");
            span.textContent = tbl;
            label.append(cb, span);
            els.migratorDbTablesList.appendChild(label);
        }
    }
    updateTablesCountBadge();
}

function updateTablesCountBadge() {
    if (!els.migratorTablesCount) return;
    const tables = getCachedTablesForDatasource(migratorState.sourceDs);
    els.migratorTablesCount.textContent = `${migratorState.selectedTables.size} / ${tables.length} selected`;
}

function renderColumnOverridesEditor(columns) {
    if (!els.migratorColOverridesBody) return;
    els.migratorColOverridesBody.innerHTML = "";
    const types = ["STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "UUID", "JSON", "BINARY"];
    for (const col of columns || []) {
        const key = String(col.name || "").toLowerCase();
        const existing = migratorState.columnOverrides.get(key) || {
            sourceColumn: col.name,
            targetName: col.name,
            datasheetType: col.datasheetType || "STRING",
            nullable: Boolean(col.nullable),
            primaryKey: Boolean(col.primaryKey)
        };
        const tr = document.createElement("tr");
        const srcTd = document.createElement("td");
        srcTd.className = "is-code";
        srcTd.textContent = col.name;

        const nameTd = document.createElement("td");
        const nameInp = document.createElement("input");
        nameInp.type = "text";
        nameInp.value = existing.targetName;
        nameInp.addEventListener("input", () => {
            existing.targetName = nameInp.value.trim() || col.name;
            migratorState.columnOverrides.set(key, existing);
            schedulePlan();
        });
        nameTd.appendChild(nameInp);

        const typeTd = document.createElement("td");
        const typeSel = document.createElement("select");
        for (const t of types) {
            const opt = document.createElement("option");
            opt.value = t;
            opt.textContent = t;
            typeSel.appendChild(opt);
        }
        typeSel.value = types.includes(existing.datasheetType) ? existing.datasheetType : "STRING";
        typeSel.addEventListener("change", () => {
            existing.datasheetType = typeSel.value;
            migratorState.columnOverrides.set(key, existing);
            schedulePlan();
        });
        typeTd.appendChild(typeSel);

        const nullTd = document.createElement("td");
        const nullCb = document.createElement("input");
        nullCb.type = "checkbox";
        nullCb.checked = Boolean(existing.nullable);
        nullCb.addEventListener("change", () => {
            existing.nullable = nullCb.checked;
            migratorState.columnOverrides.set(key, existing);
            schedulePlan();
        });
        nullTd.appendChild(nullCb);

        const pkTd = document.createElement("td");
        const pkCb = document.createElement("input");
        pkCb.type = "checkbox";
        pkCb.checked = Boolean(existing.primaryKey);
        pkCb.addEventListener("change", () => {
            existing.primaryKey = pkCb.checked;
            if (pkCb.checked) {
                existing.nullable = false;
                nullCb.checked = false;
            }
            migratorState.columnOverrides.set(key, existing);
            schedulePlan();
        });
        pkTd.appendChild(pkCb);

        tr.append(srcTd, nameTd, typeTd, nullTd, pkTd);
        els.migratorColOverridesBody.appendChild(tr);
    }
}

function syncOptionInputsFromState() {
    if (els.migratorTargetKind) els.migratorTargetKind.value = migratorState.targetKind;
    if (els.migratorIfExists) els.migratorIfExists.value = migratorState.ifTableExists;
    if (els.migratorBatchSize) els.migratorBatchSize.value = String(migratorState.batchSize);
    if (els.migratorCopyData) els.migratorCopyData.checked = migratorState.copyData;
    if (els.migratorIncludeFks) els.migratorIncludeFks.checked = migratorState.includeForeignKeys;
    if (els.migratorIncludeIndexes) els.migratorIncludeIndexes.checked = migratorState.includeIndexes;
    if (els.migratorIncludeSqlViews) els.migratorIncludeSqlViews.checked = migratorState.includeSqlViews;
    if (els.migratorCopyMetadata) els.migratorCopyMetadata.checked = migratorState.copyMetadata;
    if (els.migratorUpdateRefs) els.migratorUpdateRefs.checked = migratorState.updateReferences;
    if (els.migratorSourceAction) els.migratorSourceAction.value = migratorState.sourceAction;
}

function readStateFromInputs() {
    if (els.migratorTargetKind) migratorState.targetKind = els.migratorTargetKind.value || "SQL_TABLE";
    if (els.migratorSourceDs) migratorState.sourceDs = els.migratorSourceDs.value || "";
    if (els.migratorTargetDs) migratorState.targetDs = els.migratorTargetDs.value || "";
    if (els.migratorSourceTable) migratorState.sourceTable = els.migratorSourceTable.value || "";
    if (els.migratorTargetTable) migratorState.targetTable = (els.migratorTargetTable.value || "").trim();
    if (els.migratorIfExists) migratorState.ifTableExists = els.migratorIfExists.value || "FAIL";
    if (els.migratorBatchSize) {
        const parsed = parseInt(els.migratorBatchSize.value, 10);
        migratorState.batchSize = Number.isFinite(parsed) ? Math.max(1, Math.min(5000, parsed)) : 500;
    }
    if (els.migratorCopyData) migratorState.copyData = Boolean(els.migratorCopyData.checked);
    if (els.migratorIncludeFks) migratorState.includeForeignKeys = Boolean(els.migratorIncludeFks.checked);
    if (els.migratorIncludeIndexes) migratorState.includeIndexes = Boolean(els.migratorIncludeIndexes.checked);
    if (els.migratorIncludeSqlViews) migratorState.includeSqlViews = Boolean(els.migratorIncludeSqlViews.checked);
    if (els.migratorCopyMetadata) migratorState.copyMetadata = Boolean(els.migratorCopyMetadata.checked);
    if (els.migratorUpdateRefs) migratorState.updateReferences = Boolean(els.migratorUpdateRefs.checked);
    if (els.migratorSourceAction) migratorState.sourceAction = els.migratorSourceAction.value || "KEEP";
}

function buildRequestPayload() {
    readStateFromInputs();
    const kind = migratorState.targetKind || "SQL_TABLE";
    const isTable = migratorState.scope === "TABLE";
    const isMigrate = migratorState.mode === "MIGRATE";
    /** @type {any} */
    const payload = {
        scope: migratorState.scope,
        mode: migratorState.mode,
        targetKind: kind,
        sourceDatasourceId: migratorState.sourceDs,
        ifTableExists: migratorState.ifTableExists,
        copyData: migratorState.copyData,
        includeForeignKeys: migratorState.includeForeignKeys,
        includeIndexes: migratorState.includeIndexes,
        includeSqlViews: migratorState.includeSqlViews,
        copyMetadata: migratorState.copyMetadata,
        batchSize: migratorState.batchSize
    };
    if (kind === "SQL_TABLE" || kind === "SQL_VIEW") {
        payload.targetDatasourceId = migratorState.targetDs;
    }
    if (kind === "NEW_SQL_DATABASE") {
        const dbId = (els.migratorNewDbId?.value || "").trim();
        payload.newSqlDatabase = {
            id: dbId,
            jdbcUrl: (els.migratorNewDbUrl?.value || "").trim() || null,
            username: (els.migratorNewDbUser?.value || "").trim() || null,
            password: els.migratorNewDbPass?.value || null
        };
    }
    if (kind === "FILE_DATASOURCE") {
        const fileId = (els.migratorNewFileId?.value || "").trim();
        payload.newFileTarget = {
            id: fileId,
            format: els.migratorNewFileFormat?.value || "CSV",
            filePath: (els.migratorNewFilePath?.value || "").trim() || null
        };
    }
    if (kind === "DATASHEET_VIEW") {
        const viewId = (els.migratorNewViewId?.value || "").trim() || migratorState.targetTable || migratorState.sourceTable;
        payload.newDatasheetView = {
            id: viewId,
            materialized: Boolean(els.migratorNewViewMaterialized?.checked),
            editable: Boolean(els.migratorNewViewEditable?.checked)
        };
        payload.targetTable = viewId;
    }
    if (isTable) {
        payload.sourceTable = migratorState.sourceTable;
        if (kind !== "DATASHEET_VIEW") {
            payload.targetTable = migratorState.targetTable || migratorState.sourceTable;
        }
        if (migratorState.columnOverrides.size > 0 && (kind === "SQL_TABLE" || kind === "NEW_SQL_DATABASE" || kind === "FILE_DATASOURCE")) {
            payload.columnOverrides = Array.from(migratorState.columnOverrides.values());
        }
    } else {
        payload.tables = Array.from(migratorState.selectedTables);
    }
    if (Object.keys(migratorState.sourceParams).length > 0) {
        /** @type {Record<string, string>} */
        const cleaned = {};
        for (const [k, v] of Object.entries(migratorState.sourceParams)) {
            if (v != null && String(v).trim() !== "") cleaned[k] = String(v);
        }
        if (Object.keys(cleaned).length > 0) payload.sourceParams = cleaned;
    }
    if (isMigrate) {
        payload.updateReferences = migratorState.updateReferences;
        payload.sourceAction = migratorState.sourceAction;
    }
    return payload;
}

function clearPlanPreview(message = "") {
    migratorState.lastPlan = null;
    if (els.migratorPlanSummary) {
        els.migratorPlanSummary.textContent = message || "Select source and target to preview the migration plan.";
    }
    if (els.migratorMessages) {
        els.migratorMessages.innerHTML = "";
        els.migratorMessages.classList.add("hidden");
    }
    if (els.migratorPlanTables) els.migratorPlanTables.innerHTML = "";
    if (els.migratorDdlPreview) els.migratorDdlPreview.textContent = "";
    setExecuteButtonLabel();
}

function renderPlan(plan) {
    migratorState.lastPlan = plan;
    if (els.migratorPlanSummary) {
        const dialectPart = `${plan.sourceProduct || plan.sourceDialect} (${plan.sourceDialect}) → ${plan.targetProduct || plan.targetDialect} (${plan.targetDialect})`;
        const countsParts = [];
        if (plan.totalTables > 0 || (plan.views || []).length === 0) {
            countsParts.push(`${plan.totalTables} table(s)`);
            countsParts.push(`${Number(plan.totalEstimatedRows || 0).toLocaleString()} row(s)`);
            countsParts.push(`${plan.totalForeignKeys || 0} FK(s)`);
            countsParts.push(`${plan.totalIndexes || 0} index(es)`);
        }
        if ((plan.views || []).length > 0) {
            countsParts.push(`${plan.views.length} view(s)`);
        }
        const summaryPrefix = plan.newObjectSummary ? `${plan.newObjectSummary} · ` : "";
        els.migratorPlanSummary.innerHTML = `<strong>${escapeHtml(dialectPart)}</strong><span class="migrator-summary-sep">·</span><span>${escapeHtml(summaryPrefix + countsParts.join(" · "))}</span>`;
    }

    if (els.migratorMessages) {
        els.migratorMessages.innerHTML = "";
        const errs = Array.isArray(plan.errors) ? plan.errors : [];
        const warns = Array.isArray(plan.warnings) ? plan.warnings : [];
        if (errs.length === 0 && warns.length === 0) {
            els.migratorMessages.classList.add("hidden");
        } else {
            els.migratorMessages.classList.remove("hidden");
            for (const err of errs) {
                const div = document.createElement("div");
                div.className = "migrator-msg is-error";
                div.textContent = `Blocked: ${err}`;
                els.migratorMessages.appendChild(div);
            }
            for (const w of warns) {
                const div = document.createElement("div");
                div.className = "migrator-msg is-warn";
                div.textContent = `Warning: ${w}`;
                els.migratorMessages.appendChild(div);
            }
        }
    }

    if (els.migratorPlanTables) {
        els.migratorPlanTables.innerHTML = "";
        const tables = Array.isArray(plan.tables) ? plan.tables : [];
        const views = Array.isArray(plan.views) ? plan.views : [];
        if (tables.length === 0 && views.length === 0) {
            const empty = document.createElement("div");
            empty.className = "form-hint";
            empty.textContent = "No objects in plan.";
            els.migratorPlanTables.appendChild(empty);
        } else {
            for (const tbl of tables) {
                const details = document.createElement("details");
                details.className = "migrator-table-card";
                const summary = document.createElement("summary");
                summary.className = "migrator-table-card-head";

                const actionClass = String(tbl.action || "").toLowerCase().replace(/_/g, "-");
                const renamed = tbl.sourceTable !== tbl.targetTable
                    ? `${tbl.sourceTable} → ${tbl.targetTable}`
                    : tbl.sourceTable;
                const includedFks = (tbl.foreignKeys || []).filter(f => f.included).length;
                const skippedFks = (tbl.foreignKeys || []).filter(f => !f.included).length;
                const fkText = skippedFks > 0
                    ? `${includedFks} FK (${skippedFks} skipped)`
                    : `${includedFks} FK`;

                summary.innerHTML = `
                    <span class="migrator-action-badge is-${escapeHtml(actionClass)}">${escapeHtml(tbl.action)}</span>
                    <span class="migrator-table-name">${escapeHtml(renamed)}</span>
                    <span class="migrator-table-meta">${Number(tbl.estimatedRows || 0).toLocaleString()} rows · ${(tbl.columns || []).length} cols · ${escapeHtml(fkText)} · ${(tbl.indexes || []).length} idx</span>
                `;
                details.appendChild(summary);

                const body = document.createElement("div");
                body.className = "migrator-table-card-body";
                if (tbl.note) {
                    const note = document.createElement("div");
                    note.className = "form-hint";
                    note.textContent = tbl.note;
                    body.appendChild(note);
                }

                const colTable = document.createElement("table");
                colTable.className = "migrator-col-table";
                colTable.innerHTML = `
                    <thead>
                        <tr><th>Column</th><th>Source Type</th><th>Target Type</th><th>Flags</th><th>Default</th></tr>
                    </thead>
                    <tbody></tbody>
                `;
                const tbody = colTable.querySelector("tbody");
                for (const col of tbl.columns || []) {
                    const flags = [];
                    if (col.primaryKey) flags.push("PK");
                    if (col.autoIncrement) flags.push("AI");
                    if (col.autoGeneratedUuid) flags.push("UUID");
                    if (!col.nullable) flags.push("NN");
                    const srcLabel = col.sourceNativeType
                        ? `${col.sourceNativeType} (${col.datasheetType})`
                        : col.datasheetType;
                    const tr = document.createElement("tr");
                    tr.innerHTML = `
                        <td class="is-code">${escapeHtml(col.name)}</td>
                        <td class="is-code">${escapeHtml(srcLabel)}</td>
                        <td class="is-code">${escapeHtml(col.targetSqlType)}</td>
                        <td>${escapeHtml(flags.join(", ") || "—")}</td>
                        <td class="is-code">${escapeHtml(col.targetDefault ?? "—")}</td>
                    `;
                    tbody.appendChild(tr);
                }
                body.appendChild(colTable);

                if ((tbl.foreignKeys || []).length > 0) {
                    const fkList = document.createElement("div");
                    fkList.className = "migrator-fk-list";
                    for (const fk of tbl.foreignKeys) {
                        const row = document.createElement("div");
                        row.className = fk.included ? "migrator-fk-item" : "migrator-fk-item is-skipped";
                        row.textContent = `${fk.included ? "FK" : "Skipped FK"} ${fk.name}: (${(fk.columns || []).join(", ")}) → ${fk.referencedTable}(${(fk.referencedColumns || []).join(", ")})`
                            + (fk.skipReason ? ` — ${fk.skipReason}` : "");
                        fkList.appendChild(row);
                    }
                    body.appendChild(fkList);
                }
                details.appendChild(body);
                els.migratorPlanTables.appendChild(details);
            }

            for (const v of views) {
                const row = document.createElement("div");
                row.className = "migrator-result-row";
                const actionClass = String(v.action || "").toLowerCase().replace(/_/g, "-");
                const renamed = v.viewName !== v.targetViewName ? `${v.viewName} → ${v.targetViewName}` : v.viewName;
                row.innerHTML = `
                    <span class="migrator-action-badge is-${escapeHtml(actionClass)}">${escapeHtml(v.action)}</span>
                    <span class="ds-badge view">VIEW</span>
                    <span class="migrator-table-name">${escapeHtml(renamed)}</span>
                    <span class="migrator-table-meta">${escapeHtml(v.note || "")}</span>
                `;
                els.migratorPlanTables.appendChild(row);
            }
        }
    }

    if (migratorState.scope === "TABLE" && (plan.tables || []).length === 1 && migratorState.columnOverrides.size === 0) {
        renderColumnOverridesEditor(plan.tables[0].columns || []);
    }

    if (els.migratorDdlPreview) {
        els.migratorDdlPreview.textContent = plan.ddlScript || "-- No DDL statements required.";
    }
    setStatus(plan.canExecute ? "Plan ready to execute." : "Resolve blocking error(s) before executing.", plan.canExecute ? "ok" : "error");
    setExecuteButtonLabel();
}

function renderResult(result) {
    migratorState.lastResult = result;
    if (!els.migratorResultSection) return;
    els.migratorResultSection.classList.remove("hidden");
    if (els.migratorResultSummary) {
        const refTotal = result.updatedReferences?.total || 0;
        const meta = result.metadataCopied || {};
        const metaTotal = (meta.customTypes || 0) + (meta.autoGeneratedColumns || 0) + (meta.lookups || 0);
        const lbCount = Array.isArray(result.liquibaseChangeSetIds) ? result.liquibaseChangeSetIds.length : 0;
        const parts = [`${result.status}`];
        if (result.tablesMigrated > 0 || result.tablesSkipped > 0) {
            parts.push(`${result.tablesMigrated} table(s) processed`);
            parts.push(`${result.tablesSkipped} skipped`);
            parts.push(`${Number(result.totalRowsCopied || 0).toLocaleString()} row(s) copied`);
            parts.push(`${result.foreignKeysCreated || 0} FK(s)`);
            parts.push(`${result.indexesCreated || 0} index(es)`);
            parts.push(`${metaTotal} metadata item(s)`);
        }
        if (result.viewsMigrated > 0) {
            parts.push(`${result.viewsMigrated} view(s) migrated`);
        }
        if (lbCount > 0) {
            parts.push(`${lbCount} Liquibase changeSet(s)`);
        }
        parts.push(`${result.durationMs || 0} ms`);
        if (result.mode === "MIGRATE") {
            parts.push(`${refTotal} reference(s) updated`);
            if (result.sourceTablesDropped > 0) {
                const noun = (result.targetKind === "SQL_VIEW" || result.targetKind === "DATASHEET_VIEW")
                    ? "view(s)"
                    : "table(s)";
                parts.push(`${result.sourceTablesDropped} source ${noun} dropped`);
            }
            if (result.sourceDisconnected) parts.push("source disconnected");
        }
        els.migratorResultSummary.textContent = parts.join(" · ");
    }
    if (els.migratorResultTables) {
        els.migratorResultTables.innerHTML = "";
        for (const t of result.tableResults || []) {
            const row = document.createElement("div");
            row.className = "migrator-result-row";
            const nameText = t.sourceTable !== t.targetTable ? `${t.sourceTable} → ${t.targetTable}` : t.sourceTable;
            row.innerHTML = `
                <span class="migrator-action-badge is-${escapeHtml(String(t.action || "").toLowerCase().replace(/_/g, "-"))}">${escapeHtml(t.action)}</span>
                <span class="migrator-table-name">${escapeHtml(nameText)}</span>
                <span class="migrator-table-meta">${Number(t.rowsCopied || 0).toLocaleString()} copied · ${Number(t.targetRowsAfter || 0).toLocaleString()} in target ${t.countVerified ? "✓" : "⚠"}${t.sourceDropped ? " · source dropped" : ""}</span>
            `;
            els.migratorResultTables.appendChild(row);
        }
        for (const v of result.viewResults || []) {
            const row = document.createElement("div");
            row.className = "migrator-result-row";
            const nameText = v.sourceView !== v.targetView ? `${v.sourceView} → ${v.targetView}` : v.sourceView;
            row.innerHTML = `
                <span class="migrator-action-badge is-${escapeHtml(String(v.action || "").toLowerCase().replace(/_/g, "-"))}">${escapeHtml(v.action)}</span>
                <span class="ds-badge view">VIEW</span>
                <span class="migrator-table-name">${escapeHtml(nameText)}</span>
                <span class="migrator-table-meta">${escapeHtml(v.note || "")}</span>
            `;
            els.migratorResultTables.appendChild(row);
        }
    }
    if (els.migratorOpenTargetBtn) {
        const firstProcessed = (result.tableResults || []).find(t => t.action !== "SKIP");
        const firstView = (result.viewResults || []).find(v => v.action !== "SKIP");
        els.migratorOpenTargetBtn.classList.toggle("hidden", !result.targetDatasourceId && !result.createdDatasourceId);
        if (result.targetKind === "DATASHEET_VIEW" && result.createdDatasourceId) {
            els.migratorOpenTargetBtn.textContent = `Open View ${result.createdDatasourceId}`;
        } else if (result.targetKind === "SQL_VIEW" && firstView) {
            els.migratorOpenTargetBtn.textContent = `Open ${result.targetDatasourceId}.${firstView.targetView}`;
        } else if (result.targetKind === "FILE_DATASOURCE" && result.createdDatasourceId) {
            els.migratorOpenTargetBtn.textContent = `Open ${result.createdDatasourceId}`;
        } else if (result.scope === "TABLE" && firstProcessed) {
            els.migratorOpenTargetBtn.textContent = `Open ${result.targetDatasourceId}.${firstProcessed.targetTable}`;
        } else {
            els.migratorOpenTargetBtn.textContent = `View ${result.targetDatasourceId} ERD`;
        }
    }
}

export async function runMigratorPlan() {
    if (migratorState.planTimer !== null) {
        window.clearTimeout(migratorState.planTimer);
        migratorState.planTimer = null;
    }
    readStateFromInputs();
    const kind = migratorState.targetKind || "SQL_TABLE";
    if (!migratorState.sourceDs) {
        clearPlanPreview("Select a source datastore.");
        return null;
    }
    if ((kind === "SQL_TABLE" || kind === "SQL_VIEW") && !migratorState.targetDs) {
        clearPlanPreview("Connect or select a target SQL database to preview the migration plan.");
        setStatus("No target database selected.", "");
        return null;
    }
    if (kind === "NEW_SQL_DATABASE" && !(els.migratorNewDbId?.value || "").trim()) {
        clearPlanPreview("Enter a name for the new SQL database.");
        return null;
    }
    if (kind === "FILE_DATASOURCE" && !(els.migratorNewFileId?.value || "").trim()) {
        clearPlanPreview("Enter an ID for the new file datasource.");
        return null;
    }
    if (migratorState.scope === "TABLE" && !migratorState.sourceTable) {
        clearPlanPreview("Select a source table or object.");
        return null;
    }
    if (migratorState.scope === "DATABASE" && migratorState.selectedTables.size === 0 && !migratorState.includeSqlViews) {
        clearPlanPreview("Select at least one table to copy or migrate.");
        setStatus("Select at least one table.", "");
        return null;
    }

    const seq = ++migratorState.planSeq;
    setStatus("Analyzing schemas and building plan…", "");
    const payload = buildRequestPayload();
    const res = await apiJson("/api/v1/migrator/plan", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: "Build migration plan",
        isMutation: false,
        skipDisconnectModal: true
    });
    if (seq !== migratorState.planSeq) return null;
    if (!res.ok) {
        clearPlanPreview(formatApiErrorMessage(res.data, res.status));
        setStatus(formatApiErrorMessage(res.data, res.status), "error");
        return null;
    }
    renderPlan(res.data);
    return res.data;
}

function schedulePlan() {
    if (migratorState.planTimer !== null) {
        window.clearTimeout(migratorState.planTimer);
    }
    migratorState.planSeq++;
    migratorState.lastPlan = null;
    setExecuteButtonLabel();
    setStatus("Updating plan…", "");
    migratorState.planTimer = window.setTimeout(() => {
        migratorState.planTimer = null;
        void runMigratorPlan();
    }, 180);
}

export async function executeMigration() {
    if (migratorState.executing) return;
    const plan = migratorState.lastPlan || await runMigratorPlan();
    if (!plan || !plan.canExecute) return;
    const payload = buildRequestPayload();

    const destructiveReasons = [];
    if (payload.ifTableExists === "REPLACE") {
        destructiveReasons.push("drop and replace existing target object(s)");
    } else if (payload.ifTableExists === "TRUNCATE_AND_LOAD") {
        destructiveReasons.push("delete existing rows in target table(s)");
    }
    if (payload.mode === "MIGRATE") {
        if (payload.sourceAction === "DROP_TABLES" || payload.sourceAction === "DROP_TABLES_AND_DISCONNECT") {
            destructiveReasons.push(`drop migrated object(s) from source '${payload.sourceDatasourceId}'`);
        }
        if (payload.sourceAction === "DISCONNECT_SOURCE" || payload.sourceAction === "DROP_TABLES_AND_DISCONNECT") {
            destructiveReasons.push(`disconnect source database '${payload.sourceDatasourceId}'`);
        }
    }
    if (destructiveReasons.length > 0) {
        const confirmed = confirmDestructiveAction(
            `This operation will ${destructiveReasons.join(" and ")}. Continue?`
        );
        if (!confirmed) return;
    }

    migratorState.executing = true;
    setExecuteButtonLabel();
    setStatus(payload.mode === "MIGRATE" ? "Migrating via Liquibase…" : "Copying data and schema…", "");

    const prevActiveView = state.activeView ? { ...state.activeView } : null;
    const res = await apiJson("/api/v1/migrator/execute", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `${payload.mode} ${payload.scope}`,
        isMutation: true
    });
    migratorState.executing = false;

    if (!res.ok) {
        setExecuteButtonLabel();
        const errText = formatApiErrorMessage(res.data, res.status);
        setStatus(errText, "error");
        showBanner("error", `Migration failed: ${errText}`);
        return;
    }

    const result = res.data;
    renderResult(result);
    const lbLen = Array.isArray(result.liquibaseChangeSetIds) ? result.liquibaseChangeSetIds.length : 0;
    setStatus(
        `${result.mode === "MIGRATE" ? "Migration" : "Copy"} finished (${result.tablesMigrated} table(s), ${result.viewsMigrated || 0} view(s), ${Number(result.totalRowsCopied || 0).toLocaleString()} row(s)${lbLen ? `, ${lbLen} Liquibase changeSet(s)` : ""}).`,
        "ok"
    );

    await loadCellInfo({ autoOpenDefault: false });

    if (prevActiveView && prevActiveView.kind === "sql" && prevActiveView.id.toLowerCase() === String(result.sourceDatasourceId || "").toLowerCase()) {
        if (result.sourceDisconnected) {
            clearWorkspaceGrid({ clearLastDisplayed: true, closePanels: false });
        } else if (result.sourceTablesDropped > 0) {
            const droppedSet = new Set(
                (result.tableResults || [])
                    .filter(t => t.sourceDropped)
                    .map(t => String(t.sourceTable || "").toLowerCase())
            );
            if (droppedSet.has(String(prevActiveView.table || "").toLowerCase())) {
                clearWorkspaceGrid({ clearLastDisplayed: true, closePanels: false });
            }
        }
    } else if (prevActiveView && prevActiveView.kind === "sql" && prevActiveView.id.toLowerCase() === String(result.targetDatasourceId || "").toLowerCase()) {
        await reloadActiveViewRows();
    }

    showBanner(
        result.warnings?.length ? "warn" : "ok",
        `${result.mode === "MIGRATE" ? "Migrated" : "Copied"} to '${result.createdDatasourceId || result.targetDatasourceId}' (${result.tablesMigrated} table(s), ${result.viewsMigrated || 0} view(s), ${Number(result.totalRowsCopied || 0).toLocaleString()} rows).`
    );
    setExecuteButtonLabel();
}

export async function openMigratorModal(options = {}) {
    const allSources = getAllSourceDatasources();
    const sqlDbs = getSqlDatasources();
    migratorState.scope = options.scope || (options.sourceTable ? "TABLE" : "DATABASE");
    migratorState.mode = options.mode || "COPY";
    migratorState.targetKind = options.targetKind || "SQL_TABLE";
    migratorState.sourceDs = options.sourceDatasourceId || sqlDbs[0]?.id || allSources[0]?.id || "";
    migratorState.sourceTable = options.sourceTable || "";
    migratorState.sourceParams = options.sourceParams ? { ...options.sourceParams } : {};
    migratorState.columnOverrides.clear();

    if (options.targetDatasourceId !== undefined) {
        migratorState.targetDs = options.targetDatasourceId || "";
    } else if (migratorState.targetKind === "SQL_TABLE") {
        migratorState.targetDs = migratorState.scope === "TABLE"
            ? (pickDefaultTarget(migratorState.sourceDs) || (isSqlDatasource(migratorState.sourceDs) ? migratorState.sourceDs : ""))
            : pickDefaultTarget(migratorState.sourceDs);
    } else {
        migratorState.targetDs = "";
    }

    if (options.targetTable !== undefined) {
        migratorState.targetTable = options.targetTable || "";
    } else if (migratorState.scope === "TABLE") {
        migratorState.targetTable = (migratorState.targetDs && migratorState.targetDs === migratorState.sourceDs && migratorState.sourceTable)
            ? `${migratorState.sourceTable}_copy`
            : (migratorState.sourceTable || "");
    } else {
        migratorState.targetTable = "";
    }

    migratorState.ifTableExists = options.ifTableExists || "FAIL";
    migratorState.copyData = true;
    migratorState.includeForeignKeys = true;
    migratorState.includeIndexes = true;
    migratorState.includeSqlViews = Boolean(options.includeSqlViews);
    migratorState.copyMetadata = true;
    migratorState.updateReferences = true;
    migratorState.sourceAction = "KEEP";
    migratorState.batchSize = 500;
    migratorState.lastPlan = null;
    migratorState.lastResult = null;
    if (els.migratorResultSection) els.migratorResultSection.classList.add("hidden");
    if (els.migratorNewViewId) els.migratorNewViewId.value = migratorState.targetTable || migratorState.sourceTable || "";
    if (els.migratorNewDbId) els.migratorNewDbId.value = "";
    if (els.migratorNewDbUrl) els.migratorNewDbUrl.value = "";
    if (els.migratorNewFileId) els.migratorNewFileId.value = "";
    if (els.migratorNewFilePath) els.migratorNewFilePath.value = "";
    if (els.migratorColOverridesBody) els.migratorColOverridesBody.innerHTML = "";

    const sourceTables = await ensureTablesForDatasource(migratorState.sourceDs);
    migratorState.selectedTables = migratorState.scope === "TABLE" && migratorState.sourceTable
        ? new Set([migratorState.sourceTable])
        : new Set(sourceTables);

    populateDatasourceSelects();
    populateSourceTableSelect();
    renderDbTablesPicker();
    syncOptionInputsFromState();
    renderScopeAndModeUi();
    clearPlanPreview();
    openWorkspacePanel(els.migratorPanel);

    const canAutoPlan = (migratorState.targetKind === "SQL_TABLE" || migratorState.targetKind === "SQL_VIEW")
        ? Boolean(migratorState.targetDs && (migratorState.scope !== "TABLE" || migratorState.sourceTable))
        : (migratorState.targetKind === "DATASHEET_VIEW" && Boolean(migratorState.sourceTable));
    if (canAutoPlan) {
        await runMigratorPlan();
    } else if (isDatasourceReadOnly(migratorState.sourceDs)) {
        setStatus("Connect a writable target SQL database or select another target kind.", "");
    }
}

export async function openDatabaseMigratorModal(sourceDsId) {
    return openMigratorModal({
        scope: "DATABASE",
        mode: "COPY",
        targetKind: "SQL_TABLE",
        sourceDatasourceId: sourceDsId
    });
}

export async function openTableMigratorModal(sourceDsId, sourceTableName) {
    return openMigratorModal({
        scope: "TABLE",
        mode: "COPY",
        targetKind: "SQL_TABLE",
        sourceDatasourceId: sourceDsId,
        sourceTable: sourceTableName
    });
}

export function syncMigratorUiFromCellInfo() {
    if (!els.migratorPanel || els.migratorPanel.classList.contains("hidden")) return;
    populateDatasourceSelects();
    populateSourceTableSelect();
    renderDbTablesPicker();
    renderScopeAndModeUi();
}

export function wireMigratorEvents() {
    if (!els.migratorPanel) return;

    if (els.migratorCloseBtn) {
        els.migratorCloseBtn.addEventListener("click", () => closeWorkspacePanel(els.migratorPanel));
    }
    if (els.migratorScopeDbBtn) {
        els.migratorScopeDbBtn.addEventListener("click", () => {
            if (migratorState.scope === "DATABASE") return;
            migratorState.scope = "DATABASE";
            const tables = getCachedTablesForDatasource(migratorState.sourceDs);
            if (migratorState.selectedTables.size === 0) migratorState.selectedTables = new Set(tables);
            renderDbTablesPicker();
            renderScopeAndModeUi();
            schedulePlan();
        });
    }
    if (els.migratorScopeTableBtn) {
        els.migratorScopeTableBtn.addEventListener("click", () => {
            if (migratorState.scope === "TABLE") return;
            migratorState.scope = "TABLE";
            populateSourceTableSelect();
            renderScopeAndModeUi();
            schedulePlan();
        });
    }
    if (els.migratorModeCopyBtn) {
        els.migratorModeCopyBtn.addEventListener("click", () => {
            migratorState.mode = "COPY";
            migratorState.sourceAction = "KEEP";
            if (els.migratorSourceAction) els.migratorSourceAction.value = "KEEP";
            renderScopeAndModeUi();
            schedulePlan();
        });
    }
    if (els.migratorModeMigrateBtn) {
        els.migratorModeMigrateBtn.addEventListener("click", () => {
            migratorState.mode = "MIGRATE";
            renderScopeAndModeUi();
            schedulePlan();
        });
    }
    if (els.migratorTargetKind) {
        els.migratorTargetKind.addEventListener("change", () => {
            migratorState.targetKind = els.migratorTargetKind.value || "SQL_TABLE";
            migratorState.columnOverrides.clear();
            if (migratorState.targetKind === "SQL_VIEW" || migratorState.targetKind === "DATASHEET_VIEW") {
                migratorState.scope = "TABLE";
            }
            if (migratorState.targetKind === "DATASHEET_VIEW" && els.migratorNewViewId && !els.migratorNewViewId.value) {
                els.migratorNewViewId.value = migratorState.targetTable || migratorState.sourceTable || "";
            }
            renderScopeAndModeUi();
            schedulePlan();
        });
    }
    if (els.migratorSourceDs) {
        els.migratorSourceDs.addEventListener("change", async () => {
            migratorState.sourceDs = els.migratorSourceDs.value || "";
            migratorState.columnOverrides.clear();
            migratorState.sourceParams = {};
            const tables = await ensureTablesForDatasource(migratorState.sourceDs);
            migratorState.selectedTables = new Set(tables);
            migratorState.sourceTable = tables[0] || "";
            migratorState.targetTable = migratorState.sourceTable;
            if (!migratorState.targetDs || (migratorState.scope === "DATABASE" && migratorState.targetDs === migratorState.sourceDs)) {
                migratorState.targetDs = pickDefaultTarget(migratorState.sourceDs);
                if (els.migratorTargetDs) els.migratorTargetDs.value = migratorState.targetDs;
            }
            populateSourceTableSelect();
            renderDbTablesPicker();
            renderScopeAndModeUi();
            schedulePlan();
        });
    }
    if (els.migratorTargetDs) {
        els.migratorTargetDs.addEventListener("change", () => {
            migratorState.targetDs = els.migratorTargetDs.value || "";
            if (migratorState.scope === "TABLE" && migratorState.targetDs === migratorState.sourceDs
                && migratorState.targetTable === migratorState.sourceTable && migratorState.sourceTable) {
                migratorState.targetTable = `${migratorState.sourceTable}_copy`;
                if (els.migratorTargetTable) els.migratorTargetTable.value = migratorState.targetTable;
            }
            schedulePlan();
        });
    }
    if (els.migratorConnectTargetBtn) {
        els.migratorConnectTargetBtn.addEventListener("click", () => appActions.openConnectSqlModal?.());
    }
    if (els.migratorSourceTable) {
        els.migratorSourceTable.addEventListener("change", () => {
            const prevSrc = migratorState.sourceTable;
            migratorState.sourceTable = els.migratorSourceTable.value || "";
            migratorState.columnOverrides.clear();
            migratorState.sourceParams = {};
            if (!migratorState.targetTable || migratorState.targetTable === prevSrc || migratorState.targetTable === `${prevSrc}_copy`) {
                migratorState.targetTable = migratorState.targetDs === migratorState.sourceDs
                    ? `${migratorState.sourceTable}_copy`
                    : migratorState.sourceTable;
                if (els.migratorTargetTable) els.migratorTargetTable.value = migratorState.targetTable;
            }
            renderScopeAndModeUi();
            schedulePlan();
        });
    }
    if (els.migratorTargetTable) {
        els.migratorTargetTable.addEventListener("input", () => {
            migratorState.targetTable = (els.migratorTargetTable.value || "").trim();
            schedulePlan();
        });
    }
    if (els.migratorSelectAllBtn) {
        els.migratorSelectAllBtn.addEventListener("click", () => {
            migratorState.selectedTables = new Set(getCachedTablesForDatasource(migratorState.sourceDs));
            renderDbTablesPicker();
            schedulePlan();
        });
    }
    if (els.migratorSelectNoneBtn) {
        els.migratorSelectNoneBtn.addEventListener("click", () => {
            migratorState.selectedTables.clear();
            renderDbTablesPicker();
            schedulePlan();
        });
    }

    for (const inputEl of [
        els.migratorIfExists,
        els.migratorBatchSize,
        els.migratorCopyData,
        els.migratorIncludeFks,
        els.migratorIncludeIndexes,
        els.migratorIncludeSqlViews,
        els.migratorCopyMetadata,
        els.migratorUpdateRefs,
        els.migratorSourceAction,
        els.migratorNewFileFormat,
        els.migratorNewViewMaterialized,
        els.migratorNewViewEditable
    ]) {
        if (inputEl) inputEl.addEventListener("change", () => schedulePlan());
    }
    for (const inputEl of [
        els.migratorNewDbId,
        els.migratorNewDbUrl,
        els.migratorNewFileId,
        els.migratorNewFilePath,
        els.migratorNewViewId
    ]) {
        if (inputEl) inputEl.addEventListener("input", () => schedulePlan());
    }

    if (els.migratorCopyDdlBtn) {
        els.migratorCopyDdlBtn.addEventListener("click", async (e) => {
            e.preventDefault();
            e.stopPropagation();
            const ddl = els.migratorDdlPreview?.textContent || "";
            if (!ddl) return;
            await copyText(ddl);
            els.migratorCopyDdlBtn.textContent = "Copied";
            window.setTimeout(() => {
                if (els.migratorCopyDdlBtn) els.migratorCopyDdlBtn.textContent = "Copy DDL";
            }, 1200);
        });
    }
    if (els.migratorPlanBtn) {
        els.migratorPlanBtn.addEventListener("click", () => void runMigratorPlan());
    }
    if (els.migratorExecuteBtn) {
        els.migratorExecuteBtn.addEventListener("click", () => void executeMigration());
    }
    if (els.migratorOpenTargetBtn) {
        els.migratorOpenTargetBtn.addEventListener("click", async () => {
            const res = migratorState.lastResult;
            if (!res) return;
            closeWorkspacePanel(els.migratorPanel);
            if (res.targetKind === "DATASHEET_VIEW" && res.createdDatasourceId) {
                const viewMeta = (state.cellInfo?.derivedDatasources || []).find(d => d.id === res.createdDatasourceId);
                if (viewMeta) await openDerivedTable(viewMeta);
                return;
            }
            if (res.targetKind === "FILE_DATASOURCE" && res.createdDatasourceId) {
                const shortId = res.createdDatasourceId.replace(/^file:/i, "");
                const fileMeta = (state.cellInfo?.fileDatasources || []).find(f => f.id === shortId);
                const firstTbl = (res.tableResults || [])[0]?.targetTable || fileMeta?.tables?.[0];
                if (fileMeta && firstTbl) await openFileTable(fileMeta, firstTbl);
                return;
            }
            if (res.targetKind === "SQL_VIEW") {
                const firstView = (res.viewResults || []).find(v => v.action !== "SKIP");
                if (firstView && res.targetDatasourceId) {
                    await openSqlTable(res.targetDatasourceId, firstView.targetView);
                }
                return;
            }
            const firstProcessed = (res.tableResults || []).find(t => t.action !== "SKIP");
            if (res.scope === "TABLE" && firstProcessed) {
                await openSqlTable(res.targetDatasourceId, firstProcessed.targetTable);
            } else if (res.targetDatasourceId) {
                await appActions.openErdView?.(res.targetDatasourceId);
            }
        });
    }
}
