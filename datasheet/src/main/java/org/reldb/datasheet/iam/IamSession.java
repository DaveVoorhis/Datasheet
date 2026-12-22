package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Server-side BFF authentication session persisted in the IAM database (keyed by SHA-256 hash).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamSession(
        String sessionIdHash,
        String userId,
        String providerId,
        String idTokenHint,
        long createdAt,
        long lastSeenAt,
        long expiresAt,
        long idleExpiresAt,
        Long revokedAt,
        String ipAddress,
        String userAgent) {

    public boolean isActive(long nowMillis) {
        return revokedAt == null && nowMillis < expiresAt && nowMillis < idleExpiresAt;
    }
}
