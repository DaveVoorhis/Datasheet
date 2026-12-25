import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { confirmDestructiveAction, escapeHtml, parseCommaList, showBanner } from "./utils.js";
import { apiJson } from "./api.js";
import { collectAllDatasources } from "../shared/datasource-meta.js";
import { canAddColumns, fullViewStateKey } from "./view-state.js";
import {
    migrateGridPreferencesForTableRename,
    renameColumnInGridPreferences
} from "./grid-model.js";
import { fetchLookupOptions } from "./grid-lookups.js";
import { openSqlTable, reloadActiveViewRows } from "./views-loader.js";
import { clearWorkspaceGrid, loadCellInfo } from "./sidebar.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";
import { createForeignKeyEditorRow, readForeignKeyEditorRow } from "./sql-modals.js";
import { actions as appActions } from "./actions.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";

/** @type {any} */
let schemaMigXmlEditor = null;
/** @type {{id: string, table: string|null, schema: any, fromErd: boolean, migrationsOnly: boolean, readOnly: boolean}|null} */
let schemaContextOverride = null;

function getSchemaContext() {
    if (schemaContextOverride) return schemaContextOverride;
    if (!state.activeView || state.activeView.kind !== "sql") return null;
    return {
        id: state.activeView.id,
        table: state.activeView.table,
        schema: state.schema,
        fromErd: false,
        migrationsOnly: false,
        readOnly: !canAddColumns()
    };
}

function canMutateSchemaTarget() {
    const ctx = getSchemaContext();
    if (!ctx || ctx.readOnly) return false;
    if (ctx.fromErd) {
        return Boolean(ctx.migrationsOnly || ctx.schema?.canAddColumns);
    }
    return canAddColumns();
}

function findTargetColumnLookup(colName) {
    const ctx = getSchemaContext();
    const lookups = ctx?.schema?.lookups || [];
    const target = String(colName || "").toLowerCase();
    return lookups.find(l => String(l?.columnName || "").toLowerCase() === target) || null;
}

function applySchemaModalTabVisibility(ctx) {
    const migOnly = Boolean(ctx?.migrationsOnly);
    if (els.schemaTabBtnStructure) els.schemaTabBtnStructure.classList.toggle("hidden", migOnly);
    if (els.schemaTabBtnLookups) els.schemaTabBtnLookups.classList.toggle("hidden", migOnly);
    if (els.schemaDropTableBtn) els.schemaDropTableBtn.classList.toggle("hidden", migOnly);
}

async function refreshSchemaTargetAfterMutation({ refreshSidebar = false, selectEntity = null } = {}) {
    const ctx = getSchemaContext();
    if (!ctx) return;
    if (ctx.fromErd) {
        if (!ctx.migrationsOnly && ctx.table) {
            const sRes = await apiJson(
                `/api/v1/datasources/${encodeURIComponent(ctx.id)}/tables/${encodeURIComponent(ctx.table)}/schema`,
                { skipDisconnectModal: true, isMutation: false }
            );
            if (sRes.ok && sRes.data) {
                ctx.schema = sRes.data;
            } else if (sRes.status === 404) {
                ctx.migrationsOnly = true;
                ctx.table = null;
                ctx.schema = null;
                if (els.schemaModalTitle) els.schemaModalTitle.textContent = `Liquibase Migrations · ${ctx.id}`;
                applySchemaModalTabVisibility(ctx);
                switchSchemaTab("migrations");
            }
        }
        if (refreshSidebar) {
            await loadCellInfo({ autoOpenDefault: false, refreshErd: false });
        }
        await appActions.refreshActiveErdView?.({
            preserveView: true,
            ...(selectEntity ? { selectEntity } : {})
        });
        return;
    }
    if (refreshSidebar) {
        await loadCellInfo();
    }
    await reloadActiveViewRows();
}

