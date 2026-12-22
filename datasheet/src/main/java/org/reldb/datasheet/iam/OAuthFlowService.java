package org.reldb.datasheet.iam;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.util.UrlPathSupport;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side Backend-for-Frontend (BFF) OAuth 2.0 / OIDC Authorization Code + PKCE flow handler.
 * Supports Keycloak, Google, Microsoft Entra ID, generic OIDC providers, and non-OIDC OAuth 2.0
 * providers (including Facebook Graph API with {@code appsecret_proof}).
 */
@Slf4j
public class OAuthFlowService implements AutoCloseable {

    private static final long STATE_TTL_MS = 10L * 60L * 1000L; // 10 minutes
    private static final int MAX_PENDING_STATES = 10_000;

    private record PendingAuthState(
            String state,
            String cookieHash,
            String providerId,
            String codeVerifier,
            String nonce,
            String callbackUrl,
            String returnTo,
            long createdAt) {
    }

    public record LoginStartResult(String authorizationUrl, String stateCookieValue) {
    }

    public record CallbackResult(
            String sessionToken,
            IamUser user,
            String providerId,
            String returnTo,
            long expiresAt) {
    }

    public record LogoutResult(String endSessionUrl) {
    }

    private final IamRepository repository;
    private final OidcDiscoveryCache discoveryCache;
    private final MultiIssuerJwtVerifier jwtVerifier;
    private final IamStorageConfig storageConfig;
    private final HttpClient httpClient;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, PendingAuthState> pendingStates = new ConcurrentHashMap<>();

