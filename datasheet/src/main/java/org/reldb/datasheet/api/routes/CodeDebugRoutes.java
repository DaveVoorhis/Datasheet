package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.debug.DebugModels;
import org.reldb.datasheet.iam.IamPrincipal;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST and WebSocket route module for Code Workbench live debugging.
 * Enforces admin + loopback access (unless {@code DATASHEET_ALLOW_REMOTE_DEBUG=true}).
 */
@RequiredArgsConstructor
public class CodeDebugRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/ws/code/debug").handler(this::handleDebugWebSocket);
        router.get("/api/v1/code/debug/status").blockingHandler(s.blocking(this::handleStatus), false);
        router.post("/api/v1/code/debug/start").blockingHandler(s.blocking(this::handleStart), false);
        router.post("/api/v1/code/debug/stop").blockingHandler(s.blocking(this::handleStop), false);
        router.post("/api/v1/code/debug/restart").blockingHandler(s.blocking(this::handleRestart), false);
        router.put("/api/v1/code/debug/options").blockingHandler(s.blocking(this::handleOptions), false);
        router.get("/api/v1/code/debug/breakpoints").blockingHandler(s.blocking(this::handleGetBreakpoints), false);
        router.put("/api/v1/code/debug/breakpoints").blockingHandler(s.blocking(this::handleSetBreakpoints), false);
        router.post("/api/v1/code/debug/command").blockingHandler(s.blocking(this::handleCommand), false);
        router.post("/api/v1/code/debug/variables").blockingHandler(s.blocking(this::handleVariables), false);
        router.post("/api/v1/code/debug/evaluate").blockingHandler(s.blocking(this::handleEvaluate), false);
        router.get("/api/v1/code/debug/sample-payload").blockingHandler(s.blocking(this::handleSamplePayload), false);
        router.post("/api/v1/code/debug/invoke").handler(this::handleInvokeAsync);
    }

    private boolean isUnavailableOrUnauthorized(RoutingContext ctx, boolean requireDebugSupported) {
        if (s.codeDebugService == null) {
            JsonSupport.sendError(ctx, 503, "CodeDebugService unavailable");
            return true;
        }
        try {
            s.iamService.requireAdmin();
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return true;
        }
        if (isRemoteDisallowed(ctx)) {
            JsonSupport.sendError(ctx, 403, "Live debugging is only permitted from loopback connections");
            return true;
        }
        if (requireDebugSupported && !s.codeDebugService.isSupported()) {
            JsonSupport.sendError(ctx, 403, "Live debugging is disabled in this runtime mode");
            return true;
        }
        return false;
    }

    private void handleStatus(RoutingContext ctx) {
        if (s.codeDebugService == null) {
            JsonSupport.sendError(ctx, 503, "CodeDebugService unavailable");
            return;
        }
        if (isRemoteDisallowed(ctx)) {
            JsonSupport.sendJson(ctx, 200, new DebugModels.DebugSessionStatus(
                    false, "Live debugging is only permitted from loopback connections.",
                    false, List.of(), false, null, List.of(), Map.of(), false, false));
            return;
        }
        s.iamService.requireAdmin();
        JsonSupport.sendJson(ctx, 200, s.codeDebugService.getStatus());
    }

    private void handleStart(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, true)) return;
        try {
            JsonNode body = readBodyObject(ctx);
            List<String> runtimes = new ArrayList<>();
            if (body.has("runtimes") && body.get("runtimes").isArray()) {
                body.get("runtimes").forEach(n -> runtimes.add(n.asText()));
            } else if (body.has("runtime") && !body.get("runtime").isNull()) {
                runtimes.add(body.get("runtime").asText());
            }
            DebugModels.DebugSessionStatus status = s.codeDebugService.start(runtimes);
            JsonSupport.sendJson(ctx, 200, status);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleStop(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, false)) return;
        try {
            JsonNode body = readBodyObject(ctx);
            String rt = RouterSupport.textOrNull(body, "runtime");
            JsonSupport.sendJson(ctx, 200, s.codeDebugService.stop(rt));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRestart(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, true)) return;
        try {
            JsonNode body = readBodyObject(ctx);
            String rt = RouterSupport.textOrNull(body, "runtime");
            JsonSupport.sendJson(ctx, 200, s.codeDebugService.restart(rt));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleOptions(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, false)) return;
        try {
            JsonNode body = readBodyObject(ctx);
            Boolean muted = body.has("breakpointsMuted") && !body.get("breakpointsMuted").isNull()
                    ? body.get("breakpointsMuted").asBoolean()
                    : null;
            Boolean breakOnUncaught = body.has("breakOnUncaughtExceptions") && !body.get("breakOnUncaughtExceptions").isNull()
                    ? body.get("breakOnUncaughtExceptions").asBoolean()
                    : null;
            JsonSupport.sendJson(ctx, 200, s.codeDebugService.updateOptions(muted, breakOnUncaught));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGetBreakpoints(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, false)) return;
        JsonSupport.sendJson(ctx, 200, Map.of("breakpoints", s.codeDebugService.getBreakpoints()));
    }

    private void handleSetBreakpoints(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, false)) return;
        try {
            JsonNode body = readBodyObject(ctx);
            String file = RouterSupport.textOrNull(body, "file");
            List<DebugModels.DebugBreakpoint> list = new ArrayList<>();
            if (body.has("breakpoints") && body.get("breakpoints").isArray()) {
                for (JsonNode n : body.get("breakpoints")) {
                    String bpFile = n.has("file") && !n.get("file").isNull() ? n.get("file").asText() : file;
                    int line = n.path("line").asInt(0);
                    if (bpFile == null || bpFile.isBlank() || line <= 0) {
                        continue;
                    }
                    list.add(new DebugModels.DebugBreakpoint(
                            RouterSupport.textOrNull(n, "id"),
                            bpFile,
                            line,
                            !n.has("enabled") || n.get("enabled").asBoolean(true),
                            RouterSupport.textOrNull(n, "condition"),
                            RouterSupport.textOrNull(n, "logMessage"),
                            false));
                }
            }
            List<DebugModels.DebugBreakpoint> updated = s.codeDebugService.replaceBreakpoints(file, list);
            JsonSupport.sendJson(ctx, 200, Map.of("breakpoints", updated));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCommand(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, true)) return;
        try {
            JsonNode body = readBodyObject(ctx);
            String action = RouterSupport.textOrNull(body, "action");
            if (action == null) {
                JsonSupport.sendError(ctx, 400, "Missing 'action' field");
                return;
            }
            String runtime = RouterSupport.textOrNull(body, "runtime");
            String threadId = RouterSupport.textOrNull(body, "threadId");
            if ("runToCursor".equals(action)) {
                String file = RouterSupport.textOrNull(body, "file");
                int line = body.path("line").asInt(0);
                s.codeDebugService.runToCursor(file, line, runtime, threadId);
            } else {
                s.codeDebugService.command(action, runtime, threadId);
            }
            JsonSupport.sendJson(ctx, 200, Map.of("ok", true, "action", action));
        } catch (IllegalArgumentException | IllegalStateException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleVariables(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, true)) return;
        try {
            JsonNode body = readBodyObject(ctx);
            String runtime = RouterSupport.textOrNull(body, "runtime");
            String frameId = RouterSupport.textOrNull(body, "frameId");
            long varRef = body.path("variablesReference").asLong(0L);
            List<DebugModels.DebugVariable> vars = s.codeDebugService.getVariables(runtime, frameId, varRef);
            JsonSupport.sendJson(ctx, 200, Map.of("variables", vars));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleEvaluate(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, true)) return;
        try {
            JsonNode body = readBodyObject(ctx);
            String runtime = RouterSupport.textOrNull(body, "runtime");
            String frameId = RouterSupport.textOrNull(body, "frameId");
            String expr = RouterSupport.textOrNull(body, "expression");
            if (expr == null) {
                JsonSupport.sendJson(ctx, 200, DebugModels.DebugEvalResult.failure("Missing expression"));
                return;
            }
            JsonSupport.sendJson(ctx, 200, s.codeDebugService.evaluate(runtime, frameId, expr));
        } catch (Exception e) {
            JsonSupport.sendJson(ctx, 200, DebugModels.DebugEvalResult.failure(e.getMessage()));
        }
    }

    private void handleSamplePayload(RoutingContext ctx) {
        if (isUnavailableOrUnauthorized(ctx, false)) return;
        String pluginName = ctx.queryParams().get("pluginName");
        String filePath = ctx.queryParams().get("filePath");
        JsonSupport.sendJson(ctx, 200, s.codeDebugService.buildSamplePayload(pluginName, filePath));
    }

    private void handleInvokeAsync(RoutingContext ctx) {
        IamPrincipal principal = ctx.get(RouterSupport.CTX_PRINCIPAL);
        if (s.codeDebugService == null) {
            JsonSupport.sendError(ctx, 503, "CodeDebugService unavailable");
            return;
        }
        if (s.iamService != null && s.iamService.isAuthEnabled() && !s.iamService.isAdmin(principal)) {
            JsonSupport.sendError(ctx, 403, "Admin role required for debug invoke");
            return;
        }
        if (isRemoteDisallowed(ctx)) {
            JsonSupport.sendError(ctx, 403, "Live debugging is only permitted from loopback connections");
            return;
        }
        if (!s.codeDebugService.isSupported()) {
            JsonSupport.sendError(ctx, 403, "Live debugging is disabled in this runtime mode");
            return;
        }
        JsonNode body;
        try {
            body = readBodyObject(ctx);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, "Invalid JSON payload: " + e.getMessage());
            return;
        }
        String pluginName = RouterSupport.textOrNull(body, "pluginName");
        if (pluginName == null) {
            JsonSupport.sendError(ctx, 400, "Missing 'pluginName'");
            return;
        }
        String kind = RouterSupport.textOrNull(body, "kind");
        Map<String, Object> payload = (body.has("payload") && body.get("payload").isObject())
                ? JsonSupport.MAPPER.convertValue(body.get("payload"), new TypeReference<>() {})
                : Map.of();
        io.vertx.core.Context vertxCtx = ctx.vertx().getOrCreateContext();
        String token = ctx.get(RouterSupport.CTX_TOKEN);
        Thread.ofVirtual()
                .name("debug-invoke-" + pluginName)
                .start(() -> {
                    if (principal != null) {
                        org.reldb.datasheet.iam.IamContext.set(principal, token);
                    }
                    Map<String, Object> res;
                    try {
                        res = s.codeDebugService.invokePluginForDebug(pluginName, kind, payload);
                    } catch (Throwable t) {
                        res = new LinkedHashMap<>();
                        res.put("ok", false);
                        res.put("error", t.getMessage() == null ? t.toString() : t.getMessage());
                    } finally {
                        org.reldb.datasheet.iam.IamContext.clear();
                    }
                    Map<String, Object> finalRes = res;
                    try {
                        vertxCtx.runOnContext(_ -> {
                            if (!ctx.response().ended()) {
                                JsonSupport.sendJson(ctx, 200, finalRes);
                            }
                        });
                    } catch (RuntimeException ignored) {
                    }
                });
    }

    private void handleDebugWebSocket(RoutingContext ctx) {
        IamPrincipal principal = ctx.get(RouterSupport.CTX_PRINCIPAL);
        if (s.codeDebugService == null) {
            JsonSupport.sendError(ctx, 503, "CodeDebugService unavailable");
            return;
        }
        if (s.iamService != null && s.iamService.isAuthEnabled() && !s.iamService.isAdmin(principal)) {
            JsonSupport.sendError(ctx, 403, "Admin role required for live debugging");
            return;
        }
        if (isRemoteDisallowed(ctx)) {
            JsonSupport.sendError(ctx, 403, "Live debugging is only permitted from loopback connections");
            return;
        }
        io.vertx.core.Context vertxCtx = ctx.vertx().getOrCreateContext();
        ctx.request().toWebSocket().onSuccess(ws -> {
            sendWsJson(ws, Map.of("eventType", "CONNECTED", "status", s.codeDebugService.getStatus()));
            AutoCloseable sub = s.codeDebugService.subscribe(evt -> {
                try {
                    vertxCtx.runOnContext(_ -> {
                        if (!ws.isClosed()) {
                            sendWsJson(ws, evt);
                        }
                    });
                } catch (RuntimeException ignored) {
                }
            });
            long pingTimer = ctx.vertx().setPeriodic(25_000L, tid -> {
                if (ws.isClosed()) {
                    ctx.vertx().cancelTimer(tid);
                    return;
                }
                try {
                    ws.writePing(Buffer.buffer("d"));
                } catch (Exception ignored) {
                }
            });
            Runnable cleanup = () -> {
                ctx.vertx().cancelTimer(pingTimer);
                try {
                    sub.close();
                } catch (Exception ignored) {
                }
            };
            ws.closeHandler(_ -> cleanup.run());
            ws.exceptionHandler(_ -> cleanup.run());
        }).onFailure(err -> {
            if (!ctx.response().ended()) {
                JsonSupport.sendError(ctx, 400, "Debug WebSocket upgrade failed: " + err.getMessage());
            }
        });
    }

    private static void sendWsJson(io.vertx.core.http.ServerWebSocket ws, Object payload) {
        try {
            ws.writeTextMessage(JsonSupport.MAPPER.writeValueAsString(payload));
        } catch (Exception ignored) {
        }
    }

    private static JsonNode readBodyObject(RoutingContext ctx) throws Exception {
        JsonNode body = (ctx.body() != null && !ctx.body().isEmpty())
                ? JsonSupport.readBodyTree(ctx)
                : null;
        return body != null ? body : JsonSupport.MAPPER.createObjectNode();
    }

    private static boolean isRemoteDisallowed(RoutingContext ctx) {
        if ("true".equalsIgnoreCase(System.getenv("DATASHEET_ALLOW_REMOTE_DEBUG"))
                || "true".equalsIgnoreCase(System.getProperty("datasheet.allow.remote.debug"))) {
            return false;
        }
        var remote = ctx.request().remoteAddress();
        if (remote == null) {
            return true;
        }
        String raw = (remote.hostAddress() != null && !remote.hostAddress().isBlank())
                ? remote.hostAddress()
                : remote.host();
        if (raw == null || raw.isBlank()) {
            return true;
        }
        String addr = raw.trim();
        int zoneIdx = addr.indexOf('%');
        if (zoneIdx > 0) {
            addr = addr.substring(0, zoneIdx);
        }
        if ("127.0.0.1".equals(addr)
                || "::1".equals(addr)
                || "0:0:0:0:0:0:0:1".equals(addr)
                || "localhost".equalsIgnoreCase(addr)) {
            return false;
        }
        try {
            return !InetAddress.getByName(addr).isLoopbackAddress();
        } catch (Exception ignored) {
            return true;
        }
    }
}
