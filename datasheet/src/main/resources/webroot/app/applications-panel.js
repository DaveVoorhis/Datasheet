import { actions as appActions } from "./actions.js";
import { apiJson, dsUrl, getCurrentDatasheetId } from "./api.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { populateGroupDatalist } from "./sidebar.js";
import { state } from "./state.js";
import {
    clearBanner,
    confirmDestructiveAction,
    copyText,
    formatApiErrorMessage,
    sanitizeImageUrl,
    showBanner
} from "./utils.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";

/** @type {any} */
let appPropsEditor = null;

function ensureAppPropsEditor() {
    if (appPropsEditor) return appPropsEditor;
    if (!els.appEditorProps) return null;
    appPropsEditor = upgradeTextareaToCodeEditor(els.appEditorProps, {
        language: "json",
        compact: true,
        fill: true,
        onOpenWorkbench: (ed) => {
            const appId = (state.appEditingId || els.appEditorId?.value || "New App").trim();
            void appActions.openCodeBufferInWorkbench?.({
                title: `Application Properties JSON · ${appId}`,
                content: ed.getValue(),
                language: "json",
                saveLabel: "Apply Properties",
                returnPanelEl: els.appEditorPanel,
                onSave: (next) => {
                    setAppPropsValue(next);
                    return true;
                }
            });
        }
    });
    return appPropsEditor;
}

function getAppPropsValue() {
    const ed = ensureAppPropsEditor();
    return ed ? ed.getValue() : (els.appEditorProps?.value || "");
}

function setAppPropsValue(val) {
    const ed = ensureAppPropsEditor();
    if (ed) ed.setValue(String(val ?? ""), { preserveHistory: false });
    else if (els.appEditorProps) els.appEditorProps.value = String(val ?? "");
}

function getAppList() {
    return state.cellInfo?.applications || [];
}

function getFormList() {
    return state.cellInfo?.forms || [];
}

function getReportList() {
    return state.cellInfo?.reports || [];
}

function setAppEditorError(msg) {
    if (!els.appEditorError) return;
    els.appEditorError.textContent = msg || "";
    els.appEditorError.classList.toggle("hidden", !msg);
}

function findAppSummary(appId) {
    if (!appId) return null;
    return getAppList().find(a => String(a.id).toLowerCase() === String(appId).toLowerCase()) || null;
}

function formatVersionBumpPolicy(mode) {
    switch (String(mode || "manual").toLowerCase()) {
        case "patch": return "Auto Patch (on Export / Deploy)";
        case "minor": return "Auto Minor (on Export / Deploy)";
        case "major": return "Auto Major (on Export / Deploy)";
        default: return "Manual (Explicit Releases)";
    }
}

function renderReleaseHistoryList(container, releases) {
    if (!container) return;
    container.innerHTML = "";
    const list = Array.isArray(releases) ? releases : [];
    if (list.length === 0) {
        const empty = document.createElement("div");
        empty.className = "form-hint";
        empty.textContent = "No releases recorded yet.";
        container.appendChild(empty);
        return;
    }
    for (let idx = list.length - 1; idx >= 0; idx--) {
        const rel = list[idx];
        const row = document.createElement("div");
        row.className = "app-release-row";

        const header = document.createElement("div");
        header.className = "app-release-row-head";
        const verEl = document.createElement("strong");
        verEl.textContent = `#${idx + 1} · v${rel.version || "?"}`;
        const metaEl = document.createElement("span");
        metaEl.className = "app-release-meta";
        const parts = [rel.channel || "release"];
        if (rel.target) parts.push(rel.target);
        if (rel.releasedAt) parts.push(rel.releasedAt.replace("T", " ").replace(/\.\d+Z$/, "Z"));
        metaEl.textContent = parts.join(" · ");
        header.append(verEl, metaEl);
        row.appendChild(header);

        if (rel.notes) {
            const notesEl = document.createElement("div");
            notesEl.className = "app-release-notes";
            notesEl.textContent = rel.notes;
            row.appendChild(notesEl);
        }
        container.appendChild(row);
    }
}

function refreshActiveAppView(appId) {
    if (!appId || state.activeView?.kind !== "app") return;
    if (String(state.activeView.id || "").toLowerCase() !== String(appId).toLowerCase()) return;
    const refreshed = findAppSummary(appId);
    if (refreshed) {
        state.activeView.meta = refreshed;
        renderAppDetailView(refreshed);
    }
}

function setReleaseStatus(kind, msg) {
    if (!els.appReleaseStatus) return;
    if (!msg) {
        els.appReleaseStatus.textContent = "";
        els.appReleaseStatus.className = "inline-status hidden";
        return;
    }
    els.appReleaseStatus.textContent = msg;
    els.appReleaseStatus.className = `inline-status ${kind === "error" ? "error" : "ok"}`;
}

function setDeployStatus(kind, msg) {
    if (!els.appDeployStatus) return;
    if (!msg) {
        els.appDeployStatus.textContent = "";
        els.appDeployStatus.className = "inline-status hidden";
        return;
    }
    els.appDeployStatus.textContent = msg;
    els.appDeployStatus.className = `inline-status ${kind === "error" ? "error" : "ok"}`;
}

function setDeployResult(payload) {
    if (!els.appDeployResult) return;
    if (!payload) {
        els.appDeployResult.textContent = "";
        els.appDeployResult.classList.add("hidden");
        return;
    }
    els.appDeployResult.textContent = typeof payload === "string" ? payload : JSON.stringify(payload, null, 2);
    els.appDeployResult.classList.remove("hidden");
}

function describeIconDataUri(dataUri) {
    if (!dataUri) {
        return "Using default Datasheet logo (no custom icon set).";
    }
    const m = String(dataUri).match(/^data:([^;]+);base64,(.+)$/i);
    if (!m) {
        return "Custom icon selected.";
    }
    const mime = m[1];
    const b64Len = m[2].replace(/\s+/g, "").length;
    const approxBytes = Math.max(0, Math.floor((b64Len * 3) / 4));
    const sizeLabel = approxBytes >= 1024
        ? `${(approxBytes / 1024).toFixed(1)} KB`
        : `${approxBytes} B`;
    return `${mime} · ${sizeLabel}`;
}

function renderAppEditorIconPreview() {
    const iconUri = state.appEditorIcon || null;
    if (els.appEditorIconPreview) {
        els.appEditorIconPreview.src = iconUri || "/logo.svg";
    }
    if (els.appEditorIconDropzone) {
        els.appEditorIconDropzone.classList.toggle("has-custom-icon", Boolean(iconUri));
    }
    if (els.appEditorIconMeta) {
        els.appEditorIconMeta.textContent = describeIconDataUri(iconUri);
    }
    if (els.appEditorIconClearBtn) {
        els.appEditorIconClearBtn.disabled = !iconUri;
    }
}

