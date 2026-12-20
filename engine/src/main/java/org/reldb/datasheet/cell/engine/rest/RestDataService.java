package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.HttpEtagSupport;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.api.PreconditionFailedException;
import org.reldb.datasheet.cell.engine.catalog.PageCursor;
import org.reldb.datasheet.cell.engine.config.EnvPlaceholderResolver;
import org.reldb.datasheet.cell.engine.endpoint.PathTemplateMatcher;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.engine.util.HttpEtagCache;
import org.reldb.datasheet.cell.engine.util.InMemoryGridQueryEngine;
import org.reldb.datasheet.cell.engine.util.UrlPathSupport;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.PluginMetadata;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Projects external RESTful APIs into unified Datasheet {@link TableMetadata} schemas,
 * {@link QueryResult} grids, CRUD operations, and imperative actions.
 */
@Slf4j
@RequiredArgsConstructor
public class RestDataService implements AutoCloseable {

    private static final int MAX_RESPONSE_BYTES = 25 * 1024 * 1024;
    private static final Pattern TEMPLATE_PARAM = Pattern.compile("\\{([^}]+)}|:([A-Za-z0-9_]+)");

    private final RestDatasourceCatalog catalog;
    private final HookRegistry hookRegistry;
    private final HttpEtagCache etagCache = new HttpEtagCache(512, 2 * 1024 * 1024);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    @Setter
    private volatile String selfBaseUrl;

    @Override
    public void close() {
        httpClient.close();
    }

    public List<String> listResources(String restId) {
        return catalog.get(restId).resources().stream()
                .map(RestResourceMapping::name)
                .toList();
    }

    public TableMetadata inspectResource(String restId, String resourceName) {
        RestDatasourceConfig cfg = catalog.get(restId);
        RestResourceMapping mapping = requireResource(cfg, resourceName);
        boolean readOnly = cfg.readOnly() || mapping.readOnly();
        String fullDatasourceId = "rest:" + cfg.id();

        List<ColumnMetadata> columns;
        if (!mapping.columns().isEmpty()) {
            columns = mapping.columns();
        } else {
            columns = inferColumns(cfg, mapping, readOnly);
        }

        List<String> pkCols = columns.stream()
                .filter(ColumnMetadata::primaryKey)
                .map(ColumnMetadata::name)
                .toList();
        if (pkCols.isEmpty() && mapping.primaryKeyField() != null && !mapping.primaryKeyField().isBlank()) {
            pkCols = List.of(mapping.primaryKeyField());
        }

        // Match hooks registered either against "rest:<id>" or "<id>"
        List<PluginHook> hooks = new ArrayList<>(hookRegistry.findForTable(fullDatasourceId, mapping.name()));
        for (PluginHook h : hookRegistry.findForTable(cfg.id(), mapping.name())) {
            if (hooks.stream().noneMatch(existing -> existing.hookId().equals(h.hookId()))) {
                hooks.add(h);
            }
        }
        List<PluginMetadata> plugins = hooks.stream()
                .map(h -> new PluginMetadata(
                        h.pluginName(), h.className(), h.gitRepo(), h.gitCommitHash(), h.runtime(), h.columnName()))
                .toList();

        return new TableMetadata(
                fullDatasourceId,
                mapping.name(),
                "REST_VIRTUAL",
                pkCols,
                columns,
                plugins);
    }

    public QueryResult listRows(
            String restId,
            String resourceName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String sortBy,
            String sortDir) {
        return listRows(restId, resourceName, queryParams, limit, offset, null, sortBy, sortDir, null, null);
    }

