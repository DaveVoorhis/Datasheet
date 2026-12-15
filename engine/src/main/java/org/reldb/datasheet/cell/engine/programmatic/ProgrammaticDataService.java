package org.reldb.datasheet.cell.engine.programmatic;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.catalog.PageCursor;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.resource.RemoteRejectionException;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasourceRequest;
import org.reldb.datasheet.cell.sdk.DatasourceResponse;
import org.reldb.datasheet.cell.sdk.PluginMetadata;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Execution facade bridging {@link ProgrammaticDatasourceCatalog} entries to
 * {@link org.reldb.datasheet.cell.sdk.DatasourcePlugin} implementations across
 * in-process JVM and polyglot container workers.
 */
@Slf4j
@RequiredArgsConstructor
public class ProgrammaticDataService {

    private record CapabilitySnapshot(boolean readOnly, boolean supportsQuery) {
    }

    private final ProgrammaticDatasourceCatalog catalog;
    private final LogicExecutor logicExecutor;
    private final HookRegistry hookRegistry;
    @Setter
    private volatile GuardedMutationService mutationService;

    private final Map<String, CapabilitySnapshot> capabilityCache = new ConcurrentHashMap<>();
    private final Map<String, Boolean> tableReadOnlyCache = new ConcurrentHashMap<>();

    public void invalidateCache(String id) {
        String key = ProgrammaticDatasourceCatalog.normalizeId(id).toLowerCase();
        capabilityCache.remove(key);
        tableReadOnlyCache.keySet().removeIf(k -> k.startsWith(key + "::"));
    }

    public void clearCache() {
        capabilityCache.clear();
        tableReadOnlyCache.clear();
    }

