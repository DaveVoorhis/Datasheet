import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { apiJson, dsUrl } from "./api.js";
import { actions as appActions } from "./actions.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";
import {
    buildClientEndpointDescriptor,
    buildStructuredEndpointRequest,
    extractTabularResponseRows,
    getNestedJsonPath,
    parseUrlIntoParams
} from "../shared/endpoint-form-utils.js";

/** @type {any} */
let tryBodyEditor = null;

/** @type {"form" | "raw"} */
let tryMode = "form";
/** @type {any} */
let activeDescriptor = null;
/** @type {Record<string, any>} */
let formValues = {};
/** @type {Set<string>} */
let touchedFields = new Set();
/** @type {any} */
let lastResponsePayload = null;
/** @type {string | null} */
let lastResponseEtag = null;
/** @type {"json" | "table"} */
let respViewMode = "json";
let specFetchSeq = 0;
let suppressUrlInputSync = false;

function ensureTryBodyEditor() {
    if (tryBodyEditor) return tryBodyEditor;
    if (!els.tryRequestBody) return null;
    tryBodyEditor = upgradeTextareaToCodeEditor(els.tryRequestBody, {
        language: "json",
        fill: true,
        onOpenWorkbench: (ed) => {
            void appActions.openCodeBufferInWorkbench?.({
                title: `Request JSON Body · ${state.tryTarget?.method || ""} ${els.tryUrlInput?.value || ""}`.trim(),
                content: ed.getValue(),
                language: "json",
                saveLabel: "Apply Request Body",
                returnPanelEl: els.tryEndpoint,
                onSave: (next) => {
                    setTryBodyValue(next);
                    if (tryMode === "form") {
                        syncRawIntoFormValues();
                        renderTryForm();
                    }
                    return true;
                }
            });
        }
    });
    return tryBodyEditor;
}

function getTryBodyValue() {
    const ed = ensureTryBodyEditor();
    return ed ? ed.getValue() : (els.tryRequestBody?.value || "");
}

function setTryBodyValue(val) {
    const ed = ensureTryBodyEditor();
    if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
    else if (els.tryRequestBody) els.tryRequestBody.value = String(val ?? "");
}

function descriptorToCallConfig(desc) {
    if (!desc) return null;
    const rawBodyField = desc.bodyMode === "RAW_JSON" && Array.isArray(desc.bodyFields) && desc.bodyFields[0]
        ? desc.bodyFields[0].fieldName
        : "body";
    return {
        scope: desc.scope,
        endpointId: desc.endpointId,
        restId: desc.restId,
        operationName: desc.operationName,
        method: desc.method,
        pathTemplate: desc.pathTemplate,
        pathParams: (desc.pathParams || []).map(f => ({
            name: f.name,
            fieldName: f.fieldName,
            type: f.type,
            required: f.required
        })),
        queryParams: (desc.queryParams || []).map(f => ({
            name: f.name,
            fieldName: f.fieldName,
            type: f.type,
            required: f.required
        })),
        bodyMode: desc.bodyMode || "NONE",
        rawBodyField,
        bodyFields: desc.bodyMode === "FIELDS"
            ? (desc.bodyFields || []).map(f => ({
                name: f.name,
                fieldName: f.fieldName,
                jsonPath: f.jsonPath || f.name,
                type: f.type,
                required: f.required
            }))
            : []
    };
}

function seedFormValues(desc, { preserveTouched = false } = {}) {
    const next = preserveTouched ? { ...formValues } : {};
    const allFields = [
        ...(desc?.pathParams || []),
        ...(desc?.queryParams || []),
        ...(desc?.bodyFields || [])
    ];
    for (const f of allFields) {
        if (preserveTouched && touchedFields.has(f.fieldName)) continue;
        if (f.defaultValue !== undefined && f.defaultValue !== null) {
            if (typeof f.defaultValue === "object") {
                try {
                    next[f.fieldName] = structuredClone(f.defaultValue);
                } catch {
                    next[f.fieldName] = JSON.parse(JSON.stringify(f.defaultValue));
                }
            } else {
                next[f.fieldName] = f.defaultValue;
            }
        } else if (f.section === "PATH") {
            const lower = String(f.name || "").toLowerCase();
            if (lower === "sku") next[f.fieldName] = "SKU-1001";
            else if (lower === "id") next[f.fieldName] = "1";
            else if (!(f.fieldName in next)) next[f.fieldName] = "";
        } else if (f.type === "boolean") {
            if (!(f.fieldName in next)) next[f.fieldName] = false;
        } else if (!(f.fieldName in next)) {
            next[f.fieldName] = "";
        }
    }
    formValues = next;
}