    public OAuthFlowService(
            IamRepository repository,
            OidcDiscoveryCache discoveryCache,
            MultiIssuerJwtVerifier jwtVerifier,
            IamStorageConfig storageConfig) {
        this.repository = repository;
        this.discoveryCache = discoveryCache;
        this.jwtVerifier = jwtVerifier;
        this.storageConfig = storageConfig == null ? IamStorageConfig.defaults() : storageConfig;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public LoginStartResult startLogin(String providerId, String callbackUrl, String returnTo) {
        IdentityProviderConfig provider = repository.findProvider(providerId)
                .filter(IdentityProviderConfig::enabled)
                .orElseThrow(() -> new IllegalArgumentException("Unknown or disabled identity provider: " + providerId));
        if (provider.providerType() == IdentityProviderConfig.ProviderType.LOCAL_JWT) {
            throw new IllegalArgumentException("Provider '" + providerId + "' uses Bearer JWT authentication, not browser login");
        }
        OidcDiscoveryCache.DiscoveryMetadata meta = discoveryCache.resolveMetadata(provider);
        String authEndpoint = meta.authorizationEndpoint();
        if (authEndpoint == null || authEndpoint.isBlank()) {
            throw new IllegalStateException("Provider '" + providerId + "' is missing authorization endpoint");
        }
        if (provider.clientId() == null || provider.clientId().isBlank()) {
            throw new IllegalStateException("Provider '" + providerId + "' is missing clientId");
        }

        pruneExpiredStates();
        String state = randomUrlToken(24);
        String cookieVal = randomUrlToken(24);
        String verifier = randomUrlToken(32);
        String challenge = pkceS256(verifier);
        String nonce = randomUrlToken(18);
        String safeReturn = sanitizeReturnTo(returnTo);

        pendingStates.put(state, new PendingAuthState(
                state, sha256Hex(cookieVal), provider.id(), verifier, nonce,
                callbackUrl, safeReturn, System.currentTimeMillis()));

        StringBuilder url = new StringBuilder(authEndpoint)
                .append(authEndpoint.contains("?") ? "&" : "?")
                .append("response_type=code")
                .append("&client_id=").append(enc(provider.clientId()))
                .append("&redirect_uri=").append(enc(callbackUrl))
                .append("&scope=").append(enc(provider.scopes()))
                .append("&state=").append(enc(state));

        if (provider.providerType() == IdentityProviderConfig.ProviderType.OIDC) {
            url.append("&nonce=").append(enc(nonce))
                    .append("&code_challenge=").append(enc(challenge))
                    .append("&code_challenge_method=S256");
        } else if (Boolean.TRUE.equals(provider.extraConfig().get("usePkce"))) {
            url.append("&code_challenge=").append(enc(challenge))
                    .append("&code_challenge_method=S256");
        }
        return new LoginStartResult(url.toString(), cookieVal);
    }

    public CallbackResult handleCallback(
            String providerId,
            String code,
            String state,
            String stateCookieValue,
            String callbackUrl,
            String clientIp,
            String userAgent) {
        if (code == null || code.isBlank() || state == null || state.isBlank()) {
            throw new SecurityException("Missing OAuth callback 'code' or 'state'");
        }
        PendingAuthState pending = pendingStates.remove(state);
        long now = System.currentTimeMillis();
        if (pending == null || now - pending.createdAt() > STATE_TTL_MS) {
            throw new SecurityException("OAuth login state expired or unknown");
        }
        if (!pending.providerId().equalsIgnoreCase(IdentityProviderConfig.normalizeId(providerId))) {
            throw new SecurityException("OAuth provider mismatch");
        }
        if (stateCookieValue == null || stateCookieValue.isBlank()
                || !MessageDigest.isEqual(
                        pending.cookieHash().getBytes(StandardCharsets.UTF_8),
                        sha256Hex(stateCookieValue).getBytes(StandardCharsets.UTF_8))) {
            throw new SecurityException("OAuth state cookie validation failed");
        }

        IdentityProviderConfig provider = repository.findProvider(pending.providerId())
                .filter(IdentityProviderConfig::enabled)
                .orElseThrow(() -> new SecurityException("Identity provider is disabled or removed"));
        OidcDiscoveryCache.DiscoveryMetadata meta = discoveryCache.resolveMetadata(provider);

        Map<String, Object> tokenResp = exchangeAuthorizationCode(provider, meta, code, pending, callbackUrl);
        String accessToken = asNonBlankString(tokenResp.get("access_token"));
        String idToken = asNonBlankString(tokenResp.get("id_token"));

        Map<String, Object> claims = new LinkedHashMap<>();
        if (provider.providerType() == IdentityProviderConfig.ProviderType.OIDC) {
            if (idToken == null) {
                throw new SecurityException("OIDC token response missing id_token");
            }
            claims.putAll(jwtVerifier.verifyIdTokenForProvider(provider, idToken, pending.nonce()));
            boolean missingProfile = asNonBlankString(MultiIssuerJwtVerifier.resolveNestedClaim(claims, provider.emailClaim())) == null
                    || asNonBlankString(MultiIssuerJwtVerifier.resolveNestedClaim(claims, provider.nameClaim())) == null;
            if (missingProfile && accessToken != null && meta.userinfoEndpoint() != null) {
                try {
                    Map<String, Object> ui = fetchUserInfo(provider, meta.userinfoEndpoint(), accessToken);
                    ui.forEach(claims::putIfAbsent);
                } catch (Exception e) {
                    log.debug("OIDC userinfo enrichment failed for '{}': {}", provider.id(), e.getMessage());
                }
            }
        } else {
            if (accessToken == null) {
                throw new SecurityException("OAuth2 token response missing access_token");
            }
            if (meta.userinfoEndpoint() == null || meta.userinfoEndpoint().isBlank()) {
                throw new IllegalStateException("OAuth2 provider '" + provider.id() + "' is missing userinfoUrl");
            }
            claims.putAll(fetchUserInfo(provider, meta.userinfoEndpoint(), accessToken));
        }

        String externalSub = asNonBlankString(MultiIssuerJwtVerifier.resolveNestedClaim(claims, provider.subjectClaim()));
        if (externalSub == null) {
            throw new SecurityException("Identity provider response missing subject claim '" + provider.subjectClaim() + "'");
        }
        String email = asNonBlankString(MultiIssuerJwtVerifier.resolveNestedClaim(claims, provider.emailClaim()));
        if (email != null) {
            email = email.toLowerCase(Locale.ROOT);
        }
        boolean emailVerified = Boolean.TRUE.equals(claims.get("email_verified"))
                || "true".equalsIgnoreCase(String.valueOf(claims.get("email_verified")));
        String displayName = asNonBlankString(MultiIssuerJwtVerifier.resolveNestedClaim(claims, provider.nameClaim()));
        if (displayName == null) {
            displayName = email != null ? email : externalSub;
        }
        String username = asNonBlankString(claims.get("preferred_username"));
        if (username == null) {
            username = email != null ? email : externalSub;
        }

        enforceAllowedDomains(provider, email);

        boolean isBootstrapAdmin = matchesBootstrapAdmin(provider.id(), externalSub, email);
        IamUser user = resolveOrProvisionUser(
                provider, externalSub, username, displayName, email, emailVerified, claims, isBootstrapAdmin, now);

        Set<String> mappedRoles = MultiIssuerJwtVerifier.extractMappedRoles(provider, claims);
        repository.replaceIdpSyncedRoles(user.id(), provider.id(), mappedRoles);
        if (isBootstrapAdmin) {
            repository.assignUserRole(user.id(), IamRepository.CELL_ADMIN_ROLE_ID,
                    IamUserRole.SOURCE_LOCAL, "bootstrap", null);
            if (user.status() != IamUser.Status.ACTIVE) {
                user = repository.updateUser(user.id(), null, null, null, IamUser.Status.ACTIVE).orElse(user);
            }
        }

        if (user.status() == IamUser.Status.PENDING) {
            repository.recordAuditSync(new IamAuditEvent(null, now, user.id(), user.displayName(),
                    "LOGIN_PENDING", "PROVIDER", provider.id(), "login", "PENDING_APPROVAL",
                    Map.of("email", email == null ? "" : email), clientIp));
            throw new SecurityException("Your account is awaiting administrator approval.");
        }
        if (user.status() != IamUser.Status.ACTIVE) {
            repository.recordAuditSync(new IamAuditEvent(null, now, user.id(), user.displayName(),
                    "LOGIN_DENIED", "PROVIDER", provider.id(), "login", "DENIED",
                    Map.of("status", user.status().name()), clientIp));
            throw new SecurityException("Your account is currently " + user.status().name().toLowerCase(Locale.ROOT) + ".");
        }

        repository.updateUserLastLogin(user.id(), provider.id(), externalSub, now);

        String sessionToken = randomUrlToken(32);
        long expiresAt = now + (storageConfig.sessionTtlSeconds() * 1000L);
        long idleExpiresAt = now + (storageConfig.sessionIdleTtlSeconds() * 1000L);
        repository.createSession(new IamSession(
                sha256Hex(sessionToken), user.id(), provider.id(), idToken,
                now, now, expiresAt, idleExpiresAt, null, clientIp, userAgent));

        repository.recordAuditSync(new IamAuditEvent(null, now, user.id(), user.displayName(),
                "LOGIN", "PROVIDER", provider.id(), "login", "OK",
                Map.of("email", email == null ? "" : email, "rolesSynced", mappedRoles.size()), clientIp));

        return new CallbackResult(sessionToken, user, provider.id(), pending.returnTo(), expiresAt);
    }

    public LogoutResult logout(String rawSessionToken, String postLogoutRedirectUri, String actorIp) {
        if (rawSessionToken == null || rawSessionToken.isBlank()) {
            return new LogoutResult(null);
        }
        String hash = sha256Hex(rawSessionToken.trim());
        Optional<IamSession> sessOpt = repository.findSession(hash);
        repository.revokeSession(hash);
        String endSessionUrl = null;
        if (sessOpt.isPresent()) {
            IamSession sess = sessOpt.get();
            repository.recordAuditSync(new IamAuditEvent(null, System.currentTimeMillis(), sess.userId(),
                    sess.userId(), "LOGOUT", "PROVIDER", sess.providerId(), "logout", "OK", Map.of(), actorIp));
            if (sess.providerId() != null) {
                Optional<IdentityProviderConfig> pOpt = repository.findProvider(sess.providerId());
                if (pOpt.isPresent()) {
                    OidcDiscoveryCache.DiscoveryMetadata meta = discoveryCache.resolveMetadata(pOpt.get());
                    if (meta.endSessionEndpoint() != null && !meta.endSessionEndpoint().isBlank()) {
                        StringBuilder sb = new StringBuilder(meta.endSessionEndpoint());
                        boolean hasQ = sb.indexOf("?") >= 0;
                        if (sess.idTokenHint() != null && !sess.idTokenHint().isBlank()) {
                            sb.append(hasQ ? "&" : "?").append("id_token_hint=").append(enc(sess.idTokenHint()));
                            hasQ = true;
                        }
                        if (postLogoutRedirectUri != null && !postLogoutRedirectUri.isBlank()) {
                            sb.append(hasQ ? "&" : "?").append("post_logout_redirect_uri=").append(enc(postLogoutRedirectUri));
                        }
                        endSessionUrl = sb.toString();
                    }
                }
            }
        }
        return new LogoutResult(endSessionUrl);
    }

    private IamUser resolveOrProvisionUser(
            IdentityProviderConfig provider,
            String externalSub,
            String username,
            String displayName,
            String email,
            boolean emailVerified,
            Map<String, Object> claims,
            boolean isBootstrapAdmin,
            long now) {
        Optional<IamUserIdentity> existingIdentity = repository.findIdentity(provider.id(), externalSub);
        if (existingIdentity.isPresent()) {
            IamUser user = repository.findUserById(existingIdentity.get().userId())
                    .orElseThrow(() -> new SecurityException("Linked IAM user no longer exists"));
            repository.linkIdentity(new IamUserIdentity(
                    provider.id(), externalSub, user.id(), email, emailVerified,
                    compactProfile(claims), existingIdentity.get().createdAt(), now));
            return user;
        }

        // Only auto-link by email when the provider is explicitly trusted AND verified the email.
        if (email != null && emailVerified && provider.trustedEmailAuthority()) {
            Optional<IamUser> byEmail = repository.findUserByEmail(email);
            if (byEmail.isPresent()) {
                IamUser user = byEmail.get();
                repository.linkIdentity(new IamUserIdentity(
                        provider.id(), externalSub, user.id(), email, true,
                        compactProfile(claims), now, now));
                return user;
            }
        }

        IamUser.Status initialStatus;
        if (isBootstrapAdmin) {
            initialStatus = IamUser.Status.ACTIVE;
        } else {
            initialStatus = switch (provider.provisioningMode()) {
                case INVITE_ONLY -> throw new SecurityException(
                        "Account is not provisioned on this server. Contact an administrator.");
                case APPROVAL_REQUIRED -> IamUser.Status.PENDING;
                case JIT_ACTIVE -> IamUser.Status.ACTIVE;
            };
        }

        IamUser created = repository.createUser(null, username, displayName, email, initialStatus);
        repository.linkIdentity(new IamUserIdentity(
                provider.id(), externalSub, created.id(), email, emailVerified,
                compactProfile(claims), now, now));
        if (initialStatus == IamUser.Status.ACTIVE && provider.defaultRoles() != null) {
            for (String roleName : provider.defaultRoles()) {
                if (roleName != null && !roleName.isBlank()) {
                    IamRole role = repository.ensureRole(roleName, "Default role for provider " + provider.id());
                    repository.assignUserRole(created.id(), role.id(),
                            IamUserRole.SOURCE_LOCAL, "provider-default:" + provider.id(), null);
                }
            }
        }
        return created;
    }

    private Map<String, Object> exchangeAuthorizationCode(
            IdentityProviderConfig provider,
            OidcDiscoveryCache.DiscoveryMetadata meta,
            String code,
            PendingAuthState pending,
            String callbackUrl) {
        String tokenEndpoint = meta.tokenEndpoint();
        if (tokenEndpoint == null || tokenEndpoint.isBlank()) {
            throw new IllegalStateException("Provider '" + provider.id() + "' is missing token endpoint");
        }
        URI uri = UrlPathSupport.assertSafeOutboundUrl(tokenEndpoint, !storageConfig.allowPrivateIdpUrls());
        StringBuilder form = new StringBuilder()
                .append("grant_type=authorization_code")
                .append("&code=").append(enc(code))
                .append("&redirect_uri=").append(enc(callbackUrl))
                .append("&client_id=").append(enc(provider.clientId()));
        if (provider.hasClientSecret()) {
            form.append("&client_secret=").append(enc(provider.clientSecret()));
        }
        if (provider.providerType() == IdentityProviderConfig.ProviderType.OIDC
                || Boolean.TRUE.equals(provider.extraConfig().get("usePkce"))) {
            form.append("&code_verifier=").append(enc(pending.codeVerifier()));
        }

        try {
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new SecurityException("Token exchange failed (HTTP " + resp.statusCode() + ")");
            }
            return JsonSupport.MAPPER.readValue(resp.body(), new TypeReference<>() {});
        } catch (SecurityException se) {
            throw se;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Token exchange interrupted", e);
        } catch (Exception e) {
            throw new IllegalStateException("Token exchange failed: " + e.getMessage(), e);
        }
    }