function readUploadedIconFile(file) {
    if (!file) return;
    setAppEditorError("");
    if (file.size > 512 * 1024) {
        setAppEditorError("Icon file exceeds the 512 KB maximum size.");
        return;
    }
    const reader = new FileReader();
    reader.onload = () => {
        let dataUrl = typeof reader.result === "string" ? reader.result : "";
        if (!dataUrl.startsWith("data:")) {
            setAppEditorError("Unable to read selected icon file.");
            return;
        }
        const lowerName = (file.name || "").toLowerCase();
        if (lowerName.endsWith(".ico") && /^data:(?:application\/octet-stream|image\/vnd\.microsoft\.icon|);base64,/i.test(dataUrl)) {
            dataUrl = dataUrl.replace(/^data:[^;]*;base64,/i, "data:image/x-icon;base64,");
        } else if (lowerName.endsWith(".svg") && /^data:(?:text\/xml|application\/xml);base64,/i.test(dataUrl)) {
            dataUrl = dataUrl.replace(/^data:[^;]*;base64,/i, "data:image/svg+xml;base64,");
        }
        state.appEditorIcon = dataUrl;
        renderAppEditorIconPreview();
    };
    reader.onerror = () => {
        setAppEditorError("Failed reading selected icon file.");
    };
    reader.readAsDataURL(file);
}

async function generateEditorIcon({ shuffle = false } = {}) {
    setAppEditorError("");
    if (shuffle) {
        state.appEditorIconSeed = (state.appEditorIconSeed || 0) + 1;
        if (els.appEditorIconAutoColors) {
            els.appEditorIconAutoColors.checked = true;
        }
    }
    const idVal = state.appEditingId || String(els.appEditorId?.value || "").trim() || "app";
    const nameVal = String(els.appEditorName?.value || "").trim() || idVal;
    const descVal = String(els.appEditorDesc?.value || "").trim() || null;
    const autoColors = els.appEditorIconAutoColors ? els.appEditorIconAutoColors.checked : true;

    const payload = {
        id: idVal,
        name: nameVal,
        description: descVal,
        style: els.appEditorIconStyle?.value || "auto",
        symbol: els.appEditorIconSymbol?.value || "auto",
        shape: els.appEditorIconShape?.value || "rounded",
        initials: String(els.appEditorIconInitials?.value || "").trim() || null,
        seed: state.appEditorIconSeed > 0 ? String(state.appEditorIconSeed) : null
    };
    if (!autoColors) {
        payload.primaryColor = els.appEditorIconColor1?.value || null;
        payload.secondaryColor = els.appEditorIconColor2?.value || null;
    }

    const res = await apiJson("/api/v1/applications/icon/generate", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: "Auto-generate application icon",
        isMutation: false
    });
    if (!res.ok) {
        setAppEditorError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    state.appEditorIcon = res.data?.icon || null;
    const spec = res.data?.spec;
    if (spec?.primaryColor && els.appEditorIconColor1) {
        els.appEditorIconColor1.value = spec.primaryColor;
    }
    if (spec?.secondaryColor && els.appEditorIconColor2) {
        els.appEditorIconColor2.value = spec.secondaryColor;
    }
    renderAppEditorIconPreview();
}