function syncFormToUrlAndBody() {
    if (!activeDescriptor) return;
    const isHosted = activeDescriptor.scope === "HOSTED";
    const callCfg = descriptorToCallConfig(activeDescriptor);
    const built = buildStructuredEndpointRequest(callCfg, formValues);
    const prefix = isHosted ? dsUrl("/endpoints") : "";
    suppressUrlInputSync = true;
    if (els.tryUrlInput) {
        els.tryUrlInput.value = `${prefix}${built.resolvedPath}${built.queryString}`;
    }
    suppressUrlInputSync = false;

    const method = (activeDescriptor.method || "GET").toUpperCase();
    const acceptsBody = activeDescriptor.bodyMode && activeDescriptor.bodyMode !== "NONE"
        && method !== "GET" && method !== "HEAD";
    if (acceptsBody) {
        if (activeDescriptor.bodyMode === "RAW_JSON") {
            const rawField = callCfg.rawBodyField || "body";
            const rv = formValues[rawField];
            if (rv === undefined || rv === null || rv === "") {
                setTryBodyValue("{}");
            } else if (typeof rv === "string") {
                setTryBodyValue(rv);
            } else {
                setTryBodyValue(JSON.stringify(rv, null, 2));
            }
        } else {
            const bodyObj = built.body ?? activeDescriptor.sampleBody ?? {};
            setTryBodyValue(JSON.stringify(bodyObj, null, 2));
        }
    } else {
        setTryBodyValue("");
    }
}

function syncRawIntoFormValues({ includeBody = true } = {}) {
    if (!activeDescriptor) return;
    const isHosted = activeDescriptor.scope === "HOSTED";
    const parsedUrl = parseUrlIntoParams(els.tryUrlInput?.value || "", activeDescriptor.pathTemplate || "/", isHosted);

    for (const p of activeDescriptor.pathParams || []) {
        if (Object.prototype.hasOwnProperty.call(parsedUrl.pathParams, p.name)) {
            formValues[p.fieldName] = parsedUrl.pathParams[p.name];
            touchedFields.add(p.fieldName);
        }
    }
    for (const q of activeDescriptor.queryParams || []) {
        if (Object.prototype.hasOwnProperty.call(parsedUrl.queryParams, q.name)) {
            const raw = parsedUrl.queryParams[q.name];
            formValues[q.fieldName] = q.type === "boolean"
                ? (raw === "true" || raw === "1")
                : raw;
            touchedFields.add(q.fieldName);
        } else if (Object.keys(parsedUrl.queryParams).length > 0 || (els.tryUrlInput?.value || "").includes("?")) {
            // Query param removed from URL string
            formValues[q.fieldName] = q.type === "boolean" ? false : "";
        }
    }

    if (includeBody && activeDescriptor.bodyMode && activeDescriptor.bodyMode !== "NONE") {
        const rawText = getTryBodyValue().trim();
        if (activeDescriptor.bodyMode === "RAW_JSON") {
            const rawField = activeDescriptor.bodyFields?.[0]?.fieldName || "body";
            if (!rawText) {
                formValues[rawField] = "";
            } else {
                try {
                    formValues[rawField] = JSON.parse(rawText);
                } catch {
                    formValues[rawField] = rawText;
                }
            }
            touchedFields.add(rawField);
        } else if (activeDescriptor.bodyMode === "FIELDS" && rawText) {
            try {
                const parsedBody = JSON.parse(rawText);
                if (parsedBody && typeof parsedBody === "object" && !Array.isArray(parsedBody)) {
                    for (const f of activeDescriptor.bodyFields || []) {
                        const v = getNestedJsonPath(parsedBody, f.jsonPath || f.name);
                        if (v !== undefined) {
                            formValues[f.fieldName] = v;
                            touchedFields.add(f.fieldName);
                        }
                    }
                }
            } catch {
                // Keep existing formValues when raw JSON is temporarily invalid
            }
        }
    }
}

function setTryMode(nextMode, { sync = true } = {}) {
    const mode = nextMode === "raw" ? "raw" : "form";
    if (sync) {
        if (mode === "raw" && tryMode !== "raw") {
            syncFormToUrlAndBody();
        } else if (mode === "form" && tryMode !== "form") {
            syncRawIntoFormValues({ includeBody: true });
            renderTryForm();
        }
    }
    tryMode = mode;
    els.tryModeFormBtn?.classList.toggle("active", mode === "form");
    els.tryModeRawBtn?.classList.toggle("active", mode === "raw");
    els.tryFormPane?.classList.toggle("hidden", mode !== "form");
    els.tryRawPane?.classList.toggle("hidden", mode !== "raw");
    if (mode === "raw") {
        const ed = ensureTryBodyEditor();
        ed?.refresh?.();
    }
}

function setRespViewMode(mode) {
    respViewMode = mode === "table" ? "table" : "json";
    els.tryRespJsonBtn?.classList.toggle("active", respViewMode === "json");
    els.tryRespTableBtn?.classList.toggle("active", respViewMode === "table");
    const tabular = extractTabularResponseRows(lastResponsePayload);
    const showTable = respViewMode === "table" && Boolean(tabular);
    els.tryResponseBody?.classList.toggle("hidden", showTable);
    els.tryResponseTable?.classList.toggle("hidden", !showTable);
    if (showTable && tabular && els.tryResponseTable) {
        renderResponseTable(els.tryResponseTable, tabular);
    }
}

