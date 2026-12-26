package org.reldb.datasheet.iam;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.api.JsonSupport;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.Key;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Zero-dependency, offline-capable JWT verifier and signer supporting HMAC
 * ({@code HS256}/{@code HS384}/{@code HS512}), RSA ({@code RS256}/{@code RS384}/{@code RS512}),
 * ECDSA ({@code ES256}/{@code ES384}/{@code ES512}), PEM public keys, and static offline JWKS.
 */
public class JwtVerifier {

    private static final long DEFAULT_CLOCK_SKEW_SECONDS = 30L;

    private final byte[] hmacSecret;
    private final PublicKey defaultPublicKey;
    private final Map<String, Key> jwkKeysByKid;
    private final List<Key> unnamedJwkKeys;
    private final String expectedIssuer;
    private final String expectedAudience;

    public JwtVerifier(
            String hmacSecret,
            String publicKeyPem,
            String jwksJson,
            String expectedIssuer,
            String expectedAudience) {
        this.hmacSecret = (hmacSecret == null || hmacSecret.isBlank())
                ? null
                : hmacSecret.getBytes(StandardCharsets.UTF_8);
        this.defaultPublicKey = (publicKeyPem == null || publicKeyPem.isBlank())
                ? null
                : parsePublicKeyPem(publicKeyPem);
        this.jwkKeysByKid = new LinkedHashMap<>();
        this.unnamedJwkKeys = new ArrayList<>();
        if (jwksJson != null && !jwksJson.isBlank()) {
            loadJwks(jwksJson, jwkKeysByKid, unnamedJwkKeys);
        }
        this.expectedIssuer = (expectedIssuer == null || expectedIssuer.isBlank()) ? null : expectedIssuer.trim();
        this.expectedAudience = (expectedAudience == null || expectedAudience.isBlank()) ? null : expectedAudience.trim();
    }

    public IamPrincipal verify(String token) {
        if (token == null || token.isBlank()) {
            throw new SecurityException("Missing bearer token");
        }
        String[] parts = token.trim().split("\\.", -1);
        if (parts.length != 3) {
            throw new SecurityException("Malformed JWT: expected 3 segments");
        }
        try {
            byte[] headerBytes = Base64.getUrlDecoder().decode(parts[0]);
            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            byte[] signatureBytes = Base64.getUrlDecoder().decode(parts[2]);

            Map<String, Object> header = JsonSupport.MAPPER.readValue(headerBytes, new TypeReference<>() {});
            Map<String, Object> claims = JsonSupport.MAPPER.readValue(payloadBytes, new TypeReference<>() {});

            String alg = stringClaim(header.get("alg"));
            String kid = stringClaim(header.get("kid"));
            if (alg == null || "none".equalsIgnoreCase(alg)) {
                throw new SecurityException("JWT algorithm 'none' is not permitted");
            }

            byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
            if (!verifySignature(alg, kid, signingInput, signatureBytes)) {
                throw new SecurityException("Invalid JWT signature");
            }

            validateStandardClaims(claims);
            return buildPrincipal(claims);
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            throw new SecurityException("Invalid JWT: " + e.getMessage(), e);
        }
    }

    public boolean isConfigured() {
        return hmacSecret != null || defaultPublicKey != null || !jwkKeysByKid.isEmpty() || !unnamedJwkKeys.isEmpty();
    }

    public List<String> supportedAlgorithms() {
        List<String> algs = new ArrayList<>();
        if (hmacSecret != null) {
            algs.addAll(List.of("HS256", "HS384", "HS512"));
        }
        if (defaultPublicKey instanceof RSAPublicKey || hasKeyType(RSAPublicKey.class)) {
            algs.addAll(List.of("RS256", "RS384", "RS512"));
        }
        if (defaultPublicKey instanceof ECPublicKey || hasKeyType(ECPublicKey.class)) {
            algs.addAll(List.of("ES256", "ES384", "ES512"));
        }
        return algs;
    }

    private boolean hasKeyType(Class<?> type) {
        return jwkKeysByKid.values().stream().anyMatch(type::isInstance)
                || unnamedJwkKeys.stream().anyMatch(type::isInstance);
    }

