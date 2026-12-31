package org.reldb.datasheet.iam;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.store.DatasheetContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Identity &amp; Access Management (IAM) service combining:
 * <ul>
 *     <li>Portable JDBC storage (SQLite default, migratable to PostgreSQL/SQL Server/MySQL/Oracle/etc.)</li>
 *     <li>Multi-provider IDAM authentication (OIDC, OAuth 2.0, BFF sessions, API tokens, offline JWT)</li>
 *     <li>Granular {@code read}/{@code write}/{@code alter}/{@code delete} RBAC across datasources,
 *         tables, views, updates, forms, reports, applications, endpoints, and plugins</li>
 *     <li>In-memory policy snapshot synchronized via monotonic {@code policy_version}</li>
 * </ul>
 */
@Slf4j
public class IamService implements AutoCloseable {

    public static final String API_TOKEN_PREFIX = "dsat_";
    public static final String SESSION_COOKIE_NAME = "DATASHEET_SESSION";
    public static final String OAUTH_STATE_COOKIE_NAME = "DATASHEET_OAUTH_STATE";
    private static final long POLICY_POLL_INTERVAL_MS = 1_500L;
    private static final int MAX_GLOB_CACHE_SIZE = 512;
    private static final Map<String, Pattern> GLOB_CACHE = new ConcurrentHashMap<>();

    private record PolicySnapshot(
            long policyVersion,
            long loadedAtMs,
            List<IdentityProviderConfig> providers,
            List<IamPermission> permissions,
            Map<String, IamUser> usersById,
            Map<String, Set<String>> activeRoleNamesByUserId,
            Map<String, String> roleNameById) {
    }

    @Getter
    private final boolean authEnabled;
    @Getter
    private final SiteConfig config;
    @Getter
    private final IamStorageConfig storageConfig;
    @Getter
    private final IamRepository repository;
    @Getter
    private final OidcDiscoveryCache discoveryCache;
    @Getter
    private final MultiIssuerJwtVerifier multiIssuerVerifier;
    @Getter
    private final OAuthFlowService oauthFlowService;
    private final JwtVerifier legacyVerifier;
    private final SecureRandom secureRandom = new SecureRandom();
    @Setter
    private volatile Supplier<String> activeDatasheetIdSupplier = () -> "default";
    private volatile PolicySnapshot snapshot;

    public IamService(SiteConfig config) {
        this.config = config;
        this.authEnabled = config.authEnabled();
        this.storageConfig = config.iamStorage() == null ? IamStorageConfig.defaults() : config.iamStorage();

        String jwks = config.jwksJson();
        if (jwks == null) {
            Path defaultJwks = config.dataDir().resolve("jwks.json");
            if (Files.isRegularFile(defaultJwks)) {
                try {
                    jwks = Files.readString(defaultJwks, StandardCharsets.UTF_8);
                } catch (Exception ignored) {
                }
            }
        }
        this.legacyVerifier = new JwtVerifier(
                config.jwtSecret(),
                config.jwtPublicKeyPem(),
                jwks,
                config.jwtIssuer(),
                config.jwtAudience());

        this.repository = new IamRepository(config.dataDir(), storageConfig);
        this.discoveryCache = new OidcDiscoveryCache(config.dataDir(), storageConfig.allowPrivateIdpUrls());
        this.multiIssuerVerifier = new MultiIssuerJwtVerifier(
                config.siteId(),
                storageConfig.sessionSecret(),
                config.jwtSecret(),
                legacyVerifier,
                discoveryCache);
        this.oauthFlowService = new OAuthFlowService(repository, discoveryCache, multiIssuerVerifier, storageConfig);
        this.snapshot = reloadSnapshotInternal();
    }

    // ==================== Snapshot & Multi-Node Cache Coherence ====================

    private PolicySnapshot currentSnapshot() {
        PolicySnapshot current = this.snapshot;
        long now = System.currentTimeMillis();
        if (current == null) {
            return reloadSnapshotInternal();
        }
        if (now - current.loadedAtMs() >= POLICY_POLL_INTERVAL_MS) {
            long dbVersion = repository.readPolicyVersion();
            if (dbVersion != current.policyVersion()) {
                return reloadSnapshotInternal();
            }
            this.snapshot = new PolicySnapshot(
                    current.policyVersion(), now, current.providers(), current.permissions(),
                    current.usersById(), current.activeRoleNamesByUserId(), current.roleNameById());
        }
        return this.snapshot;
    }

    public synchronized void reloadSnapshot() {
        reloadSnapshotInternal();
    }

    private synchronized PolicySnapshot reloadSnapshotInternal() {
        long now = System.currentTimeMillis();
        long dbVersion = repository.readPolicyVersion();
        List<IdentityProviderConfig> providers = List.copyOf(repository.listProviders());
        List<IamPermission> permissions = List.copyOf(repository.listPermissions());
        Map<String, IamUser> usersById = new LinkedHashMap<>();
        for (IamUser u : repository.listUsers()) {
            usersById.put(u.id(), u);
        }
        Map<String, String> roleNameById = new LinkedHashMap<>();
        for (IamRole r : repository.listRoles()) {
            roleNameById.put(r.id(), r.name());
        }
        Map<String, Set<String>> rolesByUser = new LinkedHashMap<>();
        for (IamUserRole ur : repository.listUserRoles()) {
            if (!ur.isExpired(now)) {
                rolesByUser.computeIfAbsent(ur.userId(), _ -> new LinkedHashSet<>()).add(ur.roleName());
            }
        }
        PolicySnapshot fresh = new PolicySnapshot(
                dbVersion, now, providers, permissions,
                Collections.unmodifiableMap(usersById),
                Collections.unmodifiableMap(rolesByUser),
                Collections.unmodifiableMap(roleNameById));
        this.snapshot = fresh;
        return fresh;
    }

    // ==================== Authentication ====================

    public IamPrincipal authenticateRequest(String rawBearerToken, String rawSessionCookie) {
        if (!authEnabled) {
            if (rawBearerToken != null && !rawBearerToken.isBlank()) {
                try {
                    return authenticateBearerInternal(rawBearerToken);
                } catch (Exception ignored) {
                    // Fall back to local admin when auth is disabled
                }
            }
            if (rawSessionCookie != null && !rawSessionCookie.isBlank()) {
                try {
                    return authenticateSessionCookie(rawSessionCookie);
                } catch (Exception ignored) {
                }
            }
            return IamPrincipal.ANONYMOUS_LOCAL_ADMIN;
        }
        if (rawBearerToken != null && !rawBearerToken.isBlank()) {
            return authenticateBearerInternal(rawBearerToken);
        }
        if (rawSessionCookie != null && !rawSessionCookie.isBlank()) {
            return authenticateSessionCookie(rawSessionCookie);
        }
        throw new UnauthorizedException("Authentication required: sign in or supply a valid Bearer token");
    }

    private IamPrincipal authenticateBearerInternal(String rawBearerToken) {
        String trimmed = rawBearerToken.trim();
        if (trimmed.startsWith(API_TOKEN_PREFIX)) {
            return authenticateApiToken(trimmed);
        }
        try {
            MultiIssuerJwtVerifier.VerifiedToken vt =
                    multiIssuerVerifier.verifyBearerToken(trimmed, currentSnapshot().providers());
            if (vt.prebuiltPrincipal() != null) {
                return enrichWithLiveUserState(vt.prebuiltPrincipal());
            }
            IdentityProviderConfig provider = vt.matchedProvider();
            Map<String, Object> claims = vt.claims();
            String externalSub = stringClaim(MultiIssuerJwtVerifier.resolveNestedClaim(claims, provider.subjectClaim()));
            String email = stringClaim(MultiIssuerJwtVerifier.resolveNestedClaim(claims, provider.emailClaim()));
            if (email != null) email = email.toLowerCase(Locale.ROOT);
            String name = stringClaim(MultiIssuerJwtVerifier.resolveNestedClaim(claims, provider.nameClaim()));
            Set<String> mappedRoles = MultiIssuerJwtVerifier.extractMappedRoles(provider, claims);

            Optional<IamUserIdentity> ident = repository.findIdentity(provider.id(), externalSub);
            if (ident.isPresent()) {
                IamUser user = repository.findUserById(ident.get().userId())
                        .orElseThrow(() -> new UnauthorizedException("Linked IAM user not found"));
                if (user.status() != IamUser.Status.ACTIVE) {
                    throw new UnauthorizedException("User account is " + user.status().name().toLowerCase(Locale.ROOT));
                }
                Set<String> mergedRoles = new LinkedHashSet<>(mappedRoles);
                Set<String> dbRoles = currentSnapshot().activeRoleNamesByUserId().get(user.id());
                if (dbRoles != null) mergedRoles.addAll(dbRoles);
                boolean isAdmin = isAdminRoleSet(mergedRoles);
                return new IamPrincipal(
                        user.username() != null ? user.username() : externalSub,
                        mergedRoles, Set.of(), Set.of(), claims,
                        true, isAdmin, user.id(), provider.id(), user.email(), user.displayName(), null, "oidc-jwt");
            }

            if (provider.allowedDomains() != null && !provider.allowedDomains().isEmpty()) {
                if (email == null || !email.contains("@")) {
                    throw new UnauthorizedException("Email required by provider domain policy");
                }
                String domain = email.substring(email.lastIndexOf('@') + 1);
                if (!provider.allowedDomains().contains(domain)) {
                    throw new UnauthorizedException("Email domain '" + domain + "' is not allowed");
                }
            }
            boolean isBootstrap = oauthFlowService.matchesBootstrapAdmin(provider.id(), externalSub, email);
            if (!isBootstrap && provider.provisioningMode() != IdentityProviderConfig.ProvisioningMode.JIT_ACTIVE) {
                throw new UnauthorizedException("User is not yet provisioned or approved on this Site");
            }
            Set<String> effectiveRoles = new LinkedHashSet<>(mappedRoles);
            effectiveRoles.addAll(provider.defaultRoles());
            if (isBootstrap) effectiveRoles.add(IamRepository.SITE_ADMIN_ROLE_NAME);
            boolean isAdmin = isAdminRoleSet(effectiveRoles);
            return new IamPrincipal(
                    externalSub, effectiveRoles, Set.of(), Set.of(), claims,
                    true, isAdmin, null, provider.id(), email, name != null ? name : externalSub, null, "oidc-jwt");
        } catch (UnauthorizedException ue) {
            throw ue;
        } catch (SecurityException e) {
            throw new UnauthorizedException(e.getMessage(), e);
        }
    }