function renderResponseTable(container, tabular) {
    container.innerHTML = "";
    const table = document.createElement("table");
    table.className = "try-resp-grid";
    const thead = document.createElement("thead");
    const hr = document.createElement("tr");
    for (const col of tabular.columns) {
        const th = document.createElement("th");
        th.textContent = col;
        hr.appendChild(th);
    }
    thead.appendChild(hr);
    table.appendChild(thead);

    const tbody = document.createElement("tbody");
    for (const row of tabular.rows) {
        const tr = document.createElement("tr");
        for (const col of tabular.columns) {
            const td = document.createElement("td");
            const val = row[col];
            if (val === null || val === undefined) {
                td.textContent = "";
            } else if (typeof val === "object") {
                td.textContent = JSON.stringify(val);
            } else {
                td.textContent = String(val);
            }
            tr.appendChild(td);
        }
        tbody.appendChild(tr);
    }
    table.appendChild(tbody);
    container.appendChild(table);
}

function updateResponseDisplay(payload) {
    lastResponsePayload = payload;
    const tabular = extractTabularResponseRows(payload);
    if (els.tryRespViewToggle) {
        els.tryRespViewToggle.classList.toggle("hidden", !tabular);
    }
    if (!tabular && respViewMode === "table") {
        setRespViewMode("json");
    } else if (respViewMode === "table" && tabular && els.tryResponseTable) {
        renderResponseTable(els.tryResponseTable, tabular);
    }
}

function clearTryFormErrors() {
    if (!els.tryFormPane) return;
    els.tryFormPane.querySelectorAll(".try-form-field.is-invalid").forEach(el => el.classList.remove("is-invalid"));
    els.tryFormPane.querySelectorAll(".try-field-error").forEach(el => {
        el.textContent = "";
        el.classList.add("hidden");
    });
}

function paintTryFormErrors(errors, firstField) {
    clearTryFormErrors();
    if (!els.tryFormPane || !errors) return;
    for (const [fieldName, msg] of Object.entries(errors)) {
        const fieldEl = els.tryFormPane.querySelector(`.try-form-field[data-try-field="${CSS.escape(fieldName)}"]`);
        if (fieldEl) {
            fieldEl.classList.add("is-invalid");
            const errEl = fieldEl.querySelector(".try-field-error");
            if (errEl) {
                errEl.textContent = msg;
                errEl.classList.remove("hidden");
            }
        }
    }
    if (firstField) {
        const firstEl = els.tryFormPane.querySelector(
            `.try-form-field[data-try-field="${CSS.escape(firstField)}"] input, ` +
            `.try-form-field[data-try-field="${CSS.escape(firstField)}"] select, ` +
            `.try-form-field[data-try-field="${CSS.escape(firstField)}"] textarea`
        );
        if (firstEl && typeof firstEl.focus === "function") {
            firstEl.focus();
        }
    }
}

function renderTryForm() {
    if (!els.tryFormPane) return;
    let focusState = null;
    const activeEl = document.activeElement;
    if (activeEl instanceof HTMLElement && els.tryFormPane.contains(activeEl) && activeEl.id) {
        let selectionStart = null;
        let selectionEnd = null;
        try {
            if ("selectionStart" in activeEl && typeof activeEl.selectionStart === "number") {
                selectionStart = activeEl.selectionStart;
                selectionEnd = activeEl.selectionEnd;
            }
        } catch {
            // Input types such as number/date throw InvalidStateError on selectionStart/selectionEnd.
        }
        focusState = { id: activeEl.id, selectionStart, selectionEnd };
    }
    els.tryFormPane.innerHTML = "";
    const desc = activeDescriptor;
    if (!desc) return;

    const sections = [
        { key: "PATH", title: "Path Parameters", fields: desc.pathParams || [] },
        { key: "QUERY", title: "Query Parameters", fields: desc.queryParams || [] },
        { key: "BODY", title: "Request Payload", fields: desc.bodyFields || [] }
    ].filter(s => s.fields.length > 0);

    if (sections.length === 0) {
        const empty = document.createElement("div");
        empty.className = "try-form-empty";
        empty.textContent = "No parameters or request payload required for this endpoint. Click \"Send Request\" to invoke.";
        els.tryFormPane.appendChild(empty);
        return;
    }

    for (const section of sections) {
        const secEl = document.createElement("div");
        secEl.className = "try-form-section";
        const heading = document.createElement("div");
        heading.className = "try-form-section-title";
        heading.textContent = section.title;
        secEl.appendChild(heading);

        const grid = document.createElement("div");
        grid.className = "try-form-grid";
        for (const f of section.fields) {
            grid.appendChild(buildTryFormField(f));
        }
        secEl.appendChild(grid);
        els.tryFormPane.appendChild(secEl);
    }

    if (focusState) {
        const restoredEl = document.getElementById(focusState.id);
        if (restoredEl instanceof HTMLElement && els.tryFormPane.contains(restoredEl)) {
            restoredEl.focus({ preventScroll: true });
            if (focusState.selectionStart !== null && focusState.selectionEnd !== null) {
                try {
                    if (typeof restoredEl.setSelectionRange === "function") {
                        restoredEl.setSelectionRange(focusState.selectionStart, focusState.selectionEnd);
                    }
                } catch {
                    // Ignore unsupported selection restoration (e.g. number/date inputs).
                }
            }
        }
    }
}

