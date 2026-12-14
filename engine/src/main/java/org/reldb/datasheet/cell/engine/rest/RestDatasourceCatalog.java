package org.reldb.datasheet.cell.engine.rest;

import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of external RESTful APIs linked as virtual Datasheet datasources.
 */
@Slf4j
public class RestDatasourceCatalog {

    private final Map<String, RestDatasourceConfig> configs = new ConcurrentHashMap<>();

    public RestDatasourceConfig register(RestDatasourceConfig config) {
        configs.put(config.id(), config);
        log.info("Registered REST datasource '{}' -> {} ({} resource(s))",
                config.id(), config.baseUrl(), config.resources().size());
        return config;
    }

    public boolean unregister(String id) {
        return configs.remove(normalizeId(id)) != null;
    }

    public boolean contains(String id) {
        String key = normalizeId(id);
        return configs.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(key));
    }

    public synchronized RestDatasourceConfig rename(String oldId, String newId) {
        String cleanOld = normalizeId(oldId);
        String cleanNew = normalizeId(newId);
        if (cleanOld.isBlank() || cleanNew.isBlank()) {
            throw new IllegalArgumentException("REST datasource id must not be blank");
        }
        RestDatasourceConfig existing = get(cleanOld);
        String actualOldKey = existing.id();
        if (actualOldKey.equals(cleanNew)) {
            return existing;
        }
        if (!actualOldKey.equalsIgnoreCase(cleanNew) && contains(cleanNew)) {
            throw new IllegalArgumentException("REST datasource already exists: rest:" + cleanNew);
        }
        RestDatasourceConfig updated = new RestDatasourceConfig(
                cleanNew,
                existing.baseUrl(),
                existing.authType(),
                existing.authToken(),
                existing.authHeader(),
                existing.defaultHeaders(),
                existing.resources(),
                existing.operations(),
                existing.readOnly());
        configs.remove(actualOldKey);
        configs.put(cleanNew, updated);
        log.info("Renamed REST datasource 'rest:{}' -> 'rest:{}'", actualOldKey, cleanNew);
        return updated;
    }

    public void clear() {
        configs.clear();
    }

    public List<RestDatasourceConfig> listConfigs() {
        return configs.values().stream()
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
    }

    public RestDatasourceConfig get(String id) {
        String key = normalizeId(id);
        RestDatasourceConfig config = configs.get(key);
        if (config == null) {
            config = configs.values().stream()
                    .filter(c -> c.id().equalsIgnoreCase(key))
                    .findFirst()
                    .orElse(null);
        }
        if (config == null) {
            throw new IllegalArgumentException("Unknown REST datasource: " + id);
        }
        return config;
    }

    public List<Map<String, Object>> listSummaries() {
        return configs.values().stream()
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .map(cfg -> {
                    Map<String, Object> summary = new LinkedHashMap<>();
                    summary.put("id", cfg.id());
                    summary.put("datasourceId", "rest:" + cfg.id());
                    summary.put("baseUrl", cfg.baseUrl());
                    summary.put("authType", cfg.authType());
                    summary.put("readOnly", cfg.readOnly());
                    summary.put("resources", cfg.resources().stream().map(r -> {
                        Map<String, Object> rm = new LinkedHashMap<>();
                        rm.put("name", r.name());
                        rm.put("listPath", r.listPath());
                        rm.put("updateMethod", r.updateMethod());
                        rm.put("readOnly", cfg.readOnly() || r.readOnly());
                        rm.put("queryParams", r.queryParams());
                        rm.put("actions", r.actions());
                        return rm;
                    }).toList());
                    summary.put("operations", cfg.operations());
                    return summary;
                })
                .toList();
    }

    public static String normalizeId(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        return trimmed.toLowerCase().startsWith("rest:")
                ? trimmed.substring("rest:".length()).trim()
                : trimmed;
    }
}
