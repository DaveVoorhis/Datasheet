package org.reldb.datasheet.api.routes;

import io.vertx.core.http.Cookie;
import io.vertx.core.http.CookieSameSite;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.iam.IdentityProviderConfig;
import org.reldb.datasheet.iam.OAuthFlowService;
import org.reldb.datasheet.util.UrlPathSupport;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Public browser authentication routes implementing the Backend-for-Frontend (BFF)
 * OAuth 2.0 / OIDC Authorization Code + PKCE flow and OAuth Protected Resource metadata.
 */
@RequiredArgsConstructor
public class AuthRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/auth/providers").blockingHandler(this::handleListPublicProviders, false);
        router.get("/api/v1/auth/login/:providerId").blockingHandler(this::handleLoginStart, false);
        router.get("/api/v1/auth/callback/:providerId").blockingHandler(this::handleCallback, false);
        router.post("/api/v1/auth/logout").blockingHandler(this::handleLogout, false);
        router.get("/.well-known/oauth-protected-resource").blockingHandler(this::handleProtectedResourceMetadata, false);
        router.get("/.well-known/oauth-protected-resource/mcp").blockingHandler(this::handleProtectedResourceMetadata, false);
        router.get("/.well-known/oauth-protected-resource/datasheets/:dsId/mcp").blockingHandler(this::handleProtectedResourceMetadata, false);
    }

    private void handleListPublicProviders(RoutingContext ctx) {
        List<Map<String, Object>> list = s.iamService.getRepository().listProviders().stream()
                .filter(IdentityProviderConfig::enabled)
                .filter(p -> p.providerType() != IdentityProviderConfig.ProviderType.LOCAL_JWT)
                .map(IdentityProviderConfig::toPublicSummary)
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of(
                "authEnabled", s.iamService.isAuthEnabled(),
                "providers", list));
    }

    private void handleLoginStart(RoutingContext ctx) {
        String providerId = ctx.pathParam("providerId");
        String returnTo = ctx.queryParams().get("returnTo");
        try {
            String callbackUrl = resolvePublicBaseUrl(ctx) + "/api/v1/auth/callback/" + providerId;
            OAuthFlowService.LoginStartResult started =
                    s.iamService.getOauthFlowService().startLogin(providerId, callbackUrl, returnTo);
            boolean secure = callbackUrl.toLowerCase(java.util.Locale.ROOT).startsWith("https://");
            Cookie stateCookie = Cookie.cookie(IamService.OAUTH_STATE_COOKIE_NAME, started.stateCookieValue())
                    .setHttpOnly(true)
                    .setSecure(secure)
                    .setSameSite(CookieSameSite.LAX)
                    .setPath("/api/v1/auth")
                    .setMaxAge(600L);
            ctx.response().addCookie(stateCookie);
            ctx.response()
                    .setStatusCode(302)
                    .putHeader("Location", started.authorizationUrl())
                    .putHeader("Cache-Control", "no-store")
                    .end();
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCallback(RoutingContext ctx) {
        String providerId = ctx.pathParam("providerId");
        String error = ctx.queryParams().get("error");
        if (error != null && !error.isBlank()) {
            String desc = ctx.queryParams().get("error_description");
            redirectWithError(ctx, error + (desc != null && !desc.isBlank() ? ": " + desc : ""));
            return;
        }
        String code = ctx.queryParams().get("code");
        String state = ctx.queryParams().get("state");
        Cookie stateCookie = ctx.request().getCookie(IamService.OAUTH_STATE_COOKIE_NAME);
        String stateCookieVal = stateCookie == null ? null : stateCookie.getValue();
        String callbackUrl = resolvePublicBaseUrl(ctx) + "/api/v1/auth/callback/" + providerId;
        String clientIp = ctx.request().remoteAddress() != null ? ctx.request().remoteAddress().host() : null;
        String userAgent = ctx.request().getHeader("User-Agent");

        // Clear one-time state cookie
        ctx.response().addCookie(Cookie.cookie(IamService.OAUTH_STATE_COOKIE_NAME, "")
                .setHttpOnly(true).setPath("/api/v1/auth").setMaxAge(0L));

        try {
            OAuthFlowService.CallbackResult res = s.iamService.getOauthFlowService().handleCallback(
                    providerId, code, state, stateCookieVal, callbackUrl, clientIp, userAgent);
            s.iamService.reloadSnapshot();
            boolean secure = callbackUrl.toLowerCase(java.util.Locale.ROOT).startsWith("https://");
            long maxAge = Math.max(60L, (res.expiresAt() - System.currentTimeMillis()) / 1000L);
            Cookie sessionCookie = Cookie.cookie(IamService.SESSION_COOKIE_NAME, res.sessionToken())
                    .setHttpOnly(true)
                    .setSecure(secure)
                    .setSameSite(CookieSameSite.LAX)
                    .setPath("/")
                    .setMaxAge(maxAge);
            ctx.response().addCookie(sessionCookie);
            ctx.response()
                    .setStatusCode(302)
                    .putHeader("Location", res.returnTo())
                    .putHeader("Cache-Control", "no-store")
                    .end();
        } catch (SecurityException se) {
            redirectWithError(ctx, se.getMessage());
        } catch (Exception e) {
            redirectWithError(ctx, "Sign-in failed: " + e.getMessage());
        }
    }

    private void handleLogout(RoutingContext ctx) {
        String rawSession = RouterSupport.extractSessionCookie(ctx);
        if (rawSession != null && RouterSupport.isCsrfBlocked(ctx)) {
            JsonSupport.sendError(ctx, 403, "Forbidden: CSRF validation failed for logout request");
            return;
        }
        String postLogout = resolvePublicBaseUrl(ctx) + "/";
        String clientIp = ctx.request().remoteAddress() != null ? ctx.request().remoteAddress().host() : null;
        OAuthFlowService.LogoutResult res = s.iamService.getOauthFlowService().logout(rawSession, postLogout, clientIp);
        ctx.response().addCookie(Cookie.cookie(IamService.SESSION_COOKIE_NAME, "")
                .setHttpOnly(true)
                .setSameSite(CookieSameSite.LAX)
                .setPath("/")
                .setMaxAge(0L));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "signed_out");
        if (res.endSessionUrl() != null) {
            out.put("endSessionUrl", res.endSessionUrl());
        }
        JsonSupport.sendJson(ctx, 200, out);
    }

    private void handleProtectedResourceMetadata(RoutingContext ctx) {
        String baseUrl = resolvePublicBaseUrl(ctx);
        String rawDsId = ctx.pathParam("dsId");
        String resource;
        if (rawDsId != null && !rawDsId.isBlank()) {
            String dsId = java.net.URLDecoder.decode(rawDsId, StandardCharsets.UTF_8);
            resource = baseUrl + "/datasheets/" + UrlPathSupport.encodePathSegment(dsId) + "/mcp";
        } else {
            resource = baseUrl + "/mcp";
        }
        List<String> issuers = s.iamService.getRepository().listProviders().stream()
                .filter(IdentityProviderConfig::enabled)
                .filter(p -> p.providerType() == IdentityProviderConfig.ProviderType.OIDC)
                .map(IdentityProviderConfig::issuerUrl)
                .filter(u -> u != null && !u.isBlank())
                .toList();
        if (issuers.isEmpty()) {
            String jwtIssuer = s.config.jwtIssuer();
            if (jwtIssuer != null && !jwtIssuer.isBlank()) {
                String lower = jwtIssuer.trim().toLowerCase(Locale.ROOT);
                if (lower.startsWith("http://") || lower.startsWith("https://")) {
                    issuers = List.of(jwtIssuer.trim());
                }
            }
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("resource", resource);
        meta.put("authorization_servers", issuers);
        meta.put("scopes_supported", List.of("openid", "profile", "email"));
        meta.put("bearer_methods_supported", List.of("header"));
        JsonSupport.sendJson(ctx, 200, meta);
    }

    private String resolvePublicBaseUrl(RoutingContext ctx) {
        String configured = s.iamService.getStorageConfig().publicBaseUrl();
        if (configured != null && !configured.isBlank()) {
            return configured.endsWith("/") ? configured.substring(0, configured.length() - 1) : configured;
        }
        return s.resolveRequestBaseUrl(ctx);
    }

    private static void redirectWithError(RoutingContext ctx, String message) {
        String enc = URLEncoder.encode(message == null ? "Authentication failed" : message, StandardCharsets.UTF_8);
        ctx.response()
                .setStatusCode(302)
                .putHeader("Location", "/?authError=" + enc)
                .putHeader("Cache-Control", "no-store")
                .end();
    }
}
