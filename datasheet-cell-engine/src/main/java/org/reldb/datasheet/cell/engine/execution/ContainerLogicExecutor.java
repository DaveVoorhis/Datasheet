package org.reldb.datasheet.cell.engine.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.TriggerEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Delegates {@link org.reldb.datasheet.cell.sdk.CellPlugin} execution over HTTP(S) to an isolated
 * {@code datasheet-cell-worker} container ({@code ds-runtime-jvm}).
 */
public class ContainerLogicExecutor implements LogicExecutor {

    private static final Logger log = LoggerFactory.getLogger(ContainerLogicExecutor.class);

    private final String workerBaseUrl;
    private final HttpClient httpClient;
    private final ObjectMapper mapper;

    public ContainerLogicExecutor(String workerBaseUrl) {
        this.workerBaseUrl = workerBaseUrl.endsWith("/")
                ? workerBaseUrl.substring(0, workerBaseUrl.length() - 1)
                : workerBaseUrl;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    @Override
    public ActionResponse execute(String pluginName, TriggerEvent event, CellContext context) {
        try {
            String payload = mapper.writeValueAsString(event);
            URI uri = URI.create(workerBaseUrl + "/invoke/" + URLEncoder.encode(pluginName, StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                log.warn("Worker returned HTTP {} for plugin {}: {}", response.statusCode(), pluginName, response.body());
                return ActionResponse.reject("Worker error (" + response.statusCode() + "): " + response.body());
            }
            return mapper.readValue(response.body(), ActionResponse.class);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed communicating with Cell Worker at {}", workerBaseUrl, e);
            return ActionResponse.reject("Cell Worker unreachable: " + e.getMessage());
        }
    }

    @Override
    public List<String> listAvailablePlugins() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(workerBaseUrl + "/health"))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode root = mapper.readTree(response.body());
                List<String> names = new ArrayList<>();
                if (root.has("plugins") && root.get("plugins").isArray()) {
                    root.get("plugins").forEach(n -> names.add(n.asText()));
                }
                return names;
            }
        } catch (Exception e) {
            log.warn("Unable to query worker plugins at {}: {}", workerBaseUrl, e.getMessage());
        }
        return List.of();
    }
}
