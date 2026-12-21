/**
 * Shared columnar grid renderer for Update dry-run and execution outcomes,
 * used by both the Workbench Update panel/modal and Form runtime action drawer.
 */
import { escapeHtml } from "./dom-utils.js";

function getOutcomeRowMap(outcome) {
    if (outcome?.mappedValues && typeof outcome.mappedValues === "object" && Object.keys(outcome.mappedValues).length > 0) {
        return outcome.mappedValues;
    }
    if (String(outcome?.action || "").toUpperCase() === "ERROR"
            && outcome?.inputRow && typeof outcome.inputRow === "object") {
        return outcome.inputRow;
    }
    return (outcome?.mappedValues && typeof outcome.mappedValues === "object") ? outcome.mappedValues : {};
}

function lookupEntryCI(obj, colName) {
    if (!obj || typeof obj !== "object") {
        return { found: false, value: undefined };
    }
    if (Object.prototype.hasOwnProperty.call(obj, colName)) {
        return { found: true, value: obj[colName] };
    }
    const target = String(colName).toLowerCase();
    for (const key of Object.keys(obj)) {
        if (key.toLowerCase() === target) {
            return { found: true, value: obj[key] };
        }
    }
    return { found: false, value: undefined };
}

function isNonBlank(val) {
    if (val === null || val === undefined) return false;
    if (typeof val === "string") return val.trim().length > 0;
    return true;
}

function valuesEqualForDiff(a, b) {
    const aNil = a === null || a === undefined;
    const bNil = b === null || b === undefined;
    if (aNil && bNil) return true;
    if (aNil || bNil) return false;
    if (a === b) return true;
    if (typeof a === "object" || typeof b === "object") {
        try {
            return JSON.stringify(a) === JSON.stringify(b);
        } catch {
            return false;
        }
    }
    if ((typeof a === "number" && typeof b === "string")
            || (typeof a === "string" && typeof b === "number")) {
        return String(a) === String(b);
    }
    return false;
}

function formatScalarHtml(val) {
    if (val === null || val === undefined) {
        return {
            html: `<span class="update-cell-null">NULL</span>`,
            title: "NULL",
            isNum: false,
            isCode: false
        };
    }
    if (typeof val === "object") {
        let s;
        try {
            s = JSON.stringify(val);
        } catch {
            s = String(val);
        }
        return {
            html: escapeHtml(s),
            title: s,
            isNum: false,
            isCode: true
        };
    }
    const s = String(val);
    return {
        html: escapeHtml(s),
        title: s,
        isNum: typeof val === "number",
        isCode: false
    };
}

function actionBadgeClass(action) {
    if (action.includes("INSERT")) return "is-insert";
    if (action.includes("UPDATE") || action.includes("MERGE")) return "is-update";
    if (action.includes("DELETE")) return "is-delete";
    if (action.includes("UNMATCH")) return "is-unmatched";
    if (action.includes("REJECT") || action.includes("ERROR")) return "is-error";
    return "is-unchanged";
}

/**
 * Renders `result.sampleOutcomes` as a columnar HTML table with sticky leading
 * columns, `old → new` cell diffs for `MERGE` outcomes carrying `existingValues`,
 * and rejected-column highlighting.
 * @param {Record<string, any>} result
 * @returns {string}
 */