function buildTryFormField(f) {
    const wrap = document.createElement("div");
    wrap.className = "try-form-field";
    wrap.dataset.tryField = f.fieldName;
    if (f.widgetType === "TEXT_AREA" || f.widgetType === "JSON_EDITOR") {
        wrap.classList.add("is-wide");
    }

    const header = document.createElement("div");
    header.className = "try-form-field-header";
    const lbl = document.createElement("label");
    const inputId = `try-field-${f.fieldName}`;
    lbl.htmlFor = inputId;
    lbl.textContent = f.label || f.name;
    if (f.required) {
        const star = document.createElement("span");
        star.className = "try-req-star";
        star.textContent = " *";
        lbl.appendChild(star);
    }
    const badge = document.createElement("span");
    badge.className = "try-type-pill";
    badge.textContent = f.format ? `${f.type}:${f.format}` : (f.type || "string");
    header.append(lbl, badge);
    wrap.appendChild(header);

    const cur = formValues[f.fieldName];
    const onValueChange = (val) => {
        formValues[f.fieldName] = val;
        touchedFields.add(f.fieldName);
        wrap.classList.remove("is-invalid");
        const errEl = wrap.querySelector(".try-field-error");
        if (errEl) {
            errEl.textContent = "";
            errEl.classList.add("hidden");
        }
        syncFormToUrlAndBody();
    };

    if (f.widgetType === "SELECT" && Array.isArray(f.enumValues) && f.enumValues.length > 0) {
        const sel = document.createElement("select");
        sel.id = inputId;
        const blank = document.createElement("option");
        blank.value = "";
        blank.textContent = f.required ? "— Select —" : "— Optional —";
        sel.appendChild(blank);
        for (const optVal of f.enumValues) {
            const opt = document.createElement("option");
            opt.value = optVal;
            opt.textContent = optVal;
            sel.appendChild(opt);
        }
        sel.value = cur == null ? "" : String(cur);
        sel.addEventListener("change", () => onValueChange(sel.value));
        wrap.appendChild(sel);
    } else if (f.widgetType === "CHECKBOX" || f.type === "boolean") {
        const cbRow = document.createElement("label");
        cbRow.className = "try-form-check";
        const cb = document.createElement("input");
        cb.type = "checkbox";
        cb.id = inputId;
        cb.checked = cur === true || cur === "true" || cur === "1";
        cb.addEventListener("change", () => onValueChange(cb.checked));
        const txt = document.createElement("span");
        txt.textContent = cb.checked ? "true" : "false";
        cb.addEventListener("change", () => {
            txt.textContent = cb.checked ? "true" : "false";
        });
        cbRow.append(cb, txt);
        wrap.appendChild(cbRow);
    } else if (f.widgetType === "JSON_EDITOR") {
        const bar = document.createElement("div");
        bar.className = "try-form-json-bar";
        const status = document.createElement("span");
        status.className = "form-widget-json-status";
        const fmtBtn = document.createElement("button");
        fmtBtn.type = "button";
        fmtBtn.className = "btn-mini";
        fmtBtn.textContent = "Format";
        bar.append(status, fmtBtn);

        const ta = document.createElement("textarea");
        ta.id = inputId;
        ta.className = "try-form-json-input";
        ta.rows = f.section === "RAW_BODY" ? 5 : 3;
        ta.spellcheck = false;
        ta.value = cur == null || cur === ""
            ? ""
            : (typeof cur === "string" ? cur : JSON.stringify(cur, null, 2));
        ta.placeholder = f.type === "array" ? "[]" : "{}";

        const refreshBadge = () => {
            const txt = ta.value.trim();
            if (!txt) {
                status.textContent = "Empty";
                status.className = "form-widget-json-status";
                return;
            }
            try {
                JSON.parse(txt);
                status.textContent = "Valid JSON";
                status.className = "form-widget-json-status is-ok";
            } catch {
                status.textContent = "Invalid JSON";
                status.className = "form-widget-json-status is-err";
            }
        };
        refreshBadge();

        fmtBtn.addEventListener("click", () => {
            const txt = ta.value.trim();
            if (!txt) return;
            try {
                const parsed = JSON.parse(txt);
                ta.value = JSON.stringify(parsed, null, 2);
                refreshBadge();
                onValueChange(parsed);
            } catch {
                refreshBadge();
            }
        });
        ta.addEventListener("input", () => {
            refreshBadge();
            const txt = ta.value.trim();
            if (!txt) {
                onValueChange("");
                return;
            }
            try {
                onValueChange(JSON.parse(txt));
            } catch {
                onValueChange(ta.value);
            }
        });
        wrap.append(bar, ta);
    } else if (f.widgetType === "TEXT_AREA") {
        const ta = document.createElement("textarea");
        ta.id = inputId;
        ta.rows = 2;
        ta.value = cur == null ? "" : String(cur);
        ta.placeholder = f.description || f.name;
        ta.addEventListener("input", () => onValueChange(ta.value));
        wrap.appendChild(ta);
    } else {
        const input = document.createElement("input");
        input.id = inputId;
        if (f.widgetType === "NUMBER_INPUT" || f.type === "integer" || f.type === "number") {
            input.type = "number";
            input.step = f.type === "integer" ? "1" : "any";
            if (f.min != null) input.min = String(f.min);
            if (f.max != null) input.max = String(f.max);
        } else if (f.widgetType === "DATE_PICKER") {
            input.type = "date";
        } else if (f.widgetType === "DATETIME_PICKER") {
            input.type = "datetime-local";
        } else {
            input.type = "text";
        }
        input.value = cur == null ? "" : String(cur);
        input.placeholder = f.description || f.name;
        input.addEventListener("input", () => onValueChange(input.value));
        input.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                e.preventDefault();
                void sendTryRequest();
            }
        });
        wrap.appendChild(input);
    }

    if (f.description) {
        const hint = document.createElement("div");
        hint.className = "try-field-hint";
        hint.textContent = f.description;
        wrap.appendChild(hint);
    }

    const errEl = document.createElement("div");
    errEl.className = "try-field-error hidden";
    wrap.appendChild(errEl);
    return wrap;
}

