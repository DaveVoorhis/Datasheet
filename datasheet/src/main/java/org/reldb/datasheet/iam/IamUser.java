package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Canonical internal user account decoupled from external identity providers.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamUser(
        String id,
        String username,
        String displayName,
        String email,
        Status status,
        long createdAt,
        long updatedAt,
        Long lastLoginAt) {

    public enum Status {
        ACTIVE,
        PENDING,
        SUSPENDED,
        REVOKED
    }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }
}
