import { actions as appActions } from "./actions.js";
import { apiJson, getCurrentDatasheetId } from "./api.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";
import { closeAllWorkspacePanels, closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { clearWorkspaceGrid, loadSiteInfo } from "./sidebar.js";
import { closeLookupDropdown } from "./grid-lookups.js";
import {
    clearBanner,
    confirmDestructiveAction,
    copyText,
    escapeHtml,
    formatApiErrorMessage,
    showBanner
} from "./utils.js";
import {
    resetPendingChanges,
    saveCurrentViewState,
    updateActiveSubtitle,
    updateContextualControls
} from "./view-state.js";

/** @type {any} */
let sqlProcEditor = null;
/** @type {any} */
let lastProcResult = null;

function ensureSqlProcEditor() {
    if (sqlProcEditor) return sqlProcEditor;
    if (!els.sqlProcSql) return null;
    sqlProcEditor = upgradeTextareaToCodeEditor(els.sqlProcSql, {
        language: "sql",
        fill: true,
        onOpenWorkbench: (ed) => {
            const label = (els.sqlProcName?.value || state.sqlProcEditing?.name || "routine").trim();
            void appActions.openCodeBufferInWorkbench?.({
                title: `SQL Routine · ${label}`,
                content: ed.getValue(),
                language: "sql",
                saveLabel: "Apply to Routine",
                returnPanelEl: els.sqlProcModal,
                onSave: (nextSql) => {
                    setSqlProcEditorValue(nextSql);
                    return true;
                }
            });
        }
    });
    return sqlProcEditor;
}

function getSqlProcEditorValue() {
    const ed = ensureSqlProcEditor();
    return ed ? ed.getValue() : (els.sqlProcSql?.value || "");
}

function setSqlProcEditorValue(val) {
    const ed = ensureSqlProcEditor();
    if (ed) {
        ed.setValue(String(val ?? ""), { preserveHistory: false });
    } else if (els.sqlProcSql) {
        els.sqlProcSql.value = String(val ?? "");
    }
}

function setProcError(msg = "") {
    if (!els.sqlProcError) return;
    els.sqlProcError.textContent = msg;
    els.sqlProcError.classList.toggle("hidden", !msg);
}

function setExecStatus(msg = "", kind = "") {
    if (!els.sqlProcExecStatus) return;
    els.sqlProcExecStatus.textContent = msg;
    els.sqlProcExecStatus.className = "form-hint" + (kind ? ` is-${kind}` : "");
}

function renderProcedureDetail(meta) {
    if (!meta) return;
    const dsId = meta.datasourceId || state.activeView?.id || "";
    const siteId = state.siteInfo?.siteId || "local";
    const currentDsId = getCurrentDatasheetId();
    const uri = `ds://${siteId}/datasheets/${encodeURIComponent(currentDsId)}/${dsId}/procedures/${encodeURIComponent(meta.name)}`;

    if (els.gridTitle) {
        els.gridTitle.textContent = `${meta.name}`;
    }
    if (els.sqlProcDetailName) {
        els.sqlProcDetailName.textContent = meta.name;
    }
    if (els.sqlProcDetailBadges) {
        const typeLabel = String(meta.routineType || "PROCEDURE").toUpperCase();
        const badges = [
            `<span class="ds-badge proc">${escapeHtml(typeLabel)}</span>`
        ];
        if (meta.language) {
            badges.push(`<span class="ds-badge">${escapeHtml(meta.language)}</span>`);
        }
        if (meta.returnType) {
            badges.push(`<span class="ds-badge ok">Returns: ${escapeHtml(meta.returnType)}</span>`);
        }
        if (!meta.editable) {
            badges.push(`<span class="ds-badge ro">Read-Only</span>`);
        }
        els.sqlProcDetailBadges.innerHTML = badges.join("");
    }
    if (els.sqlProcDetailUri) els.sqlProcDetailUri.textContent = uri;
    if (els.sqlProcDetailDs) els.sqlProcDetailDs.textContent = dsId;
    if (els.sqlProcDetailType) els.sqlProcDetailType.textContent = String(meta.routineType || "PROCEDURE").toUpperCase();
    if (els.sqlProcDetailLang) els.sqlProcDetailLang.textContent = meta.language || "SQL";
    if (els.sqlProcDetailReturn) els.sqlProcDetailReturn.textContent = meta.returnType || "VOID";
    if (els.sqlProcDefCode) els.sqlProcDefCode.textContent = meta.definitionSql || "-- Definition unavailable";

    if (els.sqlProcParamsForm) {
        els.sqlProcParamsForm.innerHTML = "";
        const params = (meta.parameters || []).filter(p => String(p.mode || "IN").toUpperCase() !== "RETURN");
        if (params.length === 0) {
            const empty = document.createElement("div");
            empty.className = "form-hint";
            empty.textContent = "No input parameters required.";
            els.sqlProcParamsForm.appendChild(empty);
        } else {
            for (const p of params) {
                const mode = String(p.mode || "IN").toUpperCase();
                if (mode === "OUT") {
                    const outNote = document.createElement("div");
                    outNote.className = "sql-proc-param-row";
                    outNote.innerHTML = `<span class="sql-proc-param-label">${escapeHtml(p.name)} <span class="ds-badge">OUT</span> <span class="col-type">${escapeHtml(p.nativeType || p.datasheetType || "")}</span></span><span class="form-hint">Output parameter</span>`;
                    els.sqlProcParamsForm.appendChild(outNote);
                    continue;
                }
                const row = document.createElement("label");
                row.className = "sql-proc-param-row";
                const label = document.createElement("span");
                label.className = "sql-proc-param-label";
                label.innerHTML = `${escapeHtml(p.name)} <span class="ds-badge">${escapeHtml(mode)}</span> <span class="col-type">${escapeHtml(p.nativeType || p.datasheetType || "")}</span>`;
                const paramType = String(p.datasheetType || "STRING").toUpperCase();
                let input;
                if (paramType === "BOOLEAN") {
                    input = document.createElement("select");
                    input.className = "sql-proc-param-input";
                    for (const [val, text] of [["", "NULL (empty)"], ["true", "true"], ["false", "false"]]) {
                        const opt = document.createElement("option");
                        opt.value = val;
                        opt.textContent = text;
                        input.appendChild(opt);
                    }
                } else {
                    input = document.createElement("input");
                    if (paramType === "INTEGER") {
                        input.type = "number";
                        input.step = "1";
                    } else if (paramType === "DECIMAL") {
                        input.type = "number";
                        input.step = "any";
                    } else if (paramType === "DATE") {
                        input.type = "date";
                    } else {
                        input.type = "text";
                    }
                    input.className = "sql-proc-param-input";
                    input.placeholder = `Enter ${p.name} (leave empty for NULL)`;
                    input.addEventListener("keydown", (e) => {
                        if (e.key === "Enter") {
                            e.preventDefault();
                            void executeActiveSqlProcedure();
                        }
                    });
                }
                input.dataset.paramName = p.name;
                input.dataset.paramType = paramType;
                row.append(label, input);
                els.sqlProcParamsForm.appendChild(row);
            }
        }
    }
}

function renderExecutionOutput(result) {
    lastProcResult = result;
    if (!els.sqlProcOutputSection || !els.sqlProcOutputBody) return;
    els.sqlProcOutputSection.classList.remove("hidden");

    const rsList = Array.isArray(result.resultSets) ? result.resultSets : [];
    const ucList = Array.isArray(result.updateCounts) ? result.updateCounts : [];
    const outParams = result.outParameters && typeof result.outParameters === "object"
        ? Object.entries(result.outParameters) : [];

    const hasReturn = result.hasReturnValue === true
        || (result.hasReturnValue === undefined && result.returnValue !== undefined && result.returnValue !== null);
    const formattedReturn = result.returnValue == null
        ? "NULL"
        : (typeof result.returnValue === "object" ? JSON.stringify(result.returnValue) : String(result.returnValue));

    const summaryParts = [`Completed in ${result.executionTimeMs ?? 0} ms`];
    if (hasReturn) {
        summaryParts.push(`Return: ${formattedReturn}`);
    }
    if (rsList.length > 0) {
        summaryParts.push(`${rsList.length} result set(s)`);
    }
    if (ucList.length > 0) {
        summaryParts.push(`Update count(s): ${ucList.join(", ")}`);
    }
    if (outParams.length > 0) {
        summaryParts.push(`${outParams.length} OUT param(s)`);
    }
    if (els.sqlProcOutputSummary) {
        els.sqlProcOutputSummary.textContent = summaryParts.join(" · ");
    }

    els.sqlProcOutputBody.innerHTML = "";

    if (hasReturn) {
        const retBox = document.createElement("div");
        retBox.className = "sql-proc-kv-card";
        const valClass = result.returnValue == null ? "sql-proc-return-val sql-cell-null" : "sql-proc-return-val";
        retBox.innerHTML = `<span class="exposed-meta-label">Return Value</span><code class="${valClass}">${escapeHtml(formattedReturn)}</code>`;
        els.sqlProcOutputBody.appendChild(retBox);
    }

    if (outParams.length > 0) {
        const outCard = document.createElement("div");
        outCard.className = "sql-proc-kv-card";
        const rowsHtml = outParams.map(([k, v]) =>
            `<tr><td class="is-code">${escapeHtml(k)}</td>${v == null ? `<td class="sql-cell-null">NULL</td>` : `<td>${escapeHtml(typeof v === "object" ? JSON.stringify(v) : String(v))}</td>`}</tr>`
        ).join("");
        outCard.innerHTML = `<span class="exposed-meta-label">OUT Parameters</span><table class="sql-proc-result-table"><thead><tr><th>Parameter</th><th>Value</th></tr></thead><tbody>${rowsHtml}</tbody></table>`;
        els.sqlProcOutputBody.appendChild(outCard);
    }

    if (ucList.length > 0) {
        const ucBox = document.createElement("div");
        ucBox.className = "sql-proc-kv-card";
        ucBox.innerHTML = `<span class="exposed-meta-label">Rows Affected</span><span>${escapeHtml(ucList.join(", "))}</span>`;
        els.sqlProcOutputBody.appendChild(ucBox);
    }

    rsList.forEach((rs, idx) => {
        const wrap = document.createElement("div");
        wrap.className = "sql-proc-rs-wrap";
        const cols = Array.isArray(rs.columns) ? rs.columns : [];
        const rows = Array.isArray(rs.rows) ? rs.rows : [];
        const title = document.createElement("div");
        title.className = "form-hint";
        title.textContent = `Result Set #${idx + 1}: ${rows.length} row(s)${rs.truncated ? " (truncated)" : ""}`;
        wrap.appendChild(title);

        if (cols.length > 0) {
            const table = document.createElement("table");
            table.className = "sql-proc-result-table";
            const thead = `<thead><tr>${cols.map(c => `<th>${escapeHtml(c.name || c)}</th>`).join("")}</tr></thead>`;
            const tbody = rows.length === 0
                ? `<tbody><tr><td colspan="${cols.length}" class="form-hint">0 rows</td></tr></tbody>`
                : `<tbody>${rows.map(r => `<tr>${cols.map(c => {
                    const name = c.name || c;
                    const v = r[name];
                    if (v == null) return `<td class="sql-cell-null">NULL</td>`;
                    return `<td>${escapeHtml(typeof v === "object" ? JSON.stringify(v) : String(v))}</td>`;
                }).join("")}</tr>`).join("")}</tbody>`;
            table.innerHTML = thead + tbody;
            wrap.appendChild(table);
        }
        els.sqlProcOutputBody.appendChild(wrap);
    });

    if (els.sqlProcOutputBody.children.length === 0) {
        const done = document.createElement("div");
        done.className = "form-hint";
        done.textContent = "Executed successfully with no result sets or return value.";
        els.sqlProcOutputBody.appendChild(done);
    }
}

export async function openSqlProcedureView(datasourceId, procName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    lastProcResult = null;
    if (els.sqlProcOutputSection) els.sqlProcOutputSection.classList.add("hidden");
    setExecStatus("");

    state.activeView = {
        kind: "sql-proc",
        id: datasourceId,
        table: procName,
        meta: options.meta || null,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    resetPendingChanges();
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");

    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(datasourceId)}/procedures/${encodeURIComponent(procName)}`,
        {
            actionLabel: `Load procedure ${datasourceId}.${procName}`,
            isMutation: false
        }
    );
    if (!res.ok) {
        if (!options.suppressErrorBanner && !res.networkError) {
            showBanner("error", formatApiErrorMessage(res.data, res.status));
        }
        return false;
    }
    if (state.activeView?.kind === "sql-proc"
            && state.activeView.id === datasourceId
            && state.activeView.table === procName) {
        state.activeView.meta = res.data;
        state.activeView.table = res.data.name || procName;
        renderProcedureDetail(res.data);
        updateContextualControls();
        updateActiveSubtitle();
    }
    return true;
}

export async function executeActiveSqlProcedure() {
    if (state.activeView?.kind !== "sql-proc") return;
    const dsId = state.activeView.id;
    const procName = state.activeView.table;
    /** @type {Record<string, any>} */
    const namedParams = {};
    if (els.sqlProcParamsForm) {
        els.sqlProcParamsForm.querySelectorAll(".sql-proc-param-input").forEach(inp => {
            const name = inp.dataset.paramName;
            const raw = inp.value;
            if (name && raw !== "") {
                namedParams[name] = raw;
            }
        });
    }
    const maxRowsRaw = parseInt(els.sqlProcMaxRows?.value || "500", 10);
    const maxRows = Number.isFinite(maxRowsRaw) ? Math.max(1, Math.min(5000, maxRowsRaw)) : 500;
    setExecStatus("Executing…", "");
    if (els.sqlProcRunBtn) els.sqlProcRunBtn.disabled = true;

    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(dsId)}/procedures/${encodeURIComponent(procName)}/execute`,
        {
            method: "POST",
            body: JSON.stringify({ namedParams, maxRows }),
            actionLabel: `Execute ${dsId}.${procName}`,
            isMutation: true
        }
    );
    if (els.sqlProcRunBtn) els.sqlProcRunBtn.disabled = false;

    if (!res.ok) {
        const msg = formatApiErrorMessage(res.data, res.status);
        setExecStatus(`Error: ${msg}`, "error");
        showBanner("error", `Procedure execution failed: ${msg}`);
        return;
    }
    setExecStatus(`Executed in ${res.data.executionTimeMs ?? 0} ms.`, "ok");
    renderExecutionOutput(res.data);
}

