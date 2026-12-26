import {
    humanizeFieldName
} from "../form-expr.js";
import {
    CODE_BEHIND_EVENTS
} from "./constants.js";
import {
    normalizeUpdateId,
    resolveRunUpdateParams
} from "./actions.js";
import {
    setElementClass,
    columnLetters,
    formatCellRef,
    escapeHtmlLocal,
    defaultColumnTrack,
    defaultRowTrack,
    cloneFormDef,
    createBlankFormDraft,
    sanitizeIdFragment,
    resolveDatasourceApiPaths,
    getAllDatasourceEntries,
    widgetTypeForColumn,
    isViewDatasource,
    parseParamsMapInput,
    formatParamsMapOutput,
    parseFieldMappingLines,
    formatFieldMappingLines
} from "./helpers.js";
import { upgradeTextareaToCodeEditor } from "../app/cm-toolbar.js";

/**
 * @typedef {import('../forms-ui.js').FormsController} FormsController
 */

export class FormDesignerEditor {
    /**
     * @param {FormsController} ctrl
     */
    constructor(ctrl) {
        /** @type {FormsController} */
        this.ctrl = ctrl;
        /** @type {any} */
        this.formJsonEditor = null;
        /** @type {any} */
        this.cbConfigEditor = null;
    }

    ensureFormJsonEditor() {
        if (this.formJsonEditor) return this.formJsonEditor;
        const e = this.ctrl.getEls();
        if (!e.formEditorJsonTextarea) return null;
        this.formJsonEditor = upgradeTextareaToCodeEditor(e.formEditorJsonTextarea, {
            language: "json",
            fill: true,
            onOpenWorkbench: typeof this.ctrl.deps.openCodeBufferInWorkbench === "function"
                ? (ed) => {
                    const fid = this.ctrl.editorState.draft?.id || "New Form";
                    void this.ctrl.deps.openCodeBufferInWorkbench({
                        title: `Form JSON · ${fid}`,
                        content: ed.getValue(),
                        language: "json",
                        saveLabel: "Apply to Form",
                        returnPanelEl: e.formEditorPanel,
                        onSave: (next) => {
                            this.setFormJsonValue(next);
                            return true;
                        }
                    });
                }
                : null
        });
        return this.formJsonEditor;
    }

    getFormJsonValue() {
        const ed = this.ensureFormJsonEditor();
        return ed ? ed.getValue() : (this.ctrl.getEls().formEditorJsonTextarea?.value || "");
    }

    setFormJsonValue(val) {
        const ed = this.ensureFormJsonEditor();
        if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
        else if (this.ctrl.getEls().formEditorJsonTextarea) {
            this.ctrl.getEls().formEditorJsonTextarea.value = String(val ?? "");
        }
    }

    ensureCbConfigEditor() {
        if (this.cbConfigEditor) return this.cbConfigEditor;
        const e = this.ctrl.getEls();
        if (!e.formEditorCbConfig) return null;
        this.cbConfigEditor = upgradeTextareaToCodeEditor(e.formEditorCbConfig, {
            language: "json",
            compact: true,
            onOpenWorkbench: typeof this.ctrl.deps.openCodeBufferInWorkbench === "function"
                ? (ed) => {
                    const fid = this.ctrl.editorState.draft?.id || "Form";
                    void this.ctrl.deps.openCodeBufferInWorkbench({
                        title: `Code-Behind Config JSON · ${fid}`,
                        content: ed.getValue(),
                        language: "json",
                        saveLabel: "Apply to Form",
                        returnPanelEl: e.formEditorPanel,
                        onSave: (next) => {
                            this.setCbConfigValue(next);
                            return true;
                        }
                    });
                }
                : null
        });
        return this.cbConfigEditor;
    }

    getCbConfigValue() {
        const ed = this.ensureCbConfigEditor();
        return ed ? ed.getValue() : (this.ctrl.getEls().formEditorCbConfig?.value || "");
    }

    setCbConfigValue(val) {
        const ed = this.ensureCbConfigEditor();
        if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
        else if (this.ctrl.getEls().formEditorCbConfig) {
            this.ctrl.getEls().formEditorCbConfig.value = String(val ?? "");
        }
    }

