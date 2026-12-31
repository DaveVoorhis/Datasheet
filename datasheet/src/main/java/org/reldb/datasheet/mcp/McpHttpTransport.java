package org.reldb.datasheet.mcp;

import io.vertx.core.Context;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.iam.IamContext;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.iam.UnauthorizedException;
import org.reldb.datasheet.util.UrlPathSupport;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Vert.x HTTP transport for the Datasheet MCP Server.
 *
 * <p>Supports both the modern MCP Streamable HTTP transport ({@code POST/GET/DELETE /mcp})
 * and the legacy HTTP+SSE transport ({@code GET /mcp/sse} + {@code POST /mcp/messages}).</p>
 */
@RequiredArgsConstructor
public class McpHttpTransport implements AutoCloseable {

    public static final String HEADER_SESSION_ID = "Mcp-Session-Id";
    private static final int MAX_ACTIVE_SESSIONS = 1_000;
    private static final int MAX_TERMINATED_SESSIONS = 5_000;
    private static final Duration SESSION_TTL = Duration.ofHours(2);

    private record SessionEntry(
            String ownerSubject,
            Instant lastSeen,
            AtomicReference<String> selectedDatasheetId,
            boolean fixedDatasheet,
            AtomicReference<String> clientName) {
    }

    private record LegacyStream(
            HttpServerResponse response,
            Context context,
            String ownerSubject,
            AtomicReference<String> selectedDatasheetId,
            boolean fixedDatasheet,
            AtomicReference<String> clientName) {
    }

    private static String routeDsId(RoutingContext ctx) {
        String raw = ctx.pathParam("dsId");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }

    private final McpServerService mcpService;
    @Setter
    private volatile IamService iamService;
    @Setter
    private volatile String allowedOrigins;
    @Setter
    private volatile Function<RoutingContext, String> baseUrlResolver;

    private final Map<String, SessionEntry> activeSessions = new ConcurrentHashMap<>();
    private final Map<String, Instant> terminatedSessions = new ConcurrentHashMap<>();
    private final Map<String, HttpServerResponse> streamableSseStreams = new ConcurrentHashMap<>();
    private final Map<String, LegacyStream> legacySseStreams = new ConcurrentHashMap<>();

