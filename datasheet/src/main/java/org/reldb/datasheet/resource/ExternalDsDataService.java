package org.reldb.datasheet.resource;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.store.DatasourceRenameRecord;
import org.reldb.datasheet.store.DatasourceRenamedException;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.git.GitGridSchemas;
import org.reldb.datasheet.iam.IamContext;
import org.reldb.datasheet.peer.SiteRegistry;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.util.HttpEtagCache;
import org.reldb.datasheet.util.UrlPathSupport;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.PluginMetadata;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.reldb.datasheet.resource.RemoteTargetKind.encode;

/**
 * HTTP client and projection service that discovers, previews, and brings external {@code ds://}
 * URI resources into this Datasheet Site as first-class {@code ds:<id>} virtual datasources.
 */
@RequiredArgsConstructor
public class ExternalDsDataService implements AutoCloseable {

    public record PreviewResult(
            String resourceUri,
            String siteId,
            String remoteDatasheetId,
            String peerBaseUrl,
            String suggestedId,
            String targetKind,
            String remoteResourceName,
            String scopedTableName,
            List<String> tables,
            Map<String, String> defaultQueryParams,
            boolean readOnly,
            boolean allowQuery,
            String description,
            List<ColumnMetadata> columns) {
    }

    public record PeerDiscoveryResult(
            String siteId,
            String baseUrl,
            String runtimeMode,
            List<Map<String, Object>> exposedResources) {
    }

    private final ExternalDsCatalog catalog;
    private final SiteRegistry siteRegistry;
    private final HookRegistry hookRegistry;
    private final HttpEtagCache etagCache = new HttpEtagCache(512, 2 * 1024 * 1024);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    @Setter
    private volatile TransactionCoordinator transactionCoordinator;

    @Override
    public void close() {
        httpClient.close();
    }

    /**
     * Discovers a peer Datasheet Site's identity and exposed {@code ds://} resources.
     * Accepts a peer HTTP(S) base URL, a registered {@code siteId}, or a {@code ds://<siteId>[/...]} URI.
     */
    public PeerDiscoveryResult discoverPeer(String peerOrUrl) {
        if (peerOrUrl == null || peerOrUrl.isBlank()) {
            throw new IllegalArgumentException("Provide a peer Site base URL, registered siteId, or ds:// URI");
        }
        String trimmed = peerOrUrl.trim();
        String baseUrl = resolveDiscoveryBaseUrl(trimmed);
        String dsHint = extractDatasheetIdHint(trimmed);

        JsonNode info = dsHint != null
                ? getJson(RemoteTargetKind.datasheetBaseUrl(baseUrl, dsHint) + "/api/v1/info")
                : getJson(baseUrl + "/api/v1/site/info");
        String siteId = textOrNull(info, "siteId");
        String runtimeMode = textOrNull(info, "runtimeMode");
        if (siteId != null && !siteId.isBlank() && siteRegistry.resolveBaseUrl(siteId).isEmpty()) {
            siteRegistry.register(siteId, baseUrl);
        }

        List<Map<String, Object>> exposed = new ArrayList<>();
        JsonNode exposedNode = info.get("exposedResources");
        if (exposedNode != null && exposedNode.isArray()) {
            for (JsonNode item : exposedNode) {
                if (item.isObject()) {
                    exposed.add(JsonSupport.MAPPER.convertValue(item, new TypeReference<>() {}));
                }
            }
        }
        return new PeerDiscoveryResult(siteId, baseUrl, runtimeMode, exposed);
    }

    public PreviewResult preview(String rawUri, String peerBaseUrl) {
        SiteUri uri = SiteUri.parse(rawUri);
        if (!uri.hasDatasheetScope()) {
            throw new IllegalArgumentException(
                    "ds:// resource URI must include datasheet scope (ds://<siteId>/datasheets/<dsId>/...): " + rawUri);
        }
        String resolvedBaseUrl = resolveBaseUrlForPreview(uri.getSiteId(), peerBaseUrl);
        Map<String, String> defaultQuery = uri.getQueryParams();

        if (uri.isResourceUri()) {
            return previewExposedResource(uri, resolvedBaseUrl, defaultQuery);
        }
        if (uri.isViewUri()) {
            return previewView(uri, resolvedBaseUrl, defaultQuery);
        }
        if (uri.isRestResourceUri()) {
            return previewRestResource(uri, resolvedBaseUrl, defaultQuery);
        }
        if (uri.getDatasourceId() != null && uri.getTableName() != null) {
            return previewDirectTable(uri, resolvedBaseUrl, defaultQuery);
        }
        throw new IllegalArgumentException(
                "Unsupported ds:// resource URI. Expected ds://<site>/datasheets/<dsId>/resources/<name>[/<table>], "
                        + "ds://<site>/datasheets/<dsId>/views[/<viewName>], ds://<site>/datasheets/<dsId>/rest:<id>[/<resource>], "
                        + "or ds://<site>/datasheets/<dsId>/<ds>/<table>: "
                        + rawUri);
    }

