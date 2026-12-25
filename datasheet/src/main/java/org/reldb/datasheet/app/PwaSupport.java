package org.reldb.datasheet.app;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.report.ReportDefinition;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates Web App Manifests, scoped Service Workers, and HTML PWA metadata
 * for both The Datasheet Workbench and hosted or standalone Applications.
 */
public final class PwaSupport {

    public static final String PROP_SHORT_NAME = "pwaShortName";
    public static final String PROP_DISPLAY = "pwaDisplay";
    public static final String PROP_THEME_COLOR = "pwaThemeColor";
    public static final String PROP_BACKGROUND_COLOR = "pwaBackgroundColor";
    public static final String PROP_CATEGORIES = "pwaCategories";

    public static final String DEFAULT_DISPLAY = "standalone";
    public static final String DEFAULT_THEME_COLOR = "#0f172a";
    public static final String DEFAULT_BACKGROUND_COLOR = "#0f172a";
    public static final Set<String> ALLOWED_DISPLAY_MODES = Set.of(
            "standalone", "minimal-ui", "fullscreen", "browser");

    private static final int MAX_SHORT_NAME_LENGTH = 24;
    private static final int DERIVED_SHORT_NAME_LIMIT = 16;
    private static final int MAX_SHORTCUTS = 6;

    private static final List<String> WORKBENCH_PRECACHE_URLS = List.of(
            "/",
            "/styles.css",
            "/theme-init.js",
            "/app.js",
            "/forms-ui.js",
            "/form-expr.js",
            "/txt-editor-tools.js",
            "/derived-graph-editor.js",
            "/derived-qbe-editor.js",
            "/logo.svg",
            "/favicon.ico",
            "/manifest.webmanifest",
            "/shared/dom-utils.js",
            "/shared/modal-a11y.js",
            "/shared/datasource-meta.js",
            "/shared/endpoint-form-utils.js",
            "/shared/update-result-renderer.js",
            "/shared/filter-expression-builder.js",
            "/shared/conflict-modal.js",
            "/shared/row-editing-utils.js",
            "/icons/datasheet-icon-192.png",
            "/icons/datasheet-icon-512.png",
            "/app/pwa.js",
            "/app/theme.js",
            "/app/api.js",
            "/app/connection.js",
            "/app/dom.js",
            "/app/state.js",
            "/app/actions.js",
            "/app/constants.js",
            "/app/storage.js",
            "/app/utils.js",
            "/app/sidebar.js",
            "/app/location-bar.js",
            "/app/iam-admin.js",
            "/app/applications-panel.js",
            "/app/cm-toolbar.js",
            "/app/code-modals.js",
            "/app/code-workbench.js",
            "/vendor/codemirror/codemirror6.bundle.js",
            "/app/controllers.js",
            "/app/datasheet-workspace.js",
            "/app/derived-modal.js",
            "/app/ds-sharing.js",
            "/app/erd-viewer.js",
            "/app/file-modal.js",
            "/app/filter-utils.js",
            "/app/git-modal.js",
            "/app/grid-cells.js",
            "/app/grid-col-dnd.js",
            "/app/grid-lookups.js",
            "/app/grid-model.js",
            "/app/grid-mutations.js",
            "/app/grid-render.js",
            "/app/record-view.js",
            "/app/row-editing.js",
            "/app/iam-stream-logic.js",
            "/app/last-view.js",
            "/app/prog-modal.js",
            "/app/report-renderer.js",
            "/app/reports-panel.js",
            "/app/rest-modals.js",
            "/app/schema-modal.js",
            "/app/sql-modals.js",
            "/app/sql-sessions.js",
            "/app/try-endpoint.js",
            "/app/types-modal.js",
            "/app/types.js",
            "/app/view-state.js",
            "/app/views-loader.js",
            "/forms/actions.js",
            "/forms/code-behind.js",
            "/forms/constants.js",
            "/forms/designer-canvas.js",
            "/forms/designer-editor.js",
            "/forms/helpers.js",
            "/forms/inspector.js",
            "/forms/runtime.js",
            "/forms/subforms.js",
            "/forms/types.js",
            "/forms/widgets.js"
    );