function updateEndpointDescription(desc) {
    if (!els.tryEndpointDesc) return;
    const text = desc?.description || "";
    els.tryEndpointDesc.textContent = text;
    els.tryEndpointDesc.classList.toggle("hidden", !text);
}

function normalizeFieldForStructure(f) {
    return {
        section: f?.section ?? null,
        name: f?.name ?? null,
        fieldName: f?.fieldName ?? null,
        jsonPath: f?.jsonPath ?? null,
        label: f?.label ?? null,
        type: f?.type ?? null,
        format: f?.format ?? null,
        widgetType: f?.widgetType ?? null,
        required: Boolean(f?.required),
        description: f?.description ?? null,
        enumValues: Array.isArray(f?.enumValues) ? f.enumValues.map(String) : null,
        min: f?.min ?? null,
        max: f?.max ?? null,
        minLength: f?.minLength ?? null,
        maxLength: f?.maxLength ?? null,
        pattern: f?.pattern ?? null
    };
}

function descriptorFormSignature(desc) {
    if (!desc) return "";
    return JSON.stringify({
        bodyMode: desc.bodyMode || "NONE",
        pathParams: (desc.pathParams || []).map(normalizeFieldForStructure),
        queryParams: (desc.queryParams || []).map(normalizeFieldForStructure),
        bodyFields: (desc.bodyFields || []).map(normalizeFieldForStructure)
    });
}

function captureLiveTryFormDomValues() {
    if (!els.tryFormPane || !activeDescriptor) return;
    const allFields = [
        ...(activeDescriptor.pathParams || []),
        ...(activeDescriptor.queryParams || []),
        ...(activeDescriptor.bodyFields || [])
    ];
    for (const f of allFields) {
        const el = document.getElementById(`try-field-${f.fieldName}`);
        if (!el || !els.tryFormPane.contains(el)) continue;
        const cur = formValues[f.fieldName];
        if (f.widgetType === "CHECKBOX" || f.type === "boolean") {
            if (el instanceof HTMLInputElement) {
                const curChecked = cur === true || cur === "true" || cur === "1";
                if (el.checked !== curChecked) {
                    formValues[f.fieldName] = el.checked;
                    touchedFields.add(f.fieldName);
                }
            }
        } else if (f.widgetType === "JSON_EDITOR") {
            const curText = cur == null || cur === ""
                ? ""
                : (typeof cur === "string" ? cur : JSON.stringify(cur, null, 2));
            if (el.value !== curText) {
                const trimmed = el.value.trim();
                if (!trimmed) {
                    formValues[f.fieldName] = "";
                } else {
                    try {
                        formValues[f.fieldName] = JSON.parse(trimmed);
                    } catch {
                        formValues[f.fieldName] = el.value;
                    }
                }
                touchedFields.add(f.fieldName);
            }
        } else {
            const curText = cur == null ? "" : String(cur);
            if (el.value !== curText) {
                formValues[f.fieldName] = el.value;
                touchedFields.add(f.fieldName);
            }
        }
    }
}