    private boolean verifySignature(String alg, String kid, byte[] signingInput, byte[] signatureBytes) throws Exception {
        if (alg.startsWith("HS")) {
            String jcaAlg = switch (alg) {
                case "HS256" -> "HmacSHA256";
                case "HS384" -> "HmacSHA384";
                case "HS512" -> "HmacSHA512";
                default -> throw new SecurityException("Unsupported HMAC algorithm: " + alg);
            };
            byte[] secret = resolveHmacKey(kid);
            if (secret == null) {
                throw new SecurityException("No HMAC secret configured for " + alg);
            }
            int minLen = switch (alg) {
                case "HS256" -> 32;
                case "HS384" -> 48;
                case "HS512" -> 64;
                default -> 32;
            };
            if (secret.length < minLen) {
                throw new SecurityException("Configured HMAC secret is too short for " + alg
                        + " (minimum " + minLen + " bytes required)");
            }
            Mac mac = Mac.getInstance(jcaAlg);
            mac.init(new SecretKeySpec(secret, jcaAlg));
            byte[] expected = mac.doFinal(signingInput);
            return MessageDigest.isEqual(expected, signatureBytes);
        }

        PublicKey pubKey = resolvePublicKey(kid, alg);
        if (pubKey == null) {
            throw new SecurityException("No matching public key configured for " + alg + (kid != null ? " (kid=" + kid + ")" : ""));
        }

        if (alg.startsWith("RS")) {
            String jcaAlg = switch (alg) {
                case "RS256" -> "SHA256withRSA";
                case "RS384" -> "SHA384withRSA";
                case "RS512" -> "SHA512withRSA";
                default -> throw new SecurityException("Unsupported RSA algorithm: " + alg);
            };
            Signature sig = Signature.getInstance(jcaAlg);
            sig.initVerify(pubKey);
            sig.update(signingInput);
            return sig.verify(signatureBytes);
        }

        if (alg.startsWith("ES")) {
            String jcaAlg = switch (alg) {
                case "ES256" -> "SHA256withECDSA";
                case "ES384" -> "SHA384withECDSA";
                case "ES512" -> "SHA512withECDSA";
                default -> throw new SecurityException("Unsupported ECDSA algorithm: " + alg);
            };
            byte[] derSig = toDerSignatureIfNeeded(signatureBytes, alg);
            Signature sig = Signature.getInstance(jcaAlg);
            sig.initVerify(pubKey);
            sig.update(signingInput);
            return sig.verify(derSig);
        }

        throw new SecurityException("Unsupported JWT algorithm: " + alg);
    }

    private byte[] resolveHmacKey(String kid) {
        if (kid != null && !kid.isBlank()) {
            Key byKid = jwkKeysByKid.get(kid);
            if (byKid instanceof SecretKeySpec sks) {
                return sks.getEncoded();
            }
            if (!jwkKeysByKid.isEmpty()) {
                return null;
            }
        }
        return hmacSecret;
    }

    private PublicKey resolvePublicKey(String kid, String alg) {
        if (kid != null && !kid.isBlank()) {
            Key byKid = jwkKeysByKid.get(kid);
            if (byKid instanceof PublicKey pk) {
                if (alg.startsWith("RS") && pk instanceof RSAPublicKey) return pk;
                if (alg.startsWith("ES") && pk instanceof ECPublicKey) return pk;
                return null;
            }
            if (!jwkKeysByKid.isEmpty()) {
                return null;
            }
        }
        if (defaultPublicKey != null) {
            if (alg.startsWith("RS") && defaultPublicKey instanceof RSAPublicKey) return defaultPublicKey;
            if (alg.startsWith("ES") && defaultPublicKey instanceof ECPublicKey) return defaultPublicKey;
            return null;
        }
        for (Key k : unnamedJwkKeys) {
            if (k instanceof PublicKey pk) {
                if (alg.startsWith("RS") && pk instanceof RSAPublicKey) return pk;
                if (alg.startsWith("ES") && pk instanceof ECPublicKey) return pk;
            }
        }
        if (kid == null || kid.isBlank()) {
            for (Key k : jwkKeysByKid.values()) {
                if (k instanceof PublicKey pk) {
                    if (alg.startsWith("RS") && pk instanceof RSAPublicKey) return pk;
                    if (alg.startsWith("ES") && pk instanceof ECPublicKey) return pk;
                }
            }
        }
        return null;
    }

    private void validateStandardClaims(Map<String, Object> claims) {
        long now = Instant.now().getEpochSecond();

        Object rawExp = claims.get("exp");
        if (rawExp != null) {
            Long exp = requireLongClaim(rawExp, "exp");
            if (now - DEFAULT_CLOCK_SKEW_SECONDS > exp) {
                throw new SecurityException("JWT token expired");
            }
        }
        Object rawNbf = claims.get("nbf");
        if (rawNbf != null) {
            Long nbf = requireLongClaim(rawNbf, "nbf");
            if (now + DEFAULT_CLOCK_SKEW_SECONDS < nbf) {
                throw new SecurityException("JWT token not yet valid");
            }
        }
        if (expectedIssuer != null) {
            String iss = stringClaim(claims.get("iss"));
            if (!expectedIssuer.equals(iss)) {
                throw new SecurityException("JWT issuer mismatch");
            }
        }
        if (expectedAudience != null) {
            if (!matchesAudience(claims.get("aud"), expectedAudience)) {
                throw new SecurityException("JWT audience mismatch");
            }
        }
    }

