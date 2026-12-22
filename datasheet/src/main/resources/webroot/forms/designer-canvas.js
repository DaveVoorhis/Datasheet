import {
    humanizeFieldName
} from "../form-expr.js";
import {
    PALETTE_WIDGETS,
    SIZE_UNITS
} from "./constants.js";
import {
    columnLetters,
    formatCellRef,
    formatTrackSize,
    designerTrackCssSize,
    escapeHtmlLocal,
    defaultColumnTrack,
    defaultRowTrack,
    cloneFormDef,
    formatSubformRestrictionBadge
} from "./helpers.js";

/**
 * @typedef {import('../forms-ui.js').FormsController} FormsController
 */

export class FormDesignerCanvas {
    /**
     * @param {FormsController} ctrl
     */
    constructor(ctrl) {
        /** @type {FormsController} */
        this.ctrl = ctrl;
    }

    setSingleSelection(row, col) {
        const d = this.ctrl.editorState.draft;
        const maxR = Math.max(0, (d.rows?.length || 1) - 1);
        const maxC = Math.max(0, (d.columns?.length || 1) - 1);
        const r = Math.min(Math.max(0, row), maxR);
        const c = Math.min(Math.max(0, col), maxC);
        this.ctrl.editorState.selectedRow = r;
        this.ctrl.editorState.selectedCol = c;
        this.ctrl.editorState.selection = { anchorRow: r, anchorCol: c, focusRow: r, focusCol: c };
    }

    getNormalizedSelection() {
        const d = this.ctrl.editorState.draft;
        const maxR = Math.max(0, (d.rows?.length || 1) - 1);
        const maxC = Math.max(0, (d.columns?.length || 1) - 1);
        const sel = this.ctrl.editorState.selection || {
            anchorRow: this.ctrl.editorState.selectedRow,
            anchorCol: this.ctrl.editorState.selectedCol,
            focusRow: this.ctrl.editorState.selectedRow,
            focusCol: this.ctrl.editorState.selectedCol
        };
        let minRow = Math.max(0, Math.min(maxR, Math.min(sel.anchorRow, sel.focusRow)));
        let maxRow = Math.max(0, Math.min(maxR, Math.max(sel.anchorRow, sel.focusRow)));
        let minCol = Math.max(0, Math.min(maxC, Math.min(sel.anchorCol, sel.focusCol)));
        let maxCol = Math.max(0, Math.min(maxC, Math.max(sel.anchorCol, sel.focusCol)));

        let expanded = true;
        while (expanded) {
            expanded = false;
            for (const cell of d.cells || []) {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                const cEndR = cell.row + rs - 1;
                const cEndC = cell.column + cs - 1;
                const overlaps = cell.row <= maxRow && cEndR >= minRow && cell.column <= maxCol && cEndC >= minCol;
                if (overlaps) {
                    if (cell.row < minRow) { minRow = cell.row; expanded = true; }
                    if (cEndR > maxRow) { maxRow = cEndR; expanded = true; }
                    if (cell.column < minCol) { minCol = cell.column; expanded = true; }
                    if (cEndC > maxCol) { maxCol = cEndC; expanded = true; }
                }
            }
        }
        return { minRow, maxRow, minCol, maxCol };
    }

    renderDesigner() {
        this.clampSelectionToBounds();
        this.ctrl.designerEditor.updateUndoRedoButtons();
        this.renderDesignerPalette();
        this.renderTrackBar();
        this.renderGridCanvas();
        this.updateSelectionToolbar();
        this.ctrl.inspector.renderCellInspector();
        this.ctrl.inspector.syncInspectorDrawerState();
        this.ctrl.designerEditor.renderCodeBehindFieldCheckboxes();
    }

