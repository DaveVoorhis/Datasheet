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
        List<ColumnLookupConfig> affected = findForTable(datasourceId, oldTableName);
        for (ColumnLookupConfig old : affected) {
            entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
            register(new ColumnLookupConfig(
                    null, old.datasourceId(), newTableName, old.columnName(),
                    old.sourceType(), old.allowCustomValue(),
                    old.targetDatasourceId(), old.targetTable(), old.valueColumn(), old.displayColumns(),
                    old.pluginName(), old.runtime(), old.gitRepo(), old.gitCommitHash(),
                    old.staticOptions()));
        }
    }

    public void dropTable(String datasourceId, String tableName) {
        for (ColumnLookupConfig old : findForTable(datasourceId, tableName)) {
            entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
        }
    }

    public void renameColumn(String datasourceId, String tableName, String oldColName, String newColName) {
        find(datasourceId, tableName, oldColName).ifPresent(old -> {
            entries.remove(key(old.datasourceId(), old.tableName(), old.columnName()));
            register(new ColumnLookupConfig(
                    null, old.datasourceId(), old.tableName(), newColName,
                    old.sourceType(), old.allowCustomValue(),
                    old.targetDatasourceId(), old.targetTable(), old.valueColumn(), old.displayColumns(),
                    old.pluginName(), old.runtime(), old.gitRepo(), old.gitCommitHash(),
                    old.staticOptions()));
        });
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
                register(new ColumnLookupConfig(
                        null,
                        dsMatch ? newDatasourceId : old.datasourceId(),
                        old.tableName(),
                        old.columnName(),
                        old.sourceType(),
                        old.allowCustomValue(),
                        targetMatch ? newDatasourceId : old.targetDatasourceId(),
                        old.targetTable(),
                        old.valueColumn(),
                        old.displayColumns(),
                        old.pluginName(),
                        old.runtime(),
                        old.gitRepo(),
                        old.gitCommitHash(),
                        old.staticOptions()));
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
                register(new ColumnLookupConfig(
                        null,
                        old.datasourceId(),
                        dsMatch ? newViewName : old.tableName(),
                        old.columnName(),
                        old.sourceType(),
                        old.allowCustomValue(),
                        old.targetDatasourceId(),
                        targetMatch ? newViewName : old.targetTable(),
                        old.valueColumn(),
                        old.displayColumns(),
                        old.pluginName(),
                        old.runtime(),
                        old.gitRepo(),
                        old.gitCommitHash(),
                        old.staticOptions()));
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
                register(new ColumnLookupConfig(
                        null,
                        dsMatch ? newDsId : old.datasourceId(),
                        old.tableName(),
                        old.columnName(),
                        old.sourceType(),
                        old.allowCustomValue(),
                        targetMatch ? newDsId : old.targetDatasourceId(),
                        old.targetTable(),
                        old.valueColumn(),
                        old.displayColumns(),
                        old.pluginName(),
                        old.runtime(),
                        repoMatch ? newRepoName : old.gitRepo(),
                        old.gitCommitHash(),
                        old.staticOptions()));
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
