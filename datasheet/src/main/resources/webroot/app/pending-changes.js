import { els } from "./dom.js";
import { apiJson, dsUrl } from "./api.js";
import { escapeHtml, formatApiErrorMessage, showBanner } from "./utils.js";
import { reloadActiveViewRows } from "./views-loader.js";

let activeStatusFilter = "PENDING";
let loadedChanges = [];
let selectedChangeId = null;

export function updatePendingChangesBadge(count) {
    const n = Number.isFinite(Number(count)) ? Math.max(0, Number(count)) : 0;
    if (els.pendingChangesCount) {
        els.pendingChangesCount.textContent = String(n);
    }
    if (els.pendingChangesBtn) {
        els.pendingChangesBtn.classList.toggle("has-pending", n > 0);
        els.pendingChangesBtn.setAttribute("aria-label", `Pending changes (${n})`);
    }
}

export async function refreshPendingChangesBadge() {
    const res = await apiJson(dsUrl("/api/v1/pending-changes?status=PENDING"), {
        skipDisconnectModal: true,
        isMutation: false
    });
    if (res.ok && res.data) {
        updatePendingChangesBadge(res.data.pendingCount ?? (res.data.changes || []).length);
    }
}

export async function openPendingChangesModal(filter = null) {
    if (!els.pendingChangesModal) return;
    if (filter) {
        activeStatusFilter = filter;
    }
    syncFilterTabs();
    setStatus(null, null);
    els.pendingChangesModal.classList.remove("hidden");
    await loadPendingChangesList();
}

export function closePendingChangesModal() {
    if (!els.pendingChangesModal) return;
    els.pendingChangesModal.classList.add("hidden");
}

function syncFilterTabs() {
    if (els.pendingFilterPendingBtn) {
        els.pendingFilterPendingBtn.classList.toggle("active", activeStatusFilter === "PENDING");
    }
    if (els.pendingFilterAllBtn) {
        els.pendingFilterAllBtn.classList.toggle("active", activeStatusFilter === "ALL");
    }
}

function setStatus(kind, message) {
    if (!els.pendingChangesStatus) return;
    if (!message) {
        els.pendingChangesStatus.className = "inline-status hidden";
        els.pendingChangesStatus.textContent = "";
        return;
    }
    els.pendingChangesStatus.className = `inline-status ${kind || "ok"}`;
    els.pendingChangesStatus.textContent = message;
}

async function loadPendingChangesList() {
    if (!els.pendingChangesList) return;
    els.pendingChangesList.innerHTML = `<div class="pending-empty">Loading staged changesets…</div>`;
    const qs = activeStatusFilter === "ALL" ? "" : `?status=${encodeURIComponent(activeStatusFilter)}`;
    const res = await apiJson(dsUrl(`/api/v1/pending-changes${qs}`), { isMutation: false });
    if (!res.ok) {
        els.pendingChangesList.innerHTML = `<div class="pending-empty">Failed to load: ${escapeHtml(formatApiErrorMessage(res))}</div>`;
        return;
    }
    loadedChanges = Array.isArray(res.data?.changes) ? res.data.changes : [];
    updatePendingChangesBadge(res.data?.pendingCount ?? 0);
    if (loadedChanges.length === 0) {
        selectedChangeId = null;
        els.pendingChangesList.innerHTML = `<div class="pending-empty">No ${activeStatusFilter === "PENDING" ? "pending " : ""}staged changesets.</div>`;
        renderDetail(null);
        return;
    }
    if (!selectedChangeId || !loadedChanges.some(c => c.changeId === selectedChangeId)) {
        selectedChangeId = loadedChanges[0].changeId;
    }
    renderList();
    renderDetail(loadedChanges.find(c => c.changeId === selectedChangeId) || null);
}

function renderList() {
    if (!els.pendingChangesList) return;
    els.pendingChangesList.innerHTML = loadedChanges.map(item => {
        const selectedCls = item.changeId === selectedChangeId ? " is-selected" : "";
        const statusCls = `pending-status-pill status-${String(item.status || "").toLowerCase()}`;
        return `<button type="button" class="pending-list-item${selectedCls}" data-change-id="${escapeHtml(item.changeId)}">
            <div class="pending-list-item-top">
                <span class="pending-id">${escapeHtml(item.changeId)}</span>
                <span class="${statusCls}">${escapeHtml(item.status)}</span>
            </div>
            <div class="pending-list-summary">${escapeHtml(item.summary || item.targetUri || "Staged change")}</div>
            <div class="pending-list-meta">
                <span>${escapeHtml(item.proposedBy || "local")}</span>
                <span class="pending-ts">${escapeHtml(formatShortTimestamp(item.createdAt))}</span>
            </div>
        </button>`;
    }).join("");
    els.pendingChangesList.querySelectorAll(".pending-list-item").forEach(btn => {
        btn.addEventListener("click", () => {
            selectedChangeId = btn.dataset.changeId || null;
            renderList();
            renderDetail(loadedChanges.find(c => c.changeId === selectedChangeId) || null);
            setStatus(null, null);
        });
    });
}

