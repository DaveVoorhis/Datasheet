package org.reldb.datasheet.cell.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellPlugin;
import org.reldb.datasheet.cell.sdk.TriggerEvent;
import org.reldb.datasheet.cell.sdk.http.RestCellContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Lightweight HTTP listener running inside a containerized JVM worker ({@code ds-runtime-jvm}).
 *
 * <p>Receives {@link TriggerEvent} payloads over HTTP from the host Cell Engine, attaches
 * a {@link RestCellContext} pointing back to the host Cell API, executes the target
 * {@link CellPlugin}, and returns the resulting {@link ActionResponse} as JSON.</p>
 */
public final class CellWorkerMain {

    private static final Logger log = LoggerFactory.getLogger(CellWorkerMain.class);

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(env("DATASHEET_WORKER_PORT", "9090"));
        String cellId = env("DATASHEET_CELL_ID", "local-cell");
        String cellApiUrl = env("DATASHEET_CELL_API_URL", "http://host.docker.internal:8080");
        Path pluginDir = Path.of(env("DATASHEET_PLUGIN_DIR", "/plugins"));

        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        Map<String, CellPlugin> plugins = PluginJarLoader.loadFromDirectory(pluginDir);

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        server.createContext("/health", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of(
                    "status", "UP",
                    "cellId", cellId,
                    "plugins", plugins.keySet()));
            sendJson(exchange, 200, body);
        });

        server.createContext("/invoke/", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, mapper.writeValueAsBytes(Map.of("error", "Method Not Allowed")));
                return;
            }
            String pluginName = exchange.getRequestURI().getPath().substring("/invoke/".length());
            CellPlugin plugin = plugins.get(pluginName);
            if (plugin == null) {
                sendJson(exchange, 404, mapper.writeValueAsBytes(Map.of(
                        "error", "Plugin not loaded in worker: " + pluginName)));
                return;
            }
            try {
                TriggerEvent event = mapper.readValue(exchange.getRequestBody(), TriggerEvent.class);
                RestCellContext ctx = new RestCellContext(cellId, cellApiUrl, event.getDatasourceId());
                if (event.getTransactionId() != null) {
                    ctx.joinTransaction(event.getTransactionId());
                }
                plugin.onAttach(ctx);
                ActionResponse response = plugin.handleTrigger(event);
                sendJson(exchange, 200, mapper.writeValueAsBytes(response));
            } catch (Exception e) {
                log.error("Error invoking plugin {}", pluginName, e);
                byte[] err = mapper.writeValueAsBytes(ActionResponse.reject("Worker execution error: " + e.getMessage()));
                sendJson(exchange, 500, err);
            }
        });

        server.start();
        log.info("Datasheet Cell Worker started on port {} (cellId={}, apiUrl={}, plugins={})",
                port, cellId, cellApiUrl, plugins.keySet());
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
