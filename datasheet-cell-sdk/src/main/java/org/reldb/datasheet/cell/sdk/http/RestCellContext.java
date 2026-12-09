package org.reldb.datasheet.cell.sdk.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * REST/HTTP-backed {@link CellContext} implementation.
 *
 * <p>Used inside containerized or remote Cell Workers so that {@code CellPlugin} code
 * communicates transparently with the host Cell Engine over HTTP(S).</p>
 */
public class RestCellContext implements CellContext {

    private final String cellId;
    private final String cellApiBaseUrl;
    private final String defaultDatasourceId;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private volatile String activeTransactionId;

    public RestCellContext(String cellId, String cellApiBaseUrl, String defaultDatasourceId) {
        this.cellId = Objects.requireNonNull(cellId, "cellId must not be null");
        this.cellApiBaseUrl = stripTrailingSlash(Objects.requireNonNull(cellApiBaseUrl, "cellApiBaseUrl must not be null"));
        this.defaultDatasourceId = defaultDatasourceId;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    @Override
    public String getCellId() {
        return cellId;
    }

    @Override
    public QueryResult executeQuery(String sql, Object... params) {
        if (defaultDatasourceId == null || defaultDatasourceId.isBlank()) {
            throw new IllegalStateException("No default datasource configured for this execution context");
        }
        return executeQuery(defaultDatasourceId, sql, params);
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("sql", sql);
            body.put("params", params == null ? java.util.List.of() : Arrays.asList(params));
            if (activeTransactionId != null) {
                body.put("transactionId", activeTransactionId);
            }
            String json = objectMapper.writeValueAsString(body);
            URI uri = URI.create(cellApiBaseUrl + "/api/v1/datasources/" + encode(datasourceId) + "/query");
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new RuntimeException("Cell API query failed (" + response.statusCode() + "): " + response.body());
            }
            return objectMapper.readValue(response.body(), QueryResult.class);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new RuntimeException("Failed to execute query via Cell API", e);
        }
    }

    @Override
    public TableMetadata getTableMetadata(String tableName) {
        if (defaultDatasourceId == null || defaultDatasourceId.isBlank()) {
            throw new IllegalStateException("No default datasource configured for this execution context");
        }
        return getTableMetadata(defaultDatasourceId, tableName);
    }

    @Override
    public TableMetadata getTableMetadata(String datasourceId, String tableName) {
        try {
            URI uri = URI.create(cellApiBaseUrl + "/api/v1/datasources/"
                    + encode(datasourceId) + "/tables/" + encode(tableName) + "/schema");
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new RuntimeException("Cell API schema lookup failed (" + response.statusCode() + "): " + response.body());
            }
            return objectMapper.readValue(response.body(), TableMetadata.class);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new RuntimeException("Failed to fetch table metadata via Cell API", e);
        }
    }

    @Override
    public CellResponse callRemoteCell(String cellUri, String function, Object payload) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("cellUri", cellUri);
            body.put("function", function);
            body.put("payload", payload);
            if (activeTransactionId != null) {
                body.put("transactionId", activeTransactionId);
            }
            String json = objectMapper.writeValueAsString(body);
            URI uri = URI.create(cellApiBaseUrl + "/api/v1/peers/call");
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                return CellResponse.failure(response.statusCode(), response.body());
            }
            return objectMapper.readValue(response.body(), CellResponse.class);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return CellResponse.failure(500, "Failed calling remote Cell: " + e.getMessage());
        }
    }

    @Override
    public void joinTransaction(String txId) {
        this.activeTransactionId = txId;
    }

    @Override
    public Optional<String> getActiveTransactionId() {
        return Optional.ofNullable(activeTransactionId);
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