    public QueryResult listRows(
            String restId,
            String resourceName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn) {
        RestDatasourceConfig cfg = catalog.get(restId);
        RestResourceMapping mapping = requireResource(cfg, resourceName);
        int boundedLimit = Math.clamp(limit, 1, 1000);
        PageCursor cursor = PageCursor.decode(rawCursor);

        Map<String, String> effectiveParams = new LinkedHashMap<>();
        boolean acceptsAfter = false;
        boolean acceptsLimit = false;
        for (RestQueryParamSpec spec : mapping.queryParams()) {
            if (spec.defaultValue() != null && !spec.defaultValue().isBlank()) {
                effectiveParams.put(spec.name(), spec.defaultValue());
            }
            if ("after".equalsIgnoreCase(spec.name()) || "cursor".equalsIgnoreCase(spec.name())) {
                acceptsAfter = true;
            }
            if ("limit".equalsIgnoreCase(spec.name())) {
                acceptsLimit = true;
            }
        }
        if (queryParams != null) {
            queryParams.forEach((k, v) -> {
                if (!isPaginationControlParam(k) && v != null && !v.isBlank()) {
                    effectiveParams.put(k, v);
                }
            });
        }

        // Forward upstream remote cursor when supported (e.g., OpenAI/Stripe ?after=...&limit=...)
        boolean usingRemoteCursor = cursor != null && PageCursor.MODE_REMOTE.equals(cursor.mode()) && cursor.token() != null;
        if (usingRemoteCursor) {
            String cursorParam = findCursorParamName(mapping);
            effectiveParams.put(cursorParam, cursor.token());
        }
        if (acceptsLimit && !effectiveParams.containsKey("limit")) {
            effectiveParams.put("limit", String.valueOf(boundedLimit));
        }

        HttpResponse<String> response = send(cfg, "GET", mapping.listPath(), effectiveParams, null, null, null, true);
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("External REST GET failed (" + response.statusCode() + "): " + response.body());
        }

        List<Map<String, Object>> rows = extractRows(response.body(), mapping.itemsPointer());

        // Detect upstream cursor envelope (e.g., OpenAI { has_more: true, last_id: "..." } or { next_cursor: "..." })
        String upstreamNextToken = acceptsAfter ? extractUpstreamNextCursor(response.body()) : null;

        String trimmedFilter = (filter == null || filter.isBlank()) ? null : filter.trim();
        String effectiveSortBy = (sortBy == null || sortBy.isBlank()) ? null : sortBy.trim();
        String effectiveSortDir = (sortDir == null || sortDir.isBlank()) ? "ASC" : sortDir.trim();

        if (upstreamNextToken != null || usingRemoteCursor) {
            QueryResult filteredSorted = InMemoryGridQueryEngine.queryRows(
                    List.of(), rows, boundedLimit, 0, null,
                    effectiveSortBy, effectiveSortDir, trimmedFilter, filterColumn, false).result();
            List<Map<String, Object>> pageRows = filteredSorted.getRows();
            boolean hasMore = upstreamNextToken != null;
            String nextCursor = hasMore ? PageCursor.remote(upstreamNextToken).encode() : null;
            Set<String> columnSet = new LinkedHashSet<>();
            for (ColumnMetadata col : mapping.columns()) {
                columnSet.add(col.name());
            }
            for (Map<String, Object> row : pageRows) {
                columnSet.addAll(row.keySet());
            }
            QueryResult.PageInfo pageInfo = new QueryResult.PageInfo(
                    boundedLimit, hasMore, usingRemoteCursor, nextCursor, null,
                    null, false, effectiveSortBy, effectiveSortDir, trimmedFilter);
            return new QueryResult(new ArrayList<>(columnSet), pageRows, pageInfo);
        }

