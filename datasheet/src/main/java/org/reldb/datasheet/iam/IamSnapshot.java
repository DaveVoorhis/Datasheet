package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Portable JSON export/import snapshot of IAM configuration (providers, roles, permissions,
 * and optionally users, identities, and role assignments) for Dev -&gt; Staging -&gt; Prod promotion.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamSnapshot(
        int schemaVersion,
        long exportedAt,
        String sourceDialect,
        List<IdentityProviderConfig> providers,
        List<IamRole> roles,
        List<IamPermission> permissions,
        List<IamUser> users,
        List<IamUserIdentity> identities,
        List<IamUserRole> userRoles) {

    public static final int CURRENT_SCHEMA_VERSION = 1;
}
