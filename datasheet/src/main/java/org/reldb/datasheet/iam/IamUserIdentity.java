package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * External identity link binding {@code (providerId, externalSubject)} to a canonical {@link IamUser}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamUserIdentity(
        String providerId,
        String externalSubject,
        String userId,
        String email,
        boolean emailVerified,
        Map<String, Object> profile,
        long createdAt,
        Long lastLoginAt) {
}
