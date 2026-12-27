import { apiJson } from "./api.js";
import { els } from "./dom.js";
import { state } from "./state.js";
import { confirmDestructiveAction, escapeHtml, formatApiErrorMessage } from "./utils.js";

let activeTab = "providers";
let cachedPresets = [];

function setStatus(kind, message) {
    if (!els.iamAdminStatus) return;
    if (!message) {
        els.iamAdminStatus.className = "inline-status hidden";
        els.iamAdminStatus.textContent = "";
        return;
    }
    els.iamAdminStatus.className = `inline-status ${kind === "error" ? "error" : "ok"}`;
    els.iamAdminStatus.textContent = message;
}

function getPane(tab) {
    return document.getElementById(`iam-pane-${tab}`);
}

export function openIamAdminModal(tab = "providers") {
    if (!els.iamAdminModal) return;
    if (els.authModal) {
        els.authModal.classList.add("hidden");
    }
    activeTab = tab || "providers";
    setStatus("", "");
    els.iamAdminModal.classList.remove("hidden");
    syncTabs();
    void loadActiveTab();
}

export function closeIamAdminModal() {
    els.iamAdminModal?.classList.add("hidden");
}

function syncTabs() {
    document.querySelectorAll("#iam-admin-modal .iam-tab-btn").forEach(btn => {
        const isCurrent = btn.dataset.iamTab === activeTab;
        btn.classList.toggle("active", isCurrent);
        btn.setAttribute("aria-selected", String(isCurrent));
    });
    document.querySelectorAll("#iam-admin-modal .iam-tab-pane").forEach(pane => {
        pane.classList.toggle("hidden", pane.id !== `iam-pane-${activeTab}`);
    });
}

async function loadActiveTab() {
    syncTabs();
    switch (activeTab) {
        case "providers":
            await renderProvidersTab();
            break;
        case "users":
            await renderUsersTab();
            break;
        case "roles":
            await renderRolesAndGrantsTab();
            break;
        case "tokens":
            await renderTokensTab();
            break;
        case "storage":
            await renderStorageTab();
            break;
        case "audit":
            await renderAuditTab();
            break;
        default:
            await renderProvidersTab();
    }
}