export async function openCreateProcedureModal(datasourceId) {
    ensureSqlProcEditor();
    if (!els.sqlProcModal) return;
    state.sqlProcEditing = { datasourceId, name: null, isNew: true };
    if (els.sqlProcModalTitle) els.sqlProcModalTitle.textContent = `Create Stored Procedure / Function · ${datasourceId}`;
    if (els.sqlProcName) {
        els.sqlProcName.value = "";
        els.sqlProcName.disabled = false;
    }
    if (els.sqlProcType) els.sqlProcType.value = "FUNCTION";
    if (els.sqlProcDeleteBtn) els.sqlProcDeleteBtn.classList.add("hidden");
    if (els.sqlProcSubmitBtn) els.sqlProcSubmitBtn.textContent = "Create Routine";
    setSqlProcEditorValue("");
    setProcError("");
    openWorkspacePanel(els.sqlProcModal);
    await insertProcedureTemplate();
    els.sqlProcName?.focus();
}

export async function openEditProcedureModal(datasourceId, procName) {
    ensureSqlProcEditor();
    if (!els.sqlProcModal) return;
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(datasourceId)}/procedures/${encodeURIComponent(procName)}`,
        { actionLabel: `Inspect procedure ${datasourceId}.${procName}`, isMutation: false }
    );
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    const meta = res.data;
    state.sqlProcEditing = { datasourceId, name: meta.name, isNew: false };
    if (els.sqlProcModalTitle) els.sqlProcModalTitle.textContent = `Edit Routine · ${datasourceId}.${meta.name}`;
    if (els.sqlProcName) {
        els.sqlProcName.value = meta.name;
        els.sqlProcName.disabled = true;
    }
    if (els.sqlProcType) els.sqlProcType.value = String(meta.routineType || "FUNCTION").toUpperCase();
    if (els.sqlProcDeleteBtn) els.sqlProcDeleteBtn.classList.remove("hidden");
    if (els.sqlProcSubmitBtn) els.sqlProcSubmitBtn.textContent = "Save Routine";
    setSqlProcEditorValue(meta.definitionSql || "");
    setProcError("");
    openWorkspacePanel(els.sqlProcModal);
}

async function insertProcedureTemplate() {
    const ctx = state.sqlProcEditing;
    if (!ctx?.datasourceId) return;
    const name = (els.sqlProcName?.value || "sample_routine").trim() || "sample_routine";
    const routineType = els.sqlProcType?.value || "FUNCTION";
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(ctx.datasourceId)}/procedures/template?name=${encodeURIComponent(name)}&routineType=${encodeURIComponent(routineType)}`,
        { actionLabel: "Load routine template", isMutation: false }
    );
    if (!res.ok) {
        setProcError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    setSqlProcEditorValue(res.data?.templateSql || "");
}

