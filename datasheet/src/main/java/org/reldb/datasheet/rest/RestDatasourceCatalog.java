package org.reldb.datasheet.rest;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.util.AbstractNamedCatalog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thread-safe catalog of external RESTful APIs linked as virtual Datasheet datasources.
 */
@Slf4j
public class RestDatasourceCatalog extends AbstractNamedCatalog<RestDatasourceConfig> {

    private static final Pattern SELF_URL_PLACEHOLDER = Pattern.compile("\\$\\{DATASHEET_SELF_URL(?::([^}]*))?}");
    private static final Pattern DATASHEET_ID_PLACEHOLDER = Pattern.compile("\\$\\{DATASHEET_ID(?::([^}]*))?}");
    private volatile String selfBaseUrl;
    private volatile String datasheetId = "default";

    public void setDatasheetId(String datasheetId) {
        if (datasheetId == null || datasheetId.isBlank()) {
            this.datasheetId = "default";
            return;
        }
        this.datasheetId = datasheetId.trim();
    }

    public void setSelfBaseUrl(String selfBaseUrl) {
        if (selfBaseUrl == null || selfBaseUrl.isBlank()) {
            this.selfBaseUrl = null;
            return;
        }
        String trimmed = selfBaseUrl.trim();
        this.selfBaseUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    public String resolveDisplayBaseUrl(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            return rawBaseUrl;
        }
        String self = this.selfBaseUrl;
        String resolved = rawBaseUrl;
        if (rawBaseUrl.contains("${DATASHEET_SELF_URL")) {
            Matcher matcher = SELF_URL_PLACEHOLDER.matcher(resolved);
            StringBuilder out = new StringBuilder();
            while (matcher.find()) {
                String replacement = self;
                if (replacement == null || replacement.isBlank()) {
                    replacement = System.getenv("DATASHEET_SELF_URL");
                }
                if (replacement == null || replacement.isBlank()) {
                    replacement = System.getProperty("DATASHEET_SELF_URL");
                }
                if (replacement == null || replacement.isBlank()) {
                    replacement = matcher.group(1) != null ? matcher.group(1) : matcher.group(0);
                }
                matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
            }
            matcher.appendTail(out);
            resolved = out.toString();
        }
        if (resolved.contains("${DATASHEET_ID")) {
            Matcher matcher = DATASHEET_ID_PLACEHOLDER.matcher(resolved);
            StringBuilder out = new StringBuilder();
            while (matcher.find()) {
                String replacement = this.datasheetId;
                if (replacement == null || replacement.isBlank()) {
                    replacement = matcher.group(1) != null ? matcher.group(1) : "default";
                }
                matcher.appendReplacement(out, Matcher.quoteReplacement(
                        org.reldb.datasheet.util.UrlPathSupport.encodePathSegment(replacement)));
            }
            matcher.appendTail(out);
            resolved = out.toString();
        }
        if (resolved.startsWith("/") && self != null && !self.isBlank()) {
            resolved = self + resolved;
        }
        return resolved.endsWith("/") ? resolved.substring(0, resolved.length() - 1) : resolved;
    }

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
                    summary.put("baseUrl", resolveDisplayBaseUrl(cfg.baseUrl()));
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