    public void handlePost(RoutingContext ctx) {
        withAuthAndOrigin(ctx, () -> {
            String pinnedDsId = routeDsId(ctx);
            boolean fixed = pinnedDsId != null;
            String sessionId = ctx.request().getHeader(HEADER_SESSION_ID);
            String currentSubject = currentSubjectOrNull();
            SessionEntry existing = null;
            if (sessionId != null && !sessionId.isBlank()) {
                if (terminatedSessions.containsKey(sessionId)) {
                    sendJsonError(ctx, 404, "MCP session terminated");
                    return;
                }
                existing = activeSessions.get(sessionId);
                if (existing != null) {
                    if (isExpired(existing.lastSeen())) {
                        activeSessions.remove(sessionId, existing);
                        sendJsonError(ctx, 404, "MCP session expired");
                        return;
                    }
                    if (isDifferentOwner(existing.ownerSubject(), currentSubject)) {
                        sendJsonError(ctx, 403, "MCP session belongs to another principal");
                        return;
                    }
                    if (fixed && (!existing.fixedDatasheet()
                            || !pinnedDsId.equalsIgnoreCase(existing.selectedDatasheetId().get()))) {
                        sendJsonError(ctx, 403, "MCP session belongs to another datasheet");
                        return;
                    }
                    existing = new SessionEntry(
                            existing.ownerSubject(), Instant.now(), existing.selectedDatasheetId(),
                            existing.fixedDatasheet(), existing.clientName());
                    activeSessions.put(sessionId, existing);
                }
            }

            AtomicReference<String> selectedRef = existing != null
                    ? existing.selectedDatasheetId()
                    : new AtomicReference<>(pinnedDsId);
            AtomicReference<String> clientNameRef = existing != null
                    ? existing.clientName()
                    : new AtomicReference<>();
            boolean effectiveFixed = existing != null ? existing.fixedDatasheet() : fixed;
            McpServerContext.SessionState sessionState = new McpServerContext.SessionState(
                    selectedRef, effectiveFixed, McpServerContext.TransportKind.HTTP, clientNameRef);

            String rawBody = ctx.body() == null ? "" : ctx.body().asString();
            McpServerService.DispatchResult result = mcpService.handleJsonRpc(rawBody, sessionState);

            String effectiveSessionId = sessionId;
            if (result.initialized()) {
                evictExpiredSessions();
                // Always mint a fresh server-generated session ID on initialize (never trust client-supplied IDs).
                effectiveSessionId = UUID.randomUUID().toString();
                activeSessions.put(effectiveSessionId,
                        new SessionEntry(currentSubject, Instant.now(),
                                new AtomicReference<>(pinnedDsId), fixed, new AtomicReference<>(clientNameRef.get())));
            }
            if (effectiveSessionId != null && !effectiveSessionId.isBlank()) {
                ctx.response().putHeader(HEADER_SESSION_ID, effectiveSessionId);
            }

            if (result.notificationOnly()) {
                ctx.response().setStatusCode(202).end();
                return;
            }

            String accept = ctx.request().getHeader("Accept");
            boolean prefersSseOnly = accept != null
                    && accept.contains("text/event-stream")
                    && !accept.contains("application/json");

            if (prefersSseOnly) {
                ctx.response()
                        .setStatusCode(200)
                        .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                        .putHeader("Cache-Control", "no-cache")
                        .end("event: message\ndata: " + result.responseJson() + "\n\n");
            } else {
                ctx.response()
                        .setStatusCode(200)
                        .putHeader("Content-Type", "application/json; charset=utf-8")
                        .end(result.responseJson());
            }
        });
    }

    public void handleGetSse(RoutingContext ctx) {
        withAuthAndOrigin(ctx, () -> {
            String accept = ctx.request().getHeader("Accept");
            if (accept == null || !accept.contains("text/event-stream")) {
                ctx.response()
                        .setStatusCode(405)
                        .putHeader("Allow", "POST, GET, DELETE")
                        .end("GET /mcp requires Accept: text/event-stream");
                return;
            }
            String sessionId = ctx.request().getHeader(HEADER_SESSION_ID);
            String currentSubject = currentSubjectOrNull();
            if (sessionId != null && !sessionId.isBlank()) {
                if (terminatedSessions.containsKey(sessionId)) {
                    ctx.response().setStatusCode(404).end();
                    return;
                }
                SessionEntry existing = activeSessions.get(sessionId);
                if (existing != null && isDifferentOwner(existing.ownerSubject(), currentSubject)) {
                    sendJsonError(ctx, 403, "MCP session belongs to another principal");
                    return;
                }
            }

            HttpServerResponse resp = initSseResponse(ctx);
            if (sessionId != null && !sessionId.isBlank()) {
                String pinnedDsId = routeDsId(ctx);
                SessionEntry prevEntry = activeSessions.get(sessionId);
                AtomicReference<String> ref = prevEntry != null
                        ? prevEntry.selectedDatasheetId()
                        : new AtomicReference<>(pinnedDsId);
                AtomicReference<String> clientNameRef = prevEntry != null
                        ? prevEntry.clientName()
                        : new AtomicReference<>();
                boolean fixed = prevEntry != null ? prevEntry.fixedDatasheet() : (pinnedDsId != null);
                activeSessions.put(sessionId, new SessionEntry(currentSubject, Instant.now(), ref, fixed, clientNameRef));
                HttpServerResponse prev = streamableSseStreams.put(sessionId, resp);
                closeStreamQuietly(prev);
            }
            resp.write(": connected\n\n");

            long timerId = startKeepalive(ctx.vertx(), resp);
            Runnable cleanup = () -> {
                ctx.vertx().cancelTimer(timerId);
                if (sessionId != null && !sessionId.isBlank()) {
                    streamableSseStreams.remove(sessionId, resp);
                }
            };
            resp.closeHandler(_ -> cleanup.run());
            resp.exceptionHandler(_ -> cleanup.run());
        });
    }

