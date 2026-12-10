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
}
