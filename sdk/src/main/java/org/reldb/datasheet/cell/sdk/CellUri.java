package org.reldb.datasheet.cell.sdk;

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
 * Uniform Resource Identifier for addressing data, logic, hosted REST endpoints,
 * and external REST resources across Cells.
 *
 * <p>Examples:</p>
 * <ul>
 *     <li>{@code ds://local-cell/inventory/products} (table resource)</li>
 *     <li>{@code ds://central-cell/PriceGuardPlugin} (logic function resource)</li>
 *     <li>{@code ds://pricing-cell/endpoints/quotes/SKU-1001?qty=10} (hosted REST endpoint)</li>
 *     <li>{@code ds://local-cell/rest:partner/items} (external REST datasource resource)</li>
 * </ul>
 */
@Getter
@EqualsAndHashCode
public final class CellUri {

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

    private final String cellId;
    private final List<String> segments;
    private final Map<String, String> queryParams;

    private CellUri(String cellId, List<String> segments, Map<String, String> queryParams) {
        if (cellId == null || cellId.isBlank()) {
            throw new IllegalArgumentException("Cell ID must not be blank");
        }
        this.cellId = cellId;
        this.segments = List.copyOf(segments);
        this.queryParams = queryParams == null || queryParams.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(queryParams));
    }

    public static CellUri parse(String raw) {
        Objects.requireNonNull(raw, "URI string must not be null");
        URI uri = URI.create(raw.trim());
        if (!SCHEME.equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("Expected 'ds://' scheme, got: " + raw);
        }
        String cellId = uri.getHost();
        if (cellId == null || cellId.isBlank()) {
            // Fall back to authority for ids containing characters not allowed in RFC host
            cellId = uri.getAuthority();
        }
        if (cellId == null || cellId.isBlank()) {
            throw new IllegalArgumentException("Missing Cell ID in URI: " + raw);
        }
        String rawPath = uri.getRawPath();
        List<String> segments = (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath))
                ? List.of()
                : Arrays.stream(rawPath.split("/"))
                        .filter(s -> !s.isEmpty())
                        .map(CellUri::decodePathSegment)
                        .toList();
        return new CellUri(cellId, segments, parseQuery(uri.getRawQuery()));
    }

    public static CellUri forDatasheet(String cellId, String datasheetId) {
        if (datasheetId == null || datasheetId.isBlank()) {
            throw new IllegalArgumentException("Datasheet ID must not be blank");
        }
        return new CellUri(cellId, List.of(DATASHEETS_SEGMENT, datasheetId.trim()), Collections.emptyMap());
    }

    public static CellUri forDatasheetTable(
            String cellId,
            String datasheetId,
            String datasourceId,
            String tableName) {
        if (datasheetId == null || datasheetId.isBlank()) {
            throw new IllegalArgumentException("Datasheet ID must not be blank");
        }
        if (datasourceId == null || datasourceId.isBlank()) {
            throw new IllegalArgumentException("Datasource ID must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        return new CellUri(
                cellId,
                List.of(DATASHEETS_SEGMENT, datasheetId.trim(), datasourceId.trim(), tableName.trim()),
                Collections.emptyMap());
    }

    public static CellUri forViews(String cellId) {
        return new CellUri(cellId, List.of(VIEWS_SEGMENT), Collections.emptyMap());
    }

    public static CellUri forView(String cellId, String viewName) {
        return forView(cellId, viewName, Collections.emptyMap());
    }

    public static CellUri forView(String cellId, String viewName, Map<String, String> queryParams) {
        if (viewName == null || viewName.isBlank()) {
            throw new IllegalArgumentException("View name must not be blank");
        }
        return new CellUri(cellId, List.of(VIEWS_SEGMENT, viewName.trim()), queryParams);
    }

    public static CellUri forDatasheetView(String cellId, String datasheetId, String viewName) {
        return forDatasheetTable(cellId, datasheetId, VIEWS_SEGMENT, viewName);
    }

    public static CellUri forUpdates(String cellId) {
        return new CellUri(cellId, List.of(UPDATES_SEGMENT), Collections.emptyMap());
    }

    public static CellUri forUpdate(String cellId, String updateId) {
        return forUpdate(cellId, updateId, Collections.emptyMap());
    }

    public static CellUri forUpdate(String cellId, String updateId, Map<String, String> queryParams) {
        if (updateId == null || updateId.isBlank()) {
            throw new IllegalArgumentException("Update ID must not be blank");
        }
        return new CellUri(cellId, List.of(UPDATES_SEGMENT, updateId.trim()), queryParams);
    }

    public static CellUri forTable(String cellId, String datasourceId, String tableName) {
        return new CellUri(cellId, List.of(datasourceId, tableName), Collections.emptyMap());
    }

    public static CellUri forFunction(String cellId, String functionName) {
        return new CellUri(cellId, List.of(functionName), Collections.emptyMap());
    }

    public static CellUri forResource(String cellId, String resourceName) {
        return forResource(cellId, resourceName, Collections.emptyMap());
    }

    public static CellUri forResource(String cellId, String resourceName, Map<String, String> queryParams) {
        if (resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("Resource name must not be blank");
        }
        return new CellUri(cellId, List.of(RESOURCES_SEGMENT, resourceName.trim()), queryParams);
    }

    public static CellUri forResourceTable(String cellId, String resourceName, String tableName) {
        return forResourceTable(cellId, resourceName, tableName, Collections.emptyMap());
    }

    public static CellUri forResourceTable(
            String cellId,
            String resourceName,
            String tableName,
            Map<String, String> queryParams) {
        if (resourceName == null || resourceName.isBlank()) {
            throw new IllegalArgumentException("Resource name must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        return new CellUri(cellId, List.of(RESOURCES_SEGMENT, resourceName.trim(), tableName.trim()), queryParams);
    }

    public static CellUri forEndpoint(String cellId, String endpointPath) {
        return forEndpoint(cellId, endpointPath, Collections.emptyMap());
    }

    public static CellUri forEndpoint(String cellId, String endpointPath, Map<String, String> queryParams) {
        List<String> segs = new ArrayList<>();
        segs.add(ENDPOINTS_SEGMENT);
        if (endpointPath != null && !endpointPath.isBlank()) {
            Arrays.stream(endpointPath.split("/")).filter(s -> !s.isEmpty()).forEach(segs::add);
        }
        return new CellUri(cellId, segs, queryParams);
    }

    public static CellUri forRestResource(String cellId, String restDatasourceId, String resourcePath) {
        List<String> segs = new ArrayList<>();
        String normalizedId = restDatasourceId.toLowerCase().startsWith(REST_PREFIX)
                ? restDatasourceId
                : REST_PREFIX + restDatasourceId;
        segs.add(normalizedId);
        if (resourcePath != null && !resourcePath.isBlank()) {
            Arrays.stream(resourcePath.split("/")).filter(s -> !s.isEmpty()).forEach(segs::add);
        }
        return new CellUri(cellId, segs, Collections.emptyMap());
    }

    public static CellUri forProgrammaticTable(String cellId, String progDatasourceId, String tableName) {
        if (progDatasourceId == null || progDatasourceId.isBlank()) {
            throw new IllegalArgumentException("Programmatic datasource ID must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        String normalizedId = progDatasourceId.toLowerCase().startsWith(PROG_PREFIX)
                ? progDatasourceId
                : PROG_PREFIX + progDatasourceId;
        return new CellUri(cellId, List.of(normalizedId, tableName.trim()), Collections.emptyMap());
    }

    public static CellUri forFileTable(String cellId, String fileDatasourceId, String tableName) {
        if (fileDatasourceId == null || fileDatasourceId.isBlank()) {
            throw new IllegalArgumentException("File datasource ID must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        String normalizedId = fileDatasourceId.toLowerCase().startsWith(FILE_PREFIX)
                ? fileDatasourceId
                : FILE_PREFIX + fileDatasourceId;
        return new CellUri(cellId, List.of(normalizedId, tableName.trim()), Collections.emptyMap());
    }

    public static CellUri forType(String cellId, String typeName) {
        if (typeName == null || typeName.isBlank()) {
            throw new IllegalArgumentException("Type name must not be blank");
        }
        return new CellUri(cellId, List.of(TYPES_SEGMENT, typeName.trim().toUpperCase()), Collections.emptyMap());
    }

    public static CellUri forForms(String cellId) {
        return new CellUri(cellId, List.of(FORMS_SEGMENT), Collections.emptyMap());
    }

    public static CellUri forForm(String cellId, String formId) {
        if (formId == null || formId.isBlank()) {
            throw new IllegalArgumentException("Form ID must not be blank");
        }
        return new CellUri(cellId, List.of(FORMS_SEGMENT, formId.trim()), Collections.emptyMap());
    }

    public static CellUri forApplications(String cellId) {
        return new CellUri(cellId, List.of(APPLICATIONS_SEGMENT), Collections.emptyMap());
    }

    public static CellUri forApp(String cellId, String appId) {
        return forApp(cellId, appId, Collections.emptyMap());
    }

    public static CellUri forApp(String cellId, String appId, Map<String, String> queryParams) {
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
        return new CellUri(cellId, List.of(APPS_SEGMENT, trimmed), queryParams);
    }

    public static CellUri forReports(String cellId) {
        return new CellUri(cellId, List.of(REPORTS_SEGMENT), Collections.emptyMap());
    }

    public static CellUri forReport(String cellId, String reportId) {
        return forReport(cellId, reportId, Collections.emptyMap());
    }

    public static CellUri forReport(String cellId, String reportId, Map<String, String> queryParams) {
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
        return new CellUri(cellId, List.of(REPORTS_SEGMENT, trimmed), queryParams);
    }

    public boolean isEndpointUri() {
        return !segments.isEmpty() && ENDPOINTS_SEGMENT.equalsIgnoreCase(segments.getFirst());
    }

    public boolean isResourceUri() {
        return !segments.isEmpty() && RESOURCES_SEGMENT.equalsIgnoreCase(segments.getFirst());
    }

    public boolean isDatasheetUri() {
        return !segments.isEmpty() && DATASHEETS_SEGMENT.equalsIgnoreCase(segments.getFirst());
    }

    public boolean isViewUri() {
        return !segments.isEmpty() && VIEWS_SEGMENT.equalsIgnoreCase(segments.getFirst());
    }

    public boolean isUpdateUri() {
        return !segments.isEmpty() && UPDATES_SEGMENT.equalsIgnoreCase(segments.getFirst());
    }

    public String getUpdateId() {
        return isUpdateUri() && segments.size() >= 2 ? segments.get(1) : null;
    }

    public boolean isFormUri() {
        return !segments.isEmpty() && FORMS_SEGMENT.equalsIgnoreCase(segments.getFirst());
    }

    public String getFormId() {
        return isFormUri() && segments.size() >= 2 ? segments.get(1) : null;
    }

    public boolean isAppUri() {
        if (segments.isEmpty()) {
            return false;
        }
        String first = segments.getFirst();
        return APPS_SEGMENT.equalsIgnoreCase(first)
                || APPLICATIONS_SEGMENT.equalsIgnoreCase(first)
                || first.toLowerCase().startsWith(APP_PREFIX);
    }

    public String getAppId() {
        if (segments.isEmpty()) {
            return null;
        }
        String first = segments.getFirst();
        if (first.toLowerCase().startsWith(APP_PREFIX)) {
            String stripped = first.substring(APP_PREFIX.length()).trim();
            return stripped.isEmpty() ? null : stripped;
        }
        if ((APPS_SEGMENT.equalsIgnoreCase(first) || APPLICATIONS_SEGMENT.equalsIgnoreCase(first))
                && segments.size() >= 2) {
            return segments.get(1);
        }
        return null;
    }

    public boolean isReportUri() {
        if (segments.isEmpty()) {
            return false;
        }
        String first = segments.getFirst();
        return REPORTS_SEGMENT.equalsIgnoreCase(first)
                || first.toLowerCase().startsWith(REPORT_PREFIX);
    }

    public String getReportId() {
        if (segments.isEmpty()) {
            return null;
        }
        String first = segments.getFirst();
        if (first.toLowerCase().startsWith(REPORT_PREFIX)) {
            String stripped = first.substring(REPORT_PREFIX.length()).trim();
            return stripped.isEmpty() ? null : stripped;
        }
        if (REPORTS_SEGMENT.equalsIgnoreCase(first) && segments.size() >= 2) {
            return segments.get(1);
        }
        return null;
    }

    public boolean isTypeUri() {
        return !segments.isEmpty() && TYPES_SEGMENT.equalsIgnoreCase(segments.getFirst());
    }

    public String getTypeName() {
        return isTypeUri() && segments.size() >= 2 ? segments.get(1) : null;
    }

    public String getViewName() {
        return isViewUri() && segments.size() >= 2 ? segments.get(1) : null;
    }

    public String getDatasheetId() {
        return isDatasheetUri() && segments.size() >= 2 ? segments.get(1) : null;
    }

    public String getResourceName() {
        return isResourceUri() && segments.size() >= 2 ? segments.get(1) : null;
    }

    public String getResourceTableName() {
        return isResourceUri() && segments.size() >= 3 ? segments.get(2) : null;
    }

    public String getEndpointPath() {
        if (!isEndpointUri()) {
            return null;
        }
        if (segments.size() == 1) {
            return "/";
        }
        return "/" + String.join("/", segments.subList(1, segments.size()));
    }

    public boolean isRestResourceUri() {
        return !segments.isEmpty() && segments.getFirst().toLowerCase().startsWith(REST_PREFIX);
    }

    public boolean isProgrammaticUri() {
        return !segments.isEmpty() && segments.getFirst().toLowerCase().startsWith(PROG_PREFIX);
    }

    public String getProgrammaticDatasourceId() {
        if (!isProgrammaticUri()) {
            return null;
        }
        return segments.getFirst().substring(PROG_PREFIX.length());
    }

    public boolean isFileUri() {
        return !segments.isEmpty() && segments.getFirst().toLowerCase().startsWith(FILE_PREFIX);
    }

    public String getFileDatasourceId() {
        if (!isFileUri()) {
            return null;
        }
        return segments.getFirst().substring(FILE_PREFIX.length());
    }

    public String getRestDatasourceId() {
        if (!isRestResourceUri()) {
            return null;
        }
        return segments.getFirst().substring(REST_PREFIX.length());
    }

    public String getRestRelativePath() {
        if (!isRestResourceUri()) {
            return null;
        }
        if (segments.size() == 1) {
            return "/";
        }
        return "/" + String.join("/", segments.subList(1, segments.size()));
    }

    public String getDatasourceId() {
        if (isResourceUri()) {
            return getResourceName();
        }
        if (isDatasheetUri()) {
            return segments.size() >= 4 ? segments.get(2) : null;
        }
        if (isViewUri()) {
            return VIEWS_SEGMENT;
        }
        return segments.size() >= 2 ? segments.getFirst() : null;
    }

    public String getTableName() {
        if (isResourceUri()) {
            return getResourceTableName();
        }
        if (isDatasheetUri()) {
            return segments.size() >= 4 ? segments.get(3) : null;
        }
        if (isViewUri()) {
            return getViewName();
        }
        return segments.size() >= 2 ? segments.get(1) : null;
    }

    public String getFunctionName() {
        return segments.size() == 1 ? segments.getFirst() : null;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(SCHEME).append("://").append(cellId);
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
