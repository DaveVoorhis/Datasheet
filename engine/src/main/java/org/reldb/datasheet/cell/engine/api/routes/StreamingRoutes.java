package org.reldb.datasheet.cell.engine.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.iam.IamPrincipal;
import org.reldb.datasheet.cell.engine.stream.GridChangeEvent;
import org.reldb.datasheet.cell.engine.stream.GridEventBus;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.api.PayloadCodec;
import org.reldb.datasheet.cell.engine.api.RouterSupport;

/**
 * Route module for Streaming.
 */
@RequiredArgsConstructor
public class StreamingRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/stream/events").handler(this::handleSseEvents);
        router.get("/api/v1/ws/grid").handler(this::handleWebSocketGrid);
    }


    private void handleSseEvents(RoutingContext ctx) {
        String dsFilter = ctx.queryParams().get("datasourceId");
        String tableFilter = ctx.queryParams().get("tableName");
        String clientId = ctx.queryParams().get("clientId");
        IamPrincipal principal = ctx.get(RouterSupport.CTX_PRINCIPAL);
        if (s.iamService != null && s.iamService.isAuthEnabled() && dsFilter != null && !dsFilter.isBlank()) {
            if (!s.iamService.hasTablePermission(principal, dsFilter, tableFilter == null ? "*" : tableFilter, "read")) {
                JsonSupport.sendError(ctx, 403, "Forbidden: missing read permission on " + dsFilter);
                return;
            }
        }
        io.vertx.core.Context vertxCtx = ctx.vertx().getOrCreateContext();
        HttpServerResponse resp = ctx.response();
        resp.setChunked(true)
                .setStatusCode(200)
                .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                .putHeader("Cache-Control", "no-cache");
        if (ctx.request().version() != HttpVersion.HTTP_2) {
            resp.putHeader("Connection", "keep-alive");
        }
        try {
            String connectedJson = JsonSupport.MAPPER.writeValueAsString(Map.of(
                    "cellId", s.config.cellId(),
                    "status", "CONNECTED"));
            resp.write("event: connected\ndata: " + connectedJson + "\n\n");
        } catch (Exception e) {
            resp.write("event: connected\ndata: {\"status\":\"CONNECTED\"}\n\n");
        }

        AtomicBoolean socketClosed = new AtomicBoolean(false);
        if (s.frontendTracker != null && clientId != null && !clientId.isBlank()) {
            s.frontendTracker.socketConnected(clientId);
        }

        GridEventBus.Subscription sub = s.eventBus.subscribe(event -> {
            if (event.matchesFilter(dsFilter, tableFilter)) {
                if (isEventBlocked(principal, event)) {
                    return;
                }
                vertxCtx.runOnContext(_ -> {
                    if (!resp.closed()) {
                        try {
                            String json = JsonSupport.MAPPER.writeValueAsString(event);
                            resp.write("id: " + event.seq()
                                    + "\nevent: " + event.eventType()
                                    + "\ndata: " + json + "\n\n");
                        } catch (Exception ignored) {
                        }
                    }
                });
            }
        });

        long keepaliveId = ctx.vertx().setPeriodic(20_000L, _ -> {
            if (!resp.closed()) {
                resp.write(": keepalive\n\n");
            }
        });
        Runnable cleanup = () -> {
            ctx.vertx().cancelTimer(keepaliveId);
            sub.close();
            if (socketClosed.compareAndSet(false, true)
                    && s.frontendTracker != null && clientId != null && !clientId.isBlank()) {
                s.frontendTracker.socketDisconnected(clientId);
            }
        };
        resp.closeHandler(_ -> cleanup.run());
        resp.exceptionHandler(_ -> cleanup.run());
    }

    private boolean isEventBlocked(IamPrincipal principal, GridChangeEvent event) {
        if (s.iamService == null || !s.iamService.isAuthEnabled()) {
            return false;
        }
        if (s.iamService.isAdmin(principal)) {
            return false;
        }
        if (event.datasourceId() == null || event.datasourceId().isBlank()) {
            return true;
        }
        String tbl = (event.tableName() == null || event.tableName().isBlank()) ? "*" : event.tableName();
        return !s.iamService.hasTablePermission(principal, event.datasourceId(), tbl, "read");
    }

    private void handleWebSocketGrid(RoutingContext ctx) {
        IamPrincipal principal = ctx.get(RouterSupport.CTX_PRINCIPAL);
        String initialDs = ctx.queryParams().get("datasourceId");
        String initialTable = ctx.queryParams().get("tableName");
        String clientId = ctx.queryParams().get("clientId");
        PayloadCodec.Format initialFormat = PayloadCodec.parseFormat(ctx.queryParams().get("format"));

        if (s.iamService != null && s.iamService.isAuthEnabled() && initialDs != null && !initialDs.isBlank()) {
            if (!s.iamService.hasTablePermission(principal, initialDs, initialTable == null ? "*" : initialTable, "read")) {
                JsonSupport.sendError(ctx, 403, "Forbidden: missing read permission on " + initialDs);
                return;
            }
        }

        AtomicReference<String> dsFilterRef = new AtomicReference<>(initialDs);
        AtomicReference<String> tableFilterRef = new AtomicReference<>(initialTable);
        AtomicReference<PayloadCodec.Format> formatRef = new AtomicReference<>(initialFormat);

        io.vertx.core.Context vertxCtx = ctx.vertx().getOrCreateContext();
        ctx.request().toWebSocket().onSuccess(ws -> {
            AtomicBoolean socketClosed = new AtomicBoolean(false);
            java.util.concurrent.atomic.AtomicLong lastActivityMs =
                    new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
            if (s.frontendTracker != null && clientId != null && !clientId.isBlank()) {
                s.frontendTracker.socketConnected(clientId);
            }
            sendWsFrame(ws, formatRef.get(), Map.of(
                    "eventType", "CONNECTED",
                    "cellId", s.config.cellId(),
                    "format", formatRef.get().formatName()));

            GridEventBus.Subscription sub = s.eventBus.subscribe(event -> {
                if (event.matchesFilter(dsFilterRef.get(), tableFilterRef.get())) {
                    if (isEventBlocked(principal, event)) {
                        return;
                    }
                    vertxCtx.runOnContext(_ -> {
                        if (!ws.isClosed()) {
                            sendWsFrame(ws, formatRef.get(), event);
                        }
                    });
                }
            });

            ws.pongHandler(_ -> lastActivityMs.set(System.currentTimeMillis()));
            long pingTimerId = ctx.vertx().setPeriodic(25_000L, tid -> {
                if (ws.isClosed()) {
                    ctx.vertx().cancelTimer(tid);
                    return;
                }
                if (System.currentTimeMillis() - lastActivityMs.get() > 120_000L) {
                    ws.close((short) 1001, "Idle timeout");
                    return;
                }
                try {
                    ws.writePing(Buffer.buffer("p"));
                } catch (Exception ignored) {
                }
            });

            ws.textMessageHandler(msg -> {
                lastActivityMs.set(System.currentTimeMillis());
                handleWsClientMessage(ws, principal, clientId, msg, dsFilterRef, tableFilterRef, formatRef);
            });
            Runnable onWsClose = () -> {
                ctx.vertx().cancelTimer(pingTimerId);
                sub.close();
                if (socketClosed.compareAndSet(false, true)
                        && s.frontendTracker != null && clientId != null && !clientId.isBlank()) {
                    s.frontendTracker.socketDisconnected(clientId);
                }
            };
            ws.closeHandler(_ -> onWsClose.run());
            ws.exceptionHandler(_ -> onWsClose.run());
        }).onFailure(err -> {
            if (!ctx.response().ended()) {
                JsonSupport.sendError(ctx, 400, "WebSocket upgrade failed: " + err.getMessage());
            }
        });
    }

    private void handleWsClientMessage(
            io.vertx.core.http.ServerWebSocket ws,
            IamPrincipal principal,
            String clientId,
            String rawMsg,
            AtomicReference<String> dsFilterRef,
            AtomicReference<String> tableFilterRef,
            AtomicReference<PayloadCodec.Format> formatRef) {
        try {
            JsonNode node = JsonSupport.MAPPER.readTree(rawMsg);
            String type = RouterSupport.textOrNull(node, "type");
            if ("ping".equalsIgnoreCase(type)) {
                if (s.frontendTracker != null && clientId != null && !clientId.isBlank()) {
                    s.frontendTracker.clientHeartbeat(clientId);
                }
                sendWsFrame(ws, formatRef.get(), Map.of("eventType", "PONG", "cellId", s.config.cellId()));
            } else if ("subscribe".equalsIgnoreCase(type)) {
                String newDs = RouterSupport.textOrNull(node, "datasourceId");
                String newTbl = RouterSupport.textOrNull(node, "tableName");
                String fmt = RouterSupport.textOrNull(node, "format");
                if (s.iamService != null && s.iamService.isAuthEnabled() && newDs != null && !newDs.isBlank()) {
                    if (!s.iamService.hasTablePermission(principal, newDs, newTbl == null ? "*" : newTbl, "read")) {
                        sendWsFrame(ws, formatRef.get(), Map.of(
                                "eventType", "ERROR",
                                "status", 403,
                                "error", "Forbidden: missing read permission on " + newDs));
                        return;
                    }
                }
                if (node.has("datasourceId")) {
                    dsFilterRef.set(newDs);
                }
                if (node.has("tableName")) {
                    tableFilterRef.set(newTbl);
                }
                if (fmt != null) {
                    formatRef.set(PayloadCodec.parseFormat(fmt));
                }
                Map<String, Object> ack = new LinkedHashMap<>();
                ack.put("eventType", "SUBSCRIBED");
                ack.put("datasourceId", dsFilterRef.get());
                ack.put("tableName", tableFilterRef.get());
                ack.put("format", formatRef.get().formatName());
                sendWsFrame(ws, formatRef.get(), ack);
            }
        } catch (Exception ignored) {
        }
    }

    private static void sendWsFrame(
            io.vertx.core.http.ServerWebSocket ws,
            PayloadCodec.Format format,
            Object payload) {
        try {
            if (format == PayloadCodec.Format.JSON) {
                ws.writeTextMessage(JsonSupport.MAPPER.writeValueAsString(payload));
            } else {
                ws.writeBinaryMessage(Buffer.buffer(PayloadCodec.encode(format, payload)));
            }
        } catch (Exception ignored) {
        }
    }
}