    public List<String> listTables(String dsId) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.LIST_TABLES).build();
        DatasourceResponse resp = invoke(cfg, req);
        assertSuccess(resp, "LIST_TABLES", cfg.fullDatasourceId());
        recordCapabilities(cfg, resp);
        return resp.getTables() == null ? List.of() : resp.getTables();
    }

    public boolean isReadOnly(String dsId) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        if (cfg.readOnly()) {
            return true;
        }
        CapabilitySnapshot cap = ensureCapabilities(cfg);
        return cap.readOnly();
    }

    public boolean isTableReadOnly(String dsId, String tableName) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        if (cfg.readOnly()) {
            return true;
        }
        if (isReadOnly(dsId)) {
            return true;
        }
        String cacheKey = tableCacheKey(cfg.id(), tableName);
        Boolean cached = tableReadOnlyCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        try {
            TableMetadata meta = inspectTable(dsId, tableName);
            return tableReadOnlyCache.getOrDefault(cacheKey,
                    meta.columns().stream().noneMatch(ColumnMetadata::editable));
        } catch (Exception e) {
            return false;
        }
    }

    public boolean supportsQuery(String dsId) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        if (cfg.supportsQuery() != null) {
            return cfg.supportsQuery();
        }
        return ensureCapabilities(cfg).supportsQuery();
    }

    public TableMetadata inspectTable(String dsId, String tableName) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.INSPECT_TABLE)
                .tableName(tableName)
                .build();
        DatasourceResponse resp = invoke(cfg, req);
        assertSuccess(resp, "INSPECT_TABLE", cfg.fullDatasourceId() + "/" + tableName);

        TableMetadata raw = resp.getTableMetadata();
        if (raw == null) {
            throw new IllegalStateException("DatasourcePlugin '" + cfg.pluginName()
                    + "' returned no tableMetadata for " + cfg.fullDatasourceId() + "." + tableName);
        }

        boolean effectiveRo = cfg.readOnly()
                || Boolean.TRUE.equals(resp.getReadOnly())
                || (resp.getReadOnly() == null && raw.columns().stream().noneMatch(ColumnMetadata::editable)
                && isReadOnly(dsId));
        tableReadOnlyCache.put(tableCacheKey(cfg.id(), tableName), effectiveRo);

        List<ColumnMetadata> columns = effectiveRo
                ? raw.columns().stream()
                        .map(c -> new ColumnMetadata(
                                c.name(), c.nativeType(), c.datasheetType(),
                                c.nullable(), c.primaryKey(), false, c.maxLength(), c.defaultValue(), c.customType()))
                        .toList()
                : raw.columns();

        List<PluginMetadata> plugins = mergeAttachedPlugins(cfg, raw);
        String resolvedTableName = (raw.tableName() == null || raw.tableName().isBlank()) ? tableName : raw.tableName();
        String resolvedTableType = (raw.tableType() == null || raw.tableType().isBlank())
                ? "PROGRAMMATIC_VIRTUAL"
                : raw.tableType();

        return new TableMetadata(
                cfg.fullDatasourceId(),
                resolvedTableName,
                resolvedTableType,
                raw.primaryKeyColumns(),
                columns,
                plugins,
                false,
                raw.foreignKeys(),
                raw.lookups());
    }

    public QueryResult listRows(
            String dsId,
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
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        int boundedLimit = Math.clamp(limit <= 0 ? 100 : limit, 1, 1000);
        PageCursor cursor = PageCursor.decode(rawCursor);
        int effectiveOffset = (cursor != null && PageCursor.MODE_OFFSET.equals(cursor.mode()) && cursor.offset() != null)
                ? cursor.offset()
                : Math.max(0, offset);

        DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.LIST_ROWS)
                .tableName(tableName)
                .queryParams(queryParams == null ? Collections.emptyMap() : queryParams)
                .limit(boundedLimit)
                .offset(effectiveOffset)
                .cursor(rawCursor)
                .sortBy(sortBy)
                .sortDir(sortDir)
                .filter(filter)
                .filterColumn(filterColumn)
                .includeTotal(includeTotal)
                .build();

        DatasourceResponse resp = invoke(cfg, req);
        assertSuccess(resp, "LIST_ROWS", cfg.fullDatasourceId() + "/" + tableName);

        QueryResult rawResult = resp.getQueryResult();
        if (rawResult == null) {
            rawResult = QueryResult.empty();
        }
        if (rawResult.getPageInfo() != null) {
            return rawResult;
        }

        // Apply uniform filter, sort, and offset cursor pagination when plugin returns raw rows
        List<Map<String, Object>> rows = rawResult.getRows();

        String trimmedFilter = (filter == null || filter.isBlank()) ? null : filter.trim();
        if (trimmedFilter != null) {
            String needle = trimmedFilter.toLowerCase();
            String colFilter = (filterColumn == null || filterColumn.isBlank()) ? null : filterColumn.trim();
            rows = rows.stream()
                    .filter(row -> matchesFilter(row, needle, colFilter))
                    .toList();
        }

        String effectiveSortBy = (sortBy == null || sortBy.isBlank()) ? null : sortBy.trim();
        String effectiveSortDir = (sortDir == null || sortDir.isBlank()) ? "ASC" : sortDir.trim();
        if (effectiveSortBy != null) {
            String[] colTokens = effectiveSortBy.split(",");
            String[] dirTokens = effectiveSortDir.split(",");
            List<String> sortCols = new ArrayList<>();
            List<Boolean> sortDescs = new ArrayList<>();
            for (int i = 0; i < colTokens.length; i++) {
                String col = colTokens[i].trim();
                if (col.isEmpty()) continue;
                String rawDir = i < dirTokens.length
                        ? dirTokens[i].trim()
                        : (dirTokens.length == 1 ? dirTokens[0].trim() : "ASC");
                sortCols.add(col);
                sortDescs.add("DESC".equalsIgnoreCase(rawDir));
            }
            if (!sortCols.isEmpty()) {
                rows = new ArrayList<>(rows);
                rows.sort((a, b) -> {
                    for (int i = 0; i < sortCols.size(); i++) {
                        String col = sortCols.get(i);
                        int cmp = compareCellValues(findCaseInsensitive(a, col), findCaseInsensitive(b, col), sortDescs.get(i));
                        if (cmp != 0) return cmp;
                    }
                    return 0;
                });
            }
        }

        long totalCount = rows.size();
        List<Map<String, Object>> pageRows;
        boolean hasMore;
        if (effectiveOffset < rows.size()) {
            int end = Math.min(rows.size(), effectiveOffset + boundedLimit);
            pageRows = rows.subList(effectiveOffset, end);
            hasMore = end < rows.size();
        } else {
            pageRows = List.of();
            hasMore = false;
        }
        boolean hasPrev = effectiveOffset > 0;
        String nextCursor = hasMore ? PageCursor.offset(effectiveOffset + boundedLimit).encode() : null;
        String prevCursor = hasPrev ? PageCursor.offset(Math.max(0, effectiveOffset - boundedLimit)).encode() : null;

        Set<String> colSet = new LinkedHashSet<>(rawResult.getColumns());
        for (Map<String, Object> row : pageRows) {
            colSet.addAll(row.keySet());
        }

        QueryResult.PageInfo pageInfo = new QueryResult.PageInfo(
                boundedLimit,
                hasMore,
                hasPrev,
                nextCursor,
                prevCursor,
                includeTotal ? totalCount : null,
                false,
                effectiveSortBy,
                effectiveSortDir,
                trimmedFilter);
        return new QueryResult(new ArrayList<>(colSet), pageRows, pageInfo);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(String dsId, String tableName, String primaryKey, String txId) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.GET_ROW)
                .tableName(tableName)
                .primaryKey(primaryKey)
                .transactionId(txId)
                .build();
        DatasourceResponse resp = invoke(cfg, req);
        if (resp.getStatusCode() == 404) {
            return Optional.empty();
        }
        if (resp.getStatusCode() == 405 || resp.getStatusCode() == 501) {
            TableMetadata schema = inspectTable(dsId, tableName);
            String pkCol = schema.primaryKeyColumns().isEmpty() ? "id" : schema.primaryKeyColumns().getFirst();
            QueryResult all = listRows(dsId, tableName, Collections.emptyMap(), 1000, 0, null, null, null, null, null, false);
            return all.getRows().stream()
                    .filter(r -> primaryKey != null && primaryKey.equals(String.valueOf(findCaseInsensitive(r, pkCol))))
                    .findFirst();
        }
        assertSuccess(resp, "GET_ROW", cfg.fullDatasourceId() + "/" + tableName + "/" + primaryKey);
        return Optional.ofNullable(resp.getRow());
    }

    public Map<String, Object> insertRow(String dsId, String tableName, Map<String, Object> values, String txId) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        if (isTableReadOnly(dsId, tableName)) {
            throw new SecurityException("Programmatic datasource '" + cfg.fullDatasourceId()
                    + "' (table '" + tableName + "') is read-only");
        }
        DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.INSERT_ROW)
                .tableName(tableName)
                .values(values)
                .transactionId(txId)
                .build();
        DatasourceResponse resp = invoke(cfg, req);
        assertSuccess(resp, "INSERT_ROW", cfg.fullDatasourceId() + "/" + tableName);
        if (resp.getRow() != null) {
            return resp.getRow();
        }
        return values == null ? Map.of() : new LinkedHashMap<>(values);
    }

    public int updateRow(
            String dsId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        if (isTableReadOnly(dsId, tableName)) {
            throw new SecurityException("Programmatic datasource '" + cfg.fullDatasourceId()
                    + "' (table '" + tableName + "') is read-only");
        }
        DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.UPDATE_ROW)
                .tableName(tableName)
                .primaryKey(primaryKey)
                .values(updates)
                .methodOverride(methodOverride)
                .transactionId(txId)
                .build();
        DatasourceResponse resp = invoke(cfg, req);
        if (resp.getStatusCode() == 404) {
            return 0;
        }
        assertSuccess(resp, "UPDATE_ROW", cfg.fullDatasourceId() + "/" + tableName + "/" + primaryKey);
        if (resp.getAffected() != null) {
            return resp.getAffected();
        }
        return 1;
    }

    public int deleteRow(String dsId, String tableName, String primaryKey, String txId) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        if (isTableReadOnly(dsId, tableName)) {
            throw new SecurityException("Programmatic datasource '" + cfg.fullDatasourceId()
                    + "' (table '" + tableName + "') is read-only");
        }
        DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.DELETE_ROW)
                .tableName(tableName)
                .primaryKey(primaryKey)
                .transactionId(txId)
                .build();
        DatasourceResponse resp = invoke(cfg, req);
        if (resp.getStatusCode() == 404) {
            return 0;
        }
        assertSuccess(resp, "DELETE_ROW", cfg.fullDatasourceId() + "/" + tableName + "/" + primaryKey);
        return resp.getAffected() != null ? resp.getAffected() : 1;
    }

    public QueryResult executeQuery(String dsId, String sql, Object... params) {
        ProgrammaticDatasourceConfig cfg = catalog.get(dsId);
        if (!supportsQuery(dsId)) {
            throw new UnsupportedOperationException(
                    "Queries are not supported on programmatic datasource '" + cfg.fullDatasourceId() + "'");
        }
        List<Object> paramList = params == null ? List.of() : Arrays.asList(params);
        DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.QUERY)
                .sql(sql)
                .params(paramList)
                .build();
        DatasourceResponse resp = invoke(cfg, req);
        if (resp.getStatusCode() == 405 || resp.getStatusCode() == 501) {
            throw new UnsupportedOperationException(resp.getError() != null
                    ? resp.getError()
                    : "Query not supported by plugin '" + cfg.pluginName() + "'");
        }
        assertSuccess(resp, "QUERY", cfg.fullDatasourceId());
        return resp.getQueryResult() != null ? resp.getQueryResult() : QueryResult.empty();
    }

    private DatasourceResponse invoke(ProgrammaticDatasourceConfig cfg, DatasourceRequest req) {
        CellContext ctx = mutationService != null
                ? mutationService.createContext(cfg.fullDatasourceId(), req.getTransactionId())
                : null;
        DatasourceResponse resp = logicExecutor.executeDatasource(cfg, req, ctx);
        return resp == null
                ? DatasourceResponse.error(500, "DatasourcePlugin returned null response")
                : resp;
    }

    private DatasourceRequest.DatasourceRequestBuilder baseBuilder(
            ProgrammaticDatasourceConfig cfg,
            DatasourceRequest.Operation op) {
        return DatasourceRequest.builder()
                .operation(op)
                .datasourceId(cfg.fullDatasourceId())
                .config(cfg.config());
    }

    private CapabilitySnapshot ensureCapabilities(ProgrammaticDatasourceConfig cfg) {
        String key = cfg.id().toLowerCase();
        CapabilitySnapshot existing = capabilityCache.get(key);
        if (existing != null) {
            return existing;
        }
        try {
            DatasourceRequest req = baseBuilder(cfg, DatasourceRequest.Operation.LIST_TABLES).build();
            DatasourceResponse resp = invoke(cfg, req);
            if (resp.isSuccess()) {
                return recordCapabilities(cfg, resp);
            }
        } catch (Exception e) {
            log.debug("Failed probing capabilities for {}: {}", cfg.fullDatasourceId(), e.getMessage());
        }
        boolean ro = cfg.readOnly();
        boolean sq = Boolean.TRUE.equals(cfg.supportsQuery());
        return new CapabilitySnapshot(ro, sq);
    }

    private CapabilitySnapshot recordCapabilities(ProgrammaticDatasourceConfig cfg, DatasourceResponse resp) {
        boolean ro = cfg.readOnly() || Boolean.TRUE.equals(resp.getReadOnly());
        boolean sq = cfg.supportsQuery() != null
                ? cfg.supportsQuery()
                : Boolean.TRUE.equals(resp.getSupportsQuery());
        CapabilitySnapshot snap = new CapabilitySnapshot(ro, sq);
        capabilityCache.put(cfg.id().toLowerCase(), snap);
        return snap;
    }

    private List<PluginMetadata> mergeAttachedPlugins(ProgrammaticDatasourceConfig cfg, TableMetadata raw) {
        List<PluginMetadata> out = new ArrayList<>();
        if (raw.attachedPlugins() != null) {
            out.addAll(raw.attachedPlugins());
        }
        String fullId = cfg.fullDatasourceId();
        String table = raw.tableName();
        List<PluginHook> hooks = new ArrayList<>(hookRegistry.findForTable(fullId, table));
        for (PluginHook h : hookRegistry.findForTable(cfg.id(), table)) {
            if (hooks.stream().noneMatch(existing -> existing.hookId().equals(h.hookId()))) {
                hooks.add(h);
            }
        }
        for (PluginHook h : hooks) {
            out.add(new PluginMetadata(
                    h.pluginName(),
                    h.className(),
                    h.gitRepo(),
                    h.gitCommitHash(),
                    h.runtime(),
                    h.columnName()));
        }
        return out;
    }

    private static void assertSuccess(DatasourceResponse resp, String op, String target) {
        int code = resp.getStatusCode();
        if (code >= 200 && code < 300) {
            return;
        }
        String msg = resp.getError() != null && !resp.getError().isBlank()
                ? resp.getError()
                : "Programmatic datasource " + op + " failed (" + code + ") on " + target;
        if (code == 403) {
            throw new SecurityException(msg);
        }
        if (code == 422) {
            throw new RemoteRejectionException(422, null, msg);
        }
        throw new IllegalArgumentException(msg);
    }

    private static String tableCacheKey(String id, String tableName) {
        return ProgrammaticDatasourceCatalog.normalizeId(id).toLowerCase()
                + "::" + (tableName == null ? "" : tableName.trim().toLowerCase());
    }

    private static boolean matchesFilter(Map<String, Object> row, String needle, String filterColumn) {
        if (filterColumn != null) {
            Object val = findCaseInsensitive(row, filterColumn);
            return val != null && String.valueOf(val).toLowerCase().contains(needle);
        }
        for (Object val : row.values()) {
            if (val != null && String.valueOf(val).toLowerCase().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static Object findCaseInsensitive(Map<String, Object> row, String col) {
        if (row == null || col == null) {
            return null;
        }
        if (row.containsKey(col)) {
            return row.get(col);
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(col)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static int compareCellValues(Object a, Object b, boolean desc) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
        int cmp;
        if (a instanceof Number na && b instanceof Number nb) {
            cmp = Double.compare(na.doubleValue(), nb.doubleValue());
        } else {
            cmp = String.valueOf(a).compareToIgnoreCase(String.valueOf(b));
        }
        return desc ? -cmp : cmp;
    }
}
