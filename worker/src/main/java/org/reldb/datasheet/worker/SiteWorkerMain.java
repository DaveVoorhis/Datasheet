package org.reldb.datasheet.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.DatasheetTypePlugin;
import org.reldb.datasheet.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.sdk.DatasourcePlugin;
import org.reldb.datasheet.sdk.DatasourceRequest;
import org.reldb.datasheet.sdk.DatasourceResponse;
import org.reldb.datasheet.sdk.EndpointRequest;
import org.reldb.datasheet.sdk.EndpointResponse;
import org.reldb.datasheet.sdk.FormCodeBehindPlugin;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.ReportCodeBehindPlugin;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;
import org.reldb.datasheet.sdk.RestEndpointPlugin;
import org.reldb.datasheet.sdk.SdkVersion;
import org.reldb.datasheet.sdk.SemanticVersion;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.SitePlugin;
import org.reldb.datasheet.sdk.SiteResponse;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.sdk.TriggerEvent;
import org.reldb.datasheet.sdk.http.RestSiteContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight HTTP listener running inside a containerized JVM worker ({@code ds-runtime-jvm}).
 *
 * <p>Receives {@link TriggerEvent}, {@link EndpointRequest}, {@link DatasourceRequest},
 * {@link DatasheetTypeRequest}, and {@link FormEventRequest} payloads over HTTP from the
 * host Site Engine, attaches a thread-local {@link RestSiteContext} proxy pointing back to
 * the host Site API, executes the target plugin, and returns the resulting JSON payload.</p>
 */
@Slf4j
public final class SiteWorkerMain {

    private static final int MAX_BODY_BYTES = 25 * 1024 * 1024;
    private static final String HEADER_WORKER_SECRET = "X-Worker-Secret";