function syncUntouchedTryFormInputs(desc) {
    if (!els.tryFormPane || !desc) return;
    const allFields = [
        ...(desc.pathParams || []),
        ...(desc.queryParams || []),
        ...(desc.bodyFields || [])
    ];
    for (const f of allFields) {
        if (touchedFields.has(f.fieldName)) continue;
        const el = document.getElementById(`try-field-${f.fieldName}`);
        if (!el || !els.tryFormPane.contains(el) || el === document.activeElement) continue;
        const cur = formValues[f.fieldName];
        if (f.widgetType === "CHECKBOX" || f.type === "boolean") {
            if (el instanceof HTMLInputElement) {
                const checked = cur === true || cur === "true" || cur === "1";
                el.checked = checked;
                const labelSpan = el.parentElement?.querySelector("span");
                if (labelSpan) labelSpan.textContent = checked ? "true" : "false";
            }
        } else if (f.widgetType === "JSON_EDITOR") {
            const nextText = cur == null || cur === ""
                ? ""
                : (typeof cur === "string" ? cur : JSON.stringify(cur, null, 2));
            if (el.value !== nextText) {
                el.value = nextText;
                const fieldWrap = el.closest(".try-form-field");
                const status = fieldWrap?.querySelector(".form-widget-json-status");
                if (status) {
                    const trimmed = nextText.trim();
                    if (!trimmed) {
                        status.textContent = "Empty";
                        status.className = "form-widget-json-status";
                    } else {
                        try {
                            JSON.parse(trimmed);
                            status.textContent = "Valid JSON";
                            status.className = "form-widget-json-status is-ok";
                        } catch {
                            status.textContent = "Invalid JSON";
                            status.className = "form-widget-json-status is-err";
                        }
                    }
                }
            }
        } else {
            const nextText = cur == null ? "" : String(cur);
            if (el.value !== nextText) {
                el.value = nextText;
            }
        }
    }
}

async function fetchEnrichedFormSpec(url, seq) {
    const res = await apiJson(url, {
        isMutation: false,
        skipDisconnectModal: true
    });
    if (seq !== specFetchSeq || !res.ok || !res.data || typeof res.data !== "object") {
        return;
    }
    if (tryMode === "form") {
        captureLiveTryFormDomValues();
    }
    const prevSignature = descriptorFormSignature(activeDescriptor);
    const prevValuesJson = JSON.stringify(formValues);
    activeDescriptor = res.data;
    updateEndpointDescription(activeDescriptor);
    seedFormValues(activeDescriptor, { preserveTouched: true });
    const structureChanged = descriptorFormSignature(activeDescriptor) !== prevSignature;
    const valuesChanged = JSON.stringify(formValues) !== prevValuesJson;
    if (tryMode === "form") {
        if (structureChanged) {
            renderTryForm();
        } else if (valuesChanged) {
            syncUntouchedTryFormInputs(activeDescriptor);
        }
    }
    if (tryMode === "form" && touchedFields.size === 0 && (structureChanged || valuesChanged)) {
        syncFormToUrlAndBody();
    }
}

export function openHostedTryEndpoint(endpointRow) {
    const method = (endpointRow.method || "GET").toUpperCase();
    state.tryTarget = { mode: "hosted", method, row: endpointRow };
    els.tryMethodBadge.textContent = method;
    els.tryMethodBadge.className = `method-badge ${method}`;

    const seq = ++specFetchSeq;
    touchedFields = new Set();
    lastResponsePayload = null;
    resetTryEtagUi();
    setRespViewMode("json");
    if (els.tryRespViewToggle) els.tryRespViewToggle.classList.add("hidden");

    activeDescriptor = buildClientEndpointDescriptor("hosted", endpointRow, null);
    updateEndpointDescription(activeDescriptor);
    seedFormValues(activeDescriptor, { preserveTouched: false });
    syncFormToUrlAndBody();
    renderTryForm();
    setTryMode("form", { sync: false });

    els.tryStatusBadge.textContent = "Ready";
    els.tryStatusBadge.className = "status-badge";
    els.tryResponseBody.textContent = "Click \"Send Request\" to invoke this hosted Cell endpoint.";
    openWorkspacePanel(els.tryEndpoint);

    if (endpointRow.endpointId) {
        void fetchEnrichedFormSpec(`/api/v1/endpoints/${encodeURIComponent(endpointRow.endpointId)}/form-spec`, seq);
    }
}

