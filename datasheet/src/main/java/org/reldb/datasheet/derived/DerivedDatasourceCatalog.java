package org.reldb.datasheet.derived;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.util.AbstractNamedCatalog;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    private final AbstractNamedCatalog<Entry> store = new AbstractNamedCatalog<>() {
        @Override
        protected String idOf(Entry item) {
            return item.config().id();
        }

        @Override
        protected String normalizeRawId(String rawId) {
            return DerivedDatasourceConfig.normalizeId(rawId);
        }

        @Override
        protected String entityLabel() {
            return "view";
        }
    };

    public synchronized DerivedDatasourceConfig register(DerivedDatasourceConfig config) {
        Entry prev = store.find(config.id()).orElse(null);
        store.register(new Entry(
                config,
                prev != null ? prev.lastRefreshedAt() : null,
                prev != null ? prev.lastRowCount() : null,
                null));
        log.info("Registered view '{}' ({}, materialized={}, editable={})",
                config.id(), config.kind(), config.materialized(), config.editable());
        return config;
    }

    public synchronized void updateRefreshStatus(String id, long rowCount, String error) {
        store.find(id).ifPresent(existing -> store.register(new Entry(
                existing.config(),
                Instant.now().toString(),
                rowCount,
                error)));
    }

    public synchronized void renameEntry(String oldId, DerivedDatasourceConfig newConfig) {
        Entry updated = store.rename(oldId, newConfig.id(), prev -> new Entry(
                newConfig,
                prev.lastRefreshedAt(),
                prev.lastRowCount(),
                prev.lastError()));
        log.info("Renamed view '{}' -> '{}'", oldId, updated.config().id());
    }

    public boolean unregister(String id) {
        return store.unregister(id);
    }

    public void clear() {
        store.clear();
    }

    public boolean contains(String id) {
        return store.contains(id);
    }

    public DerivedDatasourceConfig get(String id) {
        return store.get(id).config();
    }

    public Optional<Entry> findEntry(String id) {
        return store.find(id);
    }

    public List<DerivedDatasourceConfig> listConfigs() {
        return store.listAll().stream().map(Entry::config).toList();
    }

    public List<Map<String, Object>> listSummaries() {
        return store.listAll().stream()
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
        m.put("group", cfg.group());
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