    private IamPrincipal authenticateSessionCookie(String rawSessionCookie) {
        String hash = OAuthFlowService.sha256Hex(rawSessionCookie.trim());
        long now = System.currentTimeMillis();
        IamSession sess = repository.findSession(hash)
                .orElseThrow(() -> new UnauthorizedException("Session expired or invalid"));
        if (!sess.isActive(now)) {
            throw new UnauthorizedException("Session expired or revoked");
        }
        IamUser user = currentSnapshot().usersById().get(sess.userId());
        if (user == null) {
            user = repository.findUserById(sess.userId()).orElse(null);
        }
        if (user == null || user.status() != IamUser.Status.ACTIVE) {
            throw new UnauthorizedException("User account is inactive or revoked");
        }
        repository.touchSessionIfStale(hash, sess.lastSeenAt(), now, storageConfig.sessionIdleTtlSeconds());
        Set<String> roles = new LinkedHashSet<>();
        Set<String> dbRoles = currentSnapshot().activeRoleNamesByUserId().get(user.id());
        if (dbRoles != null) {
            roles.addAll(dbRoles);
        }
        boolean isAdmin = isAdminRoleSet(roles);
        String subject = user.username() != null ? user.username() : (user.email() != null ? user.email() : user.id());
        return new IamPrincipal(
                subject, roles, Set.of(), Set.of(), Map.of(),
                true, isAdmin, user.id(), sess.providerId(), user.email(), user.displayName(),
                hash.substring(0, 12), "session");
    }

    private IamPrincipal authenticateApiToken(String rawToken) {
        String hash = OAuthFlowService.sha256Hex(rawToken);
        long now = System.currentTimeMillis();
        IamApiToken tok = repository.findApiTokenByHash(hash)
                .orElseThrow(() -> new UnauthorizedException("Invalid API token"));
        if (!tok.isActive(now)) {
            throw new UnauthorizedException("API token expired or revoked");
        }
        IamUser user = currentSnapshot().usersById().get(tok.userId());
        if (user == null) {
            user = repository.findUserById(tok.userId()).orElse(null);
        }
        if (user == null || user.status() != IamUser.Status.ACTIVE) {
            throw new UnauthorizedException("API token owner is inactive or revoked");
        }
        repository.touchApiTokenIfStale(tok.id(), tok.lastUsedAt(), now);
        Set<String> userRoles = currentSnapshot().activeRoleNamesByUserId().getOrDefault(user.id(), Set.of());
        Set<String> effectiveRoles = new LinkedHashSet<>();
        if (tok.scopedRoles() != null && !tok.scopedRoles().isEmpty()) {
            for (String scoped : tok.scopedRoles()) {
                if (userRoles.stream().anyMatch(r -> r.equalsIgnoreCase(scoped))) {
                    effectiveRoles.add(scoped);
                }
            }
        } else {
            effectiveRoles.addAll(userRoles);
        }
        boolean isAdmin = isAdminRoleSet(effectiveRoles);
        String subject = user.username() != null ? user.username() : (user.email() != null ? user.email() : user.id());
        return new IamPrincipal(
                subject, effectiveRoles, Set.of(), Set.of(), Map.of("tokenId", tok.id()),
                true, isAdmin, user.id(), "api-token", user.email(), user.displayName(), null, "api-token");
    }

    private IamPrincipal enrichWithLiveUserState(IamPrincipal p) {
        if (p.userId() == null) {
            return p;
        }
        PolicySnapshot snap = currentSnapshot();
        IamUser user = snap.usersById().get(p.userId());
        if (user == null) {
            return p;
        }
        if (user.status() != IamUser.Status.ACTIVE) {
            throw new UnauthorizedException("User account is " + user.status().name().toLowerCase(Locale.ROOT));
        }
        Set<String> mergedRoles = new LinkedHashSet<>(p.roles());
        Set<String> dbRoles = snap.activeRoleNamesByUserId().get(user.id());
        if (dbRoles != null) {
            mergedRoles.addAll(dbRoles);
        }
        return p.withRolesAndAdmin(mergedRoles, p.admin() || isAdminRoleSet(mergedRoles));
    }

    public String mintInternalForwardingToken(IamPrincipal principal) {
        if (principal == null || !principal.authenticated()) {
            return null;
        }
        return multiIssuerVerifier.mintInternalForwardingToken(principal, 180L);
    }

    public IamPrincipal currentPrincipalOrDefault() {
        IamPrincipal p = IamContext.currentPrincipal();
        if (p != null) {
            return p;
        }
        return authEnabled ? IamPrincipal.UNAUTHENTICATED : IamPrincipal.ANONYMOUS_LOCAL_ADMIN;
    }

    // ==================== Granular Authorization Checks ====================

    public void requireResourcePermission(IamResourceType resourceType, String resourceId, IamAction action) {
        if (!authEnabled) {
            return;
        }
        IamPrincipal principal = currentPrincipalOrDefault();
        if (!hasResourcePermission(principal, resourceType, resourceId, action)) {
            repository.recordAuditAsync(new IamAuditEvent(
                    null, System.currentTimeMillis(), principal.userId(), principal.subject(),
                    "ACCESS_DENIED", resourceType.name(), resourceId, action.wireName(), "DENY", Map.of(), null));
            throw new SecurityException("Forbidden: missing '" + action.wireName() + "' permission on "
                    + resourceType.name().toLowerCase(Locale.ROOT) + " '" + resourceId + "'");
        }
    }

    public void requireNotExplicitlyDenied(IamResourceType resourceType, String resourceId, IamAction action) {
        if (!authEnabled) {
            return;
        }
        IamPrincipal principal = currentPrincipalOrDefault();
        String rId = (resourceId == null || resourceId.isBlank()) ? "*" : resourceId.trim();
        String act = action == null ? "read" : action.wireName();
        if (evaluatePermissions(principal, resourceType, rId, act) == Decision.DENY) {
            repository.recordAuditAsync(new IamAuditEvent(
                    null, System.currentTimeMillis(), principal.userId(), principal.subject(),
                    "ACCESS_DENIED", resourceType.name(), rId, act, "DENY", Map.of("explicitDeny", true), null));
            throw new SecurityException("Forbidden: explicitly denied '" + act + "' on "
                    + resourceType.name().toLowerCase(Locale.ROOT) + " '" + rId + "'");
        }
    }

    public void requireDatasourcePermission(String datasourceId, IamAction action) {
        requireResourcePermission(IamResourceType.DATASOURCE, datasourceId, action);
    }

    public void requireTablePermission(String datasourceId, String tableName, String action) {
        if (!authEnabled) {
            return;
        }
        IamPrincipal principal = currentPrincipalOrDefault();
        if (!hasTablePermission(principal, datasourceId, tableName, action)) {
            repository.recordAuditAsync(new IamAuditEvent(
                    null, System.currentTimeMillis(), principal.userId(), principal.subject(),
                    "ACCESS_DENIED", "TABLE", datasourceId + ":" + tableName, action, "DENY", Map.of(), null));
            throw new SecurityException("Forbidden: missing permission for table '" + datasourceId + "/" + tableName
                    + "' action '" + action + "'");
        }
    }

    public void requireControlPlanePermission(String datasourceId, String table, String action) {
        if (!authEnabled) {
            return;
        }
        String lower = datasourceId == null ? "" : datasourceId.trim().toLowerCase(Locale.ROOT);
        IamAction act = IamAction.parse(action);
        if (lower.startsWith("form:")) {
            String formId = datasourceId.substring("form:".length());
            IamAction mapped = act == IamAction.READ ? IamAction.READ : IamAction.ALTER;
            requireResourcePermission(IamResourceType.FORM, formId, mapped);
            return;
        }
        if ("forms".equals(lower)) {
            IamAction mapped = act == IamAction.READ ? IamAction.READ : IamAction.ALTER;
            requireResourcePermission(IamResourceType.FORM, "*", mapped);
            return;
        }
        if (lower.startsWith("report:")) {
            String reportId = datasourceId.substring("report:".length());
            IamAction mapped = act == IamAction.READ ? IamAction.READ : IamAction.ALTER;
            requireResourcePermission(IamResourceType.REPORT, reportId, mapped);
            return;
        }
        if ("reports".equals(lower)) {
            IamAction mapped = act == IamAction.READ ? IamAction.READ : IamAction.ALTER;
            requireResourcePermission(IamResourceType.REPORT, "*", mapped);
            return;
        }
        if (lower.startsWith("app:")) {
            String appId = datasourceId.substring("app:".length());
            IamAction mapped = act == IamAction.READ ? IamAction.READ : IamAction.ALTER;
            requireResourcePermission(IamResourceType.APPLICATION, appId, mapped);
            return;
        }
        if ("applications".equals(lower)) {
            IamAction mapped = act == IamAction.READ ? IamAction.READ : IamAction.ALTER;
            requireResourcePermission(IamResourceType.APPLICATION, "*", mapped);
            return;
        }
        if (act == IamAction.READ) {
            requireTablePermission(datasourceId, table, "read");
        } else {
            requireAdmin();
        }
    }