function ensureSchemaMigXmlEditor() {
    if (schemaMigXmlEditor) return schemaMigXmlEditor;
    if (!els.schemaMigXmlPreview) return null;
    schemaMigXmlEditor = upgradeTextareaToCodeEditor(els.schemaMigXmlPreview, {
        language: "xml",
        readOnly: true,
        fill: true,
        onOpenWorkbench: (ed) => {
            void appActions.openCodeBufferInWorkbench?.({
                title: `Liquibase Changelog XML · ${getSchemaContext()?.id || ""}`,
                content: ed.getValue(),
                language: "xml",
                readOnly: true,
                returnPanelEl: els.schemaModal
            });
        }
    });
    return schemaMigXmlEditor;
}

function setSchemaMigXmlPreview(xml, visible) {
    const ed = ensureSchemaMigXmlEditor();
    if (ed) {
        if (xml !== undefined) ed.setValue(String(xml ?? ""), { preserveHistory: false });
        ed.setVisible(Boolean(visible));
    } else if (els.schemaMigXmlPreview) {
        if (xml !== undefined) els.schemaMigXmlPreview.value = String(xml ?? "");
        els.schemaMigXmlPreview.classList.toggle("hidden", !visible);
    }
}

export function setSchemaError(msg = "") {
    if (!els.schemaError) return;
    if (!msg) {
        els.schemaError.textContent = "";
        els.schemaError.classList.add("hidden");
    } else {
        els.schemaError.textContent = msg;
        els.schemaError.classList.remove("hidden");
    }
}

export function setSchemaOk(msg = "") {
    if (!els.schemaStatusOk) return;
    if (!msg) {
        els.schemaStatusOk.textContent = "";
        els.schemaStatusOk.classList.add("hidden");
    } else {
        els.schemaStatusOk.textContent = msg;
        els.schemaStatusOk.classList.remove("hidden");
    }
}