    private static final List<String> APP_PLAYER_STATIC_PRECACHE_URLS = List.of(
            "/styles.css",
            "/theme-init.js",
            "/app-runner.js",
            "/forms-ui.js",
            "/form-expr.js",
            "/txt-editor-tools.js",
            "/shared/dom-utils.js",
            "/shared/modal-a11y.js",
            "/shared/endpoint-form-utils.js",
            "/shared/update-result-renderer.js",
            "/shared/filter-expression-builder.js",
            "/shared/conflict-modal.js",
            "/shared/row-editing-utils.js",
            "/app/constants.js",
            "/app/theme.js",
            "/app/filter-utils.js",
            "/app/report-renderer.js",
            "/app/pwa.js",
            "/forms/helpers.js",
            "/forms/constants.js",
            "/forms/runtime.js",
            "/forms/code-behind.js",
            "/forms/widgets.js",
            "/forms/subforms.js",
            "/forms/actions.js",
            "/forms/designer-editor.js",
            "/forms/designer-canvas.js",
            "/forms/inspector.js",
            "/logo.svg",
            "/favicon.ico"
    );

    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<html\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_PATTERN = Pattern.compile("<title>.*?</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern META_DESC_PATTERN = Pattern.compile("<meta\\s+id=\"app-runner-meta-description\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_APP_NAME_PATTERN = Pattern.compile("<meta\\s+id=\"app-runner-meta-app-name\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_THEME_COLOR_PATTERN = Pattern.compile("<meta\\s+id=\"app-runner-meta-theme-color\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_APPLE_TITLE_PATTERN = Pattern.compile("<meta\\s+id=\"app-runner-meta-apple-title\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_MANIFEST_PATTERN = Pattern.compile("<link\\s+id=\"app-runner-manifest\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_APPLE_ICON_PATTERN = Pattern.compile("<link\\s+id=\"app-runner-apple-touch-icon\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPLASH_CONTAINER_PATTERN = Pattern.compile("<div\\s+id=\"app-boot-splash\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPLASH_ICON_PATTERN = Pattern.compile("<img\\s+id=\"app-boot-splash-icon\"[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPLASH_TITLE_PATTERN = Pattern.compile("<div\\s+id=\"app-boot-splash-title\"[^>]*>.*?</div>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SPLASH_SUBTITLE_PATTERN = Pattern.compile("<div\\s+id=\"app-boot-splash-subtitle\"[^>]*>.*?</div>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private PwaSupport() {
    }

    public record PwaAppSettings(
            String shortName,
            String display,
            String themeColor,
            boolean customThemeColor,
            String backgroundColor,
            List<String> categories) {
    }

    public static PwaAppSettings resolveAppSettings(ApplicationDefinition app) {
        String fallbackId = app != null ? app.id() : "datasheet";
        String appName = app != null ? app.name() : "Datasheet Application";
        Map<String, Object> props = (app != null && app.properties() != null) ? app.properties() : Map.of();

        String rawShort = stringProp(props.get(PROP_SHORT_NAME));
        String shortName;
        if (rawShort != null) {
            shortName = rawShort.length() <= MAX_SHORT_NAME_LENGTH
                    ? rawShort
                    : rawShort.substring(0, MAX_SHORT_NAME_LENGTH).trim();
            if (shortName.isEmpty()) {
                shortName = deriveShortName(appName, fallbackId);
            }
        } else {
            shortName = deriveShortName(appName, fallbackId);
        }

        String rawDisplay = stringProp(props.get(PROP_DISPLAY));
        String display = DEFAULT_DISPLAY;
        if (rawDisplay != null) {
            String lower = rawDisplay.toLowerCase(Locale.ROOT);
            if (ALLOWED_DISPLAY_MODES.contains(lower)) {
                display = lower;
            }
        }

        String rawTheme = stringProp(props.get(PROP_THEME_COLOR));
        boolean customThemeColor = ApplicationIconSupport.isValidHexColor(rawTheme);
        String themeColor = customThemeColor
                ? rawTheme.trim().toLowerCase(Locale.ROOT)
                : DEFAULT_THEME_COLOR;

        String rawBg = stringProp(props.get(PROP_BACKGROUND_COLOR));
        String backgroundColor = ApplicationIconSupport.isValidHexColor(rawBg)
                ? rawBg.trim().toLowerCase(Locale.ROOT)
                : DEFAULT_BACKGROUND_COLOR;

        List<String> categories = parseCategories(props.get(PROP_CATEGORIES));
        if (categories.isEmpty()) {
            categories = List.of("business", "productivity");
        }

        return new PwaAppSettings(shortName, display, themeColor, customThemeColor, backgroundColor, categories);
    }

