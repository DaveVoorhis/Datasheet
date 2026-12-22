package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Configured external or local Identity &amp; Access Management (IDAM) provider.
 * Supports OIDC (Keycloak, Google, Entra ID, Okta, Authentik, generic OIDC),
 * OAuth 2.0 (Facebook, GitHub, generic OAuth2), and local JWT verification.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IdentityProviderConfig(
        @JsonProperty("id") String id,
        @JsonProperty("providerType") ProviderType providerType,
        @JsonProperty("displayName") String displayName,
        @JsonProperty("enabled") boolean enabled,
        @JsonProperty("issuerUrl") String issuerUrl,
        @JsonProperty("authorizationUrl") String authorizationUrl,
        @JsonProperty("tokenUrl") String tokenUrl,
        @JsonProperty("userinfoUrl") String userinfoUrl,
        @JsonProperty("jwksUri") String jwksUri,
        @JsonProperty("endSessionUrl") String endSessionUrl,
        @JsonProperty("clientId") String clientId,
        @JsonProperty("clientSecret") String clientSecret,
        @JsonProperty("scopes") String scopes,
        @JsonProperty("subjectClaim") String subjectClaim,
        @JsonProperty("emailClaim") String emailClaim,
        @JsonProperty("nameClaim") String nameClaim,
        @JsonProperty("rolesClaim") String rolesClaim,
        @JsonProperty("allowedDomains") List<String> allowedDomains,
        @JsonProperty("provisioningMode") ProvisioningMode provisioningMode,
        @JsonProperty("trustedEmailAuthority") boolean trustedEmailAuthority,
        @JsonProperty("defaultRoles") List<String> defaultRoles,
        @JsonProperty("claimRoleMappings") Map<String, List<String>> claimRoleMappings,
        @JsonProperty("extraConfig") Map<String, Object> extraConfig,
        @JsonProperty("createdAt") long createdAt,
        @JsonProperty("updatedAt") long updatedAt) {

    public enum ProviderType {
        OIDC,
        OAUTH2,
        LOCAL_JWT
    }

    public enum ProvisioningMode {
        INVITE_ONLY,
        APPROVAL_REQUIRED,
        JIT_ACTIVE
    }

    @JsonCreator
    public IdentityProviderConfig {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Identity provider 'id' must not be blank");
        }
        id = normalizeId(id);
        providerType = providerType == null ? ProviderType.OIDC : providerType;
        displayName = (displayName == null || displayName.isBlank()) ? id : displayName.trim();
        issuerUrl = blankToNull(issuerUrl);
        authorizationUrl = blankToNull(authorizationUrl);
        tokenUrl = blankToNull(tokenUrl);
        userinfoUrl = blankToNull(userinfoUrl);
        jwksUri = blankToNull(jwksUri);
        endSessionUrl = blankToNull(endSessionUrl);
        clientId = blankToNull(clientId);
        clientSecret = (clientSecret == null || clientSecret.isBlank()) ? null : clientSecret.trim();
        scopes = (scopes == null || scopes.isBlank())
                ? (providerType == ProviderType.OIDC ? "openid profile email" : "email public_profile")
                : scopes.trim();
        subjectClaim = (subjectClaim == null || subjectClaim.isBlank())
                ? (providerType == ProviderType.OAUTH2 ? "id" : "sub")
                : subjectClaim.trim();
        emailClaim = (emailClaim == null || emailClaim.isBlank()) ? "email" : emailClaim.trim();
        nameClaim = (nameClaim == null || nameClaim.isBlank()) ? "name" : nameClaim.trim();
        rolesClaim = blankToNull(rolesClaim);
        allowedDomains = cleanLowerList(allowedDomains);
        provisioningMode = provisioningMode == null ? ProvisioningMode.APPROVAL_REQUIRED : provisioningMode;
        defaultRoles = cleanList(defaultRoles);
        claimRoleMappings = cleanMappings(claimRoleMappings);
        extraConfig = extraConfig == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(extraConfig));
    }

    public static String normalizeId(String raw) {
        String clean = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("Invalid identity provider id: " + raw);
        }
        return clean;
    }

    public IdentityProviderConfig redactedCopy() {
        return new IdentityProviderConfig(
                id, providerType, displayName, enabled,
                issuerUrl, authorizationUrl, tokenUrl, userinfoUrl, jwksUri, endSessionUrl,
                clientId, clientSecret != null ? "***" : null,
                scopes, subjectClaim, emailClaim, nameClaim, rolesClaim,
                allowedDomains, provisioningMode, trustedEmailAuthority,
                defaultRoles, claimRoleMappings, extraConfig, createdAt, updatedAt);
    }

    public Map<String, Object> toPublicSummary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("providerType", providerType.name());
        out.put("displayName", displayName);
        out.put("enabled", enabled);
        out.put("preset", extraConfig.getOrDefault("preset", providerType.name().toLowerCase(Locale.ROOT)));
        out.put("loginUrl", "/api/v1/auth/login/" + id);
        return out;
    }

    public boolean hasClientSecret() {
        return clientSecret != null && !clientSecret.isBlank();
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }

    private static List<String> cleanList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            if (s != null && !s.isBlank()) {
                out.add(s.trim());
            }
        }
        return List.copyOf(out);
    }

    private static List<String> cleanLowerList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            if (s != null && !s.isBlank()) {
                String clean = s.trim().toLowerCase(Locale.ROOT);
                if (clean.startsWith("@")) {
                    clean = clean.substring(1);
                }
                if (!clean.isEmpty()) {
                    out.add(clean);
                }
            }
        }
        return List.copyOf(out);
    }

    private static Map<String, List<String>> cleanMappings(Map<String, List<String>> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : raw.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank()) {
                continue;
            }
            List<String> vals = cleanList(e.getValue());
            if (!vals.isEmpty()) {
                out.put(e.getKey().trim(), vals);
            }
        }
        return Collections.unmodifiableMap(out);
    }
}