export function openRestProxyTryEndpoint(restId, operation) {
    const method = (operation.method || "POST").toUpperCase();
    state.tryTarget = { mode: "rest-proxy", restId, method, operation };
    els.tryMethodBadge.textContent = method;
    els.tryMethodBadge.className = `method-badge ${method}`;

    const seq = ++specFetchSeq;
    touchedFields = new Set();
    lastResponsePayload = null;
    resetTryEtagUi();
    setRespViewMode("json");
    if (els.tryRespViewToggle) els.tryRespViewToggle.classList.add("hidden");

    activeDescriptor = buildClientEndpointDescriptor("rest-proxy", operation, restId);
    updateEndpointDescription(activeDescriptor);
    seedFormValues(activeDescriptor, { preserveTouched: false });
    syncFormToUrlAndBody();
    renderTryForm();
    setTryMode("form", { sync: false });

    els.tryStatusBadge.textContent = `Proxy via rest:${restId}`;
    els.tryStatusBadge.className = "status-badge";
    els.tryResponseBody.textContent = `Click "Send Request" to proxy ${method} via rest:${restId} (server-side auth applied automatically).`;
    openWorkspacePanel(els.tryEndpoint);

    if (operation.name) {
        void fetchEnrichedFormSpec(
            `/api/v1/rest/${encodeURIComponent(restId)}/operations/${encodeURIComponent(operation.name)}/form-spec`,
            seq
        );
    }
}

export async function sendTryRequest() {
    if (!state.tryTarget) return;
    const method = state.tryTarget.method;

    let rawInput = els.tryUrlInput.value.trim();
    let formBodyPayload = undefined;
    let formHasBody = false;
    let usingFormPayload = false;

    if (tryMode === "form" && activeDescriptor) {
        const callCfg = descriptorToCallConfig(activeDescriptor);
        const built = buildStructuredEndpointRequest(callCfg, formValues);
        if (!built.ok) {
            paintTryFormErrors(built.errors, built.firstField);
            els.tryStatusBadge.textContent = "Invalid input";
            els.tryStatusBadge.className = "status-badge err";
            els.tryResponseBody.textContent = Object.values(built.errors).join("\n");
            updateResponseDisplay(null);
            return;
        }
        clearTryFormErrors();
        const prefix = activeDescriptor.scope === "HOSTED" ? dsUrl("/endpoints") : "";
        rawInput = `${prefix}${built.resolvedPath}${built.queryString}`;
        suppressUrlInputSync = true;
        els.tryUrlInput.value = rawInput;
        suppressUrlInputSync = false;
        formBodyPayload = built.body;
        formHasBody = built.hasBody;
        usingFormPayload = true;
    }

    if (state.tryTarget.mode === "rest-proxy") {
        const [pathPart, queryPart] = rawInput.split("?", 2);
        const queryParams = {};
        if (queryPart) {
            for (const [k, v] of new URLSearchParams(queryPart).entries()) {
                queryParams[k] = v;
            }
        }
        let bodyPayload = null;
        if (method !== "GET" && method !== "HEAD") {
            if (usingFormPayload) {
                bodyPayload = formHasBody ? formBodyPayload : null;
            } else if (getTryBodyValue().trim()) {
                try {
                    bodyPayload = JSON.parse(getTryBodyValue());
                } catch (err) {
                    els.tryStatusBadge.textContent = "Invalid JSON";
                    els.tryStatusBadge.className = "status-badge err";
                    els.tryResponseBody.textContent = err.message;
                    updateResponseDisplay(null);
                    return;
                }
            }
        }
        const conditionalHeaders = buildConditionalHeaders(method);
        els.tryStatusBadge.textContent = "Sending…";
        els.tryStatusBadge.className = "status-badge";
        const proxyReq = {
            method,
            path: pathPart || "/",
            queryParams,
            body: bodyPayload
        };
        if (Object.keys(conditionalHeaders).length > 0) {
            proxyReq.headers = conditionalHeaders;
        }
        const res = await apiJson(`/api/v1/rest/${encodeURIComponent(state.tryTarget.restId)}/proxy`, {
            method: "POST",
            body: JSON.stringify(proxyReq),
            actionLabel: `Proxy ${method} ${pathPart || "/"}`,
            retryFn: () => sendTryRequest(),
            isMutation: method !== "GET" && method !== "HEAD"
        });
        if (res.networkError) {
            els.tryStatusBadge.textContent = "Disconnected";
            els.tryStatusBadge.className = "status-badge err";
            els.tryResponseBody.textContent = res.data?.error || "Unable to reach Site Engine server.";
            updateResponseDisplay(null);
            return;
        }
        const upstreamStatus = res.data?.statusCode ?? res.status;
        const ok = Boolean((res.data?.success ?? res.ok) || upstreamStatus === 304);
        const respEtag = findHeaderIgnoreCase(res.data?.headers, "ETag") || res.etag || null;
        setTryResponseEtag(respEtag);
        if (upstreamStatus === 304) {
            els.tryStatusBadge.textContent = "HTTP 304 (Not Modified)";
            els.tryStatusBadge.className = "status-badge ok";
            els.tryResponseBody.textContent = respEtag
                ? `Not Modified (ETag ${respEtag} matched).`
                : "Not Modified (cached representation is still current).";
            updateResponseDisplay(null);
            return;
        }
        const payload = res.data?.body ?? res.data;
        els.tryStatusBadge.textContent = `HTTP ${upstreamStatus}`;
        els.tryStatusBadge.className = `status-badge ${ok ? "ok" : "err"}`;
        els.tryResponseBody.textContent = JSON.stringify(payload, null, 2);
        updateResponseDisplay(payload);
        return;
    }

    const opts = {
        method,
        headers: buildConditionalHeaders(method),
        actionLabel: `Invoke ${method} ${rawInput}`,
        retryFn: () => sendTryRequest(),
        isMutation: method !== "GET" && method !== "HEAD"
    };
    if (method !== "GET" && method !== "HEAD") {
        if (usingFormPayload) {
            if (formHasBody) opts.body = JSON.stringify(formBodyPayload);
        } else if (getTryBodyValue().trim()) {
            opts.body = getTryBodyValue();
        }
    }
    const res = await apiJson(rawInput, opts);
    if (res.networkError) {
        els.tryStatusBadge.textContent = "Disconnected";
        els.tryStatusBadge.className = "status-badge err";
        els.tryResponseBody.textContent = res.data?.error || "Unable to reach Site Engine server.";
        updateResponseDisplay(null);
        return;
    }
    setTryResponseEtag(res.etag || null);
    if (res.status === 304 || res.notModified) {
        els.tryStatusBadge.textContent = "HTTP 304 (Not Modified)";
        els.tryStatusBadge.className = "status-badge ok";
        els.tryResponseBody.textContent = res.etag
            ? `Not Modified (ETag ${res.etag} matched).`
            : "Not Modified (cached representation is still current).";
        updateResponseDisplay(null);
        return;
    }
    els.tryStatusBadge.textContent = `HTTP ${res.status}`;
    els.tryStatusBadge.className = `status-badge ${res.ok ? "ok" : "err"}`;
    els.tryResponseBody.textContent = JSON.stringify(res.data, null, 2);
    updateResponseDisplay(res.data);
}

