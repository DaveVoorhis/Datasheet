package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Revocable Personal Access / Service Token record (only prefix and SHA-256 hash are stored).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamApiToken(
        String id,
        String userId,
        String name,
        String tokenPrefix,
        String tokenHash,
        List<String> scopedRoles,
        long createdAt,
        Long lastUsedAt,
        Long expiresAt,
        Long revokedAt) {

    public boolean isActive(long nowMillis) {
        return revokedAt == null && (expiresAt == null || expiresAt <= 0 || nowMillis < expiresAt);
    }

    public IamApiToken redactedCopy() {
        return new IamApiToken(id, userId, name, tokenPrefix, null, scopedRoles, createdAt, lastUsedAt, expiresAt, revokedAt);
    }
}