async function renderProvidersTab() {
    const pane = getPane("providers");
    if (!pane) return;
    const [provRes, presetRes] = await Promise.all([
        apiJson("/api/v1/iam/providers", { isMutation: false, skipDisconnectModal: true }),
        cachedPresets.length > 0
            ? Promise.resolve({ ok: true, data: { presets: cachedPresets } })
            : apiJson("/api/v1/iam/providers/presets", { isMutation: false, skipDisconnectModal: true })
    ]);
    if (!provRes.ok) {
        pane.innerHTML = `<div class="inline-status error">${escapeHtml(formatApiErrorMessage(provRes.data, provRes.status))}</div>`;
        return;
    }
    if (presetRes.ok && Array.isArray(presetRes.data?.presets)) {
        cachedPresets = presetRes.data.presets;
    }
    const providers = provRes.data?.providers || [];
    const presetOpts = cachedPresets.map(p =>
        `<option value="${escapeHtml(p.preset || p.id || "")}">${escapeHtml(p.displayName || p.id)}</option>`
    ).join("");
    const rows = providers.map(p => `
        <tr>
            <td><strong>${escapeHtml(p.id)}</strong></td>
            <td>${escapeHtml(p.providerType)}</td>
            <td>${escapeHtml(p.displayName || "")}</td>
            <td>${p.enabled ? "Enabled" : "Disabled"}</td>
            <td class="iam-mono">${escapeHtml(p.issuerUrl || p.authorizationUrl || "-")}</td>
            <td>
                <button type="button" class="btn-mini" data-test-provider="${escapeHtml(p.id)}">Test</button>
                <button type="button" class="btn-mini" data-toggle-provider="${escapeHtml(p.id)}" data-enabled="${p.enabled ? "true" : "false"}">${p.enabled ? "Disable" : "Enable"}</button>
                <button type="button" class="btn-mini btn-danger" data-del-provider="${escapeHtml(p.id)}">Delete</button>
            </td>
        </tr>
    `).join("");

    pane.innerHTML = `
        <div class="iam-section">
            <h4>Configured Identity Providers</h4>
            <table class="iam-table">
                <thead><tr><th>ID</th><th>Type</th><th>Name</th><th>State</th><th>Issuer / Auth URL</th><th>Actions</th></tr></thead>
                <tbody>${rows || `<tr><td colspan="6" class="iam-empty">No external providers configured yet.</td></tr>`}</tbody>
            </table>
        </div>
        <div class="iam-section">
            <h4>Add / Update Provider</h4>
            <div class="iam-form-grid">
                <label class="form-field"><span>Preset</span><select id="iam-prov-preset"><option value="">Custom…</option>${presetOpts}</select></label>
                <label class="form-field"><span>ID</span><input id="iam-prov-id" type="text" placeholder="keycloak-corp"></label>
                <label class="form-field"><span>Type</span><select id="iam-prov-type"><option value="OIDC">OIDC</option><option value="OAUTH2">OAUTH2</option><option value="LOCAL_JWT">LOCAL_JWT</option></select></label>
                <label class="form-field"><span>Display Name</span><input id="iam-prov-name" type="text" placeholder="Corp SSO"></label>
                <label class="form-field"><span>Issuer URL (OIDC)</span><input id="iam-prov-issuer" type="text" placeholder="https://sso.example.com/realms/main"></label>
                <label class="form-field"><span>Auth URL (OAuth2)</span><input id="iam-prov-auth-url" type="text" placeholder="Optional for OIDC discovery"></label>
                <label class="form-field"><span>Token URL (OAuth2)</span><input id="iam-prov-token-url" type="text" placeholder="Optional for OIDC discovery"></label>
                <label class="form-field"><span>UserInfo URL (OAuth2)</span><input id="iam-prov-userinfo-url" type="text" placeholder="Optional for OIDC discovery"></label>
                <label class="form-field"><span>Scopes</span><input id="iam-prov-scopes" type="text" placeholder="openid profile email"></label>
                <label class="form-field"><span>Client ID</span><input id="iam-prov-client-id" type="text"></label>
                <label class="form-field"><span>Client Secret</span><input id="iam-prov-client-secret" type="password" placeholder="Optional for PKCE public client"></label>
                <label class="form-field"><span>Allowed Domains (CSV)</span><input id="iam-prov-domains" type="text" placeholder="example.com"></label>
                <label class="form-field"><span>Provisioning</span><select id="iam-prov-provmode"><option value="APPROVAL_REQUIRED">APPROVAL_REQUIRED</option><option value="JIT_ACTIVE">JIT_ACTIVE</option><option value="INVITE_ONLY">INVITE_ONLY</option></select></label>
                <label class="form-field"><span>Roles Claim</span><input id="iam-prov-roles-claim" type="text" placeholder="realm_access.roles"></label>
                <label class="form-field"><span>Default Roles (CSV)</span><input id="iam-prov-default-roles" type="text" placeholder="viewer"></label>
                <label class="form-check" style="align-self:end; padding-bottom:6px;"><input id="iam-prov-enabled" type="checkbox" checked><span>Enabled</span></label>
            </div>
            <div class="iam-actions-row">
                <button id="iam-prov-save-btn" class="btn btn-primary" type="button">Save Provider</button>
            </div>
        </div>
    `;

    pane.querySelector("#iam-prov-preset")?.addEventListener("change", (e) => {
        const key = e.target.value;
        const preset = cachedPresets.find(p => (p.preset || p.id) === key);
        if (!preset) return;
        pane.querySelector("#iam-prov-id").value = preset.id || key;
        pane.querySelector("#iam-prov-type").value = preset.providerType || "OIDC";
        pane.querySelector("#iam-prov-name").value = preset.displayName || "";
        pane.querySelector("#iam-prov-issuer").value = preset.issuerUrl || "";
        pane.querySelector("#iam-prov-auth-url").value = preset.authorizationUrl || "";
        pane.querySelector("#iam-prov-token-url").value = preset.tokenUrl || "";
        pane.querySelector("#iam-prov-userinfo-url").value = preset.userinfoUrl || "";
        pane.querySelector("#iam-prov-scopes").value = preset.scopes || "";
        pane.querySelector("#iam-prov-roles-claim").value = preset.rolesClaim || "";
    });

    pane.querySelector("#iam-prov-save-btn")?.addEventListener("click", async () => {
        const id = pane.querySelector("#iam-prov-id").value.trim();
        if (!id) {
            setStatus("error", "Provider ID is required.");
            return;
        }
        const payload = {
            id,
            providerType: pane.querySelector("#iam-prov-type").value,
            displayName: pane.querySelector("#iam-prov-name").value.trim() || id,
            issuerUrl: pane.querySelector("#iam-prov-issuer").value.trim() || null,
            authorizationUrl: pane.querySelector("#iam-prov-auth-url").value.trim() || null,
            tokenUrl: pane.querySelector("#iam-prov-token-url").value.trim() || null,
            userinfoUrl: pane.querySelector("#iam-prov-userinfo-url").value.trim() || null,
            scopes: pane.querySelector("#iam-prov-scopes").value.trim() || null,
            clientId: pane.querySelector("#iam-prov-client-id").value.trim() || null,
            clientSecret: pane.querySelector("#iam-prov-client-secret").value.trim() || null,
            allowedDomains: splitCsv(pane.querySelector("#iam-prov-domains").value),
            provisioningMode: pane.querySelector("#iam-prov-provmode").value,
            rolesClaim: pane.querySelector("#iam-prov-roles-claim").value.trim() || null,
            defaultRoles: splitCsv(pane.querySelector("#iam-prov-default-roles").value),
            enabled: pane.querySelector("#iam-prov-enabled").checked
        };
        const res = await apiJson("/api/v1/iam/providers", {
            method: "POST",
            body: JSON.stringify(payload),
            skipDisconnectModal: true
        });
        if (!res.ok) {
            setStatus("error", formatApiErrorMessage(res.data, res.status));
            return;
        }
        setStatus("ok", `Saved provider '${res.data.id}'.`);
        await renderProvidersTab();
    });

    pane.querySelectorAll("[data-test-provider]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const id = btn.dataset.testProvider;
            const res = await apiJson(`/api/v1/iam/providers/${encodeURIComponent(id)}/test-discovery`, {
                method: "POST",
                skipDisconnectModal: true
            });
            setStatus(res.ok ? "ok" : "error",
                res.ok ? `Discovery OK for '${id}' (JWKS: ${res.data.jwksAvailable}).` : formatApiErrorMessage(res.data, res.status));
        });
    });

    pane.querySelectorAll("[data-toggle-provider]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const id = btn.dataset.toggleProvider;
            const enabled = btn.dataset.enabled !== "true";
            const res = await apiJson(`/api/v1/iam/providers/${encodeURIComponent(id)}`, {
                method: "PATCH",
                body: JSON.stringify({ enabled }),
                skipDisconnectModal: true
            });
            if (!res.ok) {
                setStatus("error", formatApiErrorMessage(res.data, res.status));
                return;
            }
            setStatus("ok", `Provider '${id}' ${enabled ? "enabled" : "disabled"}.`);
            await renderProvidersTab();
        });
    });

    pane.querySelectorAll("[data-del-provider]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const id = btn.dataset.delProvider;
            if (!confirmDestructiveAction(`Delete identity provider '${id}'?`)) return;
            const res = await apiJson(`/api/v1/iam/providers/${encodeURIComponent(id)}`, {
                method: "DELETE",
                skipDisconnectModal: true
            });
            if (!res.ok) {
                setStatus("error", formatApiErrorMessage(res.data, res.status));
                return;
            }
            setStatus("ok", `Deleted provider '${id}'.`);
            await renderProvidersTab();
        });
    });
}

