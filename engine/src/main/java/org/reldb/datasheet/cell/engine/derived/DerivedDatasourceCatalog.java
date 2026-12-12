package org.reldb.datasheet.cell.engine.derived;

import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of derived datasources ({@code derived:<id>}) defined in the active Datasheet.
 */
@Slf4j
public class DerivedDatasourceCatalog {

    public record Entry(
            DerivedDatasourceConfig config,
            String lastRefreshedAt,
            Long lastRowCount,
            String lastError) {
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public DerivedDatasourceConfig register(DerivedDatasourceConfig config) {
        entries.compute(config.id(), (k, prev) -> new Entry(
                config,
                prev != null ? prev.lastRefreshedAt() : null,
                prev != null ? prev.lastRowCount() : null,
                null));
        log.info("Registered derived datasource '{}' ({}, materialized={}, editable={})",
                config.fullDatasourceId(), config.kind(), config.materialized(), config.editable());
        return config;
    }

    public void updateRefreshStatus(String id, long rowCount, String error) {
        String key = DerivedDatasourceConfig.normalizeId(id);
        Entry existing = entries.get(key);
        if (existing != null) {
            entries.put(key, new Entry(
                    existing.config(),
                    Instant.now().toString(),
                    rowCount,
                    error));
        }
    }

    public boolean unregister(String id) {
        return entries.remove(DerivedDatasourceConfig.normalizeId(id)) != null;
    }

    public void clear() {
        entries.clear();
    }

    public boolean contains(String id) {
        if (id == null) {
            return false;
        }
        return entries.containsKey(DerivedDatasourceConfig.normalizeId(id));
    }

    public DerivedDatasourceConfig get(String id) {
        String key = DerivedDatasourceConfig.normalizeId(id);
        Entry entry = entries.get(key);
        if (entry == null) {
            throw new IllegalArgumentException("Unknown derived datasource: " + id);
        }
        return entry.config();
    }

    public Optional<Entry> findEntry(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(entries.get(DerivedDatasourceConfig.normalizeId(id)));
    }

    public List<DerivedDatasourceConfig> listConfigs() {
        return entries.values().stream()
                .map(Entry::config)
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
    }

    public List<Map<String, Object>> listSummaries() {
        return entries.values().stream()
                .sorted((a, b) -> a.config().id().compareToIgnoreCase(b.config().id()))
                .map(DerivedDatasourceCatalog::summaryMap)
                .toList();
    }

    public static Map<String, Object> summaryMap(Entry e) {
        DerivedDatasourceConfig cfg = e.config();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", cfg.id());
        m.put("datasourceId", cfg.fullDatasourceId());
        m.put("tableName", cfg.tableName());
        m.put("kind", cfg.kind().name());
        m.put("sourceDatasourceId", cfg.sourceDatasourceId());
        m.put("inputs", cfg.inputs());
        m.put("sql", cfg.sql());
        m.put("primaryKeyColumn", cfg.primaryKeyColumn());
        m.put("materialized", cfg.materialized());
        m.put("editable", cfg.editable());
        m.put("readOnly", cfg.effectiveReadOnly());
        m.put("configuredReadOnly", cfg.readOnly());
        m.put("description", cfg.description());
        m.put("definitionMode", cfg.definitionMode().name());
        m.put("graph", cfg.graph());
        m.put("qbe", cfg.qbe());
        m.put("lastRefreshedAt", e.lastRefreshedAt());
        m.put("lastRowCount", e.lastRowCount());
        m.put("lastError", e.lastError());
        return m;
    }
}