function renderDetail(change) {
    if (!els.pendingChangesDetail) return;
    const isPending = change && change.status === "PENDING";
    if (els.pendingApproveBtn) els.pendingApproveBtn.disabled = !isPending;
    if (els.pendingRejectBtn) els.pendingRejectBtn.disabled = !isPending;
    if (els.pendingRejectReason) {
        els.pendingRejectReason.disabled = !isPending;
        if (!isPending) els.pendingRejectReason.value = "";
    }
    if (!change) {
        els.pendingChangesDetail.innerHTML = `<div class="pending-empty">Select a staged changeset to inspect its diff and hook verdict.</div>`;
        return;
    }
    const actor = change.clientName
        ? `${change.proposedBy || "local"} (${change.clientName})`
        : (change.proposedBy || "local");
    const opsHtml = (change.operations || []).map(renderOperationDiff).join("");
    const reviewHtml = change.reviewedBy
        ? `<div class="pending-meta-row"><span class="pending-meta-label">Reviewed By</span><span>${escapeHtml(change.reviewedBy)} · <span class="pending-ts">${escapeHtml(formatShortTimestamp(change.reviewedAt))}</span></span></div>`
          + (change.reviewReason ? `<div class="pending-meta-row"><span class="pending-meta-label">Review Reason</span><span>${escapeHtml(change.reviewReason)}</span></div>` : "")
        : "";
    els.pendingChangesDetail.innerHTML = `
        <div class="pending-meta-grid">
            <div class="pending-meta-row"><span class="pending-meta-label">Change ID</span><span class="pending-mono">${escapeHtml(change.changeId)}</span></div>
            <div class="pending-meta-row"><span class="pending-meta-label">Status</span><span class="pending-status-pill status-${escapeHtml(String(change.status || "").toLowerCase())}">${escapeHtml(change.status)}</span></div>
            <div class="pending-meta-row"><span class="pending-meta-label">Proposed By</span><span>${escapeHtml(actor)} · ${escapeHtml(change.transport || "HTTP")}</span></div>
            <div class="pending-meta-row"><span class="pending-meta-label">Target URI</span><span class="pending-mono">${escapeHtml(change.targetUri || "-")}</span></div>
            <div class="pending-meta-row"><span class="pending-meta-label">Created</span><span class="pending-ts">${escapeHtml(change.createdAt || "-")}</span></div>
            <div class="pending-meta-row"><span class="pending-meta-label">Hook Pre-Check</span><span>${escapeHtml(change.hookStatus || "NONE")}${change.hookMessage ? ` — ${escapeHtml(change.hookMessage)}` : ""}</span></div>
            ${reviewHtml}
        </div>
        <div class="pending-ops">${opsHtml}</div>
    `;
}

function renderOperationDiff(op) {
    const opType = String(op?.operationType || "UPDATE").toUpperCase();
    const target = opType === "UPDATE_BATCH"
        ? `Update '${op.updateId}' → ${op.datasourceId}/${op.tableName}`
        : `${op.datasourceId}/${op.tableName}${op.primaryKey != null ? ` [${op.primaryKey}]` : ""}`;
    if (opType === "UPDATE_BATCH") {
        const digestHtml = op.previewDigest
            ? `<div class="pending-op-note">Preview Digest: <span class="pending-mono">${escapeHtml(String(op.previewDigest).slice(0, 24))}${String(op.previewDigest).length > 24 ? "…" : ""}</span></div>`
            : "";
        const summary = op.previewSummary;
        let previewHtml = "";
        if (summary && typeof summary === "object") {
            const countsText = `${escapeHtml(summary.operation || "UPDATE")} from ${escapeHtml(summary.sourceDatasourceId || "")}/${escapeHtml(summary.sourceTableName || "")}`
                + ` · Input: ${Number(summary.inputRowCount ?? 0)}`
                + ` · Insert: ${Number(summary.insertedCount ?? 0)}`
                + ` · Update: ${Number(summary.updatedCount ?? 0)}`
                + ` · Delete: ${Number(summary.deletedCount ?? 0)}`
                + ` · Unchanged: ${Number(summary.unchangedCount ?? 0)}`
                + ` · Unmatched: ${Number(summary.unmatchedCount ?? 0)}`;
            const outcomes = Array.isArray(summary.sampleOutcomes) ? summary.sampleOutcomes : [];
            const outcomeRows = outcomes.map(o => `<tr>
                <td>${escapeHtml(o.action || "")}</td>
                <td class="pending-mono">${escapeHtml(o.primaryKey != null ? String(o.primaryKey) : "—")}</td>
                <td class="pending-mono">${escapeHtml(o.existingValues != null ? formatCell(o.existingValues) : "—")}</td>
                <td class="pending-mono">${escapeHtml(o.mappedValues != null ? formatCell(o.mappedValues) : (o.message || "—"))}</td>
            </tr>`).join("");
            const tableHtml = outcomes.length > 0
                ? `<table class="pending-diff-table">
                    <thead><tr><th>Action</th><th>Key</th><th>Before</th><th>After</th></tr></thead>
                    <tbody>${outcomeRows}</tbody>
                </table>`
                : "";
            const truncHtml = summary.truncated
                ? `<div class="pending-op-note">Preview truncated to the first ${outcomes.length} row(s). Full batch is verified by digest on approval.</div>`
                : "";
            previewHtml = `<div class="pending-op-note">${countsText}</div>${tableHtml}${truncHtml}`;
        }
        return `<div class="pending-op-card">
            <div class="pending-op-header"><span class="pending-op-badge">${escapeHtml(opType)}</span><span>${escapeHtml(target)}</span></div>
            <div class="pending-op-note">Parameters: <span class="pending-mono">${escapeHtml(JSON.stringify(op.updateParams || {}))}</span></div>
            ${digestHtml}
            ${previewHtml}
        </div>`;
    }
    const before = op?.beforeRow || {};
    const after = op?.afterRow || (opType === "INSERT" ? (op?.values || {}) : {});
    const keys = Array.from(new Set([...Object.keys(before), ...Object.keys(after), ...Object.keys(op?.updates || {})]));
    const rowsHtml = keys.map(key => {
        const bVal = key in before ? formatCell(before[key]) : "—";
        const aVal = opType === "DELETE" ? "(deleted)" : (key in after ? formatCell(after[key]) : "—");
        const changed = opType !== "DELETE" ? bVal !== aVal : true;
        const rowCls = changed ? " class=\"pending-diff-changed\"" : "";
        return `<tr${rowCls}><td>${escapeHtml(key)}</td><td class="pending-mono">${escapeHtml(bVal)}</td><td class="pending-mono">${escapeHtml(aVal)}</td></tr>`;
    }).join("");
    return `<div class="pending-op-card">
        <div class="pending-op-header"><span class="pending-op-badge">${escapeHtml(opType)}</span><span>${escapeHtml(target)}</span></div>
        <table class="pending-diff-table">
            <thead><tr><th>Field</th><th>Before</th><th>After</th></tr></thead>
            <tbody>${rowsHtml}</tbody>
        </table>
    </div>`;
}

