import { TEXT_POPUP_ICON_SVG } from "./constants.js";
import { els } from "./dom.js";
import { state } from "./state.js";
import { getActiveDatasourceId, getCustomTypeDef } from "./utils.js";
import { apiJson } from "./api.js";
import { findColumnLookup } from "./grid-model.js";

export function queryRowValueInputs(rowEl) {
    if (!rowEl) return [];
    return Array.from(rowEl.querySelectorAll("input[data-col-name], select[data-col-name], textarea[data-col-name]"))
        .filter(el => !el.classList.contains("col-filter-input") && !el.classList.contains("col-filter-select"));
}

export function collectRowContextFromTr(tr) {
    const ctx = {};
    if (!tr) return ctx;
    queryRowValueInputs(tr).forEach(el => {
        const name = el.dataset.colName;
        if (!name) return;
        if (el.type === "checkbox") {
            ctx[name] = Boolean(el.checked);
        } else {
            ctx[name] = el.value === "" ? null : el.value;
        }
    });
    return ctx;
}

export async function fetchLookupOptions(colName, query = "", rowContext = {}, adhocLookup = null, bypassCache = false) {
    if (!state.activeView && !adhocLookup) return [];
    const dsId = getActiveDatasourceId() || state.activeView?.id;
    const tableName = state.activeView?.table;
    const ctxKey = adhocLookup?.sourceType === "CODE" ? JSON.stringify(rowContext || {}) : "";
    const cacheKey = `${dsId || ""}::${tableName || ""}::${colName}::${query || ""}::${ctxKey}`;
    if (!adhocLookup && !bypassCache && Array.isArray(state.lookupOptionsCache[cacheKey])) {
        return state.lookupOptionsCache[cacheKey];
    }
    const res = await apiJson("/api/v1/lookups/options", {
        method: "POST",
        body: JSON.stringify({
            datasourceId: dsId,
            tableName,
            columnName: colName,
            query: query || "",
            limit: 100,
            rowContext: rowContext || {},
            lookup: adhocLookup || null
        }),
        skipDisconnectModal: true,
        isMutation: false
    });
    if (!res.ok) return [];
    const opts = Array.isArray(res.data?.options) ? res.data.options : [];
    if (!adhocLookup) {
        state.lookupOptionsCache[cacheKey] = opts;
    }
    return opts;
}

const mountedLookupDatalistIds = new Set();

export function cleanupLookupDatalists() {
    for (const dlId of mountedLookupDatalistIds) {
        const el = document.getElementById(dlId);
        if (el) el.remove();
    }
    mountedLookupDatalistIds.clear();
}

export function attachDatalistForLookup(inputEl, colName, lookup, rawId) {
    const dlId = `dl-${String(rawId).replace(/[^a-zA-Z0-9_-]/g, "_")}`;
    let dl = document.getElementById(dlId);
    if (!dl) {
        dl = document.createElement("datalist");
        dl.id = dlId;
        document.body.appendChild(dl);
    }
    mountedLookupDatalistIds.add(dlId);
    inputEl.setAttribute("list", dlId);
    const loadList = async () => {
        if (lookup.sourceType === "STATIC" && Array.isArray(lookup.staticOptions)) {
            dl.innerHTML = "";
            for (const opt of lookup.staticOptions) {
                const o = document.createElement("option");
                o.value = opt.value ?? "";
                o.label = opt.label || String(opt.value ?? "");
                dl.appendChild(o);
            }
            return;
        }
        const opts = await fetchLookupOptions(colName, "", {});
        dl.innerHTML = "";
        for (const opt of opts) {
            const o = document.createElement("option");
            o.value = opt.value ?? "";
            o.label = opt.label || String(opt.value ?? "");
            dl.appendChild(o);
        }
    };
    inputEl.addEventListener("focus", () => { void loadList(); }, { once: true });
}

export function closeLookupDropdown() {
    if (!state.activeLookupDropdown) return;
    const { el, cleanup } = state.activeLookupDropdown;
    state.activeLookupDropdown = null;
    if (typeof cleanup === "function") cleanup();
    if (el && el.parentNode) el.parentNode.removeChild(el);
}

