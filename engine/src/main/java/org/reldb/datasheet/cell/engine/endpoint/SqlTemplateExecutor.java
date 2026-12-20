package org.reldb.datasheet.cell.engine.endpoint;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.api.HttpEtagSupport;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.derived.ViewParameterSupport;
import org.reldb.datasheet.cell.engine.util.SqlReadOnlyGuard;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes zero-code declarative {@code SQL} endpoints by resolving named parameters
 * ({@code :paramName} or {@code :body.field}) from path params, query params, JSON body,
 * and endpoint defaults into safe JDBC prepared-statement placeholders.
 */
@RequiredArgsConstructor
public class SqlTemplateExecutor {

    private final JdbcDataService jdbcDataService;

    public EndpointResponse execute(EndpointDefinition def, EndpointRequest request) {
        if (def.datasourceId() == null || def.datasourceId().isBlank()) {
            return EndpointResponse.error(500, "SQL endpoint missing datasourceId: " + def.endpointId());
        }
        if (def.sqlTemplate() == null || def.sqlTemplate().isBlank()) {
            return EndpointResponse.error(500, "SQL endpoint missing sqlTemplate: " + def.endpointId());
        }

        List<Object> boundParams = new ArrayList<>();
        String finalSql = ViewParameterSupport.scanSql(def.sqlTemplate(), (paramName, _, _) -> {
            boundParams.add(resolveParam(paramName, def, request));
            return "?";
        }, true).trim();

        String keyword = SqlReadOnlyGuard.leadingKeyword(finalSql);
        boolean isGetOrHead = "GET".equalsIgnoreCase(request.getMethod()) || "HEAD".equalsIgnoreCase(request.getMethod());
        if (isGetOrHead) {
            String violation = SqlReadOnlyGuard.checkReadOnly(finalSql);
            if (violation != null) {
                return EndpointResponse.error(403, "GET SQL endpoint must be read-only: " + violation);
            }
        }
        boolean isQuery = "SELECT".equals(keyword) || "WITH".equals(keyword)
                || "VALUES".equals(keyword) || "EXPLAIN".equals(keyword)
                || "SHOW".equals(keyword) || "DESCRIBE".equals(keyword) || "DESC".equals(keyword)
                || ("PRAGMA".equals(keyword) && SqlReadOnlyGuard.isReadOnly(finalSql));
        if ("WITH".equals(keyword) && !SqlReadOnlyGuard.isReadOnly(finalSql)) {
            isQuery = false;
        }

        String txId = request.getTransactionId();
        try {
            if (isQuery) {
                QueryResult result = jdbcDataService.executeQueryWithTx(
                        def.datasourceId(), finalSql, txId, boundParams.toArray());
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("columns", result.getColumns());
                payload.put("rows", result.getRows());
                payload.put("count", result.rowCount());
                if (isGetOrHead) {
                    String etag = HttpEtagSupport.strongEtagForJson(payload);
                    if (HttpEtagSupport.matchesIfNoneMatch(request.getHeaders(), etag)) {
                        return EndpointResponse.notModified(etag).withHeader("Cache-Control", "no-cache");
                    }
                    return EndpointResponse.ok(payload).withEtag(etag).withHeader("Cache-Control", "no-cache");
                }
                return EndpointResponse.ok(payload);
            } else {
                int affected = jdbcDataService.executeUpdateWithTx(
                        def.datasourceId(), finalSql, txId, boundParams.toArray());
                int status = "POST".equalsIgnoreCase(request.getMethod()) ? 201 : 200;
                return EndpointResponse.status(status, Map.of("affected", affected));
            }
        } catch (SecurityException se) {
            return EndpointResponse.error(403, se.getMessage());
        } catch (Exception e) {
            return EndpointResponse.error(400, "SQL endpoint execution failed: " + e.getMessage());
        }
    }

    public static List<String> extractNamedParameters(String sqlTemplate) {
        if (sqlTemplate == null || sqlTemplate.isBlank()) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        ViewParameterSupport.scanSql(sqlTemplate, (name, _, _) -> {
            if (!names.contains(name)) {
                names.add(name);
            }
            return null;
        }, true);
        return names;
    }

    private static Object resolveParam(String paramName, EndpointDefinition def, EndpointRequest request) {
        // 1. Path params
        if (request.getPathParams().containsKey(paramName)) {
            return coerceScalar(request.getPathParams().get(paramName));
        }
        // 2. Query params
        if (request.getQueryParams().containsKey(paramName)) {
            return coerceScalar(request.getQueryParams().get(paramName));
        }
        // 3. JSON body (supports direct key or body.nested.key)
        Map<String, Object> bodyMap = request.bodyAsMap();
        String lookup = paramName.startsWith("body.") ? paramName.substring("body.".length()) : paramName;
        Object fromBody = traverseMap(bodyMap, lookup);
        if (fromBody != null) {
            return fromBody;
        }
        // 4. Endpoint defaultParams
        if (def.defaultParams().containsKey(paramName)) {
            return def.defaultParams().get(paramName);
        }
        return null;
    }

    private static Object traverseMap(Map<String, Object> map, String dottedKey) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        if (map.containsKey(dottedKey)) {
            return map.get(dottedKey);
        }
        String[] parts = dottedKey.split("\\.");
        Object current = map;
        for (String part : parts) {
            if (current instanceof Map<?, ?> m && m.containsKey(part)) {
                current = m.get(part);
            } else {
                return null;
            }
        }
        return current;
    }

    private static Object coerceScalar(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        // Preserve identifiers/codes with leading zeros (e.g., "00123", zip codes).
        if (trimmed.matches("-?(0|[1-9]\\d*)")) {
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ignored) {
                return trimmed;
            }
        }
        if (trimmed.matches("-?(0|[1-9]\\d*)\\.\\d+")) {
            try {
                return Double.parseDouble(trimmed);
            } catch (NumberFormatException ignored) {
                return trimmed;
            }
        }
        return raw;
    }
}
