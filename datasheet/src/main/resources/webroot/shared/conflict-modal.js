import { escapeHtml } from "./dom-utils.js";
import { focusModal, restoreModalFocus, trapModalFocus } from "./modal-a11y.js";

let modalEl = null;
let trapWired = false;
let activeResolve = null;
let activeKeyHandler = null;

function formatVal(val) {
    if (val === undefined) return "—";
    if (val === null) return "NULL";
    if (typeof val === "object") {
        try {
            return JSON.stringify(val);
        } catch {
            return String(val);
        }
    }
    return String(val);
}

function valuesEqual(a, b) {
    if (a === undefined && b === undefined) return true;
    if (a === null || b === null) return a === null && b === null;
    if (a === b) return true;
    if (typeof a === "object" || typeof b === "object") {
        try {
            return JSON.stringify(a) === JSON.stringify(b);
        } catch {
            return String(a) === String(b);
        }
    }
    if ((typeof a === "number" || typeof a === "string") && (typeof b === "number" || typeof b === "string")) {
        const sa = String(a).trim();
        const sb = String(b).trim();
        if (sa === sb) return true;
        if (sa !== "" && sb !== "") {
            const na = Number(sa);
            const nb = Number(sb);
            if (Number.isFinite(na) && Number.isFinite(nb) && na === nb) {
                return true;
            }
        }
    }
    return String(a) === String(b);
}

function lookupCI(obj, key) {
    if (!obj || typeof obj !== "object") return undefined;
    if (Object.prototype.hasOwnProperty.call(obj, key)) return obj[key];
    const lower = String(key).toLowerCase();
    for (const [k, v] of Object.entries(obj)) {
        if (k.toLowerCase() === lower) return v;
    }
    return undefined;
}

function hasKeyCI(obj, key) {
    if (!obj || typeof obj !== "object") return false;
    if (Object.prototype.hasOwnProperty.call(obj, key)) return true;
    const lower = String(key).toLowerCase();
    return Object.keys(obj).some(k => k.toLowerCase() === lower);
}

function ensureModalElement() {
    if (modalEl && document.body.contains(modalEl)) {
        return modalEl;
    }
    const existing = document.getElementById("row-conflict-modal");
    if (existing) {
        modalEl = existing;
    } else {
        modalEl = document.createElement("div");
        modalEl.id = "row-conflict-modal";
        modalEl.className = "modal hidden";
        modalEl.setAttribute("role", "dialog");
        modalEl.setAttribute("aria-modal", "true");
        modalEl.setAttribute("aria-labelledby", "row-conflict-title");
        modalEl.innerHTML = `
            <div class="modal-card conflict-modal-card">
                <div class="modal-header">
                    <h3 id="row-conflict-title">Concurrent Edit Conflict</h3>
                    <button id="conflict-close-btn" type="button" class="btn-icon" aria-label="Close conflict dialog">&times;</button>
                </div>
                <div class="modal-form modal-scroll conflict-modal-body">
                    <p id="conflict-summary" class="conflict-summary"></p>
                    <div id="conflict-diff-wrap" class="conflict-diff-wrap"></div>
                </div>
                <div class="modal-footer conflict-modal-footer">
                    <button id="conflict-cancel-btn" type="button" class="btn btn-secondary">Cancel</button>
                    <button id="conflict-reload-btn" type="button" class="btn btn-secondary">Reload Server Values</button>
                    <button id="conflict-overwrite-btn" type="button" class="btn btn-danger">Apply My Edits (Overwrite)</button>
                </div>
            </div>
        `;
        document.body.appendChild(modalEl);
    }
    if (!trapWired) {
        trapWired = true;
        modalEl.querySelector("#conflict-close-btn")?.addEventListener("click", () => finish("cancel"));
        modalEl.querySelector("#conflict-cancel-btn")?.addEventListener("click", () => finish("cancel"));
        modalEl.querySelector("#conflict-reload-btn")?.addEventListener("click", () => finish("reload"));
        modalEl.querySelector("#conflict-overwrite-btn")?.addEventListener("click", () => finish("overwrite"));
        modalEl.addEventListener("click", (e) => {
            if (e.target === modalEl) {
                finish("cancel");
            }
        });
    }
    return modalEl;
}

function finish(decision) {
    if (activeKeyHandler) {
        document.removeEventListener("keydown", activeKeyHandler, true);
        activeKeyHandler = null;
    }
    if (modalEl) {
        modalEl.classList.add("hidden");
        restoreModalFocus(modalEl);
    }
    const resolve = activeResolve;
    activeResolve = null;
    if (resolve) {
        resolve(decision);
    }
}