    public void requireEndpointPermission(EndpointDefinition def, String method, String relativePath) {
        if (!authEnabled) {
            return;
        }
        IamPrincipal principal = currentPrincipalOrDefault();
        if (!hasEndpointPermission(principal, def, method, relativePath)) {
            String target = def != null ? def.endpointId() : (method + " " + relativePath);
            throw new SecurityException("Forbidden: missing permission for endpoint '" + target + "'");
        }
    }

    public void requirePluginPermission(String pluginName, String action) {
        if (!authEnabled) {
            return;
        }
        IamPrincipal principal = currentPrincipalOrDefault();
        if (!hasPluginPermission(principal, pluginName, action)) {
            throw new SecurityException("Forbidden: missing permission for plugin '" + pluginName
                    + "' action '" + action + "'");
        }
    }

    public void requireAdmin() {
        if (!authEnabled) {
            return;
        }
        IamPrincipal principal = currentPrincipalOrDefault();
        if (!isAdmin(principal)) {
            throw new SecurityException("Forbidden: admin role required");
        }
    }

    public boolean isAdmin(IamPrincipal principal) {
        if (principal == null || (!principal.authenticated() && authEnabled)) {
            return false;
        }
        if (isUserInactiveIfTracked(principal)) {
            return false;
        }
        Decision ruleDecision = evaluatePermissions(principal, IamResourceType.ADMIN, "*", "admin");
        if (ruleDecision == Decision.DENY) {
            return false;
        }
        if (principal.admin()) {
            return true;
        }
        return ruleDecision == Decision.ALLOW;
    }

    public boolean hasAnyDatasheetReadAccess(IamPrincipal principal, String datasheetId) {
        if (!authEnabled) {
            return true;
        }
        if (principal == null || !principal.authenticated()) {
            return false;
        }
        if (isUserInactiveIfTracked(principal)) {
            return false;
        }
        String dsId = (datasheetId == null || datasheetId.isBlank()) ? safeActiveDatasheetId() : datasheetId.trim();
        return DatasheetContext.withDatasheetId(dsId, () -> {
            Decision explicitDs = evaluatePermissions(principal, IamResourceType.DATASHEET, dsId, "read");
            if (explicitDs == Decision.DENY) {
                return false;
            }
            if (principal.admin()) {
                return true;
            }
            if (explicitDs == Decision.ALLOW) {
                return true;
            }
            if (matchesClaimPermission(principal, "datasheet", dsId, "read")) {
                return true;
            }
            PolicySnapshot snap = currentSnapshot();
            long now = System.currentTimeMillis();
            for (IamPermission perm : snap.permissions()) {
                if (perm.isExpired(now) || perm.effect() != IamPermission.Effect.ALLOW) {
                    continue;
                }
                if (!"*".equals(perm.datasheetId()) && !perm.datasheetId().equalsIgnoreCase(dsId)) {
                    continue;
                }
                if (matchesPrincipal(principal, perm, snap)) {
                    return true;
                }
            }
            return !principal.permissions().isEmpty() || !principal.scopes().isEmpty();
        });
    }

    public <T> T evaluateForDatasheet(String datasheetId, java.util.function.Supplier<T> supplier) {
        if (datasheetId == null || datasheetId.isBlank()) {
            return supplier.get();
        }
        return DatasheetContext.withDatasheetId(datasheetId, supplier);
    }

    public boolean hasResourcePermission(
            IamPrincipal principal,
            IamResourceType resourceType,
            String resourceId,
            IamAction action) {
        if (principal == null || (!principal.authenticated() && authEnabled)) {
            return false;
        }
        if (isUserInactiveIfTracked(principal)) {
            return false;
        }
        String rId = (resourceId == null || resourceId.isBlank()) ? "*" : resourceId.trim();
        String act = action == null ? "read" : action.wireName();

        Decision direct = evaluatePermissions(principal, resourceType, rId, act);
        if (direct == Decision.DENY) {
            return false;
        }
        if (principal.admin()) {
            return true;
        }
        if (direct == Decision.ALLOW) {
            return true;
        }
        // Check embedded claim permissions (for legacy LOCAL_JWT tokens)
        return matchesClaimPermission(principal, resourceType.name().toLowerCase(Locale.ROOT), rId, act);
    }

    public boolean hasDatasourcePermission(IamPrincipal principal, String datasourceId, IamAction action) {
        if (principal == null || (!principal.authenticated() && authEnabled)) {
            return false;
        }
        if (isUserInactiveIfTracked(principal)) {
            return false;
        }
        String ds = (datasourceId == null || datasourceId.isBlank()) ? "*" : datasourceId.trim();
        String act = action == null ? "read" : action.wireName();
        Decision dsDecision = evaluatePermissions(principal, IamResourceType.DATASOURCE, ds, act);
        if (dsDecision == Decision.DENY) {
            return false;
        }
        if (principal.admin()) {
            return true;
        }
        if (dsDecision == Decision.ALLOW) {
            return true;
        }
        return matchesClaimPermission(principal, "datasource", ds, act)
                || (action == IamAction.READ && hasAnyWildcardTableReadClaim(principal, ds));
    }

    public boolean hasAnyDatasourceReadAccess(IamPrincipal principal, String datasourceId, List<String> knownTables) {
        if (!authEnabled || isAdmin(principal)) {
            return true;
        }
        if (hasDatasourcePermission(principal, datasourceId, IamAction.READ)) {
            return true;
        }
        if (knownTables != null) {
            for (String tbl : knownTables) {
                if (hasTablePermission(principal, datasourceId, tbl, "read")) {
                    return true;
                }
            }
        }
        return hasTablePermission(principal, datasourceId, "*", "read");
    }

    public boolean hasTablePermission(IamPrincipal principal, String datasourceId, String tableName, String action) {
        if (principal == null || (!principal.authenticated() && authEnabled)) {
            return false;
        }
        if (isUserInactiveIfTracked(principal)) {
            return false;
        }
        String ds = datasourceId == null ? "*" : datasourceId.trim();
        String tbl = tableName == null ? "*" : tableName.trim();
        String act = action == null ? "read" : action.trim().toLowerCase(Locale.ROOT);
        String target = ds + ":" + tbl;

        // 1. Explicit DENY rules always win (table OR parent datasource level)
        Decision tableDecision = evaluatePermissions(principal, IamResourceType.TABLE, target, act);
        String dsMappedAction = mapTableActionToDatasourceAction(act);
        Decision dsDecision = evaluatePermissions(principal, IamResourceType.DATASOURCE, ds, dsMappedAction);
        if (tableDecision == Decision.DENY || dsDecision == Decision.DENY) {
            return false;
        }
        if (principal.admin()) {
            return true;
        }
        // site:system/Mcp_Audit requires explicit TABLE:site:system:Mcp_Audit:<action> for non-admins.
        if (isMcpAuditTable(ds, tbl)) {
            return hasExplicitMcpAuditPermission(principal, act);
        }
        // System/control-plane datasources cannot be mutated via wildcard policies by non-admins.
        if (isSystemControlPlaneDatasource(ds) && isWriteAction(act)) {
            return false;
        }
        if (tableDecision == Decision.ALLOW || dsDecision == Decision.ALLOW) {
            return true;
        }
        // 2. Check embedded JWT permissions/scopes: table:<ds>:<table>:<action> or datasource:<ds>:<action>
        return matchesClaimPermission(principal, "table", target, act)
                || matchesClaimPermission(principal, "datasource", ds, dsMappedAction);
    }

    public void recordMcpAudit(org.reldb.datasheet.mcp.McpAuditRecord record) {
        if (repository != null && record != null) {
            repository.recordMcpAuditSync(record);
        }
    }

    private static boolean isMcpAuditTable(String ds, String tbl) {
        return ("site:system".equalsIgnoreCase(ds) || "cell:system".equalsIgnoreCase(ds))
                && "Mcp_Audit".equalsIgnoreCase(tbl);
    }

    private boolean hasExplicitMcpAuditPermission(IamPrincipal principal, String action) {
        PolicySnapshot snap = currentSnapshot();
        long now = System.currentTimeMillis();
        String activeDs = safeActiveDatasheetId();
        boolean allowed = false;
        for (IamPermission perm : snap.permissions()) {
            if (perm.isExpired(now)) {
                continue;
            }
            if (!"*".equals(perm.datasheetId()) && !perm.datasheetId().equalsIgnoreCase(activeDs)) {
                continue;
            }
            if (perm.resourceType() != IamResourceType.TABLE) {
                continue;
            }
            String rid = perm.resourceId();
            if (rid == null
                    || (!"site:system:Mcp_Audit".equalsIgnoreCase(rid.trim())
                        && !"cell:system:Mcp_Audit".equalsIgnoreCase(rid.trim()))) {
                continue;
            }
            if (!matchesPrincipal(principal, perm, snap)) {
                continue;
            }
            if (!matchesAction(perm.actions(), action, true)) {
                continue;
            }
            if (perm.effect() == IamPermission.Effect.DENY) {
                return false;
            }
            allowed = true;
        }
        return allowed
                || principal.permissions().stream().anyMatch(raw ->
                        raw != null && (raw.equalsIgnoreCase("table:site:system:Mcp_Audit:" + action)
                                || raw.equalsIgnoreCase("table:cell:system:Mcp_Audit:" + action)));
    }

