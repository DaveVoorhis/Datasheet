package org.reldb.datasheet.cell.engine.programmatic;

import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of programmatic datasources ({@code prog:<id>}).
 */
@Slf4j
public class ProgrammaticDatasourceCatalog {

    private final Map<String, ProgrammaticDatasourceConfig> configs = new ConcurrentHashMap<>();

    public ProgrammaticDatasourceConfig register(ProgrammaticDatasourceConfig config) {
        configs.put(config.id(), config);
        log.info("Registered programmatic datasource 'prog:{}' -> plugin='{}' (runtime={}, readOnly={})",
                config.id(), config.pluginName(), config.runtime(), config.readOnly());
        return config;
    }

    public boolean unregister(String id) {
        String key = normalizeId(id);
        if (configs.remove(key) != null) {
            return true;
        }
        String existingKey = configs.keySet().stream()
                .filter(k -> k.equalsIgnoreCase(key))
                .findFirst()
                .orElse(null);
        return existingKey != null && configs.remove(existingKey) != null;
    }

    public boolean contains(String id) {
        String key = normalizeId(id);
        return !key.isBlank() && configs.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(key));
    }

    public ProgrammaticDatasourceConfig get(String id) {
        String key = normalizeId(id);
        ProgrammaticDatasourceConfig config = configs.get(key);
        if (config == null) {
            config = configs.values().stream()
                    .filter(c -> c.id().equalsIgnoreCase(key))
                    .findFirst()
                    .orElse(null);
        }
        if (config == null) {
            throw new IllegalArgumentException("Unknown programmatic datasource: " + id);
        }
        return config;
    }

    public synchronized ProgrammaticDatasourceConfig rename(String oldId, String newId) {
        String cleanOld = normalizeId(oldId);
        String cleanNew = normalizeId(newId);
        if (cleanOld.isBlank() || cleanNew.isBlank()) {
            throw new IllegalArgumentException("Programmatic datasource id must not be blank");
        }
        ProgrammaticDatasourceConfig existing = get(cleanOld);
        String actualOldKey = existing.id();
        if (actualOldKey.equals(cleanNew)) {
            return existing;
        }
        if (!actualOldKey.equalsIgnoreCase(cleanNew) && contains(cleanNew)) {
            throw new IllegalArgumentException("Programmatic datasource already exists: prog:" + cleanNew);
        }
        ProgrammaticDatasourceConfig updated = new ProgrammaticDatasourceConfig(
                cleanNew,
                existing.pluginName(),
                existing.runtime(),
                existing.gitRepo(),
                existing.gitCommitHash(),
                existing.readOnly(),
                existing.supportsQuery(),
                existing.description(),
                existing.config());
        configs.remove(actualOldKey);
        configs.put(cleanNew, updated);
        log.info("Renamed programmatic datasource 'prog:{}' -> 'prog:{}'", actualOldKey, cleanNew);
        return updated;
    }

    public void clear() {
        configs.clear();
    }

    public List<ProgrammaticDatasourceConfig> listConfigs() {
        return configs.values().stream()
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
    }

    public List<Map<String, Object>> listSummaries() {
        return listConfigs().stream()
                .map(cfg -> {
                    Map<String, Object> summary = new LinkedHashMap<>();
                    summary.put("id", cfg.id());
                    summary.put("datasourceId", cfg.fullDatasourceId());
                    summary.put("pluginName", cfg.pluginName());
                    summary.put("runtime", cfg.runtime());
                    summary.put("gitRepo", cfg.gitRepo());
                    summary.put("gitCommitHash", cfg.gitCommitHash());
                    summary.put("readOnly", cfg.readOnly());
                    summary.put("supportsQuery", cfg.supportsQuery());
                    summary.put("description", cfg.description());
                    summary.put("config", cfg.config());
                    return summary;
                })
                .toList();
    }

    public static String normalizeId(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        return trimmed.toLowerCase().startsWith("prog:")
                ? trimmed.substring("prog:".length()).trim()
                : trimmed;
    }
}