export function switchSchemaTab(tab = "structure") {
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

export function renderSchemaColumnsEditor() {
    const ctx = getSchemaContext();
    if (!els.schemaColumnsList || !ctx?.schema) return;
    els.schemaColumnsList.innerHTML = "";
    const cols = ctx.schema.columns || [];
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

export async function updateSchemaColumnAutoGenerated(columnName, autoGenerated) {
    const ctx = getSchemaContext();
    if (!ctx || !ctx.table) return;
    const { id, table } = ctx;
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
    await refreshSchemaTargetAfterMutation();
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

export async function updateSchemaColumnType(columnName, typeName) {
    const ctx = getSchemaContext();
    if (!ctx || !ctx.table) return;
    const { id, table } = ctx;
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
    await refreshSchemaTargetAfterMutation();
    renderSchemaColumnsEditor();
}

export function ensureSchemaFkBuilderRow(resetIfTargetChanged = false) {
    const ctx = getSchemaContext();
    if (!els.schemaFkBuilder || !ctx?.table) return null;
    const { id, table } = ctx;
    const targetKey = `${id}::${table}`;
    let builderRow = els.schemaFkBuilder.querySelector(".fk-spec-row");
    if (!builderRow) {
        builderRow = createForeignKeyEditorRow({
            getDatasourceId: () => getSchemaContext()?.id,
            getLocalColumns: () => (getSchemaContext()?.schema?.columns || []).map(c => c.name),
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

export function renderSchemaForeignKeys() {
    const ctx = getSchemaContext();
    if (!els.schemaFksList || !ctx?.schema || !ctx.table) return;
    const fks = ctx.schema.foreignKeys || [];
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

export async function submitAddSchemaForeignKey() {
    if (!canMutateSchemaTarget()) return;
    const ctx = getSchemaContext();
    if (!ctx?.table) return;
    const { id, table } = ctx;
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

    await runWithRenameLiveGuard(async () => {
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
        await refreshSchemaTargetAfterMutation();
        renderSchemaColumnsEditor();
        renderSchemaForeignKeys();
        setSchemaOk(`Added foreign key → ${parsed.value.referencedTable}.`);
        showBanner("ok", `Added foreign key on ${id} / ${table} → ${parsed.value.referencedTable}.`);
    });
}

export async function submitDropSchemaForeignKey(fkName) {
    if (!canMutateSchemaTarget() || !fkName) return;
    const ctx = getSchemaContext();
    if (!ctx?.table) return;
    const { id, table } = ctx;
    if (!confirmDestructiveAction(`Drop foreign key constraint '${fkName}' from table '${table}'?`)) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    await runWithRenameLiveGuard(async () => {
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
        await refreshSchemaTargetAfterMutation();
        renderSchemaColumnsEditor();
        renderSchemaForeignKeys();
        setSchemaOk(`Dropped foreign key '${fkName}'.`);
        showBanner("ok", `Dropped foreign key '${fkName}' from ${table}.`);
    });
}

export function getAllDatasourcesForLookupConfig() {
    return collectAllDatasources(state.cellInfo, {
        includeGit: false,
        includeSystemChildren: true
    }).map(d => ({
        id: d.id,
        label: d.kind === "SQL" ? `SQL: ${d.id}`
            : d.kind === "VIEW" ? "Views: views"
                : d.kind === "REST" ? `REST: ${d.id}`
                    : d.kind === "DS" ? `ds:// ${d.id.replace(/^ds:/i, "")}`
                        : d.kind === "PROGRAMMATIC" ? `Programmatic: ${d.id}`
                            : d.kind === "FILE" ? `File: ${d.id}`
                                : `System: ${d.id}`,
        tables: d.tables
    }));
}

export function syncSchemaLookupTypeUi() {
    const type = els.schemaLkpType?.value || "STATIC";
    if (els.schemaLkpStaticWrap) els.schemaLkpStaticWrap.classList.toggle("hidden", type !== "STATIC");
    if (els.schemaLkpTableWrap) els.schemaLkpTableWrap.classList.toggle("hidden", type !== "TABLE");
    if (els.schemaLkpCodeWrap) els.schemaLkpCodeWrap.classList.toggle("hidden", type !== "CODE");
}

export function populateSchemaLookupTargetTables(selectedTable = "") {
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

export function loadLookupIntoForm(lkp) {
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

export function parseStaticLookupOptionsText(rawText) {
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

export function readSchemaLookupPayload() {
    const ctx = getSchemaContext();
    const { id, table } = ctx || {};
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

export async function renderSchemaLookupsTab() {
    const ctx = getSchemaContext();
    if (!ctx?.schema || !ctx.table) return;
    const { id } = ctx;
    if (els.schemaLkpPreviewBox) {
        els.schemaLkpPreviewBox.classList.add("hidden");
        els.schemaLkpPreviewBox.innerHTML = "";
    }

    if (els.schemaLookupsList) {
        const lookups = ctx.schema.lookups || [];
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
        for (const col of (ctx.schema.columns || [])) {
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

export async function testPreviewSchemaLookup() {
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

export async function saveSchemaLookup() {
    if (!canMutateSchemaTarget()) return;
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
    await refreshSchemaTargetAfterMutation();
    await renderSchemaLookupsTab();
    setSchemaOk(`Saved ${payload.sourceType} lookup on '${payload.columnName}'.`);
    showBanner("ok", `Saved ${payload.sourceType} lookup on ${payload.tableName}.${payload.columnName}.`);
}

export async function deleteSchemaLookup(colName) {
    if (!canMutateSchemaTarget() || !colName) return;
    const ctx = getSchemaContext();
    if (!ctx?.table) return;
    const { id, table } = ctx;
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
    await refreshSchemaTargetAfterMutation();
    await renderSchemaLookupsTab();
    setSchemaOk(`Removed manual lookup from '${colName}'.`);
}

export function renderMigrationDataIntoTab(data) {
    const ctx = getSchemaContext();
    const isReadOnly = Boolean(ctx?.readOnly);
    const audit = data.audit || {};
    const history = data.history || [];
    if (els.schemaMigPruneBtn) els.schemaMigPruneBtn.disabled = isReadOnly;
    if (els.schemaMigDeployBtn) els.schemaMigDeployBtn.disabled = isReadOnly;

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

                if (!isReadOnly && !rec.reverted && !rec.pruned && !rec.revertsChangeId) {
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

    if (els.schemaMigDeployTarget && ctx) {
        const currentId = ctx.id;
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

export async function loadSchemaMigrationsTab() {
    const ctx = getSchemaContext();
    if (!ctx) return;
    const { id } = ctx;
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

export async function revertSchemaChangeSet(changeSetId) {
    const ctx = getSchemaContext();
    if (!ctx || ctx.readOnly || !changeSetId) return;
    const { id } = ctx;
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
    await refreshSchemaTargetAfterMutation({ refreshSidebar: true });
    if (!getSchemaContext()?.migrationsOnly) {
        renderSchemaColumnsEditor();
        renderSchemaForeignKeys();
    }
    await loadSchemaMigrationsTab();
    setSchemaOk(`Reverted '${changeSetId}' (${restored} archived row(s) restored).`);
    showBanner("ok", `Reverted '${changeSetId}' on '${id}' (restored ${restored} row(s)).`);
}

export async function pruneSchemaReversions() {
    const ctx = getSchemaContext();
    if (!ctx || ctx.readOnly) return;
    const { id } = ctx;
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
    if (res.data?.changelogXml) {
        setSchemaMigXmlPreview(res.data.changelogXml, true);
    }
    await loadSchemaMigrationsTab();
    setSchemaOk(`Pruned ${res.data?.prunedCount ?? 0} cancelled changeSet(s).`);
}

export async function exportSchemaMigrations() {
    const ctx = getSchemaContext();
    if (!ctx) return;
    const { id } = ctx;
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
    setSchemaMigXmlPreview(res.data?.changelogXml || "", true);
    setSchemaOk(`Exported clean ${res.data?.dialect || dialect} changelog (${res.data?.changeSetCount ?? 0} changeSet(s)).`);
}

export async function deploySchemaMigrations() {
    const ctx = getSchemaContext();
    if (!ctx || ctx.readOnly) return;
    const { id } = ctx;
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
    await loadCellInfo({ autoOpenDefault: false, refreshErd: false });
    await loadSchemaMigrationsTab();
    setSchemaOk(`Deployed ${res.data?.deployedChangeSetCount ?? res.data?.deployedChangeSets ?? 0} changeSet(s) cleanly to '${targetDatasourceId}'.`);
    showBanner("ok", `Deployed Liquibase migrations from '${id}' to '${targetDatasourceId}'.`);
}

export function openSchemaModal(initialTab = "structure") {
    schemaContextOverride = null;
    applySchemaModalTabVisibility(null);
    if (!canAddColumns() || !els.schemaModal) return;
    const { id, table } = state.activeView;
    setSchemaError("");
    setSchemaOk("");
    if (els.schemaModalTitle) els.schemaModalTitle.textContent = `Manage Schema · ${id} / ${table}`;
    if (els.schemaRenameTableInput) els.schemaRenameTableInput.value = table;
    setSchemaMigXmlPreview("", false);
    renderSchemaColumnsEditor();
    ensureSchemaFkBuilderRow(true);
    renderSchemaForeignKeys();
    switchSchemaTab(typeof initialTab === "string" ? initialTab : "structure");
    openWorkspacePanel(els.schemaModal);
}

export async function openSchemaModalForTable(datasourceId, tableName, initialTab = "structure") {
    if (!datasourceId || !tableName || !els.schemaModal) return false;
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(tableName)}/schema`,
        {
            actionLabel: `Load schema for '${datasourceId} / ${tableName}'`,
            retryFn: () => openSchemaModalForTable(datasourceId, tableName, initialTab),
            isMutation: false
        }
    );
    if (!res.ok || !res.data) {
        showBanner("error", res.data?.error || `Failed to load schema for '${tableName}' (${res.status})`);
        return false;
    }
    schemaContextOverride = {
        id: datasourceId,
        table: res.data.tableName || tableName,
        schema: res.data,
        fromErd: true,
        migrationsOnly: false,
        readOnly: !res.data.canAddColumns
    };
    setSchemaError("");
    setSchemaOk("");
    if (els.schemaModalTitle) els.schemaModalTitle.textContent = `Manage Schema · ${datasourceId} / ${schemaContextOverride.table}`;
    if (els.schemaRenameTableInput) els.schemaRenameTableInput.value = schemaContextOverride.table;
    setSchemaMigXmlPreview("", false);
    applySchemaModalTabVisibility(schemaContextOverride);
    renderSchemaColumnsEditor();
    ensureSchemaFkBuilderRow(true);
    renderSchemaForeignKeys();
    switchSchemaTab(typeof initialTab === "string" ? initialTab : "structure");
    openWorkspacePanel(els.schemaModal);
    return true;
}

export function openMigrationsModalForDatasource(datasourceId, { readOnly = false } = {}) {
    if (!datasourceId || !els.schemaModal) return;
    schemaContextOverride = {
        id: datasourceId,
        table: null,
        schema: null,
        fromErd: true,
        migrationsOnly: true,
        readOnly: Boolean(readOnly)
    };
    setSchemaError("");
    setSchemaOk("");
    if (els.schemaModalTitle) els.schemaModalTitle.textContent = `Liquibase Migrations · ${datasourceId}`;
    setSchemaMigXmlPreview("", false);
    applySchemaModalTabVisibility(schemaContextOverride);
    switchSchemaTab("migrations");
    openWorkspacePanel(els.schemaModal);
}

export async function submitRenameTable() {
    if (!canMutateSchemaTarget()) return;
    const ctx = getSchemaContext();
    if (!ctx?.table) return;
    const { id, table, fromErd } = ctx;
    const newTableName = (els.schemaRenameTableInput?.value || "").trim();
    setSchemaError("");
    setSchemaOk("");
    if (!newTableName) {
        setSchemaError("New table name is required.");
        return;
    }
    const oldViewKey = fromErd ? null : fullViewStateKey(state.activeView);
    await runWithRenameLiveGuard(async () => {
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
        migrateGridPreferencesForTableRename(id, table, finalName);
        if (oldViewKey && state.viewStates[oldViewKey]) {
            const wsId = state.currentDatasheetId || state.cellInfo?.datasheet?.id || state.cellInfo?.datasheetId || "default";
            const newViewKey = `${wsId}::sql:${id}:${finalName}`;
            state.viewStates[newViewKey] = state.viewStates[oldViewKey];
            delete state.viewStates[oldViewKey];
        }
        schemaContextOverride = null;
        applySchemaModalTabVisibility(null);
        closeWorkspacePanel(els.schemaModal);
        if (fromErd) {
            await loadCellInfo({ autoOpenDefault: false, refreshErd: false });
            await appActions.refreshActiveErdView?.({ preserveView: true, selectEntity: finalName });
        } else {
            await loadCellInfo();
            await openSqlTable(id, finalName);
        }
        showBanner("ok", `Renamed table '${table}' to '${finalName}'.`);
    });
}

export async function submitRenameColumn(oldName, newNameRaw) {
    if (!canMutateSchemaTarget()) return;
    const ctx = getSchemaContext();
    if (!ctx?.table) return;
    const { id, table } = ctx;
    const newName = String(newNameRaw || "").trim();
    setSchemaError("");
    setSchemaOk("");
    if (!newName || newName === oldName) {
        setSchemaError("Enter a different column name before renaming.");
        return;
    }
    await runWithRenameLiveGuard(async () => {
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
        renameColumnInGridPreferences(oldName, newName);
        await refreshSchemaTargetAfterMutation();
        renderSchemaColumnsEditor();
        renderSchemaForeignKeys();
        showBanner("ok", `Renamed column '${oldName}' to '${newName}'.`);
    });
}

export async function submitDropColumn(colName) {
    if (!canMutateSchemaTarget()) return;
    const ctx = getSchemaContext();
    if (!ctx?.table) return;
    const { id, table } = ctx;
    if (!confirmDestructiveAction(
        `Drop column '${colName}' from table '${table}'? A pre-drop archive will be saved in Liquibase migrations.`
    )) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    await runWithRenameLiveGuard(async () => {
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
        await refreshSchemaTargetAfterMutation();
        renderSchemaColumnsEditor();
        renderSchemaForeignKeys();
        showBanner("ok", `Dropped column '${colName}' from ${table}.`);
    });
}

export async function submitDropTable() {
    if (!canMutateSchemaTarget()) return;
    const ctx = getSchemaContext();
    if (!ctx?.table) return;
    const { id, table, fromErd } = ctx;
    if (!confirmDestructiveAction(
        `Permanently drop table '${table}' from '${id}'? A pre-drop archive will be saved in Liquibase migrations.`
    )) {
        return;
    }
    setSchemaError("");
    setSchemaOk("");
    const oldViewKey = fromErd ? null : fullViewStateKey(state.activeView);
    await runWithRenameLiveGuard(async () => {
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
        schemaContextOverride = null;
        applySchemaModalTabVisibility(null);
        closeWorkspacePanel(els.schemaModal);
        if (fromErd) {
            await loadCellInfo({ autoOpenDefault: false, refreshErd: false });
            await appActions.refreshActiveErdView?.({ preserveView: true });
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
            await loadCellInfo({ autoOpenDefault: false });
        }
        showBanner("ok", `Dropped table '${table}' from '${id}'.`);
    });
}

export function wireSchemaModalEvents() {
    // SQL Schema Management modal events
    if (els.schemaModalClose) {
        els.schemaModalClose.addEventListener("click", () => {
            schemaContextOverride = null;
            applySchemaModalTabVisibility(null);
            closeWorkspacePanel(els.schemaModal);
        });
    }
    if (els.schemaTabBtnStructure) els.schemaTabBtnStructure.addEventListener("click", () => switchSchemaTab("structure"));
    if (els.schemaTabBtnLookups) els.schemaTabBtnLookups.addEventListener("click", () => switchSchemaTab("lookups"));
    if (els.schemaTabBtnMigrations) els.schemaTabBtnMigrations.addEventListener("click", () => switchSchemaTab("migrations"));
    if (els.schemaRenameTableSubmit) els.schemaRenameTableSubmit.addEventListener("click", () => void submitRenameTable());
    if (els.schemaDropTableBtn) els.schemaDropTableBtn.addEventListener("click", () => void submitDropTable());
    if (els.schemaLkpColumn) {
        els.schemaLkpColumn.addEventListener("change", () => {
            const existing = findTargetColumnLookup(els.schemaLkpColumn.value);
            if (existing) loadLookupIntoForm(existing);
        });
    }
    if (els.schemaLkpType) els.schemaLkpType.addEventListener("change", syncSchemaLookupTypeUi);
    if (els.schemaLkpEditCodeBtn) {
        els.schemaLkpEditCodeBtn.addEventListener("click", () => {
            const pluginName = (els.schemaLkpPlugin?.value || "").trim();
            const runtime = (els.schemaLkpRuntime?.value || "jvm-inprocess").trim();
            const gitRepo = (els.schemaLkpGitRepo?.value || "").trim();
            if (gitRepo && gitRepo.toLowerCase() !== "code") {
                void appActions.openCodeForHook?.({ pluginName, gitRepo, runtime });
                return;
            }
            const rtLower = runtime.toLowerCase();
            const language = rtLower.includes("python") ? "python" : (rtLower === "js" ? "js" : "java");
            void appActions.openCodeForPlugin?.(pluginName, {
                kind: "LOOKUP",
                language,
                pluginName
            });
        });
    }
    if (els.schemaLkpTargetDs) els.schemaLkpTargetDs.addEventListener("change", () => populateSchemaLookupTargetTables());
    if (els.schemaLkpPreviewBtn) els.schemaLkpPreviewBtn.addEventListener("click", () => void testPreviewSchemaLookup());
    if (els.schemaLkpSaveBtn) els.schemaLkpSaveBtn.addEventListener("click", () => void saveSchemaLookup());
    if (els.schemaMigRefreshBtn) els.schemaMigRefreshBtn.addEventListener("click", () => void loadSchemaMigrationsTab());
    if (els.schemaMigPruneBtn) els.schemaMigPruneBtn.addEventListener("click", () => void pruneSchemaReversions());
    if (els.schemaMigExportBtn) els.schemaMigExportBtn.addEventListener("click", () => void exportSchemaMigrations());
    if (els.schemaMigDeployBtn) els.schemaMigDeployBtn.addEventListener("click", () => void deploySchemaMigrations());
    ensureSchemaMigXmlEditor();
}
