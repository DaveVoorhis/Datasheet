import { createBlankFormDraft, normalizeComparableValue } from "./forms/helpers.js";
import { buildEditingMapFromPayload } from "./shared/row-editing-utils.js";
import { FormRuntime } from "./forms/runtime.js";
import { FormCodeBehind } from "./forms/code-behind.js";
import { FormWidgets } from "./forms/widgets.js";
import { FormSubforms } from "./forms/subforms.js";
import { FormActions } from "./forms/actions.js";
import { FormDesignerEditor } from "./forms/designer-editor.js";
import { FormDesignerCanvas } from "./forms/designer-canvas.js";
import { FormInspector } from "./forms/inspector.js";

/**
 * Facade and shared state container for runtime form rendering and visual form design.
 */
export class FormsController {
    /**
     * @param {import('./forms/types.js').FormsControllerDeps} deps
     */
    constructor(deps) {
        /** @type {import('./forms/types.js').FormsControllerDeps} */
        this.deps = deps;

        /** @type {import('./forms/types.js').FormRuntimeState} */
        this.runtimeState = {
            form: null,
            schema: null,
            allRows: [],
            rows: [],
            pageInfo: null,
            recordIndex: 0,
            isNewRecord: false,
            values: {},
            baselineValues: {},
            isDirty: false,
            rowEtags: new Map(),
            currentRowEtag: null,
            staleRecordEvent: null,
            remoteRowEditors: new Map(),
            _lastReportedEditingSig: "",
            fieldErrors: {},
            showRecordList: false,
            subformData: {},
            lookupCache: {},
            viewParams: {},
            renderSeq: 0,
            actionOutput: null,
            activeCtx: null,
            widgetStatePatches: {},
            lastCommittedValues: {},
            globalFilter: "",
            colFilters: {},
            showColFilters: false,
            sortSpecs: []
        };

        this._applyingCodeBehindPatch = false;

        /** @type {import('./forms/types.js').FormEditorState} */
        this.editorState = {
            editingId: null,
            mode: "VISUAL", // 'VISUAL' | 'PREVIEW' | 'JSON'
            draft: createBlankFormDraft(),
            selectedRow: 0,
            selectedCol: 0,
            selection: { anchorRow: 0, anchorCol: 0, focusRow: 0, focusCol: 0 },
            activeTrack: null,
            boundSchema: null,
            boundColumns: [],
            boundViewMeta: null,
            relatedTables: [],
            referencedTables: [],
            allRelationships: [],
            subformSchemas: {},
            subformRelationshipsCache: {},
            undoStack: [],
            redoStack: [],
            clipboardCell: null,
            inspectorOpen: false,
            settingsOpen: false,
            paletteOpen: false,
            previewValues: null,
            previewSubformData: {},
            previewRowSample: null
        };

        this.runtime = new FormRuntime(this);
        this.codeBehind = new FormCodeBehind(this);
        this.widgets = new FormWidgets(this);
        this.subforms = new FormSubforms(this);
        this.actions = new FormActions(this);
        if (this.isAppMode()) {
            this.designerEditor = null;
            this.designerCanvas = null;
            this.inspector = null;
        } else {
            this.designerEditor = new FormDesignerEditor(this);
            this.designerCanvas = new FormDesignerCanvas(this);
            this.inspector = new FormInspector(this);

            this.designerEditor.wireEditorEvents();
        }
    }

    isAppMode() {
        return Boolean(this.deps.appMode);
    }

    isAppReadOnly() {
        return Boolean(this.deps.isAppReadOnly?.());
    }

    getEls() {
        return this.deps.els;
    }

    isRuntimeDirty() {
        return Boolean(this.runtimeState.isDirty);
    }

    confirmDiscardDirtyIfNeeded() {
        if (!this.runtimeState.isDirty) return true;
        return window.confirm("You have unsaved changes in this form. Discard them?");
    }

    recomputeDirtyFlag() {
        const vals = this.runtimeState.values || {};
        const base = this.runtimeState.baselineValues || {};
        const form = this.runtimeState.form;
        const schema = this.runtimeState.schema;
        let boundFields = null;
        if (form?.datasourceId && form?.tableName && schema && !this.codeBehind.hasActiveCodeBehind(form)) {
            const set = new Set();
            for (const col of schema.columns || []) {
                if (col?.name) set.add(String(col.name).toLowerCase());
            }
            for (const wt of form.writeTargets || []) {
                if (!wt || wt.enabled === false) continue;
                if (wt.primaryKeyField) set.add(String(wt.primaryKeyField).toLowerCase());
                for (const k of Object.keys(wt.fieldMappings || {})) {
                    set.add(String(k).toLowerCase());
                }
            }
            if (set.size > 0) {
                boundFields = set;
            }
        }
        const keys = new Set([...Object.keys(vals), ...Object.keys(base)]);
        let dirty = false;
        for (const k of keys) {
            if (boundFields && !boundFields.has(String(k).toLowerCase())) continue;
            if (normalizeComparableValue(vals[k]) !== normalizeComparableValue(base[k])) {
                dirty = true;
                break;
            }
        }
        this.runtimeState.isDirty = dirty;
        const pill = document.getElementById("form-dirty-pill");
        if (pill) {
            pill.classList.toggle("hidden", !dirty);
        }
        this.syncLocalFormEditingState();
    }