async function renderUsersTab() {
    const pane = getPane("users");
    if (!pane) return;
    const [uRes, rRes] = await Promise.all([
        apiJson("/api/v1/iam/users", { isMutation: false, skipDisconnectModal: true }),
        apiJson("/api/v1/iam/roles", { isMutation: false, skipDisconnectModal: true })
    ]);
    if (!uRes.ok) {
        pane.innerHTML = `<div class="inline-status error">${escapeHtml(formatApiErrorMessage(uRes.data, uRes.status))}</div>`;
        return;
    }
    const users = uRes.data?.users || [];
    const roles = rRes.data?.roles || [];
    const roleOpts = roles.map(r => `<option value="${escapeHtml(r.name)}">${escapeHtml(r.name)}</option>`).join("");
    const rows = users.map(u => {
        const badges = (u.roles || []).map(ur => `
            <span class="iam-chip">${escapeHtml(ur.roleName)}
                <button type="button" class="iam-chip-x" data-rm-role="${escapeHtml(ur.roleId)}" data-user-id="${escapeHtml(u.id)}" title="Remove role">×</button>
            </span>
        `).join(" ");
        return `
            <tr>
                <td><strong>${escapeHtml(u.displayName || u.username || u.id)}</strong><div class="iam-sub">${escapeHtml(u.email || u.id)}</div></td>
                <td>${escapeHtml(u.status)}</td>
                <td>${badges || "<span class='iam-empty'>No roles</span>"}</td>
                <td>
                    <select class="iam-mini-select" data-add-role-select="${escapeHtml(u.id)}">${roleOpts}</select>
                    <button type="button" class="btn-mini" data-add-role-btn="${escapeHtml(u.id)}">Add</button>
                    <button type="button" class="btn-mini" data-toggle-user="${escapeHtml(u.id)}" data-status="${escapeHtml(u.status)}">${u.status === "ACTIVE" ? "Suspend" : "Activate"}</button>
                    <button type="button" class="btn-mini" data-revoke-sessions="${escapeHtml(u.id)}">Revoke Sessions</button>
                </td>
            </tr>
        `;
    }).join("");

    pane.innerHTML = `
        <div class="iam-section">
            <h4>Users</h4>
            <table class="iam-table">
                <thead><tr><th>User</th><th>Status</th><th>Roles</th><th>Actions</th></tr></thead>
                <tbody>${rows || `<tr><td colspan="4" class="iam-empty">No users yet.</td></tr>`}</tbody>
            </table>
        </div>
        <div class="iam-section">
            <h4>Invite / Create User</h4>
            <div class="iam-form-grid">
                <label class="form-field"><span>Username</span><input id="iam-user-username" type="text"></label>
                <label class="form-field"><span>Display Name</span><input id="iam-user-name" type="text"></label>
                <label class="form-field"><span>Email</span><input id="iam-user-email" type="email"></label>
                <label class="form-field"><span>Initial Roles (CSV)</span><input id="iam-user-roles" type="text" placeholder="viewer"></label>
            </div>
            <div class="iam-actions-row">
                <button id="iam-user-create-btn" class="btn btn-primary" type="button">Create User</button>
            </div>
        </div>
    `;

    pane.querySelector("#iam-user-create-btn")?.addEventListener("click", async () => {
        const payload = {
            username: pane.querySelector("#iam-user-username").value.trim() || null,
            displayName: pane.querySelector("#iam-user-name").value.trim() || null,
            email: pane.querySelector("#iam-user-email").value.trim() || null,
            roles: splitCsv(pane.querySelector("#iam-user-roles").value),
            status: "ACTIVE"
        };
        const res = await apiJson("/api/v1/iam/users", {
            method: "POST",
            body: JSON.stringify(payload),
            skipDisconnectModal: true
        });
        if (!res.ok) {
            setStatus("error", formatApiErrorMessage(res.data, res.status));
            return;
        }
        setStatus("ok", `Created user '${res.data.displayName || res.data.email || res.data.id}'.`);
        await renderUsersTab();
    });

    pane.querySelectorAll("[data-add-role-btn]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const userId = btn.dataset.addRoleBtn;
            const role = pane.querySelector(`[data-add-role-select="${CSS.escape(userId)}"]`)?.value;
            if (!role) return;
            const res = await apiJson(`/api/v1/iam/users/${encodeURIComponent(userId)}/roles`, {
                method: "POST",
                body: JSON.stringify({ role }),
                skipDisconnectModal: true
            });
            setStatus(res.ok ? "ok" : "error",
                res.ok ? `Assigned '${role}' to ${userId}.` : formatApiErrorMessage(res.data, res.status));
            if (res.ok) await renderUsersTab();
        });
    });

    pane.querySelectorAll("[data-rm-role]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const userId = btn.dataset.userId;
            const roleId = btn.dataset.rmRole;
            const res = await apiJson(`/api/v1/iam/users/${encodeURIComponent(userId)}/roles/${encodeURIComponent(roleId)}`, {
                method: "DELETE",
                skipDisconnectModal: true
            });
            setStatus(res.ok ? "ok" : "error",
                res.ok ? `Removed role from ${userId}.` : formatApiErrorMessage(res.data, res.status));
            if (res.ok) await renderUsersTab();
        });
    });

    pane.querySelectorAll("[data-toggle-user]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const userId = btn.dataset.toggleUser;
            const nextStatus = btn.dataset.status === "ACTIVE" ? "SUSPENDED" : "ACTIVE";
            const res = await apiJson(`/api/v1/iam/users/${encodeURIComponent(userId)}`, {
                method: "PATCH",
                body: JSON.stringify({ status: nextStatus }),
                skipDisconnectModal: true
            });
            setStatus(res.ok ? "ok" : "error",
                res.ok ? `User ${userId} set to ${nextStatus}.` : formatApiErrorMessage(res.data, res.status));
            if (res.ok) await renderUsersTab();
        });
    });

    pane.querySelectorAll("[data-revoke-sessions]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const userId = btn.dataset.revokeSessions;
            const res = await apiJson(`/api/v1/iam/users/${encodeURIComponent(userId)}/revoke-sessions`, {
                method: "POST",
                skipDisconnectModal: true
            });
            setStatus(res.ok ? "ok" : "error",
                res.ok ? `Revoked ${res.data.revokedSessions} session(s) for ${userId}.` : formatApiErrorMessage(res.data, res.status));
        });
    });
}

