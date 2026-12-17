package org.reldb.datasheet.cell.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellPlugin;
import org.reldb.datasheet.cell.sdk.DatasheetTypePlugin;
import org.reldb.datasheet.cell.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.cell.sdk.DatasourcePlugin;
import org.reldb.datasheet.cell.sdk.DatasourceRequest;
import org.reldb.datasheet.cell.sdk.DatasourceResponse;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.FormCodeBehindPlugin;
import org.reldb.datasheet.cell.sdk.FormEventRequest;
import org.reldb.datasheet.cell.sdk.FormEventResponse;
import org.reldb.datasheet.cell.sdk.RestEndpointPlugin;
import org.reldb.datasheet.cell.sdk.SdkVersion;
import org.reldb.datasheet.cell.sdk.TriggerEvent;
import org.reldb.datasheet.cell.sdk.http.RestCellContext;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Lightweight HTTP listener running inside a containerized JVM worker ({@code ds-runtime-jvm}).
 *
 * <p>Receives {@link TriggerEvent} and {@link EndpointRequest} payloads over HTTP from the
 * host Cell Engine, attaches a {@link RestCellContext} pointing back to the host Cell API,
 * executes the target {@link CellPlugin} / {@link RestEndpointPlugin}, and returns the
 * resulting JSON payload. Supports dynamic loading of Git-commit-pinned JAR artifacts via
 * {@code POST /artifacts/load} and {@code X-Plugin-Artifact}.</p>
 */
@Slf4j
public final class CellWorkerMain {

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(env("DATASHEET_WORKER_PORT", "9090"));
        String cellId = env("DATASHEET_CELL_ID", "local-cell");
        String cellApiUrl = env("DATASHEET_CELL_API_URL", "http://host.docker.internal:8080");
        Path pluginDir = Path.of(env("DATASHEET_PLUGIN_DIR", "/plugins"));

        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        Map<String, CellPlugin> defaultPlugins = new ConcurrentHashMap<>(PluginJarLoader.loadFromDirectory(pluginDir));
        Map<String, Map<String, CellPlugin>> artifactPlugins = new ConcurrentHashMap<>();

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        server.createContext("/health", exchange -> {
            Set<String> allPlugins = new LinkedHashSet<>(defaultPlugins.keySet());
            Set<String> restPlugins = new LinkedHashSet<>();
            Set<String> dsPlugins = new LinkedHashSet<>();
            Set<String> typePlugins = new LinkedHashSet<>();
            Set<String> formPlugins = new LinkedHashSet<>();
            defaultPlugins.forEach((k, v) -> {
                if (v instanceof RestEndpointPlugin) {
                    restPlugins.add(k);
                }
                if (v instanceof DatasourcePlugin) {
                    dsPlugins.add(k);
                }
                if (v instanceof DatasheetTypePlugin) {
                    typePlugins.add(k);
                }
                if (v instanceof FormCodeBehindPlugin) {
                    formPlugins.add(k);
                }
            });
            artifactPlugins.values().forEach(map -> map.forEach((k, v) -> {
                allPlugins.add(k);
                if (v instanceof RestEndpointPlugin) {
                    restPlugins.add(k);
                }
                if (v instanceof DatasourcePlugin) {
                    dsPlugins.add(k);
                }
                if (v instanceof DatasheetTypePlugin) {
                    typePlugins.add(k);
                }
                if (v instanceof FormCodeBehindPlugin) {
                    formPlugins.add(k);
                }
            }));
            Map<String, Object> health = new LinkedHashMap<>();
            health.put("status", "UP");
            health.put("runtime", "jvm-container");
            health.put("sdkVersion", SdkVersion.versionString());
            health.put("cellId", cellId);
            health.put("plugins", allPlugins.stream().sorted().toList());
            health.put("restEndpoints", restPlugins.stream().sorted().toList());
            health.put("datasources", dsPlugins.stream().sorted().toList());
            health.put("typePlugins", typePlugins.stream().sorted().toList());
            health.put("formPlugins", formPlugins.stream().sorted().toList());
            health.put("loadedArtifacts", artifactPlugins.keySet().stream().sorted().toList());
            byte[] body = mapper.writeValueAsBytes(health);
            sendJson(exchange, 200, body);
        });