    private static String mapTableActionToDatasourceAction(String tableAction) {
        return switch (tableAction) {
            case "read", "select", "list", "view" -> "read";
            case "insert", "update", "write" -> "write";
            case "delete" -> "write"; // DATASOURCE:write allows row deletes; DATASOURCE:delete is for unregister/DROP
            case "ddl", "alter" -> "alter";
            default -> tableAction;
        };
    }

    public static boolean isSystemControlPlaneDatasource(String datasourceId) {
        if (datasourceId == null) {
            return false;
        }
        String lower = datasourceId.trim().toLowerCase(Locale.ROOT);
        return "site:system".equals(lower)
                || "cell:system".equals(lower)
                || "forms".equals(lower)
                || lower.startsWith("form:")
                || "applications".equals(lower)
                || lower.startsWith("app:")
                || "reports".equals(lower)
                || lower.startsWith("report:");
    }

    private static boolean isWriteAction(String act) {
        return "insert".equals(act) || "update".equals(act) || "delete".equals(act)
                || "write".equals(act) || "ddl".equals(act) || "alter".equals(act) || "manage".equals(act);
    }

    public boolean hasEndpointPermission(
            IamPrincipal principal,
            EndpointDefinition def,
            String method,
            String relativePath) {
        if (principal == null || (!principal.authenticated() && authEnabled)) {
            return false;
        }
        if (isUserInactiveIfTracked(principal)) {
            return false;
        }
        String effectiveMethod = (def != null ? def.method() : method);
        effectiveMethod = effectiveMethod == null ? "*" : effectiveMethod.trim().toUpperCase(Locale.ROOT);
        String templateOrPath = (def != null && def.pathTemplate() != null)
                ? def.pathTemplate()
                : (relativePath == null ? "/" : relativePath);
        String epId = def != null ? def.endpointId() : null;

        String targetByPath = effectiveMethod + ":" + templateOrPath;
        String targetById = epId != null ? (effectiveMethod + ":" + epId) : null;

        Decision d1 = evaluatePermissions(principal, IamResourceType.ENDPOINT, targetByPath, "invoke");
        Decision d2 = targetById != null
                ? evaluatePermissions(principal, IamResourceType.ENDPOINT, targetById, "invoke")
                : Decision.ABSTAIN;
        Decision d3 = epId != null
                ? evaluatePermissions(principal, IamResourceType.ENDPOINT, epId, "invoke")
                : Decision.ABSTAIN;
        if (d1 == Decision.DENY || d2 == Decision.DENY || d3 == Decision.DENY) {
            return false;
        }
        if (principal.admin()) {
            return true;
        }
        if (d1 == Decision.ALLOW || d2 == Decision.ALLOW || d3 == Decision.ALLOW) {
            return true;
        }
        return matchesClaimPermission(principal, "endpoint", targetByPath, "invoke")
                || (targetById != null && matchesClaimPermission(principal, "endpoint", targetById, "invoke"))
                || (epId != null && matchesClaimPermission(principal, "endpoint", epId, "invoke"));
    }

    public boolean hasPluginPermission(IamPrincipal principal, String pluginName, String action) {
        if (principal == null || (!principal.authenticated() && authEnabled)) {
            return false;
        }
        if (isUserInactiveIfTracked(principal)) {
            return false;
        }
        String name = pluginName == null ? "*" : pluginName.trim();
        String act = action == null ? "invoke" : action.trim().toLowerCase(Locale.ROOT);

        Decision decision = evaluatePermissions(principal, IamResourceType.PLUGIN, name, act);
        if (decision == Decision.DENY) {
            return false;
        }
        if (principal.admin()) {
            return true;
        }
        if (decision == Decision.ALLOW) {
            return true;
        }
        return matchesClaimPermission(principal, "plugin", name, act);
    }

    public record PrincipalAccessSummary(
            boolean authenticated,
            boolean admin,
            boolean canReadAnyDatasheet,
            boolean canReadAnyData,
            boolean canInsertAnyData,
            boolean canUpdateAnyData,
            boolean canDeleteAnyData,
            boolean canAlterAnySchema,
            boolean canDeleteAnyDatasource,
            boolean canReadAnyView,
            boolean canWriteAnyView,
            boolean canAlterAnyView,
            boolean canReadAnyUpdate,
            boolean canExecuteAnyUpdate,
            boolean canAlterAnyUpdate,
            boolean canReadAnyForm,
            boolean canWriteAnyForm,
            boolean canAlterAnyForm,
            boolean canReadAnyReport,
            boolean canAlterAnyReport,
            boolean canReadAnyApp,
            boolean canAlterAnyApp,
            boolean canInvokeAnyEndpoint,
            boolean canReadAnyGit) {

        public boolean canWriteAnyData() {
            return canInsertAnyData || canUpdateAnyData || canDeleteAnyData;
        }

        public static final PrincipalAccessSummary FULL_ADMIN = new PrincipalAccessSummary(
                true, true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true, true, true, true, true);

        public static final PrincipalAccessSummary UNAUTHENTICATED = new PrincipalAccessSummary(
                false, false, false, false, false, false, false, false, false, false, false, false,
                false, false, false, false, false, false, false, false, false, false, false, false);
    }

    /**
     * Summarizes a principal's effective RBAC capabilities within {@code datasheetId} without
     * emitting {@code ACCESS_DENIED} audit events. Honors explicit {@code DENY} rules over {@code ALLOW}.
     */
    public Set<String> resolveEffectiveRoles(IamPrincipal principal) {
        Set<String> resolved = new LinkedHashSet<>();
        if (principal == null) {
            return resolved;
        }
        PolicySnapshot snap = currentSnapshot();
        if (principal.roles() != null) {
            for (String rawRole : principal.roles()) {
                if (rawRole == null || rawRole.isBlank()) {
                    continue;
                }
                String clean = rawRole.trim();
                if (clean.startsWith("role:")) {
                    clean = clean.substring("role:".length()).trim();
                }
                if (!clean.isEmpty()) {
                    resolved.add(clean);
                }
            }
        }
        if (!"api-token".equals(principal.authMethod())) {
            String matchedUserId = null;
            if (principal.userId() != null && snap.usersById().containsKey(principal.userId())) {
                matchedUserId = principal.userId();
            } else {
                String subject = principal.subject();
                String email = principal.email();
                for (IamUser user : snap.usersById().values()) {
                    if (user.status() != IamUser.Status.ACTIVE) {
                        continue;
                    }
                    boolean matchSubject = subject != null && !subject.isBlank()
                            && user.username() != null && user.username().equalsIgnoreCase(subject.trim());
                    boolean matchEmail = email != null && !email.isBlank()
                            && user.email() != null && user.email().equalsIgnoreCase(email.trim());
                    if (matchSubject || matchEmail) {
                        matchedUserId = user.id();
                        break;
                    }
                }
            }
            if (matchedUserId != null) {
                IamUser tracked = snap.usersById().get(matchedUserId);
                if (tracked == null || tracked.status() == IamUser.Status.ACTIVE) {
                    Set<String> dbRoles = snap.activeRoleNamesByUserId().get(matchedUserId);
                    if (dbRoles != null) {
                        resolved.addAll(dbRoles);
                    }
                }
            }
        }
        // Add bidirectional role ID <-> role name mappings from snapshot
        Set<String> expanded = new LinkedHashSet<>(resolved);
        for (String role : resolved) {
            String mappedName = snap.roleNameById().get(role);
            if (mappedName != null && !mappedName.isBlank()) {
                expanded.add(mappedName);
            }
            for (Map.Entry<String, String> e : snap.roleNameById().entrySet()) {
                if (e.getValue() != null && e.getValue().equalsIgnoreCase(role)) {
                    expanded.add(e.getKey());
                }
            }
        }
        return Collections.unmodifiableSet(expanded);
    }

