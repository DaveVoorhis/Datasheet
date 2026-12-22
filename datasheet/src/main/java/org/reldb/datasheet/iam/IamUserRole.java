package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Role assignment linking an {@link IamUser} to an {@link IamRole},
 * annotated with its source ({@code LOCAL} or {@code IDP_SYNC:<providerId>}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamUserRole(
        String userId,
        String roleId,
        String roleName,
        String source,
        String grantedBy,
        long grantedAt,
        Long expiresAt) {

    public static final String SOURCE_LOCAL = "LOCAL";

    public static String idpSyncSource(String providerId) {
        return "IDP_SYNC:" + (providerId == null ? "unknown" : providerId.trim().toLowerCase(java.util.Locale.ROOT));
    }

    public boolean isExpired(long nowMillis) {
        return expiresAt != null && expiresAt > 0 && nowMillis >= expiresAt;
    }
}
