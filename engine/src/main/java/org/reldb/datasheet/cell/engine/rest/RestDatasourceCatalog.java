package org.reldb.datasheet.cell.engine.rest;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.util.AbstractNamedCatalog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Thread-safe catalog of external RESTful APIs linked as virtual Datasheet datasources.
 */
@Slf4j
public class RestDatasourceCatalog extends AbstractNamedCatalog<RestDatasourceConfig> {

    @Override
    protected String idOf(RestDatasourceConfig item) {
        return item.id();
    }

    @Override
    protected String normalizeRawId(String rawId) {
        return normalizeId(rawId);
    }

    @Override
    protected String entityLabel() {
        return "REST datasource";
    }

    @Override
    public RestDatasourceConfig register(RestDatasourceConfig config) {
        RestDatasourceConfig saved = super.register(config);
        log.info("Registered REST datasource '{}' -> {} ({} resource(s))",
                saved.id(), saved.baseUrl(), saved.resources().size());
        return saved;
    }

    public RestDatasourceConfig rename(String oldId, String newId) {
        String cleanNew = normalizeId(newId);
        RestDatasourceConfig updated = rename(oldId, cleanNew, existing -> new RestDatasourceConfig(
                cleanNew,
                existing.baseUrl(),
                existing.authType(),
                existing.authToken(),
                existing.authHeader(),
                existing.defaultHeaders(),
                existing.resources(),
                existing.operations(),
                existing.readOnly()));
        log.info("Renamed REST datasource 'rest:{}' -> 'rest:{}'", normalizeId(oldId), updated.id());
        return updated;
    }

    public List<RestDatasourceConfig> listConfigs() {
        return listAll();
    }

    public List<Map<String, Object>> listSummaries() {
        return listAll().stream()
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
        return normalizeIdStatic(id);
    }

    private static String normalizeIdStatic(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        return trimmed.toLowerCase(Locale.ROOT).startsWith("rest:")
                ? trimmed.substring("rest:".length()).trim()
                : trimmed;
    }
}