    public ExternalDsConfig link(
            String requestedId,
            String rawUri,
            String peerBaseUrl,
            boolean readOnly,
            String description) {
        PreviewResult preview = preview(rawUri, peerBaseUrl);
        if (peerBaseUrl != null && !peerBaseUrl.isBlank()) {
            siteRegistry.register(preview.siteId(), preview.peerBaseUrl());
        }
        String effectiveId = ExternalDsCatalog.normalizeId(
                (requestedId == null || requestedId.isBlank()) ? preview.suggestedId() : requestedId);
        if (effectiveId.isBlank()) {
            throw new IllegalArgumentException("Could not determine datasource id for URI: " + rawUri);
        }
        String effectiveDesc = (description != null && !description.isBlank())
                ? description.trim()
                : preview.description();

        ExternalDsConfig cfg = new ExternalDsConfig(
                effectiveId,
                preview.resourceUri(),
                preview.siteId(),
                preview.remoteDatasheetId(),
                preview.peerBaseUrl(),
                preview.targetKind(),
                preview.remoteResourceName(),
                preview.scopedTableName(),
                preview.tables(),
                preview.defaultQueryParams(),
                readOnly,
                preview.readOnly(),
                preview.allowQuery(),
                effectiveDesc);
        return catalog.register(cfg);
    }

    public ExternalDsConfig refresh(String id) {
        ExternalDsConfig existing = catalog.get(id);
        PreviewResult refreshed = preview(existing.resourceUri(), resolveBaseUrl(existing));
        ExternalDsConfig updated = new ExternalDsConfig(
                existing.id(),
                existing.resourceUri(),
                existing.siteId(),
                refreshed.remoteDatasheetId(),
                refreshed.peerBaseUrl(),
                refreshed.targetKind(),
                refreshed.remoteResourceName(),
                refreshed.scopedTableName(),
                refreshed.tables(),
                refreshed.defaultQueryParams(),
                existing.readOnly(),
                refreshed.readOnly(),
                refreshed.allowQuery(),
                existing.description() != null && !existing.description().isBlank()
                        ? existing.description()
                        : refreshed.description());
        return catalog.register(updated);
    }

    public ExternalDsConfig updateConfig(
            String id,
            String peerBaseUrl,
            Boolean readOnly,
            String description,
            Map<String, String> defaultQueryParams) {
        ExternalDsConfig existing = catalog.get(id);
        String nextPeerUrl = (peerBaseUrl != null && !peerBaseUrl.isBlank())
                ? stripTrailingSlash(peerBaseUrl.trim())
                : existing.peerBaseUrl();
        if (nextPeerUrl != null && !nextPeerUrl.isBlank()) {
            siteRegistry.register(existing.siteId(), nextPeerUrl);
        }
        boolean nextReadOnly = readOnly != null ? readOnly : existing.readOnly();
        String nextDescription = description != null
                ? (description.isBlank() ? null : description.trim())
                : existing.description();
        Map<String, String> nextParams = defaultQueryParams != null
                ? defaultQueryParams
                : existing.defaultQueryParams();
        ExternalDsConfig updated = new ExternalDsConfig(
                existing.id(),
                existing.resourceUri(),
                existing.siteId(),
                existing.remoteDatasheetId(),
                nextPeerUrl,
                existing.targetKind(),
                existing.remoteResourceName(),
                existing.scopedTableName(),
                existing.tables(),
                nextParams,
                nextReadOnly,
                existing.remoteReadOnly(),
                existing.allowQuery(),
                nextDescription);
        return catalog.register(updated);
    }

    public List<String> listTables(String id) {
        ExternalDsConfig cfg = catalog.get(id);
        if (cfg.scopedTableName() != null && !cfg.scopedTableName().isBlank()) {
            return List.of(cfg.scopedTableName());
        }
        RemoteTargetKind target = RemoteTargetKind.fromConfig(cfg);
        String tablesUrl = target.tablesUrl(dsBaseUrl(cfg), cfg.remoteResourceName());
        if (tablesUrl != null) {
            JsonNode res = getJson(tablesUrl);
            return readStringArray(res.get(target.tablesArrayField()));
        }
        return cfg.tables();
    }

    public TableMetadata inspectTable(String id, String tableName) {
        ExternalDsConfig cfg = catalog.get(id);
        String canonicalTable = requireAllowedTable(cfg, tableName);
        RemoteTargetKind target = RemoteTargetKind.fromConfig(cfg);
        TableMetadata remoteMeta = getSchema(target.schemaUrl(dsBaseUrl(cfg), cfg.remoteResourceName(), canonicalTable));

        List<ColumnMetadata> columns = cfg.effectiveReadOnly()
                ? remoteMeta.columns().stream()
                        .map(c -> new ColumnMetadata(
                                c.name(), c.nativeType(), c.datasheetType(), c.nullable(),
                                c.primaryKey(), false, c.maxLength(), c.defaultValue(), c.customType(), c.autoGenerated()))
                        .toList()
                : remoteMeta.columns();

        String fullDatasourceId = cfg.fullDatasourceId();
        List<PluginMetadata> combinedPlugins = new ArrayList<>(remoteMeta.attachedPlugins());
        List<PluginHook> localHooks = new ArrayList<>(hookRegistry.findForTable(fullDatasourceId, remoteMeta.tableName()));
        for (PluginHook h : hookRegistry.findForTable(cfg.id(), remoteMeta.tableName())) {
            if (localHooks.stream().noneMatch(existing -> existing.hookId().equals(h.hookId()))) {
                localHooks.add(h);
            }
        }
        for (PluginHook h : localHooks) {
            combinedPlugins.add(new PluginMetadata(
                    h.pluginName(), h.className(), h.gitRepo(), h.gitCommitHash(), h.runtime(), h.columnName()));
        }

        return new TableMetadata(
                fullDatasourceId,
                remoteMeta.tableName(),
                "DS_VIRTUAL",
                remoteMeta.primaryKeyColumns(),
                columns,
                combinedPlugins,
                false);
    }