function buildDiffRows({ baselineRow, localEdits, serverRow, columns, mode }) {
    const orderedCols = [];
    const seen = new Set();
    const pushCol = (name) => {
        if (!name) return;
        const lower = String(name).toLowerCase();
        if (seen.has(lower)) return;
        seen.add(lower);
        orderedCols.push(String(name));
    };
    if (Array.isArray(columns)) {
        for (const c of columns) pushCol(typeof c === "string" ? c : c?.name);
    }
    for (const k of Object.keys(baselineRow || {})) pushCol(k);
    for (const k of Object.keys(localEdits || {})) pushCol(k);
    for (const k of Object.keys(serverRow || {})) pushCol(k);

    const rows = [];
    for (const col of orderedCols) {
        const baseVal = lookupCI(baselineRow, col);
        const serverVal = lookupCI(serverRow, col);
        const localEdited = mode === "update" && hasKeyCI(localEdits, col);
        const localVal = localEdited ? lookupCI(localEdits, col) : baseVal;
        const serverChanged = !valuesEqual(baseVal, serverVal);
        const localChanged = localEdited && !valuesEqual(baseVal, localVal);
        if (!serverChanged && !localChanged) {
            continue;
        }
        let status = "local";
        let statusLabel = "Your edit";
        if (serverChanged && localChanged) {
            if (!valuesEqual(serverVal, localVal)) {
                status = "conflict";
                statusLabel = "Conflict";
            } else {
                status = "remote";
                statusLabel = "Same change";
            }
        } else if (serverChanged) {
            status = "remote";
            statusLabel = "Changed remotely";
        }
        rows.push({ col, baseVal, serverVal, localVal, localEdited, status, statusLabel });
    }
    return rows;
}

/**
 * Displays the optimistic concurrency conflict resolution dialog.
 *
 * @param {Object} options
 * @param {string} [options.title]
 * @param {string} [options.pkLabel]
 * @param {boolean} [options.rowDeleted]
 * @param {"update"|"delete"} [options.mode]
 * @param {Record<string, any>} [options.baselineRow]
 * @param {Record<string, any>} [options.localEdits]
 * @param {Record<string, any>} [options.serverRow]
 * @param {Array<any>|null} [options.columns]
 * @returns {Promise<"reload"|"overwrite"|"cancel">}
 */
export function showRowConflictModal(options = {}) {
    if (activeResolve) {
        finish("cancel");
    }
    const {
        title = "Concurrent Edit Conflict",
        pkLabel = "",
        rowDeleted = false,
        mode = "update",
        baselineRow = {},
        localEdits = {},
        serverRow = {},
        columns = null
    } = options;

    const el = ensureModalElement();
    const titleEl = el.querySelector("#row-conflict-title");
    const summaryEl = el.querySelector("#conflict-summary");
    const diffWrap = el.querySelector("#conflict-diff-wrap");
    const reloadBtn = el.querySelector("#conflict-reload-btn");
    const overwriteBtn = el.querySelector("#conflict-overwrite-btn");

    if (titleEl) {
        titleEl.textContent = title;
    }

    if (rowDeleted) {
        if (summaryEl) {
            summaryEl.textContent = pkLabel
                ? `Row '${pkLabel}' was deleted by another user or process before your changes could be saved.`
                : "This row was deleted by another user or process before your changes could be saved.";
        }
        if (diffWrap) {
            diffWrap.innerHTML = `<div class="inline-status error">The row no longer exists on the server. Discard your local edits and reload to refresh the view.</div>`;
        }
        if (reloadBtn) reloadBtn.textContent = "Discard & Reload";
        if (overwriteBtn) overwriteBtn.classList.add("hidden");
    } else {
        if (summaryEl) {
            summaryEl.textContent = mode === "delete"
                ? `Row '${pkLabel}' was modified on the server since you loaded it. Review the latest server values before deleting.`
                : `Row '${pkLabel}' was modified on the server since you loaded it. Choose whether to reload the latest server values or apply your edits over them.`;
        }
        const diffRows = buildDiffRows({ baselineRow, localEdits, serverRow, columns, mode });
        if (diffWrap) {
            if (diffRows.length === 0) {
                diffWrap.innerHTML = `<div class="inline-status warn">The server row version changed (ETag mismatch), but no column value differences were detected.</div>`;
            } else {
                const bodyHtml = diffRows.map(r => `
                    <tr class="conflict-row-${escapeHtml(r.status)}">
                        <td class="conflict-col-name">${escapeHtml(r.col)}</td>
                        <td><span class="conflict-status-badge is-${escapeHtml(r.status)}">${escapeHtml(r.statusLabel)}</span></td>
                        <td class="conflict-val">${escapeHtml(formatVal(r.baseVal))}</td>
                        <td class="conflict-val conflict-val-server">${escapeHtml(formatVal(r.serverVal))}</td>
                        ${mode === "update" ? `<td class="conflict-val conflict-val-local">${escapeHtml(r.localEdited ? formatVal(r.localVal) : "(unchanged)")}</td>` : ""}
                    </tr>
                `).join("");
                diffWrap.innerHTML = `
                    <table class="conflict-diff-table">
                        <thead>
                            <tr>
                                <th>Column</th>
                                <th>Status</th>
                                <th>Original</th>
                                <th>Current Server</th>
                                ${mode === "update" ? "<th>Your Edit</th>" : ""}
                            </tr>
                        </thead>
                        <tbody>${bodyHtml}</tbody>
                    </table>
                `;
            }
        }
        if (reloadBtn) reloadBtn.textContent = "Reload Server Values";
        if (overwriteBtn) {
            overwriteBtn.classList.remove("hidden");
            overwriteBtn.textContent = mode === "delete" ? "Delete Anyway" : "Apply My Edits (Overwrite)";
        }
    }

    el.classList.remove("hidden");
    focusModal(el, reloadBtn);

    activeKeyHandler = (e) => {
        if (e.key === "Escape") {
            e.preventDefault();
            e.stopPropagation();
            finish("cancel");
        } else if (e.key === "Tab") {
            trapModalFocus(e, el);
        }
    };
    document.addEventListener("keydown", activeKeyHandler, true);

    return new Promise((resolve) => {
        activeResolve = resolve;
    });
}
