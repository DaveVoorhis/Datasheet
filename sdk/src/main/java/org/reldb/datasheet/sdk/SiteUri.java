package org.reldb.datasheet.sdk;

import lombok.EqualsAndHashCode;
import lombok.Getter;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Uniform Resource Identifier for addressing Sites, Datasheets, data, logic, hosted REST endpoints,
 * and external REST resources across Sites.
 *
 * <p>All datasheet-scoped resources use the canonical {@code ds://<site-id>/datasheets/<ds-id>/...} form:</p>
 * <ul>
 *     <li>{@code ds://local-site} (Site identity, e.g. for 2PC participants)</li>
 *     <li>{@code ds://local-site/datasheets/default} (Datasheet workspace root)</li>
 *     <li>{@code ds://local-site/datasheets/default/inventory/products} (table resource)</li>
 *     <li>{@code ds://central-site/datasheets/ops/PriceGuardPlugin} (logic function resource)</li>
 *     <li>{@code ds://pricing-site/datasheets/live/endpoints/quotes/SKU-1001?qty=10} (hosted REST endpoint)</li>
 *     <li>{@code ds://local-site/datasheets/default/rest:partner/items} (external REST datasource resource)</li>
 * </ul>
 */
@Getter
@EqualsAndHashCode
public final class SiteUri {

    public static final String SCHEME = "ds";
    public static final String ENDPOINTS_SEGMENT = "endpoints";
    public static final String RESOURCES_SEGMENT = "resources";
    public static final String DATASHEETS_SEGMENT = "datasheets";
    public static final String VIEWS_SEGMENT = "views";
    public static final String UPDATES_SEGMENT = "updates";
    public static final String FORMS_SEGMENT = "forms";
    public static final String APPS_SEGMENT = "apps";
    public static final String APPLICATIONS_SEGMENT = "applications";
    public static final String REPORTS_SEGMENT = "reports";
    public static final String TYPES_SEGMENT = "types";
    public static final String REST_PREFIX = "rest:";
    public static final String PROG_PREFIX = "prog:";
    public static final String FILE_PREFIX = "file:";
    public static final String FORM_PREFIX = "form:";
    public static final String APP_PREFIX = "app:";
    public static final String REPORT_PREFIX = "report:";

    private final String siteId;
    private final List<String> segments;
    private final Map<String, String> queryParams;

    private SiteUri(String siteId, List<String> segments, Map<String, String> queryParams) {
        if (siteId == null || siteId.isBlank()) {
            throw new IllegalArgumentException("Site ID must not be blank");
        }
        this.siteId = siteId;
        this.segments = List.copyOf(segments);
        this.queryParams = queryParams == null || queryParams.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(queryParams));
    }

    public static SiteUri parse(String raw) {
        Objects.requireNonNull(raw, "URI string must not be null");
        URI uri = URI.create(raw.trim());
        if (!SCHEME.equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("Expected 'ds://' scheme, got: " + raw);
        }
        String siteId = uri.getHost();
        if (siteId == null || siteId.isBlank()) {
            // Fall back to authority for ids containing characters not allowed in RFC host
            siteId = uri.getAuthority();
        }
        if (siteId == null || siteId.isBlank()) {
            throw new IllegalArgumentException("Missing Site ID in URI: " + raw);
        }
        String rawPath = uri.getRawPath();
        List<String> segments = (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath))
                ? List.of()
                : Arrays.stream(rawPath.split("/"))
                        .filter(s -> !s.isEmpty())
                        .map(SiteUri::decodePathSegment)
                        .toList();
        return new SiteUri(siteId, segments, parseQuery(uri.getRawQuery()));
    }

    private static List<String> scopedSegments(String datasheetId, String... rest) {
        if (datasheetId == null || datasheetId.isBlank()) {
            throw new IllegalArgumentException("Datasheet ID must not be blank");
        }
        List<String> segs = new ArrayList<>(2 + rest.length);
        segs.add(DATASHEETS_SEGMENT);
        segs.add(datasheetId.trim());
        Collections.addAll(segs, rest);
        return segs;
    }

    public static SiteUri forSite(String siteId) {
        return new SiteUri(siteId, List.of(), Collections.emptyMap());
    }

    public static SiteUri forDatasheet(String siteId, String datasheetId) {
        return new SiteUri(siteId, scopedSegments(datasheetId), Collections.emptyMap());
    }

    public static SiteUri forDatasheetTable(
            String siteId,
            String datasheetId,
            String datasourceId,
            String tableName) {
        return forTable(siteId, datasheetId, datasourceId, tableName);
    }

    public static SiteUri forTable(String siteId, String datasheetId, String datasourceId, String tableName) {
        if (datasourceId == null || datasourceId.isBlank()) {
            throw new IllegalArgumentException("Datasource ID must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, datasourceId.trim(), tableName.trim()), Collections.emptyMap());
    }

    public static SiteUri forViews(String siteId, String datasheetId) {
        return new SiteUri(siteId, scopedSegments(datasheetId, VIEWS_SEGMENT), Collections.emptyMap());
    }

    public static SiteUri forView(String siteId, String datasheetId, String viewName) {
        return forView(siteId, datasheetId, viewName, Collections.emptyMap());
    }

    public static SiteUri forView(String siteId, String datasheetId, String viewName, Map<String, String> queryParams) {
        if (viewName == null || viewName.isBlank()) {
            throw new IllegalArgumentException("View name must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, VIEWS_SEGMENT, viewName.trim()), queryParams);
    }

    public static SiteUri forDatasheetView(String siteId, String datasheetId, String viewName) {
        return forView(siteId, datasheetId, viewName);
    }

    public static SiteUri forUpdates(String siteId, String datasheetId) {
        return new SiteUri(siteId, scopedSegments(datasheetId, UPDATES_SEGMENT), Collections.emptyMap());
    }

    public static SiteUri forUpdate(String siteId, String datasheetId, String updateId) {
        return forUpdate(siteId, datasheetId, updateId, Collections.emptyMap());
    }

    public static SiteUri forUpdate(String siteId, String datasheetId, String updateId, Map<String, String> queryParams) {
        if (updateId == null || updateId.isBlank()) {
            throw new IllegalArgumentException("Update ID must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, UPDATES_SEGMENT, updateId.trim()), queryParams);
    }

    public static SiteUri forFunction(String siteId, String datasheetId, String functionName) {
        if (functionName == null || functionName.isBlank()) {
            throw new IllegalArgumentException("Function name must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, functionName.trim()), Collections.emptyMap());
    }

    public static SiteUri forResource(String siteId, String datasheetId, String resourceName) {
        return forResource(siteId, datasheetId, resourceName, Collections.emptyMap());
    }

    public static SiteUri forResource(
            String siteId,
            String datasheetId,
            String resourceName,
            Map<String, String> queryParams) {
        if (resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("Resource name must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, RESOURCES_SEGMENT, resourceName.trim()), queryParams);
    }

    public static SiteUri forResourceTable(
            String siteId,
            String datasheetId,
            String resourceName,
            String tableName) {
        return forResourceTable(siteId, datasheetId, resourceName, tableName, Collections.emptyMap());
    }

    public static SiteUri forResourceTable(
            String siteId,
            String datasheetId,
            String resourceName,
            String tableName,
            Map<String, String> queryParams) {
        if (resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("Resource name must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        return new SiteUri(
                siteId,
                scopedSegments(datasheetId, RESOURCES_SEGMENT, resourceName.trim(), tableName.trim()),
                queryParams);
    }

    public static SiteUri forEndpoint(String siteId, String datasheetId, String endpointPath) {
        return forEndpoint(siteId, datasheetId, endpointPath, Collections.emptyMap());
    }

    public static SiteUri forEndpoint(
            String siteId,
            String datasheetId,
            String endpointPath,
            Map<String, String> queryParams) {
        List<String> segs = new ArrayList<>(scopedSegments(datasheetId, ENDPOINTS_SEGMENT));
        if (endpointPath != null && !endpointPath.isBlank()) {
            Arrays.stream(endpointPath.split("/")).filter(s -> !s.isEmpty()).forEach(segs::add);
        }
        return new SiteUri(siteId, segs, queryParams);
    }

    public static SiteUri forRestResource(
            String siteId,
            String datasheetId,
            String restDatasourceId,
            String resourcePath) {
        if (restDatasourceId == null || restDatasourceId.isBlank()) {
            throw new IllegalArgumentException("REST datasource ID must not be blank");
        }
        String normalizedId = restDatasourceId.toLowerCase().startsWith(REST_PREFIX)
                ? restDatasourceId
                : REST_PREFIX + restDatasourceId;
        List<String> segs = new ArrayList<>(scopedSegments(datasheetId, normalizedId));
        if (resourcePath != null && !resourcePath.isBlank()) {
            Arrays.stream(resourcePath.split("/")).filter(s -> !s.isEmpty()).forEach(segs::add);
        }
        return new SiteUri(siteId, segs, Collections.emptyMap());
    }

    public static SiteUri forProgrammaticTable(
            String siteId,
            String datasheetId,
            String progDatasourceId,
            String tableName) {
        if (progDatasourceId == null || progDatasourceId.isBlank()) {
            throw new IllegalArgumentException("Programmatic datasource ID must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        String normalizedId = progDatasourceId.toLowerCase().startsWith(PROG_PREFIX)
                ? progDatasourceId
                : PROG_PREFIX + progDatasourceId;
        return new SiteUri(siteId, scopedSegments(datasheetId, normalizedId, tableName.trim()), Collections.emptyMap());
    }

    public static SiteUri forFileTable(
            String siteId,
            String datasheetId,
            String fileDatasourceId,
            String tableName) {
        if (fileDatasourceId == null || fileDatasourceId.isBlank()) {
            throw new IllegalArgumentException("File datasource ID must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        String normalizedId = fileDatasourceId.toLowerCase().startsWith(FILE_PREFIX)
                ? fileDatasourceId
                : FILE_PREFIX + fileDatasourceId;
        return new SiteUri(siteId, scopedSegments(datasheetId, normalizedId, tableName.trim()), Collections.emptyMap());
    }

    public static SiteUri forType(String siteId, String datasheetId, String typeName) {
        if (typeName == null || typeName.isBlank()) {
            throw new IllegalArgumentException("Type name must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, TYPES_SEGMENT, typeName.trim().toUpperCase()), Collections.emptyMap());
    }

    public static SiteUri forForms(String siteId, String datasheetId) {
        return new SiteUri(siteId, scopedSegments(datasheetId, FORMS_SEGMENT), Collections.emptyMap());
    }

    public static SiteUri forForm(String siteId, String datasheetId, String formId) {
        if (formId == null || formId.isBlank()) {
            throw new IllegalArgumentException("Form ID must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, FORMS_SEGMENT, formId.trim()), Collections.emptyMap());
    }

    public static SiteUri forApplications(String siteId, String datasheetId) {
        return new SiteUri(siteId, scopedSegments(datasheetId, APPLICATIONS_SEGMENT), Collections.emptyMap());
    }

    public static SiteUri forApp(String siteId, String datasheetId, String appId) {
        return forApp(siteId, datasheetId, appId, Collections.emptyMap());
    }

    public static SiteUri forApp(
            String siteId,
            String datasheetId,
            String appId,
            Map<String, String> queryParams) {
        if (appId == null || appId.isBlank()) {
            throw new IllegalArgumentException("Application ID must not be blank");
        }
        String trimmed = appId.trim();
        if (trimmed.toLowerCase().startsWith(APP_PREFIX)) {
            trimmed = trimmed.substring(APP_PREFIX.length()).trim();
        }
        if (trimmed.isBlank()) {
            throw new IllegalArgumentException("Application ID must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, APPS_SEGMENT, trimmed), queryParams);
    }

    public static SiteUri forReports(String siteId, String datasheetId) {
        return new SiteUri(siteId, scopedSegments(datasheetId, REPORTS_SEGMENT), Collections.emptyMap());
    }

    public static SiteUri forReport(String siteId, String datasheetId, String reportId) {
        return forReport(siteId, datasheetId, reportId, Collections.emptyMap());
    }

    public static SiteUri forReport(
            String siteId,
            String datasheetId,
            String reportId,
            Map<String, String> queryParams) {
        if (reportId == null || reportId.isBlank()) {
            throw new IllegalArgumentException("Report ID must not be blank");
        }
        String trimmed = reportId.trim();
        if (trimmed.toLowerCase().startsWith(REPORT_PREFIX)) {
            trimmed = trimmed.substring(REPORT_PREFIX.length()).trim();
        }
        if (trimmed.isBlank()) {
            throw new IllegalArgumentException("Report ID must not be blank");
        }
        return new SiteUri(siteId, scopedSegments(datasheetId, REPORTS_SEGMENT, trimmed), queryParams);
    }

    public boolean isDatasheetUri() {
        return !segments.isEmpty() && DATASHEETS_SEGMENT.equalsIgnoreCase(segments.getFirst());
    }

    public boolean hasDatasheetScope() {
        String dsId = getDatasheetId();
        return dsId != null && !dsId.isBlank();
    }

    public String getDatasheetId() {
        return isDatasheetUri() && segments.size() >= 2 ? segments.get(1) : null;
    }

    /**
     * Returns the resource path segments inside the datasheet scope (i.e. after
     * {@code /datasheets/<dsId>}) if {@link #isDatasheetUri()} is true, or all segments otherwise.
     */
    public List<String> getResourceSegments() {
        if (isDatasheetUri()) {
            return segments.size() > 2 ? segments.subList(2, segments.size()) : List.of();
        }
        return segments;
    }

    public boolean isEndpointUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && ENDPOINTS_SEGMENT.equalsIgnoreCase(res.getFirst());
    }

    public boolean isResourceUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && RESOURCES_SEGMENT.equalsIgnoreCase(res.getFirst());
    }

    public boolean isViewUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && VIEWS_SEGMENT.equalsIgnoreCase(res.getFirst());
    }

    public boolean isUpdateUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && UPDATES_SEGMENT.equalsIgnoreCase(res.getFirst());
    }

    public String getUpdateId() {
        List<String> res = getResourceSegments();
        return isUpdateUri() && res.size() >= 2 ? res.get(1) : null;
    }

    public boolean isFormUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && FORMS_SEGMENT.equalsIgnoreCase(res.getFirst());
    }

    public String getFormId() {
        List<String> res = getResourceSegments();
        return isFormUri() && res.size() >= 2 ? res.get(1) : null;
    }

    public boolean isAppUri() {
        List<String> res = getResourceSegments();
        if (res.isEmpty()) {
            return false;
        }
        String first = res.getFirst();
        return APPS_SEGMENT.equalsIgnoreCase(first)
                || APPLICATIONS_SEGMENT.equalsIgnoreCase(first)
                || first.toLowerCase().startsWith(APP_PREFIX);
    }

    public String getAppId() {
        List<String> res = getResourceSegments();
        if (res.isEmpty()) {
            return null;
        }
        String first = res.getFirst();
        if (first.toLowerCase().startsWith(APP_PREFIX)) {
            String stripped = first.substring(APP_PREFIX.length()).trim();
            return stripped.isEmpty() ? null : stripped;
        }
        if ((APPS_SEGMENT.equalsIgnoreCase(first) || APPLICATIONS_SEGMENT.equalsIgnoreCase(first))
                && res.size() >= 2) {
            return res.get(1);
        }
        return null;
    }

    public boolean isReportUri() {
        List<String> res = getResourceSegments();
        if (res.isEmpty()) {
            return false;
        }
        String first = res.getFirst();
        return REPORTS_SEGMENT.equalsIgnoreCase(first)
                || first.toLowerCase().startsWith(REPORT_PREFIX);
    }

    public String getReportId() {
        List<String> res = getResourceSegments();
        if (res.isEmpty()) {
            return null;
        }
        String first = res.getFirst();
        if (first.toLowerCase().startsWith(REPORT_PREFIX)) {
            String stripped = first.substring(REPORT_PREFIX.length()).trim();
            return stripped.isEmpty() ? null : stripped;
        }
        if (REPORTS_SEGMENT.equalsIgnoreCase(first) && res.size() >= 2) {
            return res.get(1);
        }
        return null;
    }

    public boolean isTypeUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && TYPES_SEGMENT.equalsIgnoreCase(res.getFirst());
    }

    public String getTypeName() {
        List<String> res = getResourceSegments();
        return isTypeUri() && res.size() >= 2 ? res.get(1) : null;
    }

    public String getViewName() {
        List<String> res = getResourceSegments();
        return isViewUri() && res.size() >= 2 ? res.get(1) : null;
    }

    public String getResourceName() {
        List<String> res = getResourceSegments();
        return isResourceUri() && res.size() >= 2 ? res.get(1) : null;
    }

    public String getResourceTableName() {
        List<String> res = getResourceSegments();
        return isResourceUri() && res.size() >= 3 ? res.get(2) : null;
    }

    public String getEndpointPath() {
        if (!isEndpointUri()) {
            return null;
        }
        List<String> res = getResourceSegments();
        if (res.size() == 1) {
            return "/";
        }
        return "/" + String.join("/", res.subList(1, res.size()));
    }

    public boolean isRestResourceUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && res.getFirst().toLowerCase().startsWith(REST_PREFIX);
    }

    public boolean isProgrammaticUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && res.getFirst().toLowerCase().startsWith(PROG_PREFIX);
    }

    public String getProgrammaticDatasourceId() {
        if (!isProgrammaticUri()) {
            return null;
        }
        return getResourceSegments().getFirst().substring(PROG_PREFIX.length());
    }

    public boolean isFileUri() {
        List<String> res = getResourceSegments();
        return !res.isEmpty() && res.getFirst().toLowerCase().startsWith(FILE_PREFIX);
    }

    public String getFileDatasourceId() {
        if (!isFileUri()) {
            return null;
        }
        return getResourceSegments().getFirst().substring(FILE_PREFIX.length());
    }

    public String getRestDatasourceId() {
        if (!isRestResourceUri()) {
            return null;
        }
        return getResourceSegments().getFirst().substring(REST_PREFIX.length());
    }

    public String getRestRelativePath() {
        if (!isRestResourceUri()) {
            return null;
        }
        List<String> res = getResourceSegments();
        if (res.size() == 1) {
            return "/";
        }
        return "/" + String.join("/", res.subList(1, res.size()));
    }

    public String getDatasourceId() {
        if (isResourceUri()) {
            return getResourceName();
        }
        if (isViewUri()) {
            return VIEWS_SEGMENT;
        }
        List<String> res = getResourceSegments();
        return res.size() >= 2 ? res.getFirst() : null;
    }

    public String getTableName() {
        if (isResourceUri()) {
            return getResourceTableName();
        }
        if (isViewUri()) {
            return getViewName();
        }
        List<String> res = getResourceSegments();
        return res.size() >= 2 ? res.get(1) : null;
    }

    public String getFunctionName() {
        List<String> res = getResourceSegments();
        return res.size() == 1 ? res.getFirst() : null;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(SCHEME).append("://").append(siteId);
        if (!segments.isEmpty()) {
            for (String segment : segments) {
                sb.append('/').append(encodePathSegment(segment));
            }
        }
        if (!queryParams.isEmpty()) {
            sb.append('?');
            boolean first = true;
            for (Map.Entry<String, String> entry : queryParams.entrySet()) {
                if (!first) {
                    sb.append('&');
                }
                first = false;
                sb.append(encodeQueryComponent(entry.getKey()))
                        .append('=')
                        .append(encodeQueryComponent(entry.getValue() == null ? "" : entry.getValue()));
            }
        }
        return sb.toString();
    }

    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("%3A", ":");
    }

    private static String encodeQueryComponent(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private static String decodePathSegment(String rawSegment) {
        // Preserve literal '+' characters in path segments (RFC 3986) instead of treating them as spaces.
        return URLDecoder.decode(rawSegment.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return Collections.emptyMap();
        }
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int idx = pair.indexOf('=');
            if (idx < 0) {
                params.put(URLDecoder.decode(pair, StandardCharsets.UTF_8), "");
            } else {
                String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                params.put(k, v);
            }
        }
        return params;
    }
}