    private static boolean matchesAudience(Object audClaim, String expected) {
        return switch (audClaim) {
            case String s -> expected.equals(s);
            case Collection<?> col -> col.stream().anyMatch(v -> expected.equals(String.valueOf(v)));
            case null, default -> false;
        };
    }

    private static IamPrincipal buildPrincipal(Map<String, Object> claims) {
        String subject = stringClaim(claims.get("sub"));
        if (subject == null) {
            subject = stringClaim(claims.get("client_id"));
        }
        if (subject == null) {
            subject = stringClaim(claims.get("email"));
        }

        Set<String> roles = new LinkedHashSet<>();
        extractStrings(claims.get("roles"), roles);
        extractStrings(claims.get("role"), roles);
        if (claims.get("realm_access") instanceof Map<?, ?> realmMap) {
            extractStrings(realmMap.get("roles"), roles);
        }

        Set<String> scopes = new LinkedHashSet<>();
        extractSpaceOrArrayStrings(claims.get("scope"), scopes);
        extractSpaceOrArrayStrings(claims.get("scp"), scopes);

        Set<String> permissions = new LinkedHashSet<>();
        extractStrings(claims.get("permissions"), permissions);

        boolean admin = Boolean.TRUE.equals(claims.get("admin"))
                || roles.stream().anyMatch(r -> "admin".equalsIgnoreCase(r) || "site-admin".equalsIgnoreCase(r) || "cell-admin".equalsIgnoreCase(r))
                || permissions.contains("*");

        return new IamPrincipal(subject, roles, scopes, permissions, claims, true, admin);
    }