    public PrincipalAccessSummary summarizePrincipalAccess(IamPrincipal principal, String datasheetId) {
        if (!authEnabled || isAdmin(principal)) {
            return PrincipalAccessSummary.FULL_ADMIN;
        }
        if (principal == null || !principal.authenticated() || isUserInactiveIfTracked(principal)) {
            return PrincipalAccessSummary.UNAUTHENTICATED;
        }
        String dsScope = (datasheetId == null || datasheetId.isBlank()) ? safeActiveDatasheetId() : datasheetId.trim();
        return DatasheetContext.withDatasheetId(dsScope, () -> {
            PolicySnapshot snap = currentSnapshot();
            long now = System.currentTimeMillis();

            boolean canReadAnyDatasheet = hasAnyDatasheetReadAccess(principal, dsScope);
            boolean canReadAnyData = false;
            boolean canInsertAnyData = false;
            boolean canUpdateAnyData = false;
            boolean canDeleteAnyData = false;
            boolean canAlterAnySchema = false;
            boolean canDeleteAnyDatasource = false;
            boolean canReadAnyView = false;
            boolean canWriteAnyView = false;
            boolean canAlterAnyView = false;
            boolean canReadAnyUpdate = false;
            boolean canExecuteAnyUpdate = false;
            boolean canAlterAnyUpdate = false;
            boolean canReadAnyForm = false;
            boolean canWriteAnyForm = false;
            boolean canAlterAnyForm = false;
            boolean canReadAnyReport = false;
            boolean canAlterAnyReport = false;
            boolean canReadAnyApp = false;
            boolean canAlterAnyApp = false;
            boolean canInvokeAnyEndpoint = false;
            boolean canReadAnyGit = false;

            Set<String> deniedTargets = new LinkedHashSet<>();
            List<IamPermission> allowRules = new ArrayList<>();
            for (IamPermission perm : snap.permissions()) {
                if (perm.isExpired(now)) {
                    continue;
                }
                if (!"*".equals(perm.datasheetId()) && !perm.datasheetId().equalsIgnoreCase(dsScope)) {
                    continue;
                }
                if (!matchesPrincipal(principal, perm, snap)) {
                    continue;
                }
                if (perm.effect() == IamPermission.Effect.DENY) {
                    if (perm.resourceType() == IamResourceType.ALL && "*".equals(perm.resourceId())) {
                        for (String act : perm.actions()) {
                            deniedTargets.add("*:*:" + act.toLowerCase(Locale.ROOT));
                        }
                    } else {
                        for (String act : perm.actions()) {
                            deniedTargets.add(perm.resourceType().name() + ":" + perm.resourceId().toLowerCase(Locale.ROOT)
                                    + ":" + act.toLowerCase(Locale.ROOT));
                        }
                    }
                } else {
                    allowRules.add(perm);
                }
            }

            boolean globalDenyRead = isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "read")
                    || deniedTargets.contains("*:*:read") || deniedTargets.contains("*:*:*");

            for (IamPermission perm : allowRules) {
                IamResourceType rt = perm.resourceType();
                String rid = perm.resourceId() == null ? "*" : perm.resourceId().trim();
                String ridLower = rid.toLowerCase(Locale.ROOT);
                Set<String> acts = perm.actions();

                boolean allowRead = matchesAction(acts, "read", false);
                boolean allowInsert = matchesAction(acts, "insert", false);
                boolean allowUpdate = matchesAction(acts, "update", false);
                boolean allowDeleteTable = matchesAction(acts, "delete", true);
                boolean allowDeleteResource = matchesAction(acts, "delete", false);
                boolean allowWrite = matchesAction(acts, "write", false);
                boolean allowAlter = matchesAction(acts, "alter", false);
                boolean allowInvoke = matchesAction(acts, "invoke", false);

                if (rt == IamResourceType.ALL || rt == IamResourceType.DATASOURCE) {
                    if (allowRead && !isExplicitlyDenied(deniedTargets, rt, rid, "read")
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, rid, "read")
                            && !globalDenyRead) {
                        canReadAnyData = true;
                        canReadAnyDatasheet = true;
                        if (ridLower.startsWith("git:") || "*".equals(ridLower)) {
                            canReadAnyGit = true;
                        }
                    }
                    if (!isSystemControlPlaneDatasource(rid)) {
                        String tableGlobForDs = "*".equals(rid) ? "*" : (rid + ":*");
                        if ((allowInsert || allowWrite) && !isExplicitlyDenied(deniedTargets, rt, rid, "insert")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, rid, "write")) {
                            canInsertAnyData = true;
                        }
                        if ((allowUpdate || allowWrite) && !isExplicitlyDenied(deniedTargets, rt, rid, "update")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, rid, "write")) {
                            canUpdateAnyData = true;
                        }
                        if (rt == IamResourceType.DATASOURCE) {
                            if (allowWrite && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, rid, "write")
                                    && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, tableGlobForDs, "delete")) {
                                canDeleteAnyData = true;
                            }
                        } else {
                            if ((allowDeleteTable || allowWrite)
                                    && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, "*", "delete")
                                    && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, rid, "write")) {
                                canDeleteAnyData = true;
                            }
                        }
                        if (allowAlter && !isExplicitlyDenied(deniedTargets, rt, rid, "alter")) {
                            canAlterAnySchema = true;
                        }
                        if (allowDeleteResource && !isExplicitlyDenied(deniedTargets, rt, rid, "delete")) {
                            canDeleteAnyDatasource = true;
                        }
                    }
                }
                if (rt == IamResourceType.ALL || rt == IamResourceType.TABLE) {
                    int dsColon = ridLower.lastIndexOf(':');
                    String dsPart = dsColon >= 0 ? ridLower.substring(0, dsColon) : "*";
                    if (allowRead && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, rid, "read")
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "read")
                            && !globalDenyRead) {
                        canReadAnyData = true;
                        canReadAnyDatasheet = true;
                        if (dsPart.startsWith("git:") || "*".equals(dsPart)) {
                            canReadAnyGit = true;
                        }
                    }
                    if (!isSystemControlPlaneDatasource(dsPart)) {
                        if (allowInsert && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, rid, "insert")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "write")) {
                            canInsertAnyData = true;
                        }
                        if (allowUpdate && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, rid, "update")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "write")) {
                            canUpdateAnyData = true;
                        }
                        if (allowDeleteTable && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, rid, "delete")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "write")) {
                            canDeleteAnyData = true;
                        }
                        if (allowAlter && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, rid, "alter")) {
                            canAlterAnySchema = true;
                        }
                    }
                    if ("views".equals(dsPart) || "*".equals(dsPart)) {
                        if (allowRead && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, rid, "read")) {
                            canReadAnyView = true;
                        }
                        if (allowWrite && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, rid, "write")) {
                            canWriteAnyView = true;
                        }
                    }
                }
                if (rt == IamResourceType.ALL || rt == IamResourceType.VIEW) {
                    if (allowRead && !isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, rid, "read")) {
                        canReadAnyView = true;
                        canReadAnyDatasheet = true;
                    }
                    if (allowWrite && !isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, rid, "write")) {
                        canWriteAnyView = true;
                    }
                    if ((allowAlter || allowDeleteResource) && !isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, rid, "alter")) {
                        canAlterAnyView = true;
                    }
                }
                if (rt == IamResourceType.ALL || rt == IamResourceType.UPDATE) {
                    if (allowRead && !isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, rid, "read")) {
                        canReadAnyUpdate = true;
                        canReadAnyDatasheet = true;
                    }
                    if (allowWrite && !isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, rid, "write")) {
                        canExecuteAnyUpdate = true;
                    }
                    if ((allowAlter || allowDeleteResource) && !isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, rid, "alter")) {
                        canAlterAnyUpdate = true;
                    }
                }
                if (rt == IamResourceType.ALL || rt == IamResourceType.FORM) {
                    if (allowRead && !isExplicitlyDenied(deniedTargets, IamResourceType.FORM, rid, "read")) {
                        canReadAnyForm = true;
                        canReadAnyDatasheet = true;
                    }
                    if (allowWrite && !isExplicitlyDenied(deniedTargets, IamResourceType.FORM, rid, "write")) {
                        canWriteAnyForm = true;
                    }
                    if ((allowAlter || allowDeleteResource) && !isExplicitlyDenied(deniedTargets, IamResourceType.FORM, rid, "alter")) {
                        canAlterAnyForm = true;
                    }
                }
                if (rt == IamResourceType.ALL || rt == IamResourceType.REPORT) {
                    if (allowRead && !isExplicitlyDenied(deniedTargets, IamResourceType.REPORT, rid, "read")) {
                        canReadAnyReport = true;
                        canReadAnyDatasheet = true;
                    }
                    if ((allowAlter || allowDeleteResource) && !isExplicitlyDenied(deniedTargets, IamResourceType.REPORT, rid, "alter")) {
                        canAlterAnyReport = true;
                    }
                }
                if (rt == IamResourceType.ALL || rt == IamResourceType.APPLICATION) {
                    if (allowRead && !isExplicitlyDenied(deniedTargets, IamResourceType.APPLICATION, rid, "read")) {
                        canReadAnyApp = true;
                        canReadAnyDatasheet = true;
                    }
                    if ((allowAlter || allowDeleteResource) && !isExplicitlyDenied(deniedTargets, IamResourceType.APPLICATION, rid, "alter")) {
                        canAlterAnyApp = true;
                    }
                }
                if (rt == IamResourceType.ALL || rt == IamResourceType.ENDPOINT) {
                    if (allowInvoke && !isExplicitlyDenied(deniedTargets, IamResourceType.ENDPOINT, rid, "invoke")) {
                        canInvokeAnyEndpoint = true;
                        canReadAnyDatasheet = true;
                    }
                }
            }

            // Include legacy JWT claim permissions/scopes
            boolean jwtGrantedDataRead = false;
            List<String> claims = new ArrayList<>();
            claims.addAll(principal.permissions());
            claims.addAll(principal.scopes());
            for (String perm : claims) {
                if ("*".equals(perm)) {
                    if (deniedTargets.isEmpty()) {
                        return PrincipalAccessSummary.FULL_ADMIN;
                    }
                    if (!globalDenyRead) {
                        canReadAnyData = true;
                        canReadAnyDatasheet = true;
                        jwtGrantedDataRead = true;
                        if (!isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "git:*", "read")) {
                            canReadAnyGit = true;
                        }
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, "*", "insert")
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "write")) {
                        canInsertAnyData = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, "*", "update")
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "write")) {
                        canUpdateAnyData = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, "*", "delete")
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "write")) {
                        canDeleteAnyData = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "alter")) {
                        canAlterAnySchema = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "delete")) {
                        canDeleteAnyDatasource = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, "*", "read")) {
                        canReadAnyView = true;
                        canReadAnyDatasheet = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, "*", "write")) {
                        canWriteAnyView = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, "*", "alter")) {
                        canAlterAnyView = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, "*", "read")) {
                        canReadAnyUpdate = true;
                        canReadAnyDatasheet = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, "*", "write")) {
                        canExecuteAnyUpdate = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, "*", "alter")) {
                        canAlterAnyUpdate = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.FORM, "*", "read")) {
                        canReadAnyForm = true;
                        canReadAnyDatasheet = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.FORM, "*", "write")) {
                        canWriteAnyForm = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.FORM, "*", "alter")) {
                        canAlterAnyForm = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.REPORT, "*", "read")) {
                        canReadAnyReport = true;
                        canReadAnyDatasheet = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.REPORT, "*", "alter")) {
                        canAlterAnyReport = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.APPLICATION, "*", "read")) {
                        canReadAnyApp = true;
                        canReadAnyDatasheet = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.APPLICATION, "*", "alter")) {
                        canAlterAnyApp = true;
                    }
                    if (!isExplicitlyDenied(deniedTargets, IamResourceType.ENDPOINT, "*", "invoke")) {
                        canInvokeAnyEndpoint = true;
                        canReadAnyDatasheet = true;
                    }
                    continue;
                }
                String lower = perm.toLowerCase(Locale.ROOT);
                if (lower.startsWith("table:")) {
                    String rest = lower.substring("table:".length());
                    int lc = rest.lastIndexOf(':');
                    String target = lc >= 0 ? rest.substring(0, lc) : rest;
                    String act = lc >= 0 ? rest.substring(lc + 1) : "read";
                    int dsColon = target.lastIndexOf(':');
                    String dsPart = dsColon >= 0 ? target.substring(0, dsColon) : "*";
                    if (actionMatches(act, "read", false)
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, target, "read")
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "read")
                            && !globalDenyRead) {
                        canReadAnyData = true;
                        canReadAnyDatasheet = true;
                        jwtGrantedDataRead = true;
                        if (dsPart.startsWith("git:") || "*".equals(dsPart)) canReadAnyGit = true;
                    }
                    if (!isSystemControlPlaneDatasource(dsPart)) {
                        if (actionMatches(act, "insert", false)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, target, "insert")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "write")) {
                            canInsertAnyData = true;
                        }
                        if (actionMatches(act, "update", false)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, target, "update")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "write")) {
                            canUpdateAnyData = true;
                        }
                        if (actionMatches(act, "delete", true)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, target, "delete")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "write")) {
                            canDeleteAnyData = true;
                        }
                        if (actionMatches(act, "alter", false)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, target, "alter")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "alter")) {
                            canAlterAnySchema = true;
                        }
                    }
                    if ("views".equals(dsPart) || "*".equals(dsPart)) {
                        if (actionMatches(act, "read", false)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, target, "read")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "read")
                                && !globalDenyRead) {
                            canReadAnyView = true;
                        }
                        if (actionMatches(act, "write", false)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, target, "write")
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, dsPart, "write")) {
                            canWriteAnyView = true;
                        }
                    }
                } else if (lower.startsWith("datasource:")) {
                    String rest = lower.substring("datasource:".length());
                    int lc = rest.lastIndexOf(':');
                    String target = lc >= 0 ? rest.substring(0, lc) : rest;
                    String act = lc >= 0 ? rest.substring(lc + 1) : "read";
                    String tableGlobForDs = "*".equals(target) ? "*" : (target + ":*");
                    if (actionMatches(act, "read", false)
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, target, "read")
                            && !globalDenyRead) {
                        canReadAnyData = true;
                        canReadAnyDatasheet = true;
                        jwtGrantedDataRead = true;
                        if (target.startsWith("git:") || "*".equals(target)) canReadAnyGit = true;
                    }
                    if (!isSystemControlPlaneDatasource(target)) {
                        if (actionMatches(act, "write", false)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, target, "write")) {
                            if (!isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, tableGlobForDs, "insert")) {
                                canInsertAnyData = true;
                            }
                            if (!isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, tableGlobForDs, "update")) {
                                canUpdateAnyData = true;
                            }
                            if (!isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, tableGlobForDs, "delete")) {
                                canDeleteAnyData = true;
                            }
                        }
                        if (actionMatches(act, "alter", false)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, target, "alter")) {
                            canAlterAnySchema = true;
                        }
                        if (actionMatches(act, "delete", false)
                                && !isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, target, "delete")) {
                            canDeleteAnyDatasource = true;
                        }
                    }
                } else if (lower.startsWith("view:")) {
                    String rest = lower.substring("view:".length());
                    int lc = rest.lastIndexOf(':');
                    String target = lc >= 0 ? rest.substring(0, lc) : rest;
                    String act = lc >= 0 ? rest.substring(lc + 1) : "*";
                    if (actionMatches(act, "read", false) && !isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, target, "read")) {
                        canReadAnyView = true;
                        canReadAnyDatasheet = true;
                    }
                    if (actionMatches(act, "write", false) && !isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, target, "write")) {
                        canWriteAnyView = true;
                    }
                    if ((actionMatches(act, "alter", false) || actionMatches(act, "delete", false))
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, target, "alter")) {
                        canAlterAnyView = true;
                    }
                } else if (lower.startsWith("update:")) {
                    String rest = lower.substring("update:".length());
                    int lc = rest.lastIndexOf(':');
                    String target = lc >= 0 ? rest.substring(0, lc) : rest;
                    String act = lc >= 0 ? rest.substring(lc + 1) : "*";
                    if (actionMatches(act, "read", false) && !isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, target, "read")) {
                        canReadAnyUpdate = true;
                        canReadAnyDatasheet = true;
                    }
                    if (actionMatches(act, "write", false) && !isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, target, "write")) {
                        canExecuteAnyUpdate = true;
                    }
                    if ((actionMatches(act, "alter", false) || actionMatches(act, "delete", false))
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, target, "alter")) {
                        canAlterAnyUpdate = true;
                    }
                } else if (lower.startsWith("form:")) {
                    String rest = lower.substring("form:".length());
                    int lc = rest.lastIndexOf(':');
                    String target = lc >= 0 ? rest.substring(0, lc) : rest;
                    String act = lc >= 0 ? rest.substring(lc + 1) : "*";
                    if (actionMatches(act, "read", false) && !isExplicitlyDenied(deniedTargets, IamResourceType.FORM, target, "read")) {
                        canReadAnyForm = true;
                        canReadAnyDatasheet = true;
                    }
                    if (actionMatches(act, "write", false) && !isExplicitlyDenied(deniedTargets, IamResourceType.FORM, target, "write")) {
                        canWriteAnyForm = true;
                    }
                    if ((actionMatches(act, "alter", false) || actionMatches(act, "delete", false))
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.FORM, target, "alter")) {
                        canAlterAnyForm = true;
                    }
                } else if (lower.startsWith("report:")) {
                    String rest = lower.substring("report:".length());
                    int lc = rest.lastIndexOf(':');
                    String target = lc >= 0 ? rest.substring(0, lc) : rest;
                    String act = lc >= 0 ? rest.substring(lc + 1) : "*";
                    if (actionMatches(act, "read", false) && !isExplicitlyDenied(deniedTargets, IamResourceType.REPORT, target, "read")) {
                        canReadAnyReport = true;
                        canReadAnyDatasheet = true;
                    }
                    if ((actionMatches(act, "alter", false) || actionMatches(act, "delete", false))
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.REPORT, target, "alter")) {
                        canAlterAnyReport = true;
                    }
                } else if (lower.startsWith("application:")) {
                    String rest = lower.substring("application:".length());
                    int lc = rest.lastIndexOf(':');
                    String target = lc >= 0 ? rest.substring(0, lc) : rest;
                    String act = lc >= 0 ? rest.substring(lc + 1) : "*";
                    if (actionMatches(act, "read", false) && !isExplicitlyDenied(deniedTargets, IamResourceType.APPLICATION, target, "read")) {
                        canReadAnyApp = true;
                        canReadAnyDatasheet = true;
                    }
                    if ((actionMatches(act, "alter", false) || actionMatches(act, "delete", false))
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.APPLICATION, target, "alter")) {
                        canAlterAnyApp = true;
                    }
                } else if (lower.startsWith("endpoint:")) {
                    String rest = lower.substring("endpoint:".length());
                    String target = rest;
                    String act = "invoke";
                    if (rest.endsWith(":invoke")) {
                        target = rest.substring(0, rest.length() - ":invoke".length());
                        act = "invoke";
                    } else if (rest.endsWith(":*")) {
                        target = rest.substring(0, rest.length() - ":*".length());
                        act = "*";
                    }
                    if (actionMatches(act, "invoke", false)
                            && !isExplicitlyDenied(deniedTargets, IamResourceType.ENDPOINT, target, "invoke")) {
                        canInvokeAnyEndpoint = true;
                        canReadAnyDatasheet = true;
                    }
                }
            }

            // Apply explicit wildcard DENY overrides
            if (isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, "*", "read")) {
                canReadAnyUpdate = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, "*", "write")) {
                canExecuteAnyUpdate = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.UPDATE, "*", "alter")) {
                canAlterAnyUpdate = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, "*", "read")) {
                canReadAnyView = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, "*", "write")) {
                canWriteAnyView = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.VIEW, "*", "alter")) {
                canAlterAnyView = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.REPORT, "*", "read")) {
                canReadAnyReport = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.REPORT, "*", "alter")) {
                canAlterAnyReport = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.FORM, "*", "read")) {
                canReadAnyForm = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.FORM, "*", "write")) {
                canWriteAnyForm = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.FORM, "*", "alter")) {
                canAlterAnyForm = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.APPLICATION, "*", "read")) {
                canReadAnyApp = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.APPLICATION, "*", "alter")) {
                canAlterAnyApp = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.ENDPOINT, "*", "invoke")) {
                canInvokeAnyEndpoint = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "read") || deniedTargets.contains("*:*:read")) {
                canReadAnyData = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "write")) {
                canInsertAnyData = false;
                canUpdateAnyData = false;
                canDeleteAnyData = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, "*", "insert")) {
                canInsertAnyData = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, "*", "update")) {
                canUpdateAnyData = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.TABLE, "*", "delete")) {
                canDeleteAnyData = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "alter")) {
                canAlterAnySchema = false;
            }
            if (isExplicitlyDenied(deniedTargets, IamResourceType.DATASOURCE, "*", "delete")) {
                canDeleteAnyDatasource = false;
            }

            // An explicit DENY on a table/datasource matching an ALLOW should not leave canReadAnyData true if no other table is allowed
            if (canReadAnyData && !jwtGrantedDataRead && !allowRules.isEmpty() && !deniedTargets.isEmpty()) {
                boolean anyRemainingDataRead = false;
                for (IamPermission perm : allowRules) {
                    if ((perm.resourceType() == IamResourceType.DATASOURCE || perm.resourceType() == IamResourceType.TABLE
                            || perm.resourceType() == IamResourceType.ALL)
                            && matchesAction(perm.actions(), "read", false)) {
                        String rid = perm.resourceId() == null ? "*" : perm.resourceId().trim();
                        if (!isExplicitlyDenied(deniedTargets, perm.resourceType(), rid, "read")) {
                            anyRemainingDataRead = true;
                            break;
                        }
                    }
                }
                if (!anyRemainingDataRead) {
                    canReadAnyData = false;
                }
            }

            return new PrincipalAccessSummary(
                    true, false, canReadAnyDatasheet, canReadAnyData, canInsertAnyData, canUpdateAnyData,
                    canDeleteAnyData, canAlterAnySchema, canDeleteAnyDatasource, canReadAnyView, canWriteAnyView,
                    canAlterAnyView, canReadAnyUpdate, canExecuteAnyUpdate, canAlterAnyUpdate,
                    canReadAnyForm, canWriteAnyForm, canAlterAnyForm, canReadAnyReport, canAlterAnyReport,
                    canReadAnyApp, canAlterAnyApp, canInvokeAnyEndpoint, canReadAnyGit);
        });
    }

    private static boolean isExplicitlyDenied(
            Set<String> deniedTargets, IamResourceType type, String resourceId, String action) {
        String rid = (resourceId == null ? "*" : resourceId.trim()).toLowerCase(Locale.ROOT);
        String act = action == null ? "read" : action.toLowerCase(Locale.ROOT);
        if (deniedTargets.contains("*:*:*") || deniedTargets.contains("*:*:" + act)) {
            return true;
        }
        String typeKey = type.name();
        for (String entry : deniedTargets) {
            int firstColon = entry.indexOf(':');
            int lastColon = entry.lastIndexOf(':');
            if (firstColon < 0 || lastColon <= firstColon) {
                continue;
            }
            String dType = entry.substring(0, firstColon);
            String dRid = entry.substring(firstColon + 1, lastColon);
            String dAct = entry.substring(lastColon + 1);
            if (!"*".equals(dType) && !dType.equalsIgnoreCase(typeKey)) {
                continue;
            }
            if (!actionMatches(dAct, act, type == IamResourceType.TABLE)) {
                continue;
            }
            if (matchesGlob(dRid, rid)) {
                return true;
            }
        }
        return false;
    }

    public Map<String, Object> computeCapabilities(
            IamPrincipal principal,
            List<String> datasourceIds,
            List<String> formIds,
            List<String> reportIds,
            List<String> appIds) {
        boolean admin = !authEnabled || isAdmin(principal);
        Map<String, Object> caps = new LinkedHashMap<>();
        caps.put("admin", admin);
        caps.put("canCreateDatasource", admin || hasResourcePermission(principal, IamResourceType.DATASOURCE, "*", IamAction.ALTER));
        caps.put("canCreateForm", admin || hasResourcePermission(principal, IamResourceType.FORM, "*", IamAction.ALTER));
        caps.put("canCreateReport", admin || hasResourcePermission(principal, IamResourceType.REPORT, "*", IamAction.ALTER));
        caps.put("canCreateApplication", admin || hasResourcePermission(principal, IamResourceType.APPLICATION, "*", IamAction.ALTER));

        Map<String, List<String>> dsCaps = new LinkedHashMap<>();
        if (datasourceIds != null) {
            for (String id : datasourceIds) {
                dsCaps.put(id, effectiveActions(principal, IamResourceType.DATASOURCE, id, admin));
            }
        }
        Map<String, List<String>> formCaps = new LinkedHashMap<>();
        if (formIds != null) {
            for (String id : formIds) {
                formCaps.put(id, effectiveActions(principal, IamResourceType.FORM, id, admin));
            }
        }
        Map<String, List<String>> reportCaps = new LinkedHashMap<>();
        if (reportIds != null) {
            for (String id : reportIds) {
                reportCaps.put(id, effectiveActions(principal, IamResourceType.REPORT, id, admin));
            }
        }
        Map<String, List<String>> appCaps = new LinkedHashMap<>();
        if (appIds != null) {
            for (String id : appIds) {
                appCaps.put(id, effectiveActions(principal, IamResourceType.APPLICATION, id, admin));
            }
        }
        caps.put("datasources", dsCaps);
        caps.put("forms", formCaps);
        caps.put("reports", reportCaps);
        caps.put("applications", appCaps);
        return caps;
    }

    private List<String> effectiveActions(IamPrincipal p, IamResourceType type, String id, boolean admin) {
        if (admin) {
            return List.of("read", "write", "alter", "delete");
        }
        List<String> out = new ArrayList<>(4);
        for (IamAction act : List.of(IamAction.READ, IamAction.WRITE, IamAction.ALTER, IamAction.DELETE)) {
            boolean allowed = type == IamResourceType.DATASOURCE
                    ? hasDatasourcePermission(p, id, act)
                    : hasResourcePermission(p, type, id, act);
            if (allowed) {
                out.add(act.wireName());
            }
        }
        return out;
    }

    // ==================== Rename & Delete Lifecycle Hooks ====================

    public void renameResourcePermissions(String datasheetId, IamResourceType type, String oldId, String newId) {
        try {
            int updated = repository.renameResourcePermissions(datasheetId, type, oldId, newId);
            if (updated > 0) {
                reloadSnapshot();
            }
        } catch (Exception e) {
            log.warn("Failed updating IAM permissions on rename {} {} -> {}: {}", type, oldId, newId, e.getMessage());
        }
    }

    public void cleanupDeletedResourcePermissions(String datasheetId, IamResourceType type, String deletedId) {
        try {
            int removed = repository.deleteResourcePermissions(datasheetId, type, deletedId);
            if (removed > 0) {
                reloadSnapshot();
            }
        } catch (Exception e) {
            log.warn("Failed cleaning IAM permissions on delete {} {}: {}", type, deletedId, e.getMessage());
        }
    }

    // ==================== Policy / Permission / Admin Facade ====================

    public IamPolicyRule addPolicy(IamPolicyRule rule) {
        IamPermission perm = IamRepository.fromLegacyRule(rule, System.currentTimeMillis());
        IamPermission saved = repository.upsertPermission(perm);
        reloadSnapshot();
        return saved.toLegacyPolicyRule();
    }

    public boolean removePolicy(String id) {
        boolean removed = repository.deletePermission(id);
        if (removed) {
            reloadSnapshot();
        }
        return removed;
    }

    public List<IamPolicyRule> listPolicies() {
        return repository.listPermissions().stream()
                .map(IamPermission::toLegacyPolicyRule)
                .toList();
    }

    public IamPermission grantOrDenyPermission(IamPermission incoming, String actor) {
        IamPermission withActor = new IamPermission(
                incoming.id(), incoming.principalType(), incoming.principalId(), incoming.datasheetId(),
                incoming.resourceType(), incoming.resourceId(), incoming.actions(), incoming.effect(),
                incoming.description(), actor, System.currentTimeMillis(), incoming.expiresAt());
        IamPermission saved = repository.upsertPermission(withActor);
        reloadSnapshot();
        repository.recordAuditSync(new IamAuditEvent(
                null, System.currentTimeMillis(), null, actor,
                saved.effect() == IamPermission.Effect.DENY ? "PERMISSION_DENIED_RULE" : "PERMISSION_GRANTED",
                saved.resourceType().name(), saved.resourceId(), String.join(",", saved.actions()),
                "OK", Map.of("principal", saved.principalType() + ":" + saved.principalId()), null));
        return saved;
    }

    public boolean revokePermission(String id, String actor) {
        boolean removed = repository.deletePermission(id);
        if (removed) {
            reloadSnapshot();
            repository.recordAuditSync(new IamAuditEvent(
                    null, System.currentTimeMillis(), null, actor,
                    "PERMISSION_REVOKED", "PERMISSION", id, "revoke", "OK", Map.of(), null));
        }
        return removed;
    }

    public Map<String, Object> createApiToken(String userId, String name, List<String> scopedRoles, Long expiresInSeconds) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId is required to mint an API token");
        }
        long now = System.currentTimeMillis();
        byte[] rand = new byte[24];
        secureRandom.nextBytes(rand);
        String rawSecret = API_TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(rand);
        String prefix = rawSecret.substring(0, Math.min(12, rawSecret.length()));
        String hash = OAuthFlowService.sha256Hex(rawSecret);
        String id = "tok-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Long exp = (expiresInSeconds != null && expiresInSeconds > 0) ? now + (expiresInSeconds * 1000L) : null;
        IamApiToken created = repository.createApiToken(new IamApiToken(
                id, userId, name == null || name.isBlank() ? "API Token" : name.trim(),
                prefix, hash, scopedRoles == null ? List.of() : scopedRoles, now, null, exp, null));
        repository.recordAuditSync(new IamAuditEvent(
                null, now, userId, userId, "API_TOKEN_CREATED", "TOKEN", id, "create", "OK",
                Map.of("name", created.name()), null));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", rawSecret);
        out.put("metadata", created.redactedCopy());
        return out;
    }

    public Map<String, Object> statusSummary(IamPrincipal principal) {
        PolicySnapshot snap = currentSnapshot();
        long enabledProviders = snap.providers().stream().filter(IdentityProviderConfig::enabled).count();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("authEnabled", authEnabled);
        out.put("verifierConfigured", legacyVerifier.isConfigured() || enabledProviders > 0);
        out.put("algorithms", legacyVerifier.supportedAlgorithms());
        out.put("issuer", config.jwtIssuer());
        out.put("audience", config.jwtAudience());
        out.put("policyCount", snap.permissions().size());
        out.put("providersCount", enabledProviders);
        out.put("storageDialect", repository.getDialect().name());
        if (principal != null) {
            out.put("authenticated", principal.authenticated());
            out.put("subject", principal.subject());
            out.put("roles", principal.roles());
            out.put("admin", isAdmin(principal));
            if (principal.userId() != null) out.put("userId", principal.userId());
            if (principal.providerId() != null) out.put("providerId", principal.providerId());
            if (principal.email() != null) out.put("email", principal.email());
            if (principal.displayName() != null) out.put("displayName", principal.displayName());
            if (principal.authMethod() != null) out.put("authMethod", principal.authMethod());
        }
        return out;
    }

    public String mintLocalToken(String subject, List<String> roles, List<String> permissions, long ttlSeconds) {
        if (config.jwtSecret() == null || config.jwtSecret().isBlank()) {
            throw new IllegalStateException("Local HS256 token minting requires DATASHEET_JWT_SECRET");
        }
        long now = System.currentTimeMillis() / 1000L;
        long exp = now + Math.max(60L, ttlSeconds);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", (subject == null || subject.isBlank()) ? "local-user" : subject.trim());
        claims.put("iat", now);
        claims.put("exp", exp);
        if (config.jwtIssuer() != null) {
            claims.put("iss", config.jwtIssuer());
        }
        if (config.jwtAudience() != null) {
            claims.put("aud", config.jwtAudience());
        }
        if (roles != null && !roles.isEmpty()) {
            claims.put("roles", roles);
        }
        if (permissions != null && !permissions.isEmpty()) {
            claims.put("permissions", permissions);
        }
        return JwtVerifier.signHs256(config.jwtSecret(), claims);
    }

    // ==================== Internal Evaluation ====================

    private enum Decision {
        ALLOW,
        DENY,
        ABSTAIN
    }

    private boolean isUserInactiveIfTracked(IamPrincipal principal) {
        if (principal.userId() == null) {
            return false;
        }
        IamUser u = currentSnapshot().usersById().get(principal.userId());
        return u != null && u.status() != IamUser.Status.ACTIVE;
    }

    private Decision evaluatePermissions(
            IamPrincipal principal,
            IamResourceType targetType,
            String targetValue,
            String action) {
        PolicySnapshot snap = currentSnapshot();
        long now = System.currentTimeMillis();
        String activeDs = safeActiveDatasheetId();
        boolean allowed = false;
        for (IamPermission perm : snap.permissions()) {
            if (perm.isExpired(now)) {
                continue;
            }
            if (!"*".equals(perm.datasheetId()) && !perm.datasheetId().equalsIgnoreCase(activeDs)) {
                continue;
            }
            if (perm.resourceType() != IamResourceType.ALL && perm.resourceType() != targetType) {
                continue;
            }
            if (!matchesPrincipal(principal, perm, snap)) {
                continue;
            }
            if (!matchesGlob(perm.resourceId(), targetValue)) {
                continue;
            }
            if (!matchesAction(perm.actions(), action, targetType == IamResourceType.TABLE)) {
                continue;
            }
            if (perm.effect() == IamPermission.Effect.DENY) {
                return Decision.DENY;
            }
            allowed = true;
        }
        return allowed ? Decision.ALLOW : Decision.ABSTAIN;
    }

    private static boolean matchesPrincipal(IamPrincipal principal, IamPermission perm, PolicySnapshot snap) {
        String pId = perm.principalId();
        if (pId == null || "*".equals(pId)) {
            return true;
        }
        return switch (perm.principalType()) {
            case ROLE -> {
                String clean = pId.startsWith("role:") ? pId.substring("role:".length()) : pId;
                if (principal.hasRole(clean)) {
                    yield true;
                }
                String resolvedName = snap.roleNameById().get(clean);
                yield principal.hasRole(resolvedName);
            }
            case USER -> {
                String clean = (pId.startsWith("user:") || pId.startsWith("sub:"))
                        ? pId.substring(pId.indexOf(':') + 1)
                        : pId;
                yield (principal.userId() != null && clean.equalsIgnoreCase(principal.userId()))
                        || clean.equalsIgnoreCase(principal.subject())
                        || (principal.email() != null && clean.equalsIgnoreCase(principal.email()));
            }
            case LEGACY_PATTERN -> pId.equalsIgnoreCase(principal.subject())
                    || (principal.userId() != null && pId.equalsIgnoreCase(principal.userId()))
                    || principal.hasRole(pId);
        };
    }

    private boolean hasAnyWildcardTableReadClaim(IamPrincipal principal, String dsId) {
        String dsPrefix = "table:" + dsId.toLowerCase(Locale.ROOT) + ":";
        for (String perm : principal.permissions()) {
            if ("*".equals(perm)) return true;
            String lower = perm.toLowerCase(Locale.ROOT);
            if (lower.startsWith(dsPrefix) && (lower.endsWith(":read") || lower.endsWith(":*"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesClaimPermission(
            IamPrincipal principal,
            String kind,
            String target,
            String action) {
        List<String> candidates = new ArrayList<>();
        candidates.addAll(principal.permissions());
        candidates.addAll(principal.scopes());
        for (String perm : candidates) {
            if ("*".equals(perm)) {
                return true;
            }
            String prefix = kind + ":";
            if (!perm.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                continue;
            }
            String rest = perm.substring(prefix.length());
            int lastColon = rest.lastIndexOf(':');
            if (lastColon < 0) {
                if (matchesGlob(rest, target)) {
                    return true;
                }
                continue;
            }
            String permTarget = rest.substring(0, lastColon);
            String permAction = rest.substring(lastColon + 1).toLowerCase(Locale.ROOT);
            if (matchesGlob(permTarget, target) && actionMatches(permAction, action, "table".equalsIgnoreCase(kind))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAction(Set<String> allowedActions, String requested, boolean allowWriteToImplyDelete) {
        for (String candidate : allowedActions) {
            if (actionMatches(candidate.toLowerCase(Locale.ROOT), requested, allowWriteToImplyDelete)) {
                return true;
            }
        }
        return false;
    }

    private static boolean actionMatches(String ruleAction, String requestedAction, boolean allowWriteToImplyDelete) {
        if ("*".equals(ruleAction) || ruleAction.equalsIgnoreCase(requestedAction)) {
            return true;
        }
        if ("write".equals(ruleAction)) {
            return "insert".equals(requestedAction)
                    || "update".equals(requestedAction)
                    || (allowWriteToImplyDelete && "delete".equals(requestedAction))
                    || "write".equals(requestedAction);
        }
        if ("alter".equals(ruleAction)) {
            return "ddl".equals(requestedAction) || "manage".equals(requestedAction) || "alter".equals(requestedAction);
        }
        return false;
    }

    static boolean matchesGlob(String pattern, String value) {
        if (pattern == null || "*".equals(pattern)) {
            return true;
        }
        if (value == null) {
            return false;
        }
        Pattern compiled = GLOB_CACHE.get(pattern);
        if (compiled == null) {
            StringBuilder regex = new StringBuilder("^");
            for (int i = 0; i < pattern.length(); i++) {
                char c = pattern.charAt(i);
                if (c == '*') {
                    regex.append(".*");
                } else if (c == '?') {
                    regex.append('.');
                } else {
                    regex.append(Pattern.quote(String.valueOf(c)));
                }
            }
            regex.append("$");
            compiled = Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
            if (GLOB_CACHE.size() >= MAX_GLOB_CACHE_SIZE) {
                GLOB_CACHE.clear();
            }
            GLOB_CACHE.put(pattern, compiled);
        }
        return compiled.matcher(value).matches();
    }

    private static boolean isAdminRoleSet(Set<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return false;
        }
        return roles.stream().anyMatch(r ->
                IamRepository.SITE_ADMIN_ROLE_NAME.equalsIgnoreCase(r)
                        || IamRepository.LEGACY_ADMIN_ROLE_NAME.equalsIgnoreCase(r)
                        || "admin".equalsIgnoreCase(r));
    }

    private String safeActiveDatasheetId() {
        String scoped = DatasheetContext.currentId();
        if (scoped != null && !scoped.isBlank()) {
            return scoped;
        }
        Supplier<String> sup = activeDatasheetIdSupplier;
        if (sup == null) {
            return "default";
        }
        String id = sup.get();
        return (id == null || id.isBlank()) ? "default" : id;
    }

    private static String stringClaim(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    @Override
    public void close() {
        try {
            oauthFlowService.close();
        } catch (Throwable ignored) {
        }
        try {
            discoveryCache.close();
        } catch (Throwable ignored) {
        }
        repository.close();
    }
}
