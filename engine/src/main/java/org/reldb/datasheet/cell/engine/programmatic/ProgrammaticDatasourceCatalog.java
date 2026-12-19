package org.reldb.datasheet.cell.engine.programmatic;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.util.AbstractNamedCatalog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Thread-safe catalog of programmatic datasources ({@code prog:<id>}).
 */
@Slf4j
public class ProgrammaticDatasourceCatalog extends AbstractNamedCatalog<ProgrammaticDatasourceConfig> {

    @Override
    protected String idOf(ProgrammaticDatasourceConfig item) {
        return item.id();
    }

    @Override
    protected String normalizeRawId(String rawId) {
        return normalizeId(rawId);
    }

    @Override
    protected String entityLabel() {
        return "programmatic datasource";
    }

    @Override
    public ProgrammaticDatasourceConfig register(ProgrammaticDatasourceConfig config) {
        ProgrammaticDatasourceConfig saved = super.register(config);
        log.info("Registered programmatic datasource 'prog:{}' -> plugin='{}' (runtime={}, readOnly={})",
                saved.id(), saved.pluginName(), saved.runtime(), saved.readOnly());
        return saved;
    }

    public ProgrammaticDatasourceConfig rename(String oldId, String newId) {
        String cleanNew = normalizeId(newId);
        ProgrammaticDatasourceConfig updated = rename(oldId, cleanNew, existing -> new ProgrammaticDatasourceConfig(
                cleanNew,
                existing.pluginName(),
                existing.runtime(),
                existing.gitRepo(),
                existing.gitCommitHash(),
                existing.readOnly(),
                existing.supportsQuery(),
                existing.description(),
                existing.config()));
        log.info("Renamed programmatic datasource 'prog:{}' -> 'prog:{}'", normalizeId(oldId), updated.id());
        return updated;
    }

    public List<ProgrammaticDatasourceConfig> listConfigs() {
        return listAll();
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
        return normalizeIdStatic(id);
    }

    private static String normalizeIdStatic(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        return trimmed.toLowerCase(Locale.ROOT).startsWith("prog:")
                ? trimmed.substring("prog:".length()).trim()
                : trimmed;
    }
}
