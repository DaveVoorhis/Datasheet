package org.reldb.datasheet.peer;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Setter;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.iam.IamContext;
import org.reldb.datasheet.store.DatasheetContext;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.util.HttpEtagCache;
import org.reldb.datasheet.util.UrlPathSupport;
import org.reldb.datasheet.sdk.CellResponse;
import org.reldb.datasheet.sdk.CellUri;

import java.io.Closeable;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * REST/HTTP client for Cell-to-Cell and Cell-to-REST invocations using canonical
 * {@code ds://<cellId>/datasheets/<dsId>/...} URIs, including 2PC participant phase
 * callbacks and Bearer JWT propagation.
 */
public class PeerCellClient implements Closeable {

    public record ParticipantPhaseResponse(boolean ok, String vote, String message) {
    }

    public record TxDecisionResponse(boolean reachable, String state, String message) {
    }

    private final Function<String, Optional<String>> peerUrlResolver;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final String localCellId;
    private final Function<String, DatasheetRuntime> localRuntimeLookup;
    @Setter
    private volatile TransactionCoordinator transactionCoordinator;

    /**
     * Per-datasheet peer client backed by a datasheet's own {@link CellRegistry}
     * and optional same-cell {@link DatasheetRuntime} lookup for local fast-paths across datasheets.
     */
    public PeerCellClient(
            CellRegistry registry,
            String localCellId,
            Function<String, DatasheetRuntime> localRuntimeLookup) {
        this(registry::resolveBaseUrl, localCellId, localRuntimeLookup);
    }

    /**
     * Cell-level peer client (e.g. for 2PC recovery/callbacks) resolving peer URLs via a resolver function.
     */
    public PeerCellClient(
            Function<String, Optional<String>> peerUrlResolver,
            String localCellId,
            Function<String, DatasheetRuntime> localRuntimeLookup) {
        this.peerUrlResolver = peerUrlResolver;
        this.localCellId = localCellId;
        this.localRuntimeLookup = localRuntimeLookup;
    }

    public CellResponse invokeFunction(String rawCellUri, String functionName, Object payload) {
        CellUri uri = CellUri.parse(rawCellUri);
        if (!uri.hasDatasheetScope()) {
            return CellResponse.failure(400,
                    "URI must include datasheet scope (ds://<cellId>/datasheets/<dsId>/...): " + rawCellUri);
        }
        if (uri.isEndpointUri() || uri.isRestResourceUri() || uri.isResourceUri()) {
            return callEndpoint("POST", rawCellUri, Collections.emptyMap(), payload, null);
        }
        Optional<String> baseUrl = resolveBaseUrl(uri.getCellId());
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
            String dsBase = baseUrl.get() + "/datasheets/" + UrlPathSupport.encodePathSegment(uri.getDatasheetId());
            String json = JsonSupport.MAPPER.writeValueAsString(payload == null ? Map.of() : payload);
            URI endpoint = URI.create(dsBase + "/api/v1/logic/invoke/"
                    + UrlPathSupport.encodePathSegment(targetFunction));
            HttpRequest.Builder req = HttpRequest.newBuilder(endpoint)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            applyAuth(req);
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            Object body = parseBody(response.body());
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

    public CellResponse callEndpoint(
            String method,
            String rawCellUri,
            Map<String, String> queryParams,
            Object payload,
            String txId) {
        return callEndpoint(method, rawCellUri, queryParams, null, payload, txId);
    }

    public CellResponse callEndpoint(
            String method,
            String rawCellUri,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload,
            String txId) {
        CellUri uri = CellUri.parse(rawCellUri);
        if (!uri.hasDatasheetScope()) {
            return CellResponse.failure(400,
                    "URI must include datasheet scope (ds://<cellId>/datasheets/<dsId>/...): " + rawCellUri);
        }
        String targetDsId = uri.getDatasheetId();
        String verb = (method == null || method.isBlank()) ? "GET" : method.toUpperCase(Locale.ROOT);

        Map<String, String> mergedQuery = new LinkedHashMap<>(uri.getQueryParams());
        if (queryParams != null) {
            mergedQuery.putAll(queryParams);
        }
        Map<String, String> safeHeaders = filterAllowedOutboundHeaders(headers);

        boolean isLocalCell = localCellId != null && localCellId.equalsIgnoreCase(uri.getCellId());

        if (isLocalCell && localRuntimeLookup != null) {
            DatasheetRuntime targetRt;
            try {
                targetRt = localRuntimeLookup.apply(targetDsId);
            } catch (Exception e) {
                return CellResponse.failure(404, "Datasheet not found: " + targetDsId);
            }
            if (targetRt != null) {
                // Direct in-process fast-path for local external REST connectors
                if (uri.isRestResourceUri() && targetRt.getRestDataService() != null) {
                    try {
                        return DatasheetContext.withRuntime(targetRt, () ->
                                targetRt.getRestDataService().rawRequest(
                                        uri.getRestDatasourceId(), verb, uri.getRestRelativePath(),
                                        mergedQuery, safeHeaders, payload, txId));
                    } catch (Exception e) {
                        return CellResponse.failure(500, "Local REST invocation failed: " + e.getMessage());
                    }
                }
                // Direct in-process fast-path for local hosted REST endpoints
                if (uri.isEndpointUri() && targetRt.getEndpointDispatcher() != null) {
                    String rawBody = null;
                    if (payload != null) {
                        try {
                            rawBody = JsonSupport.MAPPER.writeValueAsString(payload);
                        } catch (Exception ignored) {
                            rawBody = String.valueOf(payload);
                        }
                    }
                    final String finalRawBody = rawBody;
                    try {
                        var epRes = DatasheetContext.withRuntime(targetRt, () ->
                                targetRt.getEndpointDispatcher().dispatch(
                                        verb, uri.getEndpointPath(), mergedQuery, safeHeaders, payload, finalRawBody, txId));
                        Map<String, String> epHeaders = epRes.getHeaders().isEmpty() ? null : epRes.getHeaders();
                        if (epRes.getStatusCode() >= 400) {
                            return new CellResponse(epRes.getStatusCode(), false, epRes.getBody(), String.valueOf(epRes.getBody()), epHeaders);
                        }
                        return new CellResponse(epRes.getStatusCode(), true, epRes.getBody(), null, epHeaders);
                    } catch (Exception e) {
                        return CellResponse.failure(500, "Local endpoint invocation failed: " + e.getMessage());
                    }
                }
            }
        }

        Optional<String> baseUrl = resolveBaseUrl(uri.getCellId());
        if (baseUrl.isEmpty()) {
            return CellResponse.failure(404, "Unknown peer Cell: " + uri.getCellId());
        }

        if (txId != null && !txId.isBlank() && !isLocalCell && transactionCoordinator != null) {
            transactionCoordinator.enlistIfManaged(txId, uri.getCellId());
        }

        String dsBase = baseUrl.get() + "/datasheets/" + UrlPathSupport.encodePathSegment(targetDsId);
        try {
            if (uri.isRestResourceUri()) {
                String restDsId = uri.getRestDatasourceId();
                if (restDsId == null || restDsId.isBlank()) {
                    return CellResponse.failure(400, "Missing REST datasource id in URI: " + rawCellUri);
                }
                Map<String, Object> proxyBody = new LinkedHashMap<>();
                proxyBody.put("method", verb);
                proxyBody.put("path", uri.getRestRelativePath());
                proxyBody.put("queryParams", mergedQuery);
                if (!safeHeaders.isEmpty()) {
                    proxyBody.put("headers", safeHeaders);
                }
                proxyBody.put("body", payload);
                URI target = URI.create(dsBase + "/api/v1/rest/"
                        + UrlPathSupport.encodePathSegment(restDsId) + "/proxy");
                HttpRequest.Builder req = HttpRequest.newBuilder(target)
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(15))
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(proxyBody)));
                applyAuth(req);
                if (txId != null && !txId.isBlank()) {
                    req.header("X-Datasheet-Tx", txId);
                }
                HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
                Map<String, String> respHeaders = HttpEtagCache.extractSafeHeaders(response.headers());
                if (response.body() != null && !response.body().isBlank()) {
                    try {
                        CellResponse parsedResp = JsonSupport.MAPPER.readValue(response.body(), CellResponse.class);
                        if (parsedResp.headers() == null && !respHeaders.isEmpty()) {
                            return parsedResp.withHeaders(respHeaders);
                        }
                        return parsedResp;
                    } catch (Exception ignored) {
                        // Fall through
                    }
                }
                return new CellResponse(
                        response.statusCode(),
                        response.statusCode() < 400,
                        response.statusCode() == 304 ? null : parseBody(response.body()),
                        null,
                        respHeaders);
            }

            String targetPath;
            if (uri.isResourceUri()) {
                targetPath = buildResourceApiPath(uri, verb);
            } else if (uri.isEndpointUri()) {
                String epPath = uri.getEndpointPath();
                assertNoTraversalSegments(epPath);
                targetPath = "/endpoints" + epPath;
            } else if (uri.getFunctionName() != null) {
                targetPath = "/api/v1/logic/invoke/" + UrlPathSupport.encodePathSegment(uri.getFunctionName());
            } else {
                for (String seg : uri.getResourceSegments()) {
                    if ("..".equals(seg) || ".".equals(seg)) {
                        return CellResponse.failure(400, "Invalid path segment in URI: " + rawCellUri);
                    }
                }
                targetPath = "/endpoints/" + String.join("/", uri.getResourceSegments().stream()
                        .map(UrlPathSupport::encodePathSegment).toList());
            }

            String fullUrl = appendQuery(dsBase + targetPath, mergedQuery);
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(fullUrl))
                    .timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json");
            safeHeaders.forEach(req::setHeader);
            applyAuth(req);
            if (txId != null && !txId.isBlank()) {
                req.header("X-Datasheet-Tx", txId);
            }
            if (payload != null && !"GET".equals(verb) && !"HEAD".equals(verb)) {
                req.header("Content-Type", "application/json");
                req.method(verb, HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)));
            } else {
                req.method(verb, HttpRequest.BodyPublishers.noBody());
            }

            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            Map<String, String> respHeaders = HttpEtagCache.extractSafeHeaders(response.headers());
            if (response.statusCode() == 304) {
                return new CellResponse(304, true, null, null, respHeaders);
            }
            Object body = parseBody(response.body());
            if (response.statusCode() >= 400) {
                return new CellResponse(response.statusCode(), false, body, response.body(), respHeaders);
            }
            return new CellResponse(response.statusCode(), true, body, null, respHeaders);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return CellResponse.failure(502, "Peer Cell endpoint communication error: " + e.getMessage());
        }
    }

    private Optional<String> resolveBaseUrl(String cellId) {
        return peerUrlResolver == null ? Optional.empty() : peerUrlResolver.apply(cellId);
    }

    private static Map<String, String> filterAllowedOutboundHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue();
            if (key == null || val == null || val.isBlank()) {
                continue;
            }
            if ("If-None-Match".equalsIgnoreCase(key)
                    || "If-Match".equalsIgnoreCase(key)
                    || "Accept".equalsIgnoreCase(key)
                    || "Cache-Control".equalsIgnoreCase(key)) {
                out.put(key, val);
            }
        }
        return out;
    }

    /**
     * Dispatches a 2PC participant phase callback ({@code prepare}, {@code commit}, or {@code rollback})
     * to a remote Cell participant identified by {@code participantUri}.
     */
    public ParticipantPhaseResponse sendTxParticipantPhase(String participantUri, String txId, String phase) {
        if (participantUri == null || participantUri.isBlank()) {
            return new ParticipantPhaseResponse(false, "FAILED", "Blank participant URI");
        }
        String trimmed = participantUri.trim();
        String baseUrl;
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return new ParticipantPhaseResponse(false, "FAILED",
                    "Unregistered raw URL participant rejected (register peer in CellRegistry first): " + trimmed);
        } else {
            String cellId = trimmed.toLowerCase(Locale.ROOT).startsWith("ds://")
                    ? CellUri.parse(trimmed).getCellId()
                    : trimmed;
            if (localCellId != null && localCellId.equalsIgnoreCase(cellId)) {
                return new ParticipantPhaseResponse(true, "LOCAL", "Local Cell handled via branch manager");
            }
            Optional<String> resolved = resolveBaseUrl(cellId);
            if (resolved.isEmpty()) {
                return new ParticipantPhaseResponse(false, "FAILED", "Unknown peer Cell participant: " + participantUri);
            }
            baseUrl = resolved.get();
        }
        try {
            String url = baseUrl + "/api/v1/transactions/participant/"
                    + UrlPathSupport.encodePathSegment(txId) + "/"
                    + UrlPathSupport.encodePathSegment(phase);
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.noBody());
            if (localCellId != null && !localCellId.isBlank()) {
                req.header("X-Datasheet-Coordinator", localCellId);
            }
            applyAuth(req);
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                String reason = extractErrorMessage(response.body(), "HTTP " + response.statusCode());
                return new ParticipantPhaseResponse(false, "FAILED", reason);
            }
            String vote = phase.toUpperCase(Locale.ROOT);
            String msg = null;
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    JsonNode node = JsonSupport.MAPPER.readTree(response.body());
                    if (node.hasNonNull("vote")) {
                        vote = node.get("vote").asText();
                    } else if (node.hasNonNull("status")) {
                        vote = node.get("status").asText();
                    }
                    if (node.hasNonNull("message")) {
                        msg = node.get("message").asText();
                    }
                } catch (Exception ignored) {
                }
            }
            return new ParticipantPhaseResponse(true, vote, msg);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new ParticipantPhaseResponse(false, "FAILED", "Participant callback error: " + e.getMessage());
        }
    }

    /**
     * Queries a remote coordinator Cell for the authoritative decision state of {@code txId}
     * during participant crash recovery.
     */
    public TxDecisionResponse queryTxDecision(String coordinatorCellId, String txId) {
        if (coordinatorCellId == null || coordinatorCellId.isBlank() || txId == null || txId.isBlank()) {
            return new TxDecisionResponse(false, "UNKNOWN", "Blank coordinatorCellId or txId");
        }
        String cleanCoord = coordinatorCellId.trim();
        Optional<String> resolved = resolveBaseUrl(cleanCoord);
        if (resolved.isEmpty()) {
            return new TxDecisionResponse(false, "UNKNOWN", "Unknown coordinator Cell: " + cleanCoord);
        }
        try {
            String url = resolved.get() + "/api/v1/transactions/" + UrlPathSupport.encodePathSegment(txId);
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .header("Accept", "application/json")
                    .GET();
            applyAuth(req);
            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                return new TxDecisionResponse(true, "NOT_FOUND", "Coordinator has no record of transaction");
            }
            if (response.statusCode() != 200) {
                String msg = extractErrorMessage(response.body(), "HTTP " + response.statusCode());
                return new TxDecisionResponse(false, "UNKNOWN", msg);
            }
            JsonNode node = JsonSupport.MAPPER.readTree(response.body());
            String state = node.hasNonNull("state") ? node.get("state").asText() : "";
            if (state.isBlank()) {
                return new TxDecisionResponse(false, "UNKNOWN", "Missing state in coordinator response");
            }
            return new TxDecisionResponse(true, state, null);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new TxDecisionResponse(false, "UNKNOWN", "Coordinator query error: " + e.getMessage());
        }
    }

    private String extractErrorMessage(String body, String fallback) {
        if (body == null || body.isBlank()) {
            return fallback;
        }
        try {
            JsonNode node = JsonSupport.MAPPER.readTree(body);
            for (String field : new String[]{"error", "reason", "message", "failureReason"}) {
                if (node.hasNonNull(field) && !node.get(field).asText().isBlank()) {
                    return node.get(field).asText();
                }
            }
        } catch (Exception ignored) {
        }
        return body;
    }

    private static void applyAuth(HttpRequest.Builder req) {
        String token = IamContext.currentBearerToken();
        if (token != null && !token.isBlank()) {
            req.header("Authorization", "Bearer " + token);
        }
    }

    private Object parseBody(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return JsonSupport.MAPPER.readValue(raw, Object.class);
        } catch (Exception e) {
            return raw;
        }
    }

    private static void assertNoTraversalSegments(String path) {
        if (path == null) {
            return;
        }
        for (String seg : path.split("/")) {
            if ("..".equals(seg)) {
                throw new IllegalArgumentException("Path traversal segment '..' is not permitted in URI path: " + path);
            }
        }
    }

    private static String buildResourceApiPath(CellUri uri, String verb) {
        var segs = uri.getResourceSegments();
        if (segs.size() <= 1) {
            return "/api/v1/resources";
        }
        String resName = UrlPathSupport.encodePathSegment(segs.get(1));
        if (segs.size() == 2) {
            return "/api/v1/resources/" + resName;
        }
        if (segs.size() == 3 && "query".equalsIgnoreCase(segs.get(2)) && "POST".equalsIgnoreCase(verb)) {
            return "/api/v1/resources/" + resName + "/query";
        }
        String table = UrlPathSupport.encodePathSegment(segs.get(2));
        if (segs.size() == 3) {
            return "/api/v1/resources/" + resName + "/tables/" + table + "/rows";
        }
        String subOrPk = segs.get(3);
        if ("schema".equalsIgnoreCase(subOrPk)) {
            return "/api/v1/resources/" + resName + "/tables/" + table + "/schema";
        }
        return "/api/v1/resources/" + resName + "/tables/" + table + "/rows/"
                + UrlPathSupport.encodePathSegment(subOrPk);
    }

    @Override
    public void close() {
        httpClient.close();
    }

    private static String appendQuery(String url, Map<String, String> queryParams) {
        if (queryParams == null || queryParams.isEmpty()) {
            return url;
        }
        StringBuilder sb = new StringBuilder(url).append(url.contains("?") ? '&' : '?');
        boolean first = true;
        for (Map.Entry<String, String> entry : queryParams.entrySet()) {
            if (!first) sb.append('&');
            first = false;
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }
}