export function resolveLiveLookupTarget(tr, mainInputEl, rowMeta) {
    if (mainInputEl && mainInputEl.isConnected && (!tr || tr.isConnected)) {
        return { tr, inputEl: mainInputEl };
    }
    const inRecordMode = state.gridLayoutMode === "record"
        || Boolean(els.recordView && !els.recordView.classList.contains("hidden"));
    const scopeRoot = inRecordMode ? els.recordView : els.gridBody;
    if (!scopeRoot || !rowMeta) {
        return { tr, inputEl: mainInputEl };
    }
    let liveTr = null;
    if (inRecordMode) {
        if (rowMeta.isNew && rowMeta.tempId != null && rowMeta.tempId !== "") {
            liveTr = scopeRoot.querySelector(`[data-record-scope="true"].new-row[data-temp-id="${CSS.escape(String(rowMeta.tempId))}"]`);
        } else if (rowMeta.pkKey != null && rowMeta.pkKey !== "") {
            liveTr = scopeRoot.querySelector(`[data-record-scope="true"][data-pk-key="${CSS.escape(String(rowMeta.pkKey))}"]`);
        } else {
            liveTr = scopeRoot.querySelector(`[data-record-scope="true"]`);
        }
    } else if (rowMeta.isNew && rowMeta.tempId != null && rowMeta.tempId !== "") {
        liveTr = scopeRoot.querySelector(`tr.new-row[data-temp-id="${CSS.escape(String(rowMeta.tempId))}"]`);
    } else if (rowMeta.pkKey != null && rowMeta.pkKey !== "") {
        liveTr = scopeRoot.querySelector(`tr[data-pk-key="${CSS.escape(String(rowMeta.pkKey))}"]`);
    } else if (rowMeta.rowIdx != null && rowMeta.rowIdx !== "") {
        const match = scopeRoot.querySelector(
            `[data-row-idx="${CSS.escape(String(rowMeta.rowIdx))}"][data-col-name="${CSS.escape(String(rowMeta.colName))}"]`
        );
        liveTr = match ? match.closest("tr") : null;
    }
    const targetTr = liveTr || (tr && tr.isConnected ? tr : null) || tr;
    let liveInput = mainInputEl && mainInputEl.isConnected ? mainInputEl : null;
    if (!liveInput && targetTr && rowMeta.colName) {
        liveInput = queryRowValueInputs(targetTr)
            .find(el => el.dataset.colName && el.dataset.colName.toLowerCase() === String(rowMeta.colName).toLowerCase()) || null;
    }
    return { tr: targetTr, inputEl: liveInput || mainInputEl };
}

export function applyLookupOptionToRow(opt, tr, mainInputEl, colName, rowMeta = null) {
    const resolved = resolveLiveLookupTarget(tr, mainInputEl, rowMeta);
    const liveTr = resolved.tr;
    const liveMainInput = resolved.inputEl;
    if (liveMainInput) {
        liveMainInput.value = opt.value == null ? "" : String(opt.value);
        liveMainInput.dispatchEvent(new Event("input", { bubbles: true }));
    }

    const mapped = opt.values || {};
    for (const [targetCol, mappedVal] of Object.entries(mapped)) {
        if (!targetCol || targetCol.toLowerCase() === String(colName).toLowerCase()) continue;
        if (!liveTr) continue;
        const sibling = queryRowValueInputs(liveTr)
            .find(el => el.dataset.colName && el.dataset.colName.toLowerCase() === targetCol.toLowerCase());
        if (!sibling) continue;
        if (sibling.type === "checkbox") {
            sibling.checked = Boolean(mappedVal);
            sibling.dispatchEvent(new Event("change", { bubbles: true }));
        } else {
            sibling.value = mappedVal == null ? "" : String(mappedVal);
            sibling.dispatchEvent(new Event("input", { bubbles: true }));
        }
    }
}