    public static String deriveShortName(String name, String fallbackId) {
        String source = (name != null && !name.isBlank())
                ? name.trim()
                : ((fallbackId != null && !fallbackId.isBlank()) ? fallbackId.trim() : "Datasheet");
        if (source.length() <= DERIVED_SHORT_NAME_LIMIT) {
            return source;
        }
        String[] words = source.split("\\s+");
        if (words.length > 1) {
            StringBuilder joined = new StringBuilder();
            for (String w : words) {
                if (w.isEmpty()) {
                    continue;
                }
                int nextLen = joined.isEmpty() ? w.length() : joined.length() + 1 + w.length();
                if (nextLen > DERIVED_SHORT_NAME_LIMIT) {
                    break;
                }
                if (!joined.isEmpty()) {
                    joined.append(' ');
                }
                joined.append(w);
            }
            if (!joined.isEmpty()) {
                return joined.toString();
            }
        }
        return source.substring(0, DERIVED_SHORT_NAME_LIMIT).trim();
    }

    public static String iconVersionToken(ApplicationDefinition app) {
        if (app != null && app.hasIcon()) {
            String hash = ApplicationIconSupport.shortHash(app.icon());
            if (!hash.isEmpty()) {
                return hash;
            }
        }
        return EngineVersion.versionString();
    }

    public static Map<String, Object> buildDatasheetManifest() {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("id", "/");
        manifest.put("name", "The Datasheet");
        manifest.put("short_name", "Datasheet");
        manifest.put("description", "Live Data Workbench — editable grid, views, forms, reports, and deployable applications.");
        manifest.put("start_url", "/");
        manifest.put("scope", "/");
        manifest.put("display", DEFAULT_DISPLAY);
        manifest.put("display_override", List.of("standalone", "minimal-ui"));
        manifest.put("orientation", "any");
        manifest.put("background_color", DEFAULT_BACKGROUND_COLOR);
        manifest.put("theme_color", DEFAULT_THEME_COLOR);
        manifest.put("lang", "en");
        manifest.put("categories", List.of("productivity", "developer", "utilities"));
        manifest.put("prefer_related_applications", false);
        manifest.put("icons", List.of(
                iconEntry("/icons/datasheet-icon-192.png", "192x192", ApplicationIconSupport.MIME_PNG, "any"),
                iconEntry("/icons/datasheet-icon-512.png", "512x512", ApplicationIconSupport.MIME_PNG, "any"),
                iconEntry("/icons/datasheet-icon-maskable-192.png", "192x192", ApplicationIconSupport.MIME_PNG, "maskable"),
                iconEntry("/icons/datasheet-icon-maskable-512.png", "512x512", ApplicationIconSupport.MIME_PNG, "maskable"),
                iconEntry("/logo.svg", "any", ApplicationIconSupport.MIME_SVG, "any")
        ));
        manifest.put("protocol_handlers", List.of(
                Map.of("protocol", "web+ds", "url", "/?uri=%s")
        ));
        return manifest;
    }

