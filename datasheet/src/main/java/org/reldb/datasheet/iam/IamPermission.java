package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Granular permission grant or explicit deny binding a role, user, or legacy principal pattern
 * to actions ({@code read}, {@code write}, {@code alter}, {@code delete}, etc.) on a specific
 * resource or glob pattern scoped to a datasheet (or {@code *}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamPermission(
        @JsonProperty("id") String id,
        @JsonProperty("principalType") PrincipalType principalType,
        @JsonProperty("principalId") String principalId,
        @JsonProperty("datasheetId") String datasheetId,
        @JsonProperty("resourceType") IamResourceType resourceType,
        @JsonProperty("resourceId") String resourceId,
        @JsonProperty("actions") Set<String> actions,
        @JsonProperty("effect") Effect effect,
        @JsonProperty("description") String description,
        @JsonProperty("grantedBy") String grantedBy,
        @JsonProperty("grantedAt") long grantedAt,
        @JsonProperty("expiresAt") Long expiresAt) {

    public enum PrincipalType {
        ROLE,
        USER,
        LEGACY_PATTERN
    }

    public enum Effect {
        ALLOW,
        DENY
    }

    @JsonCreator
    public IamPermission {
        principalType = principalType == null ? PrincipalType.ROLE : principalType;
        principalId = (principalId == null || principalId.isBlank()) ? "*" : principalId.trim();
        datasheetId = (datasheetId == null || datasheetId.isBlank()) ? "*" : datasheetId.trim();
        resourceType = resourceType == null ? IamResourceType.ALL : resourceType;
        resourceId = (resourceId == null || resourceId.isBlank()) ? "*" : resourceId.trim();
        actions = (actions == null || actions.isEmpty())
                ? Set.of("*")
                : Collections.unmodifiableSet(new LinkedHashSet<>(actions));
        effect = effect == null ? Effect.ALLOW : effect;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAt != null && expiresAt > 0 && nowMillis >= expiresAt;
    }

    public IamPolicyRule toLegacyPolicyRule() {
        String principal = switch (principalType) {
            case ROLE -> principalId.startsWith("role:") || "*".equals(principalId) ? principalId : "role:" + principalId;
            case USER -> principalId.startsWith("user:") || principalId.startsWith("sub:") ? principalId : "user:" + principalId;
            case LEGACY_PATTERN -> principalId;
        };
        return new IamPolicyRule(
                id,
                principal,
                resourceType.toLegacyTarget(),
                resourceId,
                actions,
                effect == Effect.DENY ? IamPolicyRule.Effect.DENY : IamPolicyRule.Effect.ALLOW,
                description);
    }
}
