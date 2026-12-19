package org.reldb.datasheet.cell.engine.iam;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Offline-capable Identity & Access Management (IAM) service enforcing identical
 * per-table, per-endpoint, and per-plugin permissions on local and shared Cells.
 */
@Slf4j
public class IamService {

    @Getter
    private final boolean authEnabled;
    private final CellConfig config;
    private final JwtVerifier verifier;
    private final Map<String, IamPolicyRule> policies = new ConcurrentHashMap<>();
    private final Path policyFile;

    public IamService(CellConfig config) {
        this.config = config;
        this.authEnabled = config.authEnabled();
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
        this.verifier = new JwtVerifier(
                config.jwtSecret(),
                config.jwtPublicKeyPem(),
                jwks,
                config.jwtIssuer(),
                config.jwtAudience());
        this.policyFile = config.dataDir().toAbsolutePath().normalize().resolve("iam-policies.json");
        loadPoliciesFromDisk();
    }

    public IamPrincipal authenticate(String rawBearerToken) {
        if (!authEnabled) {
            if (rawBearerToken != null && !rawBearerToken.isBlank() && verifier.isConfigured()) {
                try {
                    return verifier.verify(rawBearerToken);
                } catch (Exception ignored) {
                    // Fall back to local admin when auth is disabled
                }
            }
            return IamPrincipal.ANONYMOUS_LOCAL_ADMIN;
        }
        if (rawBearerToken == null || rawBearerToken.isBlank()) {
            throw new UnauthorizedException("Authentication required: missing Bearer JWT");
        }
        try {
            return verifier.verify(rawBearerToken);
        } catch (SecurityException e) {
            throw new UnauthorizedException(e.getMessage(), e);
        }
    }

    public IamPrincipal currentPrincipalOrDefault() {
        IamPrincipal p = IamContext.currentPrincipal();
        if (p != null) {
            return p;
        }
        return authEnabled ? IamPrincipal.UNAUTHENTICATED : IamPrincipal.ANONYMOUS_LOCAL_ADMIN;
    }

