import {
    FORM_WIDGET_TYPES,
    ACTION_TYPES
} from "./constants.js";
import { normalizeUpdateId } from "./actions.js";
import {
    setElementClass,
    formatCellRef,
    escapeHtmlLocal,
    inferSubformLinkMode,
    formatPredicateIdent,
    resolveDatasourceApiPaths,
    getAllDatasourceEntries,
    findSchemaLookupForField,
    parseWidgetOptionsText,
    parseKeyValueLines,
    isFieldWidgetBindable
} from "./helpers.js";
import { upgradeTextareaToCodeEditor } from "../app/cm-toolbar.js";
import { createInlineFilterFieldBuilder } from "../shared/filter-expression-builder.js";

/**
 * @typedef {import('../forms-ui.js').FormsController} FormsController
 */

export class FormInspector {
    /**
     * @param {FormsController} ctrl
     */
    constructor(ctrl) {
        /** @type {FormsController} */
        this.ctrl = ctrl;
        /** @type {{ widgetProps: any, subformPred: any, subformExtraPred: any }} */
        this.inlineEditors = { widgetProps: null, subformPred: null, subformExtraPred: null };
        /** @type {Record<string, any>} */
        this.inlineFilterBuilders = {};
        /** @type {number|null} */
        this.inlineSyncTimer = null;
    }

    destroyInlineEditors() {
        if (this.inlineSyncTimer !== null) {
            window.clearTimeout(this.inlineSyncTimer);
            this.inlineSyncTimer = null;
        }
        this.inlineFilterBuilders = {};
        for (const key of ["widgetProps", "subformPred", "subformExtraPred"]) {
            if (this.inlineEditors[key]) {
                try {
                    this.inlineEditors[key].destroy();
                } catch {
                    // ignore
                }
                this.inlineEditors[key] = null;
            }
        }
    }

    isInspectorOpen() {
        return Boolean(this.ctrl.editorState.inspectorOpen);
    }

    syncInspectorDrawerState() {
        const e = this.ctrl.getEls();
        const isVisual = this.ctrl.editorState.mode === "VISUAL";
        const open = Boolean(this.ctrl.editorState.inspectorOpen && isVisual);
        if (e.formEditorInspectorDrawer) {
            e.formEditorInspectorDrawer.classList.toggle("is-open", open);
            e.formEditorInspectorDrawer.setAttribute("aria-hidden", open ? "false" : "true");
            e.formEditorInspectorDrawer.inert = !open;
        }
        if (e.formEditorInspectorBackdrop) {
            e.formEditorInspectorBackdrop.classList.toggle("is-open", open);
            e.formEditorInspectorBackdrop.setAttribute("aria-hidden", open ? "false" : "true");
        }
        if (e.formEditorInspectorEdgeTab) {
            e.formEditorInspectorEdgeTab.classList.toggle("hidden", !isVisual || open);
        }
        if (e.formEditorInspectorEdgeCell) {
            e.formEditorInspectorEdgeCell.textContent = formatCellRef(
                this.ctrl.editorState.selectedRow,
                this.ctrl.editorState.selectedCol
            );
        }
        if (e.formEditorPropertiesBtn) {
            e.formEditorPropertiesBtn.classList.toggle("active", open);
            e.formEditorPropertiesBtn.setAttribute("aria-expanded", open ? "true" : "false");
        }
    }

    openInspector({ focus = true } = {}) {
        if (this.ctrl.editorState.mode !== "VISUAL") return;
        this.ctrl.editorState.inspectorOpen = true;
        this.renderCellInspector();
        this.syncInspectorDrawerState();
        if (focus) {
            this.ctrl.getEls().formEditorInspectorDrawer?.focus({ preventScroll: true });
        }
    }

    closeInspector({ restoreFocus = false } = {}) {
        this.destroyInlineEditors();
        this.ctrl.editorState.inspectorOpen = false;
        this.syncInspectorDrawerState();
        if (restoreFocus) {
            const r = this.ctrl.editorState.selectedRow;
            const c = this.ctrl.editorState.selectedCol;
            const canvas = this.ctrl.getEls().formEditorGridCanvas;
            const cellEl = canvas?.querySelector(`.form-design-cell[data-row="${r}"][data-col="${c}"]`);
            cellEl?.focus({ preventScroll: true });
        }
    }

    toggleInspector() {
        if (this.isInspectorOpen()) {
            this.closeInspector({ restoreFocus: true });
        } else {
            this.openInspector();
        }
    }

    setInspectorError(msg) {
        const el = document.getElementById("cell-insp-error");
        if (el) {
            if (!msg) {
                el.classList.add("hidden");
                el.textContent = "";
            } else {
                el.textContent = msg;
                el.classList.remove("hidden");
            }
        }
        this.ctrl.designerEditor.setEditorError(msg);
    }

