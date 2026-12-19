package org.reldb.datasheet.cell.engine.file;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.config.EnvPlaceholderResolver;
import org.reldb.datasheet.cell.engine.util.AbstractNamedCatalog;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Thread-safe catalog of CSV, plain text, and Excel spreadsheet file datasources ({@code file:<id>}).
 */
@Slf4j
public class FileDatasourceCatalog extends AbstractNamedCatalog<FileDatasourceConfig> {

    @Getter
    @Setter
    private volatile Path baseDir = Path.of(".").toAbsolutePath().normalize();

    @Override
    protected String idOf(FileDatasourceConfig item) {
        return item.id();
    }

    @Override
    protected String normalizeRawId(String rawId) {
        return normalizeId(rawId);
    }

    @Override
    protected String entityLabel() {
        return "file datasource";
    }

    @Override
    public FileDatasourceConfig register(FileDatasourceConfig config) {
        FileDatasourceConfig saved = super.register(config);
        log.info("Registered file datasource 'file:{}' -> {} (format={}, readOnly={})",
                saved.id(), saved.filePath(), saved.effectiveFormat(), saved.readOnly());
        return saved;
    }

    public FileDatasourceConfig rename(String oldId, String newId) {
        String cleanNew = normalizeId(newId);
        FileDatasourceConfig updated = rename(oldId, cleanNew, existing -> existing.withId(cleanNew));
        log.info("Renamed file datasource 'file:{}' -> 'file:{}'", normalizeId(oldId), updated.id());
        return updated;
    }

    public List<FileDatasourceConfig> listConfigs() {
        return listAll();
    }

    public Path resolveFilePath(FileDatasourceConfig cfg) {
        String resolvedRaw = EnvPlaceholderResolver.resolveForDatasource(cfg.id(), cfg.filePath());
        Path p = Path.of(resolvedRaw);
        if (p.isAbsolute()) {
            return p.normalize();
        }
        Path root = baseDir == null ? Path.of(".").toAbsolutePath().normalize() : baseDir.toAbsolutePath().normalize();
        return root.resolve(p).normalize();
    }

    public FileDatasourceFormat resolveFormat(FileDatasourceConfig cfg) {
        return FileDatasourceFormat.resolve(cfg.effectiveFormat(), resolveFilePath(cfg));
    }

    /**
     * Converts a path inside {@code datasheetDir} into a portable relative path for manifest persistence.
     */
    public static String relativizeFilePath(String rawPath, Path datasheetDir) {
        if (rawPath == null || rawPath.isBlank() || rawPath.contains("${") || datasheetDir == null) {
            return rawPath;
        }
        Path p = Path.of(rawPath.trim());
        if (!p.isAbsolute()) {
            return rawPath.trim().replace('\\', '/');
        }
        Path dsAbs = datasheetDir.toAbsolutePath().normalize();
        Path fileAbs = p.toAbsolutePath().normalize();
        if (fileAbs.startsWith(dsAbs)) {
            return dsAbs.relativize(fileAbs).toString().replace('\\', '/');
        }
        return rawPath.trim();
    }

    public List<Map<String, Object>> listSummaries() {
        return listConfigs().stream()
                .map(cfg -> {
                    Map<String, Object> summary = new LinkedHashMap<>();
                    summary.put("id", cfg.id());
                    summary.put("datasourceId", cfg.fullDatasourceId());
                    summary.put("filePath", cfg.filePath());
                    Path resolved = resolveFilePath(cfg);
                    summary.put("resolvedPath", resolved.toString());
                    String fmtName;
                    try {
                        fmtName = resolveFormat(cfg).name();
                    } catch (Exception e) {
                        fmtName = cfg.effectiveFormat().name();
                    }
                    summary.put("format", fmtName);
                    summary.put("configuredFormat", cfg.effectiveFormat().name());
                    summary.put("configuredReadOnly", cfg.readOnly());
                    summary.put("readOnly", cfg.readOnly());
                    summary.put("hasHeader", cfg.effectiveHasHeader());
                    summary.put("delimiter", cfg.delimiter() == null ? "," : cfg.delimiter());
                    summary.put("charset", cfg.effectiveCharset().name());
                    summary.put("primaryKeyColumn", cfg.primaryKeyColumn());
                    summary.put("tableName", cfg.tableName());
                    summary.put("sheetName", cfg.sheetName());
                    summary.put("startRow", cfg.startRow());
                    summary.put("startColumn", cfg.startColumn());
                    summary.put("sheetOffsets", cfg.sheetOffsets());
                    summary.put("txtMode", cfg.effectiveTxtMode());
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
        return trimmed.toLowerCase(Locale.ROOT).startsWith("file:")
                ? trimmed.substring("file:".length()).trim()
                : trimmed;
    }

    public List<FileDatasourceConfig> buildSplitSheetConfigs(FileDatasourceConfig baseCfg, List<String> sheets) {
        java.util.Set<String> plannedIds = new java.util.HashSet<>();
        java.util.List<FileDatasourceConfig> result = new java.util.ArrayList<>(sheets.size());
        for (String tab : sheets) {
            String candidate = suggestSheetDatasourceId(baseCfg.id(), tab);
            String dsId = candidate;
            int suffix = 2;
            while (plannedIds.contains(dsId.toLowerCase(Locale.ROOT)) || contains(dsId)) {
                dsId = candidate + "-" + suffix++;
            }
            plannedIds.add(dsId.toLowerCase(Locale.ROOT));
            FileDatasourceConfig.SheetOffset offset = baseCfg.effectiveOffsetForSheet(tab);
            Boolean tabHasHeader = offset.hasHeader() != null ? offset.hasHeader() : baseCfg.hasHeader();
            result.add(new FileDatasourceConfig(
                    dsId,
                    baseCfg.filePath(),
                    baseCfg.format(),
                    baseCfg.readOnly(),
                    tabHasHeader,
                    baseCfg.delimiter(),
                    baseCfg.charset(),
                    baseCfg.primaryKeyColumn(),
                    baseCfg.tableName(),
                    tab,
                    offset.startRow(),
                    offset.startColumn(),
                    null,
                    baseCfg.txtMode(),
                    baseCfg.description()));
        }
        return result;
    }

    public static String suggestSheetDatasourceId(String baseId, String sheetName) {
        String cleanBase = normalizeId(baseId).replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        if (cleanBase.isBlank()) {
            cleanBase = "sheet";
        }
        String rawSheet = sheetName == null ? "" : sheetName.trim();
        String cleanSheet = rawSheet.replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        if (cleanSheet.isBlank()) {
            cleanSheet = "tab";
        }
        return cleanBase + "-" + cleanSheet;
    }
}