    syncLocalFormEditingState({ force = false } = {}) {
        const report = this.deps.reportRowEditing;
        if (typeof report !== "function") return;
        const form = this.runtimeState.form;
        const dsId = form?.datasourceId ? String(form.datasourceId).trim() : "";
        const tbl = form?.tableName ? String(form.tableName).trim() : "";
        const pk = (!this.runtimeState.isNewRecord && this.runtimeState.isDirty)
            ? this.codeBehind.getCurrentRuntimePrimaryKey(form)
            : null;
        const rowKeys = (dsId && tbl && pk != null && String(pk).trim() !== "")
            ? [String(pk).trim()]
            : [];
        const sig = rowKeys.length > 0
            ? `${dsId.toLowerCase()}::${tbl.toLowerCase()}::${rowKeys[0]}`
            : "";
        if (!force && sig === this.runtimeState._lastReportedEditingSig) {
            return;
        }
        this.runtimeState._lastReportedEditingSig = sig;
        if (rowKeys.length === 0) {
            report(null, null, [], this.isAppMode() ? "app" : "form");
        } else {
            report(dsId, tbl, rowKeys, this.isAppMode() ? "app" : "form");
        }
    }

    clearLocalFormEditingState() {
        const report = this.deps.reportRowEditing;
        if (typeof report !== "function") return;
        if (this.runtimeState._lastReportedEditingSig !== "") {
            this.runtimeState._lastReportedEditingSig = "";
            report(null, null, [], this.isAppMode() ? "app" : "form");
        }
    }

    handleRowEditingEvent(evt) {
        if (!evt || typeof evt !== "object") return;
        const form = this.runtimeState.form;
        if (!form?.datasourceId || !form?.tableName) return;
        if (!evt.datasourceId || !evt.tableName) return;
        if (String(evt.datasourceId).toLowerCase() !== String(form.datasourceId).toLowerCase()
                || String(evt.tableName).toLowerCase() !== String(form.tableName).toLowerCase()) {
            return;
        }
        const selfId = typeof this.deps.getClientId === "function" ? this.deps.getClientId() : "";
        this.runtimeState.remoteRowEditors = buildEditingMapFromPayload(evt.row?.editingRows, selfId);
        this.runtime.updateConcurrencyPills();
    }

    handleRemoteRowEvent(evt) {
        if (!evt || typeof evt !== "object") return;
        const et = String(evt.eventType || "").toUpperCase();
        if (et !== "ROW_UPDATED" && et !== "ROW_DELETED") return;
        const form = this.runtimeState.form;
        if (!form?.datasourceId || !form?.tableName || !this.runtimeState.isDirty || this.runtimeState.isNewRecord) {
            return;
        }
        if (!evt.datasourceId || !evt.tableName) return;
        if (String(evt.datasourceId).toLowerCase() !== String(form.datasourceId).toLowerCase()
                || String(evt.tableName).toLowerCase() !== String(form.tableName).toLowerCase()) {
            return;
        }
        const pk = this.codeBehind.getCurrentRuntimePrimaryKey(form);
        if (pk == null || evt.rowKey == null || String(pk) !== String(evt.rowKey)) {
            return;
        }
        this.runtimeState.staleRecordEvent = {
            eventType: et,
            rowKey: String(evt.rowKey),
            row: evt.row || null,
            detectedAt: Date.now()
        };
        this.runtime.updateConcurrencyPills();
        this.actions.setRuntimeStatus(
            "warn",
            et === "ROW_DELETED"
                ? `Record '${evt.rowKey}' was deleted remotely while you were editing. Save to resolve or click Reset.`
                : `Record '${evt.rowKey}' was updated remotely while you were editing. Save to resolve conflict.`
        );
    }

    async applyExternalGlobalFilter(filterText) {
        return this.runtime.applyExternalGlobalFilter(filterText);
    }

    async renderRuntimeView(form, options = {}) {
        return this.runtime.renderRuntimeView(form, options);
    }

    async refreshRuntimeDataPreservingState() {
        return this.runtime.refreshRuntimeDataPreservingState();
    }

    openEditor(existingForm = null) {
        if (this.isAppMode() || !this.designerEditor) return;
        return this.designerEditor.openEditor(existingForm);
    }

    async openEditorForTable(dsId, tableName) {
        if (this.isAppMode() || !this.designerEditor) return;
        return this.designerEditor.openEditorForTable(dsId, tableName);
    }

    async openEditorForEndpoint(target, initialValues = null) {
        if (this.isAppMode() || !this.designerEditor) return;
        return this.designerEditor.openEditorForEndpoint(target, initialValues);
    }

    openEditorWithGeneratedForm(formDef) {
        if (this.isAppMode() || !this.designerEditor) return;
        return this.designerEditor.openEditorWithGeneratedForm(formDef);
    }

    closeEditor() {
        if (this.isAppMode() || !this.designerEditor) return;
        return this.designerEditor.closeEditor();
    }
}
