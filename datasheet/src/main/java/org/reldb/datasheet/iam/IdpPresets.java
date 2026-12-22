package org.reldb.datasheet.iam;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in configuration presets for common global and self-hosted IDAM providers.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class IdpPresets {

    public static List<Map<String, Object>> listPresets() {
        return List.of(
                preset("keycloak", "Keycloak (OIDC)", "OIDC",
                        "https://keycloak.example.com/realms/my-realm",
                        null, null, null, null,
                        "openid profile email",
                        "sub", "email", "realm_access.roles",
                        "JIT_ACTIVE", false,
                        "Local or enterprise Keycloak realm. Set issuerUrl to https://<host>/realms/<realm>."),
                preset("google", "Google", "OIDC",
                        "https://accounts.google.com",
                        "https://accounts.google.com/o/oauth2/v2/auth",
                        "https://oauth2.googleapis.com/token",
                        "https://openidconnect.googleapis.com/v1/userinfo",
                        "https://www.googleapis.com/oauth2/v3/certs",
                        "openid profile email",
                        "sub", "email", null,
                        "APPROVAL_REQUIRED", true,
                        "Global Google Sign-In. Recommend setting allowedDomains or keeping APPROVAL_REQUIRED."),
                preset("facebook", "Facebook", "OAUTH2",
                        "https://www.facebook.com",
                        "https://www.facebook.com/v21.0/dialog/oauth",
                        "https://graph.facebook.com/v21.0/oauth/access_token",
                        "https://graph.facebook.com/v21.0/me?fields=id,name,email",
                        null,
                        "email,public_profile",
                        "id", "email", null,
                        "APPROVAL_REQUIRED", false,
                        "Facebook OAuth 2.0 Login using server-side Graph API lookup with appsecret_proof."),
                preset("entra", "Microsoft Entra ID (OIDC)", "OIDC",
                        "https://login.microsoftonline.com/<tenant-id>/v2.0",
                        null, null, null, null,
                        "openid profile email",
                        "sub", "preferred_username", "roles",
                        "APPROVAL_REQUIRED", true,
                        "Microsoft Entra ID / Azure AD tenant. Replace <tenant-id> with your directory ID."),
                preset("oidc", "Generic OIDC Provider", "OIDC",
                        "https://idp.example.com",
                        null, null, null, null,
                        "openid profile email",
                        "sub", "email", "groups",
                        "APPROVAL_REQUIRED", false,
                        "Any OpenID Connect provider supporting /.well-known/openid-configuration (Okta, Auth0, Authentik, etc.)."),
                preset("oauth2", "Generic OAuth 2.0 Provider", "OAUTH2",
                        null,
                        "https://provider.example.com/oauth/authorize",
                        "https://provider.example.com/oauth/token",
                        "https://provider.example.com/api/userinfo",
                        null,
                        "email profile",
                        "id", "email", null,
                        "APPROVAL_REQUIRED", false,
                        "Any non-OIDC OAuth 2.0 provider exposing Authorization Code + UserInfo endpoints.")
        );
    }

    private static Map<String, Object> preset(
            String key,
            String displayName,
            String providerType,
            String issuerUrl,
            String authorizationUrl,
            String tokenUrl,
            String userinfoUrl,
            String jwksUri,
            String scopes,
            String subjectClaim,
            String emailClaim,
            String rolesClaim,
            String provisioningMode,
            boolean trustedEmailAuthority,
            String notes) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("id", key);
        m.put("displayName", displayName);
        m.put("providerType", providerType);
        m.put("issuerUrl", issuerUrl);
        m.put("authorizationUrl", authorizationUrl);
        m.put("tokenUrl", tokenUrl);
        m.put("userinfoUrl", userinfoUrl);
        m.put("jwksUri", jwksUri);
        m.put("endSessionUrl", null);
        m.put("scopes", scopes);
        m.put("subjectClaim", subjectClaim);
        m.put("emailClaim", emailClaim);
        m.put("nameClaim", "name");
        m.put("rolesClaim", rolesClaim);
        m.put("provisioningMode", provisioningMode);
        m.put("trustedEmailAuthority", trustedEmailAuthority);
        m.put("notes", notes);
        return m;
    }
}