    static void main() throws IOException {
        String host = env("DATASHEET_WORKER_HOST", "127.0.0.1");
        int port = Integer.parseInt(env("DATASHEET_WORKER_PORT", "9090"));
        String siteId = envWithFallback("DATASHEET_SITE_ID", "DATASHEET_CELL_ID", "local-site");
        String siteApiUrl = envWithFallback("DATASHEET_SITE_API_URL", "DATASHEET_CELL_API_URL", "http://host.docker.internal:8080");
        String configuredOrigin = originOf(siteApiUrl);
        String workerSecret = envOrNull("DATASHEET_WORKER_SECRET");
        Path pluginDir = Path.of(env("DATASHEET_PLUGIN_DIR", "/plugins")).toAbsolutePath().normalize();

        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        // Lives for the worker server's lifetime and is closed in the shutdown hook below.
        @SuppressWarnings("resource")
        PluginJarLoader.LoadedBundle defaultBundle = PluginJarLoader.loadBundleFromDirectory(pluginDir);
        Map<String, SitePlugin> defaultPlugins = new ConcurrentHashMap<>(defaultBundle.plugins());
        Map<String, PluginJarLoader.LoadedBundle> artifactBundles = new ConcurrentHashMap<>();
        Map<SitePlugin, ThreadLocalSiteContext> pluginContexts = new ConcurrentHashMap<>();

        HttpServer server = HttpServer.create(new InetSocketAddress(host, port), 0);
        if ("true".equalsIgnoreCase(env("DATASHEET_WORKER_PLATFORM_THREADS", "false"))) {
            AtomicInteger seq = new AtomicInteger(1);
            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "debug-worker-http-" + seq.getAndIncrement());
                t.setDaemon(true);
                return t;
            }));
        } else {
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        }

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Shutting down Datasheet Site Worker...");
            try {
                server.stop(2);
            } catch (Throwable ignored) {
            }
            artifactBundles.values().forEach(PluginJarLoader.LoadedBundle::close);
            defaultBundle.close();
        }, "worker-shutdown"));

        server.createContext("/health", exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
                return;
            }
            Set<String> allPlugins = new LinkedHashSet<>(defaultPlugins.keySet());
            Set<String> restPlugins = new LinkedHashSet<>();
            Set<String> dsPlugins = new LinkedHashSet<>();
            Set<String> typePlugins = new LinkedHashSet<>();
            Set<String> formPlugins = new LinkedHashSet<>();
            Set<String> reportPlugins = new LinkedHashSet<>();
            collectCapabilities(defaultPlugins, allPlugins, restPlugins, dsPlugins, typePlugins, formPlugins, reportPlugins);
            artifactBundles.values().forEach(b ->
                    collectCapabilities(b.plugins(), allPlugins, restPlugins, dsPlugins, typePlugins, formPlugins, reportPlugins));

            Map<String, Object> health = new LinkedHashMap<>();
            health.put("status", "UP");
            health.put("runtime", "jvm-container");
            health.put("workerProtocol", 1);
            health.put("sdkVersion", SdkVersion.versionString());
            health.put("siteId", siteId);
            health.put("plugins", allPlugins.stream().sorted().toList());
            health.put("restEndpoints", restPlugins.stream().sorted().toList());
            health.put("datasources", dsPlugins.stream().sorted().toList());
            health.put("typePlugins", typePlugins.stream().sorted().toList());
            health.put("formPlugins", formPlugins.stream().sorted().toList());
            health.put("reportPlugins", reportPlugins.stream().sorted().toList());
            health.put("loadedArtifacts", artifactBundles.keySet().stream().sorted().toList());
            sendJson(exchange, 200, mapper.writeValueAsBytes(health));
        });

        server.createContext("/artifacts/load", exchange -> {
            if (rejectUnlessPostAndSecret(exchange, workerSecret, mapper)) {
                return;
            }
            try {
                byte[] rawBytes = readBodyLimited(exchange);
                JsonNode body = rawBytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(rawBytes);
                String artifactKey = textOrNull(body, "artifactKey");
                if (artifactKey == null) {
                    sendJson(exchange, 400, mapper.writeValueAsBytes(Map.of("error", "Missing artifactKey")));
                    return;
                }
                String safeKey = sanitizeKey(artifactKey);
                Path artifactsRoot = pluginDir.resolve("artifacts").toAbsolutePath().normalize();
                Path artifactDir = artifactsRoot.resolve(safeKey).normalize();
                if (!artifactDir.startsWith(artifactsRoot)) {
                    sendJson(exchange, 400, mapper.writeValueAsBytes(Map.of("error", "Invalid artifactKey")));
                    return;
                }
                Files.createDirectories(artifactDir);
                Path realArtifactDir = artifactDir.toRealPath();
                Path realPluginDir = pluginDir.toRealPath();

                List<Path> jarPaths = new ArrayList<>();
                String jarBase64 = textOrNull(body, "jarBase64");
                if (jarBase64 == null) {
                    jarBase64 = textOrNull(body, "contentBase64");
                }
                if (jarBase64 != null) {
                    String fileName = safeJarFileName(textOrNull(body, "fileName"), safeKey + ".jar");
                    Path jarFile = resolveConfined(realArtifactDir, fileName);
                    Files.write(jarFile, Base64.getDecoder().decode(jarBase64));
                    jarPaths.add(jarFile);
                }
                if (body.has("files") && body.get("files").isObject()) {
                    for (var entry : body.get("files").properties()) {
                        String rawName = Path.of(entry.getKey()).getFileName().toString();
                        if (rawName.endsWith(".jar")) {
                            String name = safeJarFileName(rawName, safeKey + ".jar");
                            Path target = resolveConfined(realArtifactDir, name);
                            Files.write(target, Base64.getDecoder().decode(entry.getValue().asText()));
                            jarPaths.add(target);
                        }
                    }
                }
                String jarPathStr = textOrNull(body, "jarPath");
                if (jarPathStr != null) {
                    Path candidate = Path.of(jarPathStr).toAbsolutePath().normalize();
                    if (!candidate.toString().endsWith(".jar")
                            || Files.isSymbolicLink(candidate)
                            || !Files.isRegularFile(candidate)) {
                        sendJson(exchange, 400, mapper.writeValueAsBytes(Map.of("error", "Invalid jarPath")));
                        return;
                    }
                    Path realCandidate = candidate.toRealPath();
                    if (!realCandidate.startsWith(realPluginDir)) {
                        sendJson(exchange, 403, mapper.writeValueAsBytes(
                                Map.of("error", "jarPath must reside inside DATASHEET_PLUGIN_DIR")));
                        return;
                    }
                    jarPaths.add(realCandidate);
                }
                if (jarPaths.isEmpty()) {
                    sendJson(exchange, 400, mapper.writeValueAsBytes(Map.of("error", "No JAR payload provided")));
                    return;
                }
                PluginJarLoader.LoadedBundle loaded = PluginJarLoader.loadBundleFromJarPaths(jarPaths);
                PluginJarLoader.LoadedBundle previous = artifactBundles.put(artifactKey, loaded);
                if (previous != null) {
                    previous.plugins().values().forEach(pluginContexts::remove);
                    previous.close();
                }
                int jvmRevIdx = artifactKey.indexOf(":jvm:r");
                if (artifactKey.startsWith("workspace:") && jvmRevIdx > "workspace:".length()) {
                    String prefix = artifactKey.substring(0, jvmRevIdx + ":jvm:r".length());
                    for (String existingKey : List.copyOf(artifactBundles.keySet())) {
                        if (!existingKey.equals(artifactKey) && existingKey.startsWith(prefix)) {
                            PluginJarLoader.LoadedBundle stale = artifactBundles.remove(existingKey);
                            if (stale != null) {
                                stale.plugins().values().forEach(pluginContexts::remove);
                                stale.close();
                            }
                        }
                    }
                }
                byte[] res = mapper.writeValueAsBytes(Map.of(
                        "status", "LOADED",
                        "artifactKey", artifactKey,
                        "plugins", loaded.plugins().keySet().stream().sorted().toList()));
                sendJson(exchange, 200, res);
            } catch (BodyTooLargeException e) {
                sendJson(exchange, 413, mapper.writeValueAsBytes(Map.of("error", e.getMessage())));
            } catch (IllegalArgumentException e) {
                sendJson(exchange, 400, mapper.writeValueAsBytes(Map.of("error", String.valueOf(e.getMessage()))));
            } catch (Throwable e) {
                log.error("Failed loading artifact in JVM worker", e);
                sendJson(exchange, 500, mapper.writeValueAsBytes(Map.of("error", String.valueOf(e.getMessage()))));
            }
        });

        server.createContext("/invoke/", exchange -> {
            if (rejectUnlessPostAndSecret(exchange, workerSecret, mapper)) {
                return;
            }
            String pluginName = decodePluginName(exchange, "/invoke/");
            String artifactKey = resolveArtifactKey(exchange);
            SitePlugin plugin = resolvePlugin(pluginName, artifactKey, artifactBundles, defaultPlugins);
            if (plugin == null) {
                sendJson(exchange, 404, mapper.writeValueAsBytes(Map.of(
                        "error", "Plugin not loaded in worker: " + pluginName)));
                return;
            }
            try {
                TriggerEvent event = mapper.readValue(readBodyLimited(exchange), TriggerEvent.class);
                String apiUrl = resolveSiteApiUrl(exchange, siteApiUrl);
                String authToken = resolveBearerToken(exchange, apiUrl, configuredOrigin);
                RestSiteContext ctx = new RestSiteContext(siteId, apiUrl, event.getDatasourceId(), authToken);
                ctx.setDryRun("true".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Datasheet-Dry-Run")));
                if (event.getTransactionId() != null) {
                    ctx.joinTransaction(event.getTransactionId());
                }
                ActionResponse response = withPluginContext(pluginContexts, plugin, ctx, () -> plugin.handleTrigger(event));
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (BodyTooLargeException e) {
                sendJson(exchange, 413, mapper.writeValueAsBytes(ActionResponse.reject(e.getMessage())));
            } catch (Throwable e) {
                log.error("Error invoking plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(ActionResponse.reject("Worker execution error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/endpoint/", exchange -> {
            if (rejectUnlessPostAndSecret(exchange, workerSecret, mapper)) {
                return;
            }
            String pluginName = decodePluginName(exchange, "/endpoint/");
            String artifactKey = resolveArtifactKey(exchange);
            SitePlugin plugin = resolvePlugin(pluginName, artifactKey, artifactBundles, defaultPlugins);
            if (plugin == null) {
                sendJson(exchange, 404, mapper.writeValueAsBytes(
                        EndpointResponse.error(404, "Plugin not loaded in worker: " + pluginName)));
                return;
            }
            if (!(plugin instanceof RestEndpointPlugin restPlugin)) {
                sendJson(exchange, 400, mapper.writeValueAsBytes(
                        EndpointResponse.error(400, "Plugin does not implement RestEndpointPlugin: " + pluginName)));
                return;
            }
            try {
                EndpointRequest request = mapper.readValue(readBodyLimited(exchange), EndpointRequest.class);
                String apiUrl = resolveSiteApiUrl(exchange, siteApiUrl);
                String authToken = resolveBearerToken(exchange, apiUrl, configuredOrigin);
                RestSiteContext ctx = new RestSiteContext(siteId, apiUrl, request.getDatasourceId(), authToken);
                ctx.setDryRun("true".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Datasheet-Dry-Run")));
                if (request.getTransactionId() != null) {
                    ctx.joinTransaction(request.getTransactionId());
                }
                EndpointResponse response = withPluginContext(pluginContexts, restPlugin, ctx,
                        () -> restPlugin.handleRequest(request));
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (BodyTooLargeException e) {
                sendJson(exchange, 413, mapper.writeValueAsBytes(EndpointResponse.error(413, e.getMessage())));
            } catch (Throwable e) {
                log.error("Error invoking REST endpoint plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        EndpointResponse.error(500, "Worker endpoint error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/datasource/", exchange -> {
            if (rejectUnlessPostAndSecret(exchange, workerSecret, mapper)) {
                return;
            }
            String pluginName = decodePluginName(exchange, "/datasource/");
            String artifactKey = resolveArtifactKey(exchange);
            SitePlugin plugin = resolvePlugin(pluginName, artifactKey, artifactBundles, defaultPlugins);
            if (plugin == null) {
                sendJson(exchange, 404, mapper.writeValueAsBytes(
                        DatasourceResponse.error(404, "Plugin not loaded in worker: " + pluginName)));
                return;
            }
            if (!(plugin instanceof DatasourcePlugin dsPlugin)) {
                sendJson(exchange, 400, mapper.writeValueAsBytes(
                        DatasourceResponse.error(400, "Plugin does not implement DatasourcePlugin: " + pluginName)));
                return;
            }
            try {
                DatasourceRequest request = mapper.readValue(readBodyLimited(exchange), DatasourceRequest.class);
                String apiUrl = resolveSiteApiUrl(exchange, siteApiUrl);
                String authToken = resolveBearerToken(exchange, apiUrl, configuredOrigin);
                RestSiteContext ctx = new RestSiteContext(siteId, apiUrl, request.getDatasourceId(), authToken);
                ctx.setDryRun("true".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Datasheet-Dry-Run")));
                if (request.getTransactionId() != null) {
                    ctx.joinTransaction(request.getTransactionId());
                }
                DatasourceResponse response = withPluginContext(pluginContexts, dsPlugin, ctx,
                        () -> dsPlugin.handleDatasource(request));
                if (response == null) {
                    response = DatasourceResponse.error(500, "DatasourcePlugin returned null response");
                } else if (request.getOperation() == DatasourceRequest.Operation.LIST_TABLES
                        && (response.getReadOnly() == null || response.getSupportsQuery() == null)) {
                    response = new DatasourceResponse(
                            response.getStatusCode(),
                            response.getError(),
                            response.getReadOnly() != null ? response.getReadOnly() : dsPlugin.isReadOnly(),
                            response.getSupportsQuery() != null ? response.getSupportsQuery() : dsPlugin.supportsQuery(),
                            response.getTables(),
                            response.getTableMetadata(),
                            response.getQueryResult(),
                            response.getRow(),
                            response.getAffected());
                }
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (BodyTooLargeException e) {
                sendJson(exchange, 413, mapper.writeValueAsBytes(DatasourceResponse.error(413, e.getMessage())));
            } catch (Throwable e) {
                log.error("Error invoking programmatic datasource plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        DatasourceResponse.error(500, "Worker datasource error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/type/", exchange -> {
            if (rejectUnlessPostAndSecret(exchange, workerSecret, mapper)) {
                return;
            }
            String pluginName = decodePluginName(exchange, "/type/");
            String artifactKey = resolveArtifactKey(exchange);
            SitePlugin plugin = resolvePlugin(pluginName, artifactKey, artifactBundles, defaultPlugins);
            if (plugin == null) {
                sendJson(exchange, 404, mapper.writeValueAsBytes(
                        DatasheetTypeResponse.error(404, "Plugin not loaded in worker: " + pluginName)));
                return;
            }
            if (!(plugin instanceof DatasheetTypePlugin typePlugin)) {
                sendJson(exchange, 400, mapper.writeValueAsBytes(
                        DatasheetTypeResponse.error(400, "Plugin does not implement DatasheetTypePlugin: " + pluginName)));
                return;
            }
            try {
                DatasheetTypeRequest request = mapper.readValue(readBodyLimited(exchange), DatasheetTypeRequest.class);
                String apiUrl = resolveSiteApiUrl(exchange, siteApiUrl);
                String authToken = resolveBearerToken(exchange, apiUrl, configuredOrigin);
                RestSiteContext ctx = new RestSiteContext(siteId, apiUrl, request.getDatasourceId(), authToken);
                ctx.setDryRun("true".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Datasheet-Dry-Run")));
                DatasheetTypeResponse response = withPluginContext(pluginContexts, typePlugin, ctx,
                        () -> typePlugin.handleType(request));
                if (response == null) {
                    response = DatasheetTypeResponse.error(500, "DatasheetTypePlugin returned null response");
                }
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (BodyTooLargeException e) {
                sendJson(exchange, 413, mapper.writeValueAsBytes(DatasheetTypeResponse.error(413, e.getMessage())));
            } catch (Throwable e) {
                log.error("Error invoking datasheet type plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        DatasheetTypeResponse.error(500, "Worker type error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/form/", exchange -> {
            if (rejectUnlessPostAndSecret(exchange, workerSecret, mapper)) {
                return;
            }
            String pluginName = decodePluginName(exchange, "/form/");
            String artifactKey = resolveArtifactKey(exchange);
            SitePlugin plugin = resolvePlugin(pluginName, artifactKey, artifactBundles, defaultPlugins);
            if (plugin == null) {
                sendJson(exchange, 404, mapper.writeValueAsBytes(
                        FormEventResponse.error(404, "Plugin not loaded in worker: " + pluginName)));
                return;
            }
            if (!(plugin instanceof FormCodeBehindPlugin formPlugin)) {
                sendJson(exchange, 400, mapper.writeValueAsBytes(
                        FormEventResponse.error(400, "Plugin does not implement FormCodeBehindPlugin: " + pluginName)));
                return;
            }
            try {
                FormEventRequest request = mapper.readValue(readBodyLimited(exchange), FormEventRequest.class);
                String apiUrl = resolveSiteApiUrl(exchange, siteApiUrl);
                String authToken = resolveBearerToken(exchange, apiUrl, configuredOrigin);
                RestSiteContext ctx = new RestSiteContext(siteId, apiUrl, request.getDatasourceId(), authToken);
                ctx.setDryRun("true".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Datasheet-Dry-Run")));
                if (request.getTransactionId() != null) {
                    ctx.joinTransaction(request.getTransactionId());
                }
                FormEventResponse response = withPluginContext(pluginContexts, formPlugin, ctx,
                        () -> formPlugin.handleFormEvent(request));
                if (response == null) {
                    response = FormEventResponse.ok();
                }
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (BodyTooLargeException e) {
                sendJson(exchange, 413, mapper.writeValueAsBytes(FormEventResponse.error(413, e.getMessage())));
            } catch (Throwable e) {
                log.error("Error invoking form code-behind plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        FormEventResponse.error(500, "Worker form error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/report/", exchange -> {
            if (rejectUnlessPostAndSecret(exchange, workerSecret, mapper)) {
                return;
            }
            String pluginName = decodePluginName(exchange, "/report/");
            String artifactKey = resolveArtifactKey(exchange);
            SitePlugin plugin = resolvePlugin(pluginName, artifactKey, artifactBundles, defaultPlugins);
            if (plugin == null) {
                sendJson(exchange, 404, mapper.writeValueAsBytes(
                        ReportEventResponse.error(404, "Plugin not loaded in worker: " + pluginName)));
                return;
            }
            if (!(plugin instanceof ReportCodeBehindPlugin reportPlugin)) {
                sendJson(exchange, 400, mapper.writeValueAsBytes(
                        ReportEventResponse.error(400, "Plugin does not implement ReportCodeBehindPlugin: " + pluginName)));
                return;
            }
            try {
                ReportEventRequest request = mapper.readValue(readBodyLimited(exchange), ReportEventRequest.class);
                String apiUrl = resolveSiteApiUrl(exchange, siteApiUrl);
                String authToken = resolveBearerToken(exchange, apiUrl, configuredOrigin);
                RestSiteContext ctx = new RestSiteContext(siteId, apiUrl, request.getDatasourceId(), authToken);
                ctx.setDryRun("true".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Datasheet-Dry-Run")));
                if (request.getTransactionId() != null) {
                    ctx.joinTransaction(request.getTransactionId());
                }
                ReportEventResponse response = withPluginContext(pluginContexts, reportPlugin, ctx,
                        () -> reportPlugin.handleReportEvent(request));
                if (response == null) {
                    response = ReportEventResponse.ok();
                }
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (BodyTooLargeException e) {
                sendJson(exchange, 413, mapper.writeValueAsBytes(ReportEventResponse.error(413, e.getMessage())));
            } catch (Throwable e) {
                log.error("Error invoking report code-behind plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        ReportEventResponse.error(500, "Worker report error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.start();
        log.info("Datasheet Site Worker listening on {}:{} (siteId={}, apiUrl={}, plugins={})",
                host, server.getAddress().getPort(), siteId, siteApiUrl, defaultPlugins.keySet());
    }

    @FunctionalInterface
    private interface PluginSupplier<T> {
        T get() throws Exception;
    }

    private static <T> T withPluginContext(
            Map<SitePlugin, ThreadLocalSiteContext> pluginContexts,
            SitePlugin plugin,
            SiteContext delegate,
            PluginSupplier<T> invocation) throws Exception {
        ThreadLocalSiteContext proxy = pluginContexts.computeIfAbsent(plugin, _ -> new ThreadLocalSiteContext());
        proxy.set(delegate);
        try {
            if (proxy.markAttached()) {
                try {
                    plugin.onAttach(proxy);
                } catch (Throwable t) {
                    proxy.resetAttached();
                    throw t;
                }
            }
            return invocation.get();
        } finally {
            proxy.clear();
        }
    }

    private static void collectCapabilities(
            Map<String, SitePlugin> plugins,
            Set<String> allPlugins,
            Set<String> restPlugins,
            Set<String> dsPlugins,
            Set<String> typePlugins,
            Set<String> formPlugins,
            Set<String> reportPlugins) {
        plugins.forEach((k, v) -> {
            allPlugins.add(k);
            if (v instanceof RestEndpointPlugin) restPlugins.add(k);
            if (v instanceof DatasourcePlugin) dsPlugins.add(k);
            if (v instanceof DatasheetTypePlugin) typePlugins.add(k);
            if (v instanceof FormCodeBehindPlugin) formPlugins.add(k);
            if (v instanceof ReportCodeBehindPlugin) reportPlugins.add(k);
        });
    }

    private static boolean rejectUnlessPostAndSecret(HttpExchange exchange, String workerSecret, ObjectMapper mapper)
            throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
            return true;
        }
        if (workerSecret != null) {
            String supplied = exchange.getRequestHeaders().getFirst(HEADER_WORKER_SECRET);
            if (supplied == null || !MessageDigest.isEqual(
                    workerSecret.getBytes(StandardCharsets.UTF_8),
                    supplied.getBytes(StandardCharsets.UTF_8))) {
                sendJson(exchange, 401, mapper.writeValueAsBytes(Map.of("error", "Unauthorized worker request")));
                return true;
            }
        }
        return false;
    }

    private static byte[] readBodyLimited(HttpExchange exchange) throws IOException {
        String contentLength = exchange.getRequestHeaders().getFirst("Content-Length");
        if (contentLength != null) {
            try {
                if (Long.parseLong(contentLength.trim()) > MAX_BODY_BYTES) {
                    throw new BodyTooLargeException("Request body exceeds " + MAX_BODY_BYTES + " byte limit");
                }
            } catch (NumberFormatException ignored) {
            }
        }
        try (InputStream is = exchange.getRequestBody();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) != -1) {
                total += n;
                if (total > MAX_BODY_BYTES) {
                    throw new BodyTooLargeException("Request body exceeds " + MAX_BODY_BYTES + " byte limit");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String decodePluginName(HttpExchange exchange, String prefix) {
        String rawPath = exchange.getRequestURI().getRawPath();
        String encoded = rawPath.length() > prefix.length() ? rawPath.substring(prefix.length()) : "";
        return URLDecoder.decode(encoded.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    private static String sanitizeKey(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleaned.isEmpty() || cleaned.equals(".") || cleaned.contains("..")) {
            throw new IllegalArgumentException("Invalid artifactKey: " + raw);
        }
        return cleaned;
    }

    private static String safeJarFileName(String rawName, String fallback) {
        if (rawName == null || rawName.isBlank()) {
            return fallback;
        }
        String base = Path.of(rawName).getFileName().toString();
        if (!base.endsWith(".jar") || base.contains("..")) {
            return fallback;
        }
        return base.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static Path resolveConfined(Path rootDir, String fileName) {
        Path dest = rootDir.resolve(fileName).normalize();
        if (!dest.startsWith(rootDir)) {
            throw new IllegalArgumentException("File path escapes artifact directory: " + fileName);
        }
        if (Files.isSymbolicLink(dest)) {
            throw new IllegalArgumentException("Refusing to write symlink: " + fileName);
        }
        return dest;
    }

    private static SitePlugin resolvePlugin(
            String pluginName,
            String artifactKey,
            Map<String, PluginJarLoader.LoadedBundle> artifactBundles,
            Map<String, SitePlugin> defaultPlugins) {
        if (artifactKey != null && !artifactKey.isBlank()) {
            PluginJarLoader.LoadedBundle bundle = artifactBundles.get(artifactKey);
            if (bundle != null) {
                SitePlugin found = bundle.plugins().get(pluginName);
                if (found != null) {
                    return found;
                }
            }
        }
        return defaultPlugins.get(pluginName);
    }

    private static String resolveArtifactKey(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("X-Plugin-Artifact");
        if (header != null && !header.isBlank()) {
            return header.trim();
        }
        String query = exchange.getRequestURI().getRawQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                int idx = pair.indexOf('=');
                if (idx > 0 && "artifactKey".equals(pair.substring(0, idx))) {
                    return URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }

    private static String resolveSiteApiUrl(HttpExchange exchange, String fallbackUrl) {
        String header = exchange.getRequestHeaders().getFirst("X-Site-Api-Url");
        if (header == null || header.isBlank()) {
            header = exchange.getRequestHeaders().getFirst("X-Cell-Api-Url");
        }
        if (header != null && !header.isBlank()) {
            return header.trim();
        }
        return fallbackUrl;
    }

    private static String resolveBearerToken(HttpExchange exchange, String apiUrl, String configuredOrigin) {
        String auth = exchange.getRequestHeaders().getFirst("X-Site-Auth");
        if (auth == null || auth.isBlank()) {
            auth = exchange.getRequestHeaders().getFirst("X-Cell-Auth");
        }
        if (auth == null || auth.isBlank()) {
            auth = exchange.getRequestHeaders().getFirst("Authorization");
        }
        if (auth == null || auth.isBlank()) {
            String requestOrigin = originOf(apiUrl);
            if (configuredOrigin != null && configuredOrigin.equalsIgnoreCase(requestOrigin)) {
                return envOrNull("DATASHEET_AUTH_TOKEN");
            }
            return null;
        }
        String trimmed = auth.trim();
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimmed.substring(7).trim();
        }
        return trimmed;
    }

    private static String originOf(String url) {
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return null;
            }
            int port = uri.getPort();
            if (port < 0) {
                port = "https".equalsIgnoreCase(scheme) ? 443 : 80;
            }
            return scheme.toLowerCase(Locale.ROOT) + "://" + host.toLowerCase(Locale.ROOT) + ":" + port;
        } catch (Exception e) {
            return null;
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        String val = node.get(field).asText();
        return val == null || val.isBlank() ? null : val.trim();
    }

    private static void sendJson(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=" + StandardCharsets.UTF_8.name());
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    private static String envWithFallback(String primary, String fallback, String defaultValue) {
        String value = System.getenv(primary);
        if (value != null && !value.isBlank()) {
            return value;
        }
        value = System.getenv(fallback);
        return (value == null || value.isBlank()) ? defaultValue : value;
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? defaultValue : value;
    }

    private static String envOrNull(String name) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static final class BodyTooLargeException extends RuntimeException {
        BodyTooLargeException(String message) {
            super(message);
        }
    }

    private static final class ThreadLocalSiteContext implements SiteContext {
        private final ThreadLocal<SiteContext> delegate = new ThreadLocal<>();
        private final AtomicBoolean attached = new AtomicBoolean(false);

        boolean markAttached() {
            return attached.compareAndSet(false, true);
        }

        void resetAttached() {
            attached.set(false);
        }

        void set(SiteContext ctx) {
            delegate.set(ctx);
        }

        void clear() {
            delegate.remove();
        }

        private SiteContext current() {
            SiteContext ctx = delegate.get();
            if (ctx == null) {
                throw new IllegalStateException("No active SiteContext bound to this worker thread");
            }
            return ctx;
        }

        @Override public String getSiteId() { return current().getSiteId(); }
        @Override public Optional<SemanticVersion> getEngineVersion() { return current().getEngineVersion(); }
        @Override public QueryResult executeQuery(String sql, Object... params) { return current().executeQuery(sql, params); }
        @Override public QueryResult executeQuery(String ds, String sql, Object... params) { return current().executeQuery(ds, sql, params); }
        @Override public TableMetadata getTableMetadata(String tableName) { return current().getTableMetadata(tableName); }
        @Override public TableMetadata getTableMetadata(String ds, String tableName) { return current().getTableMetadata(ds, tableName); }
        @Override public ActionResponse insertRow(String tableName, Map<String, Object> values) { return current().insertRow(tableName, values); }
        @Override public ActionResponse insertRow(String ds, String tableName, Map<String, Object> values) { return current().insertRow(ds, tableName, values); }
        @Override public ActionResponse updateRow(String tableName, String rowKey, Map<String, Object> updates) { return current().updateRow(tableName, rowKey, updates); }
        @Override public ActionResponse updateRow(String ds, String tableName, String rowKey, Map<String, Object> updates) { return current().updateRow(ds, tableName, rowKey, updates); }
        @Override public ActionResponse deleteRow(String tableName, String rowKey) { return current().deleteRow(tableName, rowKey); }
        @Override public ActionResponse deleteRow(String ds, String tableName, String rowKey) { return current().deleteRow(ds, tableName, rowKey); }
        @Override public SiteResponse callRemoteSite(String siteUri, String function, Object payload) { return current().callRemoteSite(siteUri, function, payload); }
        @Override public SiteResponse callEndpoint(String method, String siteUri, Map<String, String> queryParams, Object payload) { return current().callEndpoint(method, siteUri, queryParams, payload); }
        @Override public boolean isDryRun() { return current().isDryRun(); }
        @Override public void joinTransaction(String txId) { current().joinTransaction(txId); }
        @Override public Optional<String> getActiveTransactionId() { return current().getActiveTransactionId(); }
    }
}
