package org.reldb.datasheet.cell.engine.resource;

import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of external {@code ds://} resources linked into this Cell
 * as virtual datasources ({@code ds:<id>}).
 */
@Slf4j
public class ExternalDsCatalog {

    private final Map<String, ExternalDsConfig> configs = new ConcurrentHashMap<>();

    public ExternalDsConfig register(ExternalDsConfig config) {
        String normalizedId = normalizeId(config.id());
        if (normalizedId.isBlank()) {
            throw new IllegalArgumentException("External ds:// datasource id must not be blank");
        }
        ExternalDsConfig stored = new ExternalDsConfig(
                normalizedId,
                config.resourceUri(),
                config.cellId(),
                config.peerBaseUrl(),
                config.targetKind(),
                config.remoteResourceName(),
                config.scopedTableName(),
                config.tables(),
                config.defaultQueryParams(),
                config.readOnly(),
                config.remoteReadOnly(),
                config.allowQuery(),
                config.description());
        configs.put(normalizedId, stored);
        log.info("Linked external ds:// datasource 'ds:{}' -> {} ({} table(s))",
                normalizedId, stored.resourceUri(), stored.tables().size());
        return stored;
    }

    public boolean unregister(String id) {
        return configs.remove(normalizeId(id)) != null;
    }

    public void clear() {
        configs.clear();
    }

    public boolean contains(String id) {
        String key = normalizeId(id);
        return configs.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(key));
    }

    public ExternalDsConfig get(String id) {
        String key = normalizeId(id);
        ExternalDsConfig config = configs.get(key);
        if (config == null) {
            config = configs.values().stream()
                    .filter(c -> c.id().equalsIgnoreCase(key))
                    .findFirst()
                    .orElse(null);
        }
        if (config == null) {
            throw new IllegalArgumentException("Unknown external ds:// datasource: " + id);
        }
        return config;
    }

    public synchronized ExternalDsConfig rename(String oldId, String newId) {
        String cleanOld = normalizeId(oldId);
        String cleanNew = normalizeId(newId);
        if (cleanOld.isBlank() || cleanNew.isBlank()) {
            throw new IllegalArgumentException("External ds:// datasource id must not be blank");
        }
        ExternalDsConfig existing = get(cleanOld);
        String actualOldKey = existing.id();
        if (actualOldKey.equals(cleanNew)) {
            return existing;
        }
        if (!actualOldKey.equalsIgnoreCase(cleanNew) && contains(cleanNew)) {
            throw new IllegalArgumentException("External ds:// datasource already exists: ds:" + cleanNew);
        }
        ExternalDsConfig updated = new ExternalDsConfig(
                cleanNew,
                existing.resourceUri(),
                existing.cellId(),
                existing.peerBaseUrl(),
                existing.targetKind(),
                existing.remoteResourceName(),
                existing.scopedTableName(),
                existing.tables(),
                existing.defaultQueryParams(),
                existing.readOnly(),
                existing.remoteReadOnly(),
                existing.allowQuery(),
                existing.description());
        configs.remove(actualOldKey);
        configs.put(cleanNew, updated);
        log.info("Renamed external ds:// datasource 'ds:{}' -> 'ds:{}'", actualOldKey, cleanNew);
        return updated;
    }

    public List<ExternalDsConfig> listAll() {
        return configs.values().stream()
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
    }

    public List<Map<String, Object>> listSummaries() {
        return listAll().stream()
                .map(cfg -> {
                    Map<String, Object> summary = new LinkedHashMap<>();
                    summary.put("id", cfg.id());
                    summary.put("datasourceId", cfg.fullDatasourceId());
                    summary.put("resourceUri", cfg.resourceUri());
                    summary.put("cellId", cfg.cellId());
                    summary.put("peerBaseUrl", cfg.peerBaseUrl());
                    summary.put("targetKind", cfg.targetKind());
                    summary.put("remoteResourceName", cfg.remoteResourceName());
                    summary.put("scopedTableName", cfg.scopedTableName());
                    summary.put("tables", cfg.tables());
                    summary.put("defaultQueryParams", cfg.defaultQueryParams());
                    summary.put("readOnly", cfg.effectiveReadOnly());
                    summary.put("localReadOnly", cfg.readOnly());
                    summary.put("remoteReadOnly", cfg.remoteReadOnly());
                    summary.put("allowQuery", cfg.allowQuery());
                    summary.put("description", cfg.description());
                    return summary;
                })
                .toList();
    }

    public static String normalizeId(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        return trimmed.toLowerCase().startsWith("ds:")
                ? trimmed.substring("ds:".length()).trim()
                : trimmed;
    }
}