async function renderRolesAndGrantsTab() {
    const pane = getPane("roles");
    if (!pane) return;
    const [rRes, pRes] = await Promise.all([
        apiJson("/api/v1/iam/roles", { isMutation: false, skipDisconnectModal: true }),
        apiJson("/api/v1/iam/permissions", { isMutation: false, skipDisconnectModal: true })
    ]);
    if (!rRes.ok || !pRes.ok) {
        pane.innerHTML = `<div class="inline-status error">${escapeHtml(formatApiErrorMessage(rRes.data || pRes.data, rRes.status || pRes.status))}</div>`;
        return;
    }
    const roles = rRes.data?.roles || [];
    const permissions = pRes.data?.permissions || [];
    const apps = state.siteInfo?.applications || [];
    const roleRows = roles.map(r => `
        <tr>
            <td><strong>${escapeHtml(r.name)}</strong>${r.systemBuiltin ? ` <span class="ds-badge">builtin</span>` : ""}</td>
            <td>${escapeHtml(r.description || "")}</td>
            <td>${r.systemBuiltin ? "" : `<button type="button" class="btn-mini btn-danger" data-del-role="${escapeHtml(r.id)}">Delete</button>`}</td>
        </tr>
    `).join("");
    const permRows = permissions.map(p => `
        <tr>
            <td>${escapeHtml(p.principalType)}:${escapeHtml(p.principalId)}</td>
            <td>${escapeHtml(p.datasheetId)}</td>
            <td>${escapeHtml(p.resourceType)}</td>
            <td class="iam-mono">${escapeHtml(p.resourceId)}</td>
            <td>${escapeHtml((p.actions || []).join(", "))}</td>
            <td><strong>${escapeHtml(p.effect)}</strong></td>
            <td><button type="button" class="btn-mini btn-danger" data-revoke-perm="${escapeHtml(p.id)}">Revoke</button></td>
        </tr>
    `).join("");
    const appOpts = apps.map(a => `<option value="${escapeHtml(a.id)}">${escapeHtml(a.name || a.id)}</option>`).join("");
    const roleOpts = roles.map(r => `<option value="${escapeHtml(r.name)}">${escapeHtml(r.name)}</option>`).join("");

    pane.innerHTML = `
        <div class="iam-section">
            <h4>Roles</h4>
            <table class="iam-table">
                <thead><tr><th>Role</th><th>Description</th><th>Actions</th></tr></thead>
                <tbody>${roleRows}</tbody>
            </table>
            <div class="iam-inline-form">
                <input id="iam-role-name" type="text" placeholder="Role name (e.g. analyst)">
                <input id="iam-role-desc" type="text" placeholder="Description">
                <button id="iam-role-create-btn" class="btn btn-primary" type="button">Create Role</button>
            </div>
            ${apps.length > 0 ? `
                <div class="iam-inline-form">
                    <select id="iam-gen-app">${appOpts}</select>
                    <label class="form-check"><input id="iam-gen-write" type="checkbox"> Allow Write</label>
                    <button id="iam-gen-role-btn" class="btn btn-secondary" type="button">Generate Role from Application</button>
                </div>
            ` : ""}
        </div>
        <div class="iam-section">
            <h4>Grant / Deny Resource Permission</h4>
            <div class="iam-form-grid">
                <label class="form-field"><span>Principal Type</span><select id="iam-perm-ptype"><option value="ROLE">ROLE</option><option value="USER">USER</option></select></label>
                <label class="form-field"><span>Principal (Role/User)</span><input id="iam-perm-pid" list="iam-role-datalist" type="text" placeholder="analyst"><datalist id="iam-role-datalist">${roleOpts}</datalist></label>
                <label class="form-field"><span>Datasheet</span><input id="iam-perm-ds" type="text" value="*"></label>
                <label class="form-field"><span>Resource Type</span>
                    <select id="iam-perm-rtype">
                        <option value="DATASOURCE">DATASOURCE</option>
                        <option value="TABLE">TABLE</option>
                        <option value="VIEW">VIEW</option>
                        <option value="UPDATE">UPDATE</option>
                        <option value="FORM">FORM</option>
                        <option value="REPORT">REPORT</option>
                        <option value="APPLICATION">APPLICATION</option>
                        <option value="ENDPOINT">ENDPOINT</option>
                        <option value="PLUGIN">PLUGIN</option>
                        <option value="ALL">ALL</option>
                    </select>
                </label>
                <label class="form-field"><span>Resource ID / Glob</span><input id="iam-perm-rid" type="text" placeholder="sales or *"></label>
                <label class="form-field"><span>Effect</span><select id="iam-perm-effect"><option value="ALLOW">ALLOW</option><option value="DENY">DENY</option></select></label>
            </div>
            <div class="iam-actions-checks">
                <label class="form-check"><input type="checkbox" name="iam-perm-act" value="read" checked> read</label>
                <label class="form-check"><input type="checkbox" name="iam-perm-act" value="write"> write</label>
                <label class="form-check"><input type="checkbox" name="iam-perm-act" value="alter"> alter</label>
                <label class="form-check"><input type="checkbox" name="iam-perm-act" value="delete"> delete</label>
                <button id="iam-perm-save-btn" class="btn btn-primary" type="button">Save Grant / Deny</button>
            </div>
        </div>
        <div class="iam-section">
            <h4>Active Permissions (${permissions.length})</h4>
            <table class="iam-table">
                <thead><tr><th>Principal</th><th>Datasheet</th><th>Type</th><th>Resource</th><th>Actions</th><th>Effect</th><th></th></tr></thead>
                <tbody>${permRows || `<tr><td colspan="7" class="iam-empty">No permissions defined yet.</td></tr>`}</tbody>
            </table>
        </div>
    `;

    pane.querySelector("#iam-role-create-btn")?.addEventListener("click", async () => {
        const name = pane.querySelector("#iam-role-name").value.trim();
        const description = pane.querySelector("#iam-role-desc").value.trim() || null;
        if (!name) return;
        const res = await apiJson("/api/v1/iam/roles", {
            method: "POST",
            body: JSON.stringify({ name, description }),
            skipDisconnectModal: true
        });
        setStatus(res.ok ? "ok" : "error",
            res.ok ? `Created role '${res.data.name}'.` : formatApiErrorMessage(res.data, res.status));
        if (res.ok) await renderRolesAndGrantsTab();
    });

    pane.querySelector("#iam-gen-role-btn")?.addEventListener("click", async () => {
        const appId = pane.querySelector("#iam-gen-app").value;
        const allowWrite = pane.querySelector("#iam-gen-write").checked;
        const res = await apiJson(`/api/v1/iam/roles/generate-for-application/${encodeURIComponent(appId)}`, {
            method: "POST",
            body: JSON.stringify({ allowWrite }),
            skipDisconnectModal: true
        });
        setStatus(res.ok ? "ok" : "error",
            res.ok ? `Generated role '${res.data.role.name}' with ${res.data.permissionsCreated} grant(s).` : formatApiErrorMessage(res.data, res.status));
        if (res.ok) await renderRolesAndGrantsTab();
    });

    pane.querySelector("#iam-perm-save-btn")?.addEventListener("click", async () => {
        const actions = Array.from(pane.querySelectorAll("input[name='iam-perm-act']:checked")).map(el => el.value);
        if (actions.length === 0) {
            setStatus("error", "Select at least one action (read/write/alter/delete).");
            return;
        }
        const payload = {
            principalType: pane.querySelector("#iam-perm-ptype").value,
            principalId: pane.querySelector("#iam-perm-pid").value.trim() || "*",
            datasheetId: pane.querySelector("#iam-perm-ds").value.trim() || "*",
            resourceType: pane.querySelector("#iam-perm-rtype").value,
            resourceId: pane.querySelector("#iam-perm-rid").value.trim() || "*",
            actions,
            effect: pane.querySelector("#iam-perm-effect").value
        };
        const res = await apiJson("/api/v1/iam/permissions", {
            method: "POST",
            body: JSON.stringify(payload),
            skipDisconnectModal: true
        });
        setStatus(res.ok ? "ok" : "error",
            res.ok ? `Saved ${res.data.effect} rule on ${res.data.resourceType}:${res.data.resourceId}.` : formatApiErrorMessage(res.data, res.status));
        if (res.ok) await renderRolesAndGrantsTab();
    });

    pane.querySelectorAll("[data-del-role]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const id = btn.dataset.delRole;
            if (!confirmDestructiveAction(`Delete role '${id}'?`)) return;
            const res = await apiJson(`/api/v1/iam/roles/${encodeURIComponent(id)}`, { method: "DELETE", skipDisconnectModal: true });
            setStatus(res.ok ? "ok" : "error", res.ok ? `Deleted role '${id}'.` : formatApiErrorMessage(res.data, res.status));
            if (res.ok) await renderRolesAndGrantsTab();
        });
    });

    pane.querySelectorAll("[data-revoke-perm]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const id = btn.dataset.revokePerm;
            const res = await apiJson(`/api/v1/iam/permissions/${encodeURIComponent(id)}`, { method: "DELETE", skipDisconnectModal: true });
            setStatus(res.ok ? "ok" : "error", res.ok ? "Permission revoked." : formatApiErrorMessage(res.data, res.status));
            if (res.ok) await renderRolesAndGrantsTab();
        });
    });
}