        server.createContext("/artifacts/load", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
                return;
            }
            try {
                JsonNode body = mapper.readTree(exchange.getRequestBody());
                String artifactKey = textOrNull(body, "artifactKey");
                if (artifactKey == null) {
                    sendJson(exchange, 400, mapper.writeValueAsBytes(Map.of("error", "Missing artifactKey")));
                    return;
                }
                String safeKey = artifactKey.replaceAll("[^A-Za-z0-9._-]", "_");
                Path artifactDir = pluginDir.resolve("artifacts").resolve(safeKey);
                Files.createDirectories(artifactDir);

                List<Path> jarPaths = new ArrayList<>();
                String jarBase64 = textOrNull(body, "jarBase64");
                if (jarBase64 == null) {
                    jarBase64 = textOrNull(body, "contentBase64");
                }
                if (jarBase64 != null) {
                    String fileName = textOrNull(body, "fileName");
                    if (fileName == null || !fileName.endsWith(".jar")) {
                        fileName = safeKey + ".jar";
                    }
                    Path jarFile = artifactDir.resolve(Path.of(fileName).getFileName().toString());
                    Files.write(jarFile, Base64.getDecoder().decode(jarBase64));
                    jarPaths.add(jarFile);
                }
                if (body.has("files") && body.get("files").isObject()) {
                    for (var entry : body.get("files").properties()) {
                        String name = Path.of(entry.getKey()).getFileName().toString();
                        if (name.endsWith(".jar")) {
                            Path target = artifactDir.resolve(name);
                            Files.write(target, Base64.getDecoder().decode(entry.getValue().asText()));
                            jarPaths.add(target);
                        }
                    }
                }
                String jarPathStr = textOrNull(body, "jarPath");
                if (jarPathStr != null) {
                    Path p = Path.of(jarPathStr);
                    if (Files.isRegularFile(p)) {
                        jarPaths.add(p);
                    }
                }
                if (jarPaths.isEmpty()) {
                    sendJson(exchange, 400, mapper.writeValueAsBytes(Map.of("error", "No JAR payload provided")));
                    return;
                }
                Map<String, CellPlugin> loaded = PluginJarLoader.loadFromJarPaths(jarPaths);
                artifactPlugins.put(artifactKey, loaded);
                byte[] res = mapper.writeValueAsBytes(Map.of(
                        "status", "LOADED",
                        "artifactKey", artifactKey,
                        "plugins", loaded.keySet().stream().sorted().toList()));
                sendJson(exchange, 200, res);
            } catch (Throwable e) {
                log.error("Failed loading artifact in JVM worker", e);
                sendJson(exchange, 500, mapper.writeValueAsBytes(Map.of("error", String.valueOf(e.getMessage()))));
            }
        });

        server.createContext("/invoke/", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
                return;
            }
            String pluginName = URLDecoder.decode(
                    exchange.getRequestURI().getPath().substring("/invoke/".length()), StandardCharsets.UTF_8);
            String artifactKey = resolveArtifactKey(exchange);
            CellPlugin plugin = resolvePlugin(pluginName, artifactKey, artifactPlugins, defaultPlugins);
            if (plugin == null) {
                sendJson(exchange, 404, mapper.writeValueAsBytes(Map.of(
                        "error", "Plugin not loaded in worker: " + pluginName)));
                return;
            }
            try {
                TriggerEvent event = mapper.readValue(exchange.getRequestBody(), TriggerEvent.class);
                String authToken = resolveBearerToken(exchange);
                String apiUrl = resolveCellApiUrl(exchange, cellApiUrl);
                RestCellContext ctx = new RestCellContext(cellId, apiUrl, event.getDatasourceId(), authToken);
                if (event.getTransactionId() != null) {
                    ctx.joinTransaction(event.getTransactionId());
                }
                plugin.onAttach(ctx);
                ActionResponse response = plugin.handleTrigger(event);
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (Throwable e) {
                log.error("Error invoking plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(ActionResponse.reject("Worker execution error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/endpoint/", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
                return;
            }
            String pluginName = URLDecoder.decode(
                    exchange.getRequestURI().getPath().substring("/endpoint/".length()), StandardCharsets.UTF_8);
            String artifactKey = resolveArtifactKey(exchange);
            CellPlugin plugin = resolvePlugin(pluginName, artifactKey, artifactPlugins, defaultPlugins);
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
                EndpointRequest request = mapper.readValue(exchange.getRequestBody(), EndpointRequest.class);
                String authToken = resolveBearerToken(exchange);
                String apiUrl = resolveCellApiUrl(exchange, cellApiUrl);
                RestCellContext ctx = new RestCellContext(cellId, apiUrl, request.getDatasourceId(), authToken);
                if (request.getTransactionId() != null) {
                    ctx.joinTransaction(request.getTransactionId());
                }
                restPlugin.onAttach(ctx);
                EndpointResponse response = restPlugin.handleRequest(request);
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (Throwable e) {
                log.error("Error invoking REST endpoint plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        EndpointResponse.error(500, "Worker endpoint error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/datasource/", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
                return;
            }
            String pluginName = URLDecoder.decode(
                    exchange.getRequestURI().getPath().substring("/datasource/".length()), StandardCharsets.UTF_8);
            String artifactKey = resolveArtifactKey(exchange);
            CellPlugin plugin = resolvePlugin(pluginName, artifactKey, artifactPlugins, defaultPlugins);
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
                DatasourceRequest request = mapper.readValue(exchange.getRequestBody(), DatasourceRequest.class);
                String authToken = resolveBearerToken(exchange);
                String apiUrl = resolveCellApiUrl(exchange, cellApiUrl);
                RestCellContext ctx = new RestCellContext(cellId, apiUrl, request.getDatasourceId(), authToken);
                if (request.getTransactionId() != null) {
                    ctx.joinTransaction(request.getTransactionId());
                }
                dsPlugin.onAttach(ctx);
                DatasourceResponse response = dsPlugin.handleDatasource(request);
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
            } catch (Throwable e) {
                log.error("Error invoking programmatic datasource plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        DatasourceResponse.error(500, "Worker datasource error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/type/", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
                return;
            }
            String pluginName = URLDecoder.decode(
                    exchange.getRequestURI().getPath().substring("/type/".length()), StandardCharsets.UTF_8);
            String artifactKey = resolveArtifactKey(exchange);
            CellPlugin plugin = resolvePlugin(pluginName, artifactKey, artifactPlugins, defaultPlugins);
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
                DatasheetTypeRequest request = mapper.readValue(exchange.getRequestBody(), DatasheetTypeRequest.class);
                String authToken = resolveBearerToken(exchange);
                String apiUrl = resolveCellApiUrl(exchange, cellApiUrl);
                RestCellContext ctx = new RestCellContext(cellId, apiUrl, request.getDatasourceId(), authToken);
                typePlugin.onAttach(ctx);
                DatasheetTypeResponse response = typePlugin.handleType(request);
                if (response == null) {
                    response = DatasheetTypeResponse.error(500, "DatasheetTypePlugin returned null response");
                }
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (Throwable e) {
                log.error("Error invoking datasheet type plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        DatasheetTypeResponse.error(500, "Worker type error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.createContext("/form/", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
                return;
            }
            String pluginName = URLDecoder.decode(
                    exchange.getRequestURI().getPath().substring("/form/".length()), StandardCharsets.UTF_8);
            String artifactKey = resolveArtifactKey(exchange);
            CellPlugin plugin = resolvePlugin(pluginName, artifactKey, artifactPlugins, defaultPlugins);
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
                FormEventRequest request = mapper.readValue(exchange.getRequestBody(), FormEventRequest.class);
                String authToken = resolveBearerToken(exchange);
                String apiUrl = resolveCellApiUrl(exchange, cellApiUrl);
                RestCellContext ctx = new RestCellContext(cellId, apiUrl, request.getDatasourceId(), authToken);
                if (request.getTransactionId() != null) {
                    ctx.joinTransaction(request.getTransactionId());
                }
                formPlugin.onAttach(ctx);
                FormEventResponse response = formPlugin.handleFormEvent(request);
                if (response == null) {
                    response = FormEventResponse.ok();
                }
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (Throwable e) {
                log.error("Error invoking form code-behind plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(
                        FormEventResponse.error(500, "Worker form error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.start();
        log.info("Datasheet Cell Worker started on port {} (cellId={}, apiUrl={}, plugins={})",
                port, cellId, cellApiUrl, defaultPlugins.keySet());
    }

    private static CellPlugin resolvePlugin(
            String pluginName,
            String artifactKey,
            Map<String, Map<String, CellPlugin>> artifactPlugins,
            Map<String, CellPlugin> defaultPlugins) {
        if (artifactKey != null && !artifactKey.isBlank()) {
            Map<String, CellPlugin> scoped = artifactPlugins.get(artifactKey);
            if (scoped != null) {
                CellPlugin found = scoped.get(pluginName);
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

    private static String resolveCellApiUrl(HttpExchange exchange, String fallbackUrl) {
        String header = exchange.getRequestHeaders().getFirst("X-Cell-Api-Url");
        if (header != null && !header.isBlank()) {
            return header.trim();
        }
        return fallbackUrl;
    }

    private static String resolveBearerToken(HttpExchange exchange) {
        String auth = exchange.getRequestHeaders().getFirst("X-Cell-Auth");
        if (auth == null || auth.isBlank()) {
            auth = exchange.getRequestHeaders().getFirst("Authorization");
        }
        if (auth == null || auth.isBlank()) {
            return System.getenv("DATASHEET_AUTH_TOKEN");
        }
        String trimmed = auth.trim();
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimmed.substring(7).trim();
        }
        return trimmed;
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

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? defaultValue : value;
    }
}
