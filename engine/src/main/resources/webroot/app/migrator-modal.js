import { actions as appActions } from "./actions.js";
import { apiJson } from "./api.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { clearWorkspaceGrid, loadCellInfo } from "./sidebar.js";
import {
    confirmDestructiveAction,
    copyText,
    escapeHtml,
    formatApiErrorMessage,
    showBanner
} from "./utils.js";
import { openSqlTable, reloadActiveViewRows } from "./views-loader.js";

const migratorState = {
    scope: "DATABASE", // "DATABASE" | "TABLE"
    mode: "COPY",      // "COPY" | "MIGRATE"
    sourceDs: "",
    targetDs: "",
    sourceTable: "",
    targetTable: "",
    selectedTables: new Set(),
    ifTableExists: "FAIL",
    copyData: true,
    includeForeignKeys: true,
    includeIndexes: true,
    copyMetadata: true,
    updateReferences: true,
    sourceAction: "KEEP",
    batchSize: 500,
    lastPlan: null,
    lastResult: null,
    planSeq: 0,
    planTimer: null,
    executing: false
};

function getSqlDatasources() {
    return Array.isArray(state.cellInfo?.datasources) ? state.cellInfo.datasources : [];
}

function getTablesForDatasource(dsId) {
    const ds = getSqlDatasources().find(d => String(d.id || "").toLowerCase() === String(dsId || "").toLowerCase());
    return Array.isArray(ds?.tables) ? ds.tables : [];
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
    const noun = migratorState.scope === "TABLE" ? "Table" : "Database";
    els.migratorExecuteBtn.textContent = `${verb} ${noun}`;
    const canExec = Boolean(migratorState.lastPlan && migratorState.lastPlan.canExecute && !migratorState.executing);
    els.migratorExecuteBtn.disabled = !canExec;
}

