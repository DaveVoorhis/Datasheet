package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.cell.engine.config.EnvPlaceholderResolver;
import org.reldb.datasheet.cell.engine.util.UrlPathSupport;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Converts an OpenAPI 3.x JSON or YAML specification into a {@link RestDatasourceConfig} with
 * automatically mapped {@link RestResourceMapping}s (including envelope auto-detection),
 * query parameters, column metadata, and callable RPC/action {@link RestActionMapping}s
 * with synthesized sample JSON request bodies.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class OpenApiImporter {

    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());
    private static final List<String> HTTP_METHODS = List.of("get", "post", "put", "patch", "delete");
    private static final List<String> COMMON_ENVELOPE_FIELDS = List.of(
            "data", "items", "rows", "results", "records", "values", "entries", "models");

    public record ImportOptions(List<String> includePaths, List<String> includeTags) {
        public ImportOptions {
            includePaths = includePaths == null ? List.of() : List.copyOf(includePaths);
            includeTags = includeTags == null ? List.of() : List.copyOf(includeTags);
        }

        public static ImportOptions all() {
            return new ImportOptions(List.of(), List.of());
        }
    }

    /**
     * Parses an OpenAPI 3.x specification from either JSON or YAML text.
     */
    public static JsonNode parseSpec(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            throw new IllegalArgumentException("OpenAPI specification text must not be blank");
        }
        String trimmed = rawText.trim();
        try {
            if (trimmed.startsWith("{")) {
                return JSON_MAPPER.readTree(trimmed);
            }
            return YAML_MAPPER.readTree(trimmed);
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to parse OpenAPI JSON/YAML: " + e.getMessage(), e);
        }
    }

    /**
     * Fetches an OpenAPI JSON or YAML document from a remote HTTP(S) URL server-side.
     */
    public static JsonNode fetchSpec(String specUrl, String authType, String authToken, String authHeader) {
        if (specUrl == null || specUrl.isBlank()) {
            throw new IllegalArgumentException("specUrl must not be blank");
        }
        URI uri = UrlPathSupport.assertSafeOutboundUrl(specUrl.trim());
        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json, application/yaml, text/yaml, */*")
                    .GET();
            applyOptionalAuth(req, authType, authToken, authHeader);
            HttpResponse<String> response = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("Failed to fetch OpenAPI spec (" + response.statusCode() + "): " + specUrl);
            }
            return parseSpec(response.body());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Failed to fetch OpenAPI spec from " + specUrl + ": " + e.getMessage(), e);
        }
    }

    public static RestDatasourceConfig fromOpenApi(
            String id,
            String baseUrlOverride,
            String authType,
            String authToken,
            String authHeader,
            JsonNode spec) {
        return fromOpenApi(id, baseUrlOverride, authType, authToken, authHeader, spec, ImportOptions.all());
    }

    public static RestDatasourceConfig fromOpenApi(
            String id,
            String baseUrlOverride,
            String authType,
            String authToken,
            String authHeader,
            JsonNode spec,
            ImportOptions options) {
        if (spec == null || !spec.has("paths") || !spec.get("paths").isObject()) {
            throw new IllegalArgumentException("OpenAPI document must contain a 'paths' object");
        }
        String baseUrl = resolveBaseUrl(baseUrlOverride, spec);
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("baseUrl is required when OpenAPI document has no servers[0].url");
        }

        ImportOptions effective = options == null ? ImportOptions.all() : options;
        ParsedSpec parsed = analyzeSpec(spec, effective);

        return new RestDatasourceConfig(
                id,
                baseUrl,
                authType,
                authToken,
                authHeader,
                Map.of(),
                parsed.resources(),
                parsed.operations(),
                false);
    }

    /**
     * Produces a preview summary of an OpenAPI spec (title, baseUrl, tags, discovered resources, and callable operations)
     * without registering a datasource.
     */
    public static Map<String, Object> preview(JsonNode spec, String baseUrlOverride, ImportOptions options) {
        if (spec == null || !spec.has("paths") || !spec.get("paths").isObject()) {
            throw new IllegalArgumentException("OpenAPI document must contain a 'paths' object");
        }
        ParsedSpec parsed = analyzeSpec(spec, options == null ? ImportOptions.all() : options);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("title", spec.path("info").path("title").asText("OpenAPI Service"));
        out.put("version", spec.path("info").path("version").asText(""));
        out.put("baseUrl", resolveBaseUrl(baseUrlOverride, spec));
        out.put("tags", parsed.allTags());
        out.put("resources", parsed.resources());
        out.put("operations", parsed.operations());
        return out;
    }

    private record ParsedSpec(
            List<RestResourceMapping> resources,
            List<RestActionMapping> operations,
            List<String> allTags) {
    }

    private static ParsedSpec analyzeSpec(JsonNode spec, ImportOptions options) {
        Set<String> allTags = new LinkedHashSet<>();
        Map<String, ResourceBuilder> grouped = new LinkedHashMap<>();
        List<RestActionMapping> operations = new ArrayList<>();
        List<SubActionCandidate> subActions = new ArrayList<>();

        for (Map.Entry<String, JsonNode> entry : spec.get("paths").properties()) {
            String path = entry.getKey();
            JsonNode pathItem = entry.getValue();
            if (!pathItem.isObject()) {
                continue;
            }
            for (String httpMethod : HTTP_METHODS) {
                if (pathItem.has(httpMethod)) {
                    collectTags(pathItem.get(httpMethod), allTags);
                }
            }
            if (!matchesPathFilter(path, options.includePaths())) {
                continue;
            }

            List<String> matchingMethods = new ArrayList<>();
            for (String httpMethod : HTTP_METHODS) {
                if (pathItem.has(httpMethod) && matchesTagFilter(pathItem.get(httpMethod), options.includeTags())) {
                    matchingMethods.add(httpMethod);
                }
            }
            if (matchingMethods.isEmpty()) {
                continue;
            }

            // Record every matching operation as a callable REST action
            for (String httpMethod : matchingMethods) {
                JsonNode op = pathItem.get(httpMethod);
                RestActionMapping action = toActionMapping(httpMethod.toUpperCase(Locale.ROOT), path, op, pathItem, spec);
                operations.add(action);
                if (isSubResourceActionPath(path) && !"get".equals(httpMethod)) {
                    subActions.add(new SubActionCandidate(parentCollectionPath(path), action));
                }
            }

            // Group collection/item CRUD resources
            boolean isItemPath = isDirectItemPath(path);
            boolean isSubAction = isSubResourceActionPath(path);
            if (isSubAction) {
                continue;
            }

            String collectionPath = isItemPath
                    ? path.substring(0, path.lastIndexOf('/'))
                    : path;
            if (collectionPath.isBlank()) {
                collectionPath = "/";
            }

            if (isItemPath) {
                ResourceBuilder rb = grouped.computeIfAbsent(collectionPath, ResourceBuilder::new);
                rb.itemPath = path;
                rb.hasItemCrud = true;
                int open = path.lastIndexOf('{');
                int close = path.lastIndexOf('}');
                if (open >= 0 && close > open) {
                    rb.pkField = path.substring(open + 1, close);
                }
                if (matchingMethods.contains("patch")) {
                    rb.updateMethod = "PATCH";
                    rb.hasWrite = true;
                } else if (matchingMethods.contains("put")) {
                    rb.updateMethod = "PUT";
                    rb.hasWrite = true;
                }
                if (matchingMethods.contains("delete")) {
                    rb.hasWrite = true;
                }
            } else {
                boolean hasGet = matchingMethods.contains("get");
                boolean hasPost = matchingMethods.contains("post");
                if (hasGet) {
                    ResourceBuilder rb = grouped.computeIfAbsent(collectionPath, ResourceBuilder::new);
                    rb.hasListGet = true;
                    JsonNode getOp = pathItem.get("get");
                    extractQueryParams(pathItem, spec, rb.queryParams);
                    extractQueryParams(getOp, spec, rb.queryParams);
                    extractResponseSchemaAndEnvelope(getOp, spec, rb);
                    if (hasPost) {
                        rb.hasWrite = true;
                    }
                } else if (hasPost) {
                    // Only attach POST to an existing CRUD resource (e.g. if /items/{id} also exists)
                    ResourceBuilder existing = grouped.get(collectionPath);
                    if (existing != null) {
                        existing.hasWrite = true;
                    }
                }
            }
        }

        // Attach sub-resource imperative actions (e.g. POST /products/{id}/restock) to their parent resource
        for (SubActionCandidate sub : subActions) {
            ResourceBuilder parent = grouped.get(sub.parentCollectionPath());
            if (parent != null) {
                parent.actions.add(sub.action());
            }
        }

        List<RestResourceMapping> resources = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        for (ResourceBuilder rb : grouped.values()) {
            if (!rb.hasListGet && !rb.hasItemCrud) {
                continue;
            }
            String baseName = deriveName(rb.listPath);
            String uniqueName = baseName;
            int suffix = 2;
            while (!usedNames.add(uniqueName.toLowerCase())) {
                uniqueName = baseName + suffix++;
            }
            resources.add(new RestResourceMapping(
                    uniqueName,
                    rb.listPath,
                    rb.itemPath,
                    rb.pkField,
                    rb.itemsPointer,
                    null,
                    "POST",
                    rb.updateMethod,
                    "DELETE",
                    rb.queryParams,
                    rb.columns,
                    rb.actions,
                    !rb.hasWrite));
        }

        return new ParsedSpec(resources, operations, new ArrayList<>(allTags));
    }

    private static RestActionMapping toActionMapping(
            String method, String path, JsonNode operation, JsonNode pathItem, JsonNode spec) {
        String opId = operation.path("operationId").asText("");
        String name = !opId.isBlank()
                ? opId
                : method.toLowerCase(Locale.ROOT) + "_" + path.replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_|_$", "");
        String desc = operation.path("summary").asText("");
        if (desc.isBlank()) {
            desc = operation.path("description").asText("");
        }
        List<RestQueryParamSpec> queryParams = new ArrayList<>();
        extractQueryParams(pathItem, spec, queryParams);
        extractQueryParams(operation, spec, queryParams);
        Object sampleBody = extractSampleRequestBody(operation, spec);
        return new RestActionMapping(name, method, path, desc.isBlank() ? null : desc, queryParams, sampleBody);
    }

    private static void extractQueryParams(JsonNode container, JsonNode spec, List<RestQueryParamSpec> out) {
        if (container == null || container.isMissingNode()) {
            return;
        }
        JsonNode params = container.get("parameters");
        if (params == null || !params.isArray()) {
            return;
        }
        for (JsonNode rawParam : params) {
            JsonNode p = resolveRef(rawParam, spec);
            if (p != null && "query".equalsIgnoreCase(p.path("in").asText())) {
                String name = p.path("name").asText();
                if (!name.isBlank() && out.stream().noneMatch(q -> q.name().equals(name))) {
                    JsonNode schema = resolveRef(p.path("schema"), spec);
                    String def = schema != null && schema.has("default") ? schema.get("default").asText() : null;
                    out.add(new RestQueryParamSpec(
                            name,
                            def,
                            p.path("description").asText(null),
                            p.path("required").asBoolean(false)));
                }
            }
        }
    }

    private static void extractResponseSchemaAndEnvelope(JsonNode operation, JsonNode spec, ResourceBuilder rb) {
        JsonNode responses = operation.path("responses");
        JsonNode okResp = responses.has("200") ? responses.get("200")
                : (responses.has("201") ? responses.get("201") : responses.path("default"));
        JsonNode schema = resolveRef(okResp.path("content").path("application/json").path("schema"), spec);
        if (schema == null || schema.isMissingNode()) {
            return;
        }

        JsonNode itemSchema = resolveItemSchema(schema, spec, rb);
        if (itemSchema == null || itemSchema.isMissingNode()) {
            return;
        }
        Map<String, JsonNode> props = collectObjectProperties(itemSchema, spec, new HashSet<>());
        for (Map.Entry<String, JsonNode> f : props.entrySet()) {
            String colName = f.getKey();
            if (rb.columns.stream().anyMatch(c -> c.name().equalsIgnoreCase(colName))) {
                continue;
            }
            JsonNode propSchema = resolveRef(f.getValue(), spec);
            String jsonType = propSchema.path("type").asText();
            String jsonFormat = propSchema.path("format").asText("");
            DatasheetType dsType = mapJsonSchemaType(jsonType, jsonFormat);
            boolean isPk = colName.equalsIgnoreCase(rb.pkField);
            String nativeType = dsType == DatasheetType.UUID ? "uuid" : propSchema.path("type").asText("string");
            rb.columns.add(new ColumnMetadata(
                    colName, nativeType, dsType, !isPk, isPk, !isPk, null, null));
        }
    }

    private static JsonNode resolveItemSchema(JsonNode schema, JsonNode spec, ResourceBuilder rb) {
        schema = resolveRef(schema, spec);
        if (schema == null || schema.isMissingNode()) {
            return null;
        }
        if ("array".equals(schema.path("type").asText()) && schema.has("items")) {
            return resolveRef(schema.get("items"), spec);
        }
        Map<String, JsonNode> props = collectObjectProperties(schema, spec, new HashSet<>());
        if (props.isEmpty()) {
            if (schema.has("oneOf") && schema.get("oneOf").isArray() && !schema.get("oneOf").isEmpty()) {
                return resolveItemSchema(schema.get("oneOf").get(0), spec, rb);
            }
            if (schema.has("anyOf") && schema.get("anyOf").isArray() && !schema.get("anyOf").isEmpty()) {
                return resolveItemSchema(schema.get("anyOf").get(0), spec, rb);
            }
            return schema;
        }
        String detectedProp = null;
        JsonNode itemSchema = null;
        for (String candidate : COMMON_ENVELOPE_FIELDS) {
            if (props.containsKey(candidate)) {
                JsonNode propNode = resolveRef(props.get(candidate), spec);
                if (propNode != null && "array".equals(propNode.path("type").asText()) && propNode.has("items")) {
                    detectedProp = candidate;
                    itemSchema = resolveRef(propNode.get("items"), spec);
                    break;
                }
            }
        }
        if (detectedProp == null) {
            String soleArrayProp = null;
            JsonNode soleArrayItems = null;
            int arrayCount = 0;
            for (Map.Entry<String, JsonNode> prop : props.entrySet()) {
                JsonNode propNode = resolveRef(prop.getValue(), spec);
                if (propNode != null && "array".equals(propNode.path("type").asText()) && propNode.has("items")) {
                    arrayCount++;
                    soleArrayProp = prop.getKey();
                    soleArrayItems = resolveRef(propNode.get("items"), spec);
                }
            }
            if (arrayCount == 1) {
                detectedProp = soleArrayProp;
                itemSchema = soleArrayItems;
            } else {
                itemSchema = schema;
            }
        }
        if (detectedProp != null) {
            rb.itemsPointer = "$." + detectedProp;
        }
        return itemSchema;
    }

    private static Map<String, JsonNode> collectObjectProperties(JsonNode schema, JsonNode spec, Set<String> seenRefs) {
        Map<String, JsonNode> merged = new LinkedHashMap<>();
        if (schema == null || schema.isMissingNode()) {
            return merged;
        }
        if (schema.has("$ref")) {
            String ref = schema.get("$ref").asText();
            if (!seenRefs.add(ref)) {
                return merged;
            }
            schema = resolveRef(schema, spec);
        }
        if (schema == null || schema.isMissingNode()) {
            return merged;
        }
        if (schema.has("allOf") && schema.get("allOf").isArray()) {
            for (JsonNode sub : schema.get("allOf")) {
                merged.putAll(collectObjectProperties(sub, spec, seenRefs));
            }
        }
        if (schema.has("oneOf") && schema.get("oneOf").isArray() && !schema.get("oneOf").isEmpty()) {
            merged.putAll(collectObjectProperties(schema.get("oneOf").get(0), spec, seenRefs));
        }
        if (schema.has("anyOf") && schema.get("anyOf").isArray() && !schema.get("anyOf").isEmpty()) {
            merged.putAll(collectObjectProperties(schema.get("anyOf").get(0), spec, seenRefs));
        }
        JsonNode props = schema.get("properties");
        if (props != null && props.isObject()) {
            for (Map.Entry<String, JsonNode> entry : props.properties()) {
                merged.put(entry.getKey(), entry.getValue());
            }
        }
        return merged;
    }

    private static Object extractSampleRequestBody(JsonNode operation, JsonNode spec) {
        JsonNode reqBody = resolveRef(operation.path("requestBody"), spec);
        if (reqBody == null || reqBody.isMissingNode()) {
            return null;
        }
        JsonNode media = reqBody.path("content").path("application/json");
        if (media.isMissingNode()) {
            return null;
        }
        if (media.has("example")) {
            return JSON_MAPPER.convertValue(media.get("example"), Object.class);
        }
        JsonNode schema = resolveRef(media.path("schema"), spec);
        if (schema == null || schema.isMissingNode()) {
            return null;
        }
        return synthesizeSample(schema, spec, 0, new HashSet<>());
    }

    private static Object synthesizeSample(JsonNode node, JsonNode spec, int depth, Set<String> seenRefs) {
        if (node == null || node.isMissingNode() || depth > 4) {
            return null;
        }
        if (node.has("$ref")) {
            String ref = node.get("$ref").asText();
            if (!seenRefs.add(ref)) {
                return Map.of();
            }
            JsonNode resolved = resolveRef(node, spec);
            Object result = synthesizeSample(resolved, spec, depth + 1, seenRefs);
            seenRefs.remove(ref);
            return result;
        }
        if (node.has("example")) {
            return JSON_MAPPER.convertValue(node.get("example"), Object.class);
        }
        if (node.has("default")) {
            return JSON_MAPPER.convertValue(node.get("default"), Object.class);
        }
        if (node.has("enum") && node.get("enum").isArray() && !node.get("enum").isEmpty()) {
            return JSON_MAPPER.convertValue(node.get("enum").get(0), Object.class);
        }
        if (node.has("allOf") && node.get("allOf").isArray()) {
            Map<String, Object> merged = new LinkedHashMap<>();
            for (JsonNode sub : node.get("allOf")) {
                Object part = synthesizeSample(sub, spec, depth + 1, seenRefs);
                if (part instanceof Map<?, ?> map) {
                    map.forEach((k, v) -> merged.put(String.valueOf(k), v));
                }
            }
            return merged;
        }
        if (node.has("oneOf") && node.get("oneOf").isArray() && !node.get("oneOf").isEmpty()) {
            return synthesizeSample(node.get("oneOf").get(0), spec, depth + 1, seenRefs);
        }
        if (node.has("anyOf") && node.get("anyOf").isArray() && !node.get("anyOf").isEmpty()) {
            return synthesizeSample(node.get("anyOf").get(0), spec, depth + 1, seenRefs);
        }

        String type = node.path("type").asText("");
        if ("object".equals(type) || node.has("properties")) {
            Map<String, Object> obj = new LinkedHashMap<>();
            JsonNode props = node.get("properties");
            if (props != null && props.isObject()) {
                Set<String> required = new HashSet<>();
                if (node.has("required") && node.get("required").isArray()) {
                    for (JsonNode r : node.get("required")) {
                        required.add(r.asText());
                    }
                }
                int count = 0;
                for (Map.Entry<String, JsonNode> prop : props.properties()) {
                    // Prioritize required properties, cap sample size for very wide schemas (like OpenAI)
                    if (!required.isEmpty() && !required.contains(prop.getKey()) && count >= 6) {
                        continue;
                    }
                    if (count >= 12) {
                        break;
                    }
                    obj.put(prop.getKey(), synthesizeSample(prop.getValue(), spec, depth + 1, seenRefs));
                    count++;
                }
            }
            return obj;
        }
        if ("array".equals(type)) {
            Object item = synthesizeSample(node.path("items"), spec, depth + 1, seenRefs);
            return item == null ? List.of() : List.of(item);
        }
        if ("string".equals(type) && "uuid".equalsIgnoreCase(node.path("format").asText(""))) {
            return "00000000-0000-4000-8000-000000000000";
        }
        return switch (type) {
            case "integer" -> 1;
            case "number" -> 0.5;
            case "boolean" -> false;
            default -> "";
        };
    }

    private static String resolveBaseUrl(String baseUrlOverride, JsonNode spec) {
        if (baseUrlOverride != null && !baseUrlOverride.isBlank()) {
            return baseUrlOverride.trim();
        }
        if (spec.has("servers") && spec.get("servers").isArray() && !spec.get("servers").isEmpty()) {
            return spec.get("servers").get(0).path("url").asText("");
        }
        return "";
    }

    private static void collectTags(JsonNode operation, Set<String> out) {
        JsonNode tags = operation.get("tags");
        if (tags != null && tags.isArray()) {
            for (JsonNode t : tags) {
                String tag = t.asText();
                if (!tag.isBlank()) {
                    out.add(tag);
                }
            }
        }
    }

    private static boolean matchesPathFilter(String path, List<String> includePaths) {
        if (includePaths == null || includePaths.isEmpty()) {
            return true;
        }
        for (String filter : includePaths) {
            if (filter == null || filter.isBlank()) {
                continue;
            }
            String normalized = filter.trim();
            if (path.equals(normalized) || path.startsWith(normalized)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesTagFilter(JsonNode operation, List<String> includeTags) {
        if (includeTags == null || includeTags.isEmpty()) {
            return true;
        }
        JsonNode tags = operation.get("tags");
        if (tags == null || !tags.isArray()) {
            return false;
        }
        for (JsonNode t : tags) {
            String tag = t.asText();
            for (String allowed : includeTags) {
                if (tag.equalsIgnoreCase(allowed)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isDirectItemPath(String path) {
        if (!path.contains("{") || !path.endsWith("}")) {
            return false;
        }
        int lastSlash = path.lastIndexOf('/');
        return lastSlash >= 0 && path.charAt(lastSlash + 1) == '{';
    }

    private static boolean isSubResourceActionPath(String path) {
        return path.contains("{") && !path.endsWith("}");
    }

    private static String parentCollectionPath(String subActionPath) {
        int braceIdx = subActionPath.lastIndexOf("/{");
        return braceIdx > 0 ? subActionPath.substring(0, braceIdx) : "/";
    }

    private static void applyOptionalAuth(HttpRequest.Builder req, String authType, String authToken, String authHeader) {
        if (authToken == null || authToken.isBlank() || authType == null || authType.isBlank()) {
            return;
        }
        String resolved = EnvPlaceholderResolver.resolve(authToken);
        if (resolved == null || resolved.isBlank()) {
            return;
        }
        switch (authType.toUpperCase(Locale.ROOT)) {
            case "BEARER" -> req.setHeader("Authorization", "Bearer " + resolved);
            case "API_KEY" -> req.setHeader(authHeader == null || authHeader.isBlank() ? "X-API-Key" : authHeader, resolved);
            case "BASIC" -> req.setHeader("Authorization", "Basic " +
                    Base64.getEncoder().encodeToString(resolved.getBytes(StandardCharsets.UTF_8)));
            default -> {
                // NONE
            }
        }
    }

    private static JsonNode resolveRef(JsonNode node, JsonNode root) {
        Set<String> seen = new HashSet<>();
        JsonNode current = node;
        while (current != null && current.has("$ref")) {
            String ref = current.get("$ref").asText();
            if (!ref.startsWith("#/") || !seen.add(ref)) {
                break;
            }
            current = JsonPointerExtractor.extract(root, ref.substring(1));
        }
        return current;
    }

    private static DatasheetType mapJsonSchemaType(String jsonType, String jsonFormat) {
        if ("string".equalsIgnoreCase(jsonType) && "uuid".equalsIgnoreCase(jsonFormat)) {
            return DatasheetType.UUID;
        }
        return switch (jsonType == null ? "" : jsonType.toLowerCase()) {
            case "integer" -> DatasheetType.INTEGER;
            case "number" -> DatasheetType.DECIMAL;
            case "boolean" -> DatasheetType.BOOLEAN;
            case "object", "array" -> DatasheetType.JSON;
            default -> DatasheetType.STRING;
        };
    }

    private static String deriveName(String listPath) {
        String cleaned = listPath.replaceAll("^/+|/+$", "");
        if (cleaned.isBlank()) {
            return "Root";
        }
        String[] parts = cleaned.split("/");
        String last = parts[parts.length - 1];
        return Character.toUpperCase(last.charAt(0)) + last.substring(1);
    }

    private record SubActionCandidate(String parentCollectionPath, RestActionMapping action) {
    }

    private static final class ResourceBuilder {
        final String listPath;
        String itemPath;
        String pkField = "id";
        String itemsPointer;
        String updateMethod = "PATCH";
        boolean hasListGet;
        boolean hasItemCrud;
        boolean hasWrite;
        final List<RestQueryParamSpec> queryParams = new ArrayList<>();
        final List<ColumnMetadata> columns = new ArrayList<>();
        final List<RestActionMapping> actions = new ArrayList<>();

        ResourceBuilder(String listPath) {
            this.listPath = listPath;
        }
    }
}