    public void handleDeleteSession(RoutingContext ctx) {
        withAuthAndOrigin(ctx, () -> {
            String sessionId = ctx.request().getHeader(HEADER_SESSION_ID);
            if (sessionId == null || sessionId.isBlank()) {
                ctx.response().setStatusCode(400).end("Missing " + HEADER_SESSION_ID + " header");
                return;
            }
            String currentSubject = currentSubjectOrNull();
            SessionEntry existing = activeSessions.get(sessionId);
            if (existing != null && isDifferentOwner(existing.ownerSubject(), currentSubject)) {
                sendJsonError(ctx, 403, "MCP session belongs to another principal");
                return;
            }
            activeSessions.remove(sessionId);
            recordTerminated(sessionId);
            closeStreamQuietly(streamableSseStreams.remove(sessionId));
            ctx.response().setStatusCode(204).end();
        });
    }

    // ---- Legacy HTTP+SSE Transport (MCP 2024-11-05) ----

    public void handleLegacySse(RoutingContext ctx) {
        withAuthAndOrigin(ctx, () -> {
            String pinnedDsId = routeDsId(ctx);
            boolean fixed = pinnedDsId != null;
            String sessionId = UUID.randomUUID().toString();
            Context sseCtx = ctx.vertx().getOrCreateContext();
            String currentSubject = currentSubjectOrNull();
            HttpServerResponse resp = initSseResponse(ctx);
            LegacyStream stream = new LegacyStream(
                    resp, sseCtx, currentSubject, new AtomicReference<>(pinnedDsId), fixed, new AtomicReference<>());
            LegacyStream prev = legacySseStreams.put(sessionId, stream);
            if (prev != null) {
                closeStreamQuietly(prev.response());
            }
            String messagesPath = fixed
                    ? "/datasheets/" + UrlPathSupport.encodePathSegment(pinnedDsId) + "/mcp/messages?sessionId=" + sessionId
                    : "/mcp/messages?sessionId=" + sessionId;
            resp.write("event: endpoint\ndata: " + messagesPath + "\n\n");

            long timerId = startKeepalive(ctx.vertx(), resp);
            Runnable cleanup = () -> {
                ctx.vertx().cancelTimer(timerId);
                legacySseStreams.remove(sessionId, stream);
            };
            resp.closeHandler(_ -> cleanup.run());
            resp.exceptionHandler(_ -> cleanup.run());
        });
    }

    public void handleLegacyMessages(RoutingContext ctx) {
        withAuthAndOrigin(ctx, () -> {
            String sessionId = ctx.queryParams().get("sessionId");
            if (sessionId == null || sessionId.isBlank()) {
                sendJsonError(ctx, 400, "Missing sessionId query parameter");
                return;
            }
            LegacyStream stream = legacySseStreams.get(sessionId);
            if (stream == null || stream.response().closed()) {
                sendJsonError(ctx, 404, "Unknown or closed SSE session");
                return;
            }
            if (isDifferentOwner(stream.ownerSubject(), currentSubjectOrNull())) {
                sendJsonError(ctx, 403, "MCP session belongs to another principal");
                return;
            }

            String rawBody = ctx.body() == null ? "" : ctx.body().asString();
            McpServerContext.SessionState sessionState = new McpServerContext.SessionState(
                    stream.selectedDatasheetId(), stream.fixedDatasheet(),
                    McpServerContext.TransportKind.SSE, stream.clientName());
            McpServerService.DispatchResult result = mcpService.handleJsonRpc(rawBody, sessionState);
            if (!result.notificationOnly()) {
                String payload = "event: message\ndata: " + result.responseJson() + "\n\n";
                stream.context().runOnContext(_ -> {
                    if (!stream.response().closed() && !stream.response().ended()) {
                        stream.response().write(payload);
                    }
                });
            }
            ctx.response().setStatusCode(202).end();
        });
    }