export function renderAppDetailView(appSummary) {
    if (!els.appDetailView || !appSummary) return;
    const cellId = state.cellInfo?.cellId || "cell";
    const dsId = getCurrentDatasheetId();
    const launchPath = appSummary.launchPath || dsUrl(`/apps/${encodeURIComponent(appSummary.id)}`, dsId);
    const launchUrl = `${window.location.origin}${launchPath}`;
    const manifestPath = appSummary.manifestPath || dsUrl(`/apps/${encodeURIComponent(appSummary.id)}/manifest.webmanifest`, dsId);
    const manifestUrl = `${window.location.origin}${manifestPath}`;
    const dsUri = appSummary.uri || `ds://${cellId}/datasheets/${encodeURIComponent(dsId)}/apps/${encodeURIComponent(appSummary.id)}`;

    if (els.appDetailName) {
        els.appDetailName.textContent = appSummary.name && appSummary.name !== appSummary.id
            ? `${appSummary.name} (${appSummary.id})`
            : appSummary.id;
    }
    const detailIconSrc = appSummary.icon || appSummary.iconUrl || "";
    const safeDetailIcon = detailIconSrc ? sanitizeImageUrl(detailIconSrc, "/logo.svg") : "/logo.svg";
    if (els.appDetailIcon) {
        els.appDetailIcon.src = safeDetailIcon;
        els.appDetailIcon.alt = detailIconSrc ? `${appSummary.name || appSummary.id} icon` : "Datasheet logo";
    }
    if (els.appDetailIconWrap) {
        els.appDetailIconWrap.classList.toggle("has-custom-icon", Boolean(detailIconSrc));
    }
    if (els.appDetailDesc) {
        els.appDetailDesc.textContent = appSummary.description || "Standalone / deployable form-only application.";
    }
    if (els.appDetailBadges) {
        els.appDetailBadges.innerHTML = "";
        const hasReports = Array.isArray(appSummary.reportIds) && appSummary.reportIds.length > 0;
        const formOnlyBadge = document.createElement("span");
        formOnlyBadge.className = "ds-badge ok";
        formOnlyBadge.textContent = hasReports ? "FORMS & REPORTS" : "FORM-ONLY";
        els.appDetailBadges.appendChild(formOnlyBadge);

        const roBadge = document.createElement("span");
        roBadge.className = `ds-badge ${appSummary.readOnly ? "ro" : ""}`;
        roBadge.textContent = appSummary.readOnly ? "DATA RO" : "DATA RW";
        els.appDetailBadges.appendChild(roBadge);

        if (appSummary.group) {
            const grpBadge = document.createElement("span");
            grpBadge.className = "ds-badge";
            grpBadge.textContent = appSummary.group;
            grpBadge.title = `Group: ${appSummary.group}`;
            els.appDetailBadges.appendChild(grpBadge);
        }
    }
    if (els.appDetailLaunchUrl) els.appDetailLaunchUrl.textContent = launchUrl;
    if (els.appDetailUri) els.appDetailUri.textContent = dsUri;
    if (els.appDetailManifestUrl) els.appDetailManifestUrl.textContent = manifestUrl;
    if (els.appDetailHomeForm) els.appDetailHomeForm.textContent = appSummary.homeFormId || "-";
    if (els.appDetailVersion) els.appDetailVersion.textContent = appSummary.version || "1.0.0";
    if (els.appDetailLastReleased) {
        els.appDetailLastReleased.textContent = appSummary.lastReleasedVersion || "Unreleased";
    }
    if (els.appDetailVersionPolicy) {
        els.appDetailVersionPolicy.textContent = formatVersionBumpPolicy(appSummary.versionBumpMode);
    }
    if (els.appDetailMode) {
        els.appDetailMode.textContent = appSummary.readOnly
            ? "Read-Only Records (Zero Layout Edit)"
            : "Form-Bound Data Access (Zero Layout Edit)";
    }
    if (els.appDetailNavMode) {
        els.appDetailNavMode.textContent = appSummary.showNavigation !== false ? "Visible" : "Hidden (Home-driven)";
    }
    if (els.appDetailPwaSummary) {
        const props = appSummary.properties || {};
        const pwaDisplay = String(props.pwaDisplay || "standalone");
        const parts = [`${pwaDisplay} · Installable SPA`];
        if (props.pwaShortName) parts.push(`Short: ${props.pwaShortName}`);
        if (props.pwaThemeColor) parts.push(`Theme: ${props.pwaThemeColor}`);
        els.appDetailPwaSummary.textContent = parts.join(" · ");
    }

    if (els.appDetailFormsList) {
        els.appDetailFormsList.innerHTML = "";
        const formIds = (Array.isArray(appSummary.formIds) && appSummary.formIds.length > 0)
            ? appSummary.formIds
            : (appSummary.homeFormId ? [appSummary.homeFormId] : []);
        const ordered = formIds.some(f => f.toLowerCase() === String(appSummary.homeFormId || "").toLowerCase())
            ? formIds
            : (appSummary.homeFormId ? [appSummary.homeFormId, ...formIds] : formIds);
        for (const fid of ordered) {
            const chip = document.createElement("button");
            chip.type = "button";
            chip.className = "table-chip";
            const isHome = fid.toLowerCase() === String(appSummary.homeFormId || "").toLowerCase();
            chip.textContent = isHome ? `${fid} (Home)` : fid;
            chip.title = `Open form '${fid}' in player / forms view`;
            chip.addEventListener("click", () => {
                const target = getFormList().find(f => String(f.id).toLowerCase() === fid.toLowerCase());
                if (target && typeof appActions.openFormView === "function") {
                    void appActions.openFormView(target);
                }
            });
            els.appDetailFormsList.appendChild(chip);
        }
    }

    if (els.appDetailReportsList) {
        els.appDetailReportsList.innerHTML = "";
        const reportIds = Array.isArray(appSummary.reportIds) ? appSummary.reportIds : [];
        if (reportIds.length === 0) {
            const none = document.createElement("span");
            none.className = "form-hint";
            none.textContent = "None included.";
            els.appDetailReportsList.appendChild(none);
        } else {
            for (const rid of reportIds) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "table-chip";
                const target = getReportList().find(r => String(r.id).toLowerCase() === String(rid).toLowerCase());
                chip.textContent = target?.title && target.title !== rid ? `${target.title} (${rid})` : rid;
                chip.title = `Open summary report '${rid}'`;
                chip.addEventListener("click", () => {
                    if (target && typeof appActions.openReportView === "function") {
                        void appActions.openReportView(target);
                    }
                });
                els.appDetailReportsList.appendChild(chip);
            }
        }
    }

    renderReleaseHistoryList(els.appDetailReleasesList, appSummary.releases || []);

    if (els.appDetailDsLinks) {
        els.appDetailDsLinks.innerHTML = "";
        const entries = [
            { label: "applications / Applications", dsId: "applications", table: "Applications" },
            { label: "applications / Application_Forms", dsId: "applications", table: "Application_Forms" },
            { label: "applications / Application_Reports", dsId: "applications", table: "Application_Reports" },
            { label: "applications / Application_Releases", dsId: "applications", table: "Application_Releases" },
            { label: `app:${appSummary.id} / Application`, dsId: `app:${appSummary.id}`, table: "Application" },
            { label: `app:${appSummary.id} / Forms`, dsId: `app:${appSummary.id}`, table: "Forms" },
            { label: `app:${appSummary.id} / Reports`, dsId: `app:${appSummary.id}`, table: "Reports" },
            { label: `app:${appSummary.id} / Releases`, dsId: `app:${appSummary.id}`, table: "Releases" }
        ];
        for (const e of entries) {
            const btn = document.createElement("button");
            btn.type = "button";
            btn.className = "table-chip";
            btn.textContent = e.label;
            btn.addEventListener("click", () => {
                if (typeof appActions.openAppDatasourceTable === "function") {
                    void appActions.openAppDatasourceTable(e.dsId, e.table);
                }
            });
            els.appDetailDsLinks.appendChild(btn);
        }
    }
}

