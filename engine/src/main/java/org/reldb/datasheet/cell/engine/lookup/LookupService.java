package org.reldb.datasheet.cell.engine.lookup;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.cell.sdk.LookupOption;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Merges automatic foreign-key lookup descriptors with manual lookups
 * ({@code STATIC}, {@code TABLE}, {@code CODE}) and resolves selectable options for Grid/UI/MCP.
 */
@RequiredArgsConstructor
public class LookupService {

    private final LookupRegistry lookupRegistry;
    private final DataProviderRegistry providerRegistry;
    private final LogicExecutor logicExecutor;
    private final GuardedMutationService mutationService;
    @Setter
    private volatile IamService iamService;

    /**
     * Enriches a {@link TableMetadata} instance with manual lookups (taking precedence per column)
     * plus automatic {@code FOREIGN_KEY} lookups for every foreign key column (single or composite).
     */
    public TableMetadata enrichSchema(TableMetadata schema) {
        if (schema == null) {
            return null;
        }
        Map<String, ColumnLookupMetadata> byColumn = new LinkedHashMap<>();

        // 1. Manual lookups take precedence
        for (ColumnLookupConfig manual : lookupRegistry.findForTable(schema.datasourceId(), schema.tableName())) {
            byColumn.put(manual.columnName().toLowerCase(Locale.ROOT), manual.toMetadata());
        }

        // 2. Automatic FK-derived lookups for any FK column without a manual override
        Map<String, TableMetadata> refSchemaCache = new LinkedHashMap<>();
        for (ForeignKeyMetadata fk : schema.foreignKeys()) {
            if (fk.columns().isEmpty() || fk.referencedTable() == null) {
                continue;
            }
            Map<String, String> mappings = new LinkedHashMap<>();
            for (int i = 0; i < fk.columns().size() && i < fk.referencedColumns().size(); i++) {
                mappings.put(fk.columns().get(i), fk.referencedColumns().get(i));
            }
            List<String> autoDisplayCols = detectDefaultDisplayColumns(
                    schema.datasourceId(), fk.referencedTable(), fk.referencedColumns(), refSchemaCache);

            for (int i = 0; i < fk.columns().size(); i++) {
                String fkCol = fk.columns().get(i);
                String refCol = i < fk.referencedColumns().size() ? fk.referencedColumns().get(i) : null;
                if (refCol == null) {
                    continue;
                }
                String key = fkCol.toLowerCase(Locale.ROOT);
                if (byColumn.containsKey(key)) {
                    continue;
                }
                byColumn.put(key, new ColumnLookupMetadata(
                        "fk:" + fk.name() + ":" + fkCol,
                        fkCol,
                        "FOREIGN_KEY",
                        true,
                        false,
                        fk.name(),
                        schema.datasourceId(),
                        fk.referencedTable(),
                        refCol,
                        autoDisplayCols,
                        mappings,
                        null,
                        null,
                        null,
                        null,
                        List.of()));
            }
        }

        // Preserve any lookups already present on non-SQL providers (if not overridden)
        if (!schema.lookups().isEmpty()) {
            for (ColumnLookupMetadata existing : schema.lookups()) {
                if (existing.columnName() != null) {
                    byColumn.putIfAbsent(existing.columnName().toLowerCase(Locale.ROOT), existing);
                }
            }
        }

        return schema.withLookups(List.copyOf(byColumn.values()));
    }

    public List<LookupOption> resolveOptions(
            String datasourceId,
            String tableName,
            String columnName,
            String query,
            int limit,
            Map<String, Object> rowContext) throws Exception {
        GridDataProvider provider = providerRegistry.resolve(datasourceId);
        TableMetadata schema = enrichSchema(provider.inspectTable(datasourceId, tableName));
        ColumnLookupMetadata lookup = schema.findLookupForColumn(columnName)
                .orElseThrow(() -> new IllegalArgumentException(
                        "No lookup defined for " + datasourceId + "." + tableName + "." + columnName));
        return resolveForMetadata(datasourceId, tableName, lookup, query, limit, rowContext);
    }

    public List<LookupOption> resolveForMetadata(
            String datasourceId,
            String tableName,
            ColumnLookupMetadata lookup,
            String query,
            int limit,
            Map<String, Object> rowContext) throws Exception {
        int boundedLimit = Math.clamp(limit <= 0 ? 100 : limit, 1, 500);
        String normQuery = (query == null || query.isBlank()) ? null : query.trim().toLowerCase(Locale.ROOT);

        return switch (lookup.sourceType()) {
            case "STATIC" -> filterStaticOptions(lookup.staticOptions(), normQuery, boundedLimit);
            case "TABLE", "FOREIGN_KEY" -> resolveTableOptions(datasourceId, lookup, normQuery, boundedLimit);
            case "CODE" -> resolveCodeOptions(datasourceId, tableName, lookup, normQuery, boundedLimit, rowContext);
            default -> List.of();
        };
    }