    @Override
    public void close() {
        streamableSseStreams.values().forEach(McpHttpTransport::closeStreamQuietly);
        streamableSseStreams.clear();
        legacySseStreams.values().forEach(s -> closeStreamQuietly(s.response()));
        legacySseStreams.clear();
        activeSessions.clear();
        terminatedSessions.clear();
    }

    private void withAuthAndOrigin(RoutingContext ctx, Runnable action) {
        if (!isOriginAllowed(ctx)) {
            sendJsonError(ctx, 403, "Forbidden Origin for MCP endpoint");
            return;
        }
        if (iamService == null) {
            action.run();
            return;
        }
        String token = extractBearerToken(ctx);
        var cookie = ctx.request().getCookie(IamService.SESSION_COOKIE_NAME);
        String sessionCookie = (cookie == null || cookie.getValue() == null || cookie.getValue().isBlank())
                ? null : cookie.getValue().trim();
        IamPrincipal principal;
        try {
            principal = iamService.authenticateRequest(token, sessionCookie);
        } catch (UnauthorizedException e) {
            String msg = e.getMessage() == null ? "Unauthorized" : e.getMessage();
            String json;
            try {
                json = JsonSupport.MAPPER.writeValueAsString(Map.of("error", msg, "status", 401));
            } catch (Exception ex) {
                json = "{\"error\":\"Unauthorized\",\"status\":401}";
            }
            ctx.response().setStatusCode(401)
                    .putHeader("WWW-Authenticate", buildBearerChallenge(ctx))
                    .putHeader("Content-Type", "application/json; charset=utf-8")
                    .end(json);
            return;
        }
        IamContext.set(principal, token);
        try {
            action.run();
        } finally {
            IamContext.clear();
        }
    }

    private String buildBearerChallenge(RoutingContext ctx) {
        String baseUrl = null;
        if (iamService != null && iamService.getStorageConfig() != null) {
            String configured = iamService.getStorageConfig().publicBaseUrl();
            if (configured != null && !configured.isBlank()) {
                baseUrl = configured.endsWith("/") ? configured.substring(0, configured.length() - 1) : configured;
            }
        }
        if (baseUrl == null && baseUrlResolver != null) {
            baseUrl = baseUrlResolver.apply(ctx);
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            return "Bearer";
        }
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        String dsId = routeDsId(ctx);
        String metaUrl = dsId != null
                ? baseUrl + "/.well-known/oauth-protected-resource/datasheets/" + UrlPathSupport.encodePathSegment(dsId) + "/mcp"
                : baseUrl + "/.well-known/oauth-protected-resource/mcp";
        return "Bearer resource_metadata=\"" + metaUrl + "\"";
    }

