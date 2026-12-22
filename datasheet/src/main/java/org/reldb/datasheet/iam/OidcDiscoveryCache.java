package org.reldb.datasheet.iam;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.util.UrlPathSupport;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fetches and caches OIDC Discovery documents ({@code /.well-known/openid-configuration})
 * and remote JWKS JSON sets with rate-limited refresh on {@code kid} miss and optional
 * offline disk cache fallback.
 */
@Slf4j
public class OidcDiscoveryCache implements AutoCloseable {

    private static final long DISCOVERY_TTL_MS = 60L * 60L * 1000L; // 1 hour
    private static final long JWKS_TTL_MS = 15L * 60L * 1000L;      // 15 minutes
    private static final long JWKS_MIN_REFRESH_GAP_MS = 30L * 1000L; // 30 seconds

    public record DiscoveryMetadata(
            String issuer,
            String authorizationEndpoint,
            String tokenEndpoint,
            String userinfoEndpoint,
            String jwksUri,
            String endSessionEndpoint,
            long fetchedAt) {

        boolean isExpired(long now) {
            return now - fetchedAt > DISCOVERY_TTL_MS;
        }
    }

    private record CachedJwks(String json, long fetchedAt) {
        boolean isExpired(long now) {
            return now - fetchedAt > JWKS_TTL_MS;
        }
    }

    private final Path jwksCacheDir;
    private final boolean allowPrivateIdpUrls;
    private final HttpClient httpClient;
    private final Map<String, DiscoveryMetadata> discoveryCache = new ConcurrentHashMap<>();
    private final Map<String, CachedJwks> jwksCache = new ConcurrentHashMap<>();
    private final Map<String, Long> lastJwksAttempt = new ConcurrentHashMap<>();

