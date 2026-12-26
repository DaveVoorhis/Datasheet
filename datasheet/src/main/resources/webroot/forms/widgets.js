import {
    evaluateFormExpression,
    evaluateFormCondition,
    interpolateFormTemplate,
    formatDisplayValue,
    normalizeDateInputValue
} from "../form-expr.js";
import {
    escapeHtmlLocal,
    trackCssSize,
    defaultColumnTrack,
    defaultRowTrack,
    generateUuidV4,
    getBadgeColorVariant,
    isCssColorValue,
    hexColorToRgba,
    findColumnSchema,
    isViewDatasource,
    isMultiLineText,
    formatMultiLinePreview,
    getEffectiveFieldLookup
} from "./helpers.js";

/**
 * @typedef {import('../forms-ui.js').FormsController} FormsController
 */

export class FormWidgets {
    /**
     * @param {FormsController} ctrl
     */
    constructor(ctrl) {
        /** @type {FormsController} */
        this.ctrl = ctrl;
        /** @type {(() => void)|null} */
        this._activeLookupPopoverCleanup = null;
        /** @type {HTMLElement|null} */
        this._activeLookupPopoverAnchor = null;
    }

    closeLookupPopover() {
        if (typeof this._activeLookupPopoverCleanup === "function") {
            this._activeLookupPopoverCleanup();
        }
        this._activeLookupPopoverCleanup = null;
        this._activeLookupPopoverAnchor = null;
    }

