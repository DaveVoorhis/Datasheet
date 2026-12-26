package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.form.FormCell;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormWriteTarget;
import org.reldb.datasheet.iam.IamApiToken;
import org.reldb.datasheet.iam.IamAuditEvent;
import org.reldb.datasheet.iam.IamDatabaseMigrator;
import org.reldb.datasheet.iam.IamPermission;
import org.reldb.datasheet.iam.IamPolicyRule;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamRepository;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamRole;
import org.reldb.datasheet.iam.IamSnapshot;
import org.reldb.datasheet.iam.IamUser;
import org.reldb.datasheet.iam.IamUserIdentity;
import org.reldb.datasheet.iam.IamUserRole;
import org.reldb.datasheet.iam.IdentityProviderConfig;
import org.reldb.datasheet.iam.IdpPresets;
import org.reldb.datasheet.iam.OidcDiscoveryCache;
import org.reldb.datasheet.report.ReportChart;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportSection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Route module for IAM status, self-service capabilities/tokens, and admin RBAC,
 * IDAM provider, storage migration, snapshot export/import, and audit log management.
 */
@RequiredArgsConstructor
public class IamRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        // Self-service
        router.get("/api/v1/iam/whoami").blockingHandler(s.blocking(this::handleIamWhoAmI), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/iam/capabilities").blockingHandler(s.blockingDs(this::handleCapabilities), false);
        router.get("/api/v1/iam/my-tokens").blockingHandler(s.blocking(this::handleListMyTokens), false);
        router.post("/api/v1/iam/my-tokens").blockingHandler(s.blocking(this::handleCreateMyToken), false);
        router.delete("/api/v1/iam/my-tokens/:id").blockingHandler(s.blocking(this::handleDeleteMyToken), false);

        // Legacy policy & local HS256 JWT minting endpoints (preserved for backward compatibility)
        router.get("/api/v1/iam/policies").blockingHandler(s.blocking(this::handleListIamPolicies), false);
        router.post("/api/v1/iam/policies").blockingHandler(s.blocking(this::handleCreateIamPolicy), false);
        router.delete("/api/v1/iam/policies/:id").blockingHandler(s.blocking(this::handleDeleteIamPolicy), false);
        router.post("/api/v1/iam/tokens").blockingHandler(s.blocking(this::handleMintIamToken), false);

        // Admin: IDAM Providers
        router.get("/api/v1/iam/providers/presets").blockingHandler(s.blocking(this::handleProviderPresets), false);
        router.get("/api/v1/iam/providers").blockingHandler(s.blocking(this::handleListProviders), false);
        router.post("/api/v1/iam/providers").blockingHandler(s.blocking(this::handleCreateProvider), false);
        router.put("/api/v1/iam/providers/:id").blockingHandler(s.blocking(this::handleUpdateProvider), false);
        router.patch("/api/v1/iam/providers/:id").blockingHandler(s.blocking(this::handleUpdateProvider), false);
        router.delete("/api/v1/iam/providers/:id").blockingHandler(s.blocking(this::handleDeleteProvider), false);
        router.post("/api/v1/iam/providers/:id/test-discovery").blockingHandler(s.blocking(this::handleTestDiscovery), false);

        // Admin: Users & Role assignments
        router.get("/api/v1/iam/users").blockingHandler(s.blocking(this::handleListUsers), false);
        router.post("/api/v1/iam/users").blockingHandler(s.blocking(this::handleCreateUser), false);
        router.patch("/api/v1/iam/users/:id").blockingHandler(s.blocking(this::handleUpdateUser), false);
        router.delete("/api/v1/iam/users/:id").blockingHandler(s.blocking(this::handleDeleteUser), false);
        router.post("/api/v1/iam/users/:id/roles").blockingHandler(s.blocking(this::handleAssignUserRole), false);
        router.delete("/api/v1/iam/users/:id/roles/:roleId").blockingHandler(s.blocking(this::handleRemoveUserRole), false);
        router.post("/api/v1/iam/users/:id/revoke-sessions").blockingHandler(s.blocking(this::handleRevokeUserSessions), false);

        // Admin: Roles & App Role Generator
        router.get("/api/v1/iam/roles").blockingHandler(s.blocking(this::handleListRoles), false);
        router.post("/api/v1/iam/roles").blockingHandler(s.blocking(this::handleCreateRole), false);
        router.patch("/api/v1/iam/roles/:id").blockingHandler(s.blocking(this::handleUpdateRole), false);
        router.delete("/api/v1/iam/roles/:id").blockingHandler(s.blocking(this::handleDeleteRole), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/iam/roles/generate-for-application/:appId")
                .blockingHandler(s.blockingDs(this::handleGenerateRoleForApplication), false);

        // Admin: Granular Permissions
        router.get("/api/v1/iam/permissions").blockingHandler(s.blocking(this::handleListPermissions), false);
        router.post("/api/v1/iam/permissions").blockingHandler(s.blocking(this::handleUpsertPermission), false);
        router.delete("/api/v1/iam/permissions/:id").blockingHandler(s.blocking(this::handleDeletePermission), false);

        // Admin: API Tokens
        router.get("/api/v1/iam/tokens").blockingHandler(s.blocking(this::handleListAllApiTokens), false);
        router.delete("/api/v1/iam/tokens/:id").blockingHandler(s.blocking(this::handleAdminDeleteApiToken), false);

        // Admin: Portable IAM Storage, Migration & Snapshots
        router.get("/api/v1/iam/storage/status").blockingHandler(s.blocking(this::handleStorageStatus), false);
        router.post("/api/v1/iam/storage/test").blockingHandler(s.blocking(this::handleStorageTest), false);
        router.post("/api/v1/iam/storage/migrate").blockingHandler(s.blocking(this::handleStorageMigrate), false);
        router.get("/api/v1/iam/export").blockingHandler(s.blocking(this::handleExportSnapshot), false);
        router.post("/api/v1/iam/import").blockingHandler(s.blocking(this::handleImportSnapshot), false);

        // Admin: Audit Log
        router.get("/api/v1/iam/audit").blockingHandler(s.blocking(this::handleListAuditEvents), false);
    }

    // ==================== Self-Service ====================

    private void handleIamWhoAmI(RoutingContext ctx) {
        IamPrincipal p = s.iamService.currentPrincipalOrDefault();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("authEnabled", s.iamService.isAuthEnabled());
        out.put("authenticated", p.authenticated());
        out.put("subject", p.subject());
        out.put("roles", p.roles());
        out.put("scopes", p.scopes());
        out.put("permissions", p.permissions());
        out.put("admin", s.iamService.isAdmin(p));
        if (p.userId() != null) out.put("userId", p.userId());
        if (p.providerId() != null) out.put("providerId", p.providerId());
        if (p.email() != null) out.put("email", p.email());
        if (p.displayName() != null) out.put("displayName", p.displayName());
        if (p.authMethod() != null) out.put("authMethod", p.authMethod());
        JsonSupport.sendJson(ctx, 200, out);
    }

    private void handleCapabilities(RoutingContext ctx, DatasheetRuntime rt) {
        IamPrincipal principal = s.iamService.currentPrincipalOrDefault();
        List<String> dsIds = new ArrayList<>();
        rt.getCatalog().listSummaries().forEach(d -> dsIds.add(d.id()));
        rt.getRestCatalog().listSummaries().forEach(d -> dsIds.add(String.valueOf(d.get("datasourceId"))));
        rt.getExternalDsCatalog().listSummaries().forEach(d -> dsIds.add(String.valueOf(d.get("datasourceId"))));
        s.buildProgrammaticSummaries(rt).forEach(d -> dsIds.add(String.valueOf(d.get("datasourceId"))));
        s.buildFileSummaries(rt).forEach(d -> dsIds.add(String.valueOf(d.get("datasourceId"))));
        List<String> formIds = rt.getFormCatalog().listForms().stream().map(FormDefinition::id).toList();
        List<String> reportIds = s.buildReportSummaries(rt).stream().map(r -> String.valueOf(r.get("id"))).toList();
        List<String> appIds = s.buildApplicationSummaries(rt).stream().map(a -> String.valueOf(a.get("id"))).toList();
        JsonSupport.sendJson(ctx, 200, s.iamService.computeCapabilities(principal, dsIds, formIds, reportIds, appIds));
    }

    private void handleListMyTokens(RoutingContext ctx) {
        IamPrincipal p = s.iamService.currentPrincipalOrDefault();
        if (p.userId() == null) {
            JsonSupport.sendJson(ctx, 200, Map.of("tokens", List.of()));
            return;
        }
        List<IamApiToken> tokens = s.iamService.getRepository().listApiTokensForUser(p.userId()).stream()
                .map(IamApiToken::redactedCopy)
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("tokens", tokens));
    }

    private void handleCreateMyToken(RoutingContext ctx) {
        try {
            IamPrincipal p = s.iamService.currentPrincipalOrDefault();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String ownerUserId = p.userId();
            if (ownerUserId == null || ownerUserId.isBlank()) {
                if (s.iamService.isAdmin(p)) {
                    ownerUserId = RouterSupport.textOrNull(body, "userId");
                }
            }
            if (ownerUserId == null || ownerUserId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Personal API tokens require a signed-in IAM user account (or admin specifying userId)");
                return;
            }
            List<String> scopedRoles = RouterSupport.readStringList(body, "scopedRoles");
            if (!s.iamService.isAdmin(p) && !scopedRoles.isEmpty()) {
                for (String role : scopedRoles) {
                    if (!p.hasRole(role)) {
                        JsonSupport.sendError(ctx, 403, "Cannot scope API token to role you do not hold: " + role);
                        return;
                    }
                }
            }
            String name = RouterSupport.textOrNull(body, "name");
            Long expiresInSeconds = body.has("expiresInSeconds") && body.get("expiresInSeconds").isNumber()
                    ? body.get("expiresInSeconds").asLong()
                    : null;
            Map<String, Object> created = s.iamService.createApiToken(ownerUserId, name, scopedRoles, expiresInSeconds);
            JsonSupport.sendJson(ctx, 201, created);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteMyToken(RoutingContext ctx) {
        IamPrincipal p = s.iamService.currentPrincipalOrDefault();
        String id = ctx.pathParam("id");
        if (p.userId() == null) {
            JsonSupport.sendError(ctx, 403, "Signed-in IAM user account required");
            return;
        }
        boolean revoked = s.iamService.getRepository().revokeApiToken(id, p.userId());
        if (!revoked) {
            JsonSupport.sendError(ctx, 404, "API token not found: " + id);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "revoked", "id", id));
    }

    // ==================== Legacy Policies & Local JWT ====================

    private void handleListIamPolicies(RoutingContext ctx) {
        s.iamService.requireAdmin();
        JsonSupport.sendJson(ctx, 200, Map.of("policies", s.iamService.listPolicies()));
    }

    private void handleCreateIamPolicy(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            IamPolicyRule rule = JsonSupport.readBody(ctx, IamPolicyRule.class);
            IamPolicyRule saved = s.iamService.addPolicy(rule);
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteIamPolicy(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        if (!s.iamService.removePolicy(id)) {
            JsonSupport.sendError(ctx, 404, "IAM policy not found: " + id);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", id));
    }

    private void handleMintIamToken(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String subject = RouterSupport.textOrNull(body, "subject");
            List<String> roles = RouterSupport.readStringList(body, "roles");
            List<String> permissions = RouterSupport.readStringList(body, "permissions");
            long ttlSeconds = body.has("ttlSeconds") && body.get("ttlSeconds").isNumber()
                    ? body.get("ttlSeconds").asLong(3600L)
                    : 3600L;
            String token = s.iamService.mintLocalToken(subject, roles, permissions, ttlSeconds);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "token", token,
                    "tokenType", "Bearer",
                    "subject", subject == null ? "local-user" : subject,
                    "roles", roles,
                    "permissions", permissions,
                    "ttlSeconds", ttlSeconds));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    // ==================== Admin: Providers ====================

    private void handleProviderPresets(RoutingContext ctx) {
        s.iamService.requireAdmin();
        JsonSupport.sendJson(ctx, 200, Map.of("presets", IdpPresets.listPresets()));
    }

    private void handleListProviders(RoutingContext ctx) {
        s.iamService.requireAdmin();
        List<IdentityProviderConfig> list = s.iamService.getRepository().listProviders().stream()
                .map(IdentityProviderConfig::redactedCopy)
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("providers", list));
    }

    private void handleCreateProvider(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            IdentityProviderConfig incoming = JsonSupport.readBody(ctx, IdentityProviderConfig.class);
            IdentityProviderConfig saved = s.iamService.getRepository().upsertProvider(incoming);
            s.iamService.getDiscoveryCache().evict(saved.id());
            s.iamService.reloadSnapshot();
            recordAdminAudit("PROVIDER_SAVED", "PROVIDER", saved.id(), "upsert", Map.of("type", saved.providerType().name()));
            JsonSupport.sendJson(ctx, 201, saved.redactedCopy());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateProvider(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            String pathId = IdentityProviderConfig.normalizeId(ctx.pathParam("id"));
            IdentityProviderConfig existing = s.iamService.getRepository().findProvider(pathId).orElse(null);
            if (existing == null) {
                JsonSupport.sendError(ctx, 404, "Identity provider not found: " + pathId);
                return;
            }
            JsonNode body = JsonSupport.readBodyTree(ctx);
            com.fasterxml.jackson.databind.node.ObjectNode merged =
                    JsonSupport.MAPPER.valueToTree(existing);
            body.properties().forEach(entry -> {
                if ("clientSecret".equals(entry.getKey())) {
                    String raw = entry.getValue().isNull() ? "" : entry.getValue().asText("");
                    if (!raw.isBlank() && !"***".equals(raw.trim())) {
                        merged.put("clientSecret", raw.trim());
                    }
                } else if (!"id".equals(entry.getKey())) {
                    merged.set(entry.getKey(), entry.getValue());
                }
            });
            merged.put("id", existing.id());
            IdentityProviderConfig incoming = JsonSupport.MAPPER.treeToValue(merged, IdentityProviderConfig.class);
            IdentityProviderConfig saved = s.iamService.getRepository().upsertProvider(incoming);
            s.iamService.getDiscoveryCache().evict(saved.id());
            s.iamService.reloadSnapshot();
            recordAdminAudit("PROVIDER_SAVED", "PROVIDER", saved.id(), "update", Map.of("enabled", saved.enabled()));
            JsonSupport.sendJson(ctx, 200, saved.redactedCopy());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteProvider(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        boolean removed = s.iamService.getRepository().deleteProvider(id);
        if (!removed) {
            JsonSupport.sendError(ctx, 404, "Identity provider not found: " + id);
            return;
        }
        s.iamService.getDiscoveryCache().evict(id);
        s.iamService.reloadSnapshot();
        recordAdminAudit("PROVIDER_DELETED", "PROVIDER", id, "delete", Map.of());
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", id));
    }

    private void handleTestDiscovery(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            String id = ctx.pathParam("id");
            IdentityProviderConfig provider = s.iamService.getRepository().findProvider(id)
                    .orElseThrow(() -> new IllegalArgumentException("Identity provider not found: " + id));
            OidcDiscoveryCache.DiscoveryMetadata meta = s.iamService.getDiscoveryCache().resolveMetadata(provider, true);
            String jwks = null;
            if (provider.providerType() == IdentityProviderConfig.ProviderType.OIDC) {
                jwks = s.iamService.getDiscoveryCache().getJwksJson(provider, true);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("providerId", provider.id());
            out.put("metadata", meta);
            out.put("jwksAvailable", jwks != null && !jwks.isBlank());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, "Discovery test failed: " + e.getMessage());
        }
    }

    // ==================== Admin: Users ====================

    private void handleListUsers(RoutingContext ctx) {
        s.iamService.requireAdmin();
        IamRepository repo = s.iamService.getRepository();
        Map<String, List<IamUserRole>> rolesByUser = new LinkedHashMap<>();
        for (IamUserRole ur : repo.listUserRoles()) {
            rolesByUser.computeIfAbsent(ur.userId(), _ -> new ArrayList<>()).add(ur);
        }
        Map<String, List<IamUserIdentity>> idsByUser = new LinkedHashMap<>();
        for (IamUserIdentity ident : repo.listIdentities()) {
            idsByUser.computeIfAbsent(ident.userId(), _ -> new ArrayList<>()).add(ident);
        }
        List<Map<String, Object>> users = new ArrayList<>();
        for (IamUser u : repo.listUsers()) {
            Map<String, Object> row = JsonSupport.MAPPER.convertValue(u, new TypeReference<>() {});
            row.put("roles", rolesByUser.getOrDefault(u.id(), List.of()));
            row.put("identities", idsByUser.getOrDefault(u.id(), List.of()));
            users.add(row);
        }
        JsonSupport.sendJson(ctx, 200, Map.of("users", users));
    }

    private void handleCreateUser(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String id = RouterSupport.textOrNull(body, "id");
            if (id == null) {
                id = "usr-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            }
            String username = RouterSupport.textOrNull(body, "username");
            String displayName = RouterSupport.textOrNull(body, "displayName");
            String email = RouterSupport.textOrNull(body, "email");
            String rawStatus = RouterSupport.textOrNull(body, "status");
            IamUser.Status status = rawStatus == null
                    ? IamUser.Status.ACTIVE
                    : IamUser.Status.valueOf(rawStatus.trim().toUpperCase(Locale.ROOT));
            IamUser created = s.iamService.getRepository().createUser(id, username, displayName, email, status);
            String actor = s.iamService.currentPrincipalOrDefault().subject();
            for (String role : RouterSupport.readStringList(body, "roles")) {
                s.iamService.getRepository().assignUserRole(created.id(), role, "LOCAL", actor, null);
            }
            s.iamService.reloadSnapshot();
            recordAdminAudit("USER_CREATED", "USER", created.id(), "create", Map.of("status", created.status().name()));
            JsonSupport.sendJson(ctx, 201, created);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateUser(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            String userId = ctx.pathParam("id");
            IamRepository repo = s.iamService.getRepository();
            IamUser existing = repo.findUserById(userId).orElse(null);
            if (existing == null) {
                JsonSupport.sendError(ctx, 404, "User not found: " + userId);
                return;
            }
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String username = body.has("username") ? RouterSupport.textOrNull(body, "username") : existing.username();
            String displayName = body.has("displayName") ? RouterSupport.textOrNull(body, "displayName") : existing.displayName();
            String email = body.has("email") ? RouterSupport.textOrNull(body, "email") : existing.email();
            IamUser.Status status = body.has("status") && !body.get("status").isNull()
                    ? IamUser.Status.valueOf(body.get("status").asText().trim().toUpperCase(Locale.ROOT))
                    : existing.status();
            if (status != IamUser.Status.ACTIVE && isOnlyActiveAdmin(repo, userId)) {
                JsonSupport.sendError(ctx, 409, "Cannot suspend or disable the last active site-admin user");
                return;
            }
            IamUser updated = repo.updateUser(userId, username, displayName, email, status)
                    .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));
            if (status != IamUser.Status.ACTIVE) {
                repo.revokeAllSessionsForUser(userId);
            }
            s.iamService.reloadSnapshot();
            recordAdminAudit("USER_UPDATED", "USER", userId, "update", Map.of("status", updated.status().name()));
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteUser(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String userId = ctx.pathParam("id");
        IamRepository repo = s.iamService.getRepository();
        if (isOnlyActiveAdmin(repo, userId)) {
            JsonSupport.sendError(ctx, 409, "Cannot delete the last active site-admin user");
            return;
        }
        if (!repo.deleteUser(userId)) {
            JsonSupport.sendError(ctx, 404, "User not found: " + userId);
            return;
        }
        s.iamService.reloadSnapshot();
        recordAdminAudit("USER_DELETED", "USER", userId, "delete", Map.of());
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", userId));
    }

    private void handleAssignUserRole(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            String userId = ctx.pathParam("id");
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String role = RouterSupport.textOrNull(body, "role");
            if (role == null) role = RouterSupport.textOrNull(body, "roleId");
            if (role == null) role = RouterSupport.textOrNull(body, "roleName");
            if (role == null) {
                throw new IllegalArgumentException("'role' or 'roleId' is required");
            }
            Long expiresAt = body.has("expiresAt") && body.get("expiresAt").isNumber()
                    ? body.get("expiresAt").asLong()
                    : null;
            String actor = s.iamService.currentPrincipalOrDefault().subject();
            s.iamService.getRepository().assignUserRole(userId, role, "LOCAL", actor, expiresAt);
            s.iamService.reloadSnapshot();
            recordAdminAudit("ROLE_ASSIGNED", "USER", userId, role, Map.of());
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "assigned",
                    "userId", userId,
                    "role", role,
                    "roles", s.iamService.getRepository().listRolesForUser(userId)));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleRemoveUserRole(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String userId = ctx.pathParam("id");
        String roleId = ctx.pathParam("roleId");
        IamRepository repo = s.iamService.getRepository();
        boolean isAdminRole = IamRepository.SITE_ADMIN_ROLE_ID.equalsIgnoreCase(roleId)
                || IamRepository.SITE_ADMIN_ROLE_NAME.equalsIgnoreCase(roleId)
                || IamRepository.LEGACY_ADMIN_ROLE_NAME.equalsIgnoreCase(roleId);
        if (isAdminRole && isOnlyActiveAdmin(repo, userId)) {
            JsonSupport.sendError(ctx, 409, "Cannot remove site-admin from the last active admin user");
            return;
        }
        if (!repo.removeUserRole(userId, roleId, null)) {
            JsonSupport.sendError(ctx, 404, "User role assignment not found");
            return;
        }
        s.iamService.reloadSnapshot();
        recordAdminAudit("ROLE_REMOVED", "USER", userId, roleId, Map.of());
        JsonSupport.sendJson(ctx, 200, Map.of("status", "removed", "userId", userId, "roleId", roleId));
    }

    private void handleRevokeUserSessions(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String userId = ctx.pathParam("id");
        int count = s.iamService.getRepository().revokeAllSessionsForUser(userId);
        recordAdminAudit("SESSIONS_REVOKED", "USER", userId, "revoke-all", Map.of("count", count));
        JsonSupport.sendJson(ctx, 200, Map.of("status", "revoked", "userId", userId, "revokedSessions", count));
    }

    private boolean isOnlyActiveAdmin(IamRepository repo, String userId) {
        boolean userIsAdmin = repo.listRolesForUser(userId).stream()
                .anyMatch(ur -> IamRepository.SITE_ADMIN_ROLE_NAME.equalsIgnoreCase(ur.roleName())
                        || IamRepository.LEGACY_ADMIN_ROLE_NAME.equalsIgnoreCase(ur.roleName()));
        if (!userIsAdmin) {
            return false;
        }
        IamUser u = repo.findUserById(userId).orElse(null);
        return u != null && u.status() == IamUser.Status.ACTIVE && repo.countActiveAdmins() <= 1;
    }

    // ==================== Admin: Roles & App Role Generator ====================

    private void handleListRoles(RoutingContext ctx) {
        s.iamService.requireAdmin();
        JsonSupport.sendJson(ctx, 200, Map.of("roles", s.iamService.getRepository().listRoles()));
    }

    private void handleCreateRole(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String name = RouterSupport.textOrNull(body, "name");
            if (name == null) {
                throw new IllegalArgumentException("Role 'name' is required");
            }
            String id = RouterSupport.textOrNull(body, "id");
            if (id == null) {
                id = "role_" + name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
            }
            String desc = RouterSupport.textOrNull(body, "description");
            IamRole created = s.iamService.getRepository().createRole(id, name.trim(), desc, false);
            s.iamService.reloadSnapshot();
            recordAdminAudit("ROLE_CREATED", "ROLE", created.id(), "create", Map.of("name", created.name()));
            JsonSupport.sendJson(ctx, 201, created);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateRole(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            String roleId = ctx.pathParam("id");
            JsonNode body = JsonSupport.readBodyTree(ctx);
            IamRole existing = s.iamService.getRepository().findRoleById(roleId).orElse(null);
            if (existing == null) {
                JsonSupport.sendError(ctx, 404, "Role not found: " + roleId);
                return;
            }
            String name = body.has("name") ? RouterSupport.textOrNull(body, "name") : existing.name();
            String desc = body.has("description") ? RouterSupport.textOrNull(body, "description") : existing.description();
            IamRole updated = s.iamService.getRepository().updateRole(roleId, name, desc)
                    .orElseThrow(() -> new IllegalArgumentException("Role not found: " + roleId));
            s.iamService.reloadSnapshot();
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteRole(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String roleId = ctx.pathParam("id");
        IamRole existing = s.iamService.getRepository().findRoleById(roleId).orElse(null);
        if (existing == null) {
            JsonSupport.sendError(ctx, 404, "Role not found: " + roleId);
            return;
        }
        if (existing.systemBuiltin()) {
            JsonSupport.sendError(ctx, 409, "Cannot delete built-in system role: " + existing.name());
            return;
        }
        s.iamService.getRepository().deleteRole(roleId);
        s.iamService.reloadSnapshot();
        recordAdminAudit("ROLE_DELETED", "ROLE", roleId, "delete", Map.of("name", existing.name()));
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", roleId));
    }

    private void handleGenerateRoleForApplication(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        try {
            String appId = ctx.pathParam("appId");
            ApplicationDefinition app = rt.getApplicationService().getApplication(appId);
            ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(app);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean allowWrite = body != null && body.has("allowWrite") && body.get("allowWrite").asBoolean(false);
            String requestedRoleName = body != null ? RouterSupport.textOrNull(body, "roleName") : null;
            String roleName = requestedRoleName != null ? requestedRoleName : "app-" + app.id() + (allowWrite ? "-editor" : "-user");
            String datasheetId = rt.getId();
            String actor = s.iamService.currentPrincipalOrDefault().subject();

            IamRole role = s.iamService.getRepository().ensureRole(
                    roleName,
                    "Generated " + (allowWrite ? "read/write" : "read-only") + " role for application '" + app.name() + "'");
            Set<String> rwActions = allowWrite ? Set.of("read", "write") : Set.of("read");
            Set<String> readOnly = Set.of("read");

            List<IamPermission> created = new ArrayList<>();
            created.add(addGeneratedGrant(role, datasheetId, IamResourceType.APPLICATION, app.id(), readOnly, actor));
            for (FormDefinition form : resolved.forms()) {
                created.add(addGeneratedGrant(role, datasheetId, IamResourceType.FORM, form.id(), rwActions, actor));
            }
            for (ReportDefinition report : resolved.reports()) {
                created.add(addGeneratedGrant(role, datasheetId, IamResourceType.REPORT, report.id(), readOnly, actor));
            }
            for (String viewName : resolved.referencedViewNames()) {
                created.add(addGeneratedGrant(role, datasheetId, IamResourceType.VIEW, viewName, readOnly, actor));
            }
            for (String updateId : resolved.referencedUpdateIds()) {
                created.add(addGeneratedGrant(role, datasheetId, IamResourceType.UPDATE, updateId,
                        allowWrite ? rwActions : readOnly, actor));
            }

            // Collect underlying tables & lookup tables from forms and reports
            Set<String> rwTables = new LinkedHashSet<>();
            Set<String> readTables = new LinkedHashSet<>();
            for (FormDefinition form : resolved.forms()) {
                addTableTarget(rwTables, form.datasourceId(), form.tableName());
                for (FormWriteTarget wt : form.writeTargets()) {
                    addTableTarget(rwTables, wt.datasourceId(), wt.tableName());
                }
                for (FormCell cell : form.cells()) {
                    if (cell.subform() != null) {
                        addTableTarget(rwTables, cell.subform().datasourceId(), cell.subform().tableName());
                    }
                    if (cell.widget() != null && cell.widget().lookup() != null) {
                        addTableTarget(readTables, cell.widget().lookup().targetDatasourceId(), cell.widget().lookup().targetTable());
                    }
                    if (cell.widget() != null && cell.widget().properties() != null) {
                        Object dsObj = cell.widget().properties().get("lookupDatasourceId");
                        Object tblObj = cell.widget().properties().get("lookupTableName");
                        if (dsObj != null && tblObj != null) {
                            addTableTarget(readTables, String.valueOf(dsObj), String.valueOf(tblObj));
                        }
                    }
                }
            }
            for (ReportDefinition report : resolved.reports()) {
                addTableTarget(readTables, report.datasourceId(), report.tableName());
                for (ReportSection sec : report.sections()) {
                    addTableTarget(readTables, sec.datasourceId(), sec.tableName());
                }
                for (ReportChart ch : report.charts()) {
                    addTableTarget(readTables, ch.datasourceId(), ch.tableName());
                }
            }
            for (String tbl : rwTables) {
                created.add(addGeneratedGrant(role, datasheetId, IamResourceType.TABLE, tbl, rwActions, actor));
            }
            for (String tbl : readTables) {
                if (!rwTables.contains(tbl)) {
                    created.add(addGeneratedGrant(role, datasheetId, IamResourceType.TABLE, tbl, readOnly, actor));
                }
            }
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "role", role,
                    "applicationId", app.id(),
                    "allowWrite", allowWrite,
                    "permissionsCreated", created.size(),
                    "permissions", created));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private static void addTableTarget(Set<String> targets, String dsId, String tableName) {
        if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
            return;
        }
        String ds = dsId.trim();
        if ("views".equalsIgnoreCase(ds)) {
            return; // views are granted via IamResourceType.VIEW
        }
        targets.add(ds + ":" + tableName.trim());
    }

    private IamPermission addGeneratedGrant(
            IamRole role,
            String datasheetId,
            IamResourceType type,
            String resourceId,
            Set<String> actions,
            String actor) {
        IamPermission perm = new IamPermission(
                null, IamPermission.PrincipalType.ROLE, role.name(), datasheetId,
                type, resourceId, actions, IamPermission.Effect.ALLOW,
                "Generated for role " + role.name(), actor, System.currentTimeMillis(), null);
        return s.iamService.grantOrDenyPermission(perm, actor);
    }

    // ==================== Admin: Granular Permissions ====================

    private void handleListPermissions(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String typeFilter = ctx.queryParams().get("resourceType");
        String principalFilter = ctx.queryParams().get("principalId");
        String dsFilter = ctx.queryParams().get("datasheetId");
        List<IamPermission> list = s.iamService.getRepository().listPermissions().stream()
                .filter(p -> typeFilter == null || typeFilter.isBlank() || p.resourceType().name().equalsIgnoreCase(typeFilter))
                .filter(p -> principalFilter == null || principalFilter.isBlank() || p.principalId().equalsIgnoreCase(principalFilter))
                .filter(p -> dsFilter == null || dsFilter.isBlank() || "*".equals(p.datasheetId()) || p.datasheetId().equalsIgnoreCase(dsFilter))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("permissions", list));
    }

    private void handleUpsertPermission(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            IamPermission incoming = JsonSupport.readBody(ctx, IamPermission.class);
            String actor = s.iamService.currentPrincipalOrDefault().subject();
            IamPermission saved = s.iamService.grantOrDenyPermission(incoming, actor);
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeletePermission(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String actor = s.iamService.currentPrincipalOrDefault().subject();
        if (!s.iamService.revokePermission(id, actor)) {
            JsonSupport.sendError(ctx, 404, "Permission not found: " + id);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "revoked", "id", id));
    }

    // ==================== Admin: API Tokens ====================

    private void handleListAllApiTokens(RoutingContext ctx) {
        s.iamService.requireAdmin();
        List<IamApiToken> tokens = s.iamService.getRepository().listAllApiTokens().stream()
                .map(IamApiToken::redactedCopy)
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("tokens", tokens));
    }

    private void handleAdminDeleteApiToken(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        if (!s.iamService.getRepository().revokeApiToken(id, null)) {
            JsonSupport.sendError(ctx, 404, "API token not found: " + id);
            return;
        }
        recordAdminAudit("API_TOKEN_REVOKED", "TOKEN", id, "revoke", Map.of());
        JsonSupport.sendJson(ctx, 200, Map.of("status", "revoked", "id", id));
    }

    // ==================== Admin: Storage, Migration & Snapshots ====================

    private void handleStorageStatus(RoutingContext ctx) {
        s.iamService.requireAdmin();
        JsonSupport.sendJson(ctx, 200, s.iamService.getRepository().getStorageStatus());
    }

    private void handleStorageTest(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            IamDatabaseMigrator.TargetDbConfig target = new IamDatabaseMigrator.TargetDbConfig(
                    RouterSupport.textOrNull(body, "jdbcUrl"),
                    RouterSupport.textOrNull(body, "username"),
                    RouterSupport.textOrNull(body, "password"),
                    RouterSupport.textOrNull(body, "driverClassName"));
            JsonSupport.sendJson(ctx, 200, IamDatabaseMigrator.testTargetConnection(target));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleStorageMigrate(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            IamDatabaseMigrator.TargetDbConfig target = new IamDatabaseMigrator.TargetDbConfig(
                    RouterSupport.textOrNull(body, "jdbcUrl"),
                    RouterSupport.textOrNull(body, "username"),
                    RouterSupport.textOrNull(body, "password"),
                    RouterSupport.textOrNull(body, "driverClassName"));
            IamDatabaseMigrator.MigrateOptions opts = new IamDatabaseMigrator.MigrateOptions(
                    body.path("includeSessions").asBoolean(false),
                    !body.has("includeAudit") || body.path("includeAudit").asBoolean(true),
                    body.path("replace").asBoolean(false));
            IamDatabaseMigrator.IamMigrationReport report = IamDatabaseMigrator.migrate(
                    s.iamService.getRepository(), target, opts);
            recordAdminAudit("IAM_DB_MIGRATED", "STORAGE", report.targetDialect(), "migrate",
                    Map.of("totalRowsCopied", report.totalRowsCopied(), "verified", report.verified()));
            JsonSupport.sendJson(ctx, 200, report);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleExportSnapshot(RoutingContext ctx) {
        s.iamService.requireAdmin();
        boolean includeSecrets = "true".equalsIgnoreCase(ctx.queryParams().get("includeSecrets"));
        boolean includeUsers = !"false".equalsIgnoreCase(ctx.queryParams().get("includeUsers"));
        IamSnapshot snap = IamDatabaseMigrator.exportSnapshot(s.iamService.getRepository(), includeSecrets, includeUsers);
        JsonSupport.sendJson(ctx, 200, snap);
    }

    private void handleImportSnapshot(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean replace = body.has("replace") && body.get("replace").asBoolean(false);
            JsonNode snapNode = body.has("snapshot") && body.get("snapshot").isObject() ? body.get("snapshot") : body;
            IamSnapshot snap = JsonSupport.MAPPER.treeToValue(snapNode, IamSnapshot.class);
            Map<String, Object> result = IamDatabaseMigrator.importSnapshot(s.iamService.getRepository(), snap, replace);
            s.iamService.reloadSnapshot();
            recordAdminAudit("IAM_SNAPSHOT_IMPORTED", "STORAGE", "snapshot", replace ? "replace" : "merge", result);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    // ==================== Admin: Audit Log ====================

    private void handleListAuditEvents(RoutingContext ctx) {
        s.iamService.requireAdmin();
        String eventType = ctx.queryParams().get("eventType");
        int limit = parseIntParam(ctx.queryParams().get("limit"), 100, 1, 500);
        int offset = parseIntParam(ctx.queryParams().get("offset"), 0, 0, 100_000);
        List<IamAuditEvent> events = s.iamService.getRepository().listAuditEvents(eventType, limit, offset);
        JsonSupport.sendJson(ctx, 200, Map.of("events", events, "limit", limit, "offset", offset));
    }

    private void recordAdminAudit(String eventType, String resType, String resId, String action, Map<String, Object> details) {
        IamPrincipal p = s.iamService.currentPrincipalOrDefault();
        s.iamService.getRepository().recordAuditAsync(new IamAuditEvent(
                null, System.currentTimeMillis(), p.userId(), p.subject(),
                eventType, resType, resId, action, "OK", details, null));
    }

    private static int parseIntParam(String raw, int fallback, int min, int max) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Math.clamp(Integer.parseInt(raw.trim()), min, max);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
