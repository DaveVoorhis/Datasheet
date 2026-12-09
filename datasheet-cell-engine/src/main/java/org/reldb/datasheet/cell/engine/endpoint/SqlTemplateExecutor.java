package org.reldb.datasheet.cell.engine.endpoint;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes zero-code declarative {@code SQL} endpoints by resolving named parameters
 * ({@code :paramName} or {@code :body.field}) from path params, query params, JSON body,
 * and endpoint defaults into safe JDBC prepared-statement placeholders.
 */
@RequiredArgsConstructor
public class SqlTemplateExecutor {

    private static final Pattern NAMED_PARAM = Pattern.compile("(?<!:):([A-Za-z_][A-Za-z0-9_.]*)");

    private final JdbcDataService jdbcDataService;

    public EndpointResponse execute(EndpointDefinition def, EndpointRequest request) {
        if (def.datasourceId() == null || def.datasourceId().isBlank()) {
            return EndpointResponse.error(500, "SQL endpoint missing datasourceId: " + def.endpointId());
        }
        if (def.sqlTemplate() == null || def.sqlTemplate().isBlank()) {
            return EndpointResponse.error(500, "SQL endpoint missing sqlTemplate: " + def.endpointId());
        }

        StringBuilder compiledSql = new StringBuilder();
        List<Object> boundParams = new ArrayList<>();
        Matcher matcher = NAMED_PARAM.matcher(def.sqlTemplate());
        while (matcher.find()) {
            String paramName = matcher.group(1);
            Object value = resolveParam(paramName, def, request);
            boundParams.add(value);
            matcher.appendReplacement(compiledSql, "?");
        }
        matcher.appendTail(compiledSql);

        String finalSql = compiledSql.toString().trim();
        String upper = finalSql.toUpperCase();
        boolean isQuery = upper.startsWith("SELECT") || upper.startsWith("WITH") || upper.startsWith("PRAGMA");

        try {
            if (isQuery) {
                QueryResult result = jdbcDataService.executeQuery(def.datasourceId(), finalSql, boundParams.toArray());
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("columns", result.getColumns());
                payload.put("rows", result.getRows());
                payload.put("count", result.rowCount());
                return EndpointResponse.ok(payload);
            } else {
                int affected = jdbcDataService.executeUpdate(def.datasourceId(), finalSql, boundParams.toArray());
                int status = "POST".equalsIgnoreCase(request.getMethod()) ? 201 : 200;
                return EndpointResponse.status(status, Map.of("affected", affected));
            }
        } catch (Exception e) {
            return EndpointResponse.error(400, "SQL endpoint execution failed: " + e.getMessage());
        }
    }

    public static List<String> extractNamedParameters(String sqlTemplate) {
        if (sqlTemplate == null || sqlTemplate.isBlank()) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        Matcher matcher = NAMED_PARAM.matcher(sqlTemplate);
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!names.contains(name)) {
                names.add(name);
            }
        }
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
        if (trimmed.matches("-?\\d+")) {
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ignored) {
                return trimmed;
            }
        }
        if (trimmed.matches("-?\\d+\\.\\d+")) {
            try {
                return Double.parseDouble(trimmed);
            } catch (NumberFormatException ignored) {
                return trimmed;
            }
        }
        return raw;
    }
}