    renderDesignerPalette() {
        const host = this.ctrl.getEls().formEditorPalette;
        if (!host) return;
        host.innerHTML = "";
        const d = this.ctrl.editorState.draft;

        // 1. Widgets section (compact 2-column grid in left drawer)
        const wSection = document.createElement("div");
        wSection.className = "form-palette-section";
        const wTitle = document.createElement("span");
        wTitle.className = "form-palette-label";
        wTitle.textContent = "Widgets";
        wSection.appendChild(wTitle);

        const wGrid = document.createElement("div");
        wGrid.className = "form-palette-widget-grid";
        for (const item of PALETTE_WIDGETS) {
            const chip = document.createElement("button");
            chip.type = "button";
            chip.className = "form-palette-chip";
            chip.draggable = true;
            chip.dataset.paletteWidget = item.type;
            chip.title = `Click or drag to place ${item.type}`;
            chip.innerHTML = `<span class="form-palette-icon">${escapeHtmlLocal(item.icon)}</span><span>${escapeHtmlLocal(item.label)}</span>`;
            chip.addEventListener("dragstart", (evt) => {
                evt.dataTransfer?.setData("application/x-datasheet-form", JSON.stringify({ kind: "palette-widget", widgetType: item.type }));
            });
            chip.addEventListener("click", () => {
                this.placePaletteWidgetAt(this.ctrl.editorState.selectedRow, this.ctrl.editorState.selectedCol, item.type);
            });
            wGrid.appendChild(chip);
        }
        wSection.appendChild(wGrid);
        host.appendChild(wSection);

        // 2. Bound Table Fields section
        if (this.ctrl.editorState.boundColumns.length > 0) {
            const placedFields = new Set(
                (d.cells || [])
                    .filter(c => c.contentKind === "WIDGET" && c.widget?.fieldName)
                    .map(c => String(c.widget.fieldName).toLowerCase())
            );
            const fSection = document.createElement("div");
            fSection.className = "form-palette-section";
            const fTitle = document.createElement("span");
            fTitle.className = "form-palette-label";
            fTitle.textContent = "Table Fields";
            fSection.appendChild(fTitle);

            const fList = document.createElement("div");
            fList.className = "form-palette-row";
            for (const col of this.ctrl.editorState.boundColumns) {
                const isPlaced = placedFields.has(String(col.name).toLowerCase());
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = `form-palette-chip${isPlaced ? " is-placed" : ""}`;
                chip.draggable = true;
                chip.dataset.paletteField = col.name;
                chip.title = `Click to insert '${col.name}' (${col.datasheetType}) or drag to a cell`;
                chip.textContent = isPlaced ? `✓ ${col.name}` : col.name;
                chip.addEventListener("dragstart", (evt) => {
                    evt.dataTransfer?.setData("application/x-datasheet-form", JSON.stringify({ kind: "palette-field", columnName: col.name }));
                });
                chip.addEventListener("click", () => {
                    const target = this.findSelectedOrNextEmptyCoord();
                    this.placeBoundFieldAt(target.row, target.col, col.name);
                });
                fList.appendChild(chip);
            }
            fSection.appendChild(fList);
            host.appendChild(fSection);
        }

        // 3. Related FK Tables section (inbound child FKs + outbound referenced FKs)
        if (this.ctrl.editorState.relatedTables.length > 0 || this.ctrl.editorState.referencedTables.length > 0) {
            const rSection = document.createElement("div");
            rSection.className = "form-palette-section";
            const rTitle = document.createElement("span");
            rTitle.className = "form-palette-label";
            rTitle.textContent = "Related Tables";
            rSection.appendChild(rTitle);

            const rList = document.createElement("div");
            rList.className = "form-palette-list";
            for (const rel of this.ctrl.editorState.relatedTables) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "form-palette-chip is-subform-suggest";
                chip.dataset.relatedTable = rel.tableName;
                chip.textContent = `+ Embed ${rel.tableName} (${rel.childColumn} → ${rel.parentColumn})`;
                chip.addEventListener("click", () => {
                    void this.embedRelatedChildSubform(rel);
                });
                rList.appendChild(chip);
            }
            for (const rel of this.ctrl.editorState.referencedTables) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "form-palette-chip is-subform-suggest";
                chip.dataset.referencedTable = rel.tableName;
                chip.textContent = `+ Embed ${rel.tableName} (${rel.parentColumn} → ${rel.childColumn})`;
                chip.addEventListener("click", () => {
                    void this.embedRelatedChildSubform(rel);
                });
                rList.appendChild(chip);
            }
            rSection.appendChild(rList);
            host.appendChild(rSection);
        }
    }

    findSelectedOrNextEmptyCoord() {
        const d = this.ctrl.editorState.draft;
        const r = this.ctrl.editorState.selectedRow;
        const c = this.ctrl.editorState.selectedCol;
        const occupied = new Set();
        for (const cell of d.cells || []) {
            if (cell.contentKind === "EMPTY") continue;
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            for (let rr = cell.row; rr < cell.row + rs; rr++) {
                for (let cc = cell.column; cc < cell.column + cs; cc++) {
                    occupied.add(`${rr}:${cc}`);
                }
            }
        }
        if (!occupied.has(`${r}:${c}`)) return { row: r, col: c };
        for (let rr = 0; rr < d.rows.length; rr++) {
            for (let cc = 0; cc < d.columns.length; cc++) {
                if (!occupied.has(`${rr}:${cc}`)) return { row: rr, col: cc };
            }
        }
        return { row: r, col: c };
    }

    placePaletteWidgetAt(r, c, widgetType) {
        this.ctrl.designerEditor.setEditorError(null);
        const d = this.ctrl.editorState.draft;
        const existing = (d.cells || []).find(cell => cell.row === r && cell.column === c);
        const rs = existing?.rowSpan || 1;
        const cs = existing?.colSpan || 1;
        this.ctrl.designerEditor.pushUndoSnapshot();

        let widget;
        if (widgetType === "LABEL") {
            widget = { type: "LABEL", label: "Heading", properties: { text: "Heading", style: "h2" } };
        } else if (widgetType === "BUTTON") {
            widget = { type: "BUTTON", label: "Save", properties: { action: "SUBMIT" } };
        } else if (widgetType === "COMPUTED") {
            widget = { type: "COMPUTED", label: "Computed", readOnly: true, properties: { formula: "0" } };
        } else if (widgetType === "RATING") {
            widget = { type: "RATING", label: "Rating", fieldName: "rating", properties: { maxStars: 5 } };
        } else if (widgetType === "SLIDER") {
            widget = { type: "SLIDER", label: "Slider", fieldName: "value", validation: { min: 0, max: 100, step: 1 }, properties: {} };
        } else if (widgetType === "BADGE") {
            widget = { type: "BADGE", label: "Status", fieldName: "status", readOnly: true, properties: {} };
        } else if (widgetType === "PROGRESS") {
            widget = { type: "PROGRESS", label: "Progress", fieldName: "progress", readOnly: true, properties: { min: 0, max: 100 } };
        } else if (widgetType === "DIVIDER") {
            widget = { type: "DIVIDER", properties: {} };
        } else {
            widget = {
                type: widgetType,
                label: humanizeFieldName(widgetType.toLowerCase()),
                fieldName: widgetType === "IMAGE" ? null : "field",
                options: (widgetType === "SELECT" || widgetType === "RADIO_GROUP")
                    ? [{ value: "A", label: "Option A" }, { value: "B", label: "Option B" }]
                    : [],
                properties: widgetType === "LOOKUP" ? { autoLookup: true } : {}
            };
        }

        this.ctrl.inspector.removeCellFromDraft(r, c);
        d.cells.push({ row: r, column: c, rowSpan: rs, colSpan: cs, contentKind: "WIDGET", widget });
        this.setSingleSelection(r, c);
        this.renderDesigner();
    }

    placeBoundFieldAt(r, c, columnName) {
        const col = this.ctrl.editorState.boundColumns.find(x => x.name === columnName);
        if (!col) return;
        this.ctrl.designerEditor.setEditorError(null);
        const d = this.ctrl.editorState.draft;
        const existing = (d.cells || []).find(cell => cell.row === r && cell.column === c);
        const rs = existing?.rowSpan || 1;
        const cs = existing?.colSpan || 1;
        this.ctrl.designerEditor.pushUndoSnapshot();
        const widget = this.ctrl.designerEditor.buildSmartWidgetForColumn(col, { hideLabel: false, humanizeLabel: true });
        this.ctrl.inspector.removeCellFromDraft(r, c);
        d.cells.push({ row: r, column: c, rowSpan: rs, colSpan: cs, contentKind: "WIDGET", widget });
        this.setSingleSelection(r, c);
        this.renderDesigner();
    }

    async embedRelatedChildSubform(rel) {
        this.ctrl.designerEditor.setEditorError(null);
        const childForm = await this.ctrl.designerEditor.ensureRelatedSubform(rel);
        if (!childForm) return;
        this.ctrl.designerEditor.pushUndoSnapshot();
        const d = this.ctrl.editorState.draft;
        const rowIdx = d.rows.length;
        d.rows.push(defaultRowTrack());
        d.cells.push({
            row: rowIdx,
            column: 0,
            rowSpan: 1,
            colSpan: Math.max(1, d.columns.length),
            contentKind: "SUBFORM",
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
        this.setSingleSelection(rowIdx, 0);
        this.renderDesigner();
    }

    clampSelectionToBounds() {
        const d = this.ctrl.editorState.draft;
        const maxR = Math.max(0, (d.rows?.length || 1) - 1);
        const maxC = Math.max(0, (d.columns?.length || 1) - 1);
        const sel = this.ctrl.editorState.selection;
        if (sel) {
            sel.anchorRow = Math.min(maxR, Math.max(0, sel.anchorRow));
            sel.anchorCol = Math.min(maxC, Math.max(0, sel.anchorCol));
            sel.focusRow = Math.min(maxR, Math.max(0, sel.focusRow));
            sel.focusCol = Math.min(maxC, Math.max(0, sel.focusCol));
        }
        const norm = this.getNormalizedSelection();
        this.ctrl.editorState.selectedRow = norm.minRow;
        this.ctrl.editorState.selectedCol = norm.minCol;
        const at = this.ctrl.editorState.activeTrack;
        if (at) {
            const limit = at.kind === "COL" ? d.columns.length : d.rows.length;
            if (at.index < 0 || at.index >= limit) {
                this.ctrl.editorState.activeTrack = null;
            }
        }
    }

    updateSelectionToolbar() {
        const e = this.ctrl.getEls();
        const d = this.ctrl.editorState.draft;
        const norm = this.getNormalizedSelection();
        const startRef = formatCellRef(norm.minRow, norm.minCol);
        const endRef = formatCellRef(norm.maxRow, norm.maxCol);
        const rSpan = norm.maxRow - norm.minRow + 1;
        const cSpan = norm.maxCol - norm.minCol + 1;
        const isMulti = rSpan > 1 || cSpan > 1;

        if (e.formEditorSelBadge) {
            e.formEditorSelBadge.textContent = isMulti
                ? `${startRef}:${endRef} (${rSpan}×${cSpan})`
                : startRef;
        }
        if (e.formEditorInspectorEdgeCell) {
            e.formEditorInspectorEdgeCell.textContent = startRef;
        }
        if (e.formEditorPropertiesBtn) {
            e.formEditorPropertiesBtn.title = `Edit cell ${startRef} properties (Double-click cell or press Enter)`;
        }
        if (e.formEditorMergeBtn) {
            e.formEditorMergeBtn.disabled = !isMulti;
        }
        if (e.formEditorUnmergeBtn) {
            const hasMergedCell = (d.cells || []).some(cell => {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                if (rs <= 1 && cs <= 1) return false;
                return cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                    && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
            });
            e.formEditorUnmergeBtn.disabled = !hasMergedCell;
        }
    }

    copySelectedCell() {
        const r = this.ctrl.editorState.selectedRow;
        const c = this.ctrl.editorState.selectedCol;
        const found = (this.ctrl.editorState.draft.cells || []).find(cell => cell.row === r && cell.column === c);
        this.ctrl.editorState.clipboardCell = found ? cloneFormDef(found) : null;
    }

    clearSelectedCell() {
        const r = this.ctrl.editorState.selectedRow;
        const c = this.ctrl.editorState.selectedCol;
        this.ctrl.designerEditor.pushUndoSnapshot();
        this.ctrl.inspector.removeCellFromDraft(r, c);
        this.renderDesigner();
    }

    pasteToSelectedCell() {
        const clip = this.ctrl.editorState.clipboardCell;
        if (!clip) return;
        const r = this.ctrl.editorState.selectedRow;
        const c = this.ctrl.editorState.selectedCol;
        const d = this.ctrl.editorState.draft;
        const rs = Math.max(1, Number(clip.rowSpan || 1));
        const cs = Math.max(1, Number(clip.colSpan || 1));
        if (r + rs > d.rows.length || c + cs > d.columns.length) {
            this.ctrl.designerEditor.setEditorError("Pasted cell span exceeds grid bounds.");
            return;
        }
        for (const other of d.cells || []) {
            if (other.row === r && other.column === c) continue;
            const ors = Math.max(1, Number(other.rowSpan || 1));
            const ocs = Math.max(1, Number(other.colSpan || 1));
            if (r < other.row + ors && r + rs > other.row && c < other.column + ocs && c + cs > other.column) {
                this.ctrl.designerEditor.setEditorError(`Pasted cell overlaps cell at (${other.row}, ${other.column}).`);
                return;
            }
        }
        this.ctrl.designerEditor.setEditorError(null);
        this.ctrl.designerEditor.pushUndoSnapshot();
        this.ctrl.inspector.removeCellFromDraft(r, c);
        const cloned = cloneFormDef(clip);
        cloned.row = r;
        cloned.column = c;
        d.cells.push(cloned);
        this.renderDesigner();
    }

    mergeSelectedCells() {
        this.ctrl.designerEditor.setEditorError(null);
        const d = this.ctrl.editorState.draft;
        const norm = this.getNormalizedSelection();
        const rowSpan = norm.maxRow - norm.minRow + 1;
        const colSpan = norm.maxCol - norm.minCol + 1;
        if (rowSpan <= 1 && colSpan <= 1) return;

        const overlapping = (d.cells || []).filter(cell => {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            return cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
        });
        const nonEmpty = overlapping.filter(c => c.contentKind !== "EMPTY");
        if (nonEmpty.length > 1) {
            this.ctrl.designerEditor.setEditorError("Clear extra populated cells in the selection before merging.");
            return;
        }

        this.ctrl.designerEditor.pushUndoSnapshot();
        const overlapSet = new Set(overlapping);
        d.cells = (d.cells || []).filter(cell => !overlapSet.has(cell));

        if (nonEmpty.length === 1) {
            const kept = nonEmpty[0];
            d.cells.push({
                ...kept,
                row: norm.minRow,
                column: norm.minCol,
                rowSpan,
                colSpan
            });
        } else {
            d.cells.push({
                row: norm.minRow,
                column: norm.minCol,
                rowSpan,
                colSpan,
                contentKind: "EMPTY"
            });
        }
        this.setSingleSelection(norm.minRow, norm.minCol);
        this.renderDesigner();
    }

    unmergeSelectedCell() {
        this.ctrl.designerEditor.setEditorError(null);
        const d = this.ctrl.editorState.draft;
        const norm = this.getNormalizedSelection();
        const merged = (d.cells || []).find(cell => {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            if (rs <= 1 && cs <= 1) return false;
            return cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
        });
        if (!merged) return;

        this.ctrl.designerEditor.pushUndoSnapshot();
        if (merged.contentKind === "EMPTY") {
            d.cells = (d.cells || []).filter(c => c !== merged);
        } else {
            merged.rowSpan = 1;
            merged.colSpan = 1;
        }
        this.setSingleSelection(merged.row, merged.column);
        this.renderDesigner();
    }

    insertTrackBefore(kind, idx) {
        this.ctrl.designerEditor.setEditorError(null);
        this.ctrl.designerEditor.pushUndoSnapshot();
        const d = this.ctrl.editorState.draft;
        if (kind === "COL") {
            d.columns.splice(idx, 0, defaultColumnTrack());
            for (const cell of d.cells || []) {
                const cs = Math.max(1, Number(cell.colSpan || 1));
                if (cell.column >= idx) {
                    cell.column += 1;
                } else if (cell.column + cs > idx) {
                    cell.colSpan = cs + 1;
                }
            }
            this.ctrl.editorState.activeTrack = { kind: "COL", index: idx };
        } else {
            d.rows.splice(idx, 0, defaultRowTrack());
            for (const cell of d.cells || []) {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                if (cell.row >= idx) {
                    cell.row += 1;
                } else if (cell.row + rs > idx) {
                    cell.rowSpan = rs + 1;
                }
            }
            this.ctrl.editorState.activeTrack = { kind: "ROW", index: idx };
        }
        this.renderDesigner();
    }

    removeTrackAt(kind, idx) {
        const d = this.ctrl.editorState.draft;
        if (kind === "COL") {
            if (d.columns.length <= 1) return;
            const blocking = (d.cells || []).some(c => c.contentKind !== "EMPTY" && c.column === idx);
            if (blocking) {
                this.ctrl.designerEditor.setEditorError(`Clear cells anchored in column ${columnLetters(idx)} before deleting it.`);
                return;
            }
            this.ctrl.designerEditor.setEditorError(null);
            d.columns.splice(idx, 1);
            d.cells = (d.cells || []).filter(c => !(c.column === idx && c.contentKind === "EMPTY"));
            for (const cell of d.cells) {
                const cs = Math.max(1, Number(cell.colSpan || 1));
                if (cell.column > idx) {
                    cell.column -= 1;
                } else if (cell.column < idx && cell.column + cs > idx) {
                    cell.colSpan = Math.max(1, cs - 1);
                }
            }
            this.ctrl.editorState.activeTrack = { kind: "COL", index: Math.min(idx, d.columns.length - 1) };
        } else {
            if (d.rows.length <= 1) return;
            const blocking = (d.cells || []).some(c => c.contentKind !== "EMPTY" && c.row === idx);
            if (blocking) {
                this.ctrl.designerEditor.setEditorError(`Clear cells anchored in row ${idx + 1} before deleting it.`);
                return;
            }
            this.ctrl.designerEditor.setEditorError(null);
            d.rows.splice(idx, 1);
            d.cells = (d.cells || []).filter(c => !(c.row === idx && c.contentKind === "EMPTY"));
            for (const cell of d.cells) {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                if (cell.row > idx) {
                    cell.row -= 1;
                } else if (cell.row < idx && cell.row + rs > idx) {
                    cell.rowSpan = Math.max(1, rs - 1);
                }
            }
            this.ctrl.editorState.activeTrack = { kind: "ROW", index: Math.min(idx, d.rows.length - 1) };
        }
        this.renderDesigner();
    }

    renderTrackBar() {
        const bar = this.ctrl.getEls().formEditorTrackBar;
        const d = this.ctrl.editorState.draft;
        if (!bar) return;
        bar.innerHTML = "";

        const active = this.ctrl.editorState.activeTrack;
        if (!active) {
            bar.classList.add("hidden");
            return;
        }
        bar.classList.remove("hidden");

        const isCol = active.kind === "COL";
        const tracks = isCol ? d.columns : d.rows;
        const track = tracks[active.index];
        if (!track) return;

        const controls = document.createElement("div");
        controls.className = "form-sheet-track-controls";

        const badge = document.createElement("strong");
        badge.textContent = isCol ? `Column ${columnLetters(active.index)}` : `Row ${active.index + 1}`;
        controls.appendChild(badge);

        const labelInput = document.createElement("input");
        labelInput.type = "text";
        labelInput.placeholder = "Track label";
        labelInput.value = track.label || "";
        labelInput.title = "Optional track label";
        labelInput.addEventListener("change", () => {
            this.ctrl.designerEditor.pushUndoSnapshot();
            track.label = labelInput.value.trim() || null;
            this.renderGridCanvas();
        });
        controls.appendChild(labelInput);

        const sizeInput = document.createElement("input");
        sizeInput.type = "number";
        sizeInput.step = "any";
        sizeInput.min = "1";
        const val = isCol ? track.width : track.height;
        sizeInput.value = val == null ? "" : String(val);
        sizeInput.disabled = String(track.unit || "").toUpperCase() === "AUTO";
        sizeInput.title = isCol ? "Column width" : "Row height";
        sizeInput.addEventListener("change", () => {
            this.ctrl.designerEditor.pushUndoSnapshot();
            const num = sizeInput.value === "" ? null : Number(sizeInput.value);
            if (isCol) track.width = num;
            else track.height = num;
            this.renderGridCanvas();
        });
        controls.appendChild(sizeInput);

        const unitSel = document.createElement("select");
        unitSel.setAttribute("aria-label", `${isCol ? "Column" : "Row"} unit`);
        for (const u of SIZE_UNITS) {
            const opt = document.createElement("option");
            opt.value = u;
            opt.textContent = u;
            if (String(track.unit || (isCol ? "FR" : "AUTO")).toUpperCase() === u) {
                opt.selected = true;
            }
            unitSel.appendChild(opt);
        }
        unitSel.addEventListener("change", () => {
            this.ctrl.designerEditor.pushUndoSnapshot();
            track.unit = unitSel.value;
            if (track.unit === "AUTO") {
                if (isCol) track.width = null;
                else track.height = null;
                sizeInput.value = "";
                sizeInput.disabled = true;
            } else {
                const cur = isCol ? track.width : track.height;
                if (cur == null) {
                    const def = track.unit === "FR" ? 1 : (isCol ? 140 : 40);
                    if (isCol) track.width = def;
                    else track.height = def;
                    sizeInput.value = String(def);
                }
                sizeInput.disabled = false;
            }
            this.renderGridCanvas();
        });
        controls.appendChild(unitSel);

        const minInput = document.createElement("input");
        minInput.type = "number";
        minInput.min = "0";
        minInput.placeholder = "Min";
        minInput.title = isCol ? "Minimum width" : "Minimum height";
        const minVal = isCol ? track.minWidth : track.minHeight;
        minInput.value = minVal == null ? "" : String(minVal);
        minInput.addEventListener("change", () => {
            this.ctrl.designerEditor.pushUndoSnapshot();
            const num = minInput.value === "" ? null : Number(minInput.value);
            if (isCol) track.minWidth = num;
            else track.minHeight = num;
        });
        controls.appendChild(minInput);

        const maxInput = document.createElement("input");
        maxInput.type = "number";
        maxInput.min = "1";
        maxInput.placeholder = "Max";
        maxInput.title = isCol ? "Maximum width" : "Maximum height";
        const maxVal = isCol ? track.maxWidth : track.maxHeight;
        maxInput.value = maxVal == null ? "" : String(maxVal);
        maxInput.addEventListener("change", () => {
            this.ctrl.designerEditor.pushUndoSnapshot();
            const num = maxInput.value === "" ? null : Number(maxInput.value);
            if (isCol) track.maxWidth = num;
            else track.maxHeight = num;
        });
        controls.appendChild(maxInput);

        const resLbl = document.createElement("label");
        resLbl.className = "form-check";
        const resChk = document.createElement("input");
        resChk.type = "checkbox";
        resChk.checked = track.resizable !== false;
        resChk.addEventListener("change", () => {
            this.ctrl.designerEditor.pushUndoSnapshot();
            track.resizable = resChk.checked;
            this.renderGridCanvas();
        });
        const resTxt = document.createElement("span");
        resTxt.textContent = "Resizable";
        resLbl.appendChild(resChk);
        resLbl.appendChild(resTxt);
        controls.appendChild(resLbl);

        const actions = document.createElement("div");
        actions.className = "form-grid-toolbar";

        const insBeforeBtn = document.createElement("button");
        insBeforeBtn.type = "button";
        insBeforeBtn.className = "btn-mini";
        insBeforeBtn.textContent = isCol ? "+ Before" : "+ Above";
        insBeforeBtn.addEventListener("click", () => this.insertTrackBefore(active.kind, active.index));

        const insAfterBtn = document.createElement("button");
        insAfterBtn.type = "button";
        insAfterBtn.className = "btn-mini";
        insAfterBtn.textContent = isCol ? "+ After" : "+ Below";
        insAfterBtn.addEventListener("click", () => this.insertTrackBefore(active.kind, active.index + 1));

        const delBtn = document.createElement("button");
        delBtn.type = "button";
        delBtn.className = "btn-danger-mini";
        delBtn.textContent = isCol ? "Delete Col" : "Delete Row";
        delBtn.disabled = tracks.length <= 1;
        delBtn.addEventListener("click", () => {
            this.ctrl.designerEditor.pushUndoSnapshot();
            this.removeTrackAt(active.kind, active.index);
        });

        const closeBtn = document.createElement("button");
        closeBtn.type = "button";
        closeBtn.className = "btn-mini form-insp-close-btn";
        closeBtn.textContent = "✕";
        closeBtn.title = "Dismiss track toolbar";
        closeBtn.setAttribute("aria-label", "Dismiss track toolbar");
        closeBtn.addEventListener("click", () => {
            this.ctrl.editorState.activeTrack = null;
            this.renderTrackBar();
            this.renderGridCanvas();
        });

        actions.appendChild(insBeforeBtn);
        actions.appendChild(insAfterBtn);
        actions.appendChild(delBtn);
        actions.appendChild(closeBtn);
        bar.appendChild(controls);
        bar.appendChild(actions);
    }

    buildDesignerWidgetPreviewHtml(cell) {
        if (!cell || cell.contentKind === "EMPTY") {
            return `<span class="form-design-empty-hint">Empty cell</span>`;
        }
        if (cell.contentKind === "SUBFORM" && cell.subform) {
            const sf = cell.subform;
            const title = sf.title || sf.formId || "Subform";
            const mode = (sf.displayMode || "SINGLE").toUpperCase();
            return `<div class="form-subform-box form-design-mock-subform">
                <div class="form-subform-header"><span>${escapeHtmlLocal(title)}</span><span class="form-subform-link-badge">${escapeHtmlLocal(mode)}</span></div>
                <div class="form-design-mock-subform-rows">
                    ${mode === "TABULAR"
                        ? `<div class="form-design-mock-table-row is-head"><span>Column A</span><span>Column B</span><span>Column C</span></div><div class="form-design-mock-table-row"><span>—</span><span>—</span><span>—</span></div>`
                        : `<div class="form-design-mock-field-line"><span>Linked record fields</span></div>`}
                </div>
            </div>`;
        }
        const w = cell.widget || {};
        const wp = w.properties || {};
        const type = String(w.type || "TEXT_INPUT").toUpperCase();
        const hideLabel = Boolean(wp.hideLabel);
        const labelText = w.label || w.fieldName || wp.text || "";
        const reqMark = (w.required || wp.requiredWhen) ? ` <span class="form-design-req-star">*</span>` : "";
        const labelHtml = (!hideLabel && labelText && type !== "LABEL" && type !== "BUTTON" && type !== "DIVIDER" && type !== "CHECKBOX" && type !== "TOGGLE")
            ? `<div class="form-widget-label">${escapeHtmlLocal(labelText)}${reqMark}</div>`
            : "";
        const placeholder = w.placeholder || (w.fieldName ? w.fieldName : humanizeFieldName(type.toLowerCase()));

        if (type === "LABEL") {
            const text = wp.text || w.label || "Label";
            const style = String(wp.style || "").toLowerCase();
            const cls = style === "h1" ? "is-h1" : (style === "h2" ? "is-h2" : (style === "muted" ? "is-muted" : ""));
            return `<div class="form-widget-static-label form-design-mock-label ${cls}">${escapeHtmlLocal(text)}</div>`;
        }
        if (type === "DIVIDER") {
            return `<hr class="form-widget-divider">`;
        }
        if (type === "BUTTON") {
            const action = String(wp.action || "SUBMIT").toUpperCase();
            const variant = action === "DELETE" ? "btn-danger" : (action === "SUBMIT" ? "btn-primary" : "btn-secondary");
            return `<div class="form-design-mock-btn-wrap"><span class="btn ${variant} form-design-mock-btn">${escapeHtmlLocal(w.label || action)}</span></div>`;
        }
        if (type === "CHECKBOX") {
            return `<div class="form-widget-check-row form-design-mock-check"><span class="form-design-mock-checkbox"></span><span>${escapeHtmlLocal(w.label || w.fieldName || "Checkbox")}${reqMark}</span></div>`;
        }
        if (type === "TOGGLE") {
            return `<div class="form-widget-check-row form-design-mock-check"><span class="form-design-mock-toggle"></span><span>${escapeHtmlLocal(w.label || w.fieldName || "Toggle")}${reqMark}</span></div>`;
        }
        if (type === "RADIO_GROUP") {
            const opts = Array.isArray(w.options) && w.options.length > 0 ? w.options.slice(0, 3) : [{ label: "Option A" }, { label: "Option B" }];
            const items = opts.map((o, idx) => `<span class="form-widget-radio-item"><span class="form-design-mock-radio${idx === 0 ? " is-checked" : ""}"></span>${escapeHtmlLocal(typeof o === "object" ? (o.label || o.value) : o)}</span>`).join("");
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-radio-group">${items}</div></div>`;
        }
        if (type === "SELECT" || type === "LOOKUP" || type === "MULTI_SELECT") {
            const display = placeholder || (type === "LOOKUP" ? "Search / lookup…" : "Select…");
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-select form-design-mock-select"><span>${escapeHtmlLocal(display)}</span><span class="form-design-mock-caret">▾</span></div></div>`;
        }
        if (type === "TEXT_AREA" || type === "JSON_EDITOR") {
            const isJson = type === "JSON_EDITOR";
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-textarea form-design-mock-textarea${isJson ? " is-json" : ""}">${escapeHtmlLocal(isJson ? '{ "key": "value" }' : placeholder)}</div></div>`;
        }
        if (type === "COMPUTED") {
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-computed form-design-mock-computed">${escapeHtmlLocal(wp.formula ? `= ${wp.formula}` : "0")}</div></div>`;
        }
        if (type === "BADGE") {
            return `<div class="form-widget-wrap">${labelHtml}<span class="form-widget-badge is-blue">${escapeHtmlLocal(w.defaultValue || w.fieldName || "Status")}</span></div>`;
        }
        if (type === "PROGRESS") {
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-progress-wrap"><div class="form-widget-progress-track"><div class="form-widget-progress-fill" style="width:60%;"></div></div><span class="form-widget-progress-text">60%</span></div></div>`;
        }
        if (type === "SLIDER") {
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-slider-row"><div class="form-design-mock-slider"><span class="form-design-mock-slider-thumb"></span></div><span class="form-widget-slider-val">${escapeHtmlLocal(String(w.validation?.min ?? 0))}</span></div></div>`;
        }
        if (type === "RATING") {
            const max = Math.min(10, Math.max(1, Number(wp.maxStars || 5)));
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-rating-row form-design-mock-stars">${"★".repeat(Math.min(3, max))}${"☆".repeat(Math.max(0, max - 3))}</div></div>`;
        }
        if (type === "IMAGE") {
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-design-mock-image"><span>🖼 ${escapeHtmlLocal(wp.alt || w.label || "Image")}</span></div></div>`;
        }
        if (type === "UUID_INPUT") {
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-uuid-row"><div class="form-widget-input form-design-mock-input">${escapeHtmlLocal(placeholder)}</div><span class="btn-mini">Gen</span></div></div>`;
        }
        if (type === "COLOR_PICKER") {
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-design-mock-color"><span class="form-design-mock-swatch"></span><span>#4F8EF7</span></div></div>`;
        }
        if (type === "FILE_UPLOAD") {
            return `<div class="form-widget-wrap">${labelHtml}<div class="form-design-mock-image"><span>📎 ${escapeHtmlLocal(w.label || "Choose file…")}</span></div></div>`;
        }
        const suffixIcon = type === "DATE_INPUT" || type === "DATETIME_INPUT" ? "📅" : (type === "TIME_INPUT" ? "🕒" : (type === "PASSWORD_INPUT" ? "•••" : ""));
        const disp = suffixIcon === "•••" ? "••••••••" : (type === "CURRENCY_INPUT" ? "$ 0.00" : placeholder);
        return `<div class="form-widget-wrap">${labelHtml}<div class="form-widget-input form-design-mock-input"><span>${escapeHtmlLocal(disp)}</span>${suffixIcon && suffixIcon !== "•••" ? `<span class="form-design-mock-caret">${suffixIcon}</span>` : ""}</div></div>`;
    }

    renderGridCanvas() {
        const canvas = this.ctrl.getEls().formEditorGridCanvas;
        const d = this.ctrl.editorState.draft;
        if (!canvas) return;
        canvas.innerHTML = "";

        const props = d.properties || {};
        const pane = canvas.parentElement;
        if (pane) {
            if (props.paddingPx != null && props.paddingPx !== "" && !Number.isNaN(Number(props.paddingPx))) {
                pane.style.padding = `${Math.max(0, Math.min(64, Number(props.paddingPx)))}px`;
            } else {
                pane.style.padding = "";
            }
        }
        if (props.gapPx != null && props.gapPx !== "" && !Number.isNaN(Number(props.gapPx))) {
            canvas.style.setProperty("--form-design-gap", `${Math.max(0, Math.min(48, Number(props.gapPx)))}px`);
        } else {
            canvas.style.removeProperty("--form-design-gap");
        }
        if (props.maxWidthPx != null && props.maxWidthPx !== "" && !Number.isNaN(Number(props.maxWidthPx))) {
            canvas.style.maxWidth = `${Math.max(240, Number(props.maxWidthPx)) + 64}px`;
            canvas.style.minWidth = "0";
            canvas.style.width = "100%";
            canvas.style.margin = "0 auto";
        } else {
            canvas.style.maxWidth = "";
            canvas.style.minWidth = "";
            canvas.style.width = "";
            canvas.style.margin = "";
        }

        canvas.style.gridTemplateColumns = `64px ${d.columns.map(c => designerTrackCssSize(c, true)).join(" ")}`;
        canvas.style.gridTemplateRows = `30px ${d.rows.map(r => designerTrackCssSize(r, false)).join(" ")}`;

        const corner = document.createElement("div");
        corner.className = "form-sheet-corner";
        corner.textContent = `${d.rows.length}×${d.columns.length}`;
        corner.title = "Clear selected track";
        corner.addEventListener("click", () => {
            this.ctrl.editorState.activeTrack = null;
            this.renderTrackBar();
            this.renderGridCanvas();
        });
        canvas.appendChild(corner);

        d.columns.forEach((col, cIdx) => {
            const hdr = document.createElement("div");
            hdr.className = "form-sheet-col-header";
            if (this.ctrl.editorState.activeTrack?.kind === "COL" && this.ctrl.editorState.activeTrack.index === cIdx) {
                hdr.classList.add("is-active-track");
            }
            hdr.style.gridRow = "1";
            hdr.style.gridColumn = String(cIdx + 2);
            hdr.dataset.colHeader = String(cIdx);
            hdr.title = `Column ${columnLetters(cIdx)} (${formatTrackSize(col, true)}) — click to configure, drag right edge to resize`;

            const titleSpan = document.createElement("span");
            titleSpan.className = "form-sheet-track-title";
            titleSpan.textContent = col.label ? `${columnLetters(cIdx)} · ${col.label}` : columnLetters(cIdx);

            const sizeSpan = document.createElement("span");
            sizeSpan.className = "form-sheet-track-size";
            sizeSpan.textContent = formatTrackSize(col, true);

            hdr.appendChild(titleSpan);
            hdr.appendChild(sizeSpan);
            hdr.addEventListener("click", () => {
                this.ctrl.editorState.activeTrack = { kind: "COL", index: cIdx };
                this.renderTrackBar();
                this.renderGridCanvas();
            });

            const resizer = document.createElement("div");
            resizer.className = "form-sheet-col-resizer";
            resizer.dataset.colResizer = String(cIdx);
            if (col.resizable === false) {
                resizer.classList.add("is-locked");
                resizer.title = "Column resize locked";
            } else {
                resizer.title = "Drag to resize column width (double-click to reset to 1fr)";
                this.attachDesignerColumnResizer(resizer, hdr, sizeSpan, canvas, d, cIdx);
            }
            hdr.appendChild(resizer);
            canvas.appendChild(hdr);
        });

        d.rows.forEach((row, rIdx) => {
            const hdr = document.createElement("div");
            hdr.className = "form-sheet-row-header";
            if (this.ctrl.editorState.activeTrack?.kind === "ROW" && this.ctrl.editorState.activeTrack.index === rIdx) {
                hdr.classList.add("is-active-track");
            }
            hdr.style.gridRow = String(rIdx + 2);
            hdr.style.gridColumn = "1";
            hdr.dataset.rowHeader = String(rIdx);
            hdr.title = `Row ${rIdx + 1} (${formatTrackSize(row, false)}) — click to configure, drag bottom edge to resize`;

            const titleSpan = document.createElement("span");
            titleSpan.className = "form-sheet-track-title";
            titleSpan.textContent = String(rIdx + 1);

            const sizeSpan = document.createElement("span");
            sizeSpan.className = "form-sheet-track-size";
            sizeSpan.textContent = formatTrackSize(row, false);

            hdr.appendChild(titleSpan);
            hdr.appendChild(sizeSpan);
            hdr.addEventListener("click", () => {
                this.ctrl.editorState.activeTrack = { kind: "ROW", index: rIdx };
                this.renderTrackBar();
                this.renderGridCanvas();
            });

            const resizer = document.createElement("div");
            resizer.className = "form-sheet-row-resizer";
            resizer.dataset.rowResizer = String(rIdx);
            if (row.resizable === false) {
                resizer.classList.add("is-locked");
                resizer.title = "Row resize locked";
            } else {
                resizer.title = "Drag to resize row height (double-click to reset to auto)";
                this.attachDesignerRowResizer(resizer, hdr, sizeSpan, canvas, d, rIdx);
            }
            hdr.appendChild(resizer);
            canvas.appendChild(hdr);
        });

        const occupied = new Map();
        for (const cell of d.cells || []) {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            for (let r = cell.row; r < cell.row + rs; r++) {
                for (let c = cell.column; c < cell.column + cs; c++) {
                    occupied.set(`${r}:${c}`, cell);
                }
            }
        }

        const norm = this.getNormalizedSelection();

        for (let r = 0; r < d.rows.length; r++) {
            for (let c = 0; c < d.columns.length; c++) {
                const occ = occupied.get(`${r}:${c}`);
                if (occ && (occ.row !== r || occ.column !== c)) {
                    continue;
                }
                const cell = occ || { row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "EMPTY" };
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                const isMerged = rs > 1 || cs > 1;
                const inSelection = cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                    && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
                const isAnchor = this.ctrl.editorState.selectedRow === r && this.ctrl.editorState.selectedCol === c;

                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "form-design-cell";
                if (cell.contentKind === "WIDGET") btn.classList.add("is-widget");
                if (cell.contentKind === "SUBFORM") btn.classList.add("is-subform");
                if (isMerged) btn.classList.add("is-merged");
                if (inSelection) btn.classList.add("is-in-selection");
                if (isAnchor) btn.classList.add("is-selected");

                btn.style.gridRow = `${r + 2} / span ${rs}`;
                btn.style.gridColumn = `${c + 2} / span ${cs}`;
                btn.dataset.row = String(r);
                btn.dataset.col = String(c);
                btn.dataset.rowSpan = String(rs);
                btn.dataset.colSpan = String(cs);

                const refStart = formatCellRef(r, c);
                const refLabel = isMerged
                    ? `${refStart}:${formatCellRef(r + rs - 1, c + cs - 1)} (${rs}×${cs})`
                    : refStart;
                let kindLabel = `${refLabel} · EMPTY`;
                let badges = "";
                if (cell.contentKind === "WIDGET" && cell.widget) {
                    const w = cell.widget;
                    const wp = w.properties || {};
                    kindLabel = `${refLabel} · ${w.type}`;
                    const badgeParts = [];
                    if (w.required || wp.requiredWhen) badgeParts.push("*");
                    if (wp.formula) badgeParts.push("fx");
                    if (wp.visibleWhen || wp.readOnlyWhen || wp.requiredWhen) badgeParts.push("⚡");
                    if (w.type === "LOOKUP" || wp.autoLookup || wp.lookupDatasourceId) badgeParts.push("🔗");
                    if (w.type === "BUTTON" && String(wp.action || "").toUpperCase() === "RUN_UPDATE") {
                        badgeParts.push(wp.updateId ? `↻ ${wp.updateId}${wp.dryRun ? " (preview)" : ""}` : "RUN_UPDATE");
                    }
                    if (w.fieldName) badgeParts.push(w.fieldName);
                    if (badgeParts.length > 0) {
                        badges = `<span class="form-design-cell-badges">${escapeHtmlLocal(badgeParts.join(" · "))}</span>`;
                    }
                } else if (cell.contentKind === "SUBFORM" && cell.subform) {
                    const sf = cell.subform;
                    kindLabel = `${refLabel} · SUBFORM`;
                    badges = `<span class="form-design-cell-badges">${escapeHtmlLocal(`${sf.displayMode || "SINGLE"} · ${formatSubformRestrictionBadge(sf)}`)}</span>`;
                }

                const editBtnHtml = `<span class="form-cell-edit-btn" role="button" tabindex="-1" title="Edit cell properties" aria-label="Edit cell ${escapeHtmlLocal(refStart)} properties">✎</span>`;
                const dragHtml = cell.contentKind !== "EMPTY"
                    ? `<span class="form-cell-drag-handle" draggable="true" title="Drag to move or swap cell">⋮⋮</span>`
                    : "";
                const previewHtml = this.buildDesignerWidgetPreviewHtml(cell);
                btn.innerHTML = `<div class="form-design-cell-top"><span class="form-design-cell-kind">${escapeHtmlLocal(kindLabel)}</span><span class="form-design-cell-actions">${editBtnHtml}${dragHtml}</span></div><div class="form-design-cell-preview">${previewHtml}</div>${badges}`;

                const editBtn = btn.querySelector(".form-cell-edit-btn");
                if (editBtn) {
                    editBtn.addEventListener("mousedown", (e) => e.stopPropagation());
                    editBtn.addEventListener("click", (e) => {
                        e.stopPropagation();
                        this.setSingleSelection(r, c);
                        this.updateSelectionHighlightsInPlace(canvas);
                        this.updateSelectionToolbar();
                        this.ctrl.inspector.openInspector();
                    });
                }

                btn.addEventListener("dblclick", (e) => {
                    if (e.target instanceof Element && e.target.closest(".form-cell-drag-handle")) return;
                    e.preventDefault();
                    this.setSingleSelection(r, c);
                    this.updateSelectionHighlightsInPlace(canvas);
                    this.updateSelectionToolbar();
                    this.ctrl.inspector.openInspector();
                });

                const dragHandle = btn.querySelector(".form-cell-drag-handle");
                if (dragHandle) {
                    dragHandle.addEventListener("mousedown", (e) => e.stopPropagation());
                    dragHandle.addEventListener("dragstart", (evt) => {
                        evt.stopPropagation();
                        evt.dataTransfer?.setData("application/x-datasheet-form", JSON.stringify({ kind: "move-cell", fromRow: r, fromCol: c }));
                    });
                }

                btn.addEventListener("dragover", (evt) => {
                    if (evt.dataTransfer?.types?.includes("application/x-datasheet-form")) {
                        evt.preventDefault();
                        btn.classList.add("is-drop-target");
                    }
                });
                btn.addEventListener("dragleave", () => btn.classList.remove("is-drop-target"));
                btn.addEventListener("drop", (evt) => {
                    btn.classList.remove("is-drop-target");
                    const raw = evt.dataTransfer?.getData("application/x-datasheet-form");
                    if (!raw) return;
                    evt.preventDefault();
                    try {
                        const msg = JSON.parse(raw);
                        if (msg.kind === "palette-widget") {
                            this.placePaletteWidgetAt(r, c, msg.widgetType);
                        } else if (msg.kind === "palette-field") {
                            this.placeBoundFieldAt(r, c, msg.columnName);
                        } else if (msg.kind === "move-cell") {
                            this.moveOrSwapCell(msg.fromRow, msg.fromCol, r, c);
                        }
                    } catch {
                        // ignore invalid drag payload
                    }
                });

                btn.addEventListener("mousedown", (e) => {
                    if (e.button !== 0) return;
                    if (e.shiftKey && this.ctrl.editorState.selection) {
                        this.ctrl.editorState.selection.focusRow = r;
                        this.ctrl.editorState.selection.focusCol = c;
                        const nextNorm = this.getNormalizedSelection();
                        this.ctrl.editorState.selectedRow = nextNorm.minRow;
                        this.ctrl.editorState.selectedCol = nextNorm.minCol;
                        this.updateSelectionHighlightsInPlace(canvas);
                        this.updateSelectionToolbar();
                        this.ctrl.inspector.renderCellInspector();
                        this.ctrl.inspector.syncInspectorDrawerState();
                        return;
                    }
                    this.ctrl.editorState.selection = { anchorRow: r, anchorCol: c, focusRow: r, focusCol: c };
                    this.ctrl.editorState.selectedRow = r;
                    this.ctrl.editorState.selectedCol = c;
                    this.updateSelectionHighlightsInPlace(canvas);
                    this.updateSelectionToolbar();

                    const onMove = (moveEvt) => {
                        const target = document.elementFromPoint(moveEvt.clientX, moveEvt.clientY)?.closest(".form-design-cell");
                        if (!target || !canvas.contains(target)) return;
                        const tr = Number(target.getAttribute("data-row"));
                        const tc = Number(target.getAttribute("data-col"));
                        if (!Number.isNaN(tr) && !Number.isNaN(tc)) {
                            this.ctrl.editorState.selection.focusRow = tr;
                            this.ctrl.editorState.selection.focusCol = tc;
                            this.updateSelectionHighlightsInPlace(canvas);
                            this.updateSelectionToolbar();
                        }
                    };
                    const onUp = () => {
                        document.removeEventListener("mousemove", onMove);
                        document.removeEventListener("mouseup", onUp);
                        const finalNorm = this.getNormalizedSelection();
                        this.ctrl.editorState.selectedRow = finalNorm.minRow;
                        this.ctrl.editorState.selectedCol = finalNorm.minCol;
                        this.updateSelectionHighlightsInPlace(canvas);
                        this.updateSelectionToolbar();
                        this.ctrl.inspector.renderCellInspector();
                        this.ctrl.inspector.syncInspectorDrawerState();
                    };
                    document.addEventListener("mousemove", onMove);
                    document.addEventListener("mouseup", onUp);
                });

                canvas.appendChild(btn);
            }
        }
    }

    moveOrSwapCell(fromR, fromC, toR, toC) {
        if (fromR === toR && fromC === toC) return;
        const d = this.ctrl.editorState.draft;
        const src = (d.cells || []).find(cell => cell.row === fromR && cell.column === fromC);
        if (!src || src.contentKind === "EMPTY") return;
        const dst = (d.cells || []).find(cell => cell.row === toR && cell.column === toC);

        if (!dst || dst.contentKind === "EMPTY") {
            const rs = Math.max(1, Number(src.rowSpan || 1));
            const cs = Math.max(1, Number(src.colSpan || 1));
            if (toR + rs > d.rows.length || toC + cs > d.columns.length) {
                this.ctrl.designerEditor.setEditorError("Moved cell span exceeds grid bounds.");
                return;
            }
            for (const other of d.cells || []) {
                if (other === src) continue;
                const ors = Math.max(1, Number(other.rowSpan || 1));
                const ocs = Math.max(1, Number(other.colSpan || 1));
                if (toR < other.row + ors && toR + rs > other.row && toC < other.column + ocs && toC + cs > other.column) {
                    this.ctrl.designerEditor.setEditorError(`Cannot move cell onto occupied range at (${other.row}, ${other.column}).`);
                    return;
                }
            }
            this.ctrl.designerEditor.setEditorError(null);
            this.ctrl.designerEditor.pushUndoSnapshot();
            src.row = toR;
            src.column = toC;
        } else {
            const sRs = Math.max(1, Number(src.rowSpan || 1));
            const sCs = Math.max(1, Number(src.colSpan || 1));
            const dRs = Math.max(1, Number(dst.rowSpan || 1));
            const dCs = Math.max(1, Number(dst.colSpan || 1));
            if (sRs !== 1 || sCs !== 1 || dRs !== 1 || dCs !== 1) {
                this.ctrl.designerEditor.setEditorError("Only 1×1 cells can be swapped directly.");
                return;
            }
            this.ctrl.designerEditor.setEditorError(null);
            this.ctrl.designerEditor.pushUndoSnapshot();
            src.row = toR;
            src.column = toC;
            dst.row = fromR;
            dst.column = fromC;
        }
        this.setSingleSelection(toR, toC);
        this.renderDesigner();
    }

    updateSelectionHighlightsInPlace(canvas) {
        const norm = this.getNormalizedSelection();
        canvas.querySelectorAll(".form-design-cell").forEach((el) => {
            const r = Number(el.getAttribute("data-row"));
            const c = Number(el.getAttribute("data-col"));
            const rs = Math.max(1, Number(el.getAttribute("data-row-span") || 1));
            const cs = Math.max(1, Number(el.getAttribute("data-col-span") || 1));
            const inSel = r <= norm.maxRow && (r + rs - 1) >= norm.minRow
                && c <= norm.maxCol && (c + cs - 1) >= norm.minCol;
            const isAnchor = r === norm.minRow && c === norm.minCol;
            el.classList.toggle("is-in-selection", inSel);
            el.classList.toggle("is-selected", isAnchor);
        });
    }

    attachDesignerColumnResizer(handleEl, headerEl, sizeSpan, canvas, draft, colIdx) {
        handleEl.addEventListener("dblclick", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const track = draft.columns[colIdx];
            if (!track || track.resizable === false) return;
            this.ctrl.designerEditor.pushUndoSnapshot();
            track.width = 1;
            track.unit = "FR";
            this.renderDesigner();
        });
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const track = draft.columns[colIdx];
            if (!track || track.resizable === false) return;
            this.ctrl.designerEditor.pushUndoSnapshot();
            const startX = e.clientX;
            const startWidth = Math.max(48, Math.round(headerEl.getBoundingClientRect().width));
            handleEl.classList.add("is-resizing");

            const onMove = (moveEvt) => {
                const delta = moveEvt.clientX - startX;
                let nextW = Math.max(48, Math.round(startWidth + delta));
                if (track.minWidth != null) nextW = Math.max(track.minWidth, nextW);
                if (track.maxWidth != null) nextW = Math.min(track.maxWidth, nextW);
                track.width = nextW;
                track.unit = "PX";
                canvas.style.gridTemplateColumns = `64px ${draft.columns.map(c => designerTrackCssSize(c, true)).join(" ")}`;
                sizeSpan.textContent = `${nextW}px`;
            };
            const onUp = () => {
                document.removeEventListener("mousemove", onMove);
                document.removeEventListener("mouseup", onUp);
                handleEl.classList.remove("is-resizing");
                this.renderTrackBar();
            };
            document.addEventListener("mousemove", onMove);
            document.addEventListener("mouseup", onUp);
        });
    }

    attachDesignerRowResizer(handleEl, headerEl, sizeSpan, canvas, draft, rowIdx) {
        handleEl.addEventListener("dblclick", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const track = draft.rows[rowIdx];
            if (!track || track.resizable === false) return;
            this.ctrl.designerEditor.pushUndoSnapshot();
            track.height = null;
            track.unit = "AUTO";
            this.renderDesigner();
        });
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const track = draft.rows[rowIdx];
            if (!track || track.resizable === false) return;
            this.ctrl.designerEditor.pushUndoSnapshot();
            const startY = e.clientY;
            const startHeight = Math.max(32, Math.round(headerEl.getBoundingClientRect().height));
            handleEl.classList.add("is-resizing");

            const onMove = (moveEvt) => {
                const delta = moveEvt.clientY - startY;
                let nextH = Math.max(32, Math.round(startHeight + delta));
                if (track.minHeight != null) nextH = Math.max(track.minHeight, nextH);
                if (track.maxHeight != null) nextH = Math.min(track.maxHeight, nextH);
                track.height = nextH;
                track.unit = "PX";
                canvas.style.gridTemplateRows = `30px ${draft.rows.map(r => designerTrackCssSize(r, false)).join(" ")}`;
                sizeSpan.textContent = `${nextH}px`;
            };
            const onUp = () => {
                document.removeEventListener("mousemove", onMove);
                document.removeEventListener("mouseup", onUp);
                handleEl.classList.remove("is-resizing");
                this.renderTrackBar();
            };
            document.addEventListener("mousemove", onMove);
            document.addEventListener("mouseup", onUp);
        });
    }
}
