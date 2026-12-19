package org.reldb.datasheet.cell.engine.resource;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.util.AbstractNamedCatalog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Thread-safe catalog of external {@code ds://} resources linked into this Cell
 * as virtual datasources ({@code ds:<id>}).
 */
@Slf4j
public class ExternalDsCatalog extends AbstractNamedCatalog<ExternalDsConfig> {

    @Override
    protected String idOf(ExternalDsConfig item) {
        return item.id();
    }

    @Override
    protected String normalizeRawId(String rawId) {
        return normalizeId(rawId);
    }

    @Override
    protected String entityLabel() {
        return "external ds:// datasource";
    }

    @Override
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
        super.register(stored);
        log.info("Linked external ds:// datasource 'ds:{}' -> {} ({} table(s))",
                normalizedId, stored.resourceUri(), stored.tables().size());
        return stored;
    }

    public ExternalDsConfig rename(String oldId, String newId) {
        String cleanNew = normalizeId(newId);
        ExternalDsConfig updated = rename(oldId, cleanNew, existing -> new ExternalDsConfig(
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
                existing.description()));
        log.info("Renamed external ds:// datasource 'ds:{}' -> 'ds:{}'", normalizeId(oldId), updated.id());
        return updated;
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
        return normalizeIdStatic(id);
    }

    private static String normalizeIdStatic(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        return trimmed.toLowerCase(Locale.ROOT).startsWith("ds:")
                ? trimmed.substring("ds:".length()).trim()
                : trimmed;
    }
}