    wireEditorEvents() {
        const e = this.ctrl.getEls();
        if (!e.formEditorPanel) return;

        e.formEditorClose?.addEventListener("click", () => this.closeEditor());
        e.formEditorCancelBtn?.addEventListener("click", () => this.closeEditor());
        e.formEditorSubmitBtn?.addEventListener("click", () => void this.submitFormEditor());
        e.formEditorDeleteBtn?.addEventListener("click", () => void this.deleteEditingForm());
        e.formEditorDuplicateBtn?.addEventListener("click", () => void this.duplicateEditingForm());
        e.formEditorRenameBtn?.addEventListener("click", () => void this.renameEditingForm());
        e.formEditorOpenDsBtn?.addEventListener("click", () => {
            if (this.ctrl.editorState.editingId && this.ctrl.deps.openFormDatasource) {
                this.closeEditor();
                void this.ctrl.deps.openFormDatasource(this.ctrl.editorState.editingId);
            }
        });

        e.formEditorModeVisualBtn?.addEventListener("click", () => void this.switchEditorMode("VISUAL"));
        e.formEditorModePreviewBtn?.addEventListener("click", () => void this.switchEditorMode("PREVIEW"));
        e.formEditorModeJsonBtn?.addEventListener("click", () => void this.switchEditorMode("JSON"));
        e.formEditorPreviewRefreshBtn?.addEventListener("click", () => {
            this.ctrl.editorState.previewValues = null;
            this.ctrl.editorState.previewSubformData = {};
            void this.renderEditorPreview();
        });

        e.formEditorDs?.addEventListener("change", () => {
            this.ctrl.editorState.draft.datasourceId = e.formEditorDs.value || null;
            this.populateTableSelect(e.formEditorDs.value, null);
            this.ctrl.editorState.draft.tableName = e.formEditorTable.value || null;
            this.ctrl.editorState.previewRowSample = null;
            void this.refreshBoundColumns();
        });
        e.formEditorTable?.addEventListener("change", () => {
            this.ctrl.editorState.draft.tableName = e.formEditorTable.value || null;
            this.ctrl.editorState.previewRowSample = null;
            void this.refreshBoundColumns();
        });
        e.formEditorUseActiveBtn?.addEventListener("click", () => {
            const target = this.ctrl.deps.getActiveBindableTarget ? this.ctrl.deps.getActiveBindableTarget() : null;
            if (!target) return;
            this.populateDatasourceSelect(target.datasourceId, target.tableName);
            this.ctrl.editorState.draft.datasourceId = target.datasourceId;
            this.ctrl.editorState.draft.tableName = target.tableName;
            void this.refreshBoundColumns();
        });
        e.formEditorPopulateBtn?.addEventListener("click", () => void this.populateGridFromBoundTable());
        e.formEditorPopulateEndpointBtn?.addEventListener("click", () => void this.populateGridFromSelectedEndpoint());
        e.formEditorDetectTargetsBtn?.addEventListener("click", () => void this.autoDetectViewWriteTargets({ quiet: false }));
        e.formEditorAddTargetBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            if (!Array.isArray(this.ctrl.editorState.draft.writeTargets)) {
                this.ctrl.editorState.draft.writeTargets = [];
            }
            const nextIdx = this.ctrl.editorState.draft.writeTargets.length + 1;
            this.ctrl.editorState.draft.writeTargets.push({
                id: `target-${nextIdx}`,
                datasourceId: "",
                tableName: "",
                primaryKeyField: "",
                primaryKeyColumn: "",
                fieldMappings: {},
                allowInsert: true,
                allowUpdate: true,
                allowDelete: false,
                enabled: true
            });
            this.renderWriteTargetsEditor();
        });
        e.formEditorCbRefreshBtn?.addEventListener("click", () => void this.loadAvailableCodeBehindPlugins());
        e.formEditorCbInspectBtn?.addEventListener("click", () => void this.inspectFormCodeBehind());
        e.formEditorCbScaffoldBtn?.addEventListener("click", () => void this.scaffoldFormCodeBehind());
        e.formEditorCbEditBtn?.addEventListener("click", () => void this.editFormCodeBehindInGit());
        e.formEditorOpenCodeBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            if (typeof this.ctrl.deps.openCodeForForm === "function") {
                void this.ctrl.deps.openCodeForForm(this.ctrl.editorState.draft);
            }
        });
        e.formEditorCbEvents?.addEventListener("change", () => this.syncDraftMetadataFromInputs());
        e.formEditorCbFields?.addEventListener("change", () => this.syncDraftMetadataFromInputs());
        document.getElementById("form-editor-cb-events-all-btn")?.addEventListener("click", () => this.setAllCodeBehindCheckboxes(e.formEditorCbEvents, true));
        document.getElementById("form-editor-cb-events-clear-btn")?.addEventListener("click", () => this.setAllCodeBehindCheckboxes(e.formEditorCbEvents, false));
        document.getElementById("form-editor-cb-fields-all-btn")?.addEventListener("click", () => this.setAllCodeBehindCheckboxes(e.formEditorCbFields, true));
        document.getElementById("form-editor-cb-fields-clear-btn")?.addEventListener("click", () => this.setAllCodeBehindCheckboxes(e.formEditorCbFields, false));

        e.formEditorUndoBtn?.addEventListener("click", () => this.undoDraft());
        e.formEditorRedoBtn?.addEventListener("click", () => this.redoDraft());

        e.formEditorMergeBtn?.addEventListener("click", () => this.ctrl.designerCanvas.mergeSelectedCells());
        e.formEditorUnmergeBtn?.addEventListener("click", () => this.ctrl.designerCanvas.unmergeSelectedCell());
        e.formEditorPropertiesBtn?.addEventListener("click", () => this.ctrl.inspector.toggleInspector());
        e.formEditorSettingsBtn?.addEventListener("click", () => this.toggleSettingsDrawer());
        e.formEditorSettingsEdgeTab?.addEventListener("click", () => this.openSettingsDrawer());
        e.formEditorSettingsCloseBtn?.addEventListener("click", () => this.closeSettingsDrawer({ restoreFocus: true }));
        e.formEditorPaletteBtn?.addEventListener("click", () => this.togglePaletteDrawer());
        e.formEditorPaletteEdgeTab?.addEventListener("click", () => this.openPaletteDrawer());
        e.formEditorPaletteCloseBtn?.addEventListener("click", () => this.closePaletteDrawer({ restoreFocus: true }));
        e.formEditorInspectorEdgeTab?.addEventListener("click", () => this.ctrl.inspector.openInspector());
        e.formEditorInspectorBackdrop?.addEventListener("click", () => {
            if (this.ctrl.inspector?.isInspectorOpen()) {
                this.ctrl.inspector.closeInspector({ restoreFocus: true });
            } else if (this.isSettingsOpen()) {
                this.closeSettingsDrawer({ restoreFocus: true });
            }
        });

        const liveStyleInputs = [e.formEditorGapPx, e.formEditorPaddingPx, e.formEditorMaxWidthPx];
        for (const inp of liveStyleInputs) {
            if (!inp) continue;
            const onStyleChange = () => {
                this.syncDraftMetadataFromInputs();
                if (this.ctrl.editorState.mode === "VISUAL") {
                    this.ctrl.designerCanvas.renderGridCanvas();
                }
            };
            inp.addEventListener("input", onStyleChange);
            inp.addEventListener("change", onStyleChange);
        }
        for (const metaInp of [e.formEditorId, e.formEditorTitleInput]) {
            if (!metaInp) continue;
            const onMetaChange = () => {
                this.syncDraftMetadataFromInputs();
                this.updateHeaderSourceSummary();
            };
            metaInp.addEventListener("input", onMetaChange);
            metaInp.addEventListener("change", onMetaChange);
        }

        e.formEditorAddRowBtn?.addEventListener("click", () => {
            this.pushUndoSnapshot();
            this.syncDraftMetadataFromInputs();
            this.ctrl.editorState.draft.rows.push(defaultRowTrack());
            this.ctrl.designerCanvas.renderDesigner();
        });
        e.formEditorRemRowBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            const rows = this.ctrl.editorState.draft.rows;
            if (rows.length <= 1) return;
            const lastIdx = rows.length - 1;
            const hasContent = (this.ctrl.editorState.draft.cells || []).some(c =>
                c.contentKind !== "EMPTY" && (c.row + (c.rowSpan || 1) > lastIdx)
            );
            if (hasContent) {
                this.setEditorError(`Clear cells in row ${lastIdx + 1} before removing it.`);
                return;
            }
            this.setEditorError(null);
            this.pushUndoSnapshot();
            this.ctrl.designerCanvas.removeTrackAt("ROW", lastIdx);
        });
        e.formEditorAddColBtn?.addEventListener("click", () => {
            this.pushUndoSnapshot();
            this.syncDraftMetadataFromInputs();
            this.ctrl.editorState.draft.columns.push(defaultColumnTrack());
            this.ctrl.designerCanvas.renderDesigner();
        });
        e.formEditorRemColBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            const cols = this.ctrl.editorState.draft.columns;
            if (cols.length <= 1) return;
            const lastIdx = cols.length - 1;
            const hasContent = (this.ctrl.editorState.draft.cells || []).some(c =>
                c.contentKind !== "EMPTY" && (c.column + (c.colSpan || 1) > lastIdx)
            );
            if (hasContent) {
                this.setEditorError(`Clear cells in column ${columnLetters(lastIdx)} before removing it.`);
                return;
            }
            this.setEditorError(null);
            this.pushUndoSnapshot();
            this.ctrl.designerCanvas.removeTrackAt("COL", lastIdx);
        });

        // Keyboard shortcuts while visual designer is open (not editing text inputs)
        document.addEventListener("keydown", (evt) => {
            if (e.formEditorPanel.classList.contains("hidden") || this.ctrl.editorState.mode !== "VISUAL") return;
            const higherModalOpen = () => [
                "connection-modal",
                "text-cell-modal",
                "view-params-modal",
                "file-browser-modal",
                "auth-modal",
                "add-col-modal"
            ].some(id => {
                const modalEl = document.getElementById(id);
                return modalEl && !modalEl.classList.contains("hidden");
            });
            if (this.ctrl.inspector?.isInspectorOpen() || this.isSettingsOpen()) {
                if (evt.key === "Escape" && !higherModalOpen()) {
                    evt.preventDefault();
                    evt.stopPropagation();
                    if (this.ctrl.inspector?.isInspectorOpen()) {
                        this.ctrl.inspector.closeInspector({ restoreFocus: true });
                    } else {
                        this.closeSettingsDrawer({ restoreFocus: true });
                    }
                }
                return;
            }
            if (evt.key === "Escape" && this.isPaletteOpen() && !higherModalOpen()) {
                evt.preventDefault();
                evt.stopPropagation();
                this.closePaletteDrawer({ restoreFocus: true });
                return;
            }
            const active = document.activeElement;
            const tag = active?.tagName || "";
            if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || active?.isContentEditable) return;

            if (evt.key === "Enter" && (!active || active === document.body || active.classList.contains("form-design-cell"))) {
                evt.preventDefault();
                this.ctrl.inspector.openInspector();
                return;
            }

            const mod = evt.metaKey || evt.ctrlKey;
            if (mod && evt.key.toLowerCase() === "z") {
                evt.preventDefault();
                if (evt.shiftKey) this.redoDraft();
                else this.undoDraft();
                return;
            }
            if (mod && evt.key.toLowerCase() === "y") {
                evt.preventDefault();
                this.redoDraft();
                return;
            }
            if (mod && evt.key.toLowerCase() === "c") {
                evt.preventDefault();
                this.ctrl.designerCanvas.copySelectedCell();
                return;
            }
            if (mod && evt.key.toLowerCase() === "x") {
                evt.preventDefault();
                this.ctrl.designerCanvas.copySelectedCell();
                this.ctrl.designerCanvas.clearSelectedCell();
                return;
            }
            if (mod && evt.key.toLowerCase() === "v") {
                evt.preventDefault();
                this.ctrl.designerCanvas.pasteToSelectedCell();
                return;
            }
            if (evt.key === "Delete" || evt.key === "Backspace") {
                evt.preventDefault();
                this.ctrl.designerCanvas.clearSelectedCell();
                return;
            }
            if (["ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight"].includes(evt.key)) {
                evt.preventDefault();
                const d = this.ctrl.editorState.draft;
                const sel = this.ctrl.editorState.selection || {
                    anchorRow: this.ctrl.editorState.selectedRow,
                    anchorCol: this.ctrl.editorState.selectedCol,
                    focusRow: this.ctrl.editorState.selectedRow,
                    focusCol: this.ctrl.editorState.selectedCol
                };
                let fr = sel.focusRow;
                let fc = sel.focusCol;
                if (evt.key === "ArrowUp") fr = Math.max(0, fr - 1);
                if (evt.key === "ArrowDown") fr = Math.min(d.rows.length - 1, fr + 1);
                if (evt.key === "ArrowLeft") fc = Math.max(0, fc - 1);
                if (evt.key === "ArrowRight") fc = Math.min(d.columns.length - 1, fc + 1);
                if (evt.shiftKey) {
                    this.ctrl.editorState.selection.focusRow = fr;
                    this.ctrl.editorState.selection.focusCol = fc;
                    const norm = this.ctrl.designerCanvas.getNormalizedSelection();
                    this.ctrl.editorState.selectedRow = norm.minRow;
                    this.ctrl.editorState.selectedCol = norm.minCol;
                    this.ctrl.designerCanvas.renderDesigner();
                } else {
                    this.ctrl.designerCanvas.setSingleSelection(fr, fc);
                    this.ctrl.designerCanvas.renderDesigner();
                }
            }
        });
    }

    pushUndoSnapshot() {
        this.ctrl.editorState.undoStack.push(cloneFormDef(this.ctrl.editorState.draft));
        if (this.ctrl.editorState.undoStack.length > 50) {
            this.ctrl.editorState.undoStack.shift();
        }
        this.ctrl.editorState.redoStack = [];
        this.updateUndoRedoButtons();
    }

    undoDraft() {
        if (this.ctrl.editorState.undoStack.length === 0) return;
        this.ctrl.editorState.redoStack.push(cloneFormDef(this.ctrl.editorState.draft));
        this.ctrl.editorState.draft = this.ctrl.editorState.undoStack.pop();
        this.applyDraftMetadataToInputs(this.ctrl.editorState.draft);
        this.ctrl.designerCanvas.renderDesigner();
    }

    redoDraft() {
        if (this.ctrl.editorState.redoStack.length === 0) return;
        this.ctrl.editorState.undoStack.push(cloneFormDef(this.ctrl.editorState.draft));
        this.ctrl.editorState.draft = this.ctrl.editorState.redoStack.pop();
        this.applyDraftMetadataToInputs(this.ctrl.editorState.draft);
        this.ctrl.designerCanvas.renderDesigner();
    }

    updateUndoRedoButtons() {
        const e = this.ctrl.getEls();
        if (e.formEditorUndoBtn) e.formEditorUndoBtn.disabled = this.ctrl.editorState.undoStack.length === 0;
        if (e.formEditorRedoBtn) e.formEditorRedoBtn.disabled = this.ctrl.editorState.redoStack.length === 0;
    }

    getSelectedCodeBehindValues(host, attrName) {
        if (!host) return [];
        return Array.from(host.querySelectorAll(`input[type="checkbox"][${attrName}]:checked`))
            .map(el => el.getAttribute(attrName))
            .filter(Boolean);
    }

    getSelectedCodeBehindEvents() {
        return this.getSelectedCodeBehindValues(this.ctrl.getEls().formEditorCbEvents, "data-cb-event");
    }

    getSelectedCodeBehindFields() {
        return this.getSelectedCodeBehindValues(this.ctrl.getEls().formEditorCbFields, "data-cb-field");
    }

    setAllCodeBehindCheckboxes(host, checked) {
        if (!host) return;
        for (const box of host.querySelectorAll('input[type="checkbox"]')) {
            box.checked = Boolean(checked);
        }
        this.syncDraftMetadataFromInputs();
    }

    collectWatchableFormFields() {
        const fields = [];
        for (const col of (this.ctrl.editorState.boundColumns || [])) {
            if (col?.name) fields.push(col.name);
        }
        for (const cell of (this.ctrl.editorState.draft?.cells || [])) {
            if (cell?.contentKind === "WIDGET" && cell.widget?.fieldName) {
                fields.push(cell.widget.fieldName);
            }
        }
        return fields;
    }

    renderCodeBehindCheckboxList(host, items, selectedItems, attrName, emptyText = "") {
        if (!host) return;
        const selected = Array.isArray(selectedItems) ? selectedItems : [];
        const selectedSet = new Set(selected);
        const ordered = [];
        const seen = new Set();
        for (const raw of [...items, ...selected]) {
            const val = String(raw || "").trim();
            if (!val || seen.has(val)) continue;
            seen.add(val);
            ordered.push(val);
        }
        if (ordered.length === 0) {
            host.innerHTML = `<div class="form-cb-checklist-empty">${escapeHtmlLocal(emptyText)}</div>`;
            return;
        }
        host.innerHTML = ordered.map(val => {
            const checked = selectedSet.has(val) ? " checked" : "";
            return `<label class="form-check" title="${escapeHtmlLocal(val)}"><input type="checkbox" ${attrName}="${escapeHtmlLocal(val)}"${checked}><span>${escapeHtmlLocal(val)}</span></label>`;
        }).join("");
    }

    renderCodeBehindEventCheckboxes(selectedEvents = null) {
        const host = this.ctrl.getEls().formEditorCbEvents;
        if (!host) return;
        const selected = Array.isArray(selectedEvents)
            ? selectedEvents
            : (this.ctrl.editorState.draft?.codeBehind?.subscribedEvents || []);
        this.renderCodeBehindCheckboxList(host, CODE_BEHIND_EVENTS, selected, "data-cb-event");
    }

    renderCodeBehindFieldCheckboxes(selectedFields = null) {
        const host = this.ctrl.getEls().formEditorCbFields;
        if (!host) return;
        const hasExistingBoxes = host.querySelectorAll('input[type="checkbox"][data-cb-field]').length > 0;
        const selected = Array.isArray(selectedFields)
            ? selectedFields
            : (hasExistingBoxes
                ? this.getSelectedCodeBehindFields()
                : (this.ctrl.editorState.draft?.codeBehind?.fieldChangeFields || []));
        this.renderCodeBehindCheckboxList(
            host,
            this.collectWatchableFormFields(),
            selected,
            "data-cb-field",
            "No table columns or field widgets yet."
        );
    }

    applyDraftMetadataToInputs(d) {
        const e = this.ctrl.getEls();
        if (!e.formEditorId.readOnly) e.formEditorId.value = d.id || "";
        e.formEditorTitleInput.value = d.title || "";
        if (e.formEditorGroup) e.formEditorGroup.value = d.group || "";
        if (e.formsGroupDatalist && typeof this.ctrl.deps.populateGroupDatalist === "function") {
            this.ctrl.deps.populateGroupDatalist(e.formsGroupDatalist, this.ctrl.deps.getSiteInfo?.()?.forms || []);
        }
        e.formEditorDesc.value = d.description || "";
        e.formEditorReadonly.checked = Boolean(d.readOnly);
        if (e.formEditorAllowFilter) e.formEditorAllowFilter.checked = d.allowFilter !== false;
        if (e.formEditorAllowSort) e.formEditorAllowSort.checked = d.allowSort !== false;
        const props = d.properties || {};
        if (e.formEditorGapPx) e.formEditorGapPx.value = props.gapPx != null ? String(props.gapPx) : "";
        if (e.formEditorPaddingPx) e.formEditorPaddingPx.value = props.paddingPx != null ? String(props.paddingPx) : "";
        if (e.formEditorMaxWidthPx) e.formEditorMaxWidthPx.value = props.maxWidthPx != null ? String(props.maxWidthPx) : "";
        if (e.formEditorRecordLabel) e.formEditorRecordLabel.value = props.recordLabelTemplate || "";

        if (e.formEditorViewParams) {
            e.formEditorViewParams.value = formatParamsMapOutput(d.viewParameters || {});
        }
        this.renderWriteTargetsEditor();
        this.updateViewEditorSections();

        const cb = d.codeBehind || {};
        if (e.formEditorCbEnabled) e.formEditorCbEnabled.checked = Boolean(cb.enabled && cb.pluginName);
        if (e.formEditorCbRuntime) {
            const rt = cb.runtime || "";
            e.formEditorCbRuntime.value = Array.from(e.formEditorCbRuntime.options || []).some(o => o.value === rt) ? rt : "";
        }
        if (e.formEditorCbPlugin) e.formEditorCbPlugin.value = cb.pluginName || "";
        if (e.formEditorCbGitRepo) e.formEditorCbGitRepo.value = cb.gitRepo || "";
        if (e.formEditorCbGitCommit) e.formEditorCbGitCommit.value = cb.gitCommitHash || "";
        if (e.formEditorCbSourcePath) e.formEditorCbSourcePath.value = cb.sourcePath || "";
        this.renderCodeBehindEventCheckboxes(Array.isArray(cb.subscribedEvents) ? cb.subscribedEvents : []);
        this.renderCodeBehindFieldCheckboxes(Array.isArray(cb.fieldChangeFields) ? cb.fieldChangeFields : []);
        this.setCbConfigValue((cb.config && Object.keys(cb.config).length > 0)
            ? JSON.stringify(cb.config, null, 2)
            : "");
        if (e.formEditorCbInfo) e.formEditorCbInfo.textContent = "";
        this.updateHeaderSourceSummary();
    }

    updateViewEditorSections() {
        const e = this.ctrl.getEls();
        const dsId = e.formEditorDs?.value || this.ctrl.editorState.draft?.datasourceId || "";
        const tbl = e.formEditorTable?.value || this.ctrl.editorState.draft?.tableName || "";
        const isView = isViewDatasource(dsId);
        const hasTargets = Array.isArray(this.ctrl.editorState.draft?.writeTargets) && this.ctrl.editorState.draft.writeTargets.length > 0;
        if (e.formEditorViewOptions) {
            e.formEditorViewOptions.classList.toggle("hidden", !isView);
        }
        if (e.formEditorWriteTargetsDetails) {
            e.formEditorWriteTargetsDetails.classList.toggle("hidden", !isView && !hasTargets);
            if (isView && hasTargets) {
                e.formEditorWriteTargetsDetails.open = true;
            }
        }
        if (e.formEditorViewSummary) {
            if (!isView || !tbl) {
                e.formEditorViewSummary.textContent = "";
            } else {
                const viewDef = (this.ctrl.deps.getSiteInfo()?.derivedDatasources || [])
                    .find(v => String(v.id || "").toLowerCase() === String(tbl).toLowerCase());
                const vm = this.ctrl.editorState.boundViewMeta;
                const parts = [];
                if (viewDef?.kind) parts.push(viewDef.kind);
                if (viewDef?.materialized) parts.push("Materialized");
                else parts.push("Live");
                const pCount = (viewDef?.parameters || []).length;
                parts.push(pCount > 0 ? `${pCount} parameter${pCount === 1 ? "" : "s"}` : "No parameters");
                if (vm?.editable) parts.push("View-native writable");
                e.formEditorViewSummary.textContent = parts.join(" · ");
            }
        }
    }

    renderWriteTargetsEditor() {
        const host = this.ctrl.getEls().formEditorWriteTargetsList;
        if (!host) return;
        const targets = Array.isArray(this.ctrl.editorState.draft?.writeTargets) ? this.ctrl.editorState.draft.writeTargets : [];
        const dsEntries = getAllDatasourceEntries(this.ctrl.deps.getSiteInfo());
        host.innerHTML = "";
        if (targets.length === 0) {
            const empty = document.createElement("div");
            empty.className = "form-hint";
            empty.textContent = "No write targets configured. Click Auto-Detect Targets or + Add Target to make View fields writable.";
            host.appendChild(empty);
            return;
        }
        targets.forEach((wt, idx) => {
            const card = document.createElement("div");
            card.className = "form-write-target-card";
            card.dataset.targetIdx = String(idx);
            const curDs = wt.datasourceId || "";
            const mapStr = formatFieldMappingLines(wt.fieldMappings || {});
            card.innerHTML = `
                <div class="form-row-between" style="margin-bottom:6px;">
                    <strong style="font-size:12px;">Target #${idx + 1} (${escapeHtmlLocal(wt.id || (wt.datasourceId ? wt.datasourceId + "." + wt.tableName : "new"))})</strong>
                    <button type="button" class="btn-danger-mini form-wt-remove-btn">Remove</button>
                </div>
                <div class="form-grid-3-eq">
                    <label class="form-field"><span>Target Datasource</span>
                        <select class="form-wt-ds">
                            <option value="">— Select —</option>
                            ${dsEntries.map(de => `<option value="${escapeHtmlLocal(de.id)}"${curDs.toLowerCase() === de.id.toLowerCase() ? " selected" : ""}>${escapeHtmlLocal(de.label)}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field"><span>Target Table</span>
                        <input type="text" class="form-wt-table" value="${escapeHtmlLocal(wt.tableName || "")}" placeholder="TableName">
                    </label>
                    <label class="form-field"><span>Target ID</span>
                        <input type="text" class="form-wt-id" value="${escapeHtmlLocal(wt.id || "")}" placeholder="auto">
                    </label>
                </div>
                <div class="form-grid" style="margin-top:6px;">
                    <label class="form-field"><span>Form PK Field</span>
                        <input type="text" class="form-wt-pk-field" value="${escapeHtmlLocal(wt.primaryKeyField || "")}" placeholder="id">
                    </label>
                    <label class="form-field"><span>Target PK Column</span>
                        <input type="text" class="form-wt-pk-col" value="${escapeHtmlLocal(wt.primaryKeyColumn || "")}" placeholder="id">
                    </label>
                </div>
                <label class="form-field" style="margin-top:6px;"><span>Field Mappings (<code>formField=targetCol</code> per line)</span>
                    <textarea class="form-wt-mappings form-code-textarea" rows="2" spellcheck="false" placeholder="id=id&#10;name=name">${escapeHtmlLocal(mapStr)}</textarea>
                </label>
                <div class="form-grid-4" style="margin-top:6px;">
                    <label class="form-check"><input type="checkbox" class="form-wt-enabled"${wt.enabled !== false ? " checked" : ""}><span>Enabled</span></label>
                    <label class="form-check"><input type="checkbox" class="form-wt-insert"${wt.allowInsert !== false ? " checked" : ""}><span>Insert</span></label>
                    <label class="form-check"><input type="checkbox" class="form-wt-update"${wt.allowUpdate !== false ? " checked" : ""}><span>Update</span></label>
                    <label class="form-check"><input type="checkbox" class="form-wt-delete"${wt.allowDelete ? " checked" : ""}><span>Delete</span></label>
                </div>
            `;
            card.querySelector(".form-wt-remove-btn")?.addEventListener("click", () => {
                this.syncWriteTargetsFromDom();
                this.ctrl.editorState.draft.writeTargets.splice(idx, 1);
                this.renderWriteTargetsEditor();
                this.updateViewEditorSections();
            });
            card.querySelectorAll("input, select, textarea").forEach(ctrl => {
                ctrl.addEventListener("change", () => this.syncWriteTargetsFromDom());
            });
            host.appendChild(card);
        });
    }

    syncWriteTargetsFromDom() {
        const host = this.ctrl.getEls().formEditorWriteTargetsList;
        if (!host) return;
        const cards = host.querySelectorAll(".form-write-target-card");
        if (cards.length === 0 && (!this.ctrl.editorState.draft.writeTargets || this.ctrl.editorState.draft.writeTargets.length === 0)) {
            return;
        }
        if (cards.length === 0) return;
        const out = [];
        cards.forEach(card => {
            const ds = (card.querySelector(".form-wt-ds")?.value || "").trim();
            const tbl = (card.querySelector(".form-wt-table")?.value || "").trim();
            if (!ds || !tbl) return;
            const customId = (card.querySelector(".form-wt-id")?.value || "").trim();
            out.push({
                id: customId || `${ds}.${tbl}`,
                datasourceId: ds,
                tableName: tbl,
                primaryKeyField: (card.querySelector(".form-wt-pk-field")?.value || "").trim() || null,
                primaryKeyColumn: (card.querySelector(".form-wt-pk-col")?.value || "").trim() || null,
                fieldMappings: parseFieldMappingLines(card.querySelector(".form-wt-mappings")?.value || ""),
                enabled: Boolean(card.querySelector(".form-wt-enabled")?.checked),
                allowInsert: Boolean(card.querySelector(".form-wt-insert")?.checked),
                allowUpdate: Boolean(card.querySelector(".form-wt-update")?.checked),
                allowDelete: Boolean(card.querySelector(".form-wt-delete")?.checked)
            });
        });
        this.ctrl.editorState.draft.writeTargets = out;
    }

    async autoDetectViewWriteTargets({ quiet = false } = {}) {
        const dsId = this.ctrl.getEls().formEditorDs?.value || this.ctrl.editorState.draft?.datasourceId;
        const viewId = this.ctrl.getEls().formEditorTable?.value || this.ctrl.editorState.draft?.tableName;
        if (!isViewDatasource(dsId) || !viewId) {
            if (!quiet) this.setEditorError("Select a View datasource (views) and View first.");
            return [];
        }
        const res = await this.ctrl.deps.apiJson(`/api/v1/forms/view-write-targets?viewId=${encodeURIComponent(viewId)}`, {
            actionLabel: `Detect write targets for View ${viewId}`,
            skipDisconnectModal: quiet,
            isMutation: false
        });
        if (!res.ok) {
            if (!quiet) this.setEditorError(this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return [];
        }
        this.ctrl.editorState.boundViewMeta = res.data;
        const detected = Array.isArray(res.data?.targets) ? res.data.targets : [];
        this.ctrl.editorState.draft.writeTargets = detected;
        this.renderWriteTargetsEditor();
        this.updateViewEditorSections();
        return detected;
    }

    async loadAvailableCodeBehindPlugins() {
        const e = this.ctrl.getEls();
        const res = await this.ctrl.deps.apiJson("/api/v1/forms/code-behind/plugins", {
            actionLabel: "Load form code-behind plugins",
            skipDisconnectModal: true,
            isMutation: false
        });
        if (!res.ok) {
            if (e.formEditorCbInfo) {
                e.formEditorCbInfo.textContent = this.ctrl.deps.formatApiErrorMessage(res.data, res.status);
            }
            return [];
        }
        const plugins = Array.isArray(res.data?.plugins) ? res.data.plugins : [];
        if (e.formEditorCbPluginList) {
            e.formEditorCbPluginList.innerHTML = plugins
                .map(p => `<option value="${escapeHtmlLocal(p.pluginName)}">${escapeHtmlLocal(p.runtime || "")}${p.description ? " — " + escapeHtmlLocal(p.description) : ""}</option>`)
                .join("");
        }
        if (e.formEditorCbInfo) {
            e.formEditorCbInfo.textContent = plugins.length === 0
                ? "No FormCodeBehindPlugin plugins discovered yet."
                : `Discovered ${plugins.length} plugin(s): ${plugins.map(p => `${p.pluginName} [${p.runtime || "jvm"}]`).join(", ")}`;
        }
        return plugins;
    }

    async inspectFormCodeBehind() {
        const e = this.ctrl.getEls();
        this.syncDraftMetadataFromInputs();
        const cb = this.ctrl.editorState.draft.codeBehind || {};
        const pluginName = (e.formEditorCbPlugin?.value || cb.pluginName || "").trim();
        const runtime = (e.formEditorCbRuntime?.value || cb.runtime || "").trim() || null;
        const gitRepo = (e.formEditorCbGitRepo?.value || cb.gitRepo || "").trim() || null;
        const gitCommitHash = (e.formEditorCbGitCommit?.value || cb.gitCommitHash || "").trim() || null;
        if (!pluginName) {
            if (e.formEditorCbInfo) e.formEditorCbInfo.textContent = "Enter or select a Plugin Name to inspect.";
            return;
        }
        const formId = this.ctrl.editorState.editingId || this.ctrl.editorState.draft.id;
        if (formId) {
            const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(formId)}/code-behind/describe`, {
                method: "POST",
                body: JSON.stringify({ pluginName, runtime, gitRepo, gitCommitHash }),
                actionLabel: `Describe ${pluginName}`,
                skipDisconnectModal: true,
                isMutation: false
            });
            if (res.ok && res.data) {
                const lines = [];
                if (res.data.description) lines.push(res.data.description);
                if (Array.isArray(res.data.supportedEvents) && res.data.supportedEvents.length > 0) {
                    lines.push(`Events: ${res.data.supportedEvents.join(", ")}`);
                }
                if (Array.isArray(res.data.handlers) && res.data.handlers.length > 0) {
                    lines.push(`Handlers: ${res.data.handlers.join(", ")}`);
                }
                if (e.formEditorCbInfo) {
                    e.formEditorCbInfo.textContent = lines.length > 0 ? lines.join("\n") : JSON.stringify(res.data, null, 2);
                }
                return;
            }
        }
        const plugins = await this.loadAvailableCodeBehindPlugins();
        const match = plugins.find(p => String(p.pluginName || "").toLowerCase() === pluginName.toLowerCase());
        if (match && e.formEditorCbInfo) {
            const lines = [];
            if (match.description) lines.push(match.description);
            if (Array.isArray(match.supportedEvents) && match.supportedEvents.length > 0) {
                lines.push(`Events: ${match.supportedEvents.join(", ")}`);
            }
            if (Array.isArray(match.handlers) && match.handlers.length > 0) {
                lines.push(`Handlers: ${match.handlers.join(", ")}`);
            }
            e.formEditorCbInfo.textContent = lines.join("\n") || `${match.pluginName} (${match.runtime})`;
        } else if (e.formEditorCbInfo) {
            e.formEditorCbInfo.textContent = `Plugin '${pluginName}' not found (save form first to inspect Git artifacts).`;
        }
    }

    async scaffoldFormCodeBehind() {
        const e = this.ctrl.getEls();
        this.syncDraftMetadataFromInputs();
        const formId = this.ctrl.editorState.editingId || this.ctrl.editorState.draft.id;
        if (!formId) {
            if (e.formEditorCbInfo) e.formEditorCbInfo.textContent = "Enter and Save the form first before scaffolding code-behind.";
            return;
        }
        const rtVal = (e.formEditorCbRuntime?.value || "").toLowerCase();
        const language = rtVal.includes("python") ? "python" : (rtVal === "js" ? "js" : "java");
        const pluginName = (e.formEditorCbPlugin?.value || "").trim() || null;
        const gitRepo = (e.formEditorCbGitRepo?.value || "").trim() || null;
        const filePath = (e.formEditorCbSourcePath?.value || "").trim() || null;
        const commitToGit = Boolean(gitRepo);
        const buildArtifact = Boolean(gitRepo && language === "java");

        const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(formId)}/code-behind/scaffold`, {
            method: "POST",
            body: JSON.stringify({ language, pluginName, gitRepo, filePath, commitToGit, buildArtifact }),
            actionLabel: `Scaffold code-behind for ${formId}`,
            skipDisconnectModal: true,
            isMutation: commitToGit
        });
        if (!res.ok) {
            if (e.formEditorCbInfo) {
                e.formEditorCbInfo.textContent = res.status === 404
                    ? `Save form '${formId}' first before scaffolding code-behind.`
                    : this.ctrl.deps.formatApiErrorMessage(res.data, res.status);
            }
            return;
        }
        const d = res.data || {};
        if (e.formEditorCbEnabled) e.formEditorCbEnabled.checked = true;
        if (d.pluginName && e.formEditorCbPlugin) e.formEditorCbPlugin.value = d.pluginName;
        if (d.filePath && e.formEditorCbSourcePath) e.formEditorCbSourcePath.value = d.filePath;
        if (d.gitCommitHash && e.formEditorCbGitCommit) e.formEditorCbGitCommit.value = d.gitCommitHash;
        if (d.runtime && e.formEditorCbRuntime && Array.from(e.formEditorCbRuntime.options || []).some(o => o.value === d.runtime)) {
            e.formEditorCbRuntime.value = d.runtime;
        }
        this.syncDraftMetadataFromInputs();
        if (e.formEditorCbInfo) {
            e.formEditorCbInfo.textContent = d.gitCommitHash
                ? `Scaffolded & committed '${d.pluginName}' to ${d.gitRepo}/${d.filePath} (${d.gitCommitHash.slice(0, 8)}).\n`
                : (d.workspaceLive
                    ? `Scaffolded live ${d.language} plugin '${d.pluginName}' at code/${d.filePath} (${d.buildStatus || "OK"}). Click Edit Code to open in Code Workbench.`
                    : `Generated ${d.language} template for '${d.pluginName}' (${d.filePath}):\n${d.code || ""}`);
        }
    }

    async editFormCodeBehindInGit() {
        const e = this.ctrl.getEls();
        this.syncDraftMetadataFromInputs();
        const repo = (e.formEditorCbGitRepo?.value || "").trim();
        const path = (e.formEditorCbSourcePath?.value || "").trim();
        if (typeof this.ctrl.deps.openCodeForForm === "function" && (!repo || repo.toLowerCase() === "code")) {
            await this.ctrl.deps.openCodeForForm(this.ctrl.editorState.draft);
            return;
        }
        if (!repo || !path) {
            if (e.formEditorCbInfo) {
                e.formEditorCbInfo.textContent = "Specify both Git Repo and Source File Path first (or click Scaffold Code to generate in code/).";
            }
            return;
        }
        if (typeof this.ctrl.deps.openGitFileEditorByPath === "function") {
            await this.ctrl.deps.openGitFileEditorByPath(repo, path);
        }
    }

    isSettingsOpen() {
        return Boolean(this.ctrl.editorState.settingsOpen);
    }

    isPaletteOpen() {
        return Boolean(this.ctrl.editorState.paletteOpen);
    }

    updateHeaderSourceSummary() {
        const pill = this.ctrl.getEls().formEditorSourcePill;
        if (!pill) return;
        const d = this.ctrl.editorState.draft || {};
        const dsId = (d.datasourceId || "").trim();
        const tbl = (d.tableName || "").trim();
        const idText = (d.id || "").trim();
        const parts = [];
        if (dsId && tbl) parts.push(`${dsId} / ${tbl}`);
        else if (dsId) parts.push(dsId);
        else parts.push("Unbound");
        if (d.readOnly) parts.push("Read-only");
        pill.textContent = parts.join(" · ");
        pill.title = idText ? `Form '${idText}' — ${parts.join(" · ")}` : parts.join(" · ");
    }

    syncDrawerStates() {
        const e = this.ctrl.getEls();
        const isVisual = this.ctrl.editorState.mode === "VISUAL";
        const inspOpen = Boolean(this.ctrl.editorState.inspectorOpen && isVisual);
        const settingsOpen = Boolean(this.ctrl.editorState.settingsOpen && isVisual);
        const paletteOpen = Boolean(this.ctrl.editorState.paletteOpen && isVisual);
        const modalDrawerOpen = inspOpen || settingsOpen;

        const syncDrawerEl = (el, open) => {
            if (!el) return;
            el.classList.toggle("is-open", open);
            el.setAttribute("aria-hidden", open ? "false" : "true");
            el.inert = !open;
        };
        syncDrawerEl(e.formEditorInspectorDrawer, inspOpen);
        syncDrawerEl(e.formEditorSettingsDrawer, settingsOpen);
        syncDrawerEl(e.formEditorPaletteDrawer, paletteOpen);

        if (e.formEditorInspectorBackdrop) {
            e.formEditorInspectorBackdrop.classList.toggle("is-open", modalDrawerOpen);
            e.formEditorInspectorBackdrop.setAttribute("aria-hidden", modalDrawerOpen ? "false" : "true");
        }
        if (e.formEditorInspectorEdgeTab) {
            e.formEditorInspectorEdgeTab.classList.toggle("hidden", !isVisual || inspOpen);
        }
        if (e.formEditorSettingsEdgeTab) {
            e.formEditorSettingsEdgeTab.classList.toggle("hidden", !isVisual || settingsOpen);
        }
        if (e.formEditorPaletteEdgeTab) {
            e.formEditorPaletteEdgeTab.classList.toggle("hidden", !isVisual || paletteOpen);
        }
        if (e.formEditorInspectorEdgeCell) {
            e.formEditorInspectorEdgeCell.textContent = formatCellRef(
                this.ctrl.editorState.selectedRow,
                this.ctrl.editorState.selectedCol
            );
        }
        if (e.formEditorPropertiesBtn) {
            e.formEditorPropertiesBtn.classList.toggle("active", inspOpen);
            e.formEditorPropertiesBtn.setAttribute("aria-expanded", inspOpen ? "true" : "false");
        }
        if (e.formEditorSettingsBtn) {
            e.formEditorSettingsBtn.classList.toggle("active", settingsOpen);
            e.formEditorSettingsBtn.classList.toggle("hidden", !isVisual);
            e.formEditorSettingsBtn.setAttribute("aria-expanded", settingsOpen ? "true" : "false");
        }
        if (e.formEditorPaletteBtn) {
            e.formEditorPaletteBtn.classList.toggle("active", paletteOpen);
            e.formEditorPaletteBtn.classList.toggle("hidden", !isVisual);
            e.formEditorPaletteBtn.setAttribute("aria-expanded", paletteOpen ? "true" : "false");
        }
    }

    restoreFocusToSelectedCell() {
        const r = this.ctrl.editorState.selectedRow;
        const c = this.ctrl.editorState.selectedCol;
        const canvas = this.ctrl.getEls().formEditorGridCanvas;
        const cellEl = canvas?.querySelector(`.form-design-cell[data-row="${r}"][data-col="${c}"]`);
        cellEl?.focus({ preventScroll: true });
    }

    openSettingsDrawer({ focus = true } = {}) {
        if (this.ctrl.editorState.mode !== "VISUAL") return;
        if (this.ctrl.inspector?.isInspectorOpen()) {
            this.ctrl.inspector.applyInspectorToDraft(
                this.ctrl.editorState.selectedRow,
                this.ctrl.editorState.selectedCol,
                { silent: true, rerenderInspector: false }
            );
            this.ctrl.inspector.destroyInlineEditors();
        }
        this.ctrl.editorState.inspectorOpen = false;
        this.ctrl.editorState.paletteOpen = false;
        this.ctrl.editorState.settingsOpen = true;
        this.syncDrawerStates();
        const e = this.ctrl.getEls();
        if (e.formEditorSettingsDrawer && focus) {
            e.formEditorSettingsDrawer.focus({ preventScroll: true });
        }
        if (this.cbConfigEditor?.view?.requestMeasure) {
            window.requestAnimationFrame(() => this.cbConfigEditor?.view?.requestMeasure?.());
        }
    }

    closeSettingsDrawer({ restoreFocus = false } = {}) {
        this.syncDraftMetadataFromInputs();
        this.updateHeaderSourceSummary();
        this.ctrl.editorState.settingsOpen = false;
        this.syncDrawerStates();
        if (restoreFocus) this.restoreFocusToSelectedCell();
    }

    toggleSettingsDrawer() {
        if (this.isSettingsOpen()) {
            this.closeSettingsDrawer({ restoreFocus: true });
        } else {
            this.openSettingsDrawer();
        }
    }

    openPaletteDrawer({ focus = false } = {}) {
        if (this.ctrl.editorState.mode !== "VISUAL") return;
        if (this.ctrl.inspector?.isInspectorOpen()) {
            this.ctrl.inspector.applyInspectorToDraft(
                this.ctrl.editorState.selectedRow,
                this.ctrl.editorState.selectedCol,
                { silent: true, rerenderInspector: false }
            );
            this.ctrl.inspector.destroyInlineEditors();
        }
        this.ctrl.editorState.inspectorOpen = false;
        this.ctrl.editorState.settingsOpen = false;
        this.ctrl.editorState.paletteOpen = true;
        this.ctrl.designerCanvas.renderDesignerPalette();
        this.syncDrawerStates();
        if (focus) {
            this.ctrl.getEls().formEditorPaletteDrawer?.focus({ preventScroll: true });
        }
    }

    closePaletteDrawer({ restoreFocus = false } = {}) {
        this.ctrl.editorState.paletteOpen = false;
        this.syncDrawerStates();
        if (restoreFocus) this.restoreFocusToSelectedCell();
    }

    togglePaletteDrawer() {
        if (this.isPaletteOpen()) {
            this.closePaletteDrawer({ restoreFocus: true });
        } else {
            this.openPaletteDrawer();
        }
    }

    closeAllDrawers() {
        this.ctrl.inspector?.destroyInlineEditors();
        this.ctrl.editorState.inspectorOpen = false;
        this.ctrl.editorState.settingsOpen = false;
        this.ctrl.editorState.paletteOpen = false;
        this.syncDrawerStates();
    }

    openEditor(existingForm = null) {
        const e = this.ctrl.getEls();
        if (!e.formEditorPanel) return;

        this.setEditorError(null);
        this.ctrl.editorState.mode = "VISUAL";
        this.ctrl.editorState.inspectorOpen = false;
        this.ctrl.editorState.settingsOpen = false;
        this.ctrl.editorState.paletteOpen = false;
        this.ctrl.editorState.undoStack = [];
        this.ctrl.editorState.redoStack = [];
        this.ctrl.editorState.previewValues = null;
        this.ctrl.editorState.previewSubformData = {};
        this.ctrl.editorState.previewRowSample = null;
        this.ctrl.editorState.referencedTables = [];
        this.ctrl.editorState.allRelationships = [];
        this.ctrl.editorState.subformSchemas = {};
        this.ctrl.editorState.subformRelationshipsCache = {};
        this.updateEditorModeButtons("VISUAL");

        if (existingForm) {
            this.ctrl.editorState.editingId = existingForm.id;
            this.ctrl.editorState.draft = cloneFormDef(existingForm);
            e.formEditorTitle.textContent = `Edit Form: ${existingForm.id}`;
            e.formEditorId.value = existingForm.id;
            e.formEditorId.readOnly = true;
            setElementClass(e.formEditorRenameWrap, "hidden", false);
            e.formEditorRenameInput.value = existingForm.id;
            setElementClass(e.formEditorDeleteBtn, "hidden", false);
            setElementClass(e.formEditorDuplicateBtn, "hidden", false);
            setElementClass(e.formEditorOpenDsBtn, "hidden", false);
        } else {
            this.ctrl.editorState.editingId = null;
            this.ctrl.editorState.draft = createBlankFormDraft();
            e.formEditorTitle.textContent = "Create Form";
            e.formEditorId.value = "";
            e.formEditorId.readOnly = false;
            setElementClass(e.formEditorRenameWrap, "hidden", true);
            setElementClass(e.formEditorDeleteBtn, "hidden", true);
            setElementClass(e.formEditorDuplicateBtn, "hidden", true);
            setElementClass(e.formEditorOpenDsBtn, "hidden", true);
        }

        const d = this.ctrl.editorState.draft;
        this.applyDraftMetadataToInputs(d);
        if (e.formEditorPopulateLayout) {
            e.formEditorPopulateLayout.value = "TABLE_2COL";
        }

        const activeBindable = this.ctrl.deps.getActiveBindableTarget ? this.ctrl.deps.getActiveBindableTarget() : null;
        if (e.formEditorUseActiveBtn) {
            setElementClass(e.formEditorUseActiveBtn, "hidden", !activeBindable);
        }

        this.populateDatasourceSelect(d.datasourceId, d.tableName);
        this.populateEndpointSelect();
        this.updateHeaderSourceSummary();
        this.ctrl.editorState.activeTrack = null;
        this.ctrl.designerCanvas.setSingleSelection(0, 0);
        void this.refreshBoundColumns();
        this.ctrl.designerCanvas.renderDesigner();
        this.syncDrawerStates();
        this.ctrl.deps.openWorkspacePanel(e.formEditorPanel);
    }

    async openEditorForTable(dsId, tableName) {
        this.openEditor(null);
        const e = this.ctrl.getEls();
        this.populateDatasourceSelect(dsId, tableName);
        this.ctrl.editorState.draft.datasourceId = dsId;
        this.ctrl.editorState.draft.tableName = tableName;
        if (e.formEditorPopulateLayout) {
            e.formEditorPopulateLayout.value = "COMPACT_2COL";
        }
        await this.refreshBoundColumns();
        await this.populateGridFromBoundTable();
    }

    populateEndpointSelect() {
        const sel = this.ctrl.getEls().formEditorEndpointSelect;
        if (!sel) return;
        const prev = sel.value;
        sel.innerHTML = "";
        const blank = document.createElement("option");
        blank.value = "";
        blank.textContent = "— Select endpoint or operation —";
        sel.appendChild(blank);

        const info = this.ctrl.deps.getSiteInfo() || {};
        const endpoints = Array.isArray(info.endpoints) ? info.endpoints : [];
        if (endpoints.length > 0) {
            const grp = document.createElement("optgroup");
            grp.label = "Hosted REST Endpoints";
            for (const ep of endpoints) {
                const opt = document.createElement("option");
                opt.value = JSON.stringify({ scope: "HOSTED", endpointId: ep.endpointId });
                opt.textContent = `${ep.method || "GET"} ${ep.pathTemplate || "/"} (${ep.endpointId})`;
                grp.appendChild(opt);
            }
            sel.appendChild(grp);
        }

        const restSources = Array.isArray(info.restDatasources) ? info.restDatasources : [];
        const restOpsGroup = document.createElement("optgroup");
        restOpsGroup.label = "External REST Operations";
        let restOpCount = 0;
        for (const rs of restSources) {
            for (const op of rs.operations || []) {
                if (!op?.name) continue;
                const opt = document.createElement("option");
                opt.value = JSON.stringify({ scope: "REST_OPERATION", restId: rs.id, operationName: op.name });
                opt.textContent = `rest:${rs.id} · ${op.name} (${op.method || "POST"} ${op.pathTemplate || "/"})`;
                restOpsGroup.appendChild(opt);
                restOpCount++;
            }
        }
        if (restOpCount > 0) {
            sel.appendChild(restOpsGroup);
        }
        if (prev) sel.value = prev;
    }

    disambiguateFormId(baseId) {
        const existing = new Set(
            (this.ctrl.deps.getSiteInfo()?.forms || []).map(f => String(f.id || "").toLowerCase())
        );
        const clean = String(baseId || "endpoint-form").trim() || "endpoint-form";
        if (!existing.has(clean.toLowerCase())) return clean;
        let idx = 2;
        while (existing.has(`${clean}-${idx}`.toLowerCase())) idx++;
        return `${clean}-${idx}`;
    }

    openEditorWithGeneratedForm(formDef) {
        const e = this.ctrl.getEls();
        this.openEditor(null);
        const nextForm = cloneFormDef(formDef);
        nextForm.id = this.disambiguateFormId(nextForm.id);
        this.ctrl.editorState.draft = nextForm;
        this.applyDraftMetadataToInputs(nextForm);
        this.populateDatasourceSelect(nextForm.datasourceId || null, nextForm.tableName || null);
        this.populateEndpointSelect();
        const binding = nextForm.properties?.endpointBinding;
        if (binding && e.formEditorEndpointSelect) {
            e.formEditorEndpointSelect.value = binding.scope === "REST_OPERATION"
                ? JSON.stringify({ scope: "REST_OPERATION", restId: binding.restId, operationName: binding.operationName })
                : JSON.stringify({ scope: "HOSTED", endpointId: binding.endpointId });
        }
        this.ctrl.editorState.activeTrack = null;
        this.ctrl.designerCanvas.setSingleSelection(0, 0);
        this.ctrl.designerCanvas.renderDesigner();
    }

    async populateGridFromSelectedEndpoint() {
        const e = this.ctrl.getEls();
        const raw = e.formEditorEndpointSelect?.value || "";
        if (!raw) {
            this.setEditorError("Select a hosted REST endpoint or external REST operation first.");
            return;
        }
        let selObj;
        try {
            selObj = JSON.parse(raw);
        } catch {
            this.setEditorError("Invalid endpoint selection.");
            return;
        }
        const rawLayout = e.formEditorPopulateLayout?.value || "TABLE_2COL";
        const layout = rawLayout === "MASTER_DETAIL" ? "TABLE_2COL" : rawLayout;
        const payload = selObj.scope === "REST_OPERATION"
            ? { restId: selObj.restId, operationName: selObj.operationName, layout, save: false }
            : { endpointId: selObj.endpointId, layout, save: false };

        this.setEditorError(null);
        const res = await this.ctrl.deps.apiJson("/api/v1/forms/generate", {
            method: "POST",
            body: JSON.stringify(payload),
            actionLabel: "Generate form from endpoint",
            isMutation: false
        });
        if (!res.ok || !res.data?.form) {
            this.setEditorError(this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        this.pushUndoSnapshot();
        const gen = cloneFormDef(res.data.form);
        const existingId = e.formEditorId?.value?.trim();
        if (this.ctrl.editorState.editingId) {
            gen.id = this.ctrl.editorState.editingId;
        } else {
            gen.id = existingId || this.disambiguateFormId(gen.id);
        }
        this.ctrl.editorState.draft = gen;
        this.applyDraftMetadataToInputs(gen);
        this.populateDatasourceSelect(gen.datasourceId || null, gen.tableName || null);
        this.ctrl.editorState.activeTrack = null;
        this.ctrl.designerCanvas.setSingleSelection(0, 0);
        this.ctrl.designerCanvas.renderDesigner();
    }

    async openEditorForEndpoint(target, initialValues = null) {
        if (!target) return;
        const e = this.ctrl.getEls();
        const rawLayout = e.formEditorPopulateLayout?.value || "TABLE_2COL";
        const layout = rawLayout === "MASTER_DETAIL" ? "TABLE_2COL" : rawLayout;
        const isRestProxy = target.mode === "rest-proxy" || target.scope === "REST_OPERATION";
        const reqBody = isRestProxy
            ? {
                restId: target.restId,
                operationName: target.operation?.name || target.operationName,
                layout,
                save: false,
                initialValues: initialValues && typeof initialValues === "object" ? initialValues : undefined
            }
            : {
                endpointId: target.row?.endpointId || target.endpointId,
                layout,
                save: false,
                initialValues: initialValues && typeof initialValues === "object" ? initialValues : undefined
            };
        const res = await this.ctrl.deps.apiJson("/api/v1/forms/generate", {
            method: "POST",
            body: JSON.stringify(reqBody),
            actionLabel: "Generate form from endpoint",
            isMutation: false
        });
        if (!res.ok || !res.data?.form) {
            this.ctrl.deps.showBanner?.("error", this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const tryEndpoint = document.getElementById("try-endpoint");
        this.ctrl.deps.closeWorkspacePanel(tryEndpoint);
        this.openEditorWithGeneratedForm(res.data.form);
    }

    closeEditor() {
        this.closeAllDrawers();
        const e = this.ctrl.getEls();
        if (e.formEditorPanel) {
            this.ctrl.deps.closeWorkspacePanel(e.formEditorPanel);
        }
    }

    updateEditorModeButtons(mode) {
        const e = this.ctrl.getEls();
        setElementClass(e.formEditorModeVisualBtn, "active", mode === "VISUAL");
        setElementClass(e.formEditorModePreviewBtn, "active", mode === "PREVIEW");
        setElementClass(e.formEditorModeJsonBtn, "active", mode === "JSON");
        setElementClass(e.formEditorVisualPane, "hidden", mode !== "VISUAL");
        setElementClass(e.formEditorPreviewPane, "hidden", mode !== "PREVIEW");
        setElementClass(e.formEditorJsonPane, "hidden", mode !== "JSON");
    }

    async switchEditorMode(nextMode) {
        this.setEditorError(null);
        if (nextMode === this.ctrl.editorState.mode) return;

        // Leaving JSON -> parse JSON into draft first
        if (this.ctrl.editorState.mode === "JSON") {
            try {
                const parsed = JSON.parse(this.getFormJsonValue() || "{}");
                if (!Array.isArray(parsed.columns) || parsed.columns.length === 0) {
                    parsed.columns = [defaultColumnTrack()];
                }
                if (!Array.isArray(parsed.rows) || parsed.rows.length === 0) {
                    parsed.rows = [defaultRowTrack()];
                }
                if (!Array.isArray(parsed.cells)) {
                    parsed.cells = [];
                }
                this.ctrl.editorState.draft = parsed;
                this.applyDraftMetadataToInputs(parsed);
                this.populateDatasourceSelect(parsed.datasourceId, parsed.tableName);
                this.updateHeaderSourceSummary();
                this.ctrl.editorState.activeTrack = null;
                this.ctrl.designerCanvas.setSingleSelection(0, 0);
            } catch (err) {
                this.setEditorError(`Invalid JSON: ${err.message}`);
                return;
            }
        } else if (this.ctrl.editorState.mode === "VISUAL") {
            if (this.ctrl.inspector?.isInspectorOpen()) {
                this.ctrl.inspector.applyInspectorToDraft(
                    this.ctrl.editorState.selectedRow,
                    this.ctrl.editorState.selectedCol,
                    { silent: true, rerenderInspector: false }
                );
            }
            this.syncDraftMetadataFromInputs();
            this.closeAllDrawers();
        }

        if (nextMode === "JSON") {
            this.setFormJsonValue(JSON.stringify(this.ctrl.editorState.draft, null, 2));
            this.ctrl.editorState.mode = "JSON";
            this.updateEditorModeButtons("JSON");
            this.syncDrawerStates();
            return;
        }
        if (nextMode === "PREVIEW") {
            this.ctrl.editorState.mode = "PREVIEW";
            this.updateEditorModeButtons("PREVIEW");
            this.syncDrawerStates();
            await this.renderEditorPreview();
            return;
        }

        this.ctrl.editorState.mode = "VISUAL";
        this.updateEditorModeButtons("VISUAL");
        this.updateHeaderSourceSummary();
        this.ctrl.designerCanvas.renderDesigner();
        this.syncDrawerStates();
    }

    async renderEditorPreview() {
        const host = this.ctrl.getEls().formEditorPreviewHost;
        if (!host) return;
        const draft = this.ctrl.editorState.draft;
        host.innerHTML = "";

        if (!this.ctrl.editorState.previewValues) {
            let sample = null;
            if (draft.datasourceId && draft.tableName) {
                if (this.ctrl.editorState.previewRowSample) {
                    sample = this.ctrl.editorState.previewRowSample;
                } else {
                    const paths = resolveDatasourceApiPaths(draft.datasourceId, draft.tableName);
                    if (paths) {
                        const res = await this.ctrl.deps.apiJson(`${paths.rowsUrl}?limit=1`, { skipDisconnectModal: true, isMutation: false });
                        if (res.ok && Array.isArray(res.data?.rows) && res.data.rows.length > 0) {
                            sample = res.data.rows[0];
                            this.ctrl.editorState.previewRowSample = sample;
                        }
                    }
                }
            }
            this.ctrl.editorState.previewValues = {
                ...this.ctrl.runtime.collectDefaultValues(draft, { forNewRecord: !sample }),
                ...(sample || {})
            };
            this.ctrl.editorState.previewSubformData = {};
        }

        const card = document.createElement("div");
        card.className = "form-runtime-card";
        const props = draft.properties || {};
        if (props.paddingPx != null && props.paddingPx !== "") card.style.padding = `${Number(props.paddingPx)}px`;
        if (props.maxWidthPx != null && props.maxWidthPx !== "") card.style.maxWidth = `${Number(props.maxWidthPx)}px`;

        const previewStatus = document.createElement("div");
        previewStatus.className = "inline-status hidden";
        previewStatus.style.marginTop = "10px";

        const ctx = {
            form: draft,
            values: this.ctrl.editorState.previewValues,
            schema: this.ctrl.editorState.boundSchema,
            readOnly: Boolean(draft.readOnly),
            allowTrackResize: false,
            isNewRecord: !this.ctrl.editorState.previewRowSample,
            isPreview: true,
            fieldErrors: {},
            subformData: this.ctrl.editorState.previewSubformData,
            lookupCache: {},
            visitedForms: new Set([String(draft.id || "preview").toLowerCase()]),
            widgetBindings: [],
            subformBindings: [],
            onFieldChange: (field, val) => {
                this.ctrl.editorState.previewValues[field] = val;
                this.ctrl.widgets.updateDynamicFormState(ctx);
                this.ctrl.subforms.scheduleSubformRefreshForField(ctx, field);
            },
            onAction: (actionPayload) => {
                void (async () => {
                    const act = typeof actionPayload === "object" ? String(actionPayload.action || "SUBMIT").toUpperCase() : String(actionPayload || "SUBMIT").toUpperCase();
                    if (act === "RESET") {
                        this.ctrl.editorState.previewValues = null;
                        await this.renderEditorPreview();
                        return;
                    }
                    if (act === "RUN_UPDATE") {
                        const widget = typeof actionPayload === "object" ? actionPayload.widget : null;
                        const wProps = widget?.properties || {};
                        const updId = normalizeUpdateId(wProps.updateId || "");
                        const pRes = resolveRunUpdateParams(wProps.paramMappings, {
                            values: this.ctrl.editorState.previewValues || {},
                            subforms: this.ctrl.editorState.previewSubformData || {},
                            isNewRecord: ctx.isNewRecord
                        });
                        if (!updId) {
                            previewStatus.className = "inline-status error";
                            previewStatus.textContent = "Preview RUN_UPDATE requires properties.updateId.";
                        } else if (!pRes.ok) {
                            previewStatus.className = "inline-status error";
                            previewStatus.textContent = pRes.error || "Invalid RUN_UPDATE parameter expression.";
                        } else {
                            previewStatus.className = "inline-status ok";
                            const modeLabel = wProps.dryRun ? "dry-run preview" : "execute";
                            previewStatus.textContent = `Preview RUN_UPDATE '${updId}' (${modeLabel}) with params ${JSON.stringify(pRes.params || {})}`;
                        }
                        previewStatus.classList.remove("hidden");
                        return;
                    }
                    const vRes = await this.ctrl.actions.validateRuntimeValues(draft, this.ctrl.editorState.previewValues, {
                        isNewRecord: ctx.isNewRecord,
                        subforms: this.ctrl.editorState.previewSubformData
                    });
                    if (!vRes.valid) {
                        previewStatus.className = "inline-status error";
                        previewStatus.textContent = `Validation: ${Object.values(vRes.errors)[0]}`;
                        previewStatus.classList.remove("hidden");
                    } else {
                        previewStatus.className = "inline-status ok";
                        previewStatus.textContent = `Preview action '${act}' passed validation (${JSON.stringify(this.ctrl.editorState.previewValues)})`;
                        previewStatus.classList.remove("hidden");
                    }
                })();
            }
        };

        card.appendChild(this.ctrl.widgets.buildFormGridElement(draft, ctx));
        host.appendChild(card);
        host.appendChild(previewStatus);
    }

    populateDatasourceSelect(selectedDs, selectedTable) {
        const dsSel = this.ctrl.getEls().formEditorDs;
        if (!dsSel) return;
        const entries = getAllDatasourceEntries(this.ctrl.deps.getSiteInfo());
        dsSel.innerHTML = `<option value="">— None (Unbound) —</option>`;
        for (const entry of entries) {
            const opt = document.createElement("option");
            opt.value = entry.id;
            opt.textContent = entry.label;
            if (selectedDs && selectedDs.toLowerCase() === entry.id.toLowerCase()) {
                opt.selected = true;
            }
            dsSel.appendChild(opt);
        }
        this.populateTableSelect(dsSel.value, selectedTable);
    }

    populateTableSelect(dsId, selectedTable) {
        const tblSel = this.ctrl.getEls().formEditorTable;
        if (!tblSel) return;
        tblSel.innerHTML = `<option value="">— Select Table —</option>`;
        if (!dsId) return;
        const entry = getAllDatasourceEntries(this.ctrl.deps.getSiteInfo())
            .find(x => x.id.toLowerCase() === dsId.toLowerCase());
        for (const tbl of entry?.tables || []) {
            const opt = document.createElement("option");
            opt.value = tbl;
            opt.textContent = tbl;
            if (selectedTable && selectedTable.toLowerCase() === tbl.toLowerCase()) {
                opt.selected = true;
            }
            tblSel.appendChild(opt);
        }
    }

    async refreshBoundColumns() {
        const dsId = this.ctrl.getEls().formEditorDs?.value;
        const tbl = this.ctrl.getEls().formEditorTable?.value;
        this.updateViewEditorSections();
        if (!dsId || !tbl) {
            this.ctrl.editorState.boundSchema = null;
            this.ctrl.editorState.boundColumns = [];
            this.ctrl.editorState.boundViewMeta = null;
            this.ctrl.editorState.relatedTables = [];
            this.ctrl.editorState.referencedTables = [];
            this.ctrl.editorState.allRelationships = [];
            this.ctrl.editorState.subformRelationshipsCache = {};
            this.updateViewEditorSections();
            if (this.ctrl.editorState.mode === "VISUAL") {
                this.ctrl.designerCanvas.renderDesignerPalette();
                this.ctrl.inspector.renderCellInspector();
                this.renderCodeBehindFieldCheckboxes();
            }
            return;
        }
        const paths = resolveDatasourceApiPaths(dsId, tbl);
        if (!paths) return;
        const [schemaRes, relRes, viewMetaRes] = await Promise.all([
            this.ctrl.deps.apiJson(paths.schemaUrl, { actionLabel: `Inspect ${dsId}/${tbl}`, isMutation: false }),
            this.ctrl.deps.apiJson(`/api/v1/forms/related-tables?datasourceId=${encodeURIComponent(dsId)}&tableName=${encodeURIComponent(tbl)}`, { skipDisconnectModal: true, isMutation: false }),
            isViewDatasource(dsId)
                ? this.ctrl.deps.apiJson(`/api/v1/forms/view-write-targets?viewId=${encodeURIComponent(tbl)}`, { skipDisconnectModal: true, isMutation: false })
                : Promise.resolve({ ok: false, data: null })
        ]);
        this.ctrl.editorState.boundSchema = schemaRes.ok ? schemaRes.data : null;
        this.ctrl.editorState.boundColumns = schemaRes.ok && Array.isArray(schemaRes.data?.columns) ? schemaRes.data.columns : [];
        this.ctrl.editorState.relatedTables = relRes.ok && Array.isArray(relRes.data?.relatedTables) ? relRes.data.relatedTables : [];
        this.ctrl.editorState.referencedTables = relRes.ok && Array.isArray(relRes.data?.referencedTables) ? relRes.data.referencedTables : [];
        this.ctrl.editorState.allRelationships = relRes.ok && Array.isArray(relRes.data?.relationships)
            ? relRes.data.relationships
            : [...this.ctrl.editorState.relatedTables, ...this.ctrl.editorState.referencedTables];
        this.ctrl.editorState.subformRelationshipsCache = {};
        this.ctrl.editorState.boundViewMeta = viewMetaRes.ok ? viewMetaRes.data : null;
        this.updateViewEditorSections();
        this.updateHeaderSourceSummary();
        if (this.ctrl.editorState.mode === "VISUAL") {
            this.ctrl.designerCanvas.renderDesignerPalette();
            this.ctrl.inspector.renderCellInspector();
            this.renderCodeBehindFieldCheckboxes();
        }
    }

    buildSmartWidgetForColumn(col, { hideLabel = false, humanizeLabel = false } = {}) {
        const schema = this.ctrl.editorState.boundSchema;
        const wt = widgetTypeForColumn(col, schema);
        const props = {};
        if (hideLabel) props.hideLabel = true;
        if (wt === "LOOKUP") props.autoLookup = true;
        if (wt === "UUID_INPUT" && col.autoGenerated) props.autoGenerate = true;

        const maxLen = col.maxLength != null && col.maxLength > 0 ? Number(col.maxLength) : null;
        const customType = col.customType || null;
        const validation = (maxLen != null || customType != null)
            ? { maxLength: maxLen, customType }
            : null;

        return {
            type: wt,
            label: humanizeLabel ? humanizeFieldName(col.name) : col.name,
            fieldName: col.name,
            defaultValue: col.defaultValue ?? null,
            required: !col.nullable && !col.primaryKey,
            readOnly: Boolean(!col.editable),
            disabled: false,
            visible: true,
            options: [],
            validation,
            properties: props
        };
    }

    async populateGridFromBoundTable() {
        this.syncDraftMetadataFromInputs();
        const dsId = this.ctrl.editorState.draft.datasourceId;
        const tbl = this.ctrl.editorState.draft.tableName;
        if (!dsId || !tbl) {
            this.setEditorError("Select a Datasource and Table first.");
            return;
        }
        if (this.ctrl.editorState.boundColumns.length === 0) {
            await this.refreshBoundColumns();
        }
        const cols = this.ctrl.editorState.boundColumns;
        if (cols.length === 0) {
            this.setEditorError("Selected table has no columns.");
            return;
        }
        this.setEditorError(null);
        this.pushUndoSnapshot();

        const draft = this.ctrl.editorState.draft;
        if (isViewDatasource(dsId) && (!draft.writeTargets || draft.writeTargets.length === 0)) {
            await this.autoDetectViewWriteTargets({ quiet: true });
        }
        if (!draft.id) {
            draft.id = `${sanitizeIdFragment(tbl)}-form`;
            this.ctrl.getEls().formEditorId.value = draft.id;
        }
        if (!draft.title) {
            draft.title = `${humanizeFieldName(tbl)} Form`;
            this.ctrl.getEls().formEditorTitleInput.value = draft.title;
        }

        const layout = (this.ctrl.getEls().formEditorPopulateLayout?.value || "TABLE_2COL").toUpperCase();

        if (layout === "TABLE_2COL") {
            draft.columns = [
                { label: "Field", width: 160, unit: "PX", minWidth: 100, maxWidth: 320, resizable: true },
                { label: "Value", width: 1, unit: "FR", minWidth: 160, maxWidth: null, resizable: true }
            ];
            draft.rows = [];
            draft.cells = [];
            cols.forEach((col, i) => {
                draft.rows.push(defaultRowTrack());
                draft.cells.push({
                    row: i, column: 0, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                    widget: { type: "LABEL", label: col.name, properties: { text: col.name } }
                });
                draft.cells.push({
                    row: i, column: 1, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                    widget: this.buildSmartWidgetForColumn(col, { hideLabel: true, humanizeLabel: false })
                });
            });
            draft.rows.push(defaultRowTrack());
            draft.cells.push({
                row: cols.length, column: 1, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: { type: "BUTTON", label: "Save", properties: { action: "SUBMIT" } }
            });
        } else if (layout === "STACKED_1COL") {
            draft.columns = [defaultColumnTrack()];
            draft.rows = [defaultRowTrack()];
            draft.cells = [{
                row: 0, column: 0, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: { type: "LABEL", label: draft.title, properties: { text: draft.title, style: "h2" } }
            }];
            cols.forEach((col, i) => {
                draft.rows.push(defaultRowTrack());
                draft.cells.push({
                    row: i + 1, column: 0, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                    widget: this.buildSmartWidgetForColumn(col, { hideLabel: false, humanizeLabel: true })
                });
            });
            draft.rows.push(defaultRowTrack());
            draft.cells.push({
                row: cols.length + 1, column: 0, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: { type: "BUTTON", label: "Save", properties: { action: "SUBMIT" } }
            });
        } else {
            // COMPACT_2COL or MASTER_DETAIL
            draft.columns = [defaultColumnTrack(), defaultColumnTrack()];
            draft.rows = [defaultRowTrack()];
            draft.cells = [{
                row: 0, column: 0, rowSpan: 1, colSpan: 2, contentKind: "WIDGET",
                widget: { type: "LABEL", label: draft.title, properties: { text: draft.title, style: "h2" } }
            }];
            let r = 1;
            let c = 0;
            for (const col of cols) {
                const widget = this.buildSmartWidgetForColumn(col, { hideLabel: false, humanizeLabel: true });
                const wide = widget.type === "TEXT_AREA" || widget.type === "JSON_EDITOR";
                if (wide) {
                    if (c !== 0) { r += 1; c = 0; }
                    draft.rows.push(defaultRowTrack());
                    draft.cells.push({ row: r, column: 0, rowSpan: 1, colSpan: 2, contentKind: "WIDGET", widget });
                    r += 1;
                } else {
                    if (c === 0) draft.rows.push(defaultRowTrack());
                    draft.cells.push({ row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "WIDGET", widget });
                    if (c === 0) c = 1;
                    else { c = 0; r += 1; }
                }
            }
            if (c !== 0) r += 1;

            if (layout === "MASTER_DETAIL" && this.ctrl.editorState.relatedTables.length > 0) {
                for (const rel of this.ctrl.editorState.relatedTables) {
                    const childForm = await this.ensureRelatedSubform(rel);
                    if (childForm) {
                        draft.rows.push(defaultRowTrack());
                        draft.cells.push({
                            row: r, column: 0, rowSpan: 1, colSpan: 2, contentKind: "SUBFORM",
                            subform: {
                                formId: childForm.id,
                                title: humanizeFieldName(rel.tableName),
                                datasourceId: rel.datasourceId,
                                tableName: rel.tableName,
                                linkMode: "FOREIGN_KEY",
                                foreignKeyName: rel.foreignKeyName || null,
                                fieldMappings: rel.fieldMappings || {},
                                predicate: null,
                                readOnly: false,
                                scrollable: true,
                                displayMode: rel.recommendedDisplayMode || "TABULAR"
                            }
                        });
                        r += 1;
                    }
                }
            }

            draft.rows.push(defaultRowTrack());
            draft.cells.push({
                row: r, column: 1, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: {
                    type: "BUTTON",
                    label: "Save",
                    alignment: { horizontal: "RIGHT", vertical: "MIDDLE" },
                    properties: { action: "SUBMIT" }
                }
            });
        }

        this.ctrl.designerCanvas.setSingleSelection(0, 0);
        this.ctrl.editorState.activeTrack = null;
        this.updateHeaderSourceSummary();
        this.ctrl.designerCanvas.renderDesigner();
    }

    async ensureRelatedSubform(rel) {
        const existingForms = this.ctrl.deps.getSiteInfo()?.forms || [];
        const existing = existingForms.find(f =>
            String(f.datasourceId || "").toLowerCase() === String(rel.datasourceId || "").toLowerCase()
            && String(f.tableName || "").toLowerCase() === String(rel.tableName || "").toLowerCase()
        );
        if (existing) return existing;

        const childId = `${sanitizeIdFragment(rel.tableName)}-subform`;
        const res = await this.ctrl.deps.apiJson("/api/v1/forms/generate", {
            method: "POST",
            body: JSON.stringify({
                id: childId,
                title: humanizeFieldName(rel.tableName),
                datasourceId: rel.datasourceId,
                tableName: rel.tableName,
                layout: "COMPACT_2COL",
                save: true,
                overwrite: true
            }),
            actionLabel: `Generate subform for ${rel.tableName}`,
            isMutation: true
        });
        if (!res.ok || !res.data?.form) {
            this.setEditorError(this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return null;
        }
        await this.ctrl.deps.loadSiteInfo({ autoOpenDefault: false });
        return res.data.form;
    }

    syncDraftMetadataFromInputs() {
        const e = this.ctrl.getEls();
        const d = this.ctrl.editorState.draft;
        d.id = (e.formEditorId.value || "").trim();
        d.title = (e.formEditorTitleInput.value || "").trim() || d.id;
        d.group = (e.formEditorGroup?.value || "").trim() || null;
        d.description = (e.formEditorDesc.value || "").trim() || null;
        d.datasourceId = (e.formEditorDs.value || "").trim() || null;
        d.tableName = (e.formEditorTable.value || "").trim() || null;
        d.readOnly = Boolean(e.formEditorReadonly.checked);
        d.allowFilter = e.formEditorAllowFilter ? Boolean(e.formEditorAllowFilter.checked) : true;
        d.allowSort = e.formEditorAllowSort ? Boolean(e.formEditorAllowSort.checked) : true;

        const props = { ...(d.properties || {}) };
        const setOptNum = (el, key) => {
            if (!el) return;
            const raw = el.value.trim();
            if (raw === "") delete props[key];
            else if (!Number.isNaN(Number(raw))) props[key] = Number(raw);
        };
        setOptNum(e.formEditorGapPx, "gapPx");
        setOptNum(e.formEditorPaddingPx, "paddingPx");
        setOptNum(e.formEditorMaxWidthPx, "maxWidthPx");
        if (e.formEditorRecordLabel) {
            const rl = e.formEditorRecordLabel.value.trim();
            if (rl) props.recordLabelTemplate = rl;
            else delete props.recordLabelTemplate;
        }
        d.properties = props;

        if (e.formEditorViewParams) {
            d.viewParameters = parseParamsMapInput(e.formEditorViewParams.value);
        }
        this.syncWriteTargetsFromDom();

        if (e.formEditorCbPlugin || e.formEditorCbEnabled) {
            const enabled = Boolean(e.formEditorCbEnabled?.checked);
            const pluginName = (e.formEditorCbPlugin?.value || "").trim() || null;
            const runtime = (e.formEditorCbRuntime?.value || "").trim() || null;
            const gitRepo = (e.formEditorCbGitRepo?.value || "").trim() || null;
            const gitCommitHash = (e.formEditorCbGitCommit?.value || "").trim() || null;
            const sourcePath = (e.formEditorCbSourcePath?.value || "").trim() || null;
            const subscribedEvents = this.getSelectedCodeBehindEvents();
            const fieldChangeFields = this.getSelectedCodeBehindFields();
            let config = {};
            const cfgRaw = this.getCbConfigValue().trim();
            if (cfgRaw) {
                try {
                    const parsed = JSON.parse(cfgRaw);
                    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
                        config = parsed;
                    } else {
                        this.setEditorError("Code-behind Config must be a JSON object.");
                    }
                } catch (err) {
                    this.setEditorError(`Code-behind Config JSON is invalid: ${err?.message || err}`);
                }
            }
            if (enabled || pluginName || gitRepo || sourcePath) {
                d.codeBehind = {
                    enabled,
                    pluginName,
                    runtime,
                    gitRepo,
                    gitCommitHash,
                    sourcePath,
                    subscribedEvents,
                    fieldChangeFields,
                    config
                };
            } else {
                d.codeBehind = null;
            }
        }
    }

    setEditorError(msg) {
        const el = this.ctrl.getEls().formEditorError;
        if (!el) return;
        if (!msg) {
            el.classList.add("hidden");
            el.textContent = "";
        } else {
            el.textContent = msg;
            el.classList.remove("hidden");
        }
    }

    async submitFormEditor() {
        this.setEditorError(null);
        let payload;
        if (this.ctrl.editorState.mode === "JSON") {
            try {
                payload = JSON.parse(this.getFormJsonValue() || "{}");
            } catch (err) {
                this.setEditorError(`Invalid JSON: ${err.message}`);
                return;
            }
        } else {
            if (this.ctrl.editorState.mode === "VISUAL" && this.ctrl.inspector?.isInspectorOpen()) {
                const ok = this.ctrl.inspector.applyInspectorToDraft(
                    this.ctrl.editorState.selectedRow,
                    this.ctrl.editorState.selectedCol,
                    { silent: false, rerenderInspector: false }
                );
                if (!ok) return;
                this.ctrl.inspector.closeInspector();
            }
            this.syncDraftMetadataFromInputs();
            payload = cloneFormDef(this.ctrl.editorState.draft);
        }

        if (!payload.id || !String(payload.id).trim()) {
            this.setEditorError("Form ID is required.");
            if (this.ctrl.editorState.mode === "VISUAL") {
                this.openSettingsDrawer({ focus: false });
                this.ctrl.getEls().formEditorId?.focus();
            }
            return;
        }

        const isEdit = Boolean(this.ctrl.editorState.editingId);
        const url = isEdit ? `/api/v1/forms/${encodeURIComponent(this.ctrl.editorState.editingId)}` : "/api/v1/forms";
        const method = isEdit ? "PUT" : "POST";

        const res = await this.ctrl.deps.apiJson(url, {
            method,
            body: JSON.stringify(payload),
            actionLabel: isEdit ? `Update form ${this.ctrl.editorState.editingId}` : `Create form ${payload.id}`,
            isMutation: true
        });
        if (!res.ok) {
            this.setEditorError(this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const savedForm = res.data?.form || payload;
        if (typeof this.ctrl.deps.refreshCodeWorkspaceState === "function") {
            await this.ctrl.deps.refreshCodeWorkspaceState({ includeFiles: true, includeGit: false });
        }
        await this.ctrl.deps.loadSiteInfo({ autoOpenDefault: false });
        if (savedForm) {
            await this.ctrl.deps.openFormView(savedForm);
        } else {
            this.closeEditor();
        }
    }

    async duplicateEditingForm() {
        const sourceId = this.ctrl.editorState.editingId;
        if (!sourceId) return;
        const proposed = window.prompt(`Duplicate form '${sourceId}' as new ID:`, `${sourceId}-copy`);
        if (!proposed || !proposed.trim()) return;
        const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(sourceId)}/duplicate`, {
            method: "POST",
            body: JSON.stringify({ newId: proposed.trim() }),
            actionLabel: `Duplicate form ${sourceId}`,
            isMutation: true
        });
        if (!res.ok) {
            this.setEditorError(this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const dupForm = res.data?.form;
        if (dupForm) {
            await this.ctrl.deps.loadSiteInfo({ autoOpenDefault: false });
            await this.ctrl.deps.openFormView(dupForm);
            this.openEditor(dupForm);
        }
    }

    async renameEditingForm() {
        const oldId = this.ctrl.editorState.editingId;
        const newId = (this.ctrl.getEls().formEditorRenameInput?.value || "").trim();
        if (!oldId || !newId) {
            this.setEditorError("Enter a new form ID.");
            return;
        }
        const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(oldId)}/rename`, {
            method: "POST",
            body: JSON.stringify({ newId }),
            actionLabel: `Rename form ${oldId} -> ${newId}`,
            isMutation: true
        });
        if (!res.ok) {
            this.setEditorError(this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const renamed = res.data?.form;
        if (!renamed) {
            this.setEditorError("Rename succeeded but returned no form definition.");
            return;
        }
        await this.ctrl.deps.loadSiteInfo({ autoOpenDefault: false });
        await this.ctrl.deps.openFormView(renamed);
        this.openEditor(renamed);
    }

    async deleteEditingForm() {
        const id = this.ctrl.editorState.editingId;
        if (!id) return;
        const ok = window.confirm(`Delete form '${id}' permanently?`);
        if (!ok) return;
        const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(id)}`, {
            method: "DELETE",
            actionLabel: `Delete form ${id}`,
            isMutation: true
        });
        if (!res.ok) {
            this.setEditorError(this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        this.closeEditor();
        this.ctrl.deps.clearWorkspaceGridIfActiveForm(id);
        await this.ctrl.deps.loadSiteInfo({ autoOpenDefault: false });
    }
}