export function openAppEditor(existingApp = null) {
    if (!els.appEditorPanel) return;
    const forms = getFormList();
    if (forms.length === 0) {
        showBanner("error", "Create at least one Form before defining an Application.");
        return;
    }

    const isEdit = Boolean(existingApp && existingApp.id);
    state.appEditingId = isEdit ? existingApp.id : null;

    if (els.appEditorTitle) {
        els.appEditorTitle.textContent = isEdit
            ? `Edit Application: ${existingApp.id}`
            : "Create Application";
    }
    if (els.appEditorId) {
        els.appEditorId.value = isEdit ? existingApp.id : "";
        els.appEditorId.disabled = isEdit;
    }
    if (els.appEditorRenameWrap) {
        els.appEditorRenameWrap.classList.toggle("hidden", !isEdit);
    }
    if (els.appEditorRenameInput) {
        els.appEditorRenameInput.value = isEdit ? existingApp.id : "";
    }
    if (els.appEditorName) {
        els.appEditorName.value = isEdit ? (existingApp.name || existingApp.id) : "";
    }
    if (els.appEditorVersion) {
        els.appEditorVersion.value = isEdit ? (existingApp.version || "1.0.0") : "1.0.0";
    }
    if (els.appEditorVersionBumpMode) {
        els.appEditorVersionBumpMode.value = isEdit ? (existingApp.versionBumpMode || "manual") : "manual";
    }
    if (els.appEditorDesc) {
        els.appEditorDesc.value = isEdit ? (existingApp.description || "") : "";
    }
    if (els.appEditorGroup) {
        els.appEditorGroup.value = isEdit ? (existingApp.group || "") : "";
    }
    populateGroupDatalist(els.appsGroupDatalist, getAppList());
    if (els.appEditorHomeForm) {
        els.appEditorHomeForm.innerHTML = "";
        for (const f of forms) {
            const opt = document.createElement("option");
            opt.value = f.id;
            opt.textContent = f.title && f.title !== f.id ? `${f.title} (${f.id})` : f.id;
            els.appEditorHomeForm.appendChild(opt);
        }
        const preferredHome = isEdit ? existingApp.homeFormId : forms[0]?.id;
        if (preferredHome) {
            els.appEditorHomeForm.value = preferredHome;
        }
    }
    if (els.appEditorFormsList) {
        els.appEditorFormsList.innerHTML = "";
        const selectedSet = new Set(
            (isEdit && Array.isArray(existingApp.formIds) && existingApp.formIds.length > 0
                ? existingApp.formIds
                : (els.appEditorHomeForm?.value ? [els.appEditorHomeForm.value] : [])
            ).map(s => String(s).toLowerCase())
        );
        for (const f of forms) {
            const row = document.createElement("label");
            row.className = "app-forms-check-item";
            const cb = document.createElement("input");
            cb.type = "checkbox";
            cb.value = f.id;
            cb.checked = selectedSet.has(String(f.id).toLowerCase());
            const span = document.createElement("span");
            span.textContent = f.title && f.title !== f.id ? `${f.title} (${f.id})` : f.id;
            row.append(cb, span);
            els.appEditorFormsList.appendChild(row);
        }
    }
    if (els.appEditorReportsList) {
        els.appEditorReportsList.innerHTML = "";
        const reports = getReportList();
        const selectedReports = new Set(
            (isEdit && Array.isArray(existingApp.reportIds) ? existingApp.reportIds : [])
                .map(s => String(s).toLowerCase())
        );
        if (reports.length === 0) {
            const empty = document.createElement("div");
            empty.className = "form-hint";
            empty.textContent = "No summary reports exist in this Datasheet yet.";
            els.appEditorReportsList.appendChild(empty);
        } else {
            for (const r of reports) {
                const row = document.createElement("label");
                row.className = "app-forms-check-item";
                const cb = document.createElement("input");
                cb.type = "checkbox";
                cb.value = r.id;
                cb.checked = selectedReports.has(String(r.id).toLowerCase());
                const span = document.createElement("span");
                span.textContent = r.title && r.title !== r.id ? `${r.title} (${r.id})` : r.id;
                row.append(cb, span);
                els.appEditorReportsList.appendChild(row);
            }
        }
    }
    if (els.appEditorShowNav) {
        els.appEditorShowNav.checked = isEdit ? existingApp.showNavigation !== false : true;
    }
    if (els.appEditorReadonly) {
        els.appEditorReadonly.checked = isEdit ? Boolean(existingApp.readOnly) : false;
    }
    setAppPropsValue(JSON.stringify(existingApp?.properties || {}, null, 2));
    const appProps = existingApp?.properties || {};
    if (els.appEditorPwaShortName) {
        els.appEditorPwaShortName.value = appProps.pwaShortName ? String(appProps.pwaShortName) : "";
    }
    if (els.appEditorPwaDisplay) {
        const disp = String(appProps.pwaDisplay || "standalone").toLowerCase();
        els.appEditorPwaDisplay.value = ["standalone", "minimal-ui", "fullscreen", "browser"].includes(disp)
            ? disp
            : "standalone";
    }
    const customPwaTheme = typeof appProps.pwaThemeColor === "string" && /^#[0-9a-f]{6}$/i.test(appProps.pwaThemeColor.trim());
    if (els.appEditorPwaThemeAuto) {
        els.appEditorPwaThemeAuto.checked = !customPwaTheme;
    }
    if (els.appEditorPwaThemeColor) {
        els.appEditorPwaThemeColor.value = customPwaTheme ? appProps.pwaThemeColor.trim().toLowerCase() : "#0f172a";
    }
    const customPwaBg = typeof appProps.pwaBackgroundColor === "string" && /^#[0-9a-f]{6}$/i.test(appProps.pwaBackgroundColor.trim());
    if (els.appEditorPwaBgAuto) {
        els.appEditorPwaBgAuto.checked = !customPwaBg;
    }
    if (els.appEditorPwaBgColor) {
        els.appEditorPwaBgColor.value = customPwaBg ? appProps.pwaBackgroundColor.trim().toLowerCase() : "#0f172a";
    }
    if (els.appEditorSplashEnabled) {
        els.appEditorSplashEnabled.checked = appProps.splashEnabled !== false;
    }
    if (els.appEditorSplashMessage) {
        els.appEditorSplashMessage.value = appProps.splashMessage ? String(appProps.splashMessage) : "";
    }
    state.appEditorIconSeed = 0;
    state.appEditorIcon = isEdit ? (existingApp?.icon || null) : null;
    if (els.appEditorIconFile) els.appEditorIconFile.value = "";
    if (els.appEditorIconStyle) els.appEditorIconStyle.value = "auto";
    if (els.appEditorIconSymbol) els.appEditorIconSymbol.value = "auto";
    if (els.appEditorIconShape) els.appEditorIconShape.value = "rounded";
    if (els.appEditorIconInitials) els.appEditorIconInitials.value = "";
    if (els.appEditorIconAutoColors) els.appEditorIconAutoColors.checked = true;
    if (els.appEditorIconColor1) els.appEditorIconColor1.value = "#2563EB";
    if (els.appEditorIconColor2) els.appEditorIconColor2.value = "#06B6D4";
    renderAppEditorIconPreview();
    els.appEditorDeleteBtn?.classList.toggle("hidden", !isEdit);
    els.appEditorDuplicateBtn?.classList.toggle("hidden", !isEdit);
    setAppEditorError("");
    openWorkspacePanel(els.appEditorPanel);
    if (!isEdit) {
        els.appEditorId?.focus();
    } else {
        els.appEditorName?.focus();
    }
}

