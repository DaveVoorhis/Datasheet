package org.reldb.datasheet.sdk.http;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.Getter;
import lombok.Setter;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.SemanticVersion;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.SiteResponse;
import org.reldb.datasheet.sdk.TableMetadata;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * REST/HTTP-backed {@link SiteContext} implementation.
 *
 * <p>Used inside containerized or remote Site Workers so that {@code SitePlugin} code
 * communicates transparently with the host Site Engine over HTTP(S).</p>
 */
public class RestSiteContext implements SiteContext {

    private static final int MAX_CACHE_ENTRIES = 256;
    private static final HttpClient SHARED_HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private static final ObjectMapper SHARED_OBJECT_MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private record CachedEntity(String etag, String body) {
    }

    @Getter
    private final String siteId;
    private final String siteApiBaseUrl;
    private final String defaultDatasourceId;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final LinkedHashMap<String, CachedEntity> schemaCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CachedEntity> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };
    private volatile String activeTransactionId;
    private volatile String authToken;
    @Setter
    private volatile boolean dryRun;
    private volatile SemanticVersion cachedEngineVersion;

    public RestSiteContext(String siteId, String siteApiBaseUrl, String defaultDatasourceId) {
        this(siteId, siteApiBaseUrl, defaultDatasourceId, System.getenv("DATASHEET_AUTH_TOKEN"));
    }

    public RestSiteContext(String siteId, String siteApiBaseUrl, String defaultDatasourceId, String authToken) {
        this.siteId = Objects.requireNonNull(siteId, "siteId must not be null");
        this.siteApiBaseUrl = stripTrailingSlashes(Objects.requireNonNull(siteApiBaseUrl, "siteApiBaseUrl must not be null"));
        this.defaultDatasourceId = defaultDatasourceId;
        this.authToken = (authToken == null || authToken.isBlank()) ? null : authToken.trim();
        this.httpClient = SHARED_HTTP_CLIENT;
        this.objectMapper = SHARED_OBJECT_MAPPER;
    }

    public void setAuthToken(String authToken) {
        this.authToken = (authToken == null || authToken.isBlank()) ? null : authToken.trim();
    }

    public Optional<String> getAuthToken() {
        return Optional.ofNullable(authToken);
    }

    @Override
    public boolean isDryRun() {
        return dryRun;
    }

    @Override
    public Optional<SemanticVersion> getEngineVersion() {
        SemanticVersion cached = cachedEngineVersion;
        if (cached != null) {
            return Optional.of(cached);
        }
        try {
            URI uri = URI.create(siteApiBaseUrl + "/api/v1/version");
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(5))
                    .GET();
            applyAuthHeader(req);
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 304 || response.statusCode() >= 400
                    || response.body() == null || response.body().isBlank()) {
                return Optional.empty();
            }
            Map<String, Object> parsed = objectMapper.readValue(response.body(), new TypeReference<>() {});
            Object raw = parsed.get("engineVersion");
            if (raw == null) {
                return Optional.empty();
            }
            Optional<SemanticVersion> resolved = SemanticVersion.tryParse(String.valueOf(raw));
            resolved.ifPresent(v -> cachedEngineVersion = v);
            return resolved;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return Optional.empty();
        }
    }

    @Override
    public QueryResult executeQuery(String sql, Object... params) {
        return executeQuery(requireDefaultDatasource(), sql, params);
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
            URI uri;
            if (isExternalDsDatasource(datasourceId)) {
                uri = URI.create(siteApiBaseUrl + "/api/v1/ds/" + encode(stripDsPrefix(datasourceId)) + "/query");
            } else if (isProgrammaticDatasource(datasourceId)) {
                uri = URI.create(siteApiBaseUrl + "/api/v1/programmatic/" + encode(stripProgPrefix(datasourceId)) + "/query");
            } else if (isViewsDatasource(datasourceId)) {
                uri = URI.create(siteApiBaseUrl + "/api/v1/views/query");
            } else {
                uri = URI.create(siteApiBaseUrl + "/api/v1/datasources/" + encode(datasourceId) + "/query");
            }
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            applyTxHeader(req);
            applyAuthHeader(req);
            applyDryRunHeader(req);
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new RuntimeException("Site API query failed (" + response.statusCode() + "): " + response.body());
            }
            return objectMapper.readValue(response.body(), QueryResult.class);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new RuntimeException("Failed to execute query via Site API", e);
        }
    }

    @Override
    public TableMetadata getTableMetadata(String tableName) {
        return getTableMetadata(requireDefaultDatasource(), tableName);
    }

    @Override
    public TableMetadata getTableMetadata(String datasourceId, String tableName) {
        try {
            URI uri;
            if (isRestDatasource(datasourceId)) {
                uri = URI.create(siteApiBaseUrl + "/api/v1/rest/" + encode(stripRestPrefix(datasourceId))
                        + "/resources/" + encode(tableName) + "/schema");
            } else if (isExternalDsDatasource(datasourceId)) {
                uri = URI.create(siteApiBaseUrl + "/api/v1/ds/" + encode(stripDsPrefix(datasourceId))
                        + "/tables/" + encode(tableName) + "/schema");
            } else if (isProgrammaticDatasource(datasourceId)) {
                uri = URI.create(siteApiBaseUrl + "/api/v1/programmatic/" + encode(stripProgPrefix(datasourceId))
                        + "/tables/" + encode(tableName) + "/schema");
            } else if (isFileDatasource(datasourceId)) {
                uri = URI.create(siteApiBaseUrl + "/api/v1/files/" + encode(stripFilePrefix(datasourceId))
                        + "/tables/" + encode(tableName) + "/schema");
            } else if (isViewsDatasource(datasourceId)) {
                uri = URI.create(siteApiBaseUrl + "/api/v1/views/" + encode(tableName) + "/schema");
            } else {
                uri = URI.create(siteApiBaseUrl + "/api/v1/datasources/" + encode(datasourceId)
                        + "/tables/" + encode(tableName) + "/schema");
            }
            String cacheKey = uri + "|" + authHash();
            CachedEntity cached = getCachedSchema(cacheKey);
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .GET();
            applyAuthHeader(req);
            if (cached != null) {
                req.header("If-None-Match", cached.etag());
            }
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 304) {
                if (cached != null) {
                    String refreshedEtag = response.headers().firstValue("ETag").orElse(cached.etag());
                    if (isCacheable(response.headers())) {
                        putCachedSchema(cacheKey, refreshedEtag, cached.body());
                    }
                    return objectMapper.readValue(cached.body(), TableMetadata.class);
                }
                HttpRequest.Builder retryReq = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(10))
                        .GET();
                applyAuthHeader(retryReq);
                response = httpClient.send(retryReq.build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 304) {
                    throw new RuntimeException("Site API schema lookup returned 304 Not Modified without cached representation");
                }
            }
            if (response.statusCode() >= 400) {
                throw new RuntimeException("Site API schema lookup failed (" + response.statusCode() + "): " + response.body());
            }
            String body = response.body();
            if (isCacheable(response.headers())) {
                response.headers().firstValue("ETag")
                        .filter(e -> !e.isBlank())
                        .ifPresent(etag -> putCachedSchema(cacheKey, etag, body));
            }
            return objectMapper.readValue(body, TableMetadata.class);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new RuntimeException("Failed to fetch table metadata via Site API", e);
        }
    }

    @Override
    public ActionResponse insertRow(String tableName, Map<String, Object> values) {
        return insertRow(requireDefaultDatasource(), tableName, values);
    }

    @Override
    public ActionResponse insertRow(String datasourceId, String tableName, Map<String, Object> values) {
        String basePath = rowCollectionUrl(datasourceId, tableName);
        return sendGuardedMutation("POST", basePath, values == null ? Collections.emptyMap() : values);
    }

    @Override
    public ActionResponse updateRow(String tableName, String rowKey, Map<String, Object> updates) {
        return updateRow(requireDefaultDatasource(), tableName, rowKey, updates);
    }

    @Override
    public ActionResponse updateRow(String datasourceId, String tableName, String rowKey, Map<String, Object> updates) {
        String url = rowCollectionUrl(datasourceId, tableName) + "/" + encode(rowKey);
        return sendGuardedMutation("PATCH", url, updates == null ? Collections.emptyMap() : updates);
    }

    @Override
    public ActionResponse deleteRow(String tableName, String rowKey) {
        return deleteRow(requireDefaultDatasource(), tableName, rowKey);
    }

    @Override
    public ActionResponse deleteRow(String datasourceId, String tableName, String rowKey) {
        String url = rowCollectionUrl(datasourceId, tableName) + "/" + encode(rowKey);
        return sendGuardedMutation("DELETE", url, null);
    }

    @Override
    public SiteResponse callRemoteSite(String siteUri, String function, Object payload) {
        if (dryRun) {
            return SiteResponse.failure(403, "Dry-run mode prohibits mutating remote calls");
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("siteUri", siteUri);
            body.put("function", function);
            body.put("payload", payload);
            if (activeTransactionId != null) {
                body.put("transactionId", activeTransactionId);
            }
            String json = objectMapper.writeValueAsString(body);
            URI uri = URI.create(siteApiBaseUrl + "/api/v1/peers/call");
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            applyTxHeader(req);
            applyAuthHeader(req);
            applyDryRunHeader(req);
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                return SiteResponse.failure(response.statusCode(), response.body());
            }
            return objectMapper.readValue(response.body(), SiteResponse.class);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return SiteResponse.failure(500, "Failed calling remote Site: " + e.getMessage());
        }
    }

    @Override
    public SiteResponse callEndpoint(String method, String siteUri, Map<String, String> queryParams, Object payload) {
        return callEndpoint(method, siteUri, queryParams, null, payload);
    }

    @Override
    public SiteResponse callEndpoint(
            String method,
            String siteUri,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload) {
        String normalizedMethod = method == null ? "GET" : method.trim().toUpperCase(Locale.ROOT);
        if (dryRun && !"GET".equals(normalizedMethod) && !"HEAD".equals(normalizedMethod)) {
            return SiteResponse.failure(403, "Dry-run mode prohibits non-GET remote endpoint calls");
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("method", normalizedMethod);
            body.put("siteUri", siteUri);
            if (queryParams != null && !queryParams.isEmpty()) {
                body.put("queryParams", queryParams);
            }
            if (headers != null && !headers.isEmpty()) {
                body.put("headers", headers);
            }
            if (payload != null) {
                body.put("payload", payload);
            }
            if (activeTransactionId != null) {
                body.put("transactionId", activeTransactionId);
            }
            String json = objectMapper.writeValueAsString(body);
            URI uri = URI.create(siteApiBaseUrl + "/api/v1/peers/request");
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            applyTxHeader(req);
            applyAuthHeader(req);
            applyDryRunHeader(req);
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            Map<String, String> respHeaders = extractSafeHeaders(response.headers());
            if (response.statusCode() == 304) {
                return new SiteResponse(304, true, null, null, respHeaders);
            }
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    SiteResponse parsed = objectMapper.readValue(response.body(), SiteResponse.class);
                    if (parsed.headers() == null && !respHeaders.isEmpty()) {
                        return parsed.withHeaders(respHeaders);
                    }
                    return parsed;
                } catch (Exception ignored) {
                    // Fall through to status-based wrapping
                }
            }
            if (response.statusCode() >= 400) {
                return new SiteResponse(response.statusCode(), false, null, response.body(), respHeaders);
            }
            return new SiteResponse(response.statusCode(), true, null, null, respHeaders);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return SiteResponse.failure(500, "Failed calling Site endpoint: " + e.getMessage());
        }
    }

    private CachedEntity getCachedSchema(String key) {
        synchronized (schemaCache) {
            return schemaCache.get(key);
        }
    }

    private void putCachedSchema(String key, String etag, String body) {
        if (etag == null || etag.isBlank() || body == null || body.length() > 1024 * 1024) {
            return;
        }
        synchronized (schemaCache) {
            schemaCache.put(key, new CachedEntity(etag.trim(), body));
        }
    }

    private String authHash() {
        String token = authToken;
        if (token == null || token.isBlank()) {
            return "anon";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(token.getBytes(StandardCharsets.UTF_8)), 0, 8);
        } catch (Exception e) {
            return Integer.toHexString(token.hashCode());
        }
    }

    private static boolean isCacheable(java.net.http.HttpHeaders headers) {
        if (headers == null) {
            return true;
        }
        for (String val : headers.allValues("Cache-Control")) {
            for (String directive : val.split(",")) {
                String d = directive.trim().toLowerCase(Locale.ROOT);
                if ("no-store".equals(d) || d.startsWith("no-store=")) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Map<String, String> extractSafeHeaders(java.net.http.HttpHeaders headers) {
        if (headers == null) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : headers.map().entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || key.startsWith(":") || "set-cookie".equalsIgnoreCase(key)) {
                continue;
            }
            if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                String canonical = "etag".equalsIgnoreCase(key) ? "ETag" : key;
                out.put(canonical, String.join(", ", entry.getValue()));
            }
        }
        return out;
    }

    @Override
    public void joinTransaction(String txId) {
        this.activeTransactionId = txId;
    }

    @Override
    public Optional<String> getActiveTransactionId() {
        return Optional.ofNullable(activeTransactionId);
    }

    private ActionResponse sendGuardedMutation(String method, String url, Map<String, Object> payload) {
        if (dryRun) {
            return ActionResponse.reject("Dry-run mode prohibits side-effect mutations inside hooks");
        }
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15));
            applyTxHeader(req);
            applyAuthHeader(req);
            applyDryRunHeader(req);
            if (payload != null) {
                req.header("Content-Type", "application/json");
                String json = objectMapper.writeValueAsString(payload);
                req.method(method, HttpRequest.BodyPublishers.ofString(json));
            } else {
                req.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            Map<String, Object> parsed = parseJsonMapOrEmpty(response.body());
            if (response.statusCode() == 422 || "REJECTED".equalsIgnoreCase(String.valueOf(parsed.get("status")))) {
                String reason = parsed.get("reason") != null ? String.valueOf(parsed.get("reason")) : response.body();
                return ActionResponse.reject(reason);
            }
            if (response.statusCode() >= 400) {
                String error = parsed.get("error") != null ? String.valueOf(parsed.get("error")) : response.body();
                return ActionResponse.reject("Mutation failed (" + response.statusCode() + "): " + error);
            }
            return new ActionResponse(ActionResponse.Status.APPROVED, null, parsed.get("row"), parsed);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return ActionResponse.reject("Failed executing guarded mutation via Site API: " + e.getMessage());
        }
    }

    private Map<String, Object> parseJsonMapOrEmpty(String body) {
        if (body == null || body.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(body, new TypeReference<>() {});
            return parsed == null ? Collections.emptyMap() : parsed;
        } catch (Exception ignored) {
            return Collections.emptyMap();
        }
    }

    private String rowCollectionUrl(String datasourceId, String tableName) {
        if (isRestDatasource(datasourceId)) {
            return siteApiBaseUrl + "/api/v1/rest/" + encode(stripRestPrefix(datasourceId))
                    + "/resources/" + encode(tableName) + "/rows";
        }
        if (isExternalDsDatasource(datasourceId)) {
            return siteApiBaseUrl + "/api/v1/ds/" + encode(stripDsPrefix(datasourceId))
                    + "/tables/" + encode(tableName) + "/rows";
        }
        if (isProgrammaticDatasource(datasourceId)) {
            return siteApiBaseUrl + "/api/v1/programmatic/" + encode(stripProgPrefix(datasourceId))
                    + "/tables/" + encode(tableName) + "/rows";
        }
        if (isFileDatasource(datasourceId)) {
            return siteApiBaseUrl + "/api/v1/files/" + encode(stripFilePrefix(datasourceId))
                    + "/tables/" + encode(tableName) + "/rows";
        }
        if (isViewsDatasource(datasourceId)) {
            return siteApiBaseUrl + "/api/v1/views/" + encode(tableName) + "/rows";
        }
        return siteApiBaseUrl + "/api/v1/datasources/" + encode(datasourceId)
                + "/tables/" + encode(tableName) + "/rows";
    }

    private void applyTxHeader(HttpRequest.Builder builder) {
        if (activeTransactionId != null && !activeTransactionId.isBlank()) {
            builder.header("X-Datasheet-Tx", activeTransactionId);
        }
    }

    private void applyAuthHeader(HttpRequest.Builder builder) {
        String token = authToken;
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
    }

    private void applyDryRunHeader(HttpRequest.Builder builder) {
        if (dryRun) {
            builder.header("X-Datasheet-Dry-Run", "true");
        }
    }

    private String requireDefaultDatasource() {
        if (defaultDatasourceId == null || defaultDatasourceId.isBlank()) {
            throw new IllegalStateException("No default datasource configured for this execution context");
        }
        return defaultDatasourceId;
    }

    private static boolean isRestDatasource(String datasourceId) {
        return datasourceId != null && datasourceId.toLowerCase(Locale.ROOT).startsWith("rest:");
    }

    private static String stripRestPrefix(String datasourceId) {
        return datasourceId.substring("rest:".length());
    }

    private static boolean isExternalDsDatasource(String datasourceId) {
        return datasourceId != null && datasourceId.toLowerCase(Locale.ROOT).startsWith("ds:");
    }

    private static String stripDsPrefix(String datasourceId) {
        return datasourceId.substring("ds:".length());
    }

    private static boolean isProgrammaticDatasource(String datasourceId) {
        return datasourceId != null && datasourceId.toLowerCase(Locale.ROOT).startsWith("prog:");
    }

    private static String stripProgPrefix(String datasourceId) {
        return datasourceId.substring("prog:".length());
    }

    private static boolean isFileDatasource(String datasourceId) {
        return datasourceId != null && datasourceId.toLowerCase(Locale.ROOT).startsWith("file:");
    }

    private static String stripFilePrefix(String datasourceId) {
        return datasourceId.substring("file:".length());
    }

    private static boolean isViewsDatasource(String datasourceId) {
        return datasourceId != null && "views".equalsIgnoreCase(datasourceId.trim());
    }

    private static String stripTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return end == url.length() ? url : url.substring(0, end);
    }

    private static String encode(String value) {
        return URLEncoder.encode(Objects.requireNonNullElse(value, ""), StandardCharsets.UTF_8)
                .replace("+", "%20");
    }
}