function renderScopeAndModeUi() {
    const isTable = migratorState.scope === "TABLE";
    const isMigrate = migratorState.mode === "MIGRATE";

    if (els.migratorScopeDbBtn) {
        els.migratorScopeDbBtn.classList.toggle("active", !isTable);
        els.migratorScopeDbBtn.setAttribute("aria-pressed", String(!isTable));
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
    if (els.migratorModeHint) {
        els.migratorModeHint.textContent = isMigrate
            ? "Migrates schema & data, optionally rewrites Datasheet references, and can drop/disconnect the source."
            : "Copies schema & data to the target while leaving the source database and existing references untouched.";
    }
    if (els.migratorTitle) {
        els.migratorTitle.textContent = isTable
            ? `Table Migrator${migratorState.sourceDs && migratorState.sourceTable ? ` · ${migratorState.sourceDs}.${migratorState.sourceTable}` : ""}`
            : `Database Migrator${migratorState.sourceDs ? ` · ${migratorState.sourceDs}` : ""}`;
    }
    if (els.migratorTableFields) els.migratorTableFields.classList.toggle("hidden", !isTable);
    if (els.migratorDbTablesWrap) els.migratorDbTablesWrap.classList.toggle("hidden", isTable);
    if (els.migratorMigrateOptions) els.migratorMigrateOptions.classList.toggle("hidden", !isMigrate);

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
    setExecuteButtonLabel();
}

function populateDatasourceSelects() {
    const dbs = getSqlDatasources();
    if (els.migratorSourceDs) {
        els.migratorSourceDs.innerHTML = "";
        for (const ds of dbs) {
            const opt = document.createElement("option");
            opt.value = ds.id;
            opt.textContent = `${ds.id} (${ds.databaseProduct || "SQL"}${ds.readOnly ? " · RO" : ""})`;
            els.migratorSourceDs.appendChild(opt);
        }
        if (migratorState.sourceDs && dbs.some(d => d.id === migratorState.sourceDs)) {
            els.migratorSourceDs.value = migratorState.sourceDs;
        } else if (dbs.length > 0) {
            migratorState.sourceDs = dbs[0].id;
            els.migratorSourceDs.value = migratorState.sourceDs;
        }
    }
    if (els.migratorTargetDs) {
        els.migratorTargetDs.innerHTML = "";
        const emptyOpt = document.createElement("option");
        emptyOpt.value = "";
        emptyOpt.textContent = dbs.length > 0 ? "(Select target database…)" : "(No SQL databases connected)";
        els.migratorTargetDs.appendChild(emptyOpt);
        for (const ds of dbs) {
            const opt = document.createElement("option");
            opt.value = ds.id;
            opt.textContent = `${ds.id} (${ds.databaseProduct || "SQL"}${ds.readOnly ? " · RO" : ""})`;
            els.migratorTargetDs.appendChild(opt);
        }
        if (migratorState.targetDs && dbs.some(d => d.id === migratorState.targetDs)) {
            els.migratorTargetDs.value = migratorState.targetDs;
        } else {
            els.migratorTargetDs.value = "";
        }
    }
}

function populateSourceTableSelect() {
    const tables = getTablesForDatasource(migratorState.sourceDs);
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
    if (els.migratorTargetTable) {
        els.migratorTargetTable.value = migratorState.targetTable || migratorState.sourceTable || "";
    }
}

function renderDbTablesPicker() {
    if (!els.migratorDbTablesList) return;
    const tables = getTablesForDatasource(migratorState.sourceDs);
    els.migratorDbTablesList.innerHTML = "";

    if (tables.length === 0) {
        const empty = document.createElement("div");
        empty.className = "form-hint";
        empty.textContent = "No tables found in the selected source database.";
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
                if (cb.checked) {
                    migratorState.selectedTables.add(tbl);
                } else {
                    migratorState.selectedTables.delete(tbl);
                }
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
    const tables = getTablesForDatasource(migratorState.sourceDs);
    els.migratorTablesCount.textContent = `${migratorState.selectedTables.size} / ${tables.length} selected`;
}

function syncOptionInputsFromState() {
    if (els.migratorIfExists) els.migratorIfExists.value = migratorState.ifTableExists;
    if (els.migratorBatchSize) els.migratorBatchSize.value = String(migratorState.batchSize);
    if (els.migratorCopyData) els.migratorCopyData.checked = migratorState.copyData;
    if (els.migratorIncludeFks) els.migratorIncludeFks.checked = migratorState.includeForeignKeys;
    if (els.migratorIncludeIndexes) els.migratorIncludeIndexes.checked = migratorState.includeIndexes;
    if (els.migratorCopyMetadata) els.migratorCopyMetadata.checked = migratorState.copyMetadata;
    if (els.migratorUpdateRefs) els.migratorUpdateRefs.checked = migratorState.updateReferences;
    if (els.migratorSourceAction) els.migratorSourceAction.value = migratorState.sourceAction;
}

function readStateFromInputs() {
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
    if (els.migratorCopyMetadata) migratorState.copyMetadata = Boolean(els.migratorCopyMetadata.checked);
    if (els.migratorUpdateRefs) migratorState.updateReferences = Boolean(els.migratorUpdateRefs.checked);
    if (els.migratorSourceAction) migratorState.sourceAction = els.migratorSourceAction.value || "KEEP";
}

function buildRequestPayload() {
    readStateFromInputs();
    const isTable = migratorState.scope === "TABLE";
    const isMigrate = migratorState.mode === "MIGRATE";
    /** @type {any} */
    const payload = {
        scope: migratorState.scope,
        mode: migratorState.mode,
        sourceDatasourceId: migratorState.sourceDs,
        targetDatasourceId: migratorState.targetDs,
        ifTableExists: migratorState.ifTableExists,
        copyData: migratorState.copyData,
        includeForeignKeys: migratorState.includeForeignKeys,
        includeIndexes: migratorState.includeIndexes,
        copyMetadata: migratorState.copyMetadata,
        batchSize: migratorState.batchSize
    };
    if (isTable) {
        payload.sourceTable = migratorState.sourceTable;
        payload.targetTable = migratorState.targetTable || migratorState.sourceTable;
    } else {
        payload.tables = Array.from(migratorState.selectedTables);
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
        els.migratorPlanSummary.textContent = message || "Select source and target databases to preview the migration plan.";
    }
    if (els.migratorMessages) {
        els.migratorMessages.innerHTML = "";
        els.migratorMessages.classList.add("hidden");
    }
    if (els.migratorPlanTables) {
        els.migratorPlanTables.innerHTML = "";
    }
    if (els.migratorDdlPreview) {
        els.migratorDdlPreview.textContent = "";
    }
    setExecuteButtonLabel();
}

function renderPlan(plan) {
    migratorState.lastPlan = plan;
    if (els.migratorPlanSummary) {
        const dialectPart = `${plan.sourceProduct || plan.sourceDialect} (${plan.sourceDialect}) → ${plan.targetProduct || plan.targetDialect} (${plan.targetDialect})`;
        const countsPart = `${plan.totalTables} table(s) · ${Number(plan.totalEstimatedRows || 0).toLocaleString()} row(s) · ${plan.totalForeignKeys || 0} FK(s) · ${plan.totalIndexes || 0} index(es)`;
        els.migratorPlanSummary.innerHTML = `<strong>${escapeHtml(dialectPart)}</strong><span class="migrator-summary-sep">·</span><span>${escapeHtml(countsPart)}</span>`;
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
        if (tables.length === 0) {
            const empty = document.createElement("div");
            empty.className = "form-hint";
            empty.textContent = "No tables in plan.";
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
                        <tr><th>Column</th><th>Source Type</th><th>Target SQL Type</th><th>Flags</th><th>Default</th></tr>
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
        }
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
        const parts = [
            `${result.status}`,
            `${result.tablesMigrated} table(s) processed`,
            `${result.tablesSkipped} skipped`,
            `${Number(result.totalRowsCopied || 0).toLocaleString()} row(s) copied`,
            `${result.foreignKeysCreated || 0} FK(s)`,
            `${result.indexesCreated || 0} index(es)`,
            `${metaTotal} metadata item(s)`,
            `${result.durationMs || 0} ms`
        ];
        if (result.mode === "MIGRATE") {
            parts.push(`${refTotal} reference(s) updated`);
            if (result.sourceTablesDropped > 0) parts.push(`${result.sourceTablesDropped} source table(s) dropped`);
            if (result.sourceDisconnected) parts.push(`source disconnected`);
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
    }
    if (els.migratorOpenTargetBtn) {
        const firstProcessed = (result.tableResults || []).find(t => t.action !== "SKIP");
        els.migratorOpenTargetBtn.classList.toggle("hidden", !result.targetDatasourceId);
        if (result.scope === "TABLE" && firstProcessed) {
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
    if (!migratorState.sourceDs) {
        clearPlanPreview("Select a source SQL database.");
        return null;
    }
    if (!migratorState.targetDs) {
        clearPlanPreview("Connect or select a target SQL database to preview the migration plan.");
        setStatus("No target database selected.", "");
        return null;
    }
    if (migratorState.scope === "TABLE" && !migratorState.sourceTable) {
        clearPlanPreview("Select a source table.");
        return null;
    }
    if (migratorState.scope === "DATABASE" && migratorState.selectedTables.size === 0) {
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
    if (!plan || !plan.canExecute) {
        return;
    }
    const payload = buildRequestPayload();

    const destructiveReasons = [];
    if (payload.ifTableExists === "REPLACE") {
        destructiveReasons.push("drop and replace existing target table(s)");
    } else if (payload.ifTableExists === "TRUNCATE_AND_LOAD") {
        destructiveReasons.push("delete existing rows in target table(s)");
    }
    if (payload.mode === "MIGRATE") {
        if (payload.sourceAction === "DROP_TABLES" || payload.sourceAction === "DROP_TABLES_AND_DISCONNECT") {
            destructiveReasons.push(`drop migrated table(s) from source '${payload.sourceDatasourceId}'`);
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
    setStatus(payload.mode === "MIGRATE" ? "Migrating data and schema…" : "Copying data and schema…", "");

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
    setStatus(
        `${result.mode === "MIGRATE" ? "Migration" : "Copy"} finished (${result.tablesMigrated} table(s), ${Number(result.totalRowsCopied || 0).toLocaleString()} row(s)).`,
        "ok"
    );

    await loadCellInfo({ autoOpenDefault: false });

    // Cleanly update or clear active grid view if source was dropped or disconnected
    if (prevActiveView && prevActiveView.kind === "sql" && prevActiveView.id.toLowerCase() === result.sourceDatasourceId.toLowerCase()) {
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
    } else if (prevActiveView && prevActiveView.kind === "sql" && prevActiveView.id.toLowerCase() === result.targetDatasourceId.toLowerCase()) {
        await reloadActiveViewRows();
    }

    showBanner(
        result.warnings?.length ? "warn" : "ok",
        `${result.mode === "MIGRATE" ? "Migrated" : "Copied"} ${result.tablesMigrated} table(s) (${Number(result.totalRowsCopied || 0).toLocaleString()} rows) from '${result.sourceDatasourceId}' to '${result.targetDatasourceId}'.`
    );
    setExecuteButtonLabel();
}

export async function openDatabaseMigratorModal(sourceDsId) {
    const dbs = getSqlDatasources();
    migratorState.scope = "DATABASE";
    migratorState.mode = "COPY";
    migratorState.sourceDs = sourceDsId || dbs[0]?.id || "";
    migratorState.targetDs = pickDefaultTarget(migratorState.sourceDs);
    migratorState.sourceTable = "";
    migratorState.targetTable = "";
    migratorState.ifTableExists = "FAIL";
    migratorState.copyData = true;
    migratorState.includeForeignKeys = true;
    migratorState.includeIndexes = true;
    migratorState.copyMetadata = true;
    migratorState.updateReferences = true;
    migratorState.sourceAction = "KEEP";
    migratorState.batchSize = 500;
    migratorState.lastPlan = null;
    migratorState.lastResult = null;
    if (els.migratorResultSection) els.migratorResultSection.classList.add("hidden");

    const sourceTables = getTablesForDatasource(migratorState.sourceDs);
    migratorState.selectedTables = new Set(sourceTables);

    populateDatasourceSelects();
    populateSourceTableSelect();
    renderDbTablesPicker();
    syncOptionInputsFromState();
    renderScopeAndModeUi();
    clearPlanPreview();
    openWorkspacePanel(els.migratorPanel);

    if (migratorState.targetDs) {
        await runMigratorPlan();
    } else if (isDatasourceReadOnly(migratorState.sourceDs)) {
        setStatus("Connect a writable target SQL database to copy into.", "");
    }
}

export async function openTableMigratorModal(sourceDsId, sourceTableName) {
    const dbs = getSqlDatasources();
    migratorState.scope = "TABLE";
    migratorState.mode = "COPY";
    migratorState.sourceDs = sourceDsId || dbs[0]?.id || "";
    migratorState.targetDs = pickDefaultTarget(migratorState.sourceDs) || migratorState.sourceDs;
    migratorState.sourceTable = sourceTableName || "";
    migratorState.targetTable = (migratorState.targetDs && migratorState.targetDs === migratorState.sourceDs && sourceTableName)
        ? `${sourceTableName}_copy`
        : (sourceTableName || "");
    migratorState.ifTableExists = "FAIL";
    migratorState.copyData = true;
    migratorState.includeForeignKeys = true;
    migratorState.includeIndexes = true;
    migratorState.copyMetadata = true;
    migratorState.updateReferences = true;
    migratorState.sourceAction = "KEEP";
    migratorState.batchSize = 500;
    migratorState.lastPlan = null;
    migratorState.lastResult = null;
    if (els.migratorResultSection) els.migratorResultSection.classList.add("hidden");

    const sourceTables = getTablesForDatasource(migratorState.sourceDs);
    migratorState.selectedTables = new Set(sourceTableName ? [sourceTableName] : sourceTables);

    populateDatasourceSelects();
    populateSourceTableSelect();
    renderDbTablesPicker();
    syncOptionInputsFromState();
    renderScopeAndModeUi();
    clearPlanPreview();
    openWorkspacePanel(els.migratorPanel);

    if (migratorState.targetDs && migratorState.sourceTable) {
        await runMigratorPlan();
    }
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
            const tables = getTablesForDatasource(migratorState.sourceDs);
            if (migratorState.selectedTables.size === 0) {
                migratorState.selectedTables = new Set(tables);
            }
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
    if (els.migratorSourceDs) {
        els.migratorSourceDs.addEventListener("change", () => {
            migratorState.sourceDs = els.migratorSourceDs.value || "";
            const tables = getTablesForDatasource(migratorState.sourceDs);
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
        els.migratorConnectTargetBtn.addEventListener("click", () => {
            appActions.openConnectSqlModal?.();
        });
    }
    if (els.migratorSourceTable) {
        els.migratorSourceTable.addEventListener("change", () => {
            const prevSrc = migratorState.sourceTable;
            migratorState.sourceTable = els.migratorSourceTable.value || "";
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
        els.migratorTargetTable.addEventListener("input", () => schedulePlan());
    }
    if (els.migratorSelectAllBtn) {
        els.migratorSelectAllBtn.addEventListener("click", () => {
            migratorState.selectedTables = new Set(getTablesForDatasource(migratorState.sourceDs));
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
        els.migratorCopyMetadata,
        els.migratorUpdateRefs,
        els.migratorSourceAction
    ]) {
        if (inputEl) {
            inputEl.addEventListener("change", () => schedulePlan());
        }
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
            if (!res || !res.targetDatasourceId) return;
            const firstProcessed = (res.tableResults || []).find(t => t.action !== "SKIP");
            closeWorkspacePanel(els.migratorPanel);
            if (res.scope === "TABLE" && firstProcessed) {
                await openSqlTable(res.targetDatasourceId, firstProcessed.targetTable);
            } else {
                await appActions.openErdView?.(res.targetDatasourceId);
            }
        });
    }
}