async function submitAppEditor() {
    setAppEditorError("");
    const id = String(els.appEditorId?.value || "").trim();
    const homeFormId = String(els.appEditorHomeForm?.value || "").trim();
    if (!state.appEditingId && !id) {
        setAppEditorError("Application ID is required.");
        return;
    }
    if (!homeFormId) {
        setAppEditorError("Initial Home Form is required.");
        return;
    }
    let props = {};
    const rawProps = getAppPropsValue().trim();
    if (rawProps) {
        try {
            const parsed = JSON.parse(rawProps);
            if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
                setAppEditorError("Properties must be a JSON object.");
                return;
            }
            props = { ...parsed };
        } catch (err) {
            setAppEditorError(`Invalid properties JSON: ${err.message}`);
            return;
        }
    }
    const pwaShort = String(els.appEditorPwaShortName?.value || "").trim();
    if (pwaShort) {
        props.pwaShortName = pwaShort;
    } else {
        delete props.pwaShortName;
    }
    const pwaDisplay = String(els.appEditorPwaDisplay?.value || "standalone").trim().toLowerCase();
    if (pwaDisplay && pwaDisplay !== "standalone") {
        props.pwaDisplay = pwaDisplay;
    } else {
        delete props.pwaDisplay;
    }
    if (els.appEditorPwaThemeAuto && !els.appEditorPwaThemeAuto.checked && els.appEditorPwaThemeColor?.value) {
        props.pwaThemeColor = els.appEditorPwaThemeColor.value.toLowerCase();
    } else {
        delete props.pwaThemeColor;
    }
    if (els.appEditorPwaBgAuto && !els.appEditorPwaBgAuto.checked && els.appEditorPwaBgColor?.value) {
        props.pwaBackgroundColor = els.appEditorPwaBgColor.value.toLowerCase();
    } else {
        delete props.pwaBackgroundColor;
    }
    if (els.appEditorSplashEnabled && !els.appEditorSplashEnabled.checked) {
        props.splashEnabled = false;
    } else {
        delete props.splashEnabled;
    }
    const splashMsg = String(els.appEditorSplashMessage?.value || "").trim();
    if (splashMsg) {
        props.splashMessage = splashMsg;
    } else {
        delete props.splashMessage;
    }
    const checkedForms = Array.from(els.appEditorFormsList?.querySelectorAll("input[type='checkbox']:checked") || [])
        .map(cb => cb.value);
    if (!checkedForms.some(f => f.toLowerCase() === homeFormId.toLowerCase())) {
        checkedForms.unshift(homeFormId);
    }
    const checkedReports = Array.from(els.appEditorReportsList?.querySelectorAll("input[type='checkbox']:checked") || [])
        .map(cb => cb.value);
    const payload = {
        id: state.appEditingId || id,
        name: String(els.appEditorName?.value || "").trim() || (state.appEditingId || id),
        description: String(els.appEditorDesc?.value || "").trim() || null,
        group: String(els.appEditorGroup?.value || "").trim() || null,
        version: String(els.appEditorVersion?.value || "").trim() || "1.0.0",
        versionBumpMode: els.appEditorVersionBumpMode?.value || "manual",
        homeFormId,
        formIds: checkedForms,
        reportIds: checkedReports,
        showNavigation: Boolean(els.appEditorShowNav?.checked),
        readOnly: Boolean(els.appEditorReadonly?.checked),
        properties: props,
        icon: state.appEditorIcon || null
    };

    const isEdit = Boolean(state.appEditingId);
    const url = isEdit
        ? `/api/v1/applications/${encodeURIComponent(state.appEditingId)}`
        : "/api/v1/applications";
    const res = await apiJson(url, {
        method: isEdit ? "PUT" : "POST",
        body: JSON.stringify(payload),
        actionLabel: isEdit ? `Update application ${state.appEditingId}` : `Create application ${id}`,
        isMutation: true
    });
    if (!res.ok) {
        setAppEditorError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const saved = res.data?.application || payload;
    closeWorkspacePanel(els.appEditorPanel);
    await appActions.loadCellInfo({ autoOpenDefault: false });
    const refreshed = getAppList().find(a => String(a.id).toLowerCase() === String(saved.id).toLowerCase()) || saved;
    if (typeof appActions.openAppView === "function") {
        await appActions.openAppView(refreshed);
    }
    showBanner("ok", `${isEdit ? "Updated" : "Created"} application '${saved.id}'.`);
}

async function renameEditingApp() {
    const oldId = state.appEditingId;
    const newId = String(els.appEditorRenameInput?.value || "").trim();
    if (!oldId || !newId) {
        setAppEditorError("Enter a new Application ID.");
        return;
    }
    const res = await apiJson(`/api/v1/applications/${encodeURIComponent(oldId)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename application ${oldId}`,
        isMutation: true
    });
    if (!res.ok) {
        setAppEditorError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const renamed = res.data?.application;
    state.appEditingId = renamed?.id || newId;
    closeWorkspacePanel(els.appEditorPanel);
    await appActions.loadCellInfo({ autoOpenDefault: false });
    const refreshed = getAppList().find(a => String(a.id).toLowerCase() === String(state.appEditingId).toLowerCase()) || renamed;
    if (refreshed && typeof appActions.openAppView === "function") {
        await appActions.openAppView(refreshed);
    }
    showBanner("ok", `Renamed application '${oldId}' to '${state.appEditingId}'.`);
}