    private boolean isOriginAllowed(RoutingContext ctx) {
        String origin = ctx.request().getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return true;
        }
        String trimmed = origin.trim();
        if ("null".equalsIgnoreCase(trimmed)) {
            return false;
        }
        String configured = allowedOrigins;
        if (configured != null && !configured.isBlank()) {
            if ("*".equals(configured.trim())) {
                return true;
            }
            for (String candidate : configured.split(",")) {
                if (trimmed.equalsIgnoreCase(candidate.trim())) {
                    return true;
                }
            }
        }
        try {
            URI originUri = URI.create(trimmed);
            String originHost = originUri.getHost();
            if (originHost == null) {
                return false;
            }
            if ("localhost".equalsIgnoreCase(originHost)
                    || "127.0.0.1".equals(originHost)
                    || "::1".equals(originHost)
                    || "[::1]".equals(originHost)) {
                return true;
            }
            String reqHostHeader = ctx.request().authority() != null ? ctx.request().authority().host() : null;
            return originHost.equalsIgnoreCase(reqHostHeader);
        } catch (Exception e) {
            return false;
        }
    }

    private String currentSubjectOrNull() {
        if (iamService == null || !iamService.isAuthEnabled()) {
            return null;
        }
        IamPrincipal p = IamContext.currentPrincipal();
        return p == null ? null : p.subject();
    }

    private static boolean isDifferentOwner(String sessionOwner, String requestSubject) {
        return !Objects.equals(sessionOwner, requestSubject);
    }

    private static boolean isExpired(Instant lastSeen) {
        return lastSeen != null && Duration.between(lastSeen, Instant.now()).compareTo(SESSION_TTL) > 0;
    }

    private void evictExpiredSessions() {
        Instant cutoff = Instant.now().minus(SESSION_TTL);
        activeSessions.entrySet().removeIf(e -> e.getValue().lastSeen().isBefore(cutoff));
        if (activeSessions.size() >= MAX_ACTIVE_SESSIONS) {
            activeSessions.entrySet().stream()
                    .sorted(Comparator.comparing(e -> e.getValue().lastSeen()))
                    .limit(Math.max(1, activeSessions.size() - MAX_ACTIVE_SESSIONS + 1))
                    .map(Map.Entry::getKey)
                    .toList()
                    .forEach(activeSessions::remove);
        }
        terminatedSessions.entrySet().removeIf(e -> e.getValue().isBefore(cutoff));
    }

    private void recordTerminated(String sessionId) {
        if (terminatedSessions.size() >= MAX_TERMINATED_SESSIONS) {
            terminatedSessions.entrySet().stream()
                    .sorted(Map.Entry.comparingByValue())
                    .limit(Math.max(1, terminatedSessions.size() - MAX_TERMINATED_SESSIONS + 1))
                    .map(Map.Entry::getKey)
                    .toList()
                    .forEach(terminatedSessions::remove);
        }
        terminatedSessions.put(sessionId, Instant.now());
    }

    private static void sendJsonError(RoutingContext ctx, int status, String message) {
        String json;
        try {
            json = JsonSupport.MAPPER.writeValueAsString(Map.of("error", message, "status", status));
        } catch (Exception e) {
            json = "{\"error\":\"MCP request rejected\",\"status\":" + status + "}";
        }
        ctx.response().setStatusCode(status)
                .putHeader("Content-Type", "application/json; charset=utf-8")
                .end(json);
    }

    private static void closeStreamQuietly(HttpServerResponse resp) {
        if (resp != null && !resp.closed() && !resp.ended()) {
            try {
                resp.end();
            } catch (Exception ignored) {
            }
        }
    }

    private static String extractBearerToken(RoutingContext ctx) {
        String header = ctx.request().getHeader("Authorization");
        if (header != null && !header.isBlank()) {
            String trimmed = header.trim();
            return trimmed.regionMatches(true, 0, "Bearer ", 0, 7)
                    ? trimmed.substring(7).trim()
                    : trimmed;
        }
        String queryToken = ctx.queryParams().get("token");
        return (queryToken == null || queryToken.isBlank()) ? null : queryToken.trim();
    }

    private static HttpServerResponse initSseResponse(RoutingContext ctx) {
        HttpServerResponse resp = ctx.response()
                .setStatusCode(200)
                .setChunked(true)
                .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                .putHeader("Cache-Control", "no-cache");
        if (ctx.request().version() != HttpVersion.HTTP_2) {
            resp.putHeader("Connection", "keep-alive");
        }
        return resp;
    }

    private static long startKeepalive(Vertx vertx, HttpServerResponse resp) {
        return vertx.setPeriodic(25_000L, id -> {
            if (resp.closed()) {
                vertx.cancelTimer(id);
            } else {
                try {
                    resp.write(": keepalive\n\n");
                } catch (Exception e) {
                    vertx.cancelTimer(id);
                }
            }
        });
    }
}