export async function openLookupDropdown(inputEl, tr, col, lookup) {
    const rowMeta = {
        isNew: Boolean(tr && tr.classList.contains("new-row")),
        tempId: tr?.dataset?.tempId ?? null,
        pkKey: tr?.dataset?.pkKey ?? null,
        rowIdx: inputEl?.dataset?.rowIdx ?? null,
        colName: col.name
    };
    const currentLive = resolveLiveLookupTarget(tr, inputEl, rowMeta);
    const activeInputEl = currentLive.inputEl || inputEl;
    const activeTr = currentLive.tr || tr;

    if (state.activeLookupDropdown && state.activeLookupDropdown.inputEl === activeInputEl) {
        closeLookupDropdown();
        return;
    }
    closeLookupDropdown();

    const rect = activeInputEl.getBoundingClientRect();
    const dropdown = document.createElement("div");
    dropdown.className = "lookup-dropdown";
    dropdown.dataset.colName = col.name;
    const width = Math.max(260, Math.min(440, rect.width + 80));
    const spaceBelow = window.innerHeight - rect.bottom;
    dropdown.style.width = `${width}px`;
    dropdown.style.left = `${Math.max(8, Math.min(rect.left, window.innerWidth - width - 8))}px`;
    if (spaceBelow < 220 && rect.top > 240) {
        dropdown.style.bottom = `${window.innerHeight - rect.top + 4}px`;
    } else {
        dropdown.style.top = `${Math.min(window.innerHeight - 60, rect.bottom + 2)}px`;
    }

    const head = document.createElement("div");
    head.className = "lookup-dropdown-head";
    const searchInput = document.createElement("input");
    searchInput.type = "text";
    searchInput.className = "lookup-search-input";
    searchInput.placeholder = lookup.sourceType === "FOREIGN_KEY"
        ? `Search ${lookup.targetTable || col.name}…`
        : `Search ${col.name} (${lookup.sourceType})…`;
    head.appendChild(searchInput);

    const listEl = document.createElement("div");
    listEl.className = "lookup-options-list";
    listEl.innerHTML = `<div class="lookup-empty">Loading options…</div>`;

    dropdown.append(head, listEl);
    document.body.appendChild(dropdown);

    const onOutsideClick = (e) => {
        const live = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
        if (dropdown.contains(e.target) || e.target === live.inputEl || e.target.closest(".lookup-picker-btn")) {
            return;
        }
        closeLookupDropdown();
    };
    const onEscape = (e) => {
        if (e.key === "Escape") {
            const live = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
            closeLookupDropdown();
            if (live.inputEl) live.inputEl.focus();
        }
    };
    window.addEventListener("mousedown", onOutsideClick, true);
    window.addEventListener("keydown", onEscape, true);

    state.activeLookupDropdown = {
        el: dropdown,
        inputEl: activeInputEl,
        tr: activeTr,
        cleanup: () => {
            window.removeEventListener("mousedown", onOutsideClick, true);
            window.removeEventListener("keydown", onEscape, true);
        }
    };

    let fetchSeq = 0;
    const renderOptions = async (queryText) => {
        const seq = ++fetchSeq;
        const liveBefore = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
        const rowContext = collectRowContextFromTr(liveBefore.tr);
        const options = await fetchLookupOptions(col.name, queryText, rowContext, null, lookup.sourceType === "CODE");
        if (seq !== fetchSeq) return;
        if (!state.activeLookupDropdown || state.activeLookupDropdown.el !== dropdown) return;
        listEl.innerHTML = "";
        if (!options.length) {
            listEl.innerHTML = `<div class="lookup-empty">No matching options</div>`;
            return;
        }
        const liveNow = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
        const currentVal = String(liveNow.inputEl?.value ?? "");
        for (const opt of options) {
            const btn = document.createElement("button");
            btn.type = "button";
            btn.className = "lookup-option-item";
            const optValStr = opt.value == null ? "" : String(opt.value);
            btn.dataset.value = optValStr;
            if (currentVal !== "" && currentVal === optValStr) {
                btn.classList.add("is-selected");
            }
            const labelSpan = document.createElement("span");
            labelSpan.className = "lookup-opt-label";
            labelSpan.textContent = opt.label || optValStr;
            const valSpan = document.createElement("span");
            valSpan.className = "lookup-opt-val";
            valSpan.textContent = optValStr;
            btn.append(labelSpan, valSpan);
            btn.addEventListener("click", (e) => {
                e.preventDefault();
                e.stopPropagation();
                const liveTarget = resolveLiveLookupTarget(activeTr, activeInputEl, rowMeta);
                applyLookupOptionToRow(opt, liveTarget.tr, liveTarget.inputEl, col.name, rowMeta);
                closeLookupDropdown();
                if (liveTarget.inputEl) liveTarget.inputEl.focus();
            });
            listEl.appendChild(btn);
        }
    };

    let debounceTimer = null;
    searchInput.addEventListener("input", () => {
        if (debounceTimer) window.clearTimeout(debounceTimer);
        debounceTimer = window.setTimeout(() => { void renderOptions(searchInput.value); }, 140);
    });
    searchInput.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            const firstOpt = listEl.querySelector(".lookup-option-item");
            if (firstOpt) {
                e.preventDefault();
                firstOpt.click();
            }
        }
    });

    searchInput.focus({ preventScroll: true });
    await renderOptions("");
}