    public QueryResult listRows(
            String id,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) {
        ExternalDsConfig cfg = catalog.get(id);
        String canonicalTable = requireAllowedTable(cfg, tableName);
        RemoteTargetKind target = RemoteTargetKind.fromConfig(cfg);
        String baseUrl = dsBaseUrl(cfg);
        int boundedLimit = Math.clamp(limit, 1, 1000);

        String rowsUrl = target.rowsUrl(baseUrl, cfg.remoteResourceName(), canonicalTable);
        if (target == RemoteTargetKind.GIT_TABLE) {
            String url = GitGridSchemas.TABLE_COMMITS.equalsIgnoreCase(canonicalTable)
                    ? rowsUrl + "?limit=" + boundedLimit
                    : rowsUrl;
            HttpResponse<String> resp = sendHttp("GET", url, null, null);
            throwIfError(resp);
            return readValue(resp.body(), QueryResult.class);
        }

        Map<String, String> params = new LinkedHashMap<>(cfg.defaultQueryParams());
        if (queryParams != null) {
            queryParams.forEach((k, v) -> {
                if (v != null && !v.isBlank()) {
                    params.put(k, v);
                }
            });
        }
        params.put("limit", String.valueOf(boundedLimit));
        params.put("offset", String.valueOf(Math.max(0, offset)));
        if (rawCursor != null && !rawCursor.isBlank()) params.put("cursor", rawCursor);
        if (sortBy != null && !sortBy.isBlank()) params.put("sortBy", sortBy);
        if (sortDir != null && !sortDir.isBlank()) params.put("sortDir", sortDir);
        if (filter != null && !filter.isBlank()) params.put("filter", filter);
        if (filterColumn != null && !filterColumn.isBlank()) params.put("filterColumn", filterColumn);
        params.put("includeTotal", String.valueOf(includeTotal));

        HttpResponse<String> response = sendHttp("GET", appendQuery(rowsUrl, params), null, null);
        throwIfError(response);
        return readValue(response.body(), QueryResult.class);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(String id, String tableName, String pk) {
        ExternalDsConfig cfg = catalog.get(id);
        String canonicalTable = requireAllowedTable(cfg, tableName);
        RemoteTargetKind target = RemoteTargetKind.fromConfig(cfg);
        String baseUrl = dsBaseUrl(cfg);

        if (target == RemoteTargetKind.RESOURCE) {
            String url = target.rowsUrl(baseUrl, cfg.remoteResourceName(), canonicalTable) + "/" + encode(pk);
            HttpResponse<String> response = sendHttp("GET", url, null, null);
            if (response.statusCode() == 404) {
                return Optional.empty();
            }
            throwIfError(response);
            try {
                JsonNode root = JsonSupport.MAPPER.readTree(response.body());
                JsonNode rowNode = root.has("row") && root.get("row").isObject() ? root.get("row") : root;
                if (rowNode.isObject()) {
                    return Optional.of(JsonSupport.MAPPER.convertValue(rowNode, new TypeReference<>() {}));
                }
                return Optional.empty();
            } catch (IOException e) {
                throw new IllegalStateException("Failed to parse remote row JSON: " + e.getMessage(), e);
            }
        }

        TableMetadata meta = inspectTable(id, canonicalTable);
        if (meta.primaryKeyColumns().isEmpty()) {
            return Optional.empty();
        }
        String pkCol = meta.primaryKeyColumns().getFirst();
        QueryResult result = listRows(id, canonicalTable, Collections.emptyMap(), 200, 0, null, null, null, pk, pkCol, false);
        return result.getRows().stream()
                .filter(row -> pk.equals(String.valueOf(row.get(pkCol))))
                .findFirst();
    }

    public Map<String, Object> insertRow(String id, String tableName, Map<String, Object> values, String txId) {
        ExternalDsConfig cfg = catalog.get(id);
        requireWritable(cfg);
        String canonicalTable = requireAllowedTable(cfg, tableName);
        RemoteTargetKind target = RemoteTargetKind.fromConfig(cfg);
        String baseUrl = dsBaseUrl(cfg);
        maybeEnlistPeerTx(cfg, txId);

        if (target == RemoteTargetKind.GIT_TABLE) {
            requireGitSourceFilesWritable(canonicalTable);
            Object rawPath = values == null ? null : values.get("path");
            if (rawPath == null || String.valueOf(rawPath).isBlank()) {
                throw new IllegalArgumentException("Git Source_Files insert requires a non-blank 'path'");
            }
            String path = String.valueOf(rawPath).trim();
            HttpResponse<String> resp = sendHttp("PUT", target.gitFileUrl(baseUrl, cfg.remoteResourceName(), path), values, txId);
            throwIfError(resp);
            return parseJsonMap(resp.body());
        }

        String url = target.rowsUrl(baseUrl, cfg.remoteResourceName(), canonicalTable);
        HttpResponse<String> response = sendHttp("POST", url, values, txId);
        throwIfError(response);
        Map<String, Object> parsed = parseJsonMap(response.body());
        if (parsed.get("row") instanceof Map<?, ?> rowMap) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) rowMap;
            return cast;
        }
        return parsed.isEmpty() ? values : parsed;
    }

    public int updateRow(
            String id,
            String tableName,
            String pk,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        ExternalDsConfig cfg = catalog.get(id);
        requireWritable(cfg);
        String canonicalTable = requireAllowedTable(cfg, tableName);
        RemoteTargetKind target = RemoteTargetKind.fromConfig(cfg);
        String baseUrl = dsBaseUrl(cfg);
        maybeEnlistPeerTx(cfg, txId);

        if (target == RemoteTargetKind.GIT_TABLE) {
            requireGitSourceFilesWritable(canonicalTable);
            HttpResponse<String> resp = sendHttp("PUT", target.gitFileUrl(baseUrl, cfg.remoteResourceName(), pk), updates, txId);
            if (resp.statusCode() == 404) return 0;
            throwIfError(resp);
            return 1;
        }

        String verb = (methodOverride != null && !methodOverride.isBlank()) ? methodOverride.toUpperCase() : "PATCH";
        String url = target.rowsUrl(baseUrl, cfg.remoteResourceName(), canonicalTable) + "/" + encode(pk);
        HttpResponse<String> response = sendHttp(verb, url, updates, txId);
        if (response.statusCode() == 404) {
            return 0;
        }
        throwIfError(response);
        Map<String, Object> parsed = parseJsonMap(response.body());
        return parsed.get("updated") instanceof Number n ? n.intValue() : 1;
    }

    public int deleteRow(String id, String tableName, String pk, String txId) {
        ExternalDsConfig cfg = catalog.get(id);
        requireWritable(cfg);
        String canonicalTable = requireAllowedTable(cfg, tableName);
        RemoteTargetKind target = RemoteTargetKind.fromConfig(cfg);
        String baseUrl = dsBaseUrl(cfg);
        maybeEnlistPeerTx(cfg, txId);

        if (target == RemoteTargetKind.GIT_TABLE) {
            throw new SecurityException("Delete is not supported on Git virtual table: " + canonicalTable);
        }

        String url = target.rowsUrl(baseUrl, cfg.remoteResourceName(), canonicalTable) + "/" + encode(pk);
        HttpResponse<String> response = sendHttp("DELETE", url, null, txId);
        if (response.statusCode() == 404) {
            return 0;
        }
        throwIfError(response);
        Map<String, Object> parsed = parseJsonMap(response.body());
        return parsed.get("deleted") instanceof Number n ? n.intValue() : 1;
    }

    private void maybeEnlistPeerTx(ExternalDsConfig cfg, String txId) {
        if (txId != null && !txId.isBlank() && transactionCoordinator != null) {
            String baseUrl = resolveBaseUrl(cfg);
            if (cfg.siteId() != null && !cfg.siteId().isBlank()) {
                siteRegistry.register(cfg.siteId(), baseUrl);
                transactionCoordinator.enlistIfManaged(txId, cfg.siteId());
            } else {
                transactionCoordinator.enlistIfManaged(txId, baseUrl);
            }
        }
    }

    public QueryResult executeQuery(String id, String sql, Object... params) {
        ExternalDsConfig cfg = catalog.get(id);
        RemoteTargetKind kind = RemoteTargetKind.fromConfig(cfg);
        if (kind != RemoteTargetKind.RESOURCE && kind != RemoteTargetKind.VIEW) {
            throw new UnsupportedOperationException(
                    "SQL query forwarding requires an exposed ds://<site>/resources/<name> or ds://<site>/views resource");
        }
        if (!cfg.allowQuery()) {
            throw new SecurityException("SQL queries are disabled on external ds:// datasource 'ds:" + cfg.id() + "'");
        }
        String baseUrl = dsBaseUrl(cfg);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sql", sql);
        body.put("params", params == null ? List.of() : Arrays.asList(params));
        String url = kind == RemoteTargetKind.VIEW
                ? (cfg.scopedTableName() != null && !cfg.scopedTableName().isBlank()
                        ? baseUrl + "/api/v1/views/" + encode(cfg.scopedTableName()) + "/query"
                        : baseUrl + "/api/v1/views/query")
                : baseUrl + "/api/v1/resources/" + encode(cfg.remoteResourceName()) + "/query";
        HttpResponse<String> response = sendHttp("POST", url, body, null);
        throwIfError(response);
        return readValue(response.body(), QueryResult.class);
    }

    // ==================== Preview Helpers ====================

    private PreviewResult previewView(SiteUri uri, String resolvedBaseUrl, Map<String, String> defaultQuery) {
        String remoteDsId = uri.getDatasheetId();
        String dsBase = RemoteTargetKind.datasheetBaseUrl(resolvedBaseUrl, remoteDsId);
        String scopedView = uri.getViewName();
        if (scopedView != null && !scopedView.isBlank()) {
            TableMetadata schema = getSchema(RemoteTargetKind.VIEW.schemaUrl(dsBase, "views", scopedView));
            String viewName = schema.tableName();
            boolean remoteReadOnly = schema.columns().stream().noneMatch(ColumnMetadata::editable);
            String suggested = sanitizeId("view-" + viewName);
            return new PreviewResult(
                    uri.toString(), uri.getSiteId(), remoteDsId, resolvedBaseUrl, suggested,
                    RemoteTargetKind.VIEW.wireName(), "views", viewName, List.of(viewName),
                    defaultQuery, remoteReadOnly, true, "External ds:// view " + uri, schema.columns());
        }
        JsonNode listNode = getJson(RemoteTargetKind.VIEW.tablesUrl(dsBase, "views"));
        List<String> tables = new ArrayList<>();
        JsonNode arr = listNode.has("views") ? listNode.get("views") : listNode.path("derivedDatasources");
        if (arr != null && arr.isArray()) {
            for (JsonNode item : arr) {
                String vid = item.path("id").asText("");
                if (!vid.isBlank()) {
                    tables.add(vid);
                }
            }
        }
        return new PreviewResult(
                uri.toString(), uri.getSiteId(), remoteDsId, resolvedBaseUrl, "views",
                RemoteTargetKind.VIEW.wireName(), "views", null, tables,
                defaultQuery, false, true, "External ds:// views " + uri, List.of());
    }

    private PreviewResult previewExposedResource(SiteUri uri, String resolvedBaseUrl, Map<String, String> defaultQuery) {
        String remoteDsId = uri.getDatasheetId();
        String dsBase = RemoteTargetKind.datasheetBaseUrl(resolvedBaseUrl, remoteDsId);
        String resourceName = uri.getResourceName();
        if (resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("Missing resource name in URI: " + uri);
        }
        String scopedTable = uri.getResourceTableName();
        JsonNode descriptor = getJson(dsBase + "/api/v1/resources/" + encode(resourceName));
        if (!descriptor.path("enabled").asBoolean(true)) {
            throw new IllegalStateException("Remote exposed resource '" + resourceName + "' is disabled");
        }
        boolean remoteReadOnly = descriptor.path("readOnly").asBoolean(false);
        boolean allowQuery = descriptor.path("allowQuery").asBoolean(false);
        String desc = textOrNull(descriptor, "description");
        List<String> tables = readStringArray(descriptor.get("tables"));
        List<ColumnMetadata> columns = List.of();

        if (scopedTable != null && !scopedTable.isBlank()) {
            TableMetadata schema = getSchema(RemoteTargetKind.RESOURCE.schemaUrl(dsBase, resourceName, scopedTable));
            scopedTable = schema.tableName();
            tables = List.of(scopedTable);
            columns = schema.columns();
        } else if (tables.isEmpty()) {
            JsonNode tNode = getJson(RemoteTargetKind.RESOURCE.tablesUrl(dsBase, resourceName));
            tables = readStringArray(tNode.get("tables"));
        }

        String suggested = sanitizeId(scopedTable != null ? resourceName + "-" + scopedTable : resourceName);
        return new PreviewResult(
                uri.toString(), uri.getSiteId(), remoteDsId, resolvedBaseUrl, suggested,
                RemoteTargetKind.RESOURCE.wireName(), resourceName, scopedTable, tables,
                defaultQuery, remoteReadOnly, allowQuery, desc, columns);
    }

    private PreviewResult previewRestResource(SiteUri uri, String resolvedBaseUrl, Map<String, String> defaultQuery) {
        String remoteDsId = uri.getDatasheetId();
        String dsBase = RemoteTargetKind.datasheetBaseUrl(resolvedBaseUrl, remoteDsId);
        String restId = uri.getRestDatasourceId();
        if (restId == null || restId.isBlank()) {
            throw new IllegalArgumentException("Missing REST datasource id in URI: " + uri);
        }
        List<String> resSegs = uri.getResourceSegments();
        String scopedTable = resSegs.size() >= 2 ? resSegs.get(1) : null;
        JsonNode resListNode = getJson(RemoteTargetKind.REST.tablesUrl(dsBase, restId));
        List<String> tables = readStringArray(resListNode.get("resources"));
        boolean remoteReadOnly = fetchFlagFromList(dsBase + "/api/v1/rest", "restDatasources", restId);
        List<ColumnMetadata> columns = List.of();

        if (scopedTable != null && !scopedTable.isBlank()) {
            TableMetadata schema = getSchema(RemoteTargetKind.REST.schemaUrl(dsBase, restId, scopedTable));
            scopedTable = schema.tableName();
            tables = List.of(scopedTable);
            columns = schema.columns();
            if (schema.columns().stream().noneMatch(ColumnMetadata::editable)) {
                remoteReadOnly = true;
            }
        }

        String suggested = sanitizeId(scopedTable != null ? "rest-" + restId + "-" + scopedTable : "rest-" + restId);
        return new PreviewResult(
                uri.toString(), uri.getSiteId(), remoteDsId, resolvedBaseUrl, suggested,
                RemoteTargetKind.REST.wireName(), restId, scopedTable, tables,
                defaultQuery, remoteReadOnly, false, "External ds:// REST resource " + uri, columns);
    }

    private PreviewResult previewDirectTable(SiteUri uri, String resolvedBaseUrl, Map<String, String> defaultQuery) {
        String remoteDsId = uri.getDatasheetId();
        String dsBase = RemoteTargetKind.datasheetBaseUrl(resolvedBaseUrl, remoteDsId);
        String dsId = Objects.requireNonNull(uri.getDatasourceId(), "ds:// URI missing datasourceId");
        String table = Objects.requireNonNull(uri.getTableName(), "ds:// URI missing tableName");
        boolean isGit = dsId.toLowerCase().startsWith("git:");
        boolean isFile = dsId.toLowerCase().startsWith("file:");
        RemoteTargetKind target = isGit
                ? RemoteTargetKind.GIT_TABLE
                : (isFile ? RemoteTargetKind.FILE : RemoteTargetKind.SQL_TABLE);
        TableMetadata schema = getSchema(target.schemaUrl(dsBase, dsId, table));
        boolean remoteReadOnly;
        if (isGit) {
            remoteReadOnly = !GitGridSchemas.TABLE_SOURCE_FILES.equalsIgnoreCase(schema.tableName());
        } else if (isFile) {
            remoteReadOnly = schema.columns().stream().noneMatch(ColumnMetadata::editable);
        } else {
            remoteReadOnly = fetchFlagFromList(dsBase + "/api/v1/datasources", "datasources", dsId);
        }

        String suggested = sanitizeId(dsId.replace(':', '-') + "-" + schema.tableName());
        return new PreviewResult(
                uri.toString(), uri.getSiteId(), remoteDsId, resolvedBaseUrl, suggested,
                target.wireName(), dsId, schema.tableName(), List.of(schema.tableName()),
                defaultQuery, remoteReadOnly, false, "External ds:// table " + uri, schema.columns());
    }

    private String dsBaseUrl(ExternalDsConfig cfg) {
        return RemoteTargetKind.datasheetBaseUrl(resolveBaseUrl(cfg), cfg.remoteDatasheetId());
    }

    private static String extractDatasheetIdHint(String peerOrUrl) {
        if (peerOrUrl == null || peerOrUrl.isBlank()) {
            return null;
        }
        String trimmed = peerOrUrl.trim();
        if (trimmed.toLowerCase().startsWith("ds://")) {
            SiteUri parsed = SiteUri.parse(trimmed);
            return parsed.hasDatasheetScope() ? parsed.getDatasheetId() : null;
        }
        try {
            URI u = URI.create(trimmed);
            String path = u.getRawPath();
            if (path != null) {
                String[] parts = path.split("/");
                for (int i = 0; i < parts.length - 1; i++) {
                    if ("datasheets".equalsIgnoreCase(parts[i]) && !parts[i + 1].isBlank()) {
                        return UrlPathSupport.decodePathSegment(parts[i + 1]);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // ==================== Resolution & Guard Helpers ====================

    private String resolveDiscoveryBaseUrl(String peerOrUrl) {
        if (peerOrUrl.startsWith("http://") || peerOrUrl.startsWith("https://")) {
            URI parsed = URI.create(peerOrUrl);
            String origin = parsed.getScheme() + "://" + parsed.getAuthority();
            return stripTrailingSlash(origin);
        }
        String siteId = peerOrUrl;
        if (peerOrUrl.toLowerCase().startsWith("ds://")) {
            siteId = SiteUri.parse(peerOrUrl).getSiteId();
        }
        String lookupId = siteId;
        return siteRegistry.resolveBaseUrl(lookupId)
                .map(ExternalDsDataService::stripTrailingSlash)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown peer Site '" + lookupId + "'. Enter a Site base URL (e.g. http://127.0.0.1:8080) or register the peer."));
    }

    private static void requireGitSourceFilesWritable(String canonicalTable) {
        if (!GitGridSchemas.TABLE_SOURCE_FILES.equalsIgnoreCase(canonicalTable)) {
            throw new SecurityException("Git table is read-only: " + canonicalTable);
        }
    }

    private static void requireWritable(ExternalDsConfig cfg) {
        if (cfg.effectiveReadOnly()) {
            throw new SecurityException("External ds:// datasource 'ds:" + cfg.id() + "' is read-only");
        }
    }

    private static String requireAllowedTable(ExternalDsConfig cfg, String tableName) {
        if (cfg.scopedTableName() != null && !cfg.scopedTableName().isBlank()) {
            if (!cfg.scopedTableName().equalsIgnoreCase(tableName)) {
                throw new IllegalArgumentException(
                        "Table '" + tableName + "' is outside scoped ds:// resource (only '"
                                + cfg.scopedTableName() + "' is linked)");
            }
            return cfg.scopedTableName();
        }
        if (!cfg.tables().isEmpty()) {
            for (String t : cfg.tables()) {
                if (t.equalsIgnoreCase(tableName)) {
                    return t;
                }
            }
            throw new IllegalArgumentException("Table '" + tableName + "' not found in ds:" + cfg.id());
        }
        return tableName;
    }

    private String resolveBaseUrlForPreview(String siteId, String peerBaseUrl) {
        if (peerBaseUrl != null && !peerBaseUrl.isBlank()) {
            return stripTrailingSlash(peerBaseUrl.trim());
        }
        return siteRegistry.resolveBaseUrl(siteId)
                .map(ExternalDsDataService::stripTrailingSlash)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown peer Site '" + siteId + "'. Provide peerBaseUrl or register the peer via /api/v1/peers."));
    }

    private String resolveBaseUrl(ExternalDsConfig cfg) {
        return siteRegistry.resolveBaseUrl(cfg.siteId())
                .map(ExternalDsDataService::stripTrailingSlash)
                .or(() -> Optional.ofNullable(cfg.peerBaseUrl())
                        .filter(s -> !s.isBlank())
                        .map(ExternalDsDataService::stripTrailingSlash))
                .orElseThrow(() -> new IllegalStateException("No baseUrl available for peer Site: " + cfg.siteId()));
    }

    // ==================== HTTP & JSON Helpers ====================

    private boolean fetchFlagFromList(String listUrl, String arrayField, String targetId) {
        try {
            JsonNode root = getJson(listUrl);
            for (JsonNode item : root.path(arrayField)) {
                if (targetId.equalsIgnoreCase(item.path("id").asText())) {
                    return item.path("readOnly").asBoolean(false);
                }
            }
        } catch (Exception ignored) {
            // Fall back to schema inspection
        }
        return false;
    }

    private TableMetadata getSchema(String url) {
        HttpResponse<String> response = sendHttp("GET", url, null, null);
        throwIfError(response);
        return readValue(response.body(), TableMetadata.class);
    }

    private JsonNode getJson(String url) {
        HttpResponse<String> response = sendHttp("GET", url, null, null);
        throwIfError(response);
        try {
            return JsonSupport.MAPPER.readTree(response.body());
        } catch (IOException e) {
            throw new IllegalStateException("Invalid JSON response from " + url + ": " + e.getMessage(), e);
        }
    }

    private HttpResponse<String> sendHttp(String method, String url, Object body, String txId) {
        try {
            URI safeUri = UrlPathSupport.assertSafeOutboundUrl(url);
            String bearer = IamContext.currentBearerToken();
            boolean sendBearer = bearer != null && !bearer.isBlank() && isRegisteredPeerOrigin(safeUri);
            boolean isGet = "GET".equalsIgnoreCase(method);
            String originPrefix = safeUri.getScheme() + "://" + safeUri.getAuthority();
            String cacheKey = isGet ? (url + "|" + (sendBearer ? HttpEtagCache.sha256Short(bearer) : "anon")) : null;
            HttpEtagCache.CachedEntry cached = isGet ? etagCache.get(cacheKey) : null;

            HttpResponse<String> resp = sendSingleHttp(
                    method, safeUri, sendBearer ? bearer : null, body, txId, cached != null ? cached.etag() : null);
            int status = resp.statusCode();
            if (isGet && status == 304) {
                if (cached != null) {
                    Map<String, String> merged = new LinkedHashMap<>(cached.headers());
                    merged.putAll(HttpEtagCache.extractSafeHeaders(resp.headers()));
                    String refreshedEtag = HttpEtagSupport.firstHeaderIgnoreCase(merged, "ETag");
                    if (refreshedEtag != null && !HttpEtagCache.isNoStore(resp.headers())) {
                        etagCache.put(cacheKey, refreshedEtag, cached.body(), merged);
                    }
                    return new CachedHttpResponse(resp, 200, cached.body(), toHttpHeaders(merged));
                }
                HttpResponse<String> retry = sendSingleHttp(method, safeUri, sendBearer ? bearer : null, body, txId, null);
                if (retry.statusCode() == 304) {
                    throw new IllegalStateException("Remote Site returned 304 Not Modified with no cached representation: " + url);
                }
                if (retry.statusCode() >= 200 && retry.statusCode() < 300) {
                    etagCache.putIfNotNoStore(cacheKey, retry.headers(), retry.body());
                }
                return retry;
            }
            if (isGet && status >= 200 && status < 300) {
                etagCache.putIfNotNoStore(cacheKey, resp.headers(), resp.body());
            } else if (!isGet && status < 400 && isMutatingMethod(method)) {
                etagCache.invalidateByPrefix(originPrefix);
            }
            return resp;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Remote Site ds:// call failed (" + url + "): " + e.getMessage(), e);
        }
    }

    private HttpResponse<String> sendSingleHttp(
            String method,
            URI safeUri,
            String bearer,
            Object body,
            String txId,
            String cachedIfNoneMatch) throws IOException, InterruptedException {
        HttpRequest.Builder req = HttpRequest.newBuilder(safeUri)
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json");
        if (bearer != null && !bearer.isBlank()) {
            req.header("Authorization", "Bearer " + bearer);
        }
        if (cachedIfNoneMatch != null && !cachedIfNoneMatch.isBlank()) {
            req.header("If-None-Match", cachedIfNoneMatch);
        }
        if (txId != null && !txId.isBlank()) {
            req.header("X-Datasheet-Tx", txId);
        }
        if (body != null && !"GET".equals(method) && !"HEAD".equals(method) && !"DELETE".equals(method)) {
            req.header("Content-Type", "application/json");
            req.method(method, HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        } else {
            req.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static boolean isMutatingMethod(String method) {
        return "POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)
                || "PATCH".equalsIgnoreCase(method) || "DELETE".equalsIgnoreCase(method);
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

    private record CachedHttpResponse(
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

    private boolean isRegisteredPeerOrigin(URI target) {
        String targetOrigin = target.getScheme() + "://" + target.getAuthority();
        for (SiteRegistry.PeerSite peer : siteRegistry.listPeers()) {
            try {
                URI peerUri = URI.create(peer.baseUrl());
                if (targetOrigin.equalsIgnoreCase(peerUri.getScheme() + "://" + peerUri.getAuthority())) {
                    return true;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return false;
    }

    private void throwIfError(HttpResponse<String> response) {
        int status = response.statusCode();
        if (status == 304) {
            throw new IllegalStateException("Remote Site returned unexpected 304 Not Modified without cached representation");
        }
        if (status < 400) {
            return;
        }
        Map<String, Object> parsed = parseJsonMap(response.body());
        String statusFlag = parsed.get("status") != null ? String.valueOf(parsed.get("status")) : null;
        String message = firstNonBlank(parsed.get("reason"), parsed.get("error"), parsed.get("message"), response.body());
        if (status == 412 || status == 428) {
            String currentEtag = response.headers().firstValue("ETag")
                    .orElseGet(() -> parsed.get("currentEtag") != null ? String.valueOf(parsed.get("currentEtag")) : null);
            throw new PreconditionFailedException(status, currentEtag, message);
        }
        if (status == 422 || "REJECTED".equalsIgnoreCase(statusFlag)) {
            String column = parsed.get("column") != null ? String.valueOf(parsed.get("column")) : null;
            throw new RemoteRejectionException(422, column, message);
        }
        if (status == 410) {
            Object oldId = parsed.get("oldId");
            Object newId = parsed.get("newId");
            if (oldId != null && newId != null) {
                String kind = parsed.get("kind") != null ? String.valueOf(parsed.get("kind")) : "SQL";
                String renamedAt = parsed.get("renamedAt") != null ? String.valueOf(parsed.get("renamedAt")) : null;
                throw new DatasourceRenamedException(new DatasourceRenameRecord(
                        kind, String.valueOf(oldId), String.valueOf(newId), renamedAt));
            }
            throw new IllegalArgumentException(message);
        }
        if (status == 403) throw new SecurityException(message);
        if (status == 409) throw new IllegalStateException(message);
        if (status == 400 || status == 404) throw new IllegalArgumentException(message);
        throw new IllegalStateException("Remote Site request failed (" + status + "): " + message);
    }

    private <T> T readValue(String body, Class<T> type) {
        try {
            return JsonSupport.MAPPER.readValue(body, type);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to deserialize remote Site payload: " + e.getMessage(), e);
        }
    }

    private Map<String, Object> parseJsonMap(String body) {
        if (body == null || body.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            return JsonSupport.MAPPER.readValue(body, new TypeReference<>() {});
        } catch (Exception ignored) {
            return Collections.emptyMap();
        }
    }

    private static List<String> readStringArray(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : node) {
            String val = item.asText("");
            if (!val.isBlank()) {
                out.add(val);
            }
        }
        return out;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode child = node.path(field);
        if (child.isMissingNode() || child.isNull()) {
            return null;
        }
        String text = child.asText();
        return text.isBlank() ? null : text;
    }

    private static String firstNonBlank(Object... candidates) {
        for (Object c : candidates) {
            if (c != null) {
                String s = String.valueOf(c).trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return "Remote Site error";
    }

    private static String sanitizeId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "remote-ds";
        }
        String cleaned = raw.trim().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        return cleaned.isBlank() ? "remote-ds" : cleaned;
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String appendQuery(String baseUrl, Map<String, String> queryParams) {
        if (queryParams == null || queryParams.isEmpty()) {
            return baseUrl;
        }
        StringBuilder sb = new StringBuilder(baseUrl).append(baseUrl.contains("?") ? '&' : '?');
        boolean first = true;
        for (Map.Entry<String, String> entry : queryParams.entrySet()) {
            if (!first) sb.append('&');
            first = false;
            sb.append(encode(entry.getKey()))
                    .append('=')
                    .append(encode(entry.getValue() == null ? "" : entry.getValue()));
        }
        return sb.toString();
    }
}