async function renderTokensTab() {
    const pane = getPane("tokens");
    if (!pane) return;
    const res = await apiJson("/api/v1/iam/tokens", { isMutation: false, skipDisconnectModal: true });
    if (!res.ok) {
        pane.innerHTML = `<div class="inline-status error">${escapeHtml(formatApiErrorMessage(res.data, res.status))}</div>`;
        return;
    }
    const tokens = res.data?.tokens || [];
    const rows = tokens.map(t => `
        <tr>
            <td><strong>${escapeHtml(t.name)}</strong></td>
            <td class="iam-mono">${escapeHtml(t.tokenPrefix)}…</td>
            <td>${escapeHtml(t.userId)}</td>
            <td>${escapeHtml((t.scopedRoles || []).join(", ") || "(all user roles)")}</td>
            <td>${t.revokedAt ? "Revoked" : "Active"}</td>
            <td>${t.revokedAt ? "" : `<button type="button" class="btn-mini btn-danger" data-revoke-token="${escapeHtml(t.id)}">Revoke</button>`}</td>
        </tr>
    `).join("");
    pane.innerHTML = `
        <div class="iam-section">
            <h4>Personal / Service API Tokens (<code>dsat_...</code>)</h4>
            <table class="iam-table">
                <thead><tr><th>Name</th><th>Prefix</th><th>User</th><th>Scoped Roles</th><th>Status</th><th></th></tr></thead>
                <tbody>${rows || `<tr><td colspan="6" class="iam-empty">No API tokens created yet.</td></tr>`}</tbody>
            </table>
        </div>
        <div class="iam-section">
            <h4>Create API Token</h4>
            <div class="iam-form-grid">
                <label class="form-field"><span>Name</span><input id="iam-tok-name" type="text" placeholder="CI Script"></label>
                <label class="form-field"><span>User ID (optional if signed in)</span><input id="iam-tok-user" type="text" placeholder="usr-..."></label>
                <label class="form-field"><span>Scoped Roles (CSV)</span><input id="iam-tok-roles" type="text" placeholder="Leave blank for all"></label>
            </div>
            <div class="iam-actions-row">
                <button id="iam-tok-create-btn" class="btn btn-primary" type="button">Mint API Token</button>
            </div>
            <div id="iam-tok-once" class="conn-details-box hidden"></div>
        </div>
    `;
    pane.querySelector("#iam-tok-create-btn")?.addEventListener("click", async () => {
        const resCreate = await apiJson("/api/v1/iam/my-tokens", {
            method: "POST",
            body: JSON.stringify({
                name: pane.querySelector("#iam-tok-name").value.trim() || "API Token",
                userId: pane.querySelector("#iam-tok-user").value.trim() || null,
                scopedRoles: splitCsv(pane.querySelector("#iam-tok-roles").value)
            }),
            skipDisconnectModal: true
        });
        if (!resCreate.ok) {
            setStatus("error", formatApiErrorMessage(resCreate.data, resCreate.status));
            return;
        }
        const once = pane.querySelector("#iam-tok-once");
        once.classList.remove("hidden");
        once.innerHTML = `<div><strong>Copy now (shown once):</strong></div><code class="iam-mono">${escapeHtml(resCreate.data.token)}</code>`;
        setStatus("ok", "Created API token.");
        await renderTokensTab();
    });
    pane.querySelectorAll("[data-revoke-token]").forEach(btn => {
        btn.addEventListener("click", async () => {
            const id = btn.dataset.revokeToken;
            const dRes = await apiJson(`/api/v1/iam/tokens/${encodeURIComponent(id)}`, { method: "DELETE", skipDisconnectModal: true });
            setStatus(dRes.ok ? "ok" : "error", dRes.ok ? "Token revoked." : formatApiErrorMessage(dRes.data, dRes.status));
            if (dRes.ok) await renderTokensTab();
        });
    });
}

