package org.reldb.datasheet.cell.engine;

import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.app.SplashSupport;
import org.reldb.datasheet.cell.engine.util.HtmlXmlEscaper;
import org.reldb.datasheet.cell.engine.util.UrlPathSupport;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Early-binding HTTP server host (Layer 3) that accepts connections before seeding,
 * workspace hydration, demo bootstrap, and full router initialization complete.
 *
 * <p>Serves a self-contained branded startup page with live SSE progress updates (and polling
 * fallback) on browser navigation routes while returning HTTP {@code 503} on {@code /api/v1/health}
 * and other API/MCP routes until {@link #handoffTo(Handler)} atomically swaps traffic to the
 * full {@link org.reldb.datasheet.cell.engine.api.CellRouter}.</p>
 */
@Slf4j
public final class EarlyStartupHttpHost implements AutoCloseable {

    static {
        VertxRuntimeDefaults.configure();
    }

    private final SplashSupport.SplashConfig branding;
    private final StartupProgress progress;
    private final Runnable onFirstBrowserHit;
    private final AtomicBoolean browserHitNotified = new AtomicBoolean(false);
    private final AtomicBoolean ownershipTransferred = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicReference<Handler<HttpServerRequest>> activeHandler = new AtomicReference<>();
    private final ConcurrentHashMap<HttpServerResponse, Context> sseClients = new ConcurrentHashMap<>();
    private final Consumer<StartupProgress.Snapshot> progressListener;
    private volatile byte[] cachedLogoSvg;

    @Getter
    private Vertx vertx;
    @Getter
    private HttpServer httpServer;
    @Getter
    private int actualPort;
    @Getter
    private String selfUrl;
    private volatile long heartbeatTimerId = -1L;

    public EarlyStartupHttpHost(
            SplashSupport.SplashConfig branding,
            StartupProgress progress,
            Runnable onFirstBrowserHit) {
        this.branding = branding != null ? branding : SplashSupport.resolveForDatasheet();
        this.progress = progress != null ? progress : new StartupProgress(false, this.branding.message());
        this.onFirstBrowserHit = onFirstBrowserHit;
        this.progressListener = snap -> broadcastSse(snap, snap.ready());
    }

    public void start(String host, int port) throws Exception {
        if (vertx != null) {
            return;
        }
        String bindHost = (host == null || host.isBlank()) ? "127.0.0.1" : host.trim();
        this.vertx = Vertx.vertx();
        Router earlyRouter = buildEarlyRouter();
        this.activeHandler.set(earlyRouter);

        this.progress.addListener(progressListener);
        this.heartbeatTimerId = vertx.setPeriodic(1000L, _ -> {
            if (!sseClients.isEmpty()) {
                StartupProgress.Snapshot snap = progress.snapshot();
                broadcastSse(snap, snap.ready());
            }
        });

        CompletableFuture<HttpServer> started = new CompletableFuture<>();
        vertx.createHttpServer()
                .requestHandler(req -> {
                    Handler<HttpServerRequest> handler = activeHandler.get();
                    if (handler != null) {
                        handler.handle(req);
                    } else {
                        req.response().setStatusCode(503).end();
                    }
                })
                .listen(port, bindHost)
                .onSuccess(started::complete)
                .onFailure(started::completeExceptionally);

        this.httpServer = started.get(15, TimeUnit.SECONDS);
        this.actualPort = httpServer.actualPort();
        String displayHost = "0.0.0.0".equals(bindHost) || "::".equals(bindHost) ? "localhost" : bindHost;
        this.selfUrl = UrlPathSupport.formatHttpUrl(displayHost, actualPort);
        log.debug("Early startup HTTP host listening on {}", selfUrl);
    }

    /**
     * Atomically switches incoming HTTP requests to the full engine router, marks startup
     * progress as ready, broadcasts the final {@code ready} SSE event, and closes temporary
     * SSE responses.
     */
    public void handoffTo(Handler<HttpServerRequest> fullHandler) {
        if (fullHandler == null) {
            throw new IllegalArgumentException("fullHandler must not be null");
        }
        activeHandler.set(fullHandler);
        progress.removeListener(progressListener);
        cancelHeartbeatTimer();
        progress.markReady();
        broadcastSse(progress.snapshot(), true);
    }

    void markOwnershipTransferred() {
        ownershipTransferred.set(true);
    }

    private Router buildEarlyRouter() {
        Router router = Router.router(vertx);

        router.get("/api/v1/startup-status").handler(ctx -> {
            notifyBrowserHitOnce();
            JsonSupport.sendJson(ctx, 200, buildStatusPayload(progress.snapshot()));
        });

        router.get("/api/v1/startup-events").handler(this::handleSseStream);

        router.get("/startup-icon").handler(this::handleStartupIcon);

        Handler<RoutingContext> unavailableHandler = ctx -> {
            StartupProgress.Snapshot snap = progress.snapshot();
            Map<String, Object> body = buildStatusPayload(snap);
            body.put("status", snap.failed() ? "failed" : "starting");
            ctx.response()
                    .setStatusCode(503)
                    .putHeader("Content-Type", "application/json; charset=utf-8")
                    .putHeader("Cache-Control", "no-store")
                    .putHeader("Retry-After", "1")
                    .end(encodeJsonBuffer(body));
        };
        router.route("/api/*").handler(unavailableHandler);
        router.route("/mcp").handler(unavailableHandler);
        router.route("/mcp/*").handler(unavailableHandler);
        router.route("/endpoints").handler(unavailableHandler);
        router.route("/endpoints/*").handler(unavailableHandler);

        router.get("/*").handler(this::handleStartupPage);
        router.get("/").handler(this::handleStartupPage);
        return router;
    }

    private void handleStartupPage(RoutingContext ctx) {
        notifyBrowserHitOnce();
        String html = buildStartupHtml(progress.snapshot());
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "text/html; charset=utf-8")
                .putHeader("Cache-Control", "no-cache, no-store, must-revalidate")
                .end(Buffer.buffer(html.getBytes(StandardCharsets.UTF_8)));
    }

    private void handleStartupIcon(RoutingContext ctx) {
        byte[] png = branding.iconPngBytes();
        if (png != null && png.length > 0) {
            ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", "image/png")
                    .putHeader("Cache-Control", "no-store")
                    .end(Buffer.buffer(png));
            return;
        }
        byte[] svg = cachedLogoSvg;
        if (svg == null) {
            try (InputStream in = EarlyStartupHttpHost.class.getClassLoader().getResourceAsStream("webroot/logo.svg")) {
                if (in != null) {
                    svg = in.readAllBytes();
                    cachedLogoSvg = svg;
                }
            } catch (Exception ignored) {
            }
        }
        if (svg != null && svg.length > 0) {
            ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", "image/svg+xml")
                    .putHeader("Cache-Control", "no-store")
                    .end(Buffer.buffer(svg));
            return;
        }
        ctx.response().setStatusCode(404).end();
    }

    private void handleSseStream(RoutingContext ctx) {
        notifyBrowserHitOnce();
        HttpServerResponse resp = ctx.response();
        resp.setChunked(true)
                .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                .putHeader("Cache-Control", "no-cache, no-store")
                .putHeader("X-Accel-Buffering", "no");
        if (ctx.request().version() != HttpVersion.HTTP_2) {
            resp.putHeader("Connection", "keep-alive");
        }

        Context sockCtx = ctx.vertx().getOrCreateContext();
        sseClients.put(resp, sockCtx);
        resp.closeHandler(_ -> sseClients.remove(resp));
        resp.exceptionHandler(_ -> sseClients.remove(resp));

        StartupProgress.Snapshot snap = progress.snapshot();
        writeSseEvent(resp, snap, snap.ready());
    }

    private void broadcastSse(StartupProgress.Snapshot snap, boolean closeAfter) {
        if (sseClients.isEmpty()) {
            return;
        }
        for (Map.Entry<HttpServerResponse, Context> entry : sseClients.entrySet()) {
            HttpServerResponse resp = entry.getKey();
            Context sockCtx = entry.getValue();
            sockCtx.runOnContext(_ -> writeSseEvent(resp, snap, closeAfter));
        }
    }

    private void writeSseEvent(HttpServerResponse resp, StartupProgress.Snapshot snap, boolean closeAfter) {
        if (resp.closed() || resp.ended()) {
            sseClients.remove(resp);
            return;
        }
        try {
            String json = JsonSupport.MAPPER.writeValueAsString(buildStatusPayload(snap));
            resp.write("data: " + json + "\n\n");
            if (closeAfter) {
                sseClients.remove(resp);
                resp.end();
            }
        } catch (Throwable ignored) {
            sseClients.remove(resp);
        }
    }

    private static Buffer encodeJsonBuffer(Object payload) {
        try {
            return Buffer.buffer(JsonSupport.MAPPER.writeValueAsBytes(payload));
        } catch (Exception e) {
            return Buffer.buffer("{\"status\":\"starting\",\"ready\":false}");
        }
    }

    private Map<String, Object> buildStatusPayload(StartupProgress.Snapshot snap) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ready", snap.ready());
        map.put("failed", snap.failed());
        map.put("phase", snap.phase().name());
        map.put("message", snap.message());
        map.put("progress", snap.progressPercent());
        map.put("elapsedMs", snap.elapsedMs());
        map.put("firstLaunch", snap.firstLaunch());
        map.put("appName", branding.title());
        map.put("version", branding.version());
        if (snap.errorMessage() != null) {
            map.put("errorMessage", snap.errorMessage());
        }
        return map;
    }

    private void notifyBrowserHitOnce() {
        if (onFirstBrowserHit != null && browserHitNotified.compareAndSet(false, true)) {
            try {
                onFirstBrowserHit.run();
            } catch (Throwable ignored) {
            }
        }
    }

    private void cancelHeartbeatTimer() {
        long id = heartbeatTimerId;
        heartbeatTimerId = -1L;
        if (id != -1L && vertx != null) {
            try {
                vertx.cancelTimer(id);
            } catch (Throwable ignored) {
            }
        }
    }

    private String buildStartupHtml(StartupProgress.Snapshot snap) {
        String title = escapeHtml(branding.title());
        String version = branding.version() != null && !branding.version().isBlank()
                ? "v" + escapeHtml(branding.version().replaceFirst("^v", ""))
                : "";
        String subtitle = escapeHtml(branding.subtitle() != null ? branding.subtitle() : "");
        String message = escapeHtml(snap.message());
        int pct = Math.clamp(snap.progressPercent(), 0, 100);
        String firstLaunchBadge = snap.firstLaunch()
                ? "<span class=\"pill\">First launch setup</span>"
                : "";
        String versionBadge = version.isEmpty()
                ? ""
                : "<span class=\"pill pill-muted\">" + version + "</span>";
        String customBgStyle = branding.customBackgroundColor()
                ? "--startup-bg:" + escapeHtml(branding.backgroundColor()) + ";"
                : "";
        String customAccentStyle = branding.customAccentColor()
                ? "--startup-accent:" + escapeHtml(branding.accentColor()) + ";"
                : "";
        String rootStyleAttr = (customBgStyle + customAccentStyle).isEmpty()
                ? ""
                : " style=\"" + customBgStyle + customAccentStyle + "\"";

        String template = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <title>Starting __TITLE__…</title>
                  <script>
                    (function () {
                      var mode = "system";
                      try {
                        var stored = window.localStorage.getItem("datasheet.theme");
                        if (stored === "light" || stored === "dark") mode = stored;
                      } catch (_e) {}
                      var resolved = mode === "system"
                        ? (window.matchMedia && window.matchMedia("(prefers-color-scheme: light)").matches ? "light" : "dark")
                        : mode;
                      document.documentElement.dataset.theme = resolved;
                    })();
                  </script>
                  <style>
                    :root {
                      color-scheme: dark;
                      --bg: var(--startup-bg, #0f172a);
                      --card: rgba(30, 41, 59, 0.78);
                      --border: rgba(148, 163, 184, 0.24);
                      --text: #f1f5f9;
                      --muted: #94a3b8;
                      --accent: var(--startup-accent, #38bdf8);
                      --track: rgba(148, 163, 184, 0.24);
                      --err: #ef4444;
                    }
                    :root[data-theme="light"] {
                      color-scheme: light;
                      --bg: var(--startup-bg, #f8fafc);
                      --card: rgba(255, 255, 255, 0.94);
                      --border: rgba(15, 23, 42, 0.12);
                      --text: #0f172a;
                      --muted: #475569;
                      --accent: var(--startup-accent, #0284c7);
                      --track: rgba(15, 23, 42, 0.12);
                    }
                    * { box-sizing: border-box; }
                    body {
                      margin: 0;
                      min-height: 100vh;
                      display: grid;
                      place-items: center;
                      padding: 24px;
                      background: var(--bg);
                      color: var(--text);
                      font-family: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                    }
                    .card {
                      width: min(460px, 100%);
                      background: var(--card);
                      border: 1px solid var(--border);
                      border-radius: 18px;
                      padding: 28px;
                      box-shadow: 0 24px 60px rgba(2, 6, 23, 0.45);
                    }
                    :root[data-theme="light"] .card {
                      box-shadow: 0 18px 48px rgba(15, 23, 42, 0.12);
                    }
                    .head {
                      display: flex;
                      align-items: center;
                      gap: 16px;
                      margin-bottom: 20px;
                    }
                    .icon {
                      width: 64px;
                      height: 64px;
                      border-radius: 14px;
                      overflow: hidden;
                      flex: 0 0 auto;
                      display: flex;
                      align-items: center;
                      justify-content: center;
                    }
                    .icon img { width: 100%; height: 100%; object-fit: cover; display: block; }
                    .title-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
                    h1 { margin: 0; font-size: 21px; line-height: 1.2; letter-spacing: -0.01em; }
                    .subtitle { margin: 6px 0 0; font-size: 13px; color: var(--muted); line-height: 1.4; }
                    .pill {
                      font-size: 11px;
                      font-weight: 600;
                      padding: 2px 8px;
                      border-radius: 999px;
                      border: 1px solid rgba(56, 189, 248, 0.38);
                      background: rgba(56, 189, 248, 0.14);
                      color: var(--accent);
                    }
                    .pill-muted {
                      border-color: var(--border);
                      background: transparent;
                      color: var(--muted);
                    }
                    .status-row {
                      display: flex;
                      justify-content: space-between;
                      align-items: baseline;
                      gap: 12px;
                      font-size: 13px;
                      margin-bottom: 8px;
                    }
                    #startup-message { color: var(--text); font-weight: 500; }
                    #startup-meta { color: var(--muted); font-variant-numeric: tabular-nums; white-space: nowrap; }
                    .track {
                      width: 100%;
                      height: 7px;
                      border-radius: 999px;
                      background: var(--track);
                      overflow: hidden;
                    }
                    .fill {
                      height: 100%;
                      width: __PCT__%;
                      border-radius: 999px;
                      background: var(--accent);
                      transition: width 0.25s ease-out;
                    }
                    .error-box {
                      display: none;
                      margin-top: 16px;
                      padding: 12px 14px;
                      border-radius: 10px;
                      border: 1px solid rgba(239, 68, 68, 0.4);
                      background: rgba(239, 68, 68, 0.12);
                      color: #fca5a5;
                      font-size: 13px;
                      line-height: 1.45;
                      word-break: break-word;
                    }
                    :root[data-theme="light"] .error-box { color: #b91c1c; }
                    .card.is-failed .fill { background: var(--err); width: 100%; }
                    .card.is-failed .error-box { display: block; }
                    .actions { display: none; margin-top: 16px; justify-content: flex-end; }
                    .card.is-failed .actions { display: flex; }
                    button {
                      background: var(--accent);
                      color: #fff;
                      border: 0;
                      border-radius: 8px;
                      padding: 9px 16px;
                      font-size: 13px;
                      font-weight: 600;
                      cursor: pointer;
                    }
                    .hint {
                      margin: 14px 0 0;
                      font-size: 12px;
                      color: var(--muted);
                      line-height: 1.45;
                    }
                  </style>
                </head>
                <body__STYLE__>
                  <main id="startup-card" class="card" role="status" aria-live="polite">
                    <div class="head">
                      <div class="icon"><img src="/startup-icon" alt="__TITLE__ icon"></div>
                      <div>
                        <div class="title-row">
                          <h1>__TITLE__</h1>
                          __VER__
                          __FIRST__
                        </div>
                        <p class="subtitle">__SUBTITLE__</p>
                      </div>
                    </div>
                    <div class="status-row">
                      <span id="startup-message">__MSG__</span>
                      <span id="startup-meta">__PCT__%</span>
                    </div>
                    <div class="track" aria-hidden="true">
                      <div id="startup-fill" class="fill"></div>
                    </div>
                    <div id="startup-error" class="error-box"></div>
                    <div class="actions">
                      <button type="button" onclick="window.location.reload()">Retry</button>
                    </div>
                    <p id="startup-hint" class="hint">__HINT__</p>
                  </main>
                  <script>
                    (function () {
                      var card = document.getElementById("startup-card");
                      var msgEl = document.getElementById("startup-message");
                      var metaEl = document.getElementById("startup-meta");
                      var fillEl = document.getElementById("startup-fill");
                      var errEl = document.getElementById("startup-error");
                      var hintEl = document.getElementById("startup-hint");
                      var reloaded = false;
                      var es = null;
                      var pollTimer = null;

                      function applyState(data) {
                        if (!data || reloaded) return;
                        if (data.ready) {
                          reloaded = true;
                          if (msgEl) msgEl.textContent = "Opening application…";
                          if (metaEl) metaEl.textContent = "100%";
                          if (fillEl) fillEl.style.width = "100%";
                          if (es) try { es.close(); } catch (_e) {}
                          if (pollTimer) clearInterval(pollTimer);
                          window.location.reload();
                          return;
                        }
                        if (data.failed) {
                          if (card) card.classList.add("is-failed");
                          if (msgEl) msgEl.textContent = "Startup failed";
                          if (metaEl) metaEl.textContent = "Error";
                          if (errEl) errEl.textContent = data.errorMessage || "Unexpected startup error.";
                          if (es) try { es.close(); } catch (_e) {}
                          if (pollTimer) clearInterval(pollTimer);
                          return;
                        }
                        if (msgEl && data.message) msgEl.textContent = data.message;
                        var pct = typeof data.progress === "number" ? Math.max(0, Math.min(100, data.progress)) : 0;
                        var sec = typeof data.elapsedMs === "number" ? Math.floor(data.elapsedMs / 1000) : 0;
                        if (metaEl) metaEl.textContent = sec >= 2 ? (pct + "% · " + sec + "s") : (pct + "%");
                        if (fillEl) fillEl.style.width = pct + "%";
                        if (hintEl && data.firstLaunch) {
                          hintEl.textContent = "First launch initializes local workspace data and may take a few extra seconds.";
                        }
                      }

                      function startPolling() {
                        if (pollTimer || reloaded) return;
                        pollTimer = setInterval(function () {
                          fetch("/api/v1/startup-status", { cache: "no-store" })
                            .then(function (r) { return r && r.ok ? r.json() : null; })
                            .then(applyState)
                            .catch(function () {});
                        }, 750);
                      }

                      if (typeof EventSource === "function") {
                        try {
                          es = new EventSource("/api/v1/startup-events");
                          es.onmessage = function (ev) {
                            try { applyState(JSON.parse(ev.data)); } catch (_e) {}
                          };
                          es.onerror = function () {
                            try { es.close(); } catch (_e) {}
                            es = null;
                            startPolling();
                          };
                        } catch (_e) {
                          startPolling();
                        }
                      } else {
                        startPolling();
                      }
                    })();
                  </script>
                </body>
                </html>
                """;
        String hint = snap.firstLaunch()
                ? "First launch initializes local workspace data and may take a few extra seconds."
                : "Preparing the application. This page will switch automatically when ready.";
        return template
                .replace("__TITLE__", title)
                .replace("__STYLE__", rootStyleAttr)
                .replace("__VER__", versionBadge)
                .replace("__FIRST__", firstLaunchBadge)
                .replace("__SUBTITLE__", subtitle)
                .replace("__MSG__", message)
                .replace("__PCT__", Integer.toString(pct))
                .replace("__HINT__", escapeHtml(hint));
    }

    private static String escapeHtml(String s) {
        return HtmlXmlEscaper.escapeHtml(s);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        progress.removeListener(progressListener);
        cancelHeartbeatTimer();
        for (Map.Entry<HttpServerResponse, Context> entry : sseClients.entrySet()) {
            HttpServerResponse resp = entry.getKey();
            entry.getValue().runOnContext(_ -> {
                try {
                    if (!resp.closed() && !resp.ended()) {
                        resp.end();
                    }
                } catch (Throwable ignored) {
                }
            });
        }
        sseClients.clear();
        if (ownershipTransferred.get()) {
            return;
        }
        if (httpServer != null) {
            try {
                httpServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            } catch (Throwable e) {
                log.warn("Error closing early startup HTTP server", e);
            }
        }
        if (vertx != null) {
            try {
                vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            } catch (Throwable e) {
                log.warn("Error closing early startup Vert.x instance", e);
            }
        }
    }
}
