package org.reldb.datasheet.cell.engine.lookup;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory registry of manual {@link ColumnLookupConfig} definitions scoped to the active Datasheet.
 */
public class LookupRegistry {

    private final Map<String, ColumnLookupConfig> entries = new ConcurrentHashMap<>();

    public ColumnLookupConfig register(ColumnLookupConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("ColumnLookupConfig must not be null");
        }
        entries.put(key(config.datasourceId(), config.tableName(), config.columnName()), config);
        return config;
    }

    public boolean remove(String datasourceId, String tableName, String columnName) {
        return entries.remove(key(datasourceId, tableName, columnName)) != null;
    }

    public Optional<ColumnLookupConfig> find(String datasourceId, String tableName, String columnName) {
        if (datasourceId == null || tableName == null || columnName == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(entries.get(key(datasourceId, tableName, columnName)));
    }

    public List<ColumnLookupConfig> findForTable(String datasourceId, String tableName) {
        if (datasourceId == null || tableName == null) {
            return List.of();
        }
        String dsNorm = normalize(datasourceId);
        String tblNorm = normalize(tableName);
        return entries.values().stream()
                .filter(c -> normalize(c.datasourceId()).equals(dsNorm)
                        && normalize(c.tableName()).equals(tblNorm))
                .sorted(Comparator.comparing(ColumnLookupConfig::columnName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public List<ColumnLookupConfig> listAll() {
        return entries.values().stream()
                .sorted(Comparator
                        .comparing(ColumnLookupConfig::datasourceId, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(ColumnLookupConfig::tableName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(ColumnLookupConfig::columnName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public void renameTable(String datasourceId, String oldTableName, String newTableName) {
        for (ColumnLookupConfig old : List.copyOf(entries.values())) {
            boolean srcMatch = normalize(old.datasourceId()).equals(normalize(datasourceId))
                    && normalize(old.tableName()).equals(normalize(oldTableName));
            String effectiveTargetDs = (old.targetDatasourceId() == null || old.targetDatasourceId().isBlank())
                    ? old.datasourceId()
                    : old.targetDatasourceId();
            boolean targetMatch = old.targetTable() != null
                    && normalize(effectiveTargetDs).equals(normalize(datasourceId))
                    && normalize(old.targetTable()).equals(normalize(oldTableName));
            if (srcMatch || targetMatch) {
                entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
                register(old.withRefs(
                        old.datasourceId(),
                        srcMatch ? newTableName : old.tableName(),
                        old.columnName(),
                        old.targetDatasourceId(),
                        targetMatch ? newTableName : old.targetTable(),
                        old.valueColumn(),
                        old.displayColumns(),
                        old.gitRepo()));
            }
        }
    }

    public void dropTable(String datasourceId, String tableName) {
        for (ColumnLookupConfig old : findForTable(datasourceId, tableName)) {
            entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
        }
    }

    public int copyTableLookups(
            String sourceDs,
            String sourceTable,
            String targetDs,
            String targetTable,
            Map<String, String> migratedTableMapLower) {
        int copied = 0;
        for (ColumnLookupConfig old : findForTable(sourceDs, sourceTable)) {
            String nextTargetDs = old.targetDatasourceId();
            String nextTargetTable = old.targetTable();
            if ("TABLE".equalsIgnoreCase(old.sourceType()) && old.targetTable() != null) {
                String effectiveTargetDs = (nextTargetDs == null || nextTargetDs.isBlank()) ? sourceDs : nextTargetDs;
                if (effectiveTargetDs.equalsIgnoreCase(sourceDs)) {
                    String mapped = migratedTableMapLower.get(normalize(old.targetTable()));
                    if (mapped != null) {
                        nextTargetDs = targetDs;
                        nextTargetTable = mapped;
                    }
                }
            }
            register(old.withRefs(
                    targetDs,
                    targetTable,
                    old.columnName(),
                    nextTargetDs,
                    nextTargetTable,
                    old.valueColumn(),
                    old.displayColumns(),
                    old.gitRepo()));
            copied++;
        }
        return copied;
    }

    public int migrateTableReferences(
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        int count = 0;
        for (ColumnLookupConfig old : List.copyOf(entries.values())) {
            boolean srcDsMatch = normalize(old.datasourceId()).equals(normalize(sourceDs));
            String mappedSrcTable = srcDsMatch ? migratedTableMapLower.get(normalize(old.tableName())) : null;
            boolean ownerMigrated = srcDsMatch && (wholeDatabase || mappedSrcTable != null);

            String effectiveTargetDs = (old.targetDatasourceId() == null || old.targetDatasourceId().isBlank())
                    ? old.datasourceId()
                    : old.targetDatasourceId();
            boolean targetDsMatch = old.targetTable() != null
                    && normalize(effectiveTargetDs).equals(normalize(sourceDs));
            String mappedTargetTable = targetDsMatch ? migratedTableMapLower.get(normalize(old.targetTable())) : null;
            boolean targetMigrated = targetDsMatch && (wholeDatabase || mappedTargetTable != null);

            if (ownerMigrated || targetMigrated) {
                entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
                String nextOwnerDs = ownerMigrated ? targetDs : old.datasourceId();
                String nextOwnerTable = mappedSrcTable != null ? mappedSrcTable : old.tableName();
                String nextTargetDs = targetMigrated ? targetDs : old.targetDatasourceId();
                String nextTargetTable = mappedTargetTable != null ? mappedTargetTable : old.targetTable();
                register(old.withRefs(
                        nextOwnerDs,
                        nextOwnerTable,
                        old.columnName(),
                        nextTargetDs,
                        nextTargetTable,
                        old.valueColumn(),
                        old.displayColumns(),
                        old.gitRepo()));
                count++;
            }
        }
        return count;
    }

    public void renameColumn(String datasourceId, String tableName, String oldColName, String newColName) {
        for (ColumnLookupConfig old : List.copyOf(entries.values())) {
            boolean srcMatch = normalize(old.datasourceId()).equals(normalize(datasourceId))
                    && normalize(old.tableName()).equals(normalize(tableName))
                    && normalize(old.columnName()).equals(normalize(oldColName));
            String effectiveTargetDs = (old.targetDatasourceId() == null || old.targetDatasourceId().isBlank())
                    ? old.datasourceId()
                    : old.targetDatasourceId();
            boolean targetMatch = old.targetTable() != null
                    && normalize(effectiveTargetDs).equals(normalize(datasourceId))
                    && normalize(old.targetTable()).equals(normalize(tableName));
            boolean valColMatch = targetMatch && old.valueColumn() != null
                    && old.valueColumn().equalsIgnoreCase(oldColName);
            boolean dispMatch = targetMatch && old.displayColumns().stream()
                    .anyMatch(c -> c.equalsIgnoreCase(oldColName));
            if (srcMatch || valColMatch || dispMatch) {
                List<String> nextDisplay = dispMatch
                        ? old.displayColumns().stream()
                                .map(c -> c.equalsIgnoreCase(oldColName) ? newColName : c)
                                .toList()
                        : old.displayColumns();
                entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
                register(old.withRefs(
                        old.datasourceId(),
                        old.tableName(),
                        srcMatch ? newColName : old.columnName(),
                        old.targetDatasourceId(),
                        old.targetTable(),
                        valColMatch ? newColName : old.valueColumn(),
                        nextDisplay,
                        old.gitRepo()));
            }
        }
    }

    public void clear() {
        entries.clear();
    }

    public int renameDatasourceReferences(String oldDatasourceId, String newDatasourceId) {
        int count = 0;
        for (ColumnLookupConfig old : List.copyOf(entries.values())) {
            boolean dsMatch = old.datasourceId().equalsIgnoreCase(oldDatasourceId);
            boolean targetMatch = old.targetDatasourceId() != null
                    && old.targetDatasourceId().equalsIgnoreCase(oldDatasourceId);
            if (dsMatch || targetMatch) {
                entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
                register(old.withRefs(
                        dsMatch ? newDatasourceId : old.datasourceId(),
                        old.tableName(),
                        old.columnName(),
                        targetMatch ? newDatasourceId : old.targetDatasourceId(),
                        old.targetTable(),
                        old.valueColumn(),
                        old.displayColumns(),
                        old.gitRepo()));
                count++;
            }
        }
        return count;
    }

    public int renameViewReferences(String oldViewName, String newViewName) {
        int count = 0;
        for (ColumnLookupConfig old : List.copyOf(entries.values())) {
            boolean dsMatch = "views".equalsIgnoreCase(old.datasourceId())
                    && old.tableName().equalsIgnoreCase(oldViewName);
            boolean targetMatch = "views".equalsIgnoreCase(old.targetDatasourceId())
                    && old.targetTable() != null && old.targetTable().equalsIgnoreCase(oldViewName);
            if (dsMatch || targetMatch) {
                entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
                register(old.withRefs(
                        old.datasourceId(),
                        dsMatch ? newViewName : old.tableName(),
                        old.columnName(),
                        old.targetDatasourceId(),
                        targetMatch ? newViewName : old.targetTable(),
                        old.valueColumn(),
                        old.displayColumns(),
                        old.gitRepo()));
                count++;
            }
        }
        return count;
    }

    public int renameGitRepoReferences(String oldRepoName, String newRepoName) {
        int count = 0;
        String oldDsId = "git:" + oldRepoName;
        String newDsId = "git:" + newRepoName;
        for (ColumnLookupConfig old : List.copyOf(entries.values())) {
            boolean dsMatch = old.datasourceId().equalsIgnoreCase(oldDsId);
            boolean targetMatch = old.targetDatasourceId() != null && old.targetDatasourceId().equalsIgnoreCase(oldDsId);
            boolean repoMatch = old.gitRepo() != null && old.gitRepo().equalsIgnoreCase(oldRepoName);
            if (dsMatch || targetMatch || repoMatch) {
                entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
                register(old.withRefs(
                        dsMatch ? newDsId : old.datasourceId(),
                        old.tableName(),
                        old.columnName(),
                        targetMatch ? newDsId : old.targetDatasourceId(),
                        old.targetTable(),
                        old.valueColumn(),
                        old.displayColumns(),
                        repoMatch ? newRepoName : old.gitRepo()));
                count++;
            }
        }
        return count;
    }

    private static String key(String datasourceId, String tableName, String columnName) {
        return normalize(datasourceId) + "|" + normalize(tableName) + "|" + normalize(columnName);
    }

    private static String normalize(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }
}