async function duplicateEditingApp() {
    const sourceId = state.appEditingId;
    if (!sourceId) return;
    const suggested = `${sourceId}-copy`;
    const newId = window.prompt(`Duplicate '${sourceId}' as Application ID:`, suggested);
    if (!newId || !newId.trim()) return;
    const res = await apiJson(`/api/v1/applications/${encodeURIComponent(sourceId)}/duplicate`, {
        method: "POST",
        body: JSON.stringify({ newId: newId.trim() }),
        actionLabel: `Duplicate application ${sourceId}`,
        isMutation: true
    });
    if (!res.ok) {
        setAppEditorError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const dup = res.data?.application;
    closeWorkspacePanel(els.appEditorPanel);
    await appActions.loadCellInfo({ autoOpenDefault: false });
    const refreshed = getAppList().find(a => String(a.id).toLowerCase() === String(dup?.id || newId).toLowerCase()) || dup;
    if (refreshed && typeof appActions.openAppView === "function") {
        await appActions.openAppView(refreshed);
    }
    showBanner("ok", `Duplicated '${sourceId}' to '${dup?.id || newId.trim()}'.`);
}

export async function deleteApplicationById(appId) {
    if (!appId) return false;
    if (!confirmDestructiveAction(`Delete application '${appId}'? (Underlying forms and datasources will be kept.)`)) {
        return false;
    }
    const res = await apiJson(`/api/v1/applications/${encodeURIComponent(appId)}`, {
        method: "DELETE",
        actionLabel: `Delete application ${appId}`,
        isMutation: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return false;
    }
    closeWorkspacePanel(els.appEditorPanel);
    if (state.activeView?.kind === "app" && String(state.activeView.id).toLowerCase() === String(appId).toLowerCase()) {
        appActions.clearWorkspaceGrid?.({ clearLastDisplayed: true });
    }
    await appActions.loadCellInfo({ autoOpenDefault: false });
    showBanner("ok", `Deleted application '${appId}'.`);
    return true;
}

export async function deleteActiveApplication() {
    if (state.activeView?.kind !== "app") return false;
    return deleteApplicationById(state.activeView.id);
}

async function downloadArchive(url, fallbackFilename, actionLabel, appId = null) {
    clearBanner();
    const headers = {};
    if (state.authToken) {
        headers.Authorization = `Bearer ${state.authToken}`;
    }
    try {
        const res = await fetch(url, { method: "GET", headers });
        if (!res.ok) {
            let errText = `${actionLabel} failed (${res.status})`;
            try {
                const json = await res.json();
                errText = formatApiErrorMessage(json, res.status);
            } catch {
                // ignore parse error
            }
            showBanner("error", errText);
            return;
        }
        const blob = await res.blob();
        let fileName = fallbackFilename;
        const disp = res.headers.get("Content-Disposition") || "";
        const m = disp.match(/filename="?([^"]+)"?/i);
        if (m && m[1]) fileName = m[1];
        const bumpedHeader = res.headers.get("X-Application-Version-Bumped") === "true";
        const objUrl = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = objUrl;
        a.download = fileName;
        document.body.appendChild(a);
        a.click();
        a.remove();
        window.setTimeout(() => URL.revokeObjectURL(objUrl), 1500);
        const existingApp = appId ? findAppSummary(appId) : null;
        if (appId && (bumpedHeader || (existingApp?.versionBumpMode && existingApp.versionBumpMode !== "manual"))) {
            await appActions.loadCellInfo({ autoOpenDefault: false });
            refreshActiveAppView(appId);
        }
        showBanner("ok", `Downloaded ${fileName}.`);
    } catch (err) {
        showBanner("error", `${actionLabel} failed: ${err?.message || err}`);
    }
}

function buildPackageExportUrl(appId, kind, opts = {}) {
    const base = dsUrl(`/api/v1/applications/${encodeURIComponent(appId)}/package/${kind}`);
    const bump = opts?.bump ? String(opts.bump).trim() : "";
    return bump ? `${base}?bump=${encodeURIComponent(bump)}` : base;
}

export async function downloadAppBundle(appId, opts = {}) {
    if (!appId) return;
    await downloadArchive(
        buildPackageExportUrl(appId, "bundle", opts),
        `${appId}.dsapp.zip`,
        `Export bundle for ${appId}`,
        opts?.bump === "none" ? null : appId
    );
}

export async function downloadAppStandalone(appId, opts = {}) {
    if (!appId) return;
    await downloadArchive(
        buildPackageExportUrl(appId, "standalone", opts),
        `${appId}-standalone.zip`,
        `Export standalone package for ${appId}`,
        opts?.bump === "none" ? null : appId
    );
}

function syncReleasePanelPreview() {
    const appSummary = findAppSummary(state.appReleasingId);
    if (!appSummary) return;
    const mode = els.appReleaseBump?.value || "auto";
    const isCustom = mode === "custom";
    els.appReleaseCustomWrap?.classList.toggle("hidden", !isCustom);

    const current = appSummary.version || "1.0.0";
    const nextVersions = appSummary.nextVersions || {};
    let target;
    let hint;
    if (isCustom) {
        target = String(els.appReleaseCustomVersion?.value || "").trim() || current;
        hint = "Uses your exact custom version string.";
    } else if (mode === "auto") {
        target = nextVersions.auto || current;
        if (target === current && (!appSummary.lastReleasedVersion || appSummary.lastReleasedVersion !== current)) {
            hint = `Smart Auto keeps v${current} because it has not been released yet.`;
        } else {
            hint = `Smart Auto bumps v${current} -> v${target} because v${current} was already released.`;
        }
    } else if (mode === "none") {
        target = current;
        hint = `Records a new release entry while keeping v${current}.`;
    } else {
        target = nextVersions[mode] || current;
        hint = `Advances directly to the next ${mode} version (v${current} -> v${target}).`;
    }
    if (els.appReleasePreviewVersion) {
        els.appReleasePreviewVersion.textContent = target;
    }
    if (els.appReleasePolicyHint) {
        els.appReleasePolicyHint.textContent = `${hint} Configured export/deploy policy: ${formatVersionBumpPolicy(appSummary.versionBumpMode)}.`;
    }
}

export function openAppReleasePanel(existingApp, { keepStatus = false, showArtifacts = false } = {}) {
    if (!els.appReleasePanel || !existingApp?.id) return;
    const appSummary = findAppSummary(existingApp.id) || existingApp;
    state.appReleasingId = appSummary.id;

    if (els.appReleaseTitle) {
        els.appReleaseTitle.textContent = appSummary.name && appSummary.name !== appSummary.id
            ? `Release Application: ${appSummary.name} (${appSummary.id})`
            : `Release Application: ${appSummary.id}`;
    }
    if (els.appReleaseCurrentVersion) {
        els.appReleaseCurrentVersion.textContent = appSummary.version || "1.0.0";
    }
    if (els.appReleaseLastReleased) {
        els.appReleaseLastReleased.textContent = appSummary.lastReleasedVersion || "Unreleased";
    }
    if (!keepStatus) {
        setReleaseStatus(null, "");
        if (els.appReleaseBump) els.appReleaseBump.value = "auto";
        if (els.appReleaseCustomVersion) els.appReleaseCustomVersion.value = "";
        if (els.appReleaseNotes) els.appReleaseNotes.value = "";
    }
    if (els.appReleaseArtifacts) {
        els.appReleaseArtifacts.classList.toggle("hidden", !(showArtifacts || appSummary.lastReleasedVersion));
    }
    renderReleaseHistoryList(els.appReleaseHistory, appSummary.releases || []);
    syncReleasePanelPreview();
    openWorkspacePanel(els.appReleasePanel);
}

async function submitAppRelease() {
    const appId = state.appReleasingId;
    if (!appId) return;
    setReleaseStatus(null, "");
    const mode = els.appReleaseBump?.value || "auto";
    const notes = String(els.appReleaseNotes?.value || "").trim() || null;
    const payload = { notes };
    if (mode === "custom") {
        const customVer = String(els.appReleaseCustomVersion?.value || "").trim();
        if (!customVer) {
            setReleaseStatus("error", "Enter a Custom Version or choose an increment option.");
            els.appReleaseCustomVersion?.focus();
            return;
        }
        payload.version = customVer;
    } else if (mode === "patch" || mode === "minor" || mode === "major") {
        payload.bump = mode;
        payload.forceBump = true;
    } else {
        payload.bump = mode;
        payload.forceBump = false;
    }

    const res = await apiJson(`/api/v1/applications/${encodeURIComponent(appId)}/release`, {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Release application ${appId}`,
        isMutation: true
    });
    if (!res.ok) {
        setReleaseStatus("error", formatApiErrorMessage(res.data, res.status));
        return;
    }

    const releasedVer = res.data?.version || res.data?.application?.version || "";
    const prevVer = res.data?.previousVersion || "";
    const bumped = Boolean(res.data?.versionBumped);
    await appActions.loadCellInfo({ autoOpenDefault: false });
    refreshActiveAppView(appId);
    const updated = findAppSummary(appId) || res.data?.application;
    if (updated) {
        openAppReleasePanel(updated, { keepStatus: true, showArtifacts: true });
    }
    if (els.appReleaseBump) els.appReleaseBump.value = "auto";
    if (els.appReleaseNotes) els.appReleaseNotes.value = "";
    syncReleasePanelPreview();
    const summaryText = bumped
        ? `Released '${appId}' v${releasedVer} (incremented from v${prevVer}).`
        : `Released '${appId}' v${releasedVer}.`;
    setReleaseStatus("ok", summaryText);
    showBanner("ok", summaryText);
}

function switchDeployTab(tab) {
    state.appDeployTab = tab === "remote" ? "remote" : "local";
    const isRemote = state.appDeployTab === "remote";
    els.appDeployTabLocalBtn?.classList.toggle("active", !isRemote);
    els.appDeployTabRemoteBtn?.classList.toggle("active", isRemote);
    els.appDeployTabLocalBtn?.setAttribute("aria-selected", String(!isRemote));
    els.appDeployTabRemoteBtn?.setAttribute("aria-selected", String(isRemote));
    els.appDeployPaneLocal?.classList.toggle("hidden", isRemote);
    els.appDeployPaneRemote?.classList.toggle("hidden", !isRemote);
}

export function openAppDeployPanel({ tab = "local", appId = null, bump = "auto" } = {}) {
    if (!els.appDeployPanel) return;
    setDeployStatus(null, "");
    setDeployResult(null);
    state.appUploadZipBase64 = null;
    state.appUploadFileName = "";
    if (els.appDeployFile) els.appDeployFile.value = "";
    if (els.appDeployPath) els.appDeployPath.value = "";
    if (els.appDeployTargetDs) els.appDeployTargetDs.value = "";
    if (els.appDeployAppId) els.appDeployAppId.value = "";
    if (els.appRemoteTargetDs) els.appRemoteTargetDs.value = "";
    if (els.appRemoteAppIdOverride) els.appRemoteAppIdOverride.value = "";
    if (els.appRemoteBump) els.appRemoteBump.value = bump || "auto";

    const apps = getAppList();
    if (els.appRemoteAppId) {
        els.appRemoteAppId.innerHTML = "";
        for (const a of apps) {
            const opt = document.createElement("option");
            opt.value = a.id;
            opt.textContent = a.name && a.name !== a.id ? `${a.name} (${a.id})` : a.id;
            els.appRemoteAppId.appendChild(opt);
        }
        if (appId) {
            els.appRemoteAppId.value = appId;
        }
    }

    if (els.appRemotePeerPills) {
        els.appRemotePeerPills.innerHTML = "";
        const peers = state.cellInfo?.peers || {};
        const entries = Object.entries(peers);
        if (entries.length === 0) {
            const empty = document.createElement("span");
            empty.className = "form-hint";
            empty.textContent = "No peer Cells registered — enter any Cell URL above.";
            els.appRemotePeerPills.appendChild(empty);
        } else {
            for (const [peerId, baseUrl] of entries) {
                const pill = document.createElement("button");
                pill.type = "button";
                pill.className = "table-chip";
                pill.textContent = `${peerId} (${baseUrl})`;
                pill.addEventListener("click", () => {
                    if (els.appRemoteUrl) els.appRemoteUrl.value = String(baseUrl);
                });
                els.appRemotePeerPills.appendChild(pill);
            }
        }
    }

    switchDeployTab(tab);
    openWorkspacePanel(els.appDeployPanel);
}

async function submitLocalDeploy() {
    setDeployStatus(null, "");
    setDeployResult(null);
    const bundlePath = String(els.appDeployPath?.value || "").trim();
    const payload = {
        mode: els.appDeployMode?.value || "MERGE_ACTIVE",
        targetDatasheetId: String(els.appDeployTargetDs?.value || "").trim() || null,
        appIdOverride: String(els.appDeployAppId?.value || "").trim() || null,
        overwrite: Boolean(els.appDeployOverwrite?.checked),
        activate: Boolean(els.appDeployActivate?.checked)
    };
    if (state.appUploadZipBase64) {
        payload.bundleBase64 = state.appUploadZipBase64;
    } else if (bundlePath) {
        payload.bundlePath = bundlePath;
    } else {
        setDeployStatus("error", "Choose a .dsapp.zip file to upload or enter a server bundle path.");
        return;
    }

    const deployTargetDs = payload.mode === "DATASHEET"
        ? getCurrentDatasheetId()
        : (payload.targetDatasheetId || getCurrentDatasheetId());
    const deployUrl = dsUrl("/api/v1/applications/deploy", deployTargetDs);
    const res = await apiJson(deployUrl, {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: "Deploy application bundle",
        isMutation: true
    });
    if (!res.ok) {
        setDeployStatus("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    setDeployStatus("ok", `Deployed '${res.data?.application?.id || ""}' (mode ${res.data?.mode}).`);
    setDeployResult(res.data);
    await appActions.loadCellInfo({ autoOpenDefault: false });
}

async function submitRemoteDeploy() {
    setDeployStatus(null, "");
    setDeployResult(null);
    const appId = String(els.appRemoteAppId?.value || "").trim();
    const targetCellUrl = String(els.appRemoteUrl?.value || "").trim();
    if (!appId) {
        setDeployStatus("error", "Select an application to push.");
        return;
    }
    if (!targetCellUrl) {
        setDeployStatus("error", "Enter a Target Cell Base URL or click a peer Cell.");
        return;
    }
    const payload = {
        targetCellUrl,
        bearerToken: String(els.appRemoteToken?.value || "").trim() || null,
        mode: els.appRemoteMode?.value || "MERGE_ACTIVE",
        targetDatasheetId: String(els.appRemoteTargetDs?.value || "").trim() || null,
        appIdOverride: String(els.appRemoteAppIdOverride?.value || "").trim() || null,
        overwrite: Boolean(els.appRemoteOverwrite?.checked),
        activate: Boolean(els.appRemoteActivate?.checked),
        redactSecrets: Boolean(els.appRemoteRedact?.checked),
        bump: els.appRemoteBump?.value || "auto"
    };

    const res = await apiJson(`/api/v1/applications/${encodeURIComponent(appId)}/deploy-remote`, {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Push application ${appId} to ${targetCellUrl}`,
        isMutation: true
    });
    if (!res.ok) {
        setDeployStatus("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    if (res.data?.release) {
        await appActions.loadCellInfo({ autoOpenDefault: false });
        refreshActiveAppView(appId);
    }
    setDeployStatus("ok", `Deployed '${appId}' v${res.data?.version || ""} to ${targetCellUrl}.`);
    setDeployResult(res.data);
}

export function wireApplicationsEvents() {
    els.addAppBtn?.addEventListener("click", () => openAppEditor(null));
    els.deployAppBtn?.addEventListener("click", () => openAppDeployPanel({ tab: "local" }));

    els.appEditorClose?.addEventListener("click", () => closeWorkspacePanel(els.appEditorPanel));
    els.appEditorCancelBtn?.addEventListener("click", () => closeWorkspacePanel(els.appEditorPanel));
    els.appEditorSubmitBtn?.addEventListener("click", () => void submitAppEditor());
    els.appEditorRenameBtn?.addEventListener("click", () => void renameEditingApp());
    els.appEditorDuplicateBtn?.addEventListener("click", () => void duplicateEditingApp());
    els.appEditorDeleteBtn?.addEventListener("click", () => {
        if (state.appEditingId) {
            void deleteApplicationById(state.appEditingId);
        }
    });

    els.appEditorIconUploadBtn?.addEventListener("click", () => {
        els.appEditorIconFile?.click();
    });
    els.appEditorIconDropzone?.addEventListener("click", () => {
        els.appEditorIconFile?.click();
    });
    els.appEditorIconDropzone?.addEventListener("dragover", (e) => {
        e.preventDefault();
        els.appEditorIconDropzone.classList.add("is-dragover");
    });
    els.appEditorIconDropzone?.addEventListener("dragleave", () => {
        els.appEditorIconDropzone.classList.remove("is-dragover");
    });
    els.appEditorIconDropzone?.addEventListener("drop", (e) => {
        e.preventDefault();
        els.appEditorIconDropzone.classList.remove("is-dragover");
        const dropped = e.dataTransfer?.files?.[0];
        if (dropped) {
            readUploadedIconFile(dropped);
        }
    });
    els.appEditorIconFile?.addEventListener("change", () => {
        const file = els.appEditorIconFile?.files?.[0];
        if (file) {
            readUploadedIconFile(file);
        }
    });
    els.appEditorIconGenerateBtn?.addEventListener("click", () => void generateEditorIcon({ shuffle: false }));
    els.appEditorIconShuffleBtn?.addEventListener("click", () => void generateEditorIcon({ shuffle: true }));
    els.appEditorIconClearBtn?.addEventListener("click", () => {
        state.appEditorIcon = null;
        if (els.appEditorIconFile) els.appEditorIconFile.value = "";
        renderAppEditorIconPreview();
    });
    els.appEditorIconColor1?.addEventListener("input", () => {
        if (els.appEditorIconAutoColors) els.appEditorIconAutoColors.checked = false;
    });
    els.appEditorIconColor2?.addEventListener("input", () => {
        if (els.appEditorIconAutoColors) els.appEditorIconAutoColors.checked = false;
    });
    els.appEditorPwaThemeColor?.addEventListener("input", () => {
        if (els.appEditorPwaThemeAuto) els.appEditorPwaThemeAuto.checked = false;
    });
    els.appEditorPwaBgColor?.addEventListener("input", () => {
        if (els.appEditorPwaBgAuto) els.appEditorPwaBgAuto.checked = false;
    });

    els.appDeployClose?.addEventListener("click", () => closeWorkspacePanel(els.appDeployPanel));
    els.appDeployTabLocalBtn?.addEventListener("click", () => switchDeployTab("local"));
    els.appDeployTabRemoteBtn?.addEventListener("click", () => switchDeployTab("remote"));
    els.appDeployFile?.addEventListener("change", () => {
        const file = els.appDeployFile?.files?.[0];
        if (!file) {
            state.appUploadZipBase64 = null;
            state.appUploadFileName = "";
            return;
        }
        state.appUploadFileName = file.name;
        const reader = new FileReader();
        reader.onload = () => {
            const buf = new Uint8Array(/** @type {ArrayBuffer} */ (reader.result));
            let bin = "";
            for (let i = 0; i < buf.length; i += 0x8000) {
                bin += String.fromCharCode(...buf.subarray(i, i + 0x8000));
            }
            state.appUploadZipBase64 = window.btoa(bin);
        };
        reader.readAsArrayBuffer(file);
    });
    els.appDeployLocalSubmit?.addEventListener("click", () => void submitLocalDeploy());
    els.appDeployRemoteSubmit?.addEventListener("click", () => void submitRemoteDeploy());

    els.appReleaseClose?.addEventListener("click", () => closeWorkspacePanel(els.appReleasePanel));
    els.appReleaseCancelBtn?.addEventListener("click", () => closeWorkspacePanel(els.appReleasePanel));
    els.appReleaseSubmitBtn?.addEventListener("click", () => void submitAppRelease());
    els.appReleaseBump?.addEventListener("change", () => syncReleasePanelPreview());
    els.appReleaseCustomVersion?.addEventListener("input", () => syncReleasePanelPreview());
    els.appReleaseDownloadBundleBtn?.addEventListener("click", () => {
        if (state.appReleasingId) {
            void downloadAppBundle(state.appReleasingId, { bump: "none" });
        }
    });
    els.appReleaseDownloadStandaloneBtn?.addEventListener("click", () => {
        if (state.appReleasingId) {
            void downloadAppStandalone(state.appReleasingId, { bump: "none" });
        }
    });
    els.appReleasePushRemoteBtn?.addEventListener("click", () => {
        if (state.appReleasingId) {
            openAppDeployPanel({ tab: "remote", appId: state.appReleasingId, bump: "none" });
        }
    });

    els.appDetailCopyUrlBtn?.addEventListener("click", async () => {
        const url = els.appDetailLaunchUrl?.textContent || "";
        if (!url) return;
        await copyText(url);
        showBanner("ok", `Copied ${url}`);
    });
    els.appDetailCopyUriBtn?.addEventListener("click", async () => {
        const uri = els.appDetailUri?.textContent || "";
        if (!uri) return;
        await copyText(uri);
        showBanner("ok", `Copied ${uri}`);
    });
    els.appDetailCopyManifestBtn?.addEventListener("click", async () => {
        const url = els.appDetailManifestUrl?.textContent || "";
        if (!url) return;
        await copyText(url);
        showBanner("ok", `Copied ${url}`);
    });
    els.appDetailLaunchBtn?.addEventListener("click", () => {
        if (state.activeView?.kind !== "app") return;
        const path = state.activeView.meta?.launchPath || dsUrl(`/apps/${encodeURIComponent(state.activeView.id)}`);
        window.open(path, "_blank", "noopener,noreferrer");
    });
}