function formatCell(value) {
    if (value === null || value === undefined) return "null";
    if (typeof value === "object") return JSON.stringify(value);
    return String(value);
}

function formatShortTimestamp(iso) {
    if (!iso) return "";
    return String(iso).replace("T", " ").replace("Z", "Z").slice(0, 19);
}

async function handleApproveSelected() {
    if (!selectedChangeId) return;
    if (els.pendingApproveBtn) els.pendingApproveBtn.disabled = true;
    setStatus("ok", "Approving and re-validating hooks…");
    const res = await apiJson(dsUrl(`/api/v1/pending-changes/${encodeURIComponent(selectedChangeId)}/approve`), {
        method: "POST",
        body: {}
    });
    if (!res.ok) {
        setStatus("error", formatApiErrorMessage(res));
        await loadPendingChangesList();
        return;
    }
    setStatus("ok", `Approved and committed ${selectedChangeId}.`);
    showBanner("ok", `Approved staged changeset ${selectedChangeId}.`);
    await loadPendingChangesList();
    await reloadActiveViewRows({ preserveSchema: true, preserveScroll: true });
}

async function handleRejectSelected() {
    if (!selectedChangeId) return;
    const reason = (els.pendingRejectReason?.value || "").trim() || "Rejected in Grid UI";
    if (els.pendingRejectBtn) els.pendingRejectBtn.disabled = true;
    const res = await apiJson(dsUrl(`/api/v1/pending-changes/${encodeURIComponent(selectedChangeId)}/reject`), {
        method: "POST",
        body: { reason }
    });
    if (!res.ok) {
        setStatus("error", formatApiErrorMessage(res));
        await loadPendingChangesList();
        return;
    }
    if (els.pendingRejectReason) els.pendingRejectReason.value = "";
    setStatus("ok", `Rejected ${selectedChangeId}.`);
    showBanner("info", `Rejected staged changeset ${selectedChangeId}.`);
    await loadPendingChangesList();
}

export function wirePendingChangesEvents() {
    els.pendingChangesBtn?.addEventListener("click", () => {
        void openPendingChangesModal("PENDING");
    });
    els.pendingChangesClose?.addEventListener("click", closePendingChangesModal);
    els.pendingChangesCloseBtn?.addEventListener("click", closePendingChangesModal);
    els.pendingChangesRefreshBtn?.addEventListener("click", () => {
        void loadPendingChangesList();
    });
    els.pendingFilterPendingBtn?.addEventListener("click", () => {
        activeStatusFilter = "PENDING";
        syncFilterTabs();
        void loadPendingChangesList();
    });
    els.pendingFilterAllBtn?.addEventListener("click", () => {
        activeStatusFilter = "ALL";
        syncFilterTabs();
        void loadPendingChangesList();
    });
    els.pendingApproveBtn?.addEventListener("click", () => {
        void handleApproveSelected();
    });
    els.pendingRejectBtn?.addEventListener("click", () => {
        void handleRejectSelected();
    });
    els.pendingChangesModal?.addEventListener("click", ev => {
        if (ev.target === els.pendingChangesModal) {
            closePendingChangesModal();
        }
    });
}