function findHeaderIgnoreCase(headers, targetName) {
    if (!headers || typeof headers !== "object") return null;
    const lower = String(targetName).toLowerCase();
    for (const [k, v] of Object.entries(headers)) {
        if (k.toLowerCase() === lower) return v || null;
    }
    return null;
}

function buildConditionalHeaders(method) {
    const raw = (els.tryEtagInput?.value || "").trim();
    if (!raw) return {};
    const upper = String(method || "GET").toUpperCase();
    if (upper === "GET" || upper === "HEAD") {
        return { "If-None-Match": raw };
    }
    if (upper === "PUT" || upper === "PATCH" || upper === "DELETE") {
        return { "If-Match": raw };
    }
    return {};
}

function setTryResponseEtag(etag) {
    lastResponseEtag = etag ? String(etag).trim() : null;
    if (els.tryEtagBadge) {
        if (lastResponseEtag) {
            els.tryEtagBadge.textContent = `ETag ${lastResponseEtag}`;
            els.tryEtagBadge.classList.remove("hidden");
        } else {
            els.tryEtagBadge.textContent = "";
            els.tryEtagBadge.classList.add("hidden");
        }
    }
    if (els.tryUseLastEtagBtn) {
        els.tryUseLastEtagBtn.classList.toggle("hidden", !lastResponseEtag);
    }
}

function resetTryEtagUi() {
    setTryResponseEtag(null);
    if (els.tryEtagInput) els.tryEtagInput.value = "";
}

export function wireTryEndpointEvents() {
    ensureTryBodyEditor();
    // Try endpoint events
    els.tryCloseBtn.addEventListener("click", () => closeWorkspacePanel(els.tryEndpoint));
    els.trySendBtn.addEventListener("click", () => void sendTryRequest());
    els.tryUseLastEtagBtn?.addEventListener("click", () => {
        if (els.tryEtagInput && lastResponseEtag) {
            els.tryEtagInput.value = lastResponseEtag;
        }
    });
    els.tryModeFormBtn?.addEventListener("click", () => setTryMode("form"));
    els.tryModeRawBtn?.addEventListener("click", () => setTryMode("raw"));
    els.tryRespJsonBtn?.addEventListener("click", () => setRespViewMode("json"));
    els.tryRespTableBtn?.addEventListener("click", () => setRespViewMode("table"));
    els.tryUrlInput?.addEventListener("input", () => {
        if (suppressUrlInputSync || tryMode !== "form") return;
        syncRawIntoFormValues({ includeBody: false });
        renderTryForm();
    });
    els.tryGenerateFormBtn?.addEventListener("click", () => {
        if (!state.tryTarget) return;
        if (tryMode === "raw") {
            syncRawIntoFormValues({ includeBody: true });
        }
        const initialVals = { ...formValues };
        void appActions.openEndpointFormGenerator?.(state.tryTarget, initialVals);
    });
}