    public void requireTablePermission(String datasourceId, String tableName, String action) {
        if (!authEnabled) {
            return;
        }
        IamPrincipal principal = currentPrincipalOrDefault();
        if (!hasTablePermission(principal, datasourceId, tableName, action)) {
            throw new SecurityException("Forbidden: missing permission for table '" + datasourceId + "/" + tableName
                    + "' action '" + action + "'");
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

    private static final int MAX_GLOB_CACHE_SIZE = 512;
    private static final Map<String, Pattern> GLOB_CACHE = new ConcurrentHashMap<>();

    public boolean isAdmin(IamPrincipal principal) {
        if (principal == null) {
            return false;
        }
        Decision ruleDecision = evaluateRules(principal, IamPolicyRule.TargetType.ADMIN, "*", "admin");
        if (ruleDecision == Decision.DENY) {
            return false;
        }
        if (principal.admin()) {
            return true;
        }
        return ruleDecision == Decision.ALLOW;
    }

    public boolean hasTablePermission(IamPrincipal principal, String datasourceId, String tableName, String action) {
        if (principal == null || (!principal.authenticated() && authEnabled)) {
            return false;
        }
        String ds = datasourceId == null ? "*" : datasourceId.trim();
        String tbl = tableName == null ? "*" : tableName.trim();
        String act = action == null ? "read" : action.trim().toLowerCase(Locale.ROOT);
        String target = ds + ":" + tbl;

        // 1. Explicit DENY rules always win
        Decision ruleDecision = evaluateRules(principal, IamPolicyRule.TargetType.TABLE, target, act);
        if (ruleDecision == Decision.DENY) {
            return false;
        }
        if (principal.admin()) {
            return true;
        }
        // System/control-plane datasources cannot be mutated via wildcard policies by non-admins.
        if (isSystemControlPlaneDatasource(ds) && isWriteAction(act)) {
            return false;
        }
        if (ruleDecision == Decision.ALLOW) {
            return true;
        }
        // 2. Check embedded JWT permissions/scopes: table:<ds>:<table>:<action>
        return matchesClaimPermission(principal, "table", target, act);
    }

    public static boolean isSystemControlPlaneDatasource(String datasourceId) {
        if (datasourceId == null) {
            return false;
        }
        String lower = datasourceId.trim().toLowerCase(Locale.ROOT);
        return "cell:system".equals(lower)
                || "forms".equals(lower)
                || lower.startsWith("form:")
                || "applications".equals(lower)
                || lower.startsWith("app:")
                || "reports".equals(lower)
                || lower.startsWith("report:");
    }

    private static boolean isWriteAction(String act) {
        return "insert".equals(act) || "update".equals(act) || "delete".equals(act)
                || "write".equals(act) || "ddl".equals(act) || "manage".equals(act);
    }

    public boolean hasEndpointPermission(
            IamPrincipal principal,
            EndpointDefinition def,
            String method,
            String relativePath) {
        if (principal == null || (!principal.authenticated() && authEnabled)) {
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

        Decision d1 = evaluateRules(principal, IamPolicyRule.TargetType.ENDPOINT, targetByPath, "invoke");
        Decision d2 = targetById != null
                ? evaluateRules(principal, IamPolicyRule.TargetType.ENDPOINT, targetById, "invoke")
                : Decision.ABSTAIN;
        Decision d3 = epId != null
                ? evaluateRules(principal, IamPolicyRule.TargetType.ENDPOINT, epId, "invoke")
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
        String name = pluginName == null ? "*" : pluginName.trim();
        String act = action == null ? "invoke" : action.trim().toLowerCase(Locale.ROOT);

        Decision decision = evaluateRules(principal, IamPolicyRule.TargetType.PLUGIN, name, act);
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

    public IamPolicyRule addPolicy(IamPolicyRule rule) {
        String id = (rule.id() == null || rule.id().isBlank())
                ? "pol-" + UUID.randomUUID().toString().substring(0, 8)
                : rule.id().trim();
        IamPolicyRule normalized = new IamPolicyRule(
                id,
                rule.principal(),
                rule.targetType(),
                rule.targetPattern(),
                rule.actions(),
                rule.effect(),
                rule.description());
        policies.put(id, normalized);
        savePoliciesToDisk();
        return normalized;
    }

    public boolean removePolicy(String id) {
        boolean removed = policies.remove(id) != null;
        if (removed) {
            savePoliciesToDisk();
        }
        return removed;
    }

    public List<IamPolicyRule> listPolicies() {
        return policies.values().stream()
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
    }

    public Map<String, Object> statusSummary(IamPrincipal principal) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("authEnabled", authEnabled);
        out.put("verifierConfigured", verifier.isConfigured());
        out.put("algorithms", verifier.supportedAlgorithms());
        out.put("issuer", config.jwtIssuer());
        out.put("audience", config.jwtAudience());
        out.put("policyCount", policies.size());
        if (principal != null) {
            out.put("authenticated", principal.authenticated());
            out.put("subject", principal.subject());
            out.put("roles", principal.roles());
            out.put("admin", principal.admin());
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

    private Decision evaluateRules(
            IamPrincipal principal,
            IamPolicyRule.TargetType targetType,
            String targetValue,
            String action) {
        boolean allowed = false;
        for (IamPolicyRule rule : policies.values()) {
            if (rule.targetType() != IamPolicyRule.TargetType.ALL && rule.targetType() != targetType) {
                continue;
            }
            if (!matchesPrincipal(principal, rule.principal())) {
                continue;
            }
            if (!matchesGlob(rule.targetPattern(), targetValue)) {
                continue;
            }
            if (!matchesAction(rule.actions(), action)) {
                continue;
            }
            if (rule.effect() == IamPolicyRule.Effect.DENY) {
                return Decision.DENY;
            }
            allowed = true;
        }
        return allowed ? Decision.ALLOW : Decision.ABSTAIN;
    }

    private static boolean matchesPrincipal(IamPrincipal principal, String pattern) {
        if (pattern == null) {
            return false;
        }
        if ("*".equals(pattern)) {
            return true;
        }
        if (pattern.startsWith("role:")) {
            String roleName = pattern.substring("role:".length());
            return principal.hasRole(roleName);
        }
        if (pattern.startsWith("user:") || pattern.startsWith("sub:")) {
            String subName = pattern.substring(pattern.indexOf(':') + 1);
            return subName.equalsIgnoreCase(principal.subject());
        }
        return pattern.equalsIgnoreCase(principal.subject()) || principal.hasRole(pattern);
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
            if (matchesGlob(permTarget, target) && actionMatches(permAction, action)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAction(java.util.Set<String> allowedActions, String requested) {
        for (String candidate : allowedActions) {
            if (actionMatches(candidate.toLowerCase(Locale.ROOT), requested)) {
                return true;
            }
        }
        return false;
    }

    private static boolean actionMatches(String ruleAction, String requestedAction) {
        if ("*".equals(ruleAction) || ruleAction.equalsIgnoreCase(requestedAction)) {
            return true;
        }
        if ("write".equals(ruleAction)) {
            return "insert".equals(requestedAction)
                    || "update".equals(requestedAction)
                    || "delete".equals(requestedAction)
                    || "write".equals(requestedAction);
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

    private void loadPoliciesFromDisk() {
        if (!Files.isRegularFile(policyFile)) {
            return;
        }
        try {
            List<IamPolicyRule> loaded = JsonSupport.MAPPER.readValue(policyFile.toFile(), new TypeReference<>() {});
            for (IamPolicyRule rule : loaded) {
                if (rule.id() != null) {
                    policies.put(rule.id(), rule);
                }
            }
            log.info("Loaded {} IAM policy rule(s) from {}", policies.size(), policyFile);
        } catch (Exception e) {
            log.warn("Failed loading IAM policy rules from {}: {}", policyFile, e.getMessage());
        }
    }

    private void savePoliciesToDisk() {
        try {
            Files.createDirectories(policyFile.getParent());
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(listPolicies());
            Files.writeString(policyFile, json, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("Failed persisting IAM policies to {}: {}", policyFile, e.getMessage());
        }
    }
}