    private List<LookupOption> filterStaticOptions(
            List<LookupOption> raw,
            String normQuery,
            int limit) {
        List<LookupOption> out = new ArrayList<>();
        for (LookupOption opt : raw) {
            if (matchesQuery(opt, normQuery)) {
                out.add(opt);
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return out;
    }

    private List<LookupOption> resolveTableOptions(
            String sourceDatasourceId,
            ColumnLookupMetadata lookup,
            String normQuery,
            int limit) throws Exception {
        String targetDs = (lookup.targetDatasourceId() == null || lookup.targetDatasourceId().isBlank())
                ? sourceDatasourceId
                : lookup.targetDatasourceId();
        String targetTable = lookup.targetTable();
        if (targetTable == null || targetTable.isBlank()) {
            throw new IllegalArgumentException("targetTable must not be blank for TABLE/FOREIGN_KEY lookup");
        }
        if (iamService != null) {
            iamService.requireTablePermission(targetDs, targetTable, "read");
        }
        GridDataProvider targetProvider = providerRegistry.resolve(targetDs);
        TableMetadata targetSchema = targetProvider.inspectTable(targetDs, targetTable);

        String valCol = (lookup.valueColumn() != null && !lookup.valueColumn().isBlank())
                ? lookup.valueColumn()
                : (!targetSchema.primaryKeyColumns().isEmpty()
                ? targetSchema.primaryKeyColumns().getFirst()
                : (!targetSchema.columns().isEmpty() ? targetSchema.columns().getFirst().name() : null));
        if (valCol == null) {
            return List.of();
        }
        String resolvedValCol = targetSchema.findColumn(valCol).map(ColumnMetadata::name).orElse(valCol);

        List<String> displayCols = new ArrayList<>();
        if (lookup.displayColumns() != null && !lookup.displayColumns().isEmpty()) {
            for (String dc : lookup.displayColumns()) {
                targetSchema.findColumn(dc).map(ColumnMetadata::name).ifPresent(displayCols::add);
            }
        }
        if (displayCols.isEmpty()) {
            displayCols.addAll(pickDescriptiveColumns(targetSchema, Set.of(resolvedValCol)));
        }

        // Fetch enough rows (pushing query down when possible, or scanning up to 500 rows)
        int fetchSize = Math.max(limit * 3, 250);
        QueryResult rowsResult = targetProvider.listRows(
                targetDs, targetTable, Map.of(), fetchSize, 0, null,
                resolvedValCol, "ASC", null, null, false);

        List<LookupOption> options = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();

        for (Map<String, Object> row : rowsResult.getRows()) {
            Object primaryVal = findCaseInsensitive(row, resolvedValCol);
            if (primaryVal == null) {
                continue;
            }

            Map<String, Object> mappedValues = new LinkedHashMap<>();
            if (lookup.columnMappings() != null && !lookup.columnMappings().isEmpty()) {
                for (Map.Entry<String, String> entry : lookup.columnMappings().entrySet()) {
                    mappedValues.put(entry.getKey(), findCaseInsensitive(row, entry.getValue()));
                }
            }

            // Deduplicate when composite vs single
            String dedupeKey = mappedValues.isEmpty()
                    ? String.valueOf(primaryVal)
                    : mappedValues.toString();
            if (!seenKeys.add(dedupeKey)) {
                continue;
            }

            String label = buildRowLabel(primaryVal, mappedValues, displayCols, row);
            LookupOption option = new LookupOption(primaryVal, label, mappedValues);
            if (matchesQuery(option, normQuery)) {
                options.add(option);
                if (options.size() >= limit) {
                    break;
                }
            }
        }
        return options;
    }

    private List<LookupOption> resolveCodeOptions(
            String datasourceId,
            String tableName,
            ColumnLookupMetadata lookup,
            String normQuery,
            int limit,
            Map<String, Object> rowContext) {
        if (lookup.pluginName() == null || lookup.pluginName().isBlank()) {
            throw new IllegalArgumentException("pluginName is required for CODE lookup");
        }
        if (iamService != null) {
            iamService.requirePluginPermission(lookup.pluginName(), "invoke");
        }
        CellContext ctx = mutationService.createContext(datasourceId, null);
        Map<String, Object> params = new LinkedHashMap<>();
        if (rowContext != null) {
            params.putAll(rowContext);
        }
        if (normQuery != null) {
            params.put("query", normQuery);
        }
        params.put("limit", limit);

        List<LookupOption> raw = logicExecutor.executeLookup(
                lookup.pluginName(),
                lookup.runtime(),
                lookup.gitRepo(),
                lookup.gitCommitHash(),
                datasourceId,
                tableName,
                lookup.columnName(),
                params,
                ctx);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<LookupOption> out = new ArrayList<>();
        for (LookupOption opt : raw) {
            if (matchesQuery(opt, normQuery)) {
                out.add(opt);
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return out;
    }

    private List<String> detectDefaultDisplayColumns(
            String datasourceId,
            String referencedTable,
            List<String> referencedCols,
            Map<String, TableMetadata> refSchemaCache) {
        try {
            String cacheKey = datasourceId.toLowerCase(Locale.ROOT) + "|" + referencedTable.toLowerCase(Locale.ROOT);
            TableMetadata refSchema = refSchemaCache.get(cacheKey);
            if (refSchema == null) {
                GridDataProvider provider = providerRegistry.resolve(datasourceId);
                refSchema = provider.inspectTable(datasourceId, referencedTable);
                if (refSchema != null) {
                    refSchemaCache.put(cacheKey, refSchema);
                }
            }
            if (refSchema == null) {
                return List.of();
            }
            Set<String> excluded = new LinkedHashSet<>();
            for (String rc : referencedCols) {
                excluded.add(rc.toLowerCase(Locale.ROOT));
            }
            return pickDescriptiveColumns(refSchema, excluded);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static List<String> pickDescriptiveColumns(TableMetadata schema, Set<String> excludedLower) {
        Set<String> excl = new LinkedHashSet<>();
        for (String e : excludedLower) {
            excl.add(e.toLowerCase(Locale.ROOT));
        }
        List<String> candidates = new ArrayList<>();
        // Prefer string/text columns (like name, title, sku, code, label, email)
        for (ColumnMetadata col : schema.columns()) {
            if (excl.contains(col.name().toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (col.datasheetType() == DatasheetType.STRING || col.datasheetType() == DatasheetType.TEXT) {
                candidates.add(col.name());
                if (candidates.size() >= 2) {
                    return candidates;
                }
            }
        }
        // Include extra PK columns for composite keys or remaining non-excluded columns
        for (ColumnMetadata col : schema.columns()) {
            if (!excl.contains(col.name().toLowerCase(Locale.ROOT)) && !candidates.contains(col.name())) {
                candidates.add(col.name());
                if (candidates.size() >= 2) {
                    break;
                }
            }
        }
        return candidates;
    }

    private static String buildRowLabel(
            Object primaryVal,
            Map<String, Object> mappedValues,
            List<String> displayCols,
            Map<String, Object> row) {
        String keyPart;
        if (mappedValues.size() > 1) {
            List<String> kv = new ArrayList<>();
            for (Map.Entry<String, Object> e : mappedValues.entrySet()) {
                kv.add(e.getKey() + "=" + e.getValue());
            }
            keyPart = String.join(", ", kv);
        } else {
            keyPart = String.valueOf(primaryVal);
        }

        List<String> descParts = new ArrayList<>();
        for (String dc : displayCols) {
            Object dv = findCaseInsensitive(row, dc);
            if (dv != null && !String.valueOf(dv).isBlank()) {
                String s = String.valueOf(dv);
                if (!s.equals(String.valueOf(primaryVal))) {
                    descParts.add(s);
                }
            }
        }
        if (descParts.isEmpty()) {
            return keyPart;
        }
        return keyPart + " — " + String.join(" / ", descParts);
    }

    private static boolean matchesQuery(LookupOption opt, String normQuery) {
        if (normQuery == null || normQuery.isBlank()) {
            return true;
        }
        if (opt.value() != null && String.valueOf(opt.value()).toLowerCase(Locale.ROOT).contains(normQuery)) {
            return true;
        }
        if (opt.label() != null && opt.label().toLowerCase(Locale.ROOT).contains(normQuery)) {
            return true;
        }
        if (opt.values() != null) {
            for (Object v : opt.values().values()) {
                if (v != null && String.valueOf(v).toLowerCase(Locale.ROOT).contains(normQuery)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object findCaseInsensitive(Map<String, Object> row, String key) {
        if (row == null || key == null) {
            return null;
        }
        if (row.containsKey(key)) {
            return row.get(key);
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }
}
