package org.reldb.datasheet.cell.engine.peer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.CellUri;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/**
 * REST/HTTP client for Cell-to-Cell invocations using {@code ds://} URIs.
 */
public class PeerCellClient {

    private final CellRegistry registry;
    private final HttpClient httpClient;
    private final ObjectMapper mapper;

    public PeerCellClient(CellRegistry registry) {
        this.registry = registry;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    public CellResponse invokeFunction(String rawCellUri, String functionName, Object payload) {
        CellUri uri = CellUri.parse(rawCellUri);
        Optional<String> baseUrl = registry.resolveBaseUrl(uri.getCellId());
        if (baseUrl.isEmpty()) {
            return CellResponse.failure(404, "Unknown peer Cell: " + uri.getCellId());
        }

        String targetFunction = (functionName != null && !functionName.isBlank())
                ? functionName
                : uri.getFunctionName();
        if (targetFunction == null || targetFunction.isBlank()) {
            return CellResponse.failure(400, "No target function specified for URI: " + rawCellUri);
        }

        try {
            String json = mapper.writeValueAsString(payload == null ? java.util.Map.of() : payload);
            URI endpoint = URI.create(baseUrl.get() + "/api/v1/logic/invoke/"
                    + URLEncoder.encode(targetFunction, StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            Object body = response.body().isBlank() ? null : mapper.readValue(response.body(), Object.class);
            if (response.statusCode() >= 400) {
                return CellResponse.failure(response.statusCode(), response.body());
            }
            return new CellResponse(response.statusCode(), true, body, null);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return CellResponse.failure(502, "Peer Cell communication error: " + e.getMessage());
        }
    }
}
