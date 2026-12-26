import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import { formatApiErrorMessage, migrateDatasourceViewStateKeys, showBanner } from "./utils.js";
import { apiJson } from "./api.js";
import { openGitTable } from "./views-loader.js";
import { loadSiteInfo } from "./sidebar.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";

export function setEditGitError(msg = "") {
    if (!els.editGitError) return;
    if (!msg) {
        els.editGitError.textContent = "";
        els.editGitError.classList.add("hidden");
    } else {
        els.editGitError.textContent = msg;
        els.editGitError.classList.remove("hidden");
    }
}

export function openEditGitModal(repoName) {
    if (!els.editGitModal || !repoName) return;
    state.gitEditingRepo = repoName;
    const isCanonicalCode = String(repoName).toLowerCase() === "code";
    if (els.editGitTitle) els.editGitTitle.textContent = `Edit Git Repository · git:${repoName}`;
    if (els.editGitId) els.editGitId.value = repoName;
    if (els.editGitRenameInput) {
        els.editGitRenameInput.value = repoName;
        els.editGitRenameInput.disabled = isCanonicalCode;
    }
    if (els.editGitRenameBtn) els.editGitRenameBtn.disabled = isCanonicalCode;
    setEditGitError(isCanonicalCode
        ? "The canonical 'code' repository cannot be renamed. Configure its directory in Code Workbench → Settings."
        : "");
    openWorkspacePanel(els.editGitModal);
}

export async function renameGitRepository() {
    const repoName = state.gitEditingRepo;
    if (!repoName) return;
    const newId = (els.editGitRenameInput?.value || "").trim();
    setEditGitError("");
    if (!newId) {
        setEditGitError("Enter a new repository name before renaming.");
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "git" && state.activeView.id === repoName;
    const prevTable = state.activeView?.table || "Source_Files";
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/logic/repos/${encodeURIComponent(repoName)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename git:${repoName} to git:${newId}`,
        retryFn: () => renameGitRepository(),
        isMutation: true
    }));
    if (!res.ok) {
        setEditGitError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["git"], repoName, finalId);
    closeWorkspacePanel(els.editGitModal);
    await loadSiteInfo({ autoOpenDefault: !wasActive });
    if (wasActive) {
        await openGitTable(finalId, prevTable);
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed Git repository 'git:${repoName}' to 'git:${finalId}' (${refsTotal} internal reference(s) updated).`);
}

export function wireGitModalEvents() {
    // Edit Git Repo panel events
    if (els.editGitClose) els.editGitClose.addEventListener("click", () => closeWorkspacePanel(els.editGitModal));
    if (els.editGitRenameBtn) els.editGitRenameBtn.addEventListener("click", () => void renameGitRepository());
}