async function renderStorageTab() {
    const pane = getPane("storage");
    if (!pane) return;
    const res = await apiJson("/api/v1/iam/storage/status", { isMutation: false, skipDisconnectModal: true });
    if (!res.ok) {
        pane.innerHTML = `<div class="inline-status error">${escapeHtml(formatApiErrorMessage(res.data, res.status))}</div>`;
        return;
    }
    const st = res.data || {};
    pane.innerHTML = `
        <div class="iam-section">
            <h4>Active IAM Database</h4>
            <div class="conn-details-box">
                <div class="conn-detail-row"><span class="conn-detail-label">Dialect</span><span class="conn-detail-val">${escapeHtml(st.dialect || "")}</span></div>
                <div class="conn-detail-row"><span class="conn-detail-label">JDBC URL</span><code class="conn-detail-val">${escapeHtml(st.jdbcUrl || "")}</code></div>
                <div class="conn-detail-row"><span class="conn-detail-label">Policy Version</span><span class="conn-detail-val">${escapeHtml(String(st.policyVersion ?? ""))}</span></div>
                <div class="conn-detail-row"><span class="conn-detail-label">Embedded SQLite</span><span class="conn-detail-val">${st.embeddedSqlite ? "Yes (local single-node)" : "No (shared DBMS)"}</span></div>
            </div>
        </div>
        <div class="iam-section">
            <h4>Migrate IAM Database to External DBMS</h4>
            <div class="iam-form-grid">
                <label class="form-field"><span>Target JDBC URL</span><input id="iam-mig-url" type="text" placeholder="jdbc:postgresql://host:5432/datasheet_iam"></label>
                <label class="form-field"><span>Username</span><input id="iam-mig-user" type="text"></label>
                <label class="form-field"><span>Password</span><input id="iam-mig-pass" type="password"></label>
                <label class="form-field"><span>Driver (optional)</span><input id="iam-mig-driver" type="text"></label>
            </div>
            <div class="iam-actions-row">
                <button id="iam-mig-test-btn" class="btn btn-secondary" type="button">Test Target Connection</button>
                <button id="iam-mig-run-btn" class="btn btn-primary" type="button">Migrate Now</button>
            </div>
        </div>
        <div class="iam-section">
            <h4>Portable Snapshot (Export / Import JSON)</h4>
            <div class="iam-actions-row">
                <button id="iam-snap-export-btn" class="btn btn-secondary" type="button">Export JSON</button>
                <button id="iam-snap-import-btn" class="btn btn-secondary" type="button">Import JSON</button>
            </div>
            <textarea id="iam-snap-json" class="spec-textarea" placeholder="Click Export JSON or paste snapshot JSON to import…"></textarea>
        </div>
    `;
    const readTarget = () => ({
        jdbcUrl: pane.querySelector("#iam-mig-url").value.trim(),
        username: pane.querySelector("#iam-mig-user").value.trim() || null,
        password: pane.querySelector("#iam-mig-pass").value || null,
        driverClassName: pane.querySelector("#iam-mig-driver").value.trim() || null
    });
    pane.querySelector("#iam-mig-test-btn")?.addEventListener("click", async () => {
        const tRes = await apiJson("/api/v1/iam/storage/test", { method: "POST", body: JSON.stringify(readTarget()), skipDisconnectModal: true });
        setStatus(tRes.ok ? "ok" : "error",
            tRes.ok ? `Connected to ${tRes.data.databaseProduct} (${tRes.data.dialect}).` : formatApiErrorMessage(tRes.data, tRes.status));
    });
    pane.querySelector("#iam-mig-run-btn")?.addEventListener("click", async () => {
        if (!confirmDestructiveAction("Copy IAM schema and data to the target database?")) return;
        const mRes = await apiJson("/api/v1/iam/storage/migrate", { method: "POST", body: JSON.stringify(readTarget()), skipDisconnectModal: true });
        setStatus(mRes.ok ? "ok" : "error",
            mRes.ok ? `Migrated ${mRes.data.totalRowsCopied} rows to ${mRes.data.targetDialect} (verified=${mRes.data.verified}).` : formatApiErrorMessage(mRes.data, mRes.status));
    });
    pane.querySelector("#iam-snap-export-btn")?.addEventListener("click", async () => {
        const eRes = await apiJson("/api/v1/iam/export?includeUsers=true", { isMutation: false, skipDisconnectModal: true });
        if (!eRes.ok) {
            setStatus("error", formatApiErrorMessage(eRes.data, eRes.status));
            return;
        }
        pane.querySelector("#iam-snap-json").value = JSON.stringify(eRes.data, null, 2);
        setStatus("ok", "Exported redacted IAM snapshot.");
    });
    pane.querySelector("#iam-snap-import-btn")?.addEventListener("click", async () => {
        try {
            const parsed = JSON.parse(pane.querySelector("#iam-snap-json").value || "{}");
            const iRes = await apiJson("/api/v1/iam/import", {
                method: "POST",
                body: JSON.stringify({ snapshot: parsed, replace: false }),
                skipDisconnectModal: true
            });
            setStatus(iRes.ok ? "ok" : "error",
                iRes.ok ? "Imported IAM snapshot." : formatApiErrorMessage(iRes.data, iRes.status));
        } catch (err) {
            setStatus("error", `Invalid JSON: ${err.message}`);
        }
    });
}

