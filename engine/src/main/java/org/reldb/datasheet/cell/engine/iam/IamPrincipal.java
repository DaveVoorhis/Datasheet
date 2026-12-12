package org.reldb.datasheet.cell.engine.iam;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Authenticated (or anonymous) caller identity extracted from a verified JWT.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IamPrincipal(
        String subject,
        Set<String> roles,
        Set<String> scopes,
        Set<String> permissions,
        Map<String, Object> claims,
        boolean authenticated,
        boolean admin) {

    public static final IamPrincipal ANONYMOUS_LOCAL_ADMIN = new IamPrincipal(
            "local-admin",
            Set.of("admin"),
            Set.of("*"),
            Set.of("*"),
            Map.of(),
            false,
            true);

    public static final IamPrincipal UNAUTHENTICATED = new IamPrincipal(
            "anonymous",
            Set.of(),
            Set.of(),
            Set.of(),
            Map.of(),
            false,
            false);

    public IamPrincipal {
        subject = (subject == null || subject.isBlank()) ? "anonymous" : subject;
        roles = roles == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(roles));
        scopes = scopes == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(scopes));
        permissions = permissions == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(permissions));
        claims = claims == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(claims));
    }

    public boolean hasRole(String role) {
        if (role == null) {
            return false;
        }
        return roles.stream().anyMatch(r -> r.equalsIgnoreCase(role));
    }
}