    private static void extractStrings(Object raw, Set<String> out) {
        switch (raw) {
            case Collection<?> col -> {
                for (Object item : col) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        out.add(String.valueOf(item).trim());
                    }
                }
            }
            case String s -> {
                for (String part : s.split("[,\\s]+")) {
                    if (!part.isBlank()) {
                        out.add(part.trim());
                    }
                }
            }
            case null, default -> {
            }
        }
    }

    private static void extractSpaceOrArrayStrings(Object raw, Set<String> out) {
        switch (raw) {
            case Collection<?> col -> extractStrings(col, out);
            case String s -> {
                for (String part : s.split("\\s+")) {
                    if (!part.isBlank()) {
                        out.add(part.trim());
                    }
                }
            }
            case null, default -> {
            }
        }
    }

    private static String stringClaim(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    private static Long requireLongClaim(Object raw, String name) {
        if (raw instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                throw new SecurityException("Malformed JWT '" + name + "' claim");
            }
            return n.longValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException e) {
                throw new SecurityException("Malformed JWT '" + name + "' claim", e);
            }
        }
        throw new SecurityException("Malformed JWT '" + name + "' claim");
    }

    public static PublicKey parsePublicKeyPem(String pem) {
        try {
            String stripped = pem
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s+", "");
            byte[] der = Base64.getDecoder().decode(stripped);
            X509EncodedKeySpec spec = new X509EncodedKeySpec(der);
            try {
                return KeyFactory.getInstance("RSA").generatePublic(spec);
            } catch (Exception ignored) {
                return KeyFactory.getInstance("EC").generatePublic(spec);
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid PEM public key: " + e.getMessage(), e);
        }
    }

    private static void loadJwks(String jwksJson, Map<String, Key> byKid, List<Key> unnamed) {
        try {
            JsonNode root = JsonSupport.MAPPER.readTree(jwksJson);
            JsonNode keysNode = root.has("keys") ? root.get("keys") : root;
            if (!keysNode.isArray()) {
                return;
            }
            for (JsonNode jwk : keysNode) {
                String use = jwk.has("use") && !jwk.get("use").isNull() ? jwk.get("use").asText("") : "";
                if (!use.isBlank() && !"sig".equalsIgnoreCase(use)) {
                    continue;
                }
                String kty = jwk.path("kty").asText("");
                String kid = jwk.has("kid") && !jwk.get("kid").isNull() ? jwk.get("kid").asText(null) : null;
                Key key = null;
                if ("RSA".equalsIgnoreCase(kty)) {
                    BigInteger n = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path("n").asText()));
                    BigInteger e = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path("e").asText()));
                    key = KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
                } else if ("EC".equalsIgnoreCase(kty)) {
                    String crv = switch (jwk.path("crv").asText("P-256")) {
                        case "P-256" -> "secp256r1";
                        case "P-384" -> "secp384r1";
                        case "P-521" -> "secp521r1";
                        default -> throw new IllegalArgumentException("Unsupported EC curve: " + jwk.path("crv").asText());
                    };
                    AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
                    params.init(new ECGenParameterSpec(crv));
                    ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
                    BigInteger x = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path("x").asText()));
                    BigInteger y = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path("y").asText()));
                    key = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), ecSpec));
                } else if ("oct".equalsIgnoreCase(kty)) {
                    byte[] kBytes = Base64.getUrlDecoder().decode(jwk.path("k").asText());
                    key = new SecretKeySpec(kBytes, "HmacSHA256");
                }
                if (key != null) {
                    if (kid != null && !kid.isBlank()) {
                        byKid.put(kid, key);
                    } else {
                        unnamed.add(key);
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid JWKS JSON: " + e.getMessage(), e);
        }
    }

    /**
     * Converts JWS IEEE P1363 raw (r || s) ECDSA signatures to ASN.1 DER format expected by JCA.
     */
    private static byte[] toDerSignatureIfNeeded(byte[] sig, String alg) {
        int expectedPartLen = switch (alg) {
            case "ES256" -> 32;
            case "ES384" -> 48;
            case "ES512" -> 66;
            default -> -1;
        };
        if (expectedPartLen <= 0 || sig.length != expectedPartLen * 2) {
            return sig;
        }
        byte[] r = trimAndPadPositive(sig, 0, expectedPartLen);
        byte[] s = trimAndPadPositive(sig, expectedPartLen, expectedPartLen);
        int totalLen = 2 + r.length + 2 + s.length;
        int offset = totalLen >= 128 ? 3 : 2;
        byte[] der = new byte[offset + totalLen];
        der[0] = 0x30;
        if (totalLen >= 128) {
            der[1] = (byte) 0x81;
            der[2] = (byte) totalLen;
        } else {
            der[1] = (byte) totalLen;
        }
        int pos = offset;
        der[pos++] = 0x02;
        der[pos++] = (byte) r.length;
        System.arraycopy(r, 0, der, pos, r.length);
        pos += r.length;
        der[pos++] = 0x02;
        der[pos++] = (byte) s.length;
        System.arraycopy(s, 0, der, pos, s.length);
        return der;
    }

    private static byte[] trimAndPadPositive(byte[] src, int start, int len) {
        int i = start;
        int end = start + len;
        while (i < end - 1 && src[i] == 0) {
            i++;
        }
        boolean needZero = (src[i] & 0x80) != 0;
        int outLen = (end - i) + (needZero ? 1 : 0);
        byte[] out = new byte[outLen];
        if (needZero) {
            out[0] = 0;
            System.arraycopy(src, i, out, 1, end - i);
        } else {
            System.arraycopy(src, i, out, 0, end - i);
        }
        return out;
    }

    // ==================== Signing Helpers (HS256 / RS256) ====================

    public static String signHs256(String secret, Map<String, Object> claims) {
        return signHs256(secret, claims, null);
    }

    public static String signHs256(String secret, Map<String, Object> claims, String kid) {
        try {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("alg", "HS256");
            header.put("typ", "JWT");
            if (kid != null && !kid.isBlank()) {
                header.put("kid", kid);
            }
            String h = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(JsonSupport.MAPPER.writeValueAsBytes(header));
            String p = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(JsonSupport.MAPPER.writeValueAsBytes(claims));
            byte[] input = (h + "." + p).getBytes(StandardCharsets.US_ASCII);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String s = Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(input));
            return h + "." + p + "." + s;
        } catch (Exception e) {
            throw new IllegalStateException("Failed signing HS256 JWT: " + e.getMessage(), e);
        }
    }

    public static String signRs256(PrivateKey privateKey, Map<String, Object> claims, String kid) {
        try {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("alg", "RS256");
            header.put("typ", "JWT");
            if (kid != null && !kid.isBlank()) {
                header.put("kid", kid);
            }
            String h = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(JsonSupport.MAPPER.writeValueAsBytes(header));
            String p = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(JsonSupport.MAPPER.writeValueAsBytes(claims));
            byte[] input = (h + "." + p).getBytes(StandardCharsets.US_ASCII);
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(privateKey);
            sig.update(input);
            String s = Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
            return h + "." + p + "." + s;
        } catch (Exception e) {
            throw new IllegalStateException("Failed signing RS256 JWT: " + e.getMessage(), e);
        }
    }
}