    buildFormGridElement(form, ctx) {
        const gridEl = document.createElement("div");
        gridEl.className = "form-grid-surface";

        const cols = Array.isArray(form.columns) && form.columns.length > 0 ? form.columns : [defaultColumnTrack()];
        const rows = Array.isArray(form.rows) && form.rows.length > 0 ? form.rows : [defaultRowTrack()];

        gridEl.style.gridTemplateColumns = cols.map(c => trackCssSize(c, true)).join(" ");
        gridEl.style.gridTemplateRows = rows.map(r => trackCssSize(r, false)).join(" ");

        /** @type {Record<string, any>} */
        const formProps = form.properties || {};
        if (formProps["gapPx"] != null) {
            gridEl.style.gap = `${Number(formProps["gapPx"])}px`;
        }

        if (!Array.isArray(ctx.widgetBindings)) {
            ctx.widgetBindings = [];
        }

        const occupied = new Map();
        for (const cell of form.cells || []) {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            for (let r = cell.row; r < cell.row + rs; r++) {
                for (let c = cell.column; c < cell.column + cs; c++) {
                    occupied.set(`${r}:${c}`, cell);
                }
            }
        }

        for (let r = 0; r < rows.length; r++) {
            for (let c = 0; c < cols.length; c++) {
                const occ = occupied.get(`${r}:${c}`);
                if (occ && (occ.row !== r || occ.column !== c)) {
                    continue;
                }
                const cell = occ || { row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "EMPTY" };
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));

                const cellEl = document.createElement("div");
                cellEl.className = "form-grid-cell";
                cellEl.style.gridRow = `${r + 1} / span ${rs}`;
                cellEl.style.gridColumn = `${c + 1} / span ${cs}`;
                cellEl.dataset.row = String(r);
                cellEl.dataset.col = String(c);

                if (cell.contentKind === "WIDGET" && cell.widget) {
                    cellEl.classList.add("is-widget");
                    cellEl.dataset.widgetCell = "true";
                    cellEl.appendChild(this.renderWidgetControl(cell.widget, ctx, cellEl));
                } else if (cell.contentKind === "SUBFORM" && cell.subform) {
                    cellEl.classList.add("is-subform");
                    cellEl.appendChild(this.ctrl.subforms.renderSubformCell(cell.subform, ctx));
                } else {
                    cellEl.classList.add("is-empty");
                }

                if (ctx.allowTrackResize) {
                    const colTrack = cols[c + cs - 1];
                    if (r === 0 && c + cs - 1 < cols.length && colTrack && colTrack.resizable !== false) {
                        const colHandle = document.createElement("div");
                        colHandle.className = "form-track-col-resizer";
                        colHandle.title = `Drag to resize column ${c + cs - 1}`;
                        this.attachColumnResizer(colHandle, gridEl, form, c + cs - 1);
                        cellEl.appendChild(colHandle);
                    }
                    const rowTrack = rows[r + rs - 1];
                    if (c === 0 && r + rs - 1 < rows.length && rowTrack && rowTrack.resizable !== false) {
                        const rowHandle = document.createElement("div");
                        rowHandle.className = "form-track-row-resizer";
                        rowHandle.title = `Drag to resize row ${r + rs - 1}`;
                        this.attachRowResizer(rowHandle, gridEl, form, r + rs - 1);
                        cellEl.appendChild(rowHandle);
                    }
                }

                gridEl.appendChild(cellEl);
            }
        }

        this.updateDynamicFormState(ctx);
        return gridEl;
    }

    updateDynamicFormState(ctx) {
        if (!ctx || !Array.isArray(ctx.widgetBindings)) return;
        const exprCtx = {
            values: ctx.values || {},
            subforms: ctx.subformData || this.ctrl.runtimeState.subformData || {},
            isNewRecord: Boolean(ctx.isNewRecord),
            recordIndex: Number(ctx.recordIndex ?? 0),
            recordCount: Number(ctx.recordCount ?? 0)
        };

        for (const binding of ctx.widgetBindings) {
            const { widget, cellEl, wrapEl, controlEls, labelEl, displayEl, progressFill, progressText } = binding;
            const props = widget.properties || {};
            const patches = this.ctrl.runtimeState.widgetStatePatches || {};
            const patch = (widget.widgetId && patches[String(widget.widgetId).toLowerCase()])
                || (widget.fieldName && patches[String(widget.fieldName).toLowerCase()])
                || null;

            // 1. Visibility
            const baseVisible = patch?.visible !== undefined && patch?.visible !== null
                ? Boolean(patch.visible)
                : widget.visible !== false;
            const condVisible = props.visibleWhen ? evaluateFormCondition(props.visibleWhen, exprCtx) : true;
            const effectiveVisible = baseVisible && condVisible;
            if (cellEl) {
                cellEl.classList.toggle("is-conditionally-hidden", !effectiveVisible);
            }
            if (wrapEl) {
                wrapEl.style.display = effectiveVisible ? "" : "none";
            }

            // 2. Conditional Read-Only
            const condReadOnly = props.readOnlyWhen ? evaluateFormCondition(props.readOnlyWhen, exprCtx) : false;
            const effectiveReadOnly = Boolean(
                ctx.readOnly
                || (patch?.readOnly !== undefined && patch?.readOnly !== null ? patch.readOnly : widget.readOnly)
                || condReadOnly
            );
            const effectiveDisabled = Boolean(
                patch?.disabled !== undefined && patch?.disabled !== null ? patch.disabled : widget.disabled
            );
            for (const ctrl of controlEls || []) {
                if (!ctrl) continue;
                const tag = ctrl.tagName;
                if (tag === "SELECT" || ctrl.type === "checkbox" || ctrl.type === "radio" || ctrl.type === "range") {
                    ctrl.disabled = effectiveDisabled || effectiveReadOnly;
                } else if (tag === "BUTTON" && ctrl.classList.contains("form-rating-star")) {
                    ctrl.disabled = effectiveDisabled || effectiveReadOnly;
                } else if (tag === "BUTTON") {
                    ctrl.disabled = effectiveDisabled || Boolean(binding.blockedByReadOnly);
                } else if ("readOnly" in ctrl) {
                    ctrl.readOnly = effectiveReadOnly || ctrl.classList.contains("is-multiline");
                    ctrl.disabled = effectiveDisabled;
                }
                if (patch?.placeholder != null && "placeholder" in ctrl) {
                    ctrl.placeholder = String(patch.placeholder);
                }
            }

            // 3. Conditional Required & Dynamic Patch Metadata
            const condRequired = props.requiredWhen ? evaluateFormCondition(props.requiredWhen, exprCtx) : false;
            const effectiveRequired = Boolean(
                (patch?.required !== undefined && patch?.required !== null ? patch.required : widget.required)
                || condRequired
            );
            for (const ctrl of controlEls || []) {
                if (ctrl && "required" in ctrl) {
                    ctrl.required = effectiveRequired;
                }
            }
            if (labelEl && patch?.label != null) {
                const textNode = Array.from(labelEl.childNodes).find(n => n.nodeType === Node.TEXT_NODE);
                if (textNode) textNode.textContent = String(patch.label);
                else labelEl.textContent = String(patch.label);
            }
            if (binding.buttonEl) {
                binding.buttonEl.textContent = patch?.label != null
                    ? String(patch.label)
                    : (binding.baseLabel ?? binding.buttonEl.textContent);
            }
            if (wrapEl && patch?.tooltip != null) {
                wrapEl.title = String(patch.tooltip);
            }
            const styleTarget = binding.buttonEl || wrapEl;
            if (styleTarget) {
                for (const prevKey of binding._appliedPatchStyleKeys || []) {
                    styleTarget.style[prevKey] = "";
                }
                binding._appliedPatchStyleKeys = [];
                if (patch?.style && typeof patch.style === "object") {
                    for (const [sk, sv] of Object.entries(patch.style)) {
                        styleTarget.style[sk] = sv;
                        binding._appliedPatchStyleKeys.push(sk);
                    }
                }
            }
            if (patch?.options && Array.isArray(patch.options)) {
                const sel = (controlEls || []).find(el => el && el.tagName === "SELECT");
                if (sel) {
                    const currentVal = widget.fieldName ? exprCtx.values[widget.fieldName] : null;
                    sel.innerHTML = "";
                    const blank = document.createElement("option");
                    blank.value = "";
                    blank.textContent = widget.placeholder || "— Select —";
                    sel.appendChild(blank);
                    for (const o of patch.options) {
                        const opt = document.createElement("option");
                        opt.value = o.value == null ? "" : String(o.value);
                        opt.textContent = o.label || opt.value;
                        if (currentVal != null && String(currentVal) === opt.value) opt.selected = true;
                        sel.appendChild(opt);
                    }
                }
            }
            if (labelEl) {
                let star = labelEl.querySelector(".view-param-req-star");
                if (effectiveRequired && !star) {
                    star = document.createElement("span");
                    star.className = "view-param-req-star";
                    star.textContent = "*";
                    labelEl.appendChild(star);
                } else if (!effectiveRequired && star) {
                    star.remove();
                }
            }

            // 4. Reactive Widget Display Values
            const type = String(widget.type || "").toUpperCase();
            if (type === "COMPUTED" && displayEl) {
                let val = props.formula
                    ? evaluateFormExpression(props.formula, exprCtx)
                    : { ok: true, value: widget.fieldName ? exprCtx.values[widget.fieldName] : widget.defaultValue };
                if (!val.ok) {
                    displayEl.textContent = `#ERR: ${val.error || "Formula error"}`;
                    displayEl.classList.add("is-formula-error");
                } else {
                    displayEl.classList.remove("is-formula-error");
                    displayEl.textContent = formatDisplayValue(val.value, props);
                }
            } else if (type === "PROGRESS" && progressFill) {
                const minVal = props.min != null ? Number(props.min) : 0;
                const maxVal = props.max != null ? Number(props.max) : 100;
                let rawVal;
                if (props.formula) {
                    const res = evaluateFormExpression(props.formula, exprCtx);
                    rawVal = res.ok ? Number(res.value ?? 0) : 0;
                } else if (widget.fieldName) {
                    rawVal = Number(exprCtx.values[widget.fieldName] ?? 0);
                } else {
                    rawVal = Number(widget.defaultValue ?? 0);
                }
                const span = maxVal - minVal;
                const pct = Number.isFinite(rawVal) && span > 0
                    ? Math.max(0, Math.min(100, ((rawVal - minVal) / span) * 100))
                    : 0;
                progressFill.style.width = `${pct.toFixed(1)}%`;
                if (progressText) {
                    progressText.textContent = props.format
                        ? formatDisplayValue(rawVal, props)
                        : `${Math.round(pct)}%`;
                }
            } else if (type === "BADGE" && displayEl) {
                const rawVal = props.template
                    ? interpolateFormTemplate(props.template, exprCtx)
                    : (props.formula
                        ? evaluateFormExpression(props.formula, exprCtx).value
                        : (widget.fieldName ? exprCtx.values[widget.fieldName] : widget.defaultValue));
                const text = rawVal == null || String(rawVal).trim() === "" ? (props.emptyText ?? "—") : String(rawVal);
                displayEl.textContent = text;
                const variant = getBadgeColorVariant(text, props.colorMap);
                if (isCssColorValue(variant)) {
                    displayEl.className = "form-widget-badge is-custom-color";
                    const bg = hexColorToRgba(variant, 0.16);
                    const bd = hexColorToRgba(variant, 0.5);
                    displayEl.style.backgroundColor = bg || `color-mix(in srgb, ${variant} 16%, transparent)`;
                    displayEl.style.borderColor = bd || `color-mix(in srgb, ${variant} 50%, transparent)`;
                    displayEl.style.color = variant;
                } else {
                    displayEl.style.backgroundColor = "";
                    displayEl.style.borderColor = "";
                    displayEl.style.color = "";
                    displayEl.className = `form-widget-badge is-${variant}`;
                }
            } else if (type === "LABEL" && displayEl) {
                const raw = widget.fieldName && exprCtx.values[widget.fieldName] != null
                    ? String(exprCtx.values[widget.fieldName])
                    : (props.text ?? widget.label ?? "");
                displayEl.textContent = interpolateFormTemplate(raw, exprCtx);
            } else if (type === "IMAGE" && displayEl) {
                const srcRaw = widget.fieldName && exprCtx.values[widget.fieldName]
                    ? String(exprCtx.values[widget.fieldName])
                    : (props.src || "");
                const resolvedSrc = interpolateFormTemplate(srcRaw, exprCtx);
                if (displayEl.getAttribute("src") !== resolvedSrc) {
                    displayEl.setAttribute("src", resolvedSrc);
                }
            }
        }
    }

    attachColumnResizer(handleEl, gridEl, form, colIdx) {
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const parentEl = handleEl.parentElement;
            if (!parentEl) return;
            const cellRect = parentEl.getBoundingClientRect();
            const startX = e.clientX;
            const startWidth = Math.max(40, cellRect.width);
            const track = form.columns[colIdx];
            handleEl.classList.add("is-resizing");

            const onMove = (moveEvt) => {
                const delta = moveEvt.clientX - startX;
                let nextW = Math.max(40, Math.round(startWidth + delta));
                if (track.minWidth != null) nextW = Math.max(track.minWidth, nextW);
                if (track.maxWidth != null) nextW = Math.min(track.maxWidth, nextW);
                track.width = nextW;
                track.unit = "PX";
                gridEl.style.gridTemplateColumns = form.columns.map(c => trackCssSize(c, true)).join(" ");
            };

            const onUp = () => {
                document.removeEventListener("mousemove", onMove);
                document.removeEventListener("mouseup", onUp);
                handleEl.classList.remove("is-resizing");
                void this.persistTrackResize(form);
            };

            document.addEventListener("mousemove", onMove);
            document.addEventListener("mouseup", onUp);
        });
    }

    attachRowResizer(handleEl, gridEl, form, rowIdx) {
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const parentEl = handleEl.parentElement;
            if (!parentEl) return;
            const cellRect = parentEl.getBoundingClientRect();
            const startY = e.clientY;
            const startHeight = Math.max(28, cellRect.height);
            const track = form.rows[rowIdx];
            handleEl.classList.add("is-resizing");

            const onMove = (moveEvt) => {
                const delta = moveEvt.clientY - startY;
                let nextH = Math.max(28, Math.round(startHeight + delta));
                if (track.minHeight != null) nextH = Math.max(track.minHeight, nextH);
                if (track.maxHeight != null) nextH = Math.min(track.maxHeight, nextH);
                track.height = nextH;
                track.unit = "PX";
                gridEl.style.gridTemplateRows = form.rows.map(r => trackCssSize(r, false)).join(" ");
            };

            const onUp = () => {
                document.removeEventListener("mousemove", onMove);
                document.removeEventListener("mouseup", onUp);
                handleEl.classList.remove("is-resizing");
                void this.persistTrackResize(form);
            };

            document.addEventListener("mousemove", onMove);
            document.addEventListener("mouseup", onUp);
        });
    }

    async persistTrackResize(form) {
        if (this.ctrl.isAppMode?.()) return;
        const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}`, {
            method: "PUT",
            body: JSON.stringify(form),
            actionLabel: `Resize tracks in form ${form.id}`,
            isMutation: true
        });
        if (res.ok) {
            await this.ctrl.deps.loadSiteInfo({ autoOpenDefault: false });
        }
    }

    /** @returns {HTMLElement} */

    renderWidgetControl(widget, ctx, cellEl = null) {
        const wrap = document.createElement("div");
        wrap.className = "form-widget-wrap";
        if (widget.widgetId) wrap.dataset.widgetId = widget.widgetId;
        if (widget.fieldName) wrap.dataset.fieldName = widget.fieldName;
        if (widget.visible === false) {
            wrap.style.display = "none";
        }
        if (widget.tooltip) {
            wrap.title = widget.tooltip;
        }
        if (widget.alignment) {
            const hMap = { LEFT: "flex-start", CENTER: "center", RIGHT: "flex-end", STRETCH: "stretch" };
            const vMap = { TOP: "flex-start", MIDDLE: "center", BOTTOM: "flex-end", STRETCH: "stretch" };
            wrap.style.alignItems = hMap[widget.alignment.horizontal] || "stretch";
            wrap.style.justifyContent = vMap[widget.alignment.vertical] || "center";
        }

        const type = String(widget.type || "TEXT_INPUT").toUpperCase();
        const field = widget.fieldName;
        const currentVal = field ? ctx.values[field] : widget.defaultValue;
        const isReadOnly = Boolean(ctx.readOnly || widget.readOnly);
        const isDisabled = Boolean(widget.disabled);
        const widgetProps = widget.properties || {};
        const binding = { widget, cellEl, wrapEl: wrap, controlEls: [], labelEl: null, displayEl: null, progressFill: null, progressText: null };
        ctx.widgetBindings?.push(binding);

        if (type === "LABEL") {
            const lbl = document.createElement("div");
            const styleVariant = String(widgetProps.style || "").toLowerCase();
            lbl.className = styleVariant
                ? `form-widget-static-label form-widget-heading-${styleVariant}`
                : "form-widget-static-label";
            lbl.textContent = widgetProps.text ?? widget.label ?? "";
            if (widgetProps.color) {
                lbl.style.color = String(widgetProps.color);
            }
            if (widgetProps.fontWeight != null && widgetProps.fontWeight !== "") {
                lbl.style.fontWeight = String(widgetProps.fontWeight);
            }
            if (widgetProps.fontSize != null && widgetProps.fontSize !== "") {
                lbl.style.fontSize = typeof widgetProps.fontSize === "number"
                    ? `${widgetProps.fontSize}px`
                    : String(widgetProps.fontSize);
            }
            binding.displayEl = lbl;
            wrap.appendChild(lbl);
            return wrap;
        }
        if (type === "DIVIDER") {
            if (widget.label) {
                const divRow = document.createElement("div");
                divRow.className = "form-widget-divider-labeled";
                divRow.innerHTML = `<span>${escapeHtmlLocal(widget.label)}</span>`;
                wrap.appendChild(divRow);
            } else {
                const hr = document.createElement("hr");
                hr.className = "form-widget-divider";
                wrap.appendChild(hr);
            }
            return wrap;
        }
        if (type === "IMAGE") {
            if (widget.label && !widgetProps.hideLabel) {
                const l = this.makeWidgetLabel(widget);
                binding.labelEl = l;
                wrap.appendChild(l);
            }
            const img = document.createElement("img");
            img.className = "form-widget-image";
            img.src = (field && currentVal ? String(currentVal) : widgetProps.src) || "";
            img.alt = widgetProps.alt || widget.label || "Image";
            if (widgetProps.maxHeight) img.style.maxHeight = `${Number(widgetProps.maxHeight)}px`;
            binding.displayEl = img;
            wrap.appendChild(img);
            return wrap;
        }
        if (type === "BUTTON") {
            const btn = document.createElement("button");
            btn.type = "button";
            const variant = widgetProps["variant"];
            btn.className = variant === "danger"
                ? "btn btn-danger"
                : (variant === "secondary" ? "btn btn-secondary" : "btn btn-primary");
            btn.textContent = widget.label || widgetProps.text || "Action";
            const btnAction = String(widgetProps.action || "SUBMIT").toUpperCase();
            const appReadOnly = Boolean(this.ctrl.isAppReadOnly?.());
            const epMethod = String(widgetProps.endpointCall?.method || widgetProps.httpMethod || "GET").toUpperCase();
            const blockedByReadOnly = (Boolean(ctx.readOnly)
                && (btnAction === "SUBMIT" || btnAction === "SAVE" || btnAction === "DELETE"
                    || btnAction === "NEW" || btnAction === "DUPLICATE"
                    || btnAction === "CODE_BEHIND" || btnAction === "SET_FIELDS"))
                || (appReadOnly && btnAction === "RESET")
                || (appReadOnly && btnAction === "RUN_UPDATE" && !Boolean(widgetProps.dryRun))
                || (appReadOnly && btnAction === "CALL_ENDPOINT" && epMethod !== "GET" && epMethod !== "HEAD");
            btn.disabled = isDisabled || blockedByReadOnly;
            binding.buttonEl = btn;
            binding.baseLabel = btn.textContent;
            binding.blockedByReadOnly = blockedByReadOnly;
            binding.controlEls.push(btn);
            btn.addEventListener("click", () => {
                ctx.onAction({
                    action: widgetProps.action || "SUBMIT",
                    widget,
                    ctxValues: ctx.values,
                    ctxParentValues: ctx.parentValues
                });
            });
            wrap.appendChild(btn);
            return wrap;
        }
        if (type === "CHECKBOX" || type === "TOGGLE") {
            const row = document.createElement("label");
            row.className = "form-widget-check-row";
            const input = document.createElement("input");
            input.type = "checkbox";
            if (type === "TOGGLE") {
                input.className = "form-widget-toggle-switch";
            }
            input.checked = currentVal === true || String(currentVal).toLowerCase() === "true" || currentVal === 1 || currentVal === "1";
            input.disabled = isDisabled || isReadOnly;
            input.addEventListener("change", () => {
                if (field) {
                    ctx.onFieldChange(field, input.checked);
                    ctx.onFieldCommit?.(field, input.checked, widget);
                }
            });
            binding.controlEls.push(input);
            const span = document.createElement("span");
            span.textContent = widget.label || field || "";
            row.appendChild(input);
            row.appendChild(span);
            wrap.appendChild(row);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if ((widget.label || field) && !widgetProps.hideLabel) {
            const lblEl = this.makeWidgetLabel(widget);
            binding.labelEl = lblEl;
            wrap.appendChild(lblEl);
        }

        if (type === "COMPUTED") {
            const box = document.createElement("div");
            box.className = "form-widget-computed";
            if (field) box.dataset.computedField = field;
            binding.displayEl = box;
            wrap.appendChild(box);
            return wrap;
        }

        if (type === "BADGE") {
            const pill = document.createElement("span");
            pill.className = "form-widget-badge is-muted";
            binding.displayEl = pill;
            wrap.appendChild(pill);
            return wrap;
        }

        if (type === "PROGRESS") {
            const progWrap = document.createElement("div");
            progWrap.className = "form-widget-progress-wrap";
            const track = document.createElement("div");
            track.className = "form-widget-progress-track";
            const fill = document.createElement("div");
            fill.className = "form-widget-progress-fill";
            track.appendChild(fill);
            const txt = document.createElement("span");
            txt.className = "form-widget-progress-text";
            progWrap.appendChild(track);
            progWrap.appendChild(txt);
            binding.progressFill = fill;
            binding.progressText = txt;
            wrap.appendChild(progWrap);
            return wrap;
        }

        if (type === "SLIDER") {
            const minVal = widget.validation?.min ?? widgetProps.min ?? 0;
            const maxVal = widget.validation?.max ?? widgetProps.max ?? 100;
            const stepVal = widget.validation?.step ?? widgetProps.step ?? 1;
            const row = document.createElement("div");
            row.className = "form-widget-slider-row";
            const slider = document.createElement("input");
            slider.type = "range";
            slider.className = "form-widget-slider";
            slider.min = String(minVal);
            slider.max = String(maxVal);
            slider.step = String(stepVal);
            const numVal = currentVal != null && currentVal !== "" ? Number(currentVal) : Number(minVal);
            slider.value = String(Number.isFinite(numVal) ? numVal : minVal);
            slider.disabled = isDisabled || isReadOnly;
            const valBadge = document.createElement("span");
            valBadge.className = "form-widget-slider-val";
            valBadge.textContent = formatDisplayValue(slider.value, widgetProps);
            slider.addEventListener("input", () => {
                const n = Number(slider.value);
                valBadge.textContent = formatDisplayValue(n, widgetProps);
                if (field) ctx.onFieldChange(field, n);
            });
            slider.addEventListener("change", () => {
                const n = Number(slider.value);
                if (field) ctx.onFieldCommit?.(field, n, widget);
            });
            binding.controlEls.push(slider);
            row.appendChild(slider);
            row.appendChild(valBadge);
            wrap.appendChild(row);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "RATING") {
            const maxStars = Math.max(1, Math.min(10, Number(widgetProps.maxStars || 5)));
            let ratingVal = currentVal != null && currentVal !== "" ? Number(currentVal) : 0;
            const row = document.createElement("div");
            row.className = "form-widget-rating-row";
            row.setAttribute("role", "radiogroup");
            row.setAttribute("aria-label", widget.label || field || "Rating");
            const starBtns = [];
            const repaintStars = () => {
                starBtns.forEach((b, i) => {
                    const active = i + 1 <= ratingVal;
                    b.classList.toggle("is-active", active);
                    b.textContent = active ? "★" : "☆";
                });
            };
            for (let i = 1; i <= maxStars; i++) {
                const starBtn = document.createElement("button");
                starBtn.type = "button";
                starBtn.className = "form-rating-star";
                starBtn.dataset.ratingValue = String(i);
                starBtn.title = `${i} of ${maxStars}`;
                starBtn.disabled = isDisabled || isReadOnly;
                starBtn.addEventListener("click", () => {
                    ratingVal = ratingVal === i ? 0 : i;
                    repaintStars();
                    if (field) {
                        ctx.onFieldChange(field, ratingVal);
                        ctx.onFieldCommit?.(field, ratingVal, widget);
                    }
                });
                starBtns.push(starBtn);
                binding.controlEls.push(starBtn);
                row.appendChild(starBtn);
            }
            repaintStars();
            wrap.appendChild(row);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "TEXT_AREA") {
            const ta = document.createElement("textarea");
            ta.className = "form-widget-textarea";
            ta.rows = Number(widgetProps.rows || 3);
            ta.value = currentVal == null ? "" : String(currentVal);
            if (widget.placeholder) ta.placeholder = widget.placeholder;
            if (widget.validation?.maxLength != null) ta.maxLength = Number(widget.validation.maxLength);
            ta.readOnly = isReadOnly;
            ta.disabled = isDisabled;
            ta.required = Boolean(widget.required);
            ta.setAttribute("aria-label", widget.label || field || "Text area");
            ta.addEventListener("input", () => {
                if (field) ctx.onFieldChange(field, ta.value);
            });
            ta.addEventListener("change", () => {
                if (field) ctx.onFieldCommit?.(field, ta.value, widget);
            });
            binding.controlEls.push(ta);

            const colMeta = findColumnSchema(ctx.schema, field) || { name: field || widget.label || "Text", datasheetType: "TEXT" };
            const textWrap = this.attachFormTextPopupTrigger({
                inputEl: ta,
                widget,
                ctx,
                colMeta,
                isReadOnly,
                isDisabled,
                getCurrentValue: () => ta.value,
                applyValue: (nextVal) => {
                    ta.value = nextVal;
                    if (field) {
                        ctx.onFieldChange(field, nextVal);
                        ctx.onFieldCommit?.(field, nextVal, widget);
                    }
                }
            });
            const lkp = getEffectiveFieldLookup(widget, ctx);
            if (lkp) {
                this.attachLookupPickerToInput({
                    inputEl: ta,
                    hostRow: textWrap,
                    wrap,
                    widget,
                    ctx,
                    binding,
                    isReadOnly,
                    isDisabled
                });
            }
            wrap.appendChild(textWrap);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "JSON_EDITOR") {
            const jsonBar = document.createElement("div");
            jsonBar.className = "form-widget-json-bar";
            const statusSpan = document.createElement("span");
            statusSpan.className = "form-widget-json-status";
            const fmtBtn = document.createElement("button");
            fmtBtn.type = "button";
            fmtBtn.className = "btn-mini";
            fmtBtn.textContent = "Format";
            fmtBtn.disabled = isDisabled || isReadOnly;
            jsonBar.appendChild(statusSpan);
            jsonBar.appendChild(fmtBtn);

            const ta = document.createElement("textarea");
            ta.className = "form-widget-textarea is-json";
            ta.rows = Number(widgetProps.rows || 4);
            ta.value = currentVal == null
                ? ""
                : (typeof currentVal === "string" ? currentVal : JSON.stringify(currentVal, null, 2));
            ta.placeholder = widget.placeholder || "{}";
            ta.readOnly = isReadOnly;
            ta.disabled = isDisabled;
            ta.spellcheck = false;

            const updateJsonBadge = () => {
                const txt = ta.value.trim();
                if (!txt) {
                    statusSpan.textContent = "Empty";
                    statusSpan.className = "form-widget-json-status";
                    return;
                }
                try {
                    JSON.parse(txt);
                    statusSpan.textContent = "Valid JSON";
                    statusSpan.className = "form-widget-json-status is-ok";
                } catch {
                    statusSpan.textContent = "Invalid JSON";
                    statusSpan.className = "form-widget-json-status is-err";
                }
            };
            updateJsonBadge();

            fmtBtn.addEventListener("click", () => {
                const txt = ta.value.trim();
                if (!txt) return;
                try {
                    const parsed = JSON.parse(txt);
                    ta.value = JSON.stringify(parsed, null, 2);
                    updateJsonBadge();
                    if (field) ctx.onFieldChange(field, parsed);
                } catch {
                    updateJsonBadge();
                }
            });
            ta.addEventListener("input", () => {
                updateJsonBadge();
                if (!field) return;
                const txt = ta.value.trim();
                if (!txt) {
                    ctx.onFieldChange(field, null);
                    return;
                }
                try {
                    ctx.onFieldChange(field, JSON.parse(txt));
                } catch {
                    ctx.onFieldChange(field, ta.value);
                }
            });
            binding.controlEls.push(ta);
            wrap.appendChild(jsonBar);
            wrap.appendChild(ta);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "LOOKUP" || ((type === "SELECT" || type === "RADIO_GROUP") && this.widgetUsesLookup(widget, ctx))) {
            this.renderLookupOrSelectControl(wrap, widget, ctx, binding, currentVal, isReadOnly, isDisabled, cellEl);
            return wrap;
        }

        if (type === "SELECT") {
            const sel = document.createElement("select");
            sel.className = "form-widget-select";
            sel.disabled = isDisabled || isReadOnly;
            sel.required = Boolean(widget.required);
            sel.setAttribute("aria-label", widget.label || field || "Select");
            const blankOpt = document.createElement("option");
            blankOpt.value = "";
            blankOpt.textContent = widget.placeholder || "— Select —";
            sel.appendChild(blankOpt);
            for (const optDef of widget.options || []) {
                const opt = document.createElement("option");
                opt.value = optDef.value;
                opt.textContent = optDef.label || optDef.value;
                opt.disabled = Boolean(optDef.disabled);
                if (currentVal != null && String(currentVal) === String(optDef.value)) {
                    opt.selected = true;
                }
                sel.appendChild(opt);
            }
            sel.addEventListener("change", () => {
                if (field) {
                    const nv = sel.value === "" ? null : sel.value;
                    ctx.onFieldChange(field, nv);
                    ctx.onFieldCommit?.(field, nv, widget);
                }
            });
            binding.controlEls.push(sel);
            wrap.appendChild(sel);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "RADIO_GROUP") {
            const group = document.createElement("div");
            group.className = "form-widget-radio-group";
            const groupName = `radio-${widget.widgetId || field || Math.random().toString(36).slice(2)}`;
            for (const optDef of widget.options || []) {
                const item = document.createElement("label");
                item.className = "form-widget-radio-item";
                const radio = document.createElement("input");
                radio.type = "radio";
                radio.name = groupName;
                radio.value = optDef.value;
                radio.checked = currentVal != null && String(currentVal) === String(optDef.value);
                radio.disabled = isDisabled || isReadOnly || Boolean(optDef.disabled);
                radio.addEventListener("change", () => {
                    if (radio.checked && field) {
                        ctx.onFieldChange(field, optDef.value);
                        ctx.onFieldCommit?.(field, optDef.value, widget);
                    }
                });
                binding.controlEls.push(radio);
                const lbl = document.createElement("span");
                lbl.textContent = optDef.label || optDef.value;
                item.appendChild(radio);
                item.appendChild(lbl);
                group.appendChild(item);
            }
            wrap.appendChild(group);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "UUID_INPUT") {
            const row = document.createElement("div");
            row.className = "form-widget-uuid-row";
            const input = document.createElement("input");
            input.type = "text";
            input.className = "form-widget-input";
            input.value = currentVal == null ? "" : String(currentVal);
            input.placeholder = widget.placeholder || "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx";
            input.readOnly = isReadOnly;
            input.disabled = isDisabled;
            input.addEventListener("input", () => {
                if (field) ctx.onFieldChange(field, input.value);
            });
            input.addEventListener("change", () => {
                if (field) ctx.onFieldCommit?.(field, input.value, widget);
            });
            binding.controlEls.push(input);
            row.appendChild(input);
            if (!isReadOnly && !isDisabled) {
                const genBtn = document.createElement("button");
                genBtn.type = "button";
                genBtn.className = "btn-mini";
                genBtn.textContent = "Gen";
                genBtn.title = "Generate UUID v4";
                genBtn.addEventListener("click", () => {
                    const uuid = generateUuidV4();
                    input.value = uuid;
                    if (field) {
                        ctx.onFieldChange(field, uuid);
                        ctx.onFieldCommit?.(field, uuid, widget);
                    }
                });
                row.appendChild(genBtn);
            }
            const lkp = getEffectiveFieldLookup(widget, ctx);
            if (lkp) {
                this.attachLookupPickerToInput({
                    inputEl: input,
                    hostRow: row,
                    wrap,
                    widget,
                    ctx,
                    binding,
                    isReadOnly,
                    isDisabled
                });
            }
            wrap.appendChild(row);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        if (type === "CUSTOM") {
            const box = document.createElement("div");
            box.className = "form-widget-custom-box";
            const title = document.createElement("span");
            title.className = "form-hint";
            title.textContent = `Custom widget: ${widgetProps["customWidgetType"] || "custom"}`;
            box.appendChild(title);
            if (field) {
                const input = document.createElement("input");
                input.type = "text";
                input.className = "form-widget-input";
                input.value = currentVal == null ? "" : String(currentVal);
                input.readOnly = isReadOnly;
                input.disabled = isDisabled;
                input.addEventListener("input", () => ctx.onFieldChange(field, input.value));
                binding.controlEls.push(input);
                box.appendChild(input);
            }
            wrap.appendChild(box);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return wrap;
        }

        const inputWrap = document.createElement("div");
        inputWrap.className = "form-widget-input-row";
        if (widgetProps.prefix) {
            const pre = document.createElement("span");
            pre.className = "form-widget-adornment";
            pre.textContent = String(widgetProps.prefix);
            inputWrap.appendChild(pre);
        }

        const isStringTextInput = type !== "NUMBER_INPUT" && type !== "DATE_PICKER" && type !== "DATETIME_PICKER" && type !== "FILE_INPUT";
        const colMeta = findColumnSchema(ctx.schema, field) || { name: field || widget.label || "String", datasheetType: "STRING" };
        const input = document.createElement("input");
        input.className = "form-widget-input";
        input.setAttribute("aria-label", widget.label || field || "Input");
        if (type === "NUMBER_INPUT") {
            input.type = "number";
            if (widget.validation?.min != null) input.min = String(widget.validation.min);
            if (widget.validation?.max != null) input.max = String(widget.validation.max);
            if (widget.validation?.step != null) input.step = String(widget.validation.step);
        } else if (type === "DATE_PICKER") {
            input.type = "date";
        } else if (type === "DATETIME_PICKER") {
            input.type = "datetime-local";
        } else if (type === "FILE_INPUT") {
            input.type = "file";
            if (widgetProps.accept) input.accept = String(widgetProps.accept);
        } else {
            input.type = widgetProps.inputType || "text";
            if (widget.validation?.maxLength != null) input.maxLength = Number(widget.validation.maxLength);
        }

        const applyStringValToInput = (rawVal) => {
            const strVal = rawVal == null ? "" : String(rawVal);
            input.dataset.rawValue = strVal;
            if (isStringTextInput && isMultiLineText(strVal)) {
                input.classList.add("is-multiline");
                input.value = formatMultiLinePreview(strVal);
                input.readOnly = true;
                input.title = "Multi-line string — double-click, press F2, or click editor icon";
            } else {
                input.classList.remove("is-multiline");
                input.value = strVal;
                input.readOnly = Boolean(ctx.readOnly || widget.readOnly || (widgetProps.readOnlyWhen ? evaluateFormCondition(widgetProps.readOnlyWhen, {
                    values: ctx.values || {},
                    subforms: ctx.subformData || {},
                    isNewRecord: Boolean(ctx.isNewRecord),
                    recordIndex: Number(ctx.recordIndex ?? 0),
                    recordCount: Number(ctx.recordCount ?? 0)
                }) : false));
                input.title = "";
            }
        };

        if (type !== "FILE_INPUT") {
            if (type === "DATE_PICKER") {
                input.value = normalizeDateInputValue(currentVal, false);
            } else if (type === "DATETIME_PICKER") {
                input.value = normalizeDateInputValue(currentVal, true);
            } else if (isStringTextInput) {
                applyStringValToInput(currentVal);
            } else {
                input.value = currentVal == null ? "" : String(currentVal);
            }
        }
        if (widget.placeholder) input.placeholder = widget.placeholder;
        if (!input.classList.contains("is-multiline")) {
            input.readOnly = isReadOnly;
        }
        input.disabled = isDisabled;
        input.required = Boolean(widget.required);
        input.addEventListener("input", () => {
            if (!field) return;
            if (type === "NUMBER_INPUT") {
                ctx.onFieldChange(field, input.value === "" ? null : Number(input.value));
            } else if (type === "FILE_INPUT") {
                ctx.onFieldChange(field, input.files?.[0]?.name || null);
            } else if (!input.classList.contains("is-multiline")) {
                input.dataset.rawValue = input.value;
                ctx.onFieldChange(field, input.value);
            }
        });
        input.addEventListener("change", () => {
            if (!field) return;
            if (type === "NUMBER_INPUT") {
                ctx.onFieldCommit?.(field, input.value === "" ? null : Number(input.value), widget);
            } else if (type === "FILE_INPUT") {
                ctx.onFieldCommit?.(field, input.files?.[0]?.name || null, widget);
            } else if (!input.classList.contains("is-multiline")) {
                ctx.onFieldCommit?.(field, input.value, widget);
            }
        });
        binding.controlEls.push(input);
        inputWrap.appendChild(input);

        const effectiveLookup = getEffectiveFieldLookup(widget, ctx);
        const supportsTextPopup = isStringTextInput && (!effectiveLookup || Boolean(effectiveLookup.allowCustomValue));
        let hostRow = inputWrap;
        if (supportsTextPopup) {
            hostRow = this.attachFormTextPopupTrigger({
                inputEl: input,
                containerRow: inputWrap,
                widget,
                ctx,
                colMeta,
                isReadOnly,
                isDisabled,
                getCurrentValue: () => input.classList.contains("is-multiline")
                    ? (input.dataset.rawValue ?? "")
                    : input.value,
                applyValue: (nextVal) => {
                    applyStringValToInput(nextVal);
                    if (field) {
                        ctx.onFieldChange(field, nextVal);
                        ctx.onFieldCommit?.(field, nextVal, widget);
                    }
                }
            });
            input.addEventListener("dblclick", () => {
                if (input.classList.contains("is-multiline")) {
                    hostRow.querySelector(".form-text-edit-btn")?.click();
                }
            });
        }
        if (effectiveLookup) {
            this.attachLookupPickerToInput({
                inputEl: input,
                hostRow,
                wrap,
                widget,
                ctx,
                binding,
                isReadOnly,
                isDisabled
            });
        }

        if (widgetProps.suffix) {
            const suf = document.createElement("span");
            suf.className = "form-widget-adornment";
            suf.textContent = String(widgetProps.suffix);
            inputWrap.appendChild(suf);
        }

        if (widgetProps.prefix || widgetProps.suffix || supportsTextPopup || effectiveLookup) {
            wrap.appendChild(inputWrap);
        } else {
            wrap.appendChild(input);
        }
        this.appendInlineErrorEl(wrap, field, ctx, cellEl);
        return wrap;
    }

    attachFormTextPopupTrigger({ inputEl, containerRow = null, widget, ctx, colMeta, isReadOnly, isDisabled, getCurrentValue, applyValue }) {
        const row = containerRow || document.createElement("div");
        if (!row.classList.contains("form-widget-input-row")) {
            row.classList.add("form-text-control-wrap");
        }
        if (!inputEl.parentNode) {
            row.appendChild(inputEl);
        }
        const openPopup = () => {
            if (typeof this.ctrl.deps.openTextCellModal !== "function") return;
            const liveReadOnly = Boolean(
                isDisabled
                || isReadOnly
                || ctx.readOnly
                || widget.readOnly
                || (!inputEl.classList.contains("is-multiline") && inputEl.readOnly)
                || inputEl.disabled
            );
            const curVal = getCurrentValue();
            const fieldTitle = widget?.label || widget?.fieldName || colMeta?.name || "Text";
            this.ctrl.deps.openTextCellModal({
                col: colMeta || { name: fieldTitle, datasheetType: "STRING" },
                value: curVal,
                originalValue: widget?.fieldName && ctx.originalValues ? (ctx.originalValues[widget.fieldName] ?? "") : "",
                readOnly: liveReadOnly,
                input: inputEl,
                title: liveReadOnly
                    ? `${fieldTitle} (Form Field · Read-Only)`
                    : `${fieldTitle} (Form Field Text Editor)`,
                footerHint: liveReadOnly
                    ? "Read-only form field inspection (Find, Go to Line, Copy & Download available)."
                    : "Applies edited text back to the form field (Cmd/Ctrl+S to apply).",
                onApply: (nextVal) => applyValue(nextVal)
            });
        };

        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "cell-text-edit-btn form-text-edit-btn";
        btn.title = "Open full text editor (F2 / Alt+Enter)";
        btn.setAttribute("aria-label", `Open text editor for ${widget?.label || widget?.fieldName || "field"}`);
        btn.innerHTML = typeof this.ctrl.deps.getTextPopupIconSvg === "function"
            ? this.ctrl.deps.getTextPopupIconSvg()
            : "⤢";
        btn.addEventListener("click", (ev) => {
            ev.preventDefault();
            ev.stopPropagation();
            openPopup();
        });
        inputEl.addEventListener("keydown", (ev) => {
            if (ev.key === "F2" || (ev.altKey && ev.key === "Enter")) {
                ev.preventDefault();
                openPopup();
            }
        });
        row.appendChild(btn);
        return row;
    }

    attachLookupPickerToInput({ inputEl, hostRow, wrap, widget, ctx, binding, isReadOnly, isDisabled }) {
        const field = widget.fieldName;
        if (field) inputEl.dataset.lookupField = field;

        const pickerBtn = document.createElement("button");
        pickerBtn.type = "button";
        pickerBtn.className = "btn-mini form-lookup-picker-btn";
        pickerBtn.textContent = "▾";
        pickerBtn.title = "Choose from lookup (Alt+↓)";
        pickerBtn.setAttribute("aria-label", `Lookup options for ${widget.label || field || "field"}`);
        pickerBtn.disabled = Boolean(isReadOnly || isDisabled);

        const hintEl = document.createElement("div");
        hintEl.className = "form-lookup-display-hint hidden";

        const refreshLookupHint = (val, cachedOpts = null) => {
            if (!cachedOpts || !Array.isArray(cachedOpts) || val == null || val === "") {
                hintEl.textContent = "";
                hintEl.classList.add("hidden");
                return;
            }
            const match = cachedOpts.find(o => String(o.value ?? "") === String(val));
            if (match && match.label && String(match.label) !== String(match.value ?? "")) {
                hintEl.textContent = String(match.label);
                hintEl.classList.remove("hidden");
            } else {
                hintEl.textContent = "";
                hintEl.classList.add("hidden");
            }
        };

        let cachedOpts = [];
        binding.refreshLookupHint = (nextVal) => refreshLookupHint(nextVal, cachedOpts);

        const applyPickedOption = (opt) => {
            const raw = opt.value == null ? "" : String(opt.value);
            const colMeta = findColumnSchema(ctx.schema, field);
            const dt = String(colMeta?.datasheetType || "").toUpperCase();
            const isNum = String(widget.type || "").toUpperCase() === "NUMBER_INPUT" || dt === "INTEGER" || dt === "DECIMAL";
            const typedVal = raw === "" ? null : (isNum && !Number.isNaN(Number(raw)) ? Number(raw) : raw);
            inputEl.classList.remove("is-multiline");
            inputEl.dataset.rawValue = raw;
            inputEl.value = raw;
            refreshLookupHint(typedVal, cachedOpts.length > 0 ? cachedOpts : [opt]);
            if (field) {
                ctx.onFieldChange(field, typedVal);
                ctx.onFieldCommit?.(field, typedVal, widget);
            }
        };

        const openPicker = () => {
            if (pickerBtn.disabled || inputEl.disabled) return;
            void this.openFormLookupPopover({
                anchorEl: inputEl,
                widget,
                ctx,
                currentValue: inputEl.classList.contains("is-multiline") ? (inputEl.dataset.rawValue ?? "") : inputEl.value,
                onSelect: applyPickedOption
            });
        };

        pickerBtn.addEventListener("click", (ev) => {
            ev.preventDefault();
            ev.stopPropagation();
            openPicker();
        });
        inputEl.addEventListener("keydown", (ev) => {
            if (ev.altKey && ev.key === "ArrowDown") {
                ev.preventDefault();
                openPicker();
            }
        });
        inputEl.addEventListener("input", () => {
            refreshLookupHint(inputEl.value, cachedOpts);
        });

        hostRow.appendChild(pickerBtn);
        wrap.appendChild(hintEl);

        void (async () => {
            const opts = await this.resolveWidgetLookupOptions(widget, ctx);
            if (ctx.isStale && ctx.isStale()) return;
            cachedOpts = opts;
            const curVal = field ? ctx.values[field] : inputEl.value;
            refreshLookupHint(curVal, cachedOpts);
        })();
    }

    async openFormLookupPopover({ anchorEl, widget, ctx, currentValue, onSelect }) {
        if (typeof this._activeLookupPopoverCleanup === "function") {
            const sameAnchor = this._activeLookupPopoverAnchor === anchorEl;
            this._activeLookupPopoverCleanup();
            this._activeLookupPopoverCleanup = null;
            this._activeLookupPopoverAnchor = null;
            if (sameAnchor) return;
        }

        const popover = document.createElement("div");
        popover.className = "form-lookup-popover";
        popover.setAttribute("role", "listbox");

        const search = document.createElement("input");
        search.type = "text";
        search.className = "form-lookup-popover-search";
        search.placeholder = "Filter lookup options…";
        popover.appendChild(search);

        const listEl = document.createElement("div");
        listEl.className = "form-lookup-popover-list";
        popover.appendChild(listEl);

        document.body.appendChild(popover);

        const rect = anchorEl.getBoundingClientRect();
        popover.style.minWidth = `${Math.max(220, Math.round(rect.width))}px`;
        const top = Math.min(window.innerHeight - 260, rect.bottom + 4);
        const left = Math.max(8, Math.min(window.innerWidth - 340, rect.left));
        popover.style.top = `${top}px`;
        popover.style.left = `${left}px`;

        const cleanup = () => {
            popover.remove();
            document.removeEventListener("mousedown", onDocClick);
            document.removeEventListener("keydown", onEsc);
        };
        const onDocClick = (ev) => {
            if (!popover.contains(ev.target) && ev.target !== anchorEl) {
                cleanup();
                this._activeLookupPopoverCleanup = null;
                this._activeLookupPopoverAnchor = null;
            }
        };
        const onEsc = (ev) => {
            if (ev.key === "Escape") {
                cleanup();
                this._activeLookupPopoverCleanup = null;
                this._activeLookupPopoverAnchor = null;
                anchorEl.focus?.();
            }
        };
        document.addEventListener("mousedown", onDocClick);
        document.addEventListener("keydown", onEsc);
        this._activeLookupPopoverCleanup = cleanup;
        this._activeLookupPopoverAnchor = anchorEl;

        const renderOptions = (opts) => {
            listEl.innerHTML = "";
            if (!opts || opts.length === 0) {
                const empty = document.createElement("div");
                empty.className = "form-hint";
                empty.style.padding = "8px";
                empty.textContent = "No matching lookup options.";
                listEl.appendChild(empty);
                return;
            }
            for (const o of opts) {
                const item = document.createElement("button");
                item.type = "button";
                item.className = "form-lookup-popover-item";
                const vStr = o.value == null ? "" : String(o.value);
                const lStr = o.label || vStr;
                if (currentValue != null && String(currentValue) === vStr) {
                    item.classList.add("is-selected");
                }
                item.textContent = lStr !== vStr && vStr !== "" ? `${lStr} (${vStr})` : lStr;
                item.dataset.lookupValue = vStr;
                item.addEventListener("click", () => {
                    onSelect(o);
                    cleanup();
                    this._activeLookupPopoverCleanup = null;
                    this._activeLookupPopoverAnchor = null;
                });
                listEl.appendChild(item);
            }
        };

        let allOpts = await this.resolveWidgetLookupOptions(widget, ctx);
        renderOptions(allOpts);
        search.focus();

        search.addEventListener("input", () => {
            const q = search.value.trim().toLowerCase();
            if (!q) {
                renderOptions(allOpts);
                return;
            }
            const filtered = allOpts.filter(o => {
                const v = String(o.value ?? "").toLowerCase();
                const l = String(o.label ?? "").toLowerCase();
                return v.includes(q) || l.includes(q);
            });
            renderOptions(filtered);
        });
    }

    appendInlineErrorEl(wrap, field, ctx, cellEl) {
        if (!field) return;
        const errMsg = ctx.fieldErrors?.[field];
        const errEl = document.createElement("div");
        errEl.className = `form-field-error${errMsg ? "" : " hidden"}`;
        errEl.dataset.errorField = field;
        errEl.textContent = errMsg || "";
        wrap.appendChild(errEl);
        if (errMsg) {
            cellEl?.classList.add("is-invalid");
            wrap.querySelectorAll("input, select, textarea").forEach(el => el.classList.add("is-invalid"));
        }
    }

    widgetUsesLookup(widget, ctx) {
        if (!widget) return false;
        const explicit = widget.lookup;
        if (explicit && String(explicit.sourceType || "AUTO").toUpperCase() === "NONE") {
            return false;
        }
        return Boolean(getEffectiveFieldLookup(widget, ctx));
    }

    async resolveWidgetLookupOptions(widget, ctx, schema = ctx.schema, { query = "", limit = 200 } = {}) {
        const lkp = getEffectiveFieldLookup(widget, ctx, schema);
        const field = widget.fieldName;

        if (!lkp) {
            if (Array.isArray(widget.options) && widget.options.length > 0) {
                const q = String(query || "").trim().toLowerCase();
                return q
                    ? widget.options.filter(o => String(o.value ?? "").toLowerCase().includes(q) || String(o.label ?? "").toLowerCase().includes(q))
                    : widget.options;
            }
            return [];
        }

        if (String(lkp.sourceType || "").toUpperCase() === "STATIC") {
            const rawOpts = Array.isArray(lkp.staticOptions) && lkp.staticOptions.length > 0
                ? lkp.staticOptions
                : (Array.isArray(widget.options) ? widget.options : []);
            const q = String(query || "").trim().toLowerCase();
            return rawOpts
                .map(o => ({ value: o.value, label: o.label || String(o.value ?? "") }))
                .filter(o => !q || String(o.value ?? "").toLowerCase().includes(q) || String(o.label ?? "").toLowerCase().includes(q));
        }

        const dsId = lkp.targetDatasourceId && lkp._source === "form"
            ? (ctx.form?.datasourceId || schema?.datasourceId || this.ctrl.runtimeState.form?.datasourceId || null)
            : (schema?.datasourceId || this.ctrl.runtimeState.form?.datasourceId || lkp.targetDatasourceId || null);
        const tableName = lkp._source === "form"
            ? (ctx.form?.tableName || schema?.tableName || this.ctrl.runtimeState.form?.tableName || null)
            : (schema?.tableName || this.ctrl.runtimeState.form?.tableName || lkp.targetTable || null);

        const qStr = String(query || "").trim();
        const isDynamicCode = String(lkp.sourceType || "").toUpperCase() === "CODE";
        const cacheKey = JSON.stringify({
            dsId, tableName, field,
            src: lkp.sourceType,
            tgtDs: lkp.targetDatasourceId || "",
            tgtTbl: lkp.targetTable || "",
            valCol: lkp.valueColumn || "",
            dispCols: lkp.displayColumns || [],
            plugin: lkp.pluginName || "",
            rt: lkp.runtime || "",
            repo: lkp.gitRepo || "",
            commit: lkp.gitCommitHash || ""
        });
        const cache = ctx.lookupCache || this.ctrl.runtimeState.lookupCache;
        if (!qStr && !isDynamicCode && Array.isArray(cache[cacheKey])) {
            return cache[cacheKey];
        }

        let lookupPayload = null;
        if (lkp._source === "form" || isViewDatasource(dsId) || !lkp.id || String(lkp.id).startsWith("fk:") || String(lkp.id).startsWith("wt:")) {
            lookupPayload = {
                id: lkp.id || null,
                columnName: field || lkp.columnName || "field",
                sourceType: lkp.sourceType || "TABLE",
                allowCustomValue: Boolean(lkp.allowCustomValue),
                targetDatasourceId: lkp.targetDatasourceId || null,
                targetTable: lkp.targetTable || null,
                valueColumn: lkp.valueColumn || null,
                displayColumns: Array.isArray(lkp.displayColumns) ? lkp.displayColumns : [],
                pluginName: lkp.pluginName || null,
                runtime: lkp.runtime || null,
                gitRepo: lkp.gitRepo || null,
                gitCommitHash: lkp.gitCommitHash || null,
                staticOptions: Array.isArray(lkp.staticOptions) ? lkp.staticOptions : []
            };
        }

        let options = [];
        if (lookupPayload || (dsId && tableName && field)) {
            const res = await this.ctrl.deps.apiJson("/api/v1/lookups/options", {
                method: "POST",
                body: JSON.stringify({
                    datasourceId: dsId,
                    tableName,
                    columnName: field || lkp.columnName || "field",
                    query: qStr,
                    limit,
                    rowContext: ctx.values || {},
                    lookup: lookupPayload
                }),
                skipDisconnectModal: true,
                isMutation: false
            });
            if (res.ok && Array.isArray(res.data?.options)) {
                options = res.data.options;
            }
        } else if (Array.isArray(widget.options) && widget.options.length > 0) {
            options = widget.options;
        }

        if (!qStr && !isDynamicCode) {
            cache[cacheKey] = options;
        }
        return options;
    }

    renderLookupOrSelectControl(wrap, widget, ctx, binding, currentVal, isReadOnly, isDisabled, cellEl) {
        const field = widget.fieldName;
        const lkp = getEffectiveFieldLookup(widget, ctx);
        const type = String(widget.type || "LOOKUP").toUpperCase();

        if (type === "LOOKUP" && lkp?.allowCustomValue) {
            const inputRow = document.createElement("div");
            inputRow.className = "form-widget-input-row";
            const input = document.createElement("input");
            input.type = "text";
            input.className = "form-widget-input";
            input.value = currentVal == null ? "" : String(currentVal);
            if (widget.placeholder) input.placeholder = widget.placeholder;
            input.readOnly = isReadOnly;
            input.disabled = isDisabled;
            input.required = Boolean(widget.required);
            input.setAttribute("aria-label", widget.label || field || "Lookup");
            if (field) input.dataset.lookupField = field;
            input.addEventListener("input", () => {
                if (field) ctx.onFieldChange(field, input.value === "" ? null : input.value);
            });
            input.addEventListener("change", () => {
                if (field) ctx.onFieldCommit?.(field, input.value === "" ? null : input.value, widget);
            });
            binding.controlEls.push(input);
            inputRow.appendChild(input);
            this.attachLookupPickerToInput({
                inputEl: input,
                hostRow: inputRow,
                wrap,
                widget,
                ctx,
                binding,
                isReadOnly,
                isDisabled
            });
            wrap.appendChild(inputRow);
            this.appendInlineErrorEl(wrap, field, ctx, cellEl);
            return;
        }

        const container = document.createElement("div");
        container.className = "form-widget-lookup-wrap";

        const sel = document.createElement("select");
        sel.className = "form-widget-select";
        sel.disabled = isDisabled || isReadOnly;
        sel.required = Boolean(widget.required);
        sel.setAttribute("aria-label", widget.label || field || "Lookup");
        if (field) sel.dataset.lookupField = field;

        let loadedOptions = Array.isArray(widget.options) ? [...widget.options] : [];

        const populateSelect = () => {
            const valNow = field ? ctx.values[field] : currentVal;
            sel.innerHTML = "";
            const blankOpt = document.createElement("option");
            blankOpt.value = "";
            blankOpt.textContent = widget.placeholder || "— Select —";
            sel.appendChild(blankOpt);

            let matchedCurrent = valNow == null || valNow === "";
            for (const optDef of loadedOptions) {
                const vStr = optDef.value == null ? "" : String(optDef.value);
                const lStr = optDef.label || vStr;
                const isSelected = valNow != null && String(valNow) === vStr;
                const opt = document.createElement("option");
                opt.value = vStr;
                opt.textContent = lStr;
                opt.disabled = Boolean(optDef.disabled);
                if (isSelected) {
                    opt.selected = true;
                    matchedCurrent = true;
                }
                sel.appendChild(opt);
            }
            if (!matchedCurrent && valNow != null && valNow !== "") {
                const fallbackOpt = document.createElement("option");
                fallbackOpt.value = String(valNow);
                fallbackOpt.textContent = String(valNow);
                fallbackOpt.selected = true;
                sel.appendChild(fallbackOpt);
            }
        };

        populateSelect();

        sel.addEventListener("change", () => {
            if (!field) return;
            const raw = sel.value;
            let typed = null;
            if (raw !== "") {
                const colMeta = findColumnSchema(ctx.schema, field);
                const dt = String(colMeta?.datasheetType || "").toUpperCase();
                typed = (dt === "INTEGER" || dt === "DECIMAL") && !Number.isNaN(Number(raw)) ? Number(raw) : raw;
            }
            ctx.onFieldChange(field, typed);
            ctx.onFieldCommit?.(field, typed, widget);
        });

        binding.controlEls.push(sel);
        container.appendChild(sel);
        wrap.appendChild(container);
        this.appendInlineErrorEl(wrap, field, ctx, cellEl);

        if (this.widgetUsesLookup(widget, ctx)) {
            void (async () => {
                const opts = await this.resolveWidgetLookupOptions(widget, ctx);
                if (ctx.isStale && ctx.isStale()) return;
                if (opts.length > 0) {
                    loadedOptions = opts;
                    populateSelect();
                }
            })();
        }
    }

    makeWidgetLabel(widget) {
        const lbl = document.createElement("label");
        lbl.className = "form-widget-label";
        lbl.textContent = widget.label || widget.fieldName || "";
        if (widget.required) {
            const star = document.createElement("span");
            star.className = "view-param-req-star";
            star.textContent = "*";
            lbl.appendChild(star);
        }
        return lbl;
    }
}