export function renderUpdateOutcomesGridHtml(result) {
    const outcomes = Array.isArray(result?.sampleOutcomes) ? result.sampleOutcomes : [];
    if (outcomes.length === 0) {
        return `<div class="form-hint">No row outcomes produced.</div>`;
    }

    const pkCols = Array.isArray(result?.targetPrimaryKeyColumns) ? result.targetPrimaryKeyColumns : [];
    const pkLowerSet = new Set(pkCols.map(c => String(c).toLowerCase()));
    const presentKeysLower = new Map();
    const pkPresentWithoutPrimaryKeyLower = new Set();

    const rowMaps = outcomes.map(o => {
        const rowMap = getOutcomeRowMap(o);
        for (const k of Object.keys(rowMap)) {
            const lower = k.toLowerCase();
            if (!presentKeysLower.has(lower)) {
                presentKeysLower.set(lower, k);
            }
            if (!o.primaryKey && pkLowerSet.has(lower) && isNonBlank(rowMap[k])) {
                pkPresentWithoutPrimaryKeyLower.add(lower);
            }
        }
        if (o.existingValues && typeof o.existingValues === "object") {
            for (const k of Object.keys(o.existingValues)) {
                const lower = k.toLowerCase();
                if (!presentKeysLower.has(lower)) {
                    presentKeysLower.set(lower, k);
                }
            }
        }
        return rowMap;
    });

    const orderedCandidates = [];
    const seenLower = new Set();
    const pushIfPresent = (col) => {
        if (!col) return;
        const lower = String(col).toLowerCase();
        if (!presentKeysLower.has(lower) || seenLower.has(lower)) return;
        seenLower.add(lower);
        orderedCandidates.push(presentKeysLower.get(lower));
    };

    for (const col of (Array.isArray(result?.targetColumns) ? result.targetColumns : [])) {
        pushIfPresent(col);
    }
    for (const col of (Array.isArray(result?.matchedColumns) ? result.matchedColumns : [])) {
        pushIfPresent(col);
    }
    for (const col of presentKeysLower.values()) {
        pushIfPresent(col);
    }

    const valueCols = orderedCandidates.filter(col => {
        const lower = col.toLowerCase();
        return !(pkLowerSet.has(lower) && !pkPresentWithoutPrimaryKeyLower.has(lower));
    });

    const showKeyCol = outcomes.some(o => Boolean(o.primaryKey));
    const showMessageCol = outcomes.some(o => Boolean(o.message || o.rejectedColumn));

    let keyHeaderHtml = "";
    if (showKeyCol) {
        if (pkCols.length === 1) {
            keyHeaderHtml = `<th class="col-key" title="Primary key: ${escapeHtml(pkCols[0])}">Key <span class="update-col-pk-name">${escapeHtml(pkCols[0])}</span></th>`;
        } else if (pkCols.length > 1) {
            keyHeaderHtml = `<th class="col-key" title="Primary key: ${escapeHtml(pkCols.join(", "))}">Key</th>`;
        } else {
            keyHeaderHtml = `<th class="col-key">Key</th>`;
        }
    }

    const headCells = [
        `<th class="col-row-idx">#</th>`,
        `<th class="col-action">Action</th>`,
        keyHeaderHtml,
        ...valueCols.map(col => `<th>${escapeHtml(col)}</th>`),
        showMessageCol ? `<th class="col-message">Message</th>` : ""
    ].join("");

    let diffedUpdateRows = 0;
    let changedUpdateRows = 0;
    let unchangedUpdateRows = 0;

    const rowsHtml = outcomes.map((o, idx) => {
        const action = String(o.action || "").toUpperCase();
        const badgeCls = actionBadgeClass(action);
        const rowMap = rowMaps[idx];
        const rejectedColLower = o.rejectedColumn ? String(o.rejectedColumn).toLowerCase() : null;

        let comparedCount = 0;
        let changedCount = 0;
        const dataCellsHtml = valueCols.map(col => {
            const newEntry = lookupEntryCI(rowMap, col);
            const isRejected = rejectedColLower !== null && rejectedColLower === col.toLowerCase();
            if (!newEntry.found) {
                return `<td class="update-grid-cell${isRejected ? " is-rejected" : ""}"><span class="update-cell-absent">—</span></td>`;
            }
            const newFmt = formatScalarHtml(newEntry.value);
            const oldEntry = (o.existingValues && typeof o.existingValues === "object")
                ? lookupEntryCI(o.existingValues, col)
                : { found: false, value: undefined };

            if (oldEntry.found) {
                comparedCount++;
                if (!valuesEqualForDiff(oldEntry.value, newEntry.value)) {
                    changedCount++;
                    const oldFmt = formatScalarHtml(oldEntry.value);
                    const diffTitle = `${oldFmt.title} → ${newFmt.title}`;
                    return `<td class="update-grid-cell is-diff-changed${isRejected ? " is-rejected" : ""}" title="${escapeHtml(diffTitle)}"><span class="update-diff"><span class="update-diff-old">${oldFmt.html}</span><span class="update-diff-arrow" aria-hidden="true">→</span><span class="update-diff-new">${newFmt.html}</span></span></td>`;
                }
                return `<td class="update-grid-cell is-diff-same${newFmt.isNum ? " is-num" : ""}${newFmt.isCode ? " is-code" : ""}${isRejected ? " is-rejected" : ""}" title="${escapeHtml(`Unchanged: ${newFmt.title}`)}">${newFmt.html}</td>`;
            }

            return `<td class="update-grid-cell${newFmt.isNum ? " is-num" : ""}${newFmt.isCode ? " is-code" : ""}${isRejected ? " is-rejected" : ""}" title="${escapeHtml(newFmt.title)}">${newFmt.html}</td>`;
        }).join("");

        const isNoOpUpdate = action === "UPDATE" && comparedCount > 0 && changedCount === 0;
        const hasFieldDiffs = action === "UPDATE" && changedCount > 0;
        if (action === "UPDATE" && comparedCount > 0) {
            diffedUpdateRows++;
            if (hasFieldDiffs) {
                changedUpdateRows++;
            } else {
                unchangedUpdateRows++;
            }
        }

        const rowClass = isNoOpUpdate
            ? ` class="is-noop-update"`
            : (hasFieldDiffs ? ` class="is-changed-update"` : "");

        const actionInnerHtml = isNoOpUpdate
            ? `<div class="update-action-cell"><span class="update-action-badge is-update is-noop" title="Matched existing target row; all mapped values already match target">UPDATE</span><span class="update-action-note is-noop">No changes</span></div>`
            : (hasFieldDiffs
                ? `<div class="update-action-cell"><span class="update-action-badge is-update" title="${changedCount} column(s) changed">UPDATE</span><span class="update-action-note is-changed">${changedCount} ${changedCount === 1 ? "change" : "changes"}</span></div>`
                : `<span class="update-action-badge ${badgeCls}">${escapeHtml(action)}</span>`);

        const keyCellHtml = showKeyCol
            ? (() => {
                const isKeyRejected = rejectedColLower !== null && pkLowerSet.has(rejectedColLower);
                const pkText = o.primaryKey ? String(o.primaryKey) : "";
                const inner = pkText
                    ? escapeHtml(pkText)
                    : `<span class="update-cell-absent">—</span>`;
                const titleAttr = pkText ? ` title="${escapeHtml(pkText)}"` : "";
                return `<td class="col-key${isKeyRejected ? " is-rejected" : ""}"${titleAttr}>${inner}</td>`;
            })()
            : "";

        const messageCellHtml = showMessageCol
            ? `<td class="col-message">${escapeHtml(o.message || "")}${o.rejectedColumn ? ` <span class="ds-badge ro">${escapeHtml(String(o.rejectedColumn))}</span>` : ""}</td>`
            : "";

        return `<tr${rowClass}><td class="col-row-idx">${escapeHtml(String(o.rowIndex ?? ""))}</td><td class="col-action">${actionInnerHtml}</td>${keyCellHtml}${dataCellsHtml}${messageCellHtml}</tr>`;
    }).join("");

    let diffSummaryHtml = "";
    if (diffedUpdateRows > 0) {
        if (changedUpdateRows === 0) {
            diffSummaryHtml = `<div class="update-diff-summary is-all-noop" data-update-diff-summary="all-noop">All <strong>${unchangedUpdateRows}</strong> matched UPDATE ${unchangedUpdateRows === 1 ? "row already matches" : "rows already match"} the target — no field values will change.</div>`;
        } else if (unchangedUpdateRows > 0) {
            diffSummaryHtml = `<div class="update-diff-summary is-mixed" data-update-diff-summary="mixed"><span><strong>${changedUpdateRows}</strong> UPDATE ${changedUpdateRows === 1 ? "row" : "rows"} with field changes (<code>old → new</code>)</span><span aria-hidden="true">·</span><span><strong>${unchangedUpdateRows}</strong> matched ${unchangedUpdateRows === 1 ? "row" : "rows"} with no changes</span></div>`;
        } else {
            diffSummaryHtml = `<div class="update-diff-summary is-changed" data-update-diff-summary="changed">Showing <code>old → new</code> diffs across <strong>${changedUpdateRows}</strong> UPDATE ${changedUpdateRows === 1 ? "row" : "rows"} (unchanged columns are muted).</div>`;
        }
    }

    const truncatedHtml = result?.outcomesTruncated
        ? `<div class="form-hint">Showing first ${outcomes.length} row outcome(s).</div>`
        : "";

    return `
        ${diffSummaryHtml}
        <div class="update-result-table-wrap">
            <table class="update-result-grid">
                <thead><tr>${headCells}</tr></thead>
                <tbody>${rowsHtml}</tbody>
            </table>
        </div>
        ${truncatedHtml}
    `;
}