    private Map<String, Object> fetchUserInfo(
            IdentityProviderConfig provider,
            String userinfoUrl,
            String accessToken) {
        String effectiveUrl = userinfoUrl;
        if (effectiveUrl.toLowerCase(Locale.ROOT).contains("graph.facebook.com") && provider.hasClientSecret()) {
            String proof = hmacSha256Hex(accessToken, provider.clientSecret());
            effectiveUrl = effectiveUrl + (effectiveUrl.contains("?") ? "&" : "?") + "appsecret_proof=" + proof;
        }
        URI uri = UrlPathSupport.assertSafeOutboundUrl(effectiveUrl, !storageConfig.allowPrivateIdpUrls());
        try {
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new SecurityException("UserInfo request failed (HTTP " + resp.statusCode() + ")");
            }
            return JsonSupport.MAPPER.readValue(resp.body(), new TypeReference<>() {});
        } catch (SecurityException se) {
            throw se;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("UserInfo request interrupted", e);
        } catch (Exception e) {
            throw new IllegalStateException("UserInfo request failed: " + e.getMessage(), e);
        }
    }

    private void enforceAllowedDomains(IdentityProviderConfig provider, String email) {
        if (provider.allowedDomains() == null || provider.allowedDomains().isEmpty()) {
            return;
        }
        if (email == null || !email.contains("@")) {
            throw new SecurityException("Provider '" + provider.id() + "' requires an email in an allowed domain");
        }
        String domain = email.substring(email.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
        if (!provider.allowedDomains().contains(domain)) {
            throw new SecurityException("Email domain '" + domain + "' is not permitted for provider '" + provider.id() + "'");
        }
    }

    public boolean matchesBootstrapAdmin(String providerId, String externalSub, String email) {
        String configured = storageConfig.bootstrapAdmin();
        if (configured == null || configured.isBlank()) {
            return false;
        }
        String composite = (providerId == null ? "" : providerId) + ":" + (externalSub == null ? "" : externalSub);
        for (String candidate : configured.split(",")) {
            String c = candidate.trim();
            if (c.isEmpty()) continue;
            if (c.equalsIgnoreCase(email)) return true;
            if (c.equals(externalSub)) return true;
            if (c.equalsIgnoreCase(composite)) return true;
        }
        return false;
    }

    private static Map<String, Object> compactProfile(Map<String, Object> claims) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : new String[]{"sub", "id", "email", "email_verified", "name", "preferred_username", "picture"}) {
            if (claims.containsKey(key) && claims.get(key) != null) {
                out.put(key, claims.get(key));
            }
        }
        return out;
    }

    private static String sanitizeReturnTo(String raw) {
        if (raw == null || raw.isBlank()) {
            return "/";
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("/") || trimmed.startsWith("//") || trimmed.contains("\r") || trimmed.contains("\n")) {
            return "/";
        }
        return trimmed;
    }

    private void pruneExpiredStates() {
        long cutoff = System.currentTimeMillis() - STATE_TTL_MS;
        pendingStates.entrySet().removeIf(e -> e.getValue().createdAt() < cutoff);
        if (pendingStates.size() > MAX_PENDING_STATES) {
            pendingStates.clear();
        }
    }

    public static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hmacSha256Hex(String value, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String randomUrlToken(int byteCount) {
        byte[] bytes = new byte[byteCount];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String pkceS256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String enc(String raw) {
        return URLEncoder.encode(raw == null ? "" : raw, StandardCharsets.UTF_8);
    }

    private static String asNonBlankString(Object raw) {
        if (raw == null) return null;
        String s = String.valueOf(raw).trim();
        return s.isEmpty() ? null : s;
    }

    @Override
    public void close() {
        httpClient.close();
    }
}