    public static Map<String, Object> buildApplicationManifest(
            String datasheetId,
            ApplicationDefinition app,
            ApplicationService.ResolvedApplicationForms resolved,
            boolean rootScope,
            boolean includeShortcuts) {
        if (app == null) {
            throw new IllegalArgumentException("Application must not be null");
        }
        PwaAppSettings settings = resolveAppSettings(app);
        String encodedDsId = urlEncodeSegment((datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim());
        String encodedAppId = urlEncodeSegment(app.id());
        String appBase = "/datasheets/" + encodedDsId + "/apps/" + encodedAppId;
        String basePath = rootScope ? "" : appBase;
        String startUrl = rootScope ? "/" : appBase;
        String scope = rootScope ? "/" : appBase;

        String description = (app.description() != null && !app.description().isBlank())
                ? app.description()
                : "Datasheet application (" + app.id() + ")";

        String iconVersion = urlEncodeQuery(iconVersionToken(app));
        String icon192Url = appBase + "/icons/icon-192.png?v=" + iconVersion;
        String icon512Url = appBase + "/icons/icon-512.png?v=" + iconVersion;
        String mask192Url = appBase + "/icons/icon-maskable-192.png?v=" + iconVersion;
        String mask512Url = appBase + "/icons/icon-maskable-512.png?v=" + iconVersion;

        List<Map<String, Object>> icons = new ArrayList<>(5);
        icons.add(iconEntry(icon192Url, "192x192", ApplicationIconSupport.MIME_PNG, "any"));
        icons.add(iconEntry(icon512Url, "512x512", ApplicationIconSupport.MIME_PNG, "any"));
        icons.add(iconEntry(mask192Url, "192x192", ApplicationIconSupport.MIME_PNG, "maskable"));
        icons.add(iconEntry(mask512Url, "512x512", ApplicationIconSupport.MIME_PNG, "maskable"));
        if (app.hasIcon()) {
            try {
                ApplicationIconSupport.ParsedIcon parsed = ApplicationIconSupport.parseDataUri(app.icon());
                if (ApplicationIconSupport.MIME_SVG.equalsIgnoreCase(parsed.mimeType())) {
                    icons.add(iconEntry(appBase + "/icon.svg?v=" + iconVersion, "any", ApplicationIconSupport.MIME_SVG, "any"));
                }
            } catch (IllegalArgumentException ignored) {
                // Keep raster PNG icons when custom icon metadata cannot be parsed
            }
        } else {
            icons.add(iconEntry("/logo.svg", "any", ApplicationIconSupport.MIME_SVG, "any"));
        }

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("id", startUrl);
        manifest.put("name", app.name());
        manifest.put("short_name", settings.shortName());
        manifest.put("description", description);
        manifest.put("start_url", startUrl);
        manifest.put("scope", scope);
        manifest.put("display", settings.display());
        manifest.put("display_override", DEFAULT_DISPLAY.equals(settings.display())
                ? List.of("standalone", "minimal-ui")
                : List.of(settings.display()));
        manifest.put("orientation", "any");
        manifest.put("background_color", settings.backgroundColor());
        manifest.put("theme_color", settings.themeColor());
        manifest.put("lang", "en");
        manifest.put("categories", settings.categories());
        manifest.put("prefer_related_applications", false);
        manifest.put("icons", List.copyOf(icons));

        if (includeShortcuts && resolved != null) {
            List<Map<String, Object>> shortcuts = buildAppShortcuts(resolved, basePath, icon192Url);
            if (!shortcuts.isEmpty()) {
                manifest.put("shortcuts", shortcuts);
            }
        }
        return manifest;
    }

    private static List<Map<String, Object>> buildAppShortcuts(
            ApplicationService.ResolvedApplicationForms resolved,
            String basePath,
            String shortcutIconUrl) {
        Map<String, String> formTitles = new LinkedHashMap<>();
        for (FormDefinition form : resolved.forms()) {
            formTitles.put(form.id().toLowerCase(Locale.ROOT),
                    (form.title() != null && !form.title().isBlank()) ? form.title() : form.id());
        }
        Map<String, String> reportTitles = new LinkedHashMap<>();
        for (ReportDefinition report : resolved.reports()) {
            reportTitles.put(report.id().toLowerCase(Locale.ROOT),
                    (report.title() != null && !report.title().isBlank()) ? report.title() : report.id());
        }

        List<Map<String, Object>> shortcutIcons = List.of(
                iconEntry(shortcutIconUrl, "192x192", ApplicationIconSupport.MIME_PNG, null));

        List<Map<String, Object>> shortcuts = new ArrayList<>();
        for (String formId : resolved.navigableFormIds()) {
            if (shortcuts.size() >= MAX_SHORTCUTS) {
                break;
            }
            String label = formTitles.getOrDefault(formId.toLowerCase(Locale.ROOT), formId);
            Map<String, Object> sc = new LinkedHashMap<>();
            sc.put("name", label);
            sc.put("short_name", deriveShortName(label, formId));
            sc.put("url", basePath + "/forms/" + urlEncodeSegment(formId));
            sc.put("icons", shortcutIcons);
            shortcuts.add(sc);
        }
        for (String reportId : resolved.navigableReportIds()) {
            if (shortcuts.size() >= MAX_SHORTCUTS) {
                break;
            }
            String label = reportTitles.getOrDefault(reportId.toLowerCase(Locale.ROOT), reportId);
            Map<String, Object> sc = new LinkedHashMap<>();
            sc.put("name", label);
            sc.put("short_name", deriveShortName(label, reportId));
            sc.put("url", basePath + "/reports/" + urlEncodeSegment(reportId));
            sc.put("icons", shortcutIcons);
            shortcuts.add(sc);
        }
        return List.copyOf(shortcuts);
    }

    public static String buildWorkbenchServiceWorker(String engineVersion) {
        String ver = (engineVersion == null || engineVersion.isBlank())
                ? EngineVersion.versionString()
                : engineVersion.trim();
        String cachePrefix = "datasheet-workbench-";
        String cacheName = cachePrefix + sanitizeCacheToken(ver);
        return buildServiceWorkerScript(
                cachePrefix,
                cacheName,
                "/",
                "The Datasheet",
                WORKBENCH_PRECACHE_URLS,
                true);
    }

    public static String buildApplicationServiceWorker(
            String datasheetId,
            ApplicationDefinition app,
            boolean rootScope,
            String engineVersion) {
        if (app == null) {
            throw new IllegalArgumentException("Application must not be null");
        }
        String ver = (engineVersion == null || engineVersion.isBlank())
                ? EngineVersion.versionString()
                : engineVersion.trim();
        String encodedDsId = urlEncodeSegment((datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim());
        String encodedAppId = urlEncodeSegment(app.id());
        String appBase = "/datasheets/" + encodedDsId + "/apps/" + encodedAppId;
        String startUrl = rootScope ? "/" : appBase;
        String manifestUrl = rootScope ? "/manifest.webmanifest" : appBase + "/manifest.webmanifest";
        String iconV = urlEncodeQuery(iconVersionToken(app));

        List<String> precache = new ArrayList<>(APP_PLAYER_STATIC_PRECACHE_URLS.size() + 4);
        precache.add(startUrl);
        precache.addAll(APP_PLAYER_STATIC_PRECACHE_URLS);
        precache.add(manifestUrl);
        precache.add(appBase + "/icons/icon-192.png?v=" + iconV);
        precache.add(appBase + "/icons/icon-512.png?v=" + iconV);

        String cachePrefix = "datasheet-app-" + sanitizeCacheToken(encodedDsId + "-" + app.id()) + "--";
        String cacheName = cachePrefix + sanitizeCacheToken(ver + "-" + app.version() + "-" + iconVersionToken(app));
        return buildServiceWorkerScript(
                cachePrefix,
                cacheName,
                startUrl,
                app.name(),
                precache,
                false);
    }

    private static String buildServiceWorkerScript(
            String cachePrefix,
            String cacheName,
            String startUrl,
            String appTitle,
            List<String> precacheUrls,
            boolean isWorkbenchSw) {
        String precacheJson = toJsonLiteral(precacheUrls);
        String prefixLiteral = toJsonLiteral(cachePrefix);
        String nameLiteral = toJsonLiteral(cacheName);
        String startUrlLiteral = toJsonLiteral(startUrl);
        String titleLiteral = toJsonLiteral(appTitle);
        String skipForeignAppsGuard = isWorkbenchSw
                ? """
                      if (url.pathname === "/app.html" || /^\\/datasheets\\/[^\\/]+\\/apps(?:\\/|$)/i.test(url.pathname)) {
                        return;
                      }
                """
                : "";

        return """
                /* Generated by Datasheet PwaSupport */
                const CACHE_PREFIX = %s;
                const CACHE_NAME = %s;
                const START_URL = %s;
                const APP_TITLE = %s;
                const PRECACHE_URLS = %s;

                function isStaticAssetPath(pathname) {
                  if (pathname.startsWith("/vendor/")
                      || pathname.startsWith("/icons/")
                      || /^\\/datasheets\\/[^\\/]+\\/apps\\/[^\\/]+\\/(?:icons\\/.*|icon\\.svg|manifest\\.webmanifest)$/i.test(pathname)) {
                    return true;
                  }
                  return /\\.(?:js|mjs|css|svg|png|ico|jpg|jpeg|webp|gif|woff2?|webmanifest)$/i.test(pathname);
                }

                function offlineFallbackHtml() {
                  const safeTitle = String(APP_TITLE || "The Datasheet")
                    .replace(/&/g, "&amp;")
                    .replace(/</g, "&lt;")
                    .replace(/>/g, "&gt;")
                    .replace(/"/g, "&quot;");
                  return `<!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <title>${safeTitle} — Offline</title>
                  <style>
                    body { margin: 0; font-family: system-ui, -apple-system, sans-serif; background: #0f172a; color: #e2e8f0; display: grid; place-items: center; min-height: 100vh; padding: 24px; }
                    .card { max-width: 440px; width: 100%%; background: #1e293b; border: 1px solid #334155; border-radius: 14px; padding: 24px; box-shadow: 0 20px 50px rgba(0,0,0,0.45); }
                    h1 { margin: 0 0 8px 0; font-size: 20px; color: #f8fafc; }
                    p { margin: 0 0 18px 0; font-size: 14px; line-height: 1.5; color: #94a3b8; }
                    button { background: #0284c7; color: #fff; border: 0; border-radius: 8px; padding: 10px 16px; font-size: 14px; font-weight: 600; cursor: pointer; }
                    button:hover { background: #0369a1; }
                  </style>
                </head>
                <body>
                  <main class="card">
                    <h1>${safeTitle}</h1>
                    <p>The Datasheet Cell Engine is currently unreachable or offline. Cached shell assets are unavailable for this route right now.</p>
                    <button type="button" onclick="window.location.reload()">Retry Connection</button>
                  </main>
                  <script>
                    (function () {
                      var timer = setInterval(function () {
                        fetch("/api/v1/startup-status", { cache: "no-store" })
                          .then(function (r) {
                            if (r && (r.ok || r.status === 503)) {
                              clearInterval(timer);
                              window.location.reload();
                            }
                          })
                          .catch(function () {});
                      }, 1500);
                    })();
                  </script>
                </body>
                </html>`;
                }

                self.addEventListener("install", (event) => {
                  event.waitUntil((async () => {
                    const cache = await caches.open(CACHE_NAME);
                    await Promise.all(PRECACHE_URLS.map(async (url) => {
                      try {
                        const req = new Request(url, {
                          headers: { "X-Datasheet-SW-Precache": "1" },
                          cache: "reload"
                        });
                        const res = await fetch(req);
                        if (res && res.ok) {
                          await cache.put(url, res);
                        }
                      } catch (_err) {
                        // Best-effort precache
                      }
                    }));
                    await self.skipWaiting();
                  })());
                });

                self.addEventListener("activate", (event) => {
                  event.waitUntil((async () => {
                    const keys = await caches.keys();
                    await Promise.all(
                      keys
                        .filter((k) => k.startsWith(CACHE_PREFIX) && k !== CACHE_NAME)
                        .map((k) => caches.delete(k))
                    );
                    await self.clients.claim();
                  })());
                });

                self.addEventListener("message", (event) => {
                  if (event && event.data && event.data.type === "SKIP_WAITING") {
                    self.skipWaiting();
                  }
                });

                self.addEventListener("fetch", (event) => {
                  if (event.request.method !== "GET") {
                    return;
                  }
                  const url = new URL(event.request.url);
                  if (url.origin !== self.location.origin) {
                    return;
                  }
                  if (url.pathname.startsWith("/api/")
                      || url.pathname === "/mcp"
                      || url.pathname.startsWith("/mcp/")
                      || url.pathname === "/sw.js"
                      || /^\\/datasheets\\/[^\\/]+\\/(api|mcp|endpoints|ws|stream)(\\/|$)/i.test(url.pathname)
                      || /^\\/datasheets\\/[^\\/]+\\/apps\\/[^\\/]+\\/sw\\.js$/i.test(url.pathname)) {
                    return;
                  }
                %s
                  if (event.request.mode === "navigate") {
                    event.respondWith((async () => {
                      const cache = await caches.open(CACHE_NAME);
                      try {
                        const res = await fetch(event.request);
                        if (res && res.ok) {
                          await cache.put(event.request, res.clone());
                          if (url.pathname === START_URL) {
                            await cache.put(START_URL, res.clone());
                          }
                        }
                        return res;
                      } catch (_err) {
                        const exact = await cache.match(event.request);
                        if (exact) {
                          return exact;
                        }
                        const shell = await cache.match(START_URL);
                        if (shell) {
                          return shell;
                        }
                        return new Response(offlineFallbackHtml(), {
                          status: 503,
                          headers: { "Content-Type": "text/html; charset=utf-8" }
                        });
                      }
                    })());
                    return;
                  }

                  if (isStaticAssetPath(url.pathname)) {
                    event.respondWith((async () => {
                      const cache = await caches.open(CACHE_NAME);
                      try {
                        const res = await fetch(event.request);
                        if (res && res.ok) {
                          await cache.put(event.request, res.clone());
                        }
                        return res;
                      } catch (_err) {
                        const cached = await cache.match(event.request);
                        if (cached) {
                          return cached;
                        }
                        return new Response("", { status: 503 });
                      }
                    })());
                  }
                });
                """.formatted(prefixLiteral, nameLiteral, startUrlLiteral, titleLiteral, precacheJson, skipForeignAppsGuard);
    }

    public static String injectAppShellMetadata(
            String templateHtml,
            String datasheetId,
            ApplicationDefinition app,
            boolean rootScope) {
        if (templateHtml == null || app == null) {
            return templateHtml;
        }
        PwaAppSettings settings = resolveAppSettings(app);
        String resolvedDsId = (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim();
        String encodedDsId = urlEncodeSegment(resolvedDsId);
        String encodedAppId = urlEncodeSegment(app.id());
        String appBase = "/datasheets/" + encodedDsId + "/apps/" + encodedAppId;
        String manifestUrl = rootScope ? "/manifest.webmanifest" : appBase + "/manifest.webmanifest";
        String swUrl = rootScope ? "/sw.js" : appBase + "/sw.js";
        String swScope = rootScope ? "/" : appBase;
        String appleIconUrl = appBase + "/icons/icon-180.png?v=" + urlEncodeQuery(iconVersionToken(app));
        String description = (app.description() != null && !app.description().isBlank())
                ? app.description()
                : "Datasheet application (" + app.id() + ")";

        String htmlTag = "<html lang=\"en\""
                + " data-pwa-datasheet-id=\"" + escapeHtml(resolvedDsId) + "\""
                + " data-pwa-app-id=\"" + escapeHtml(app.id()) + "\""
                + " data-pwa-root-scope=\"" + rootScope + "\""
                + " data-pwa-sw-url=\"" + escapeHtml(swUrl) + "\""
                + " data-pwa-sw-scope=\"" + escapeHtml(swScope) + "\">";

        String themeMetaTag = settings.customThemeColor()
                ? "<meta id=\"app-runner-meta-theme-color\" name=\"theme-color\" content=\""
                        + escapeHtml(settings.themeColor())
                        + "\" data-theme-color-custom=\"" + escapeHtml(settings.themeColor()) + "\">"
                : "<meta id=\"app-runner-meta-theme-color\" name=\"theme-color\" content=\""
                        + escapeHtml(settings.themeColor())
                        + "\" data-theme-color-auto=\"true\">";

        String out = templateHtml;
        out = replaceFirst(out, HTML_TAG_PATTERN, htmlTag);
        out = replaceFirst(out, TITLE_PATTERN, "<title>" + escapeHtml(app.name()) + "</title>");
        out = replaceFirst(out, META_DESC_PATTERN,
                "<meta id=\"app-runner-meta-description\" name=\"description\" content=\"" + escapeHtml(description) + "\">");
        out = replaceFirst(out, META_APP_NAME_PATTERN,
                "<meta id=\"app-runner-meta-app-name\" name=\"application-name\" content=\"" + escapeHtml(app.name()) + "\">");
        out = replaceFirst(out, META_THEME_COLOR_PATTERN, themeMetaTag);
        out = replaceFirst(out, META_APPLE_TITLE_PATTERN,
                "<meta id=\"app-runner-meta-apple-title\" name=\"apple-mobile-web-app-title\" content=\"" + escapeHtml(settings.shortName()) + "\">");
        out = replaceFirst(out, LINK_MANIFEST_PATTERN,
                "<link id=\"app-runner-manifest\" rel=\"manifest\" href=\"" + escapeHtml(manifestUrl) + "\">");
        out = replaceFirst(out, LINK_APPLE_ICON_PATTERN,
                "<link id=\"app-runner-apple-touch-icon\" rel=\"apple-touch-icon\" sizes=\"180x180\" href=\"" + escapeHtml(appleIconUrl) + "\">");

        SplashSupport.SplashConfig splash = SplashSupport.resolveForApplication(datasheetId, app);
        String splashClasses = splash.enabled() ? "boot-splash" : "boot-splash hidden";
        StringBuilder splashStyle = new StringBuilder();
        if (splash.customBackgroundColor()) {
            splashStyle.append("--splash-bg:").append(escapeHtml(splash.backgroundColor())).append(';');
        }
        if (splash.customAccentColor()) {
            splashStyle.append("--splash-accent:").append(escapeHtml(splash.accentColor())).append(';');
        }
        String splashStyleAttr = splashStyle.isEmpty() ? "" : (" style=\"" + splashStyle + "\"");
        out = replaceFirst(out, SPLASH_CONTAINER_PATTERN,
                "<div id=\"app-boot-splash\" class=\"" + splashClasses + "\""
                        + splashStyleAttr
                        + " role=\"status\" aria-live=\"polite\" aria-label=\"Loading " + escapeHtml(app.name()) + "\">");
        out = replaceFirst(out, SPLASH_ICON_PATTERN,
                "<img id=\"app-boot-splash-icon\" src=\"" + escapeHtml(splash.iconDataUri())
                        + "\" alt=\"" + escapeHtml(app.name()) + " icon\">");
        out = replaceFirst(out, SPLASH_TITLE_PATTERN,
                "<div id=\"app-boot-splash-title\" class=\"boot-splash-title\">" + escapeHtml(app.name()) + "</div>");
        out = replaceFirst(out, SPLASH_SUBTITLE_PATTERN,
                "<div id=\"app-boot-splash-subtitle\" class=\"boot-splash-subtitle\">" + escapeHtml(splash.message()) + "</div>");
        return out;
    }

    private static String replaceFirst(String input, Pattern pattern, String replacement) {
        Matcher matcher = pattern.matcher(input);
        if (!matcher.find()) {
            return input;
        }
        return matcher.replaceFirst(Matcher.quoteReplacement(replacement));
    }

    private static Map<String, Object> iconEntry(String src, String sizes, String type, String purpose) {
        Map<String, Object> icon = new LinkedHashMap<>();
        icon.put("src", src);
        icon.put("sizes", sizes);
        icon.put("type", type);
        if (purpose != null && !purpose.isBlank()) {
            icon.put("purpose", purpose);
        }
        return icon;
    }

    private static List<String> parseCategories(Object raw) {
        if (raw == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null) {
                    String clean = String.valueOf(item).trim().toLowerCase(Locale.ROOT);
                    if (!clean.isEmpty() && !out.contains(clean)) {
                        out.add(clean);
                    }
                }
            }
        } else if (raw instanceof String str && !str.isBlank()) {
            for (String part : str.split(",")) {
                String clean = part.trim().toLowerCase(Locale.ROOT);
                if (!clean.isEmpty() && !out.contains(clean)) {
                    out.add(clean);
                }
            }
        }
        return List.copyOf(out);
    }

    private static String stringProp(Object value) {
        if (value == null) {
            return null;
        }
        String str = String.valueOf(value).trim();
        return str.isEmpty() ? null : str;
    }

    private static String sanitizeCacheToken(String raw) {
        String cleaned = raw == null ? "" : raw.trim().replaceAll("[^A-Za-z0-9._-]+", "-");
        return cleaned.isEmpty() ? "v1" : cleaned;
    }

    private static String urlEncodeSegment(String raw) {
        return URLEncoder.encode(raw == null ? "" : raw, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String urlEncodeQuery(String raw) {
        return URLEncoder.encode(raw == null ? "" : raw, StandardCharsets.UTF_8);
    }

    private static String toJsonLiteral(Object value) {
        try {
            return JsonSupport.MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed serializing PWA script literal", e);
        }
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
