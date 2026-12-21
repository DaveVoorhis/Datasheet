package org.reldb.datasheet.update;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.util.AbstractNamedCatalog;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Thread-safe catalog of Updates ({@code updates/<id>}) defined in the active Datasheet.
 */
@Slf4j
public class UpdateCatalog {

    public record Entry(
            UpdateConfig config,
            String lastExecutedAt,
            String lastStatus,
            UpdateExecutionResult.ExecutionSummary lastSummary,
            String lastError) {
    }

    private final AbstractNamedCatalog<Entry> store = new AbstractNamedCatalog<>() {
        @Override
        protected String idOf(Entry item) {
            return item.config().id();
        }

        @Override
        protected String normalizeRawId(String rawId) {
            return UpdateConfig.normalizeId(rawId);
        }

        @Override
        protected String entityLabel() {
            return "update";
        }
    };

    public synchronized UpdateConfig register(UpdateConfig config) {
        Entry prev = store.find(config.id()).orElse(null);
        store.register(new Entry(
                config,
                prev != null ? prev.lastExecutedAt() : null,
                prev != null ? prev.lastStatus() : null,
                prev != null ? prev.lastSummary() : null,
                null));
        log.info("Registered update '{}' ({} -> {}/{})",
                config.id(), config.operation(), config.targetDatasourceId(), config.targetTableName());
        return config;
    }

    public synchronized void updateExecutionStatus(
            String id,
            String status,
            UpdateExecutionResult.ExecutionSummary summary,
            String error) {
        store.find(id).ifPresent(existing -> store.register(new Entry(
                existing.config(),
                Instant.now().toString(),
                status,
                summary,
                error)));
    }

    public synchronized void renameEntry(String oldId, UpdateConfig newConfig) {
        Entry updated = store.rename(oldId, newConfig.id(), prev -> new Entry(
                newConfig,
                prev.lastExecutedAt(),
                prev.lastStatus(),
                prev.lastSummary(),
                prev.lastError()));
        log.info("Renamed update '{}' -> '{}'", oldId, updated.config().id());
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

    public UpdateConfig get(String id) {
        return store.get(id).config();
    }

    public Optional<Entry> findEntry(String id) {
        return store.find(id);
    }

    public List<UpdateConfig> listConfigs() {
        return store.listAll().stream().map(Entry::config).toList();
    }

    public List<Map<String, Object>> listSummaries() {
        return store.listAll().stream()
                .map(UpdateCatalog::summaryMap)
                .toList();
    }

    public static Map<String, Object> summaryMap(Entry e) {
        return summaryMap(e, List.of());
    }

    public static Map<String, Object> summaryMap(
            Entry e,
            List<DerivedDatasourceConfig.ViewParameter> effectiveParams) {
        UpdateConfig cfg = e.config();
        List<DerivedDatasourceConfig.ViewParameter> params = effectiveParams == null
                ? List.of()
                : effectiveParams;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", cfg.id());
        m.put("datasourceId", UpdateConfig.DATASOURCE_ID);
        m.put("operation", cfg.operation().name());
        m.put("sourceDatasourceId", cfg.sourceDatasourceId());
        m.put("sourceTableName", cfg.sourceTableName());
        m.put("sourceParams", cfg.sourceParams());
        m.put("parameters", params);
        m.put("parameterized", !params.isEmpty());
        m.put("targetDatasourceId", cfg.targetDatasourceId());
        m.put("targetTableName", cfg.targetTableName());
        m.put("columnMappings", cfg.columnMappings());
        m.put("keyColumns", cfg.keyColumns());
        m.put("continueOnError", cfg.continueOnError());
        m.put("description", cfg.description());
        m.put("group", cfg.group());
        m.put("lastExecutedAt", e.lastExecutedAt());
        m.put("lastStatus", e.lastStatus());
        m.put("lastSummary", e.lastSummary());
        m.put("lastError", e.lastError());
        return m;
    }
}
