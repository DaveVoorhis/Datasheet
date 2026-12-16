package org.reldb.datasheet.cell.engine.derived;

import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of derived Views ({@code views/<id>}) defined in the active Datasheet.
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
        log.info("Registered view '{}' ({}, materialized={}, editable={})",
                config.id(), config.kind(), config.materialized(), config.editable());
        return config;
    }

    public void updateRefreshStatus(String id, long rowCount, String error) {
        findEntry(id).ifPresent(existing -> entries.put(existing.config().id(), new Entry(
                existing.config(),
                Instant.now().toString(),
                rowCount,
                error)));
    }

    public synchronized void renameEntry(String oldId, DerivedDatasourceConfig newConfig) {
        Entry prev = findEntry(oldId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown view: " + oldId));
        entries.remove(prev.config().id());
        entries.put(newConfig.id(), new Entry(
                newConfig,
                prev.lastRefreshedAt(),
                prev.lastRowCount(),
                prev.lastError()));
        log.info("Renamed view '{}' -> '{}'", prev.config().id(), newConfig.id());
    }

    public boolean unregister(String id) {
        Optional<Entry> existing = findEntry(id);
        return existing.isPresent() && entries.remove(existing.get().config().id()) != null;
    }

    public void clear() {
        entries.clear();
    }

    public boolean contains(String id) {
        return findEntry(id).isPresent();
    }

    public DerivedDatasourceConfig get(String id) {
        return findEntry(id)
                .map(Entry::config)
                .orElseThrow(() -> new IllegalArgumentException("Unknown view: " + id));
    }

    public Optional<Entry> findEntry(String id) {
        String key = DerivedDatasourceConfig.normalizeId(id);
        if (key.isEmpty()) {
            return Optional.empty();
        }
        Entry direct = entries.get(key);
        if (direct != null) {
            return Optional.of(direct);
        }
        for (Entry e : entries.values()) {
            if (e.config().id().equalsIgnoreCase(key)) {
                return Optional.of(e);
            }
        }
        return Optional.empty();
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
        m.put("datasourceId", DerivedDatasourceConfig.DATASOURCE_ID);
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
        List<DerivedDatasourceConfig.ViewParameter> effectiveParams = cfg.effectiveParameters();
        m.put("parameters", effectiveParams);
        m.put("parameterized", !effectiveParams.isEmpty());
        m.put("lastRefreshedAt", e.lastRefreshedAt());
        m.put("lastRowCount", e.lastRowCount());
        m.put("lastError", e.lastError());
        return m;
    }
}