async function submitSqlProcedureModal() {
    const ctx = state.sqlProcEditing;
    if (!ctx?.datasourceId) return;
    setProcError("");
    const name = (els.sqlProcName?.value || "").trim();
    const routineType = els.sqlProcType?.value || "FUNCTION";
    const definitionSql = getSqlProcEditorValue().trim();
    if (!name) {
        setProcError("Routine name is required.");
        return;
    }
    if (!definitionSql) {
        setProcError("Definition SQL is required.");
        return;
    }
    const res = ctx.isNew
        ? await apiJson(`/api/v1/datasources/${encodeURIComponent(ctx.datasourceId)}/procedures`, {
            method: "POST",
            body: JSON.stringify({ name, routineType, definitionSql, replaceIfExists: false }),
            actionLabel: `Create routine ${ctx.datasourceId}.${name}`,
            isMutation: true
        })
        : await apiJson(
            `/api/v1/datasources/${encodeURIComponent(ctx.datasourceId)}/procedures/${encodeURIComponent(ctx.name)}`,
            {
                method: "PUT",
                body: JSON.stringify({ routineType, definitionSql }),
                actionLabel: `Update routine ${ctx.datasourceId}.${ctx.name}`,
                isMutation: true
            }
        );
    if (!res.ok) {
        setProcError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const saved = res.data;
    closeWorkspacePanel(els.sqlProcModal);
    await loadSiteInfo({ autoOpenDefault: false });
    await openSqlProcedureView(ctx.datasourceId, saved.name, { meta: saved });
    showBanner("ok", `${ctx.isNew ? "Created" : "Updated"} ${saved.routineType.toLowerCase()} '${ctx.datasourceId}.${saved.name}' via Liquibase.`);
}

export async function dropSqlProcedure(datasourceId, procName) {
    if (!confirmDestructiveAction(`Drop SQL routine '${datasourceId}.${procName}'? (Recorded in Liquibase changelog and revertible.)`)) {
        return;
    }
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(datasourceId)}/procedures/${encodeURIComponent(procName)}`,
        {
            method: "DELETE",
            actionLabel: `Drop routine ${datasourceId}.${procName}`,
            isMutation: true
        }
    );
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    if (els.sqlProcModal && !els.sqlProcModal.classList.contains("hidden")) {
        closeWorkspacePanel(els.sqlProcModal);
    }
    if (state.activeView?.kind === "sql-proc"
            && state.activeView.id === datasourceId
            && state.activeView.table === procName) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadSiteInfo({ autoOpenDefault: false });
    showBanner("ok", `Dropped routine '${datasourceId}.${procName}' via Liquibase.`);
}

export function wireSqlProcEvents() {
    ensureSqlProcEditor();
    if (els.sqlProcModalClose) {
        els.sqlProcModalClose.addEventListener("click", () => closeWorkspacePanel(els.sqlProcModal));
    }
    if (els.sqlProcTemplateBtn) {
        els.sqlProcTemplateBtn.addEventListener("click", () => void insertProcedureTemplate());
    }
    if (els.sqlProcSubmitBtn) {
        els.sqlProcSubmitBtn.addEventListener("click", () => void submitSqlProcedureModal());
    }
    if (els.sqlProcDeleteBtn) {
        els.sqlProcDeleteBtn.addEventListener("click", () => {
            const ctx = state.sqlProcEditing;
            if (ctx?.datasourceId && ctx?.name) {
                void dropSqlProcedure(ctx.datasourceId, ctx.name);
            }
        });
    }
    if (els.sqlProcRunBtn) {
        els.sqlProcRunBtn.addEventListener("click", () => void executeActiveSqlProcedure());
    }
    if (els.execSqlProcBtn) {
        els.execSqlProcBtn.addEventListener("click", () => void executeActiveSqlProcedure());
    }
    if (els.editSqlProcBtn) {
        els.editSqlProcBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "sql-proc") {
                void openEditProcedureModal(state.activeView.id, state.activeView.table);
            }
        });
    }
    if (els.openSqlProcSessionBtn) {
        els.openSqlProcSessionBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "sql-proc") {
                void appActions.openSqlSessionPanel?.(state.activeView.id);
            }
        });
    }
    if (els.deleteSqlProcBtn) {
        els.deleteSqlProcBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "sql-proc") {
                void dropSqlProcedure(state.activeView.id, state.activeView.table);
            }
        });
    }
    if (els.sqlProcDetailCopyBtn) {
        els.sqlProcDetailCopyBtn.addEventListener("click", async () => {
            const uri = els.sqlProcDetailUri?.textContent || "";
            if (!uri) return;
            await copyText(uri);
            showBanner("ok", `Copied ${uri}`);
        });
    }
    if (els.sqlProcCopyJsonBtn) {
        els.sqlProcCopyJsonBtn.addEventListener("click", async () => {
            if (!lastProcResult) return;
            await copyText(JSON.stringify(lastProcResult, null, 2));
            showBanner("ok", "Copied procedure result JSON.");
        });
    }
}
