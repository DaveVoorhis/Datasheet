package org.reldb.datasheet.cell.engine.mcp;

import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.iam.IamContext;
import org.reldb.datasheet.cell.engine.iam.IamPrincipal;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.iam.UnauthorizedException;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Vert.x HTTP transport for the Datasheet MCP Server.
 *
 * <p>Supports both the modern MCP Streamable HTTP transport ({@code POST/GET/DELETE /mcp})
 * and the legacy HTTP+SSE transport ({@code GET /mcp/sse} + {@code POST /mcp/messages}).</p>
 */
@RequiredArgsConstructor
public class McpHttpTransport {

    public static final String HEADER_SESSION_ID = "Mcp-Session-Id";

    private final McpServerService mcpService;
    @Setter
    private volatile IamService iamService;

    private final Set<String> activeSessions = ConcurrentHashMap.newKeySet();
    private final Set<String> terminatedSessions = ConcurrentHashMap.newKeySet();
    private final Map<String, HttpServerResponse> streamableSseStreams = new ConcurrentHashMap<>();
    private final Map<String, HttpServerResponse> legacySseStreams = new ConcurrentHashMap<>();

    public void handlePost(RoutingContext ctx) {
        withAuth(ctx, () -> {
            String sessionId = ctx.request().getHeader(HEADER_SESSION_ID);
            if (sessionId != null && !sessionId.isBlank() && terminatedSessions.contains(sessionId)) {
                ctx.response().setStatusCode(404)
                        .putHeader("Content-Type", "application/json; charset=utf-8")
                        .end("{\"error\":\"MCP session terminated\"}");
                return;
            }

            String rawBody = ctx.body() == null ? "" : ctx.body().asString();
            McpServerService.DispatchResult result = mcpService.handleJsonRpc(rawBody);

            String effectiveSessionId = sessionId;
            if (result.initialized()) {
                if (effectiveSessionId == null || effectiveSessionId.isBlank()) {
                    effectiveSessionId = UUID.randomUUID().toString();
                }
                activeSessions.add(effectiveSessionId);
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
        withAuth(ctx, () -> {
            String accept = ctx.request().getHeader("Accept");
            if (accept == null || !accept.contains("text/event-stream")) {
                ctx.response()
                        .setStatusCode(405)
                        .putHeader("Allow", "POST, GET, DELETE")
                        .end("GET /mcp requires Accept: text/event-stream");
                return;
            }
            String sessionId = ctx.request().getHeader(HEADER_SESSION_ID);
            if (sessionId != null && !sessionId.isBlank() && terminatedSessions.contains(sessionId)) {
                ctx.response().setStatusCode(404).end();
                return;
            }

            HttpServerResponse resp = initSseResponse(ctx);
            if (sessionId != null && !sessionId.isBlank()) {
                activeSessions.add(sessionId);
                streamableSseStreams.put(sessionId, resp);
            }
            resp.write(": connected\n\n");

            long timerId = startKeepalive(ctx.vertx(), resp);
            Runnable cleanup = () -> {
                ctx.vertx().cancelTimer(timerId);
                if (sessionId != null && !sessionId.isBlank()) {
                    streamableSseStreams.remove(sessionId, resp);
                }
            };
            resp.closeHandler(v -> cleanup.run());
            resp.exceptionHandler(err -> cleanup.run());
        });
    }

    public void handleDeleteSession(RoutingContext ctx) {
        withAuth(ctx, () -> {
            String sessionId = ctx.request().getHeader(HEADER_SESSION_ID);
            if (sessionId == null || sessionId.isBlank()) {
                ctx.response().setStatusCode(400).end("Missing " + HEADER_SESSION_ID + " header");
                return;
            }
            activeSessions.remove(sessionId);
            terminatedSessions.add(sessionId);
            HttpServerResponse sse = streamableSseStreams.remove(sessionId);
            if (sse != null && !sse.closed() && !sse.ended()) {
                sse.end();
            }
            ctx.response().setStatusCode(204).end();
        });
    }

    // ---- Legacy HTTP+SSE Transport (MCP 2024-11-05) ----

    public void handleLegacySse(RoutingContext ctx) {
        withAuth(ctx, () -> {
            String sessionId = UUID.randomUUID().toString();
            HttpServerResponse resp = initSseResponse(ctx);
            legacySseStreams.put(sessionId, resp);
            resp.write("event: endpoint\ndata: /mcp/messages?sessionId=" + sessionId + "\n\n");

            long timerId = startKeepalive(ctx.vertx(), resp);
            Runnable cleanup = () -> {
                ctx.vertx().cancelTimer(timerId);
                legacySseStreams.remove(sessionId, resp);
            };
            resp.closeHandler(v -> cleanup.run());
            resp.exceptionHandler(err -> cleanup.run());
        });
    }

    public void handleLegacyMessages(RoutingContext ctx) {
        withAuth(ctx, () -> {
            String sessionId = ctx.queryParams().get("sessionId");
            if (sessionId == null || sessionId.isBlank()) {
                ctx.response().setStatusCode(400)
                        .putHeader("Content-Type", "application/json; charset=utf-8")
                        .end("{\"error\":\"Missing sessionId query parameter\"}");
                return;
            }
            HttpServerResponse sseResp = legacySseStreams.get(sessionId);
            if (sseResp == null || sseResp.closed()) {
                ctx.response().setStatusCode(404)
                        .putHeader("Content-Type", "application/json; charset=utf-8")
                        .end("{\"error\":\"Unknown or closed SSE session\"}");
                return;
            }

            String rawBody = ctx.body() == null ? "" : ctx.body().asString();
            McpServerService.DispatchResult result = mcpService.handleJsonRpc(rawBody);
            if (!result.notificationOnly()) {
                String payload = "event: message\ndata: " + result.responseJson() + "\n\n";
                ctx.vertx().runOnContext(v -> {
                    if (!sseResp.closed()) {
                        sseResp.write(payload);
                    }
                });
            }
            ctx.response().setStatusCode(202).end();
        });
    }

    private void withAuth(RoutingContext ctx, Runnable action) {
        if (iamService == null) {
            action.run();
            return;
        }
        String token = extractBearerToken(ctx);
        IamPrincipal principal;
        try {
            principal = iamService.authenticate(token);
        } catch (UnauthorizedException e) {
            String msg = e.getMessage() == null ? "Unauthorized" : e.getMessage().replace("\"", "'");
            ctx.response().setStatusCode(401)
                    .putHeader("WWW-Authenticate", "Bearer")
                    .putHeader("Content-Type", "application/json; charset=utf-8")
                    .end("{\"error\":\"" + msg + "\",\"status\":401}");
            return;
        }
        IamContext.set(principal, token);
        try {
            action.run();
        } finally {
            IamContext.clear();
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
        return ctx.response()
                .setStatusCode(200)
                .setChunked(true)
                .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                .putHeader("Cache-Control", "no-cache")
                .putHeader("Connection", "keep-alive");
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
