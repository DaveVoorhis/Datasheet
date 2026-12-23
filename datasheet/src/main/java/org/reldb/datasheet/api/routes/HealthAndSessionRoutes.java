package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.sdk.SdkVersion;
import java.util.LinkedHashMap;
import java.util.Map;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;

/**
 * Route module for HealthAndSession.
 */
@RequiredArgsConstructor
public class HealthAndSessionRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/health").handler(this::handleHealth);
        router.head("/api/v1/health").handler(this::handleHeartbeat);
        router.get("/api/v1/startup-status").handler(this::handleStartupStatus);
        router.get("/api/v1/startup-events").handler(this::handleStartupEventsReady);
        router.get("/api/v1/version").handler(this::handleVersion);
        router.head("/api/v1/version").handler(this::handleHeartbeat);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/version").handler(this::handleVersion);
        router.head(RouterSupport.DS_PREFIX + "/api/v1/version").handler(this::handleHeartbeat);
        router.get("/api/v1/heartbeat").handler(this::handleHeartbeat);
        router.head("/api/v1/heartbeat").handler(this::handleHeartbeat);
        router.post("/api/v1/frontend/open").handler(this::handleFrontendOpen);
        router.post("/api/v1/frontend/close").handler(this::handleFrontendClose);
        router.get("/api/v1/iam/status").handler(this::handleIamStatus);
    }


    private void handleHealth(RoutingContext ctx) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("cellId", s.config.cellId());
        body.put("version", EngineVersion.versionString());
        body.put("sdkVersion", SdkVersion.versionString());
        JsonSupport.sendJson(ctx, 200, body);
    }

    private void handleStartupStatus(RoutingContext ctx) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ready", true);
        body.put("failed", false);
        body.put("phase", "READY");
        body.put("message", "Ready");
        body.put("progress", 100);
        ctx.response().putHeader("Cache-Control", "no-store");
        JsonSupport.sendJson(ctx, 200, body);
    }

    private void handleStartupEventsReady(RoutingContext ctx) {
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                .putHeader("Cache-Control", "no-cache, no-store")
                .end("data: {\"ready\":true,\"failed\":false,\"phase\":\"READY\",\"message\":\"Ready\",\"progress\":100}\n\n");
    }

    private void handleVersion(RoutingContext ctx) {
        JsonSupport.sendJsonWithEtag(ctx, 200, EngineVersion.toMetadataMap(), "public, max-age=300");
    }

    private void handleHeartbeat(RoutingContext ctx) {
        String clientId = ctx.queryParams().get("clientId");
        if (clientId != null && !clientId.isBlank()) {
            if (s.frontendTracker != null) {
                s.frontendTracker.clientHeartbeat(clientId);
            }
            if (s.rowEditingRegistry != null) {
                s.rowEditingRegistry.touchClient(clientId);
            }
        }
        ctx.response()
                .setStatusCode(204)
                .putHeader("Cache-Control", "no-store")
                .end();
    }

    private void handleFrontendOpen(RoutingContext ctx) {
        if (s.frontendTracker != null) {
            String clientId = extractFrontendClientId(ctx);
            if (clientId != null) {
                s.frontendTracker.clientOpened(clientId);
            }
        }
        ctx.response()
                .setStatusCode(204)
                .putHeader("Cache-Control", "no-store")
                .end();
    }

    private void handleFrontendClose(RoutingContext ctx) {
        String clientId = extractFrontendClientId(ctx);
        if (clientId != null) {
            if (s.frontendTracker != null) {
                s.frontendTracker.clientClosed(clientId);
            }
            if (s.rowEditingRegistry != null) {
                s.rowEditingRegistry.clearClient(clientId);
            }
        }
        ctx.response()
                .setStatusCode(204)
                .putHeader("Cache-Control", "no-store")
                .end();
    }

    private static String extractFrontendClientId(RoutingContext ctx) {
        String queryClientId = ctx.queryParams().get("clientId");
        if (queryClientId != null && !queryClientId.isBlank()) {
            return queryClientId;
        }
        try {
            String rawBody = ctx.body().asString();
            if (rawBody != null && !rawBody.isBlank()) {
                JsonNode node = JsonSupport.MAPPER.readTree(rawBody);
                String bodyClientId = RouterSupport.textOrNull(node, "clientId");
                if (bodyClientId != null && !bodyClientId.isBlank()) {
                    return bodyClientId;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void handleIamStatus(RoutingContext ctx) {
        if (s.iamService == null) {
            JsonSupport.sendJson(ctx, 200, Map.of("authEnabled", false, "authenticated", true));
            return;
        }
        String token = RouterSupport.extractBearerToken(ctx);
        String sessionCookie = RouterSupport.extractSessionCookie(ctx);
        IamPrincipal principal;
        if (token != null || sessionCookie != null) {
            try {
                principal = s.iamService.authenticateRequest(token, sessionCookie);
            } catch (Exception ignored) {
                principal = IamPrincipal.UNAUTHENTICATED;
            }
        } else if (!s.iamService.isAuthEnabled()) {
            principal = IamPrincipal.ANONYMOUS_LOCAL_ADMIN;
        } else {
            principal = IamPrincipal.UNAUTHENTICATED;
        }
        JsonSupport.sendJson(ctx, 200, s.iamService.statusSummary(principal));
    }
}
