package org.reldb.datasheet.endpoint;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generates an OpenAPI 3.1.0 specification describing all enabled RESTful endpoints
 * hosted by a Datasheet Cell.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class OpenApiGenerator {

    public static Map<String, Object> generate(
            String cellId,
            String datasheetId,
            String baseUrl,
            List<EndpointDefinition> endpoints) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("openapi", "3.1.0");

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("title", "Datasheet Cell API — " + cellId + " / " + datasheetId);
        info.put("version", "1.0.0");
        info.put("description", "Auto-generated OpenAPI 3.1 specification for RESTful endpoints hosted by Cell '"
                + cellId + "' datasheet '" + datasheetId + "'.");
        doc.put("info", info);

        String normalizedBase = baseUrl != null && baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1)
                : (baseUrl == null ? "" : baseUrl);
        String encodedDs = org.reldb.datasheet.util.UrlPathSupport.encodePathSegment(
                (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim());
        doc.put("servers", List.of(Map.of(
                "url", normalizedBase + "/datasheets/" + encodedDs + "/endpoints",
                "description", "Hosted Cell Endpoints")));

        Map<String, Map<String, Object>> paths = new LinkedHashMap<>();
        for (EndpointDefinition ep : endpoints) {
            if (!ep.isEnabled()) {
                continue;
            }
            String openApiPath = PathTemplateMatcher.toOpenApiPath(ep.pathTemplate());
            Map<String, Object> pathItem = paths.computeIfAbsent(openApiPath, _ -> new LinkedHashMap<>());
            String methodKey = ep.method().toLowerCase();
            if ("*".equals(methodKey)) {
                methodKey = "post";
            }
            pathItem.put(methodKey, buildOperation(ep));
        }
        doc.put("paths", paths);
        return doc;
    }

    private static Map<String, Object> buildOperation(EndpointDefinition ep) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("operationId", ep.endpointId());
        op.put("summary", ep.description() != null && !ep.description().isBlank()
                ? ep.description()
                : ep.method() + " " + ep.pathTemplate());

        List<Map<String, Object>> parameters = new ArrayList<>();
        List<String> pathParams = PathTemplateMatcher.extractParamNames(ep.pathTemplate());
        for (String param : pathParams) {
            parameters.add(Map.of(
                    "name", param,
                    "in", "path",
                    "required", true,
                    "schema", Map.of("type", "string")));
        }

        // Document query parameters inferred from SQL templates or defaultParams
        List<String> queryNames = new ArrayList<>();
        if (ep.handlerKind() == EndpointDefinition.HandlerKind.SQL) {
            for (String p : SqlTemplateExecutor.extractNamedParameters(ep.sqlTemplate())) {
                if (!pathParams.contains(p) && !p.startsWith("body.") && !queryNames.contains(p)) {
                    queryNames.add(p);
                }
            }
        }
        for (String key : ep.defaultParams().keySet()) {
            if (!pathParams.contains(key) && !queryNames.contains(key)) {
                queryNames.add(key);
            }
        }
        for (String q : queryNames) {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "string");
            if (ep.defaultParams().containsKey(q)) {
                schema.put("default", ep.defaultParams().get(q));
            }
            parameters.add(Map.of(
                    "name", q,
                    "in", "query",
                    "required", false,
                    "schema", schema));
        }
        if (!parameters.isEmpty()) {
            op.put("parameters", parameters);
        }

        if ("POST".equalsIgnoreCase(ep.method())
                || "PUT".equalsIgnoreCase(ep.method())
                || "PATCH".equalsIgnoreCase(ep.method())) {
            Map<String, Object> bodySchema = ep.requestSchema() != null
                    ? ep.requestSchema()
                    : Map.of("type", "object");
            op.put("requestBody", Map.of(
                    "required", true,
                    "content", Map.of("application/json", Map.of("schema", bodySchema))));
        }

        Map<String, Object> responses = new LinkedHashMap<>();
        String okCode = "POST".equalsIgnoreCase(ep.method()) ? "201" : "200";
        Map<String, Object> respSchema = ep.responseSchema() != null
                ? ep.responseSchema()
                : Map.of("type", "object");
        responses.put(okCode, Map.of(
                "description", "Successful JSON response",
                "content", Map.of("application/json", Map.of("schema", respSchema))));
        if (!"GET".equalsIgnoreCase(ep.method())) {
            responses.put("422", Map.of("description", "Rejected by attached Cell Logic hook"));
        }
        responses.put("404", Map.of("description", "Resource not found"));
        op.put("responses", responses);

        Map<String, Object> ext = new LinkedHashMap<>();
        ext.put("endpointId", ep.endpointId());
        ext.put("handlerKind", ep.handlerKind().name());
        if (ep.pluginName() != null) ext.put("pluginName", ep.pluginName());
        if (ep.datasourceId() != null) ext.put("datasourceId", ep.datasourceId());
        if (ep.tableName() != null) ext.put("tableName", ep.tableName());
        if (ep.gitRepo() != null) ext.put("gitRepo", ep.gitRepo());
        if (ep.gitCommitHash() != null) ext.put("gitCommitHash", ep.gitCommitHash());
        op.put("x-datasheet", ext);

        return op;
    }
}
