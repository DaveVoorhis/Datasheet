package org.reldb.datasheet.iam;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.Ed25519Verifier;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.OctetKeyPair;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Multi-issuer JWT verifier built on {@code nimbus-jose-jwt}, supporting:
 * <ul>
 *     <li>Internal short-lived Site forwarding tokens (for cross-Site {@code ds://} and worker propagation)</li>
 *     <li>Enabled external OIDC providers routed by {@code iss} with dynamic JWKS rotation and strict role mapping</li>
 *     <li>Legacy offline {@link JwtVerifier} (HS/RS/ES via static secret, PEM, or offline JWKS)</li>
 * </ul>
 */
public class MultiIssuerJwtVerifier {

    public static final String INTERNAL_ISSUER_PREFIX = "datasheet-site:";
    public static final String LEGACY_INTERNAL_ISSUER_PREFIX = "datasheet-cell:";
    private static final long CLOCK_SKEW_SECONDS = 30L;

    private final byte[] internalSecretBytes;
    private final String internalIssuer;
    private final JwtVerifier legacyVerifier;
    private final OidcDiscoveryCache discoveryCache;

    public MultiIssuerJwtVerifier(
            String siteId,
            String sessionSecret,
            String legacyJwtSecret,
            JwtVerifier legacyVerifier,
            OidcDiscoveryCache discoveryCache) {
        String effectiveSiteId = (siteId == null || siteId.isBlank()) ? "local-site" : siteId.trim();
        this.internalIssuer = INTERNAL_ISSUER_PREFIX + effectiveSiteId;
        String chosenSecret = firstNonBlank(sessionSecret, legacyJwtSecret);
        if (chosenSecret != null) {
            byte[] raw = chosenSecret.getBytes(StandardCharsets.UTF_8);
            if (raw.length < 32) {
                raw = sha256(raw);
            }
            this.internalSecretBytes = raw;
        } else {
            byte[] ephemeral = new byte[32];
            new SecureRandom().nextBytes(ephemeral);
            this.internalSecretBytes = ephemeral;
        }
        this.legacyVerifier = legacyVerifier;
        this.discoveryCache = discoveryCache;
    }

    public String mintInternalForwardingToken(IamPrincipal principal, long ttlSeconds) {
        try {
            long now = Instant.now().getEpochSecond();
            long exp = now + Math.max(30L, ttlSeconds);
            JWTClaimsSet.Builder cb = new JWTClaimsSet.Builder()
                    .issuer(internalIssuer)
                    .subject(principal.subject())
                    .issueTime(Date.from(Instant.ofEpochSecond(now)))
                    .expirationTime(Date.from(Instant.ofEpochSecond(exp)))
                    .claim("roles", new ArrayList<>(principal.roles()))
                    .claim("auth_method", "internal-forwarding");
            if (principal.userId() != null) {
                cb.claim("uid", principal.userId());
            }
            if (principal.providerId() != null) {
                cb.claim("provider_id", principal.providerId());
            }
            if (principal.email() != null) {
                cb.claim("email", principal.email());
            }
            if (principal.displayName() != null) {
                cb.claim("name", principal.displayName());
            }
            if (principal.admin()) {
                cb.claim("site_admin", true);
            }
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), cb.build());
            JWSSigner signer = new MACSigner(internalSecretBytes);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException("Failed minting internal forwarding JWT: " + e.getMessage(), e);
        }
    }

    public VerifiedToken verifyBearerToken(String rawToken, List<IdentityProviderConfig> providers) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new SecurityException("Missing bearer token");
        }
        SignedJWT jwt;
        JWTClaimsSet claims;
        try {
            jwt = SignedJWT.parse(rawToken.trim());
            claims = jwt.getJWTClaimsSet();
        } catch (Exception e) {
            throw new SecurityException("Malformed JWT: " + e.getMessage(), e);
        }
        String iss = claims.getIssuer();

        // 1. Internal Site forwarding token
        if (iss != null && (iss.startsWith(INTERNAL_ISSUER_PREFIX) || iss.startsWith(LEGACY_INTERNAL_ISSUER_PREFIX))) {
            return verifyInternalToken(jwt, claims);
        }

        // 2. Match against enabled OIDC providers by issuer
        if (iss != null && providers != null) {
            for (IdentityProviderConfig p : providers) {
                if (!p.enabled() || p.providerType() != IdentityProviderConfig.ProviderType.OIDC) {
                    continue;
                }
                String expectedIss = resolveExpectedIssuer(p);
                if (expectedIss != null && sameIssuer(iss, expectedIss)) {
                    Map<String, Object> verifiedClaims = verifyWithProviderJwks(jwt, p, expectedIss, null);
                    return new VerifiedToken(p, verifiedClaims, true);
                }
            }
        }

        // 3. Fall back to legacy static JwtVerifier (offline PEM / JWKS / HS256 secret)
        if (legacyVerifier != null && legacyVerifier.isConfigured()) {
            IamPrincipal principal = legacyVerifier.verify(rawToken);
            return new VerifiedToken(null, principal.claims(), false, principal);
        }

        throw new SecurityException("No configured JWT verifier or enabled OIDC provider matches issuer '" + iss + "'");
    }

    public Map<String, Object> verifyIdTokenForProvider(
            IdentityProviderConfig provider,
            String idToken,
            String expectedNonce) {
        try {
            SignedJWT jwt = SignedJWT.parse(idToken.trim());
            String expectedIss = resolveExpectedIssuer(provider);
            return verifyWithProviderJwks(jwt, provider, expectedIss, expectedNonce);
        } catch (SecurityException se) {
            throw se;
        } catch (Exception e) {
            throw new SecurityException("Invalid ID token: " + e.getMessage(), e);
        }
    }

    private VerifiedToken verifyInternalToken(SignedJWT jwt, JWTClaimsSet claims) {
        try {
            JWSVerifier verifier = new MACVerifier(internalSecretBytes);
            if (!jwt.verify(verifier)) {
                throw new SecurityException("Invalid internal Site JWT signature");
            }
            validateTimeClaims(claims);
            String sub = claims.getSubject();
            String uid = stringClaim(claims, "uid");
            String providerId = stringClaim(claims, "provider_id");
            String email = stringClaim(claims, "email");
            String name = stringClaim(claims, "name");
            boolean isAdmin = Boolean.TRUE.equals(claims.getBooleanClaim("site_admin"))
                    || Boolean.TRUE.equals(claims.getBooleanClaim("cell_admin"));
            Set<String> roles = new LinkedHashSet<>();
            List<String> claimRoles = claims.getStringListClaim("roles");
            if (claimRoles != null) {
                roles.addAll(claimRoles);
            }
            IamPrincipal principal = new IamPrincipal(
                    sub, roles, Set.of(), Set.of(), claims.getClaims(),
                    true, isAdmin, uid, providerId, email, name, null, "internal-jwt");
            return new VerifiedToken(null, claims.getClaims(), false, principal);
        } catch (SecurityException se) {
            throw se;
        } catch (Exception e) {
            throw new SecurityException("Invalid internal Site JWT: " + e.getMessage(), e);
        }
    }

    private Map<String, Object> verifyWithProviderJwks(
            SignedJWT jwt,
            IdentityProviderConfig provider,
            String expectedIssuer,
            String expectedNonce) {
        try {
            String algName = jwt.getHeader().getAlgorithm().getName();
            if (algName == null || "none".equalsIgnoreCase(algName)) {
                throw new SecurityException("JWT algorithm 'none' is not permitted");
            }
            String kid = jwt.getHeader().getKeyID();
            String jwksJson = discoveryCache.getJwksJson(provider, false);
            boolean verified = tryVerifyWithJwks(jwt, jwksJson, kid);
            if (!verified) {
                // Retry once with rate-limited JWKS refresh to handle key rotation
                String refreshed = discoveryCache.getJwksJson(provider, true);
                if (refreshed != null && !refreshed.equals(jwksJson)) {
                    verified = tryVerifyWithJwks(jwt, refreshed, kid);
                }
            }
            if (!verified) {
                throw new SecurityException("Invalid JWT signature for provider '" + provider.id() + "'");
            }

            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            validateTimeClaims(claims);

            if (expectedIssuer != null && !sameIssuer(claims.getIssuer(), expectedIssuer)) {
                throw new SecurityException("JWT issuer mismatch for provider '" + provider.id() + "'");
            }
            if (provider.clientId() != null && !provider.clientId().isBlank()) {
                List<String> aud = claims.getAudience();
                String azp = stringClaim(claims, "azp");
                boolean audMatches = aud != null && aud.contains(provider.clientId());
                boolean azpMatches = provider.clientId().equals(azp);
                if (!audMatches && !azpMatches) {
                    throw new SecurityException("JWT audience mismatch for provider '" + provider.id() + "'");
                }
            }
            if (expectedNonce != null && !expectedNonce.isBlank()) {
                String tokenNonce = stringClaim(claims, "nonce");
                if (!expectedNonce.equals(tokenNonce)) {
                    throw new SecurityException("OIDC nonce mismatch");
                }
            }
            return new LinkedHashMap<>(claims.getClaims());
        } catch (SecurityException se) {
            throw se;
        } catch (Exception e) {
            throw new SecurityException("OIDC JWT verification failed: " + e.getMessage(), e);
        }
    }

    private boolean tryVerifyWithJwks(SignedJWT jwt, String jwksJson, String kid) throws Exception {
        if (jwksJson == null || jwksJson.isBlank()) {
            return false;
        }
        JWKSet jwkSet = JWKSet.parse(jwksJson);
        for (JWK jwk : jwkSet.getKeys()) {
            if (jwk.getKeyUse() != null && !"sig".equalsIgnoreCase(jwk.getKeyUse().getValue())) {
                continue;
            }
            if (kid != null && !kid.isBlank() && jwk.getKeyID() != null && !kid.equals(jwk.getKeyID())) {
                continue;
            }
            JWSVerifier verifier = buildVerifier(jwk, jwt.getHeader().getAlgorithm());
            if (verifier != null && jwt.verify(verifier)) {
                return true;
            }
        }
        return false;
    }

    private static JWSVerifier buildVerifier(JWK jwk, JWSAlgorithm alg) throws Exception {
        String algName = alg.getName();
        if (jwk instanceof RSAKey rsa && (algName.startsWith("RS") || algName.startsWith("PS"))) {
            return new RSASSAVerifier(rsa);
        }
        if (jwk instanceof ECKey ec && algName.startsWith("ES")) {
            return new ECDSAVerifier(ec);
        }
        if (jwk instanceof OctetKeyPair okp && "EdDSA".equalsIgnoreCase(algName)) {
            return new Ed25519Verifier(okp);
        }
        if (jwk instanceof OctetSequenceKey oct && algName.startsWith("HS")) {
            return new MACVerifier(oct);
        }
        return null;
    }

    private static void validateTimeClaims(JWTClaimsSet claims) {
        long now = Instant.now().getEpochSecond();
        Date exp = claims.getExpirationTime();
        if (exp != null && now - CLOCK_SKEW_SECONDS > exp.toInstant().getEpochSecond()) {
            throw new SecurityException("JWT token expired");
        }
        Date nbf = claims.getNotBeforeTime();
        if (nbf != null && now + CLOCK_SKEW_SECONDS < nbf.toInstant().getEpochSecond()) {
            throw new SecurityException("JWT token not yet valid");
        }
    }

    private String resolveExpectedIssuer(IdentityProviderConfig p) {
        if (p.issuerUrl() != null && !p.issuerUrl().isBlank()) {
            return p.issuerUrl();
        }
        try {
            return discoveryCache.resolveMetadata(p).issuer();
        } catch (Exception e) {
            return null;
        }
    }

    public static Set<String> extractMappedRoles(IdentityProviderConfig provider, Map<String, Object> claims) {
        Set<String> mapped = new LinkedHashSet<>();
        if (provider == null || claims == null) {
            return mapped;
        }
        Map<String, List<String>> mappings = provider.claimRoleMappings();
        if (mappings == null || mappings.isEmpty()) {
            return mapped;
        }
        Set<String> rawValues = new LinkedHashSet<>();
        if (provider.rolesClaim() != null && !provider.rolesClaim().isBlank()) {
            extractNestedStrings(claims, provider.rolesClaim(), rawValues);
        } else {
            extractNestedStrings(claims, "realm_access.roles", rawValues);
            extractNestedStrings(claims, "roles", rawValues);
            extractNestedStrings(claims, "groups", rawValues);
        }
        for (String raw : rawValues) {
            List<String> targetRoles = mappings.get(raw);
            if (targetRoles != null) {
                mapped.addAll(targetRoles);
            }
        }
        return mapped;
    }

    public static Object resolveNestedClaim(Map<String, Object> claims, String dottedPath) {
        if (claims == null || dottedPath == null || dottedPath.isBlank()) {
            return null;
        }
        Object current = claims;
        for (String part : dottedPath.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(part);
            } else {
                return null;
            }
        }
        return current;
    }

    private static void extractNestedStrings(Map<String, Object> claims, String path, Set<String> out) {
        Object raw = resolveNestedClaim(claims, path);
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null) {
                    String s = String.valueOf(item).trim();
                    if (!s.isEmpty()) out.add(s);
                }
            }
        } else if (raw instanceof String s && !s.isBlank()) {
            for (String part : s.split("[,\\s]+")) {
                if (!part.isBlank()) out.add(part.trim());
            }
        }
    }

    private static String stringClaim(JWTClaimsSet claims, String name) {
        try {
            Object val = claims.getClaim(name);
            if (val == null) return null;
            String s = String.valueOf(val).trim();
            return s.isEmpty() ? null : s;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean sameIssuer(String a, String b) {
        if (a == null || b == null) return false;
        String na = a.endsWith("/") ? a.substring(0, a.length() - 1) : a;
        String nb = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
        return na.equals(nb);
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return (b != null && !b.isBlank()) ? b : null;
    }

    private static byte[] sha256(byte[] input) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(input);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public record VerifiedToken(
            IdentityProviderConfig matchedProvider,
            Map<String, Object> claims,
            boolean externalOidc,
            IamPrincipal prebuiltPrincipal) {

        public VerifiedToken(IdentityProviderConfig matchedProvider, Map<String, Object> claims, boolean externalOidc) {
            this(matchedProvider, claims, externalOidc, null);
        }
    }
}