export function appendCellInputWithOptionalLookup(td, tr, col, inputEl) {
    const lookup = findColumnLookup(col.name);
    if (!lookup) {
        td.appendChild(inputEl);
        return;
    }
    const wrap = document.createElement("div");
    wrap.className = "cell-lookup-wrap";
    const pickerBtn = document.createElement("button");
    pickerBtn.type = "button";
    pickerBtn.className = "lookup-picker-btn";
    pickerBtn.tabIndex = -1;
    pickerBtn.textContent = "▾";
    pickerBtn.title = lookup.sourceType === "FOREIGN_KEY"
        ? `Pick ${col.name} from ${lookup.targetTable} (FK)`
        : `Pick ${col.name} (${lookup.sourceType} lookup)`;
    pickerBtn.setAttribute("aria-label", `Lookup options for ${col.name}`);
    pickerBtn.addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        void openLookupDropdown(inputEl, tr, col, lookup);
    });
    inputEl.addEventListener("keydown", (e) => {
        if (e.altKey && e.key === "ArrowDown") {
            e.preventDefault();
            void openLookupDropdown(inputEl, tr, col, lookup);
        }
    });
    wrap.append(inputEl, pickerBtn);
    td.appendChild(wrap);
}

export function isStringAttributeColumn(col) {
    const t = String(col?.datasheetType || "").toUpperCase();
    return t === "STRING" || t === "TEXT" || t === "UNKNOWN";
}

export function defaultTooltipForCellInput(col) {
    const customDef = getCustomTypeDef(col?.customType);
    return customDef?.inputHint || customDef?.description || "";
}

export function applyStringValueToCellInput(input, rawVal, col = null) {
    if (!input) return;
    const str = rawVal == null ? "" : String(rawVal);
    input.dataset.rawValue = str;
    if (/[\r\n]/.test(str)) {
        input.value = str.replace(/\r?\n/g, " ⏎ ");
        input.readOnly = true;
        input.classList.add("is-multiline");
        input.title = "Multi-line text — click the popup text editor button (or press F2) to edit";
    } else {
        input.value = str;
        input.readOnly = false;
        input.classList.remove("is-multiline");
        input.title = defaultTooltipForCellInput(col);
    }
}

export function attachCellTextPopupButton(td, col, input, openFn) {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "cell-text-edit-btn";
    btn.tabIndex = -1;
    btn.innerHTML = TEXT_POPUP_ICON_SVG;
    btn.title = `Edit ${col.name} in text editor popup (F2)`;
    btn.setAttribute("aria-label", `Edit ${col.name} in text editor popup`);
    btn.addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        openFn();
    });
    input.addEventListener("keydown", (e) => {
        if (e.key === "F2" || (e.altKey && e.key === "Enter")) {
            e.preventDefault();
            e.stopPropagation();
            openFn();
        }
    });
    input.addEventListener("dblclick", (e) => {
        if (input.classList.contains("is-multiline")) {
            e.preventDefault();
            openFn();
        }
    });

    const existingWrap = td.querySelector(".cell-lookup-wrap, .cell-uuid-wrap");
    if (existingWrap) {
        existingWrap.appendChild(btn);
    } else {
        const wrap = document.createElement("div");
        wrap.className = "cell-text-wrap";
        input.replaceWith(wrap);
        wrap.append(input, btn);
    }
}
