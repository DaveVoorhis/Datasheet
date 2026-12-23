package org.reldb.datasheet.resource;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.util.SqlReadOnlyGuard;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Registry and policy-enforcement facade for datasources exposed by this Datasheet Cell
 * as named {@code ds://<cellId>/resources/<resourceName>} URI resources.
 *
 * <p>Delegates uniformly to {@link DataProviderRegistry} so any registered {@link GridDataProvider}
 * (SQL, REST, Git, linked {@code ds://}, or future custom providers) is exposable without
 * provider-specific branching.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class ExposedResourceService {

    private static final Pattern SAFE_RESOURCE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]*");

    private final DataProviderRegistry providerRegistry;
    private final Map<String, ExposedDatasourceResource> resources = new ConcurrentHashMap<>();
    @Setter
    private volatile String datasheetId = "default";
    @Setter
    private volatile IamService iamService;
    @Setter
    private volatile DatasheetTypeService typeService;

    public ExposedDatasourceResource expose(String cellId, ExposedResourceRequest req) throws Exception {
        if (req == null || req.datasourceId() == null || req.datasourceId().isBlank()) {
            throw new IllegalArgumentException("datasourceId must not be blank");
        }
        String rawDsId = req.datasourceId().trim();
        GridDataProvider provider = providerRegistry.resolve(rawDsId);
        String canonicalDsId = provider.canonicalizeDatasourceId(rawDsId);
        String sourceKind = provider.sourceKind();

        String rawName = (req.resourceName() == null || req.resourceName().isBlank())
                ? canonicalDsId.replace(':', '-')
                : req.resourceName().trim();
        if (!SAFE_RESOURCE_NAME.matcher(rawName).matches()) {
            throw new IllegalArgumentException("Invalid resourceName: " + rawName);
        }

        List<String> includedTables = normalizeIncludedTables(provider, canonicalDsId, req.includedTables());
        boolean readOnly = Boolean.TRUE.equals(req.readOnly());
        boolean allowQuery = req.allowQuery() != null ? req.allowQuery() : provider.supportsQuery(canonicalDsId);
        boolean enabled = req.enabled() == null || req.enabled();

        String existingKey = findKeyIgnoreCase(rawName);
        ExposedDatasourceResource existing = existingKey != null ? resources.get(existingKey) : null;
        String storedName = existingKey != null ? existingKey : rawName;
        ExposedDatasourceResource resource = new ExposedDatasourceResource(
                storedName,
                canonicalDsId,
                sourceKind,
                req.description() != null && !req.description().isBlank() ? req.description().trim() : null,
                includedTables,
                readOnly,
                allowQuery,
                enabled,
                existing != null ? existing.createdAt() : null);
        resources.put(storedName, resource);
        log.info("Exposed datasource '{}' ({}) as {}",
                resource.datasourceId(), resource.sourceKind(), resource.uriForCell(cellId, datasheetId));
        return resource;
    }

    public ExposedDatasourceResource patch(String resourceName, Map<String, Object> updates) throws Exception {
        ExposedDatasourceResource current = requireExisting(resourceName);
        String nextDescription = updates.containsKey("description")
                ? (updates.get("description") == null || String.valueOf(updates.get("description")).isBlank()
                        ? null : String.valueOf(updates.get("description")).trim())
                : current.description();
        boolean nextReadOnly = updates.containsKey("readOnly")
                ? Boolean.parseBoolean(String.valueOf(updates.get("readOnly")))
                : current.readOnly();
        boolean nextAllowQuery = updates.containsKey("allowQuery")
                ? Boolean.parseBoolean(String.valueOf(updates.get("allowQuery")))
                : current.allowQuery();
        boolean nextEnabled = updates.containsKey("enabled")
                ? Boolean.parseBoolean(String.valueOf(updates.get("enabled")))
                : current.enabled();

        List<String> nextIncludedTables = current.includedTables();
        if (updates.containsKey("includedTables")) {
            Object rawTables = updates.get("includedTables");
            List<String> requested = new ArrayList<>();
            if (rawTables instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        requested.add(String.valueOf(item).trim());
                    }
                }
            }
            GridDataProvider provider = providerRegistry.resolve(current.datasourceId());
            nextIncludedTables = normalizeIncludedTables(provider, current.datasourceId(), requested);
        }

        ExposedDatasourceResource updated = new ExposedDatasourceResource(
                current.resourceName(),
                current.datasourceId(),
                current.sourceKind(),
                nextDescription,
                nextIncludedTables,
                nextReadOnly,
                nextAllowQuery,
                nextEnabled,
                current.createdAt());
        resources.put(current.resourceName(), updated);
        return updated;
    }

    public boolean unexpose(String resourceName) {
        String key = findKeyIgnoreCase(resourceName);
        return key != null && resources.remove(key) != null;
    }

    private String findKeyIgnoreCase(String resourceName) {
        if (resourceName == null || resourceName.isBlank()) {
            return null;
        }
        if (resources.containsKey(resourceName)) {
            return resourceName;
        }
        for (String k : resources.keySet()) {
            if (k.equalsIgnoreCase(resourceName)) {
                return k;
            }
        }
        return null;
    }

    public void clear() {
        resources.clear();
    }

    public List<ExposedDatasourceResource> listAll() {
        return resources.values().stream()
                .sorted((a, b) -> a.resourceName().compareToIgnoreCase(b.resourceName()))
                .toList();
    }

    public void restore(ExposedDatasourceResource resource) {
        if (resource != null && resource.resourceName() != null) {
            resources.put(resource.resourceName(), resource);
        }
    }

    public int renameDatasourceReferences(String oldDatasourceId, String newDatasourceId) {
        int count = 0;
        for (ExposedDatasourceResource res : List.copyOf(resources.values())) {
            if (res.datasourceId() != null && res.datasourceId().equalsIgnoreCase(oldDatasourceId)) {
                resources.put(res.resourceName(), new ExposedDatasourceResource(
                        res.resourceName(), newDatasourceId, res.sourceKind(), res.description(),
                        res.includedTables(), res.readOnly(), res.allowQuery(), res.enabled(), res.createdAt()));
                count++;
            }
        }
        return count;
    }

    public int renameViewReferences(String oldViewName, String newViewName) {
        int count = 0;
        for (ExposedDatasourceResource res : List.copyOf(resources.values())) {
            if ("views".equalsIgnoreCase(res.datasourceId()) && !res.includedTables().isEmpty()) {
                boolean matched = false;
                List<String> updatedTables = new ArrayList<>(res.includedTables().size());
                for (String t : res.includedTables()) {
                    if (t.equalsIgnoreCase(oldViewName)) {
                        updatedTables.add(newViewName);
                        matched = true;
                    } else {
                        updatedTables.add(t);
                    }
                }
                if (matched) {
                    resources.put(res.resourceName(), new ExposedDatasourceResource(
                            res.resourceName(), res.datasourceId(), res.sourceKind(), res.description(),
                            updatedTables, res.readOnly(), res.allowQuery(), res.enabled(), res.createdAt()));
                    count++;
                }
            }
        }
        return count;
    }

    public int migrateTableReferences(
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        if (wholeDatabase) {
            return renameDatasourceReferences(sourceDs, targetDs);
        }
        int count = 0;
        for (ExposedDatasourceResource res : List.copyOf(resources.values())) {
            if (res.datasourceId() == null || !res.datasourceId().equalsIgnoreCase(sourceDs)) {
                continue;
            }
            List<String> included = res.includedTables();
            if (included == null || included.isEmpty()) {
                continue;
            }
            boolean allMigrated = true;
            List<String> nextIncluded = new ArrayList<>(included.size());
            for (String tbl : included) {
                String mapped = tbl == null ? null : migratedTableMapLower.get(tbl.trim().toLowerCase(java.util.Locale.ROOT));
                if (mapped == null) {
                    allMigrated = false;
                    break;
                }
                nextIncluded.add(mapped);
            }
            if (allMigrated) {
                resources.put(res.resourceName(), new ExposedDatasourceResource(
                        res.resourceName(), targetDs, res.sourceKind(), res.description(),
                        nextIncluded, res.readOnly(), res.allowQuery(), res.enabled(), res.createdAt()));
                count++;
            }
        }
        return count;
    }

    public List<Map<String, Object>> listSummaries(String cellId) {
        return resources.values().stream()
                .sorted((a, b) -> a.resourceName().compareToIgnoreCase(b.resourceName()))
                .map(res -> toSummary(cellId, res, false))
                .toList();
    }

    public Map<String, Object> describeResource(String cellId, String resourceName) {
        ExposedDatasourceResource res = requireEnabled(resourceName);
        return toSummary(cellId, res, true);
    }

    public List<String> listTables(String resourceName) throws Exception {
        ExposedDatasourceResource res = requireEnabled(resourceName);
        GridDataProvider provider = providerRegistry.resolve(res.datasourceId());
        List<String> tables = filterIncludedTables(res, provider.listTables(res.datasourceId()));
        if (iamService != null && iamService.isAuthEnabled()) {
            IamPrincipal principal = iamService.currentPrincipalOrDefault();
            return tables.stream()
                    .filter(t -> iamService.hasTablePermission(principal, res.datasourceId(), t, "read"))
                    .toList();
        }
        return tables;
    }

    public TableMetadata inspectTable(String resourceName, String tableName) throws Exception {
        ExposedDatasourceResource res = requireEnabled(resourceName);
        GridDataProvider provider = providerRegistry.resolve(res.datasourceId());
        String canonicalTable = requireIncludedTable(res, provider, tableName);
        if (iamService != null) {
            iamService.requireTablePermission(res.datasourceId(), canonicalTable, "read");
        }
        TableMetadata meta = provider.inspectTable(res.datasourceId(), canonicalTable);
        if (typeService != null) {
            meta = typeService.enrichSchema(meta);
        }

        boolean effectiveReadOnly = res.readOnly() || provider.isTableReadOnly(res.datasourceId(), canonicalTable);
        List<ColumnMetadata> cols = effectiveReadOnly
                ? meta.columns().stream()
                        .map(c -> new ColumnMetadata(
                                c.name(), c.nativeType(), c.datasheetType(), c.nullable(),
                                c.primaryKey(), false, c.maxLength(), c.defaultValue(), c.customType(), c.autoGenerated()))
                        .toList()
                : meta.columns();

        return new TableMetadata(
                meta.datasourceId(),
                meta.tableName(),
                meta.tableType(),
                meta.primaryKeyColumns(),
                cols,
                meta.attachedPlugins(),
                false,
                meta.foreignKeys(),
                meta.lookups());
    }

    public QueryResult listRows(
            String resourceName,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws Exception {
        ExposedDatasourceResource res = requireEnabled(resourceName);
        GridDataProvider provider = providerRegistry.resolve(res.datasourceId());
        String canonicalTable = requireIncludedTable(res, provider, tableName);
        if (iamService != null) {
            iamService.requireTablePermission(res.datasourceId(), canonicalTable, "read");
        }
        return provider.listRows(
                res.datasourceId(), canonicalTable, queryParams, limit, offset,
                rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(String resourceName, String tableName, String pk) throws Exception {
        ExposedDatasourceResource res = requireEnabled(resourceName);
        GridDataProvider provider = providerRegistry.resolve(res.datasourceId());
        String canonicalTable = requireIncludedTable(res, provider, tableName);
        if (iamService != null) {
            iamService.requireTablePermission(res.datasourceId(), canonicalTable, "read");
        }
        return provider.findByPrimaryKey(res.datasourceId(), canonicalTable, pk);
    }

    public ExposedDatasourceResource requireWritable(String resourceName, String tableName) throws Exception {
        return requireWritable(resourceName, tableName, "write");
    }

    public ExposedDatasourceResource requireWritable(String resourceName, String tableName, String action) throws Exception {
        ExposedDatasourceResource res = requireEnabled(resourceName);
        GridDataProvider provider = providerRegistry.resolve(res.datasourceId());
        String canonicalTable = requireIncludedTable(res, provider, tableName);
        if (iamService != null) {
            iamService.requireTablePermission(res.datasourceId(), canonicalTable, action);
        }
        if (res.readOnly()) {
            throw new SecurityException("Exposed resource '" + res.resourceName() + "' is read-only");
        }
        if (provider.isTableReadOnly(res.datasourceId(), canonicalTable)) {
            throw new UnsupportedOperationException(
                    "Table '" + canonicalTable + "' on exposed resource '" + res.resourceName() + "' is read-only");
        }
        return res;
    }

    public QueryResult executeQuery(String resourceName, String sql, Object... params) throws Exception {
        ExposedDatasourceResource res = requireEnabled(resourceName);
        if (iamService != null) {
            iamService.requireTablePermission(res.datasourceId(), "*", "read");
        }
        if (!res.allowQuery()) {
            throw new SecurityException("SQL queries are disabled on exposed resource '" + res.resourceName() + "'");
        }
        SqlReadOnlyGuard.assertReadOnly(sql, "Exposed resource '" + res.resourceName() + "' allows read-only queries only");
        GridDataProvider provider = providerRegistry.resolve(res.datasourceId());
        if (!res.includedTables().isEmpty()) {
            String sanitizedSql = SqlReadOnlyGuard.stripCommentsAndStrings(sql);
            for (String table : provider.listTables(res.datasourceId())) {
                if (!res.isTableIncluded(table) && Pattern.compile(
                        "(?i)(?<![A-Za-z0-9_$\"])" + Pattern.quote(table) + "(?![A-Za-z0-9_$\"])")
                        .matcher(sanitizedSql).find()) {
                    throw new SecurityException("Table '" + table + "' is not exposed in resource '" + res.resourceName() + "'");
                }
            }
        }
        return provider.executeQuery(res.datasourceId(), sql, params);
    }

    public Map<String, Object> toSummary(String cellId, ExposedDatasourceResource res, boolean throwOnTableError) {
        GridDataProvider provider = resolveQuietly(res.datasourceId());
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("resourceName", res.resourceName());
        map.put("resourceUri", res.uriForCell(cellId, datasheetId));
        map.put("datasheetId", datasheetId);
        map.put("datasourceId", res.datasourceId());
        map.put("sourceKind", res.sourceKind());
        map.put("description", res.description());
        map.put("includedTables", res.includedTables());
        boolean effectiveRo = provider != null && (res.includedTables().size() == 1
                ? (res.readOnly() || provider.isTableReadOnly(res.datasourceId(), res.includedTables().getFirst()))
                : isEffectiveReadOnly(res, provider));
        map.put("readOnly", provider != null ? effectiveRo : res.readOnly());
        map.put("configuredReadOnly", res.readOnly());
        map.put("allowQuery", provider != null && isEffectiveAllowQuery(res, provider));
        map.put("configuredAllowQuery", res.allowQuery());
        map.put("supportsQuery", provider != null && provider.supportsQuery(res.datasourceId()));
        map.put("enabled", res.enabled());
        map.put("createdAt", res.createdAt());
        if (res.enabled() && provider != null) {
            try {
                List<String> tables = filterIncludedTables(res, provider.listTables(res.datasourceId()));
                if (iamService != null && iamService.isAuthEnabled()) {
                    IamPrincipal principal = iamService.currentPrincipalOrDefault();
                    tables = tables.stream()
                            .filter(t -> iamService.hasTablePermission(principal, res.datasourceId(), t, "read"))
                            .toList();
                }
                map.put("tables", tables);
            } catch (Exception e) {
                if (throwOnTableError) {
                    throw new IllegalStateException(
                            "Failed listing tables for exposed resource '" + res.resourceName() + "': " + e.getMessage(), e);
                }
                map.put("tables", res.includedTables());
            }
        } else {
            map.put("tables", List.of());
        }
        return map;
    }

    private GridDataProvider resolveQuietly(String datasourceId) {
        try {
            return providerRegistry.resolve(datasourceId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private ExposedDatasourceResource requireExisting(String resourceName) {
        if (resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("Resource name must not be blank");
        }
        ExposedDatasourceResource direct = resources.get(resourceName);
        if (direct != null) {
            return direct;
        }
        return resources.values().stream()
                .filter(r -> r.resourceName().equalsIgnoreCase(resourceName))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown exposed resource: " + resourceName));
    }

    private ExposedDatasourceResource requireEnabled(String resourceName) {
        ExposedDatasourceResource res = requireExisting(resourceName);
        if (!res.enabled()) {
            throw new IllegalStateException("Exposed resource '" + res.resourceName() + "' is disabled");
        }
        return res;
    }

    private static boolean isEffectiveReadOnly(ExposedDatasourceResource res, GridDataProvider provider) {
        return res.readOnly() || provider.isReadOnly(res.datasourceId());
    }

    private static boolean isEffectiveAllowQuery(ExposedDatasourceResource res, GridDataProvider provider) {
        return res.allowQuery() && provider.supportsQuery(res.datasourceId());
    }

    private static List<String> normalizeIncludedTables(
            GridDataProvider provider,
            String canonicalDsId,
            List<String> requestedTables) throws Exception {
        if (requestedTables == null || requestedTables.isEmpty()) {
            return List.of();
        }
        List<String> allTables = provider.listTables(canonicalDsId);
        List<String> canonical = new ArrayList<>();
        for (String req : requestedTables) {
            if (req == null || req.isBlank()) {
                continue;
            }
            String trimmed = req.trim();
            String match = allTables.stream()
                    .filter(t -> t.equalsIgnoreCase(trimmed))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Table '" + trimmed + "' not found in datasource '" + canonicalDsId + "'"));
            if (canonical.stream().noneMatch(existing -> existing.equalsIgnoreCase(match))) {
                canonical.add(match);
            }
        }
        return canonical;
    }

    private static List<String> filterIncludedTables(ExposedDatasourceResource res, List<String> allTables) {
        if (res.includedTables().isEmpty()) {
            return allTables;
        }
        return allTables.stream()
                .filter(res::isTableIncluded)
                .toList();
    }

    private static String requireIncludedTable(
            ExposedDatasourceResource res,
            GridDataProvider provider,
            String tableName) throws Exception {
        List<String> available = filterIncludedTables(res, provider.listTables(res.datasourceId()));
        return available.stream()
                .filter(t -> t.equalsIgnoreCase(tableName))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Table '" + tableName + "' is not exposed in resource '" + res.resourceName() + "'"));
    }
}
