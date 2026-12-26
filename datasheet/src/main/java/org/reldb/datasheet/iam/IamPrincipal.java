package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Authenticated (or anonymous) caller identity extracted from a verified JWT,
 * server-side OAuth/OIDC session, or revocable API token.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IamPrincipal(
        String subject,
        Set<String> roles,
        Set<String> scopes,
        Set<String> permissions,
        Map<String, Object> claims,
        boolean authenticated,
        boolean admin,
        String userId,
        String providerId,
        String email,
        String displayName,
        String sessionId,
        String authMethod) {

    public static final IamPrincipal ANONYMOUS_LOCAL_ADMIN = new IamPrincipal(
            "local-admin",
            Set.of("admin", "site-admin", "cell-admin"),
            Set.of("*"),
            Set.of("*"),
            Map.of(),
            false,
            true,
            null,
            "local",
            null,
            "Local Admin",
            null,
            "local-open");

    public static final IamPrincipal UNAUTHENTICATED = new IamPrincipal(
            "anonymous",
            Set.of(),
            Set.of(),
            Set.of(),
            Map.of(),
            false,
            false,
            null,
            null,
            null,
            null,
            null,
            "none");

    /**
     * Backward-compatible 7-argument constructor used by existing JWT callers and tests.
     */
    public IamPrincipal(
            String subject,
            Set<String> roles,
            Set<String> scopes,
            Set<String> permissions,
            Map<String, Object> claims,
            boolean authenticated,
            boolean admin) {
        this(subject, roles, scopes, permissions, claims, authenticated, admin,
                null, "local-jwt", null, null, null, "jwt");
    }

    public IamPrincipal {
        subject = (subject == null || subject.isBlank()) ? "anonymous" : subject;
        roles = roles == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(roles));
        scopes = scopes == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(scopes));
        permissions = permissions == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(permissions));
        claims = claims == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(claims));
    }

    public IamPrincipal withRolesAndAdmin(Set<String> mergedRoles, boolean effectiveAdmin) {
        return new IamPrincipal(
                subject, mergedRoles, scopes, permissions, claims,
                authenticated, effectiveAdmin,
                userId, providerId, email, displayName, sessionId, authMethod);
    }

    public boolean hasRole(String role) {
        if (role == null) {
            return false;
        }
        return roles.stream().anyMatch(r -> r.equalsIgnoreCase(role));
    }
}
