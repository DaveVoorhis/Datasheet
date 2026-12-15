package org.reldb.datasheet.cell.engine.file;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.config.EnvPlaceholderResolver;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe catalog of CSV, plain text, and Excel spreadsheet file datasources ({@code file:<id>}).
 */
@Slf4j
public class FileDatasourceCatalog {

    private final Map<String, FileDatasourceConfig> configs = new ConcurrentHashMap<>();

    @Getter
    @Setter
    private volatile Path baseDir = Path.of(".").toAbsolutePath().normalize();

    public FileDatasourceConfig register(FileDatasourceConfig config) {
        configs.put(config.id(), config);
        log.info("Registered file datasource 'file:{}' -> {} (format={}, readOnly={})",
                config.id(), config.filePath(), config.effectiveFormat(), config.readOnly());
        return config;
    }

    public boolean unregister(String id) {
        String key = normalizeId(id);
        if (configs.remove(key) != null) {
            return true;
        }
        String existingKey = configs.keySet().stream()
                .filter(k -> k.equalsIgnoreCase(key))
                .findFirst()
                .orElse(null);
        return existingKey != null && configs.remove(existingKey) != null;
    }

    public boolean contains(String id) {
        String key = normalizeId(id);
        return !key.isBlank() && configs.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(key));
    }

    public FileDatasourceConfig get(String id) {
        String key = normalizeId(id);
        FileDatasourceConfig config = configs.get(key);
        if (config == null) {
            config = configs.values().stream()
                    .filter(c -> c.id().equalsIgnoreCase(key))
                    .findFirst()
                    .orElse(null);
        }
        if (config == null) {
            throw new IllegalArgumentException("Unknown file datasource: " + id);
        }
        return config;
    }

    public synchronized FileDatasourceConfig rename(String oldId, String newId) {
        String cleanOld = normalizeId(oldId);
        String cleanNew = normalizeId(newId);
        if (cleanOld.isBlank() || cleanNew.isBlank()) {
            throw new IllegalArgumentException("File datasource id must not be blank");
        }
        FileDatasourceConfig existing = get(cleanOld);
        String actualOldKey = existing.id();
        if (actualOldKey.equals(cleanNew)) {
            return existing;
        }
        if (!actualOldKey.equalsIgnoreCase(cleanNew) && contains(cleanNew)) {
            throw new IllegalArgumentException("File datasource already exists: file:" + cleanNew);
        }
        FileDatasourceConfig updated = existing.withId(cleanNew);
        configs.remove(actualOldKey);
        configs.put(cleanNew, updated);
        log.info("Renamed file datasource 'file:{}' -> 'file:{}'", actualOldKey, cleanNew);
        return updated;
    }

    public void clear() {
        configs.clear();
    }

    public List<FileDatasourceConfig> listConfigs() {
        return configs.values().stream()
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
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