async function renderAuditTab() {
    const pane = getPane("audit");
    if (!pane) return;
    const res = await apiJson("/api/v1/iam/audit?limit=100", { isMutation: false, skipDisconnectModal: true });
    if (!res.ok) {
        pane.innerHTML = `<div class="inline-status error">${escapeHtml(formatApiErrorMessage(res.data, res.status))}</div>`;
        return;
    }
    const events = res.data?.events || [];
    const rows = events.map(ev => `
        <tr>
            <td>${escapeHtml(new Date(ev.eventTime).toLocaleString())}</td>
            <td>${escapeHtml(ev.eventType)}</td>
            <td>${escapeHtml(ev.actorSubject || ev.actorUserId || "-")}</td>
            <td>${escapeHtml(ev.resourceType || "")} ${escapeHtml(ev.resourceId || "")}</td>
            <td>${escapeHtml(ev.action || "")}</td>
            <td>${escapeHtml(ev.outcome || "")}</td>
        </tr>
    `).join("");
    pane.innerHTML = `
        <div class="iam-section">
            <h4>Recent IAM &amp; Access Audit Events (${events.length})</h4>
            <table class="iam-table">
                <thead><tr><th>Time</th><th>Event</th><th>Actor</th><th>Resource</th><th>Action</th><th>Outcome</th></tr></thead>
                <tbody>${rows || `<tr><td colspan="6" class="iam-empty">No audit events recorded yet.</td></tr>`}</tbody>
            </table>
        </div>
    `;
}

function splitCsv(raw) {
    return String(raw || "").split(",").map(s => s.trim()).filter(Boolean);
}

export function wireIamAdminEvents() {
    els.iamAdminClose?.addEventListener("click", closeIamAdminModal);
    els.iamAdminRefreshBtn?.addEventListener("click", () => void loadActiveTab());
    window.addEventListener("keydown", (e) => {
        if (e.key === "Escape" && els.iamAdminModal && !els.iamAdminModal.classList.contains("hidden")) {
            closeIamAdminModal();
        }
    });
    document.querySelectorAll("#iam-admin-modal .iam-tab-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            activeTab = btn.dataset.iamTab || "providers";
            setStatus("", "");
            void loadActiveTab();
        });
    });
}