    public OidcDiscoveryCache(Path dataDir, boolean allowPrivateIdpUrls) {
        this.jwksCacheDir = dataDir.toAbsolutePath().normalize().resolve("jwks-cache");
        this.allowPrivateIdpUrls = allowPrivateIdpUrls;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public DiscoveryMetadata resolveMetadata(IdentityProviderConfig provider) {
        return resolveMetadata(provider, false);
    }

    public DiscoveryMetadata resolveMetadata(IdentityProviderConfig provider, boolean forceRefresh) {
        if (provider == null) {
            throw new IllegalArgumentException("Provider must not be null");
        }
        String issuer = provider.issuerUrl();
        long now = System.currentTimeMillis();
        if (issuer != null && !issuer.isBlank() && !forceRefresh) {
            DiscoveryMetadata cached = discoveryCache.get(provider.id());
            if (cached != null && !cached.isExpired(now) && sameIssuer(cached.issuer(), issuer)) {
                return mergeExplicit(cached, provider);
            }
        }
        if (issuer != null && !issuer.isBlank() && provider.providerType() == IdentityProviderConfig.ProviderType.OIDC) {
            String trimmed = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
            String discoveryUrl = trimmed + "/.well-known/openid-configuration";
            try {
                DiscoveryMetadata fetched = fetchDiscovery(discoveryUrl, now);
                discoveryCache.put(provider.id(), fetched);
                return mergeExplicit(fetched, provider);
            } catch (Exception e) {
                log.debug("OIDC discovery failed for provider '{}' ({}): {}", provider.id(), discoveryUrl, e.getMessage());
                DiscoveryMetadata stale = discoveryCache.get(provider.id());
                if (stale != null) {
                    return mergeExplicit(stale, provider);
                }
                if (provider.authorizationUrl() == null && provider.jwksUri() == null) {
                    throw new IllegalStateException("OIDC discovery failed for '" + provider.id() + "': " + e.getMessage(), e);
                }
            }
        }
        return new DiscoveryMetadata(
                provider.issuerUrl(),
                provider.authorizationUrl(),
                provider.tokenUrl(),
                provider.userinfoUrl(),
                provider.jwksUri(),
                provider.endSessionUrl(),
                now);
    }

    public String getJwksJson(IdentityProviderConfig provider, boolean forceRefresh) {
        long now = System.currentTimeMillis();
        CachedJwks cached = jwksCache.get(provider.id());
        if (!forceRefresh && cached != null && !cached.isExpired(now)) {
            return cached.json();
        }
        Long lastAttempt = lastJwksAttempt.get(provider.id());
        if (forceRefresh && lastAttempt != null && now - lastAttempt < JWKS_MIN_REFRESH_GAP_MS && cached != null) {
            return cached.json();
        }

        DiscoveryMetadata meta = resolveMetadata(provider, false);
        String jwksUri = meta.jwksUri();
        if (jwksUri == null || jwksUri.isBlank()) {
            return readDiskJwks(provider.id());
        }
        lastJwksAttempt.put(provider.id(), now);
        try {
            URI uri = UrlPathSupport.assertSafeOutboundUrl(jwksUri, !allowPrivateIdpUrls);
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(8))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && resp.body() != null && !resp.body().isBlank()) {
                String body = resp.body();
                jwksCache.put(provider.id(), new CachedJwks(body, now));
                writeDiskJwks(provider.id(), body);
                return body;
            }
            log.warn("JWKS fetch returned HTTP {} for provider '{}'", resp.statusCode(), provider.id());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("JWKS fetch failed for provider '{}' ({}): {}", provider.id(), jwksUri, e.getMessage());
        }
        if (cached != null) {
            return cached.json();
        }
        return readDiskJwks(provider.id());
    }

    public void evict(String providerId) {
        if (providerId != null) {
            discoveryCache.remove(providerId);
            jwksCache.remove(providerId);
            lastJwksAttempt.remove(providerId);
        }
    }

    private DiscoveryMetadata fetchDiscovery(String discoveryUrl, long now) throws Exception {
        URI uri = UrlPathSupport.assertSafeOutboundUrl(discoveryUrl, !allowPrivateIdpUrls);
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(8))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + resp.statusCode() + " from " + discoveryUrl);
        }
        JsonNode node = JsonSupport.MAPPER.readTree(resp.body());
        return new DiscoveryMetadata(
                textOrNull(node, "issuer"),
                textOrNull(node, "authorization_endpoint"),
                textOrNull(node, "token_endpoint"),
                textOrNull(node, "userinfo_endpoint"),
                textOrNull(node, "jwks_uri"),
                textOrNull(node, "end_session_endpoint"),
                now);
    }

    private static DiscoveryMetadata mergeExplicit(DiscoveryMetadata discovered, IdentityProviderConfig p) {
        return new DiscoveryMetadata(
                firstNonBlank(p.issuerUrl(), discovered.issuer()),
                firstNonBlank(p.authorizationUrl(), discovered.authorizationEndpoint()),
                firstNonBlank(p.tokenUrl(), discovered.tokenEndpoint()),
                firstNonBlank(p.userinfoUrl(), discovered.userinfoEndpoint()),
                firstNonBlank(p.jwksUri(), discovered.jwksUri()),
                firstNonBlank(p.endSessionUrl(), discovered.endSessionEndpoint()),
                discovered.fetchedAt());
    }

    private void writeDiskJwks(String providerId, String json) {
        try {
            Files.createDirectories(jwksCacheDir);
            Files.writeString(jwksCacheDir.resolve(safeFileName(providerId) + ".json"), json, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private String readDiskJwks(String providerId) {
        try {
            Path f = jwksCacheDir.resolve(safeFileName(providerId) + ".json");
            if (Files.isRegularFile(f)) {
                return Files.readString(f, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String safeFileName(String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]+", "_");
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        String s = node.get(field).asText("").trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String preferred, String fallback) {
        return (preferred != null && !preferred.isBlank()) ? preferred : fallback;
    }

    private static boolean sameIssuer(String a, String b) {
        if (a == null || b == null) return false;
        String na = a.endsWith("/") ? a.substring(0, a.length() - 1) : a;
        String nb = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
        return na.equals(nb);
    }

    @Override
    public void close() {
        httpClient.close();
    }
}
