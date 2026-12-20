package org.reldb.datasheet.cell.engine.execution;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry mapping tables and columns to versioned {@link PluginHook}s.
 */
public class HookRegistry {

    private final Map<String, PluginHook> hooks = new ConcurrentHashMap<>();

    public PluginHook register(PluginHook hook) {
        String id = (hook.hookId() == null || hook.hookId().isBlank())
                ? UUID.randomUUID().toString()
                : hook.hookId();
        PluginHook normalized = new PluginHook(
                id,
                hook.datasourceId(),
                hook.tableName(),
                hook.columnName(),
                hook.pluginName(),
                hook.className(),
                hook.gitRepo(),
                hook.gitCommitHash(),
                hook.runtime() == null ? "jvm-inprocess" : hook.runtime());
        hooks.put(id, normalized);
        return normalized;
    }

    public boolean remove(String hookId) {
        return hooks.remove(hookId) != null;
    }

    public void clear() {
        hooks.clear();
    }

    public List<PluginHook> listAll() {
        return List.copyOf(hooks.values());
    }

    public List<PluginHook> findForTable(String datasourceId, String tableName) {
        return hooks.values().stream()
                .filter(h -> h.datasourceId().equalsIgnoreCase(datasourceId)
                        && h.tableName().equalsIgnoreCase(tableName))
                .toList();
    }

    public List<PluginHook> findMatching(String datasourceId, String tableName, String columnName) {
        return hooks.values().stream()
                .filter(h -> h.matches(datasourceId, tableName, columnName))
                .toList();
    }

    public int renameDatasourceReferences(String oldDatasourceId, String newDatasourceId) {
        int count = 0;
        for (PluginHook h : List.copyOf(hooks.values())) {
            if (h.datasourceId() != null && h.datasourceId().equalsIgnoreCase(oldDatasourceId)) {
                hooks.put(h.hookId(), new PluginHook(
                        h.hookId(), newDatasourceId, h.tableName(), h.columnName(),
                        h.pluginName(), h.className(), h.gitRepo(), h.gitCommitHash(), h.runtime()));
                count++;
            }
        }
        return count;
    }

    public int renameViewReferences(String oldViewName, String newViewName) {
        int count = 0;
        for (PluginHook h : List.copyOf(hooks.values())) {
            if ("views".equalsIgnoreCase(h.datasourceId())
                    && h.tableName() != null && h.tableName().equalsIgnoreCase(oldViewName)) {
                hooks.put(h.hookId(), new PluginHook(
                        h.hookId(), h.datasourceId(), newViewName, h.columnName(),
                        h.pluginName(), h.className(), h.gitRepo(), h.gitCommitHash(), h.runtime()));
                count++;
            }
        }
        return count;
    }

    public int renameGitRepoReferences(String oldRepoName, String newRepoName) {
        int count = 0;
        String oldDsId = "git:" + oldRepoName;
        String newDsId = "git:" + newRepoName;
        for (PluginHook h : List.copyOf(hooks.values())) {
            boolean dsMatch = h.datasourceId() != null && h.datasourceId().equalsIgnoreCase(oldDsId);
            boolean repoMatch = h.gitRepo() != null && h.gitRepo().equalsIgnoreCase(oldRepoName);
            if (dsMatch || repoMatch) {
                hooks.put(h.hookId(), new PluginHook(
                        h.hookId(),
                        dsMatch ? newDsId : h.datasourceId(),
                        h.tableName(),
                        h.columnName(),
                        h.pluginName(),
                        h.className(),
                        repoMatch ? newRepoName : h.gitRepo(),
                        h.gitCommitHash(),
                        h.runtime()));
                count++;
            }
        }
        return count;
    }

    public int migrateTableReferences(
            String sourceDs,
            String targetDs,
            Map<String, String> migratedTableMapLower,
            boolean wholeDatabase) {
        int count = 0;
        for (PluginHook h : List.copyOf(hooks.values())) {
            if (h.datasourceId() == null || !h.datasourceId().equalsIgnoreCase(sourceDs)) {
                continue;
            }
            String tblLower = h.tableName() == null ? "" : h.tableName().trim().toLowerCase(java.util.Locale.ROOT);
            String mapped = migratedTableMapLower.get(tblLower);
            if (wholeDatabase || mapped != null) {
                hooks.put(h.hookId(), new PluginHook(
                        h.hookId(),
                        targetDs,
                        mapped != null ? mapped : h.tableName(),
                        h.columnName(),
                        h.pluginName(),
                        h.className(),
                        h.gitRepo(),
                        h.gitCommitHash(),
                        h.runtime()));
                count++;
            }
        }
        return count;
    }
}