    renderCellInspector() {
        const inspector = this.ctrl.getEls().formEditorCellInspector;
        const d = this.ctrl.editorState.draft;
        if (!inspector) return;
        this.destroyInlineEditors();

        const norm = this.ctrl.designerCanvas.getNormalizedSelection();
        const r = this.ctrl.editorState.selectedRow;
        const c = this.ctrl.editorState.selectedCol;
        const existing = (d.cells || []).find(cell => cell.row === r && cell.column === c)
            || { row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "EMPTY" };
        const defaultRowSpan = existing.rowSpan || (norm.maxRow - norm.minRow + 1) || 1;
        const defaultColSpan = existing.colSpan || (norm.maxCol - norm.minCol + 1) || 1;

        const kind = existing.contentKind || "EMPTY";
        const w = existing.widget || { type: "TEXT_INPUT", properties: {}, options: [], visible: true };
        const wp = w.properties || {};
        const wv = w.validation || {};
        const wa = w.alignment || {};
        const sf = existing.subform || { formId: "", fieldMappings: {}, scrollable: true, displayMode: "SINGLE" };
        const sfLinkMode = inferSubformLinkMode(sf);
        const sfInitFkMappingsJson = JSON.stringify(sf.fieldMappings || {});
        const sfHasInitFk = Boolean(sf.foreignKeyName) || Object.keys(sf.fieldMappings || {}).length > 0;
        const sfInitFkLabel = sf.foreignKeyName
            ? `${sf.foreignKeyName}: ${Object.entries(sf.fieldMappings || {}).map(([p, cCol]) => `${p} → ${cCol}`).join(", ") || "FK"}`
            : (Object.keys(sf.fieldMappings || {}).length > 0
                ? Object.entries(sf.fieldMappings || {}).map(([p, cCol]) => `${p} → ${cCol}`).join(", ")
                : "");
        const otherForms = (this.ctrl.deps.getCellInfo()?.forms || [])
            .filter(f => !d.id || String(f.id).toLowerCase() !== String(d.id).toLowerCase());
        const colOptionsDatalist = this.ctrl.editorState.boundColumns
            .map(col => `<option value="${escapeHtmlLocal(col.name)}"></option>`).join("");
        const customTypes = this.ctrl.deps.getCellInfo()?.datasheetTypes || this.ctrl.deps.getCellInfo()?.types || [];
        const dsEntries = getAllDatasourceEntries(this.ctrl.deps.getCellInfo());

        const optionsText = (w.options || [])
            .map(o => (o.label && o.label !== o.value) ? `${o.value}:${o.label}` : o.value)
            .join("\n");
        const colorMapText = wp.colorMap && typeof wp.colorMap === "object"
            ? Object.entries(wp.colorMap).map(([k, v]) => `${k}:${v}`).join("\n")
            : "";

        const wType = String(w.type || "TEXT_INPUT").toUpperCase();
        const lkpObj = w.lookup || (wp.lookupDatasourceId ? {
            sourceType: "TABLE",
            allowCustomValue: false,
            targetDatasourceId: wp.lookupDatasourceId,
            targetTable: wp.lookupTableName,
            valueColumn: wp.lookupValueColumn || null,
            displayColumns: wp.lookupLabelColumn ? [wp.lookupLabelColumn] : []
        } : { sourceType: "AUTO", allowCustomValue: false });
        const lkpMode = String(lkpObj.sourceType || "AUTO").toUpperCase();
        const lkpAllowCustom = Boolean(lkpObj.allowCustomValue);
        const lkpStaticText = Array.isArray(lkpObj.staticOptions)
            ? lkpObj.staticOptions.map(o => (o.label && o.label !== o.value) ? `${o.value}:${o.label}` : String(o.value ?? "")).join("\n")
            : "";
        const lkpDispCols = Array.isArray(lkpObj.displayColumns) ? lkpObj.displayColumns.join(", ") : "";
        const schemaLkpInfo = w.fieldName && this.ctrl.editorState.boundSchema
            ? findSchemaLookupForField(this.ctrl.editorState.boundSchema, w.fieldName)
            : null;
        const autoLookupSummary = schemaLkpInfo
            ? `Inherited datasource lookup: ${schemaLkpInfo.targetDatasourceId || "self"} / ${schemaLkpInfo.targetTable || "?"} (${schemaLkpInfo.valueColumn || "id"})`
            : "No datasource lookup defined on this column.";
        const kindPillText = kind === "WIDGET" ? wType : kind;
        const hasLookupConfigured = lkpMode !== "AUTO" || lkpAllowCustom;
        const hasValidationConfigured = [
            wv.minLength, wv.maxLength, wv.min, wv.max, wv.step, wv.pattern, wv.customType, wv.message
        ].some(x => x != null && x !== "");
        const hasConditionalConfigured = Boolean(wp.visibleWhen || wp.readOnlyWhen || wp.requiredWhen);
        const hasAdvancedConfigured = Boolean(
            w.tooltip
            || w.widgetId
            || w.visible === false
            || wp.hideLabel
            || (wa.horizontal && wa.horizontal !== "STRETCH")
            || (wa.vertical && wa.vertical !== "MIDDLE")
        );
        const btnAction = String(wp.action || "SUBMIT").toUpperCase();
        const availableUpdates = Array.isArray(this.ctrl.deps.getCellInfo()?.updates)
            ? this.ctrl.deps.getCellInfo().updates
            : [];
        const savedUpdateId = normalizeUpdateId(wp.updateId || "");
        const matchedUpdate = savedUpdateId
            ? availableUpdates.find(u => normalizeUpdateId(u?.id).toLowerCase() === savedUpdateId.toLowerCase()) || null
            : null;
        const formFieldNamesSet = new Set();
        for (const col of this.ctrl.editorState.boundColumns || []) {
            if (col?.name) formFieldNamesSet.add(String(col.name));
        }
        for (const cell of d.cells || []) {
            if (cell?.contentKind === "WIDGET" && cell.widget?.fieldName) {
                formFieldNamesSet.add(String(cell.widget.fieldName));
            }
        }
        const updateFieldDatalistHtml = Array.from(formFieldNamesSet)
            .map(fn => `<option value="{{${escapeHtmlLocal(fn)}}}"></option>`)
            .join("");
        const updateParamDatalistHtml = (matchedUpdate?.parameters || [])
            .map(p => `<option value="${escapeHtmlLocal(p.name)}"></option>`)
            .join("");
        const updateContinueVal = wp.continueOnError === true ? "true" : (wp.continueOnError === false ? "false" : "");

        inspector.innerHTML = `
            <div class="form-insp-drawer-header">
                <div class="form-insp-drawer-title-group">
                    <span class="ds-section-label">Cell ${formatCellRef(r, c)} (${r}, ${c})</span>
                    <span id="cell-insp-kind-pill" class="form-insp-kind-pill">${escapeHtmlLocal(kindPillText)}</span>
                </div>
                <div class="form-grid-toolbar">
                    <button id="cell-insp-copy-btn" type="button" class="btn-mini" title="Copy cell">Copy</button>
                    <button id="cell-insp-paste-btn" type="button" class="btn-mini" title="Paste copied cell"${this.ctrl.editorState.clipboardCell ? "" : " disabled"}>Paste</button>
                    <button id="cell-insp-clear-btn" type="button" class="btn-mini">Clear</button>
                    <button id="cell-insp-close-btn" type="button" class="btn-mini form-insp-close-btn" title="Done (Escape)" aria-label="Close cell properties">✕</button>
                </div>
            </div>
            <div class="form-insp-drawer-body">
            <div class="form-grid-3">
                <label class="form-field">
                    <span>Content</span>
                    <select id="cell-insp-kind">
                        <option value="EMPTY"${kind === "EMPTY" ? " selected" : ""}>EMPTY</option>
                        <option value="WIDGET"${kind === "WIDGET" ? " selected" : ""}>WIDGET</option>
                        <option value="SUBFORM"${kind === "SUBFORM" ? " selected" : ""}>SUBFORM</option>
                    </select>
                </label>
                <label class="form-field">
                    <span>Row Span</span>
                    <input id="cell-insp-rowspan" type="number" min="1" max="${Math.max(1, d.rows.length - r)}" value="${defaultRowSpan}">
                </label>
                <label class="form-field">
                    <span>Col Span</span>
                    <input id="cell-insp-colspan" type="number" min="1" max="${Math.max(1, d.columns.length - c)}" value="${defaultColSpan}">
                </label>
            </div>
            <div id="cell-insp-widget-fields" class="form-insp-section-stack${kind === "WIDGET" ? "" : " hidden"}">
                <div class="form-grid">
                    <label class="form-field">
                        <span>Widget Type</span>
                        <select id="cell-insp-widget-type">
                            ${FORM_WIDGET_TYPES.map(t => `<option value="${t}"${wType === t ? " selected" : ""}>${t}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field">
                        <span>Label / Text</span>
                        <input id="cell-insp-widget-label" type="text" value="${escapeHtmlLocal(w.label ?? wp.text ?? "")}" placeholder="Field label or button text">
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Field Name</span>
                        <input id="cell-insp-widget-field" list="cell-insp-field-datalist" type="text" value="${escapeHtmlLocal(w.fieldName || "")}" placeholder="column_name">
                        <datalist id="cell-insp-field-datalist">${colOptionsDatalist}</datalist>
                    </label>
                    <label class="form-field">
                        <span>Placeholder</span>
                        <input id="cell-insp-widget-placeholder" type="text" value="${escapeHtmlLocal(w.placeholder || "")}">
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Default Value</span>
                        <input id="cell-insp-widget-default" type="text" value="${escapeHtmlLocal(w.defaultValue == null ? "" : (typeof w.defaultValue === "string" ? w.defaultValue : JSON.stringify(w.defaultValue)))}">
                    </label>
                    <label class="form-field">
                        <span>Options (<code>val:label</code> per line)</span>
                        <textarea id="cell-insp-widget-options" rows="2" placeholder="DRAFT:Draft&#10;ACTIVE:Active">${escapeHtmlLocal(optionsText)}</textarea>
                    </label>
                </div>
                <div class="form-grid-3">
                    <label class="form-check"><input id="cell-insp-widget-req" type="checkbox"${w.required ? " checked" : ""}><span>Required</span></label>
                    <label class="form-check"><input id="cell-insp-widget-ro" type="checkbox"${w.readOnly ? " checked" : ""}><span>Read-only</span></label>
                    <label class="form-check"><input id="cell-insp-widget-dis" type="checkbox"${w.disabled ? " checked" : ""}><span>Disabled</span></label>
                </div>

                <div id="cell-insp-ctx-section" class="form-insp-ctx-section">
                    <div class="form-insp-ctx${wType === "COMPUTED" ? "" : " hidden"}" data-ctx-types="COMPUTED">
                        <label class="form-field">
                            <span>Formula Expression</span>
                            <input id="cell-insp-formula" type="text" value="${escapeHtmlLocal(wp.formula || "")}" placeholder="SUBFORM_SUM('orderitems-subform', 'quantity') * unit_price">
                        </label>
                        <div class="form-grid-3">
                            <label class="form-field">
                                <span>Format</span>
                                <select id="cell-insp-fmt">
                                    <option value="text"${(wp.format || "text") === "text" ? " selected" : ""}>Text</option>
                                    <option value="number"${wp.format === "number" ? " selected" : ""}>Number</option>
                                    <option value="currency"${wp.format === "currency" ? " selected" : ""}>Currency</option>
                                    <option value="percent"${wp.format === "percent" ? " selected" : ""}>Percent</option>
                                </select>
                            </label>
                            <label class="form-field">
                                <span>Decimals</span>
                                <input id="cell-insp-decimals" type="number" min="0" max="8" value="${wp.decimals ?? ""}">
                            </label>
                            <label class="form-field">
                                <span>Symbol / Prefix</span>
                                <input id="cell-insp-currency" type="text" value="${escapeHtmlLocal(wp.currencySymbol ?? wp.prefix ?? "")}" placeholder="$">
                            </label>
                        </div>
                    </div>

                    <details id="cell-insp-lookup-details" class="form-inspector-details form-insp-ctx${isFieldWidgetBindable(wType) ? "" : " hidden"}" data-ctx-types="TEXT_INPUT TEXT_AREA NUMBER_INPUT SELECT LOOKUP RADIO_GROUP UUID_INPUT DATE_PICKER DATETIME_PICKER CHECKBOX TOGGLE SLIDER RATING"${(wType === "LOOKUP" || hasLookupConfigured) ? " open" : ""}>
                        <summary>Field Lookup${hasLookupConfigured ? `<span class="form-insp-summary-dot" title="Configured"></span>` : ""}</summary>
                        <div class="form-details-body">
                        <div class="form-grid">
                            <label class="form-field">
                                <span>Lookup Source</span>
                                <select id="cell-insp-lookup-mode">
                                    <option value="AUTO"${lkpMode === "AUTO" ? " selected" : ""}>AUTO (Inherit datasource lookup)</option>
                                    <option value="NONE"${lkpMode === "NONE" ? " selected" : ""}>NONE (Disable datasource lookup)</option>
                                    <option value="STATIC"${lkpMode === "STATIC" ? " selected" : ""}>STATIC (Custom option list)</option>
                                    <option value="TABLE"${lkpMode === "TABLE" ? " selected" : ""}>TABLE (Datasource table)</option>
                                    <option value="CODE"${lkpMode === "CODE" ? " selected" : ""}>CODE (Polyglot plugin)</option>
                                </select>
                            </label>
                            <label class="form-check" style="margin-top:18px;">
                                <input id="cell-insp-lookup-allow-custom" type="checkbox"${lkpAllowCustom ? " checked" : ""}>
                                <span>Allow custom values</span>
                            </label>
                        </div>
                        <div id="cell-insp-lookup-auto-hint" class="form-hint${lkpMode === "AUTO" ? "" : " hidden"}" data-lkp-panel="AUTO">${escapeHtmlLocal(autoLookupSummary)}</div>
                        <div class="${lkpMode === "STATIC" ? "" : "hidden"}" data-lkp-panel="STATIC">
                            <label class="form-field">
                                <span>Static Lookup Options (<code>value:Label</code> per line)</span>
                                <textarea id="cell-insp-lookup-static" rows="3" placeholder="OPT1:Option One&#10;OPT2:Option Two">${escapeHtmlLocal(lkpStaticText)}</textarea>
                            </label>
                        </div>
                        <div class="${lkpMode === "TABLE" ? "" : "hidden"}" data-lkp-panel="TABLE">
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Target Datasource</span>
                                    <select id="cell-insp-lookup-ds">
                                        <option value="">— Select —</option>
                                        ${dsEntries.map(e => `<option value="${escapeHtmlLocal(e.id)}"${String(lkpObj.targetDatasourceId || "").toLowerCase() === e.id.toLowerCase() ? " selected" : ""}>${escapeHtmlLocal(e.label)}</option>`).join("")}
                                    </select>
                                </label>
                                <label class="form-field">
                                    <span>Target Table</span>
                                    <input id="cell-insp-lookup-table" type="text" value="${escapeHtmlLocal(lkpObj.targetTable || "")}" placeholder="Locations">
                                </label>
                            </div>
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Value Column</span>
                                    <input id="cell-insp-lookup-valcol" type="text" value="${escapeHtmlLocal(lkpObj.valueColumn || "")}" placeholder="id">
                                </label>
                                <label class="form-field">
                                    <span>Display Columns (comma-separated)</span>
                                    <input id="cell-insp-lookup-dispcols" type="text" value="${escapeHtmlLocal(lkpDispCols)}" placeholder="name, code">
                                </label>
                            </div>
                        </div>
                        <div class="${lkpMode === "CODE" ? "" : "hidden"}" data-lkp-panel="CODE">
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Lookup Plugin Name</span>
                                    <input id="cell-insp-lookup-plugin" type="text" value="${escapeHtmlLocal(lkpObj.pluginName || "")}" placeholder="custom-lookup">
                                </label>
                                <label class="form-field">
                                    <span>Runtime</span>
                                    <select id="cell-insp-lookup-runtime">
                                        <option value=""${!lkpObj.runtime ? " selected" : ""}>Auto</option>
                                        <option value="jvm-inprocess"${lkpObj.runtime === "jvm-inprocess" ? " selected" : ""}>Java (In-Process)</option>
                                        <option value="jvm-container"${lkpObj.runtime === "jvm-container" ? " selected" : ""}>Java (Container)</option>
                                        <option value="python"${lkpObj.runtime === "python" ? " selected" : ""}>Python</option>
                                        <option value="js"${lkpObj.runtime === "js" ? " selected" : ""}>JavaScript / Node.js</option>
                                    </select>
                                </label>
                            </div>
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Git Repo (optional)</span>
                                    <input id="cell-insp-lookup-git-repo" type="text" value="${escapeHtmlLocal(lkpObj.gitRepo || "")}">
                                </label>
                                <label class="form-field">
                                    <span>Git Commit Hash</span>
                                    <input id="cell-insp-lookup-git-commit" type="text" value="${escapeHtmlLocal(lkpObj.gitCommitHash || "")}">
                                </label>
                            </div>
                        </div>
                        <div class="form-grid-toolbar">
                            <button id="cell-insp-lookup-test-btn" type="button" class="btn-mini">Test Lookup</button>
                            <span id="cell-insp-lookup-preview" class="form-hint"></span>
                        </div>
                        </div>
                    </details>

                    <div class="form-insp-ctx${wType === "BUTTON" ? "" : " hidden"}" data-ctx-types="BUTTON">
                        <div class="form-grid">
                            <label class="form-field">
                                <span>Button Action</span>
                                <select id="cell-insp-btn-action">
                                    ${ACTION_TYPES.map(a => `<option value="${a}"${btnAction === a ? " selected" : ""}>${a}</option>`).join("")}
                                </select>
                            </label>
                            <label class="form-field">
                                <span>Variant</span>
                                <select id="cell-insp-btn-variant">
                                    <option value="primary"${(wp.variant || "primary") === "primary" ? " selected" : ""}>Primary</option>
                                    <option value="secondary"${wp.variant === "secondary" ? " selected" : ""}>Secondary</option>
                                    <option value="danger"${wp.variant === "danger" ? " selected" : ""}>Danger</option>
                                </select>
                            </label>
                        </div>
                        <div id="cell-insp-btn-other-fields" class="${btnAction === "RUN_UPDATE" ? "hidden" : ""}">
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Endpoint Path / Target Form / URI</span>
                                    <input id="cell-insp-btn-target" type="text" value="${escapeHtmlLocal(wp.endpointPath || wp.targetFormId || wp.targetUri || "")}" placeholder="/endpoints/quotes/{{sku}} or formId">
                                </label>
                                <label class="form-field">
                                    <span>HTTP Method (for CALL_ENDPOINT)</span>
                                    <select id="cell-insp-btn-method">
                                        ${["GET", "POST", "PUT", "PATCH", "DELETE"].map(m => `<option value="${m}"${String(wp.endpointCall?.method || wp.httpMethod || "GET").toUpperCase() === m ? " selected" : ""}>${m}</option>`).join("")}
                                    </select>
                                </label>
                            </div>
                            ${wp.endpointCall ? `<div class="form-hint">Bound endpoint call: <code>${escapeHtmlLocal(wp.endpointCall.scope === "REST_OPERATION" ? `rest:${wp.endpointCall.restId} · ${wp.endpointCall.operationName || wp.endpointCall.pathTemplate}` : `/endpoints${wp.endpointCall.pathTemplate || ""}`)}</code> (${escapeHtmlLocal(wp.endpointCall.bodyMode || "NONE")})</div>` : ""}
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Set Fields JSON (for SET_FIELDS)</span>
                                    <input id="cell-insp-btn-setfields" type="text" value="${escapeHtmlLocal(wp.setFields ? JSON.stringify(wp.setFields) : "")}" placeholder='{"status":"APPROVED"}'>
                                </label>
                            </div>
                            <label class="form-field">
                                <span>Code-Behind Handler (for CODE_BEHIND)</span>
                                <div class="input-action-row">
                                    <input id="cell-insp-btn-handler" type="text" value="${escapeHtmlLocal(wp.handlerName || "")}" placeholder="btnCalculate_Click">
                                    <button type="button" id="cell-insp-btn-edit-handler" class="btn-mini" title="Jump to this handler in Code Workbench">Edit Handler</button>
                                </div>
                            </label>
                        </div>
                        <div id="cell-insp-btn-run-update-panel" class="form-btn-update-panel${btnAction === "RUN_UPDATE" ? "" : " hidden"}">
                            <label class="form-field">
                                <span>Target Update</span>
                                <select id="cell-insp-btn-update-id">
                                    <option value="">— Select an Update —</option>
                                    ${availableUpdates.map(u => {
                                        const uid = normalizeUpdateId(u?.id);
                                        const label = `${uid} (${u.operation || "INSERT"}: ${u.sourceDatasourceId || "?"}/${u.sourceTableName || "?"} → ${u.targetDatasourceId || "?"}/${u.targetTableName || "?"})`;
                                        return `<option value="${escapeHtmlLocal(uid)}"${savedUpdateId.toLowerCase() === uid.toLowerCase() ? " selected" : ""}>${escapeHtmlLocal(label)}</option>`;
                                    }).join("")}
                                    ${savedUpdateId && !matchedUpdate ? `<option value="${escapeHtmlLocal(savedUpdateId)}" selected>${escapeHtmlLocal(savedUpdateId)} (unresolved)</option>` : ""}
                                </select>
                            </label>
                            <div id="cell-insp-btn-update-summary" class="form-hint"></div>
                            <div class="subpanel-header-row" style="margin-top:4px;">
                                <span class="form-hint">Parameter Mappings (literal, <code>{{field}}</code>, or <code>=expr</code>)</span>
                                <div class="inline-actions">
                                    <button id="cell-insp-btn-update-autofill-params" type="button" class="btn-mini" title="Add rows for the selected Update's parameters">Auto-fill Params</button>
                                    <button id="cell-insp-btn-update-add-param" type="button" class="btn-mini">+ Add Param</button>
                                </div>
                            </div>
                            <div id="cell-insp-btn-update-params" class="form-subform-mapping-list"></div>
                            <datalist id="cell-insp-btn-update-param-datalist">${updateParamDatalistHtml}</datalist>
                            <datalist id="cell-insp-btn-update-field-datalist">${updateFieldDatalistHtml}</datalist>
                            <div class="form-grid">
                                <label class="form-check"><input id="cell-insp-btn-update-confirm" type="checkbox"${wp.confirm ? " checked" : ""}><span>Confirm before running</span></label>
                                <label class="form-check"><input id="cell-insp-btn-update-dryrun" type="checkbox"${wp.dryRun ? " checked" : ""}><span>Dry-run preview mode</span></label>
                            </div>
                            <div class="form-grid">
                                <label class="form-check"><input id="cell-insp-btn-update-refresh" type="checkbox"${wp.refreshForm !== false ? " checked" : ""}><span>Refresh form after execution</span></label>
                                <label class="form-check"><input id="cell-insp-btn-update-showresult" type="checkbox"${wp.showResult !== false ? " checked" : ""}><span>Show result drawer</span></label>
                            </div>
                            <div class="form-grid">
                                <label class="form-field">
                                    <span>Confirm Message (optional)</span>
                                    <input id="cell-insp-btn-update-confirm-msg" type="text" value="${escapeHtmlLocal(wp.confirmMessage || "")}" placeholder="Run restock for {{sku}}?">
                                </label>
                                <label class="form-field">
                                    <span>Error Handling</span>
                                    <select id="cell-insp-btn-update-continue">
                                        <option value=""${updateContinueVal === "" ? " selected" : ""}>Update default</option>
                                        <option value="false"${updateContinueVal === "false" ? " selected" : ""}>Rollback on error</option>
                                        <option value="true"${updateContinueVal === "true" ? " selected" : ""}>Continue on error</option>
                                    </select>
                                </label>
                            </div>
                        </div>
                    </div>

                    <div class="form-insp-ctx${wType === "LABEL" ? "" : " hidden"}" data-ctx-types="LABEL">
                        <label class="form-field">
                            <span>Label Style</span>
                            <select id="cell-insp-lbl-style">
                                <option value=""${!wp.style ? " selected" : ""}>Normal</option>
                                <option value="h1"${wp.style === "h1" ? " selected" : ""}>Heading 1</option>
                                <option value="h2"${wp.style === "h2" ? " selected" : ""}>Heading 2</option>
                                <option value="subtitle"${wp.style === "subtitle" ? " selected" : ""}>Subtitle</option>
                                <option value="callout"${wp.style === "callout" ? " selected" : ""}>Callout</option>
                            </select>
                        </label>
                    </div>

                    <div class="form-insp-ctx${wType === "RATING" ? "" : " hidden"}" data-ctx-types="RATING">
                        <label class="form-field">
                            <span>Max Stars</span>
                            <input id="cell-insp-max-stars" type="number" min="1" max="10" value="${wp.maxStars ?? 5}">
                        </label>
                    </div>

                    <div class="form-insp-ctx${wType === "BADGE" ? "" : " hidden"}" data-ctx-types="BADGE">
                        <div class="form-grid">
                            <label class="form-field">
                                <span>Template (optional)</span>
                                <input id="cell-insp-badge-tmpl" type="text" value="${escapeHtmlLocal(wp.template || "")}" placeholder="{{status}}">
                            </label>
                            <label class="form-field">
                                <span>Color Map (<code>val:green|amber|red|blue</code>)</span>
                                <textarea id="cell-insp-badge-colors" rows="2" placeholder="OPEN:green&#10;CLOSED:red">${escapeHtmlLocal(colorMapText)}</textarea>
                            </label>
                        </div>
                    </div>

                    <div class="form-insp-ctx${wType === "PROGRESS" ? "" : " hidden"}" data-ctx-types="PROGRESS">
                        <div class="form-grid-3">
                            <label class="form-field">
                                <span>Formula (optional)</span>
                                <input id="cell-insp-prog-formula" type="text" value="${escapeHtmlLocal(wp.formula || "")}">
                            </label>
                            <label class="form-field">
                                <span>Min</span>
                                <input id="cell-insp-prog-min" type="number" value="${wp.min ?? 0}">
                            </label>
                            <label class="form-field">
                                <span>Max</span>
                                <input id="cell-insp-prog-max" type="number" value="${wp.max ?? 100}">
                            </label>
                        </div>
                    </div>

                    <div class="form-insp-ctx${wType === "UUID_INPUT" ? "" : " hidden"}" data-ctx-types="UUID_INPUT">
                        <label class="form-check">
                            <input id="cell-insp-uuid-autogen" type="checkbox"${wp.autoGenerate ? " checked" : ""}>
                            <span>Auto-generate UUID v4 on new records</span>
                        </label>
                    </div>
                </div>

                <details id="cell-insp-validation-details" class="form-inspector-details">
                    <summary>Validation Constraints${hasValidationConfigured ? `<span class="form-insp-summary-dot" title="Configured"></span>` : ""}</summary>
                    <div class="form-details-body">
                        <div class="form-grid-3">
                            <label class="form-field"><span>Min Length</span><input id="cell-insp-val-minlen" type="number" min="0" value="${wv.minLength ?? ""}"></label>
                            <label class="form-field"><span>Max Length</span><input id="cell-insp-val-maxlen" type="number" min="0" value="${wv.maxLength ?? ""}"></label>
                            <label class="form-field"><span>Custom Type</span>
                                <select id="cell-insp-val-customtype">
                                    <option value="">— None —</option>
                                    ${customTypes.map(t => `<option value="${escapeHtmlLocal(t.name)}"${String(wv.customType || "").toUpperCase() === String(t.name).toUpperCase() ? " selected" : ""}>${escapeHtmlLocal(t.name)}</option>`).join("")}
                                </select>
                            </label>
                        </div>
                        <div class="form-grid-3">
                            <label class="form-field"><span>Min Value</span><input id="cell-insp-val-min" type="number" step="any" value="${wv.min ?? ""}"></label>
                            <label class="form-field"><span>Max Value</span><input id="cell-insp-val-max" type="number" step="any" value="${wv.max ?? ""}"></label>
                            <label class="form-field"><span>Step</span><input id="cell-insp-val-step" type="number" step="any" min="0.0001" value="${wv.step ?? ""}"></label>
                        </div>
                        <div class="form-grid">
                            <label class="form-field"><span>Regex Pattern</span><input id="cell-insp-val-pattern" type="text" value="${escapeHtmlLocal(wv.pattern || "")}"></label>
                            <label class="form-field"><span>Error Message</span><input id="cell-insp-val-msg" type="text" value="${escapeHtmlLocal(wv.message || "")}"></label>
                        </div>
                    </div>
                </details>

                <details id="cell-insp-conditional-details" class="form-inspector-details">
                    <summary>Conditional Rules${hasConditionalConfigured ? `<span class="form-insp-summary-dot" title="Configured"></span>` : ""}</summary>
                    <div class="form-details-body">
                        <div class="form-field">
                            <div class="fb-field-header">
                                <label for="cell-insp-cond-visible">Visible When</label>
                                <div id="cell-insp-cond-visible-toggle"></div>
                            </div>
                            <input id="cell-insp-cond-visible" type="text" value="${escapeHtmlLocal(wp.visibleWhen || "")}" placeholder="status != 'CLOSED'">
                            <div id="cell-insp-cond-visible-builder" class="rpt-fb-panel rpt-fb-inline hidden"></div>
                        </div>
                        <div class="form-field">
                            <div class="fb-field-header">
                                <label for="cell-insp-cond-ro">Read-Only When</label>
                                <div id="cell-insp-cond-ro-toggle"></div>
                            </div>
                            <input id="cell-insp-cond-ro" type="text" value="${escapeHtmlLocal(wp.readOnlyWhen || "")}" placeholder="!$isNew">
                            <div id="cell-insp-cond-ro-builder" class="rpt-fb-panel rpt-fb-inline hidden"></div>
                        </div>
                        <div class="form-field">
                            <div class="fb-field-header">
                                <label for="cell-insp-cond-req">Required When</label>
                                <div id="cell-insp-cond-req-toggle"></div>
                            </div>
                            <input id="cell-insp-cond-req" type="text" value="${escapeHtmlLocal(wp.requiredWhen || "")}" placeholder="order_type == 'RESTOCK'">
                            <div id="cell-insp-cond-req-builder" class="rpt-fb-panel rpt-fb-inline hidden"></div>
                        </div>
                    </div>
                </details>

                <details id="cell-insp-advanced-details" class="form-inspector-details">
                    <summary>Layout, Tooltip &amp; Advanced${hasAdvancedConfigured ? `<span class="form-insp-summary-dot" title="Configured"></span>` : ""}</summary>
                    <div class="form-details-body">
                        <div class="form-grid">
                            <label class="form-field">
                                <span>Horizontal Align</span>
                                <select id="cell-insp-align-h">
                                    <option value="STRETCH"${(wa.horizontal || "STRETCH") === "STRETCH" ? " selected" : ""}>STRETCH</option>
                                    <option value="LEFT"${wa.horizontal === "LEFT" ? " selected" : ""}>LEFT</option>
                                    <option value="CENTER"${wa.horizontal === "CENTER" ? " selected" : ""}>CENTER</option>
                                    <option value="RIGHT"${wa.horizontal === "RIGHT" ? " selected" : ""}>RIGHT</option>
                                </select>
                            </label>
                            <label class="form-field">
                                <span>Vertical Align</span>
                                <select id="cell-insp-align-v">
                                    <option value="MIDDLE"${(wa.vertical || "MIDDLE") === "MIDDLE" ? " selected" : ""}>MIDDLE</option>
                                    <option value="TOP"${wa.vertical === "TOP" ? " selected" : ""}>TOP</option>
                                    <option value="BOTTOM"${wa.vertical === "BOTTOM" ? " selected" : ""}>BOTTOM</option>
                                    <option value="STRETCH"${wa.vertical === "STRETCH" ? " selected" : ""}>STRETCH</option>
                                </select>
                            </label>
                        </div>
                        <div class="form-grid">
                            <label class="form-field"><span>Tooltip</span><input id="cell-insp-widget-tooltip" type="text" value="${escapeHtmlLocal(w.tooltip || "")}"></label>
                            <label class="form-field"><span>Widget ID</span><input id="cell-insp-widget-id" type="text" value="${escapeHtmlLocal(w.widgetId || "")}"></label>
                        </div>
                        <div class="form-grid">
                            <label class="form-check"><input id="cell-insp-widget-vis" type="checkbox"${w.visible !== false ? " checked" : ""}><span>Visible</span></label>
                            <label class="form-check"><input id="cell-insp-widget-hidelbl" type="checkbox"${wp.hideLabel ? " checked" : ""}><span>Hide inner label</span></label>
                        </div>
                        <div class="form-field">
                            <span>Properties JSON</span>
                            <textarea id="cell-insp-widget-props" class="spec-textarea" rows="3" spellcheck="false">${escapeHtmlLocal(JSON.stringify(wp))}</textarea>
                        </div>
                    </div>
                </details>
            </div>
            <div id="cell-insp-subform-fields" class="form-insp-section-stack${kind === "SUBFORM" ? "" : " hidden"}">
                <div class="form-grid">
                    <label class="form-field">
                        <span>Predefined Subform</span>
                        <select id="cell-insp-subform-id">
                            <option value="">— Choose a predefined form —</option>
                            ${otherForms.map(f => `<option value="${escapeHtmlLocal(f.id)}"${String(sf.formId || "").toLowerCase() === String(f.id).toLowerCase() ? " selected" : ""}>${escapeHtmlLocal(f.title && f.title !== f.id ? `${f.title} (${f.id})` : f.id)}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field">
                        <span>Display Mode</span>
                        <select id="cell-insp-subform-mode">
                            <option value="SINGLE"${String(sf.displayMode || "SINGLE").toUpperCase() === "SINGLE" ? " selected" : ""}>Single Record Card</option>
                            <option value="TABULAR"${String(sf.displayMode || "").toUpperCase() === "TABULAR" ? " selected" : ""}>Tabular Editable Table</option>
                        </select>
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Title Override</span>
                        <input id="cell-insp-subform-title" type="text" value="${escapeHtmlLocal(sf.title || "")}">
                    </label>
                    <label class="form-field">
                        <span>Link Mode</span>
                        <select id="cell-insp-subform-link-mode">
                            <option value="NONE"${sfLinkMode === "NONE" ? " selected" : ""}>None (Show all records)</option>
                            <option value="FOREIGN_KEY"${sfLinkMode === "FOREIGN_KEY" ? " selected" : ""}>Foreign Key Relationship</option>
                            <option value="FIELD_MAPPING"${sfLinkMode === "FIELD_MAPPING" ? " selected" : ""}>Attribute Value Mapping</option>
                            <option value="PREDICATE"${sfLinkMode === "PREDICATE" ? " selected" : ""}>Restricting Predicate Expression</option>
                        </select>
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Datasource Override</span>
                        <input id="cell-insp-subform-ds" type="text" value="${escapeHtmlLocal(sf.datasourceId || "")}" placeholder="Optional datasourceId">
                    </label>
                    <label class="form-field">
                        <span>Table Override</span>
                        <input id="cell-insp-subform-tbl" type="text" value="${escapeHtmlLocal(sf.tableName || "")}" placeholder="Optional tableName">
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-check"><input id="cell-insp-subform-ro" type="checkbox"${sf.readOnly ? " checked" : ""}><span>Read-only subform</span></label>
                    <label class="form-check"><input id="cell-insp-subform-scroll" type="checkbox"${sf.scrollable !== false ? " checked" : ""}><span>Scrollable</span></label>
                </div>

                <datalist id="cell-insp-sf-parent-fields">${colOptionsDatalist}</datalist>
                <datalist id="cell-insp-sf-child-fields"></datalist>

                <div class="form-subform-restriction-box">
                    <div data-sf-panel="NONE" class="${sfLinkMode === "NONE" ? "" : "hidden"}">
                        <div class="form-hint">Shows all child records without filtering by the parent record.</div>
                    </div>

                    <div data-sf-panel="FOREIGN_KEY" class="${sfLinkMode === "FOREIGN_KEY" ? "" : "hidden"}">
                        <label class="form-field">
                            <span>Foreign Key Relationship</span>
                            <div class="input-action-row">
                                <select id="cell-insp-subform-fk-select">
                                    <option value="">Auto-detect FK to child table</option>
                                    ${sfLinkMode === "FOREIGN_KEY" && sfHasInitFk
                                        ? `<option value="__saved__" data-fk-name="${escapeHtmlLocal(sf.foreignKeyName || "")}" data-mappings="${escapeHtmlLocal(sfInitFkMappingsJson)}" selected>${escapeHtmlLocal(sfInitFkLabel)}</option>`
                                        : ""}
                                </select>
                                <button id="cell-insp-subform-autofk" type="button" class="btn-mini" title="Auto-detect FK relationship with child table">Auto FK</button>
                            </div>
                        </label>
                        <div id="cell-insp-subform-fk-summary" class="form-hint"></div>
                    </div>

                    <div data-sf-panel="FIELD_MAPPING" class="${sfLinkMode === "FIELD_MAPPING" ? "" : "hidden"}">
                        <div class="subpanel-header-row">
                            <span class="form-hint">Map parent fields to child columns (or View <code>param.&lt;name&gt;</code>)</span>
                            <div class="inline-actions">
                                <button id="cell-insp-subform-autofill-fk-map-btn" type="button" class="btn-mini" title="Pre-fill rows from detected FK">Fill from FK</button>
                                <button id="cell-insp-subform-add-mapping-btn" type="button" class="btn-mini">+ Add Mapping</button>
                            </div>
                        </div>
                        <div id="cell-insp-subform-mapping-rows" class="form-subform-mapping-list"></div>
                        <input id="cell-insp-subform-map" type="hidden" value="${escapeHtmlLocal(sfInitFkMappingsJson)}">
                    </div>

                    <div data-sf-panel="PREDICATE" class="${sfLinkMode === "PREDICATE" ? "" : "hidden"}">
                        <div class="form-field">
                            <div class="fb-field-header">
                                <span>Restricting Predicate Expression</span>
                                <div id="cell-insp-sf-pred-toggle"></div>
                            </div>
                            <textarea id="cell-insp-subform-predicate" class="spec-textarea" rows="3" spellcheck="false" placeholder="e.g. order_id == $parent.id && quantity >= 2">${escapeHtmlLocal(sfLinkMode === "PREDICATE" ? (sf.predicate || "") : "")}</textarea>
                            <div id="cell-insp-sf-pred-builder" class="rpt-fb-panel rpt-fb-inline hidden"></div>
                        </div>
                        <div id="cell-insp-sf-pred-hint" class="form-hint">Child fields use <code>column</code> or <code>[Col Name]</code>; parent fields use <code>$parent.column</code>, <code>$parent.[Col]</code>, or <code>PARENT('column')</code>. Supports <code>==</code>, <code>!=</code>, <code>&lt;</code>, <code>&lt;=</code>, <code>&gt;</code>, <code>&gt;=</code>, <code>&amp;&amp;</code>/<code>AND</code>, <code>||</code>/<code>OR</code>, <code>IN</code>, <code>LIKE</code>, <code>IS [NOT] NULL</code>, <code>CONTAINS</code>.</div>
                        <div id="cell-insp-sf-pred-chips" class="form-subform-chips"></div>
                    </div>

                    <details id="cell-insp-subform-extra-pred-details" class="form-inspector-details${(sfLinkMode === "FOREIGN_KEY" || sfLinkMode === "FIELD_MAPPING") ? "" : " hidden"}"${sfLinkMode !== "PREDICATE" && sf.predicate ? " open" : ""}>
                        <summary>Optional Additional Predicate Filter</summary>
                        <div class="form-details-body">
                            <div class="form-field">
                                <div class="fb-field-header">
                                    <span>Extra Filter Predicate</span>
                                    <div id="cell-insp-sf-extra-pred-toggle"></div>
                                </div>
                                <textarea id="cell-insp-subform-extra-predicate" class="spec-textarea" rows="2" spellcheck="false" placeholder="Optional extra filter, e.g. quantity > 1 && price <= $parent.budget">${escapeHtmlLocal(sfLinkMode !== "PREDICATE" ? (sf.predicate || "") : "")}</textarea>
                                <div id="cell-insp-sf-extra-pred-builder" class="rpt-fb-panel rpt-fb-inline hidden"></div>
                            </div>
                        </div>
                    </details>

                    <div class="form-subform-test-row">
                        <button id="cell-insp-subform-test-btn" type="button" class="btn-mini">Test Restriction</button>
                        <span id="cell-insp-subform-test-result" class="form-subform-test-result form-hint"></span>
                    </div>
                </div>
            </div>
            </div>
            <div id="cell-insp-error" class="inline-status error form-insp-drawer-error hidden"></div>
            <div class="form-insp-drawer-footer">
                <span class="form-hint">Changes auto-apply while editing · Esc to close</span>
                <button id="cell-insp-apply-btn" type="button" class="btn btn-primary">Apply &amp; Done</button>
            </div>
        `;

        const scheduleSilentApply = () => {
            if (this.inlineSyncTimer !== null) {
                window.clearTimeout(this.inlineSyncTimer);
            }
            this.inlineSyncTimer = window.setTimeout(() => {
                this.inlineSyncTimer = null;
                this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
            }, 180);
        };
        const makeWorkbenchOpener = (title, language, editorKey) => (
            typeof this.ctrl.deps.openCodeBufferInWorkbench === "function"
                ? (ed) => {
                    void this.ctrl.deps.openCodeBufferInWorkbench({
                        title,
                        content: ed.getValue(),
                        language,
                        saveLabel: "Apply to Cell",
                        returnPanelEl: this.ctrl.getEls().formEditorPanel,
                        onSave: (next) => {
                            const targetEd = this.inlineEditors[editorKey];
                            if (targetEd) {
                                targetEd.setValue(next, { preserveHistory: false });
                            }
                            this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                            return true;
                        }
                    });
                }
                : null
        );
        const propsTextarea = /** @type {HTMLTextAreaElement | null} */ (document.getElementById("cell-insp-widget-props"));
        if (propsTextarea) {
            this.inlineEditors.widgetProps = upgradeTextareaToCodeEditor(propsTextarea, {
                language: "json",
                compact: true,
                onChange: scheduleSilentApply,
                onOpenWorkbench: makeWorkbenchOpener(`Widget Properties JSON · ${formatCellRef(r, c)}`, "json", "widgetProps")
            });
        }
        const predTextarea = /** @type {HTMLTextAreaElement | null} */ (document.getElementById("cell-insp-subform-predicate"));
        if (predTextarea) {
            this.inlineEditors.subformPred = upgradeTextareaToCodeEditor(predTextarea, {
                language: "sql",
                compact: true,
                onChange: scheduleSilentApply,
                onOpenWorkbench: makeWorkbenchOpener(`Subform Predicate · ${formatCellRef(r, c)}`, "sql", "subformPred")
            });
        }
        const extraPredTextarea = /** @type {HTMLTextAreaElement | null} */ (document.getElementById("cell-insp-subform-extra-predicate"));
        if (extraPredTextarea) {
            this.inlineEditors.subformExtraPred = upgradeTextareaToCodeEditor(extraPredTextarea, {
                language: "sql",
                compact: true,
                onChange: scheduleSilentApply,
                onOpenWorkbench: makeWorkbenchOpener(`Subform Extra Predicate · ${formatCellRef(r, c)}`, "sql", "subformExtraPred")
            });
        }

        // Inline visual builders for widget Conditional Rules (dialect: "form")
        const formCondFields = [
            ...(this.ctrl.editorState.boundColumns || []).map(col => ({
                name: col.name,
                label: col.name,
                dataType: String(col.datasheetType || "STRING").toUpperCase(),
                group: "Form Fields",
                sampleValues: []
            })),
            { name: "$isNew", label: "$isNew (Is New Record)", dataType: "BOOLEAN", group: "Form Context", sampleValues: [] },
            { name: "$recordIndex", label: "$recordIndex", dataType: "INTEGER", group: "Form Context", sampleValues: [] },
            { name: "$recordCount", label: "$recordCount", dataType: "INTEGER", group: "Form Context", sampleValues: [] }
        ];
        for (const [key, inputId, toggleId, builderId] of [
            ["condVisible", "cell-insp-cond-visible", "cell-insp-cond-visible-toggle", "cell-insp-cond-visible-builder"],
            ["condRo", "cell-insp-cond-ro", "cell-insp-cond-ro-toggle", "cell-insp-cond-ro-builder"],
            ["condReq", "cell-insp-cond-req", "cell-insp-cond-req-toggle", "cell-insp-cond-req-builder"]
        ]) {
            const condInp = /** @type {HTMLInputElement | null} */ (document.getElementById(inputId));
            const toggleHost = document.getElementById(toggleId);
            const builderHost = document.getElementById(builderId);
            if (condInp && toggleHost && builderHost) {
                this.inlineFilterBuilders[key] = createInlineFilterFieldBuilder({
                    idPrefix: inputId,
                    toggleHostEl: toggleHost,
                    builderHostEl: builderHost,
                    dialect: "form",
                    fields: formCondFields,
                    getValue: () => condInp.value || "",
                    setValue: (expr) => { condInp.value = expr; },
                    setLiteralVisible: (vis) => condInp.classList.toggle("hidden", !vis),
                    onChange: () => scheduleSilentApply(),
                    focusLiteral: () => condInp.focus()
                });
            }
        }

        // Inline visual builders for subform restricting predicates (dialect: "predicate", allowParentFields: true)
        const parentFieldMetas = (this.ctrl.editorState.boundColumns || []).map(col => ({
            name: `$parent.${col.name}`,
            label: `$parent.${col.name}`,
            dataType: String(col.datasheetType || "STRING").toUpperCase(),
            group: "Parent Record ($parent)",
            sampleValues: []
        }));
        const mountSubformPredBuilder = (builderKey, idPrefix, toggleId, builderId, editorRef, fallbackId, onModeChange = null) => {
            const toggleHost = document.getElementById(toggleId);
            const builderHost = document.getElementById(builderId);
            if (!toggleHost || !builderHost) return;
            this.inlineFilterBuilders[builderKey] = createInlineFilterFieldBuilder({
                idPrefix,
                toggleHostEl: toggleHost,
                builderHostEl: builderHost,
                dialect: "predicate",
                allowParentFields: true,
                fields: parentFieldMetas,
                rhsFields: parentFieldMetas,
                getValue: () => editorRef?.getValue() ?? document.getElementById(fallbackId)?.value ?? "",
                setValue: (expr) => {
                    if (editorRef) {
                        editorRef.setValue(expr, { preserveHistory: true });
                    } else {
                        const rawEl = document.getElementById(fallbackId);
                        if (rawEl && "value" in rawEl) rawEl.value = expr;
                    }
                },
                setLiteralVisible: (vis) => {
                    if (editorRef?.setVisible) {
                        editorRef.setVisible(vis);
                    } else {
                        document.getElementById(fallbackId)?.classList.toggle("hidden", !vis);
                    }
                },
                onChange: () => scheduleSilentApply(),
                onModeChange,
                focusLiteral: () => editorRef?.focus?.()
            });
        };
        mountSubformPredBuilder(
            "subformPred",
            "cell-insp-sf-pred",
            "cell-insp-sf-pred-toggle",
            "cell-insp-sf-pred-builder",
            this.inlineEditors.subformPred,
            "cell-insp-subform-predicate",
            (nextMode) => {
                document.getElementById("cell-insp-sf-pred-chips")?.classList.toggle("hidden", nextMode === "builder");
                document.getElementById("cell-insp-sf-pred-hint")?.classList.toggle("hidden", nextMode === "builder");
            }
        );
        mountSubformPredBuilder(
            "subformExtraPred",
            "cell-insp-sf-extra-pred",
            "cell-insp-sf-extra-pred-toggle",
            "cell-insp-sf-extra-pred-builder",
            this.inlineEditors.subformExtraPred,
            "cell-insp-subform-extra-predicate"
        );

        const kindSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-kind"));
        const widgetTypeSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-widget-type"));
        const sfLinkModeSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-subform-link-mode"));
        const sfMappingRowsHost = document.getElementById("cell-insp-subform-mapping-rows");

        const syncMappingJsonHidden = () => {
            const hidden = /** @type {HTMLInputElement | null} */ (document.getElementById("cell-insp-subform-map"));
            if (!hidden || !sfMappingRowsHost) return;
            const out = {};
            sfMappingRowsHost.querySelectorAll(".form-subform-mapping-row").forEach(rowEl => {
                const p = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-sf-map-parent"))?.value || "").trim();
                const cField = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-sf-map-child"))?.value || "").trim();
                if (p && cField) out[p] = cField;
            });
            hidden.value = JSON.stringify(out);
        };

        const addMappingRow = (parentVal = "", childVal = "", { focus = false } = {}) => {
            if (!sfMappingRowsHost) return;
            const row = this.createSubformMappingRow(
                parentVal,
                childVal,
                () => {
                    syncMappingJsonHidden();
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                },
                () => {
                    syncMappingJsonHidden();
                    if (sfMappingRowsHost.children.length === 0) {
                        addMappingRow("", "");
                    }
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                }
            );
            sfMappingRowsHost.appendChild(row);
            syncMappingJsonHidden();
            if (focus) {
                row.querySelector(".cell-insp-sf-map-parent")?.focus();
            }
        };

        if (sfMappingRowsHost) {
            const existingEntries = Object.entries(sf.fieldMappings || {});
            if (existingEntries.length > 0) {
                for (const [pKey, cVal] of existingEntries) {
                    addMappingRow(pKey, cVal);
                }
            } else {
                addMappingRow("", "");
            }
        }

        const updateSubformPanels = () => {
            const curMode = String(sfLinkModeSel?.value || "NONE").toUpperCase();
            inspector.querySelectorAll("[data-sf-panel]").forEach(panel => {
                panel.classList.toggle("hidden", panel.getAttribute("data-sf-panel") !== curMode);
            });
            const extraDet = document.getElementById("cell-insp-subform-extra-pred-details");
            if (extraDet) {
                extraDet.classList.toggle("hidden", curMode !== "FOREIGN_KEY" && curMode !== "FIELD_MAPPING");
            }
            const testResult = document.getElementById("cell-insp-subform-test-result");
            if (testResult) {
                testResult.className = "form-subform-test-result form-hint";
                testResult.textContent = "";
            }
        };

        let subformMetaSeq = 0;
        const refreshSubformMetadata = async ({ preferAutoFk = false } = {}) => {
            const seq = ++subformMetaSeq;
            const curSfId = (document.getElementById("cell-insp-subform-id")?.value || "").trim();
            const curDs = (document.getElementById("cell-insp-subform-ds")?.value || "").trim();
            const curTbl = (document.getElementById("cell-insp-subform-tbl")?.value || "").trim();
            const targetForm = otherForms.find(f => String(f.id).toLowerCase() === curSfId.toLowerCase()) || null;
            const childDsId = curDs || targetForm?.datasourceId || null;
            const childTbl = curTbl || targetForm?.tableName || null;

            const [rels, childFields, childFieldMetas] = await Promise.all([
                this.fetchSubformRelationshipsForInspector(d.datasourceId, d.tableName, childDsId, childTbl),
                this.fetchSubformChildFieldsForInspector(childDsId, childTbl, targetForm),
                this.fetchSubformChildFieldMetasForInspector(childDsId, childTbl, targetForm)
            ]);
            if (seq !== subformMetaSeq || !inspector.isConnected) return;

            const combinedFields = [...childFieldMetas, ...parentFieldMetas];
            const combinedRhsFields = [...parentFieldMetas, ...childFieldMetas];
            this.inlineFilterBuilders.subformPred?.setFields(combinedFields, combinedRhsFields);
            this.inlineFilterBuilders.subformExtraPred?.setFields(combinedFields, combinedRhsFields);

            const childDatalist = document.getElementById("cell-insp-sf-child-fields");
            if (childDatalist) {
                childDatalist.innerHTML = childFields
                    .map(f => `<option value="${escapeHtmlLocal(f)}"></option>`)
                    .join("");
            }

            const chipsHost = document.getElementById("cell-insp-sf-pred-chips");
            if (chipsHost) {
                chipsHost.innerHTML = "";
                const insertChip = (token) => {
                    const extraEd = this.inlineEditors.subformExtraPred;
                    const predEd = this.inlineEditors.subformPred;
                    const curMode = String(sfLinkModeSel?.value || "NONE").toUpperCase();
                    const ed = (curMode === "PREDICATE" || predEd?.view?.hasFocus) ? predEd : extraEd;
                    if (!ed) return;
                    const selHead = ed.view.state.selection.main.from;
                    const before = ed.view.state.doc.sliceString(0, selHead);
                    const needsLeadingSpace = before.length > 0 && !/[\s(]$/.test(before);
                    const inserted = `${needsLeadingSpace ? " " : ""}${token}`;
                    ed.replaceSelection(inserted);
                    ed.focus();
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                };
                for (const col of this.ctrl.editorState.boundColumns.slice(0, 6)) {
                    const token = formatPredicateIdent("$parent.", col.name);
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "form-subform-chip is-parent";
                    btn.textContent = `+ ${token}`;
                    btn.addEventListener("click", () => insertChip(token));
                    chipsHost.appendChild(btn);
                }
                for (const cf of childFields.filter(f => !f.startsWith("param.")).slice(0, 6)) {
                    const token = formatPredicateIdent("", cf);
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "form-subform-chip is-child";
                    btn.textContent = `+ ${token}`;
                    btn.addEventListener("click", () => insertChip(token));
                    chipsHost.appendChild(btn);
                }
            }

            const fkSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-subform-fk-select"));
            const fkSummary = document.getElementById("cell-insp-subform-fk-summary");
            if (fkSel) {
                const prevOpt = fkSel.selectedIndex >= 0 ? fkSel.options[fkSel.selectedIndex] : null;
                const prevFkName = prevOpt?.dataset?.fkName || "";
                const prevMappingsJson = prevOpt?.dataset?.mappings || sfInitFkMappingsJson;
                fkSel.innerHTML = "";
                const autoOpt = document.createElement("option");
                autoOpt.value = "";
                autoOpt.textContent = rels.length > 0
                    ? "Auto-detect FK to child table"
                    : "No foreign key found — use Attribute Mapping or Predicate";
                fkSel.appendChild(autoOpt);

                let matchedIdx = -1;
                rels.forEach((rel, idx) => {
                    const opt = document.createElement("option");
                    const mapEntries = Object.entries(rel.fieldMappings || {});
                    const mapStr = mapEntries.map(([p, cCol]) => `${p} → ${cCol}`).join(", ");
                    const dirTag = rel.direction === "PARENT_REFERENCES_CHILD"
                        ? "Parent FK"
                        : (rel.direction === "SELF_REFERENCE" ? "Self FK" : "Child FK");
                    const fkLabel = rel.foreignKeyName ? `${rel.foreignKeyName}: ` : "";
                    opt.value = `fk:${idx}`;
                    opt.dataset.fkName = rel.foreignKeyName || "";
                    opt.dataset.mappings = JSON.stringify(rel.fieldMappings || {});
                    opt.dataset.direction = rel.direction || "";
                    opt.textContent = `${fkLabel}${mapStr} (${dirTag})`;
                    fkSel.appendChild(opt);

                    if (preferAutoFk && idx === 0) {
                        matchedIdx = idx + 1;
                    } else if (prevFkName && rel.foreignKeyName && rel.foreignKeyName.toLowerCase() === prevFkName.toLowerCase()) {
                        matchedIdx = idx + 1;
                    } else if (matchedIdx < 0 && prevMappingsJson && prevMappingsJson !== "{}" && opt.dataset.mappings === prevMappingsJson) {
                        matchedIdx = idx + 1;
                    }
                });
                if (matchedIdx >= 0) {
                    fkSel.selectedIndex = matchedIdx;
                } else if (preferAutoFk && rels.length > 0) {
                    fkSel.selectedIndex = 1;
                }
                const updateFkSummary = () => {
                    if (!fkSummary) return;
                    const chosen = fkSel.selectedIndex >= 0 ? fkSel.options[fkSel.selectedIndex] : null;
                    if (chosen && chosen.value) {
                        fkSummary.textContent = `Active FK link: ${chosen.textContent}`;
                    } else if (rels.length > 0) {
                        fkSummary.textContent = `${rels.length} FK relationship(s) detected. Will auto-match at runtime.`;
                    } else if (childTbl) {
                        fkSummary.textContent = `No declared FK between ${d.tableName || "parent"} and ${childTbl}.`;
                    } else {
                        fkSummary.textContent = "Bind both parent and child forms to tables to discover FKs.";
                    }
                };
                updateFkSummary();
                fkSel.onchange = () => {
                    updateFkSummary();
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                };
                if (preferAutoFk && rels.length > 0) {
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                }
            }
        };

        const updateContextualSections = () => {
            const curType = String(widgetTypeSel?.value || "TEXT_INPUT").toUpperCase();
            inspector.querySelectorAll("[data-ctx-types]").forEach(sec => {
                const list = (sec.getAttribute("data-ctx-types") || "").split(/\s+/);
                sec.classList.toggle("hidden", !list.includes(curType));
            });
        };

        const updateKindPill = () => {
            const pill = document.getElementById("cell-insp-kind-pill");
            if (!pill) return;
            const curKind = kindSel?.value || "EMPTY";
            pill.textContent = curKind === "WIDGET"
                ? String(widgetTypeSel?.value || "TEXT_INPUT").toUpperCase()
                : curKind;
        };

        kindSel?.addEventListener("change", () => {
            setElementClass(document.getElementById("cell-insp-widget-fields"), "hidden", kindSel.value !== "WIDGET");
            setElementClass(document.getElementById("cell-insp-subform-fields"), "hidden", kindSel.value !== "SUBFORM");
            updateKindPill();
            if (kindSel.value === "SUBFORM") {
                void refreshSubformMetadata();
            } else if (kindSel.value === "EMPTY") {
                this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
            }
        });
        sfLinkModeSel?.addEventListener("change", () => {
            updateSubformPanels();
            const curMode = String(sfLinkModeSel.value || "NONE").toUpperCase();
            if (curMode === "FOREIGN_KEY") {
                const fkSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-subform-fk-select"));
                if (fkSel && fkSel.options.length > 1 && !fkSel.value) {
                    fkSel.selectedIndex = 1;
                    fkSel.dispatchEvent(new Event("change"));
                    return;
                }
            }
            this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
        });
        document.getElementById("cell-insp-subform-id")?.addEventListener("change", () => {
            void refreshSubformMetadata({ preferAutoFk: String(sfLinkModeSel?.value || "").toUpperCase() === "FOREIGN_KEY" });
        });
        document.getElementById("cell-insp-subform-ds")?.addEventListener("change", () => {
            void refreshSubformMetadata();
        });
        document.getElementById("cell-insp-subform-tbl")?.addEventListener("change", () => {
            void refreshSubformMetadata();
        });

        const updateLookupPanels = () => {
            const curMode = String(document.getElementById("cell-insp-lookup-mode")?.value || "AUTO").toUpperCase();
            inspector.querySelectorAll("[data-lkp-panel]").forEach(panel => {
                panel.classList.toggle("hidden", panel.getAttribute("data-lkp-panel") !== curMode);
            });
        };
        document.getElementById("cell-insp-lookup-mode")?.addEventListener("change", () => {
            updateLookupPanels();
        });
        document.getElementById("cell-insp-btn-edit-handler")?.addEventListener("click", () => {
            const handlerName = (document.getElementById("cell-insp-btn-handler")?.value || "").trim() || null;
            if (typeof this.ctrl.deps.openCodeForForm === "function") {
                void this.ctrl.deps.openCodeForForm(this.ctrl.editorState.draft, handlerName);
            }
        });

        const btnActionSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-btn-action"));
        const btnUpdateSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-btn-update-id"));
        const btnUpdateParamsHost = document.getElementById("cell-insp-btn-update-params");
        const btnUpdateSummaryEl = document.getElementById("cell-insp-btn-update-summary");

        const findSelectedUpdateMeta = () => {
            const targetId = normalizeUpdateId(btnUpdateSel?.value || "");
            if (!targetId) return null;
            return availableUpdates.find(u => normalizeUpdateId(u?.id).toLowerCase() === targetId.toLowerCase()) || null;
        };

        const addRunUpdateParamRow = (paramName = "", exprVal = "", placeholder = "{{field}} or =expr or literal", { focus = false } = {}) => {
            if (!btnUpdateParamsHost) return;
            const row = this.createRunUpdateParamRow(
                paramName,
                exprVal,
                placeholder,
                () => this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false }),
                () => {
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                }
            );
            btnUpdateParamsHost.appendChild(row);
            if (focus) {
                row.querySelector(".cell-insp-upd-param-name")?.focus();
            }
        };

        const refreshRunUpdateSummaryAndDatalist = () => {
            const meta = findSelectedUpdateMeta();
            const paramDl = document.getElementById("cell-insp-btn-update-param-datalist");
            if (paramDl) {
                paramDl.innerHTML = (meta?.parameters || [])
                    .map(p => `<option value="${escapeHtmlLocal(p.name)}"></option>`)
                    .join("");
            }
            if (!btnUpdateSummaryEl) return;
            if (!btnUpdateSel?.value) {
                btnUpdateSummaryEl.textContent = availableUpdates.length === 0
                    ? "No Updates defined in this Datasheet yet."
                    : "Choose an Update to run when this button is clicked.";
            } else if (!meta) {
                btnUpdateSummaryEl.textContent = `Update '${btnUpdateSel.value}' was not found in the current Datasheet.`;
            } else {
                const pCount = (meta.parameters || []).length;
                const pNames = pCount > 0 ? ` · Params: ${(meta.parameters || []).map(p => p.name).join(", ")}` : "";
                btnUpdateSummaryEl.textContent = `${meta.operation || "INSERT"}: ${meta.sourceDatasourceId}/${meta.sourceTableName} → ${meta.targetDatasourceId}/${meta.targetTableName}${pNames}`;
            }
        };

        const autoFillUpdateParams = () => {
            const meta = findSelectedUpdateMeta();
            if (!meta || !btnUpdateParamsHost) return;
            const params = Array.isArray(meta.parameters) ? meta.parameters : [];
            if (params.length === 0) return;
            const existingKeys = new Set();
            btnUpdateParamsHost.querySelectorAll(".cell-insp-upd-param-name").forEach(inp => {
                const v = String(/** @type {HTMLInputElement} */ (inp).value || "").trim().toLowerCase();
                if (v) existingKeys.add(v);
            });
            // Remove blank placeholder rows before appending
            btnUpdateParamsHost.querySelectorAll(".form-subform-mapping-row").forEach(rowEl => {
                const n = String(/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-upd-param-name"))?.value || "").trim();
                const v = String(/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-upd-param-val"))?.value || "").trim();
                if (!n && !v) rowEl.remove();
            });
            const lowerFieldMap = new Map();
            for (const fn of formFieldNamesSet) {
                lowerFieldMap.set(fn.toLowerCase(), fn);
            }
            for (const p of params) {
                const pName = String(p.name || "").trim();
                if (!pName || existingKeys.has(pName.toLowerCase())) continue;
                const matchedField = lowerFieldMap.get(pName.toLowerCase());
                const suggestedExpr = matchedField ? `{{${matchedField}}}` : "";
                const ph = p.defaultValue ? `Default: ${p.defaultValue} (or {{field}} / =expr)` : "{{field}} or =expr or literal";
                addRunUpdateParamRow(pName, suggestedExpr, ph);
            }
            this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
        };

        if (btnUpdateParamsHost) {
            const existingParamEntries = wp.paramMappings && typeof wp.paramMappings === "object"
                ? Object.entries(wp.paramMappings)
                : [];
            for (const [pKey, pVal] of existingParamEntries) {
                const valStr = pVal == null ? "" : (typeof pVal === "string" ? pVal : String(pVal));
                addRunUpdateParamRow(pKey, valStr);
            }
        }
        refreshRunUpdateSummaryAndDatalist();

        btnActionSel?.addEventListener("change", () => {
            const curAct = String(btnActionSel.value || "SUBMIT").toUpperCase();
            setElementClass(document.getElementById("cell-insp-btn-run-update-panel"), "hidden", curAct !== "RUN_UPDATE");
            setElementClass(document.getElementById("cell-insp-btn-other-fields"), "hidden", curAct === "RUN_UPDATE");
            if (curAct === "RUN_UPDATE") {
                refreshRunUpdateSummaryAndDatalist();
            }
            this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
        });
        btnUpdateSel?.addEventListener("change", () => {
            refreshRunUpdateSummaryAndDatalist();
            const hasNonEmptyRow = Array.from(btnUpdateParamsHost?.querySelectorAll(".cell-insp-upd-param-name") || [])
                .some(inp => String(/** @type {HTMLInputElement} */ (inp).value || "").trim() !== "");
            if (!hasNonEmptyRow) {
                autoFillUpdateParams();
            } else {
                this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
            }
        });
        document.getElementById("cell-insp-btn-update-add-param")?.addEventListener("click", () => {
            addRunUpdateParamRow("", "", "{{field}} or =expr or literal", { focus: true });
        });
        document.getElementById("cell-insp-btn-update-autofill-params")?.addEventListener("click", () => {
            autoFillUpdateParams();
        });
        document.getElementById("cell-insp-lookup-test-btn")?.addEventListener("click", () => {
            void (async () => {
                this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                const previewEl = document.getElementById("cell-insp-lookup-preview");
                const updatedCell = (this.ctrl.editorState.draft.cells || []).find(cell => cell.row === r && cell.column === c);
                const updatedWidget = updatedCell?.widget;
                if (!updatedWidget) return;
                const opts = await this.ctrl.widgets.resolveWidgetLookupOptions(
                    updatedWidget,
                    { form: this.ctrl.editorState.draft, schema: this.ctrl.editorState.boundSchema, values: {}, lookupCache: {} },
                    this.ctrl.editorState.boundSchema
                );
                if (previewEl) {
                    previewEl.textContent = opts.length === 0
                        ? "0 options returned."
                        : `${opts.length} option(s): ${opts.slice(0, 4).map(o => o.label || o.value).join(", ")}${opts.length > 4 ? "…" : ""}`;
                }
            })();
        });

        widgetTypeSel?.addEventListener("change", () => {
            updateContextualSections();
            updateKindPill();
            this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
        });

        document.getElementById("cell-insp-close-btn")?.addEventListener("click", () => {
            this.closeInspector({ restoreFocus: true });
        });

        document.getElementById("cell-insp-copy-btn")?.addEventListener("click", () => {
            this.ctrl.designerCanvas.copySelectedCell();
            this.renderCellInspector();
        });
        document.getElementById("cell-insp-paste-btn")?.addEventListener("click", () => this.ctrl.designerCanvas.pasteToSelectedCell());
        document.getElementById("cell-insp-clear-btn")?.addEventListener("click", () => {
            this.ctrl.designerEditor.pushUndoSnapshot();
            this.removeCellFromDraft(r, c);
            this.ctrl.designerCanvas.renderDesigner();
        });
        document.getElementById("cell-insp-subform-autofk")?.addEventListener("click", () => {
            void refreshSubformMetadata({ preferAutoFk: true });
        });
        document.getElementById("cell-insp-subform-add-mapping-btn")?.addEventListener("click", () => {
            addMappingRow("", "", { focus: true });
        });
        document.getElementById("cell-insp-subform-autofill-fk-map-btn")?.addEventListener("click", () => {
            void (async () => {
                const curSfId = (document.getElementById("cell-insp-subform-id")?.value || "").trim();
                const curDs = (document.getElementById("cell-insp-subform-ds")?.value || "").trim();
                const curTbl = (document.getElementById("cell-insp-subform-tbl")?.value || "").trim();
                const targetForm = otherForms.find(f => String(f.id).toLowerCase() === curSfId.toLowerCase()) || null;
                const rels = await this.fetchSubformRelationshipsForInspector(
                    d.datasourceId, d.tableName, curDs || targetForm?.datasourceId, curTbl || targetForm?.tableName
                );
                if (rels.length > 0 && sfMappingRowsHost) {
                    sfMappingRowsHost.innerHTML = "";
                    for (const [pKey, cVal] of Object.entries(rels[0].fieldMappings || {})) {
                        addMappingRow(pKey, cVal);
                    }
                    this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
                }
            })();
        });
        document.getElementById("cell-insp-subform-test-btn")?.addEventListener("click", () => {
            void this.testSubformRestrictionFromInspector(r, c);
        });

        if (kind === "SUBFORM") {
            void refreshSubformMetadata();
        }

        // Live silent auto-apply on change without rebuilding inspector (preserves typing focus)
        inspector.querySelectorAll("input, select, textarea").forEach(ctrl => {
            if (ctrl.id === "cell-insp-kind"
                || ctrl.id === "cell-insp-widget-type"
                || ctrl.id === "cell-insp-subform-link-mode"
                || ctrl.id === "cell-insp-subform-fk-select"
                || ctrl.id === "cell-insp-btn-action"
                || ctrl.id === "cell-insp-btn-update-id"
                || ctrl.classList.contains("cell-insp-sf-map-parent")
                || ctrl.classList.contains("cell-insp-sf-map-child")
                || ctrl.classList.contains("cell-insp-upd-param-name")
                || ctrl.classList.contains("cell-insp-upd-param-val")) {
                return;
            }
            ctrl.addEventListener("change", () => {
                this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });
            });
        });

        document.getElementById("cell-insp-apply-btn")?.addEventListener("click", () => {
            const ok = this.applyInspectorToDraft(r, c, { silent: false, rerenderInspector: false });
            if (ok) {
                this.closeInspector({ restoreFocus: true });
            }
        });
    }

    createRunUpdateParamRow(paramName, exprVal, placeholder, onChange, onRemove) {
        const row = document.createElement("div");
        row.className = "form-subform-mapping-row";

        const nameInp = document.createElement("input");
        nameInp.type = "text";
        nameInp.className = "cell-insp-upd-param-name";
        nameInp.setAttribute("list", "cell-insp-btn-update-param-datalist");
        nameInp.placeholder = "param_name";
        nameInp.value = paramName || "";

        const arrow = document.createElement("span");
        arrow.className = "form-subform-map-arrow";
        arrow.textContent = "=";

        const valInp = document.createElement("input");
        valInp.type = "text";
        valInp.className = "cell-insp-upd-param-val";
        valInp.setAttribute("list", "cell-insp-btn-update-field-datalist");
        valInp.placeholder = placeholder || "{{field}} or =expr or literal";
        valInp.value = exprVal || "";

        const removeBtn = document.createElement("button");
        removeBtn.type = "button";
        removeBtn.className = "btn-mini cell-insp-upd-param-remove";
        removeBtn.title = "Remove parameter mapping";
        removeBtn.textContent = "×";

        nameInp.addEventListener("change", onChange);
        valInp.addEventListener("change", onChange);
        removeBtn.addEventListener("click", () => {
            row.remove();
            onRemove();
        });

        row.append(nameInp, arrow, valInp, removeBtn);
        return row;
    }

    createSubformMappingRow(parentVal, childVal, onChange, onRemove) {
        const row = document.createElement("div");
        row.className = "form-subform-mapping-row";

        const parentInp = document.createElement("input");
        parentInp.type = "text";
        parentInp.className = "cell-insp-sf-map-parent";
        parentInp.setAttribute("list", "cell-insp-sf-parent-fields");
        parentInp.placeholder = "Parent field";
        parentInp.value = parentVal || "";

        const arrow = document.createElement("span");
        arrow.className = "form-subform-map-arrow";
        arrow.textContent = "→";

        const childInp = document.createElement("input");
        childInp.type = "text";
        childInp.className = "cell-insp-sf-map-child";
        childInp.setAttribute("list", "cell-insp-sf-child-fields");
        childInp.placeholder = "Child field or param.<name>";
        childInp.value = childVal || "";

        const removeBtn = document.createElement("button");
        removeBtn.type = "button";
        removeBtn.className = "btn-mini cell-insp-sf-map-remove";
        removeBtn.title = "Remove mapping row";
        removeBtn.textContent = "×";

        parentInp.addEventListener("change", onChange);
        childInp.addEventListener("change", onChange);
        removeBtn.addEventListener("click", () => {
            row.remove();
            onRemove();
        });

        row.append(parentInp, arrow, childInp, removeBtn);
        return row;
    }

    async fetchSubformRelationshipsForInspector(parentDs, parentTbl, childDs, childTbl) {
        if (!parentDs || !parentTbl) return [];
        const key = `${parentDs}|${parentTbl}|${childDs || ""}|${childTbl || ""}`.toLowerCase();
        const cached = this.ctrl.editorState.subformRelationshipsCache[key];
        if (cached) return cached;

        if (!childDs && !childTbl) {
            return this.ctrl.editorState.allRelationships || [];
        }
        const qs = new URLSearchParams({ datasourceId: parentDs, tableName: parentTbl });
        if (childDs) qs.set("childDatasourceId", childDs);
        if (childTbl) qs.set("childTableName", childTbl);
        const res = await this.ctrl.deps.apiJson(`/api/v1/forms/related-tables?${qs.toString()}`, {
            skipDisconnectModal: true,
            isMutation: false
        });
        const rels = res.ok && Array.isArray(res.data?.relationships) ? res.data.relationships : [];
        this.ctrl.editorState.subformRelationshipsCache[key] = rels;
        return rels;
    }

    async fetchSubformChildFieldsForInspector(childDs, childTbl, sfObj) {
        const fields = [];
        const seen = new Set();
        const pushField = (name) => {
            const trimmed = String(name || "").trim();
            if (trimmed && !seen.has(trimmed.toLowerCase())) {
                seen.add(trimmed.toLowerCase());
                fields.push(trimmed);
            }
        };
        if (childDs && childTbl) {
            const key = `${childDs}|${childTbl}`.toLowerCase();
            let schema = this.ctrl.editorState.subformSchemas[key];
            if (!schema) {
                const paths = resolveDatasourceApiPaths(childDs, childTbl);
                if (paths) {
                    const res = await this.ctrl.deps.apiJson(paths.schemaUrl, { skipDisconnectModal: true, isMutation: false });
                    if (res.ok && res.data) {
                        schema = res.data;
                        this.ctrl.editorState.subformSchemas[key] = schema;
                    }
                }
            }
            for (const col of schema?.columns || []) {
                pushField(col.name);
            }
            for (const p of schema?.parameters || []) {
                if (p?.name) pushField(`param.${p.name}`);
            }
        }
        if (sfObj?.viewParameters && typeof sfObj.viewParameters === "object") {
            for (const k of Object.keys(sfObj.viewParameters)) {
                pushField(`param.${k}`);
            }
        }
        return fields;
    }

    async fetchSubformChildFieldMetasForInspector(childDs, childTbl, sfObj) {
        const metas = [];
        const seen = new Set();
        const pushMeta = (name, dataType) => {
            const trimmed = String(name || "").trim();
            if (trimmed && !trimmed.startsWith("param.") && !seen.has(trimmed.toLowerCase())) {
                seen.add(trimmed.toLowerCase());
                metas.push({
                    name: trimmed,
                    label: trimmed,
                    dataType: String(dataType || "STRING").toUpperCase(),
                    group: "Subform Fields",
                    sampleValues: []
                });
            }
        };
        if (childDs && childTbl) {
            const key = `${childDs}|${childTbl}`.toLowerCase();
            let schema = this.ctrl.editorState.subformSchemas[key];
            if (!schema) {
                const paths = resolveDatasourceApiPaths(childDs, childTbl);
                if (paths) {
                    const res = await this.ctrl.deps.apiJson(paths.schemaUrl, { skipDisconnectModal: true, isMutation: false });
                    if (res.ok && res.data) {
                        schema = res.data;
                        this.ctrl.editorState.subformSchemas[key] = schema;
                    }
                }
            }
            for (const col of schema?.columns || []) {
                pushMeta(col.name, col.datasheetType);
            }
        }
        void sfObj;
        return metas;
    }

    buildSubformSpecFromInspector({ silent = true } = {}) {
        const subformId = (document.getElementById("cell-insp-subform-id")?.value || "").trim();
        if (!subformId) {
            if (!silent) this.setInspectorError("Select a predefined form for the subform cell.");
            return null;
        }
        const linkMode = String(document.getElementById("cell-insp-subform-link-mode")?.value || "NONE").trim().toUpperCase();
        const dsOverride = (document.getElementById("cell-insp-subform-ds")?.value || "").trim() || null;
        const tblOverride = (document.getElementById("cell-insp-subform-tbl")?.value || "").trim() || null;
        const titleOverride = (document.getElementById("cell-insp-subform-title")?.value || "").trim() || null;
        const readOnly = Boolean(document.getElementById("cell-insp-subform-ro")?.checked);
        const scrollable = Boolean(document.getElementById("cell-insp-subform-scroll")?.checked);
        const displayMode = document.getElementById("cell-insp-subform-mode")?.value || "SINGLE";

        let foreignKeyName = null;
        let fieldMappings = {};
        let predicate = null;

        if (linkMode === "FOREIGN_KEY") {
            const fkSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-subform-fk-select"));
            const opt = fkSel && fkSel.selectedIndex >= 0 ? fkSel.options[fkSel.selectedIndex] : null;
            if (opt && opt.value) {
                foreignKeyName = opt.dataset.fkName || null;
                if (opt.dataset.mappings) {
                    try {
                        fieldMappings = JSON.parse(opt.dataset.mappings);
                    } catch {
                        fieldMappings = {};
                    }
                }
            }
            const extraPred = (this.inlineEditors.subformExtraPred?.getValue() ?? document.getElementById("cell-insp-subform-extra-predicate")?.value ?? "").trim();
            predicate = extraPred || null;
        } else if (linkMode === "FIELD_MAPPING") {
            const rows = document.querySelectorAll("#cell-insp-subform-mapping-rows .form-subform-mapping-row");
            rows.forEach(rowEl => {
                const p = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-sf-map-parent"))?.value || "").trim();
                const cField = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-sf-map-child"))?.value || "").trim();
                if (p && cField) {
                    fieldMappings[p] = cField;
                }
            });
            const extraPred = (this.inlineEditors.subformExtraPred?.getValue() ?? document.getElementById("cell-insp-subform-extra-predicate")?.value ?? "").trim();
            predicate = extraPred || null;
        } else if (linkMode === "PREDICATE") {
            predicate = (this.inlineEditors.subformPred?.getValue() ?? document.getElementById("cell-insp-subform-predicate")?.value ?? "").trim() || null;
            if (!silent && !predicate) {
                this.setInspectorError("Enter a restricting predicate expression.");
                return null;
            }
        }

        return {
            formId: subformId,
            title: titleOverride,
            datasourceId: dsOverride,
            tableName: tblOverride,
            linkMode,
            foreignKeyName,
            fieldMappings,
            predicate,
            readOnly,
            scrollable,
            displayMode
        };
    }

    async testSubformRestrictionFromInspector(r, c) {
        const resultEl = document.getElementById("cell-insp-subform-test-result");
        const setTestResult = (cls, msg) => {
            if (!resultEl) return;
            resultEl.className = `form-subform-test-result inline-status ${cls}`;
            resultEl.textContent = msg;
        };

        const spec = this.buildSubformSpecFromInspector({ silent: false });
        if (!spec) {
            setTestResult("error", "Configure subform ID and restriction first.");
            return;
        }
        this.applyInspectorToDraft(r, c, { silent: true, rerenderInspector: false });

        const draft = this.ctrl.editorState.draft;
        let sampleParent = this.ctrl.editorState.previewValues || this.ctrl.editorState.previewRowSample || null;
        if (!sampleParent && draft.datasourceId && draft.tableName) {
            const paths = resolveDatasourceApiPaths(draft.datasourceId, draft.tableName);
            if (paths) {
                const rowRes = await this.ctrl.deps.apiJson(`${paths.rowsUrl}?limit=1`, { skipDisconnectModal: true, isMutation: false });
                if (rowRes.ok && Array.isArray(rowRes.data?.rows) && rowRes.data.rows.length > 0) {
                    sampleParent = rowRes.data.rows[0];
                    this.ctrl.editorState.previewRowSample = sampleParent;
                }
            }
        }

        setTestResult("info", "Testing…");
        const res = await this.ctrl.deps.apiJson("/api/v1/forms/subforms/query", {
            method: "POST",
            body: JSON.stringify({
                parentFormId: draft.id || null,
                parentDatasourceId: draft.datasourceId || null,
                parentTableName: draft.tableName || null,
                subform: spec,
                parentValues: sampleParent || {},
                isNewParent: !sampleParent,
                limit: 20,
                offset: 0
            }),
            skipDisconnectModal: true,
            isMutation: false
        });
        if (!res.ok) {
            setTestResult("error", res.data?.error || this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const data = res.data || {};
        if (data.waitingForParent) {
            setTestResult("warn", data.waitingReason || "Waiting for parent values.");
            return;
        }
        const count = data.totalCount ?? (Array.isArray(data.rows) ? data.rows.length : 0);
        const refVals = (data.referencedParentFields || [])
            .map(pf => `${pf}=${sampleParent?.[pf] ?? "null"}`)
            .slice(0, 3)
            .join(", ");
        setTestResult("ok", `Matched ${count} row(s)${refVals ? ` (${refVals})` : ""}`);
    }

    removeCellFromDraft(r, c) {
        this.ctrl.editorState.draft.cells = (this.ctrl.editorState.draft.cells || [])
            .filter(cell => !(cell.row === r && cell.column === c));
    }

    applyInspectorToDraft(r, c, { silent = false, rerenderInspector = true } = {}) {
        if (!silent) this.setInspectorError(null);
        const kind = document.getElementById("cell-insp-kind")?.value || "EMPTY";
        const rowSpan = Math.max(1, Number(document.getElementById("cell-insp-rowspan")?.value || 1));
        const colSpan = Math.max(1, Number(document.getElementById("cell-insp-colspan")?.value || 1));
        const d = this.ctrl.editorState.draft;

        if (r + rowSpan > d.rows.length || c + colSpan > d.columns.length) {
            if (!silent) this.setInspectorError("Cell span exceeds current grid dimensions.");
            return false;
        }
        for (const other of d.cells || []) {
            if (other.row === r && other.column === c) continue;
            const ors = Math.max(1, Number(other.rowSpan || 1));
            const ocs = Math.max(1, Number(other.colSpan || 1));
            const overlapR = r < other.row + ors && r + rowSpan > other.row;
            const overlapC = c < other.column + ocs && c + colSpan > other.column;
            if (overlapR && overlapC) {
                if (!silent) this.setInspectorError(`Cell span overlaps existing cell at (${other.row}, ${other.column}).`);
                return false;
            }
        }

        if (kind === "EMPTY") {
            if (!silent) this.ctrl.designerEditor.pushUndoSnapshot();
            this.removeCellFromDraft(r, c);
            if (rowSpan > 1 || colSpan > 1) {
                d.cells.push({ row: r, column: c, rowSpan, colSpan, contentKind: "EMPTY" });
            }
            if (rerenderInspector) this.ctrl.designerCanvas.renderDesigner();
            else {
                this.ctrl.designerCanvas.renderGridCanvas();
                this.ctrl.designerCanvas.updateSelectionToolbar();
            }
            return true;
        }

        if (kind === "WIDGET") {
            const widgetType = document.getElementById("cell-insp-widget-type")?.value || "TEXT_INPUT";
            const label = (document.getElementById("cell-insp-widget-label")?.value || "").trim() || null;
            const fieldName = (document.getElementById("cell-insp-widget-field")?.value || "").trim() || null;
            const placeholder = document.getElementById("cell-insp-widget-placeholder")?.value || null;
            const defRaw = document.getElementById("cell-insp-widget-default")?.value ?? "";
            const defaultValue = defRaw === "" ? null : defRaw;
            const options = parseWidgetOptionsText(document.getElementById("cell-insp-widget-options")?.value || "");

            let properties = {};
            try {
                const rawProps = (this.inlineEditors.widgetProps?.getValue() ?? document.getElementById("cell-insp-widget-props")?.value ?? "").trim();
                properties = rawProps ? JSON.parse(rawProps) : {};
            } catch (err) {
                if (!silent) this.setInspectorError(`Invalid widget properties JSON: ${err.message}`);
                return false;
            }

            // Merge structured contextual properties cleanly
            const setOptStr = (elId, key) => {
                const el = document.getElementById(elId);
                if (!el) return;
                const val = el.value.trim();
                if (val) properties[key] = val;
                else delete properties[key];
            };
            const setOptNum = (elId, key) => {
                const el = document.getElementById(elId);
                if (!el) return;
                const val = el.value.trim();
                if (val !== "" && !Number.isNaN(Number(val))) properties[key] = Number(val);
                else delete properties[key];
            };

            if (widgetType === "LABEL") {
                if (label) properties.text = label;
                setOptStr("cell-insp-lbl-style", "style");
            }
            if (widgetType === "COMPUTED") {
                setOptStr("cell-insp-formula", "formula");
                setOptStr("cell-insp-fmt", "format");
                setOptNum("cell-insp-decimals", "decimals");
                const sym = document.getElementById("cell-insp-currency")?.value.trim();
                if (sym) {
                    if (properties.format === "currency") properties.currencySymbol = sym;
                    else properties.prefix = sym;
                } else {
                    delete properties.currencySymbol;
                    delete properties.prefix;
                }
            }
            let lookup = null;
            if (isFieldWidgetBindable(widgetType)) {
                const lkpMode = String(document.getElementById("cell-insp-lookup-mode")?.value || "AUTO").toUpperCase();
                const allowCustom = Boolean(document.getElementById("cell-insp-lookup-allow-custom")?.checked);
                delete properties.lookupDatasourceId;
                delete properties.lookupTableName;
                delete properties.lookupValueColumn;
                delete properties.lookupLabelColumn;
                if (lkpMode === "AUTO") {
                    if (allowCustom) {
                        lookup = { sourceType: "AUTO", allowCustomValue: true };
                    }
                    if (widgetType === "LOOKUP") properties.autoLookup = true;
                } else if (lkpMode === "NONE") {
                    delete properties.autoLookup;
                    lookup = { sourceType: "NONE", allowCustomValue: allowCustom };
                } else if (lkpMode === "STATIC") {
                    delete properties.autoLookup;
                    const staticOpts = parseWidgetOptionsText(document.getElementById("cell-insp-lookup-static")?.value || "");
                    lookup = { sourceType: "STATIC", allowCustomValue: allowCustom, staticOptions: staticOpts };
                } else if (lkpMode === "TABLE") {
                    delete properties.autoLookup;
                    const dispColsRaw = (document.getElementById("cell-insp-lookup-dispcols")?.value || "")
                        .split(",").map(s => s.trim()).filter(Boolean);
                    lookup = {
                        sourceType: "TABLE",
                        allowCustomValue: allowCustom,
                        targetDatasourceId: (document.getElementById("cell-insp-lookup-ds")?.value || "").trim() || null,
                        targetTable: (document.getElementById("cell-insp-lookup-table")?.value || "").trim() || null,
                        valueColumn: (document.getElementById("cell-insp-lookup-valcol")?.value || "").trim() || null,
                        displayColumns: dispColsRaw
                    };
                } else if (lkpMode === "CODE") {
                    delete properties.autoLookup;
                    lookup = {
                        sourceType: "CODE",
                        allowCustomValue: allowCustom,
                        pluginName: (document.getElementById("cell-insp-lookup-plugin")?.value || "").trim() || null,
                        runtime: (document.getElementById("cell-insp-lookup-runtime")?.value || "").trim() || null,
                        gitRepo: (document.getElementById("cell-insp-lookup-git-repo")?.value || "").trim() || null,
                        gitCommitHash: (document.getElementById("cell-insp-lookup-git-commit")?.value || "").trim() || null
                    };
                }
            }
            if (widgetType === "BUTTON") {
                const act = document.getElementById("cell-insp-btn-action")?.value || "SUBMIT";
                const propsEditorFocused = Boolean(
                    this.inlineEditors.widgetProps?.view?.hasFocus
                    || document.activeElement?.id === "cell-insp-widget-props"
                );
                properties.action = act;
                setOptStr("cell-insp-btn-variant", "variant");
                if (act === "RUN_UPDATE") {
                    if (!propsEditorFocused) {
                        const selUpdId = normalizeUpdateId(document.getElementById("cell-insp-btn-update-id")?.value || "");
                        if (selUpdId) properties.updateId = selUpdId;
                        else delete properties.updateId;

                        const paramMappings = {};
                        document.querySelectorAll("#cell-insp-btn-update-params .form-subform-mapping-row").forEach(rowEl => {
                            const pName = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-upd-param-name"))?.value || "").trim();
                            const pExpr = (/** @type {HTMLInputElement | null} */ (rowEl.querySelector(".cell-insp-upd-param-val"))?.value || "").trim();
                            if (pName && pExpr !== "") {
                                paramMappings[pName] = pExpr;
                            }
                        });
                        if (Object.keys(paramMappings).length > 0) properties.paramMappings = paramMappings;
                        else delete properties.paramMappings;

                        const confirmChk = document.getElementById("cell-insp-btn-update-confirm")?.checked;
                        if (confirmChk) properties.confirm = true;
                        else delete properties.confirm;

                        setOptStr("cell-insp-btn-update-confirm-msg", "confirmMessage");

                        const dryRunChk = document.getElementById("cell-insp-btn-update-dryrun")?.checked;
                        if (dryRunChk) properties.dryRun = true;
                        else delete properties.dryRun;

                        const refreshChk = document.getElementById("cell-insp-btn-update-refresh");
                        if (refreshChk) {
                            if (refreshChk.checked) delete properties.refreshForm;
                            else properties.refreshForm = false;
                        }

                        const showResultChk = document.getElementById("cell-insp-btn-update-showresult");
                        if (showResultChk) {
                            if (showResultChk.checked) delete properties.showResult;
                            else properties.showResult = false;
                        }

                        const contVal = document.getElementById("cell-insp-btn-update-continue")?.value;
                        if (contVal === "true") properties.continueOnError = true;
                        else if (contVal === "false") properties.continueOnError = false;
                        else delete properties.continueOnError;
                    }
                } else {
                    const tgt = document.getElementById("cell-insp-btn-target")?.value.trim() || "";
                    const btnMethod = document.getElementById("cell-insp-btn-method")?.value?.toUpperCase() || "";
                    if (act === "CALL_ENDPOINT") {
                        const existingWidget = (d.cells || []).find(cell => cell.row === r && cell.column === c)?.widget || null;
                        if (tgt) properties.endpointPath = tgt;
                        if (btnMethod) {
                            properties.httpMethod = btnMethod;
                            if (properties.endpointCall && typeof properties.endpointCall === "object") {
                                properties.endpointCall = { ...properties.endpointCall, method: btnMethod };
                            }
                        }
                        if (existingWidget?.properties?.endpointCall && !properties.endpointCall) {
                            properties.endpointCall = existingWidget.properties.endpointCall;
                        }
                        if (existingWidget?.properties?.requestBody !== undefined && properties.requestBody === undefined) {
                            properties.requestBody = existingWidget.properties.requestBody;
                        }
                        if (existingWidget?.properties?.responseMappings !== undefined && properties.responseMappings === undefined) {
                            properties.responseMappings = existingWidget.properties.responseMappings;
                        }
                    }
                    else if (act === "OPEN_FORM") { if (tgt) properties.targetFormId = tgt; }
                    else if (act === "OPEN_URI") { if (tgt) properties.targetUri = tgt; }
                    setOptStr("cell-insp-btn-handler", "handlerName");
                    const sfRaw = document.getElementById("cell-insp-btn-setfields")?.value.trim();
                    if (sfRaw) {
                        try { properties.setFields = JSON.parse(sfRaw); } catch { /* ignore until valid */ }
                    } else {
                        delete properties.setFields;
                    }
                }
            }
            if (widgetType === "RATING") {
                setOptNum("cell-insp-max-stars", "maxStars");
            }
            if (widgetType === "BADGE") {
                setOptStr("cell-insp-badge-tmpl", "template");
                const cm = parseKeyValueLines(document.getElementById("cell-insp-badge-colors")?.value || "");
                if (Object.keys(cm).length > 0) properties.colorMap = cm;
                else delete properties.colorMap;
            }
            if (widgetType === "PROGRESS") {
                setOptStr("cell-insp-prog-formula", "formula");
                setOptNum("cell-insp-prog-min", "min");
                setOptNum("cell-insp-prog-max", "max");
            }
            if (widgetType === "UUID_INPUT") {
                const ag = document.getElementById("cell-insp-uuid-autogen")?.checked;
                if (ag) properties.autoGenerate = true;
                else delete properties.autoGenerate;
            }

            setOptStr("cell-insp-cond-visible", "visibleWhen");
            setOptStr("cell-insp-cond-ro", "readOnlyWhen");
            setOptStr("cell-insp-cond-req", "requiredWhen");
            const hideLbl = document.getElementById("cell-insp-widget-hidelbl")?.checked;
            if (hideLbl) properties.hideLabel = true;
            else delete properties.hideLabel;

            // Validation object
            const readIntOrNull = (id) => {
                const v = document.getElementById(id)?.value?.trim();
                return v === "" || v == null ? null : Math.trunc(Number(v));
            };
            const readNumOrNull = (id) => {
                const v = document.getElementById(id)?.value?.trim();
                return v === "" || v == null ? null : Number(v);
            };
            const minLength = readIntOrNull("cell-insp-val-minlen");
            const maxLength = readIntOrNull("cell-insp-val-maxlen");
            const min = readNumOrNull("cell-insp-val-min");
            const max = readNumOrNull("cell-insp-val-max");
            const step = readNumOrNull("cell-insp-val-step");
            const pattern = document.getElementById("cell-insp-val-pattern")?.value || null;
            const customType = document.getElementById("cell-insp-val-customtype")?.value.trim() || null;
            const valMsg = document.getElementById("cell-insp-val-msg")?.value.trim() || null;
            const hasValidation = [minLength, maxLength, min, max, step, pattern, customType, valMsg].some(x => x != null && x !== "");
            const validation = hasValidation
                ? { minLength, maxLength, min, max, step, pattern: pattern || null, customType, message: valMsg }
                : null;

            const alignH = document.getElementById("cell-insp-align-h")?.value || "STRETCH";
            const alignV = document.getElementById("cell-insp-align-v")?.value || "MIDDLE";
            const alignment = (alignH !== "STRETCH" || alignV !== "MIDDLE") ? { horizontal: alignH, vertical: alignV } : null;

            if (this.inlineEditors.widgetProps) {
                if (!this.inlineEditors.widgetProps.view.hasFocus) {
                    this.inlineEditors.widgetProps.setValue(JSON.stringify(properties), { preserveHistory: false });
                }
            } else {
                const propsEl = /** @type {HTMLTextAreaElement | null} */ (document.getElementById("cell-insp-widget-props"));
                if (propsEl && document.activeElement !== propsEl) {
                    propsEl.value = JSON.stringify(properties);
                }
            }

            if (!silent) this.ctrl.designerEditor.pushUndoSnapshot();
            const cell = {
                row: r, column: c, rowSpan, colSpan, contentKind: "WIDGET",
                widget: {
                    type: widgetType,
                    widgetId: (document.getElementById("cell-insp-widget-id")?.value || "").trim() || null,
                    label,
                    fieldName,
                    placeholder,
                    defaultValue,
                    required: Boolean(document.getElementById("cell-insp-widget-req")?.checked),
                    readOnly: Boolean(document.getElementById("cell-insp-widget-ro")?.checked),
                    disabled: Boolean(document.getElementById("cell-insp-widget-dis")?.checked),
                    visible: document.getElementById("cell-insp-widget-vis")?.checked !== false,
                    tooltip: (document.getElementById("cell-insp-widget-tooltip")?.value || "").trim() || null,
                    options,
                    lookup,
                    validation,
                    alignment,
                    properties
                }
            };
            this.removeCellFromDraft(r, c);
            d.cells.push(cell);
            if (rerenderInspector) this.ctrl.designerCanvas.renderDesigner();
            else {
                this.ctrl.designerCanvas.renderDesignerPalette();
                this.ctrl.designerCanvas.renderGridCanvas();
                this.ctrl.designerCanvas.updateSelectionToolbar();
            }
            return true;
        }

        const subformSpec = this.buildSubformSpecFromInspector({ silent });
        if (!subformSpec) {
            return false;
        }
        if (!silent) this.ctrl.designerEditor.pushUndoSnapshot();
        const cell = {
            row: r,
            column: c,
            rowSpan,
            colSpan,
            contentKind: "SUBFORM",
            subform: subformSpec
        };
        this.removeCellFromDraft(r, c);
        d.cells.push(cell);
        if (rerenderInspector) this.ctrl.designerCanvas.renderDesigner();
        else {
            this.ctrl.designerCanvas.renderGridCanvas();
            this.ctrl.designerCanvas.updateSelectionToolbar();
        }
        return true;
    }
}