        QueryResult paged = InMemoryGridQueryEngine.queryRows(
                List.of(), rows, boundedLimit, offset, rawCursor,
                effectiveSortBy, effectiveSortDir, trimmedFilter, filterColumn, true).result();
        Set<String> columnSet = new LinkedHashSet<>();
        for (ColumnMetadata col : mapping.columns()) {
            columnSet.add(col.name());
        }
        for (Map<String, Object> row : paged.getRows()) {
            columnSet.addAll(row.keySet());
        }
        return new QueryResult(new ArrayList<>(columnSet), paged.getRows(), paged.getPageInfo());
    }

    private static boolean isPaginationControlParam(String name) {
        return "limit".equals(name) || "offset".equals(name) || "cursor".equals(name)
                || "sortBy".equals(name) || "sortDir".equals(name)
                || "filter".equals(name) || "filterColumn".equals(name) || "includeTotal".equals(name);
    }

    private static String findCursorParamName(RestResourceMapping mapping) {
        for (RestQueryParamSpec spec : mapping.queryParams()) {
            if ("after".equalsIgnoreCase(spec.name()) || "cursor".equalsIgnoreCase(spec.name())) {
                return spec.name();
            }
        }
        return "after";
    }

    private String extractUpstreamNextCursor(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode root = JsonSupport.MAPPER.readTree(body);
            if (!root.isObject()) {
                return null;
            }
            if (root.has("has_more") && root.get("has_more").asBoolean(false)
                    && root.has("last_id") && !root.get("last_id").isNull()) {
                return root.get("last_id").asText();
            }
            for (String key : List.of("next_cursor", "nextCursor", "nextPageToken")) {
                if (root.has(key) && root.get(key).isTextual() && !root.get(key).asText().isBlank()) {
                    return root.get(key).asText();
                }
            }
        } catch (Exception ignored) {
            // Non-JSON or unexpected envelope
        }
        return null;
    }

    private record RowWithEtag(Map<String, Object> row, String etag) {
    }

    public Optional<Map<String, Object>> findByPrimaryKey(String restId, String resourceName, String pk) {
        return findByPrimaryKey(restId, resourceName, pk, null);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(String restId, String resourceName, String pk, String txId) {
        return findByPrimaryKeyWithEtag(restId, resourceName, pk, txId).map(RowWithEtag::row);
    }

    private Optional<RowWithEtag> findByPrimaryKeyWithEtag(String restId, String resourceName, String pk, String txId) {
        RestDatasourceConfig cfg = catalog.get(restId);
        RestResourceMapping mapping = requireResource(cfg, resourceName);
        String resolvedPath = resolveItemPath(mapping.itemPath(), mapping.primaryKeyField(), pk);
        HttpResponse<String> response = send(cfg, "GET", resolvedPath, Collections.emptyMap(), null, null, txId, true);
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        if (response.statusCode() == 405) {
            // Upstream does not support single-item GET; fall back to scanning list
            QueryResult all = listRows(restId, resourceName, Collections.emptyMap(), 1000, 0, null, null);
            return all.getRows().stream()
                    .filter(r -> pk.equals(String.valueOf(r.get(mapping.primaryKeyField()))))
                    .findFirst()
                    .map(r -> new RowWithEtag(r, null));
        }
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("External REST GET item failed (" + response.statusCode() + "): " + response.body());
        }
        String etag = response.headers().firstValue("ETag").orElse(null);
        return extractSingleRow(response.body(), mapping.itemPointer()).map(r -> new RowWithEtag(r, etag));
    }

    public Map<String, Object> insertRow(String restId, String resourceName, Map<String, Object> values, String txId) {
        RestDatasourceConfig cfg = catalog.get(restId);
        RestResourceMapping mapping = requireResource(cfg, resourceName);
        if (cfg.readOnly() || mapping.readOnly()) {
            throw new IllegalArgumentException("REST resource is read-only: " + restId + "/" + resourceName);
        }
        HttpResponse<String> response = send(cfg, mapping.createMethod(), mapping.listPath(), Collections.emptyMap(), values, txId);
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("External REST " + mapping.createMethod() + " failed ("
                    + response.statusCode() + "): " + response.body());
        }
        return extractSingleRow(response.body(), mapping.itemPointer()).orElse(values);
    }

    public int updateRow(
            String restId,
            String resourceName,
            String pk,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        RestDatasourceConfig cfg = catalog.get(restId);
        RestResourceMapping mapping = requireResource(cfg, resourceName);
        if (cfg.readOnly() || mapping.readOnly()) {
            throw new IllegalArgumentException("REST resource is read-only: " + restId + "/" + resourceName);
        }
        String verb = (methodOverride != null && !methodOverride.isBlank())
                ? methodOverride.toUpperCase(Locale.ROOT)
                : mapping.updateMethod();

        Map<String, Object> payload = updates;
        Map<String, String> conditionalHeaders = null;
        if ("PUT".equalsIgnoreCase(verb)) {
            Optional<RowWithEtag> existing = findByPrimaryKeyWithEtag(restId, resourceName, pk, txId);
            if (existing.isPresent()) {
                Map<String, Object> merged = new LinkedHashMap<>(existing.get().row());
                merged.putAll(updates);
                payload = merged;
                String etag = existing.get().etag();
                if (HttpEtagSupport.isStrongEtag(etag)) {
                    conditionalHeaders = Map.of("If-Match", etag);
                }
            }
        }

        String resolvedPath = resolveItemPath(mapping.itemPath(), mapping.primaryKeyField(), pk);
        HttpResponse<String> response = send(cfg, verb, resolvedPath, Collections.emptyMap(), conditionalHeaders, payload, txId, false);
        if (response.statusCode() == 404) {
            return 0;
        }
        if (response.statusCode() == 412 || response.statusCode() == 428) {
            String respEtag = response.headers().firstValue("ETag").orElse(null);
            throw new PreconditionFailedException(
                    response.statusCode(),
                    respEtag,
                    "External REST " + verb + " precondition failed (" + response.statusCode() + "): " + response.body());
        }
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("External REST " + verb + " failed ("
                    + response.statusCode() + "): " + response.body());
        }
        return 1;
    }

    public int deleteRow(String restId, String resourceName, String pk, String txId) {
        RestDatasourceConfig cfg = catalog.get(restId);
        RestResourceMapping mapping = requireResource(cfg, resourceName);
        if (cfg.readOnly() || mapping.readOnly()) {
            throw new IllegalArgumentException("REST resource is read-only: " + restId + "/" + resourceName);
        }
        String resolvedPath = resolveItemPath(mapping.itemPath(), mapping.primaryKeyField(), pk);
        HttpResponse<String> response = send(cfg, mapping.deleteMethod(), resolvedPath, Collections.emptyMap(), null, null, txId, false);
        if (response.statusCode() == 404) {
            return 0;
        }
        if (response.statusCode() == 412 || response.statusCode() == 428) {
            String respEtag = response.headers().firstValue("ETag").orElse(null);
            throw new PreconditionFailedException(
                    response.statusCode(),
                    respEtag,
                    "External REST " + mapping.deleteMethod() + " precondition failed ("
                            + response.statusCode() + "): " + response.body());
        }
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("External REST " + mapping.deleteMethod() + " failed ("
                    + response.statusCode() + "): " + response.body());
        }
        return 1;
    }

    public CellResponse invokeAction(
            String restId,
            String resourceName,
            String actionName,
            Map<String, String> pathParams,
            Map<String, String> queryParams,
            Object payload,
            String txId) {
        return invokeAction(restId, resourceName, actionName, pathParams, queryParams, null, payload, txId);
    }

    public CellResponse invokeAction(
            String restId,
            String resourceName,
            String actionName,
            Map<String, String> pathParams,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload,
            String txId) {
        RestDatasourceConfig cfg = catalog.get(restId);
        RestResourceMapping mapping = requireResource(cfg, resourceName);
        RestActionMapping action = mapping.actions().stream()
                .filter(a -> a.name().equalsIgnoreCase(actionName))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown REST action '" + actionName + "' on " + restId + "/" + resourceName));
        String resolvedPath = substituteTemplate(action.pathTemplate(), pathParams);
        return rawRequest(restId, action.method(), resolvedPath, queryParams, headers, payload, txId);
    }

    public Optional<RestActionMapping> findOperation(String restId, String operationName) {
        if (operationName == null || operationName.isBlank()) {
            return Optional.empty();
        }
        RestDatasourceConfig cfg = catalog.get(restId);
        Optional<RestActionMapping> topLevel = cfg.operations().stream()
                .filter(op -> op.name() != null && op.name().equalsIgnoreCase(operationName))
                .findFirst();
        if (topLevel.isPresent()) {
            return topLevel;
        }
        for (RestResourceMapping resource : cfg.resources()) {
            Optional<RestActionMapping> nested = resource.actions().stream()
                    .filter(op -> op.name() != null && op.name().equalsIgnoreCase(operationName))
                    .findFirst();
            if (nested.isPresent()) {
                return nested;
            }
        }
        return Optional.empty();
    }

    public CellResponse invokeOperation(
            String restId,
            String operationName,
            Map<String, String> pathParams,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload,
            String txId) {
        RestActionMapping action = findOperation(restId, operationName)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown REST operation '" + operationName + "' on rest:" + RestDatasourceCatalog.normalizeId(restId)));
        Map<String, String> safePath = pathParams == null ? Collections.emptyMap() : pathParams;
        for (String paramName : PathTemplateMatcher.extractParamNames(action.pathTemplate())) {
            String val = safePath.get(paramName);
            if (val == null || val.isBlank()) {
                throw new IllegalArgumentException("Missing required path parameter: " + paramName);
            }
        }
        String resolvedPath = substituteTemplate(action.pathTemplate(), safePath);
        Map<String, String> filteredQuery = new LinkedHashMap<>();
        if (queryParams != null) {
            queryParams.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null && !v.isEmpty()) {
                    filteredQuery.put(k, v);
                }
            });
        }
        return rawRequest(restId, action.method(), resolvedPath, filteredQuery, headers, payload, txId);
    }

    public CellResponse rawRequest(
            String restId,
            String method,
            String relativePath,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload,
            String txId) {
        RestDatasourceConfig cfg = catalog.get(restId);
        String upperMethod = (method == null || method.isBlank()) ? "GET" : method.toUpperCase(Locale.ROOT);
        if (cfg.readOnly() && !"GET".equals(upperMethod) && !"HEAD".equals(upperMethod) && !"OPTIONS".equals(upperMethod)) {
            throw new SecurityException("REST datasource '" + restId + "' is read-only; '" + upperMethod + "' is blocked");
        }
        String normalizedPath = (relativePath == null || relativePath.isBlank())
                ? "/"
                : (relativePath.startsWith("/") ? relativePath : "/" + relativePath);
        try {
            HttpResponse<String> response = send(cfg, upperMethod, normalizedPath, queryParams, headers, payload, txId, false);
            Map<String, String> respHeaders = HttpEtagCache.extractSafeHeaders(response.headers());
            if (response.statusCode() == 304) {
                return new CellResponse(304, true, null, null, respHeaders);
            }
            Object parsed = parseJsonOrString(response.body());
            if (response.statusCode() >= 400) {
                return new CellResponse(response.statusCode(), false, parsed, response.body(), respHeaders);
            }
            return new CellResponse(response.statusCode(), true, parsed, null, respHeaders);
        } catch (Exception e) {
            return CellResponse.failure(502, "External REST request failed: " + e.getMessage());
        }
    }

    private List<ColumnMetadata> inferColumns(RestDatasourceConfig cfg, RestResourceMapping mapping, boolean readOnly) {
        try {
            QueryResult sample = listRows(cfg.id(), mapping.name(), Collections.emptyMap(), 25, 0, null, null);
            Map<String, DatasheetType> types = new LinkedHashMap<>();
            for (Map<String, Object> row : sample.getRows()) {
                for (Map.Entry<String, Object> entry : row.entrySet()) {
                    DatasheetType inferred = inferType(entry.getValue());
                    types.merge(entry.getKey(), inferred, (existing, next) -> {
                        if (existing == DatasheetType.UNKNOWN) return next;
                        if (next == DatasheetType.UNKNOWN || existing == next) return existing;
                        if (existing == DatasheetType.INTEGER && next == DatasheetType.DECIMAL) return DatasheetType.DECIMAL;
                        if (existing == DatasheetType.DECIMAL && next == DatasheetType.INTEGER) return DatasheetType.DECIMAL;
                        return DatasheetType.STRING;
                    });
                }
            }
            List<ColumnMetadata> cols = new ArrayList<>();
            for (Map.Entry<String, DatasheetType> entry : types.entrySet()) {
                String name = entry.getKey();
                boolean isPk = name.equalsIgnoreCase(mapping.primaryKeyField());
                cols.add(new ColumnMetadata(
                        name,
                        entry.getValue().name(),
                        entry.getValue(),
                        !isPk,
                        isPk,
                        !readOnly && !isPk,
                        null,
                        null));
            }
            return cols;
        } catch (Exception e) {
            log.warn("Unable to infer schema for REST resource {}/{}: {}", cfg.id(), mapping.name(), e.getMessage());
            return List.of();
        }
    }

    private static DatasheetType inferType(Object value) {
        if (value == null) return DatasheetType.UNKNOWN;
        if (value instanceof Boolean) return DatasheetType.BOOLEAN;
        if (value instanceof Integer || value instanceof Long) return DatasheetType.INTEGER;
        if (value instanceof Number) return DatasheetType.DECIMAL;
        if (value instanceof Map<?, ?> || value instanceof List<?>) return DatasheetType.JSON;
        if (value instanceof UUID || (value instanceof String s && DatasheetTypeService.parseUuidOrNull(s) != null)) {
            return DatasheetType.UUID;
        }
        return DatasheetType.STRING;
    }

    private HttpResponse<String> send(
            RestDatasourceConfig cfg,
            String method,
            String path,
            Map<String, String> queryParams,
            Object body,
            String txId) {
        return send(cfg, method, path, queryParams, null, body, txId, false);
    }

    private HttpResponse<String> send(
            RestDatasourceConfig cfg,
            String method,
            String path,
            Map<String, String> queryParams,
            Map<String, String> extraHeaders,
            Object body,
            String txId,
            boolean useEtagCache) {
        String upperMethod = (method == null || method.isBlank()) ? "GET" : method.toUpperCase(Locale.ROOT);
        String fullUrl = buildUrl(resolveBaseUrl(cfg), path, queryParams);
        boolean explicitIfNoneMatch = hasIfNoneMatchHeader(extraHeaders)
                || hasIfNoneMatchHeader(cfg.defaultHeaders());
        boolean cacheableGet = "GET".equals(upperMethod) && useEtagCache && !explicitIfNoneMatch;
        String cacheKey = cacheableGet ? (cfg.id() + "|" + authFingerprint(cfg) + "|" + fullUrl) : null;
        HttpEtagCache.CachedEntry cached = cacheableGet ? etagCache.get(cacheKey) : null;

        HttpResponse<String> response = sendSingle(
                cfg, upperMethod, fullUrl, extraHeaders, body, txId, cached != null ? cached.etag() : null);
        int status = response.statusCode();

        if (status == 304 && cacheableGet) {
            if (cached != null) {
                Map<String, String> mergedHeaders = new LinkedHashMap<>(cached.headers());
                mergedHeaders.putAll(HttpEtagCache.extractSafeHeaders(response.headers()));
                String refreshedEtag = HttpEtagSupport.firstHeaderIgnoreCase(mergedHeaders, "ETag");
                if (refreshedEtag != null && !HttpEtagCache.isNoStore(response.headers())) {
                    etagCache.put(cacheKey, refreshedEtag, cached.body(), mergedHeaders);
                }
                return new CachedStringResponse(response, 200, cached.body(), toHttpHeaders(mergedHeaders));
            }
            HttpResponse<String> retry = sendSingle(cfg, upperMethod, fullUrl, extraHeaders, body, txId, null);
            if (retry.statusCode() == 304) {
                throw new IllegalStateException("External REST endpoint returned 304 Not Modified with no cached representation");
            }
            if (retry.statusCode() >= 200 && retry.statusCode() < 300) {
                etagCache.putIfNotNoStore(cacheKey, retry.headers(), retry.body());
            }
            return retry;
        }

        if (cacheableGet && status >= 200 && status < 300) {
            etagCache.putIfNotNoStore(cacheKey, response.headers(), response.body());
        } else if (status < 400 && isMutatingMethod(upperMethod)) {
            etagCache.invalidateByPrefix(cfg.id() + "|");
        }
        return response;
    }

    private HttpResponse<String> sendSingle(
            RestDatasourceConfig cfg,
            String upperMethod,
            String fullUrl,
            Map<String, String> extraHeaders,
            Object body,
            String txId,
            String cachedIfNoneMatch) {
        try {
            URI safeUri = UrlPathSupport.assertSafeOutboundUrl(fullUrl);
            HttpRequest.Builder req = HttpRequest.newBuilder(safeUri)
                    .timeout(Duration.ofSeconds(15))
                    .setHeader("Accept", "application/json");

            cfg.defaultHeaders().forEach((k, v) -> req.setHeader(k, EnvPlaceholderResolver.resolve(v)));
            applyAuth(cfg, req);
            if (extraHeaders != null) {
                extraHeaders.forEach((k, v) -> {
                    if (k != null && !k.isBlank() && v != null
                            && !"host".equalsIgnoreCase(k)
                            && !"content-length".equalsIgnoreCase(k)) {
                        req.setHeader(k, v);
                    }
                });
            }
            if (cachedIfNoneMatch != null && !cachedIfNoneMatch.isBlank()) {
                req.setHeader("If-None-Match", cachedIfNoneMatch);
            }
            if (txId != null && !txId.isBlank()) {
                req.setHeader("X-Datasheet-Tx", txId);
            }

            if (body != null && !"GET".equals(upperMethod) && !"HEAD".equals(upperMethod)) {
                String json = JsonSupport.MAPPER.writeValueAsString(body);
                req.setHeader("Content-Type", "application/json");
                req.method(upperMethod, HttpRequest.BodyPublishers.ofString(json));
            } else {
                req.method(upperMethod, HttpRequest.BodyPublishers.noBody());
            }

            HttpResponse<InputStream> streamResp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
            String responseBody = readBoundedUtf8(streamResp.body());
            return new BoundedStringResponse(streamResp, responseBody);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("External REST HTTP call failed: " + e.getMessage(), e);
        }
    }

    private static boolean hasIfNoneMatchHeader(Map<String, String> headers) {
        String val = HttpEtagSupport.firstHeaderIgnoreCase(headers, "If-None-Match");
        return val != null && !val.isBlank();
    }

    private static boolean isMutatingMethod(String upperMethod) {
        return "POST".equals(upperMethod) || "PUT".equals(upperMethod)
                || "PATCH".equals(upperMethod) || "DELETE".equals(upperMethod);
    }

    private static String authFingerprint(RestDatasourceConfig cfg) {
        StringBuilder sb = new StringBuilder();
        sb.append(cfg.authType() == null ? "" : cfg.authType()).append('|');
        sb.append(cfg.authHeader() == null ? "" : cfg.authHeader()).append('|');
        sb.append(cfg.authToken() == null ? "" : EnvPlaceholderResolver.resolve(cfg.authToken())).append('|');
        if (cfg.defaultHeaders() != null && !cfg.defaultHeaders().isEmpty()) {
            cfg.defaultHeaders().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER))
                    .forEach(e -> sb.append(e.getKey()).append('=').append(EnvPlaceholderResolver.resolve(e.getValue())).append(';'));
        }
        return HttpEtagCache.sha256Short(sb.toString());
    }

    private static java.net.http.HttpHeaders toHttpHeaders(Map<String, String> headers) {
        Map<String, List<String>> multi = new LinkedHashMap<>();
        headers.forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null) {
                multi.put(k, List.of(v));
            }
        });
        return java.net.http.HttpHeaders.of(multi, (_, _) -> true);
    }

    private record CachedStringResponse(
            HttpResponse<String> delegate,
            int statusCode,
            String body,
            java.net.http.HttpHeaders headers) implements HttpResponse<String> {
        @Override public HttpRequest request() { return delegate.request(); }
        @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.of(delegate); }
        @Override public Optional<javax.net.ssl.SSLSession> sslSession() { return delegate.sslSession(); }
        @Override public URI uri() { return delegate.uri(); }
        @Override public HttpClient.Version version() { return delegate.version(); }
    }

    private static String readBoundedUtf8(InputStream in) throws IOException {
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = stream.read(buf)) >= 0) {
                total += n;
                if (total > MAX_RESPONSE_BYTES) {
                    throw new IOException("External REST response exceeded " + MAX_RESPONSE_BYTES + " bytes limit");
                }
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    private record BoundedStringResponse(HttpResponse<InputStream> delegate, String body) implements HttpResponse<String> {
        @Override public int statusCode() { return delegate.statusCode(); }
        @Override public HttpRequest request() { return delegate.request(); }
        @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        @Override public java.net.http.HttpHeaders headers() { return delegate.headers(); }
        @Override public Optional<javax.net.ssl.SSLSession> sslSession() { return delegate.sslSession(); }
        @Override public URI uri() { return delegate.uri(); }
        @Override public HttpClient.Version version() { return delegate.version(); }
    }

    private static final Pattern SELF_URL_PLACEHOLDER = Pattern.compile("\\$\\{DATASHEET_SELF_URL(?::[^}]*)?}");

    private String resolveBaseUrl(RestDatasourceConfig cfg) {
        String raw = cfg.baseUrl();
        String self = selfBaseUrl;
        if (self != null && !self.isBlank()) {
            raw = SELF_URL_PLACEHOLDER.matcher(raw).replaceAll(Matcher.quoteReplacement(self));
        }
        String resolved = EnvPlaceholderResolver.resolve(raw);
        if (resolved.startsWith("/") && self != null && !self.isBlank()) {
            resolved = self + resolved;
        }
        return resolved.endsWith("/") ? resolved.substring(0, resolved.length() - 1) : resolved;
    }

    private static void applyAuth(RestDatasourceConfig cfg, HttpRequest.Builder req) {
        if (cfg.authToken() == null || cfg.authToken().isBlank()) {
            return;
        }
        String resolvedToken = EnvPlaceholderResolver.resolve(cfg.authToken());
        if (resolvedToken == null || resolvedToken.isBlank()) {
            return;
        }
        switch (cfg.authType()) {
            case "BEARER" -> req.setHeader("Authorization", "Bearer " + resolvedToken);
            case "API_KEY" -> {
                String header = (cfg.authHeader() == null || cfg.authHeader().isBlank())
                        ? "X-API-Key"
                        : cfg.authHeader();
                req.setHeader(header, resolvedToken);
            }
            case "BASIC" -> {
                String encoded = Base64.getEncoder().encodeToString(resolvedToken.getBytes(StandardCharsets.UTF_8));
                req.setHeader("Authorization", "Basic " + encoded);
            }
            default -> {
                // NONE
            }
        }
    }

    private List<Map<String, Object>> extractRows(String responseBody, String itemsPointer) {
        if (responseBody == null || responseBody.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = JsonSupport.MAPPER.readTree(responseBody);
            JsonNode target = JsonPointerExtractor.extract(root, itemsPointer);
            return extractRowsFromNode(target, itemsPointer);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to parse JSON from external REST endpoint: " + e.getMessage(), e);
        }
    }

    private List<Map<String, Object>> extractRowsFromNode(JsonNode target, String itemsPointer) {
        if (target == null || target.isNull() || target.isMissingNode()) {
            return List.of();
        }
        if (target.isArray()) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (JsonNode item : target) {
                if (item.isObject()) {
                    rows.add(JsonSupport.MAPPER.convertValue(item, new TypeReference<>() {}));
                } else {
                    rows.add(Map.of("value", JsonSupport.MAPPER.convertValue(item, Object.class)));
                }
            }
            return rows;
        }
        if (target.isObject()) {
            // If an object wraps a common array key like "rows" or "items" and no pointer was given, unwrap it
            if (itemsPointer == null || itemsPointer.isBlank()) {
                for (String key : List.of("rows", "items", "data", "results")) {
                    if (target.has(key) && target.get(key).isArray()) {
                        return extractRowsFromNode(target.get(key), null);
                    }
                }
            }
            Map<String, Object> single = JsonSupport.MAPPER.convertValue(target, new TypeReference<>() {});
            return List.of(single);
        }
        return List.of(Map.of("value", JsonSupport.MAPPER.convertValue(target, Object.class)));
    }

    private Optional<Map<String, Object>> extractSingleRow(String responseBody, String itemPointer) {
        if (responseBody == null || responseBody.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode root = JsonSupport.MAPPER.readTree(responseBody);
            JsonNode target = JsonPointerExtractor.extract(root, itemPointer);
            if (target == null || target.isNull() || target.isMissingNode()) {
                return Optional.empty();
            }
            if (target.isObject()) {
                return Optional.of(JsonSupport.MAPPER.convertValue(target, new TypeReference<>() {}));
            }
            return Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private Object parseJsonOrString(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return JsonSupport.MAPPER.readValue(body, Object.class);
        } catch (Exception e) {
            return body;
        }
    }

    private static RestResourceMapping requireResource(RestDatasourceConfig cfg, String resourceName) {
        return cfg.findResource(resourceName)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Resource '" + resourceName + "' not found in REST datasource '" + cfg.id() + "'"));
    }

    private static String resolveItemPath(String itemPath, String pkField, String pk) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("id", pk);
        if (pkField != null && !pkField.isBlank()) {
            params.put(pkField, pk);
        }
        return substituteTemplate(itemPath, params);
    }

    private static String substituteTemplate(String template, Map<String, String> params) {
        if (template == null || params == null || params.isEmpty()) {
            return template;
        }
        Matcher m = TEMPLATE_PARAM.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String key = m.group(1) != null ? m.group(1) : m.group(2);
            if (params.containsKey(key)) {
                String val = params.get(key);
                m.appendReplacement(sb, Matcher.quoteReplacement(UrlPathSupport.encodePathSegment(val == null ? "" : val)));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String buildUrl(String baseUrl, String path, Map<String, String> queryParams) {
        String normalizedPath = path.startsWith("/") ? path : "/" + path;
        StringBuilder sb = new StringBuilder(baseUrl).append(normalizedPath);
        if (queryParams != null && !queryParams.isEmpty()) {
            sb.append(normalizedPath.contains("?") ? '&' : '?');
            boolean first = true;
            for (Map.Entry<String, String> entry : queryParams.entrySet()) {
                if (!first) sb.append('&');
                first = false;
                sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                        .append('=')
                        .append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(), StandardCharsets.UTF_8));
            }
        }
        return sb.toString();
    }
}
