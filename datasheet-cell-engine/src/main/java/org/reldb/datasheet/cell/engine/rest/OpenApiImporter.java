package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Converts an OpenAPI 3.x JSON specification into a {@link RestDatasourceConfig} with
 * automatically mapped {@link RestResourceMapping}s, query parameters, and column metadata.
 */
public final class OpenApiImporter {

    private OpenApiImporter() {
    }

    public static RestDatasourceConfig fromOpenApi(
            String id,
            String baseUrlOverride,
            String authType,
            String authToken,
            String authHeader,
            JsonNode spec) {
        if (spec == null || !spec.has("paths") || !spec.get("paths").isObject()) {
            throw new IllegalArgumentException("OpenAPI document must contain a 'paths' object");
        }
        String baseUrl = baseUrlOverride;
        if ((baseUrl == null || baseUrl.isBlank()) && spec.has("servers") && spec.get("servers").isArray()
                && !spec.get("servers").isEmpty()) {
            baseUrl = spec.get("servers").get(0).path("url").asText("");
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("baseUrl is required when OpenAPI document has no servers[0].url");
        }

        // Group collection paths (/items) with matching item paths (/items/{id})
        Map<String, ResourceBuilder> grouped = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : spec.get("paths").properties()) {
            String path = entry.getKey();
            JsonNode pathItem = entry.getValue();
            if (!pathItem.isObject()) {
                continue;
            }
            boolean isItemPath = path.contains("{") && path.endsWith("}");
            String collectionPath = isItemPath
                    ? path.substring(0, path.lastIndexOf('/'))
                    : path;
            if (collectionPath.isBlank()) {
                collectionPath = "/";
            }
            ResourceBuilder rb = grouped.computeIfAbsent(collectionPath, ResourceBuilder::new);
            if (isItemPath) {
                rb.itemPath = path;
                int open = path.lastIndexOf('{');
                int close = path.lastIndexOf('}');
                if (open >= 0 && close > open) {
                    rb.pkField = path.substring(open + 1, close);
                }
                if (pathItem.has("patch")) {
                    rb.updateMethod = "PATCH";
                    rb.hasWrite = true;
                } else if (pathItem.has("put")) {
                    rb.updateMethod = "PUT";
                    rb.hasWrite = true;
                }
                if (pathItem.has("delete")) {
                    rb.hasWrite = true;
                }
            } else {
                if (pathItem.has("get")) {
                    extractQueryParams(pathItem.get("get"), rb.queryParams);
                    extractColumnsFromResponse(pathItem.get("get"), spec, rb.columns, rb.pkField);
                }
                if (pathItem.has("post")) {
                    rb.hasWrite = true;
                }
            }
        }

        List<RestResourceMapping> resources = new ArrayList<>();
        for (ResourceBuilder rb : grouped.values()) {
            String name = deriveName(rb.listPath);
            resources.add(new RestResourceMapping(
                    name,
                    rb.listPath,
                    rb.itemPath,
                    rb.pkField,
                    null,
                    null,
                    "POST",
                    rb.updateMethod,
                    "DELETE",
                    rb.queryParams,
                    rb.columns,
                    List.of(),
                    !rb.hasWrite));
        }

        return new RestDatasourceConfig(
                id,
                baseUrl,
                authType,
                authToken,
                authHeader,
                Map.of(),
                resources,
                false);
    }

    private static void extractQueryParams(JsonNode operation, List<RestQueryParamSpec> out) {
        JsonNode params = operation.get("parameters");
        if (params == null || !params.isArray()) {
            return;
        }
        for (JsonNode p : params) {
            if ("query".equalsIgnoreCase(p.path("in").asText())) {
                String name = p.path("name").asText();
                if (!name.isBlank()) {
                    String def = p.path("schema").has("default") ? p.path("schema").get("default").asText() : null;
                    out.add(new RestQueryParamSpec(
                            name,
                            def,
                            p.path("description").asText(null),
                            p.path("required").asBoolean(false)));
                }
            }
        }
    }

    private static void extractColumnsFromResponse(
            JsonNode operation,
            JsonNode spec,
            List<ColumnMetadata> out,
            String pkField) {
        JsonNode schema = operation.path("responses").path("200")
                .path("content").path("application/json").path("schema");
        if (schema.isMissingNode()) {
            return;
        }
        schema = resolveRef(schema, spec);
        if ("array".equals(schema.path("type").asText()) && schema.has("items")) {
            schema = resolveRef(schema.get("items"), spec);
        }
        JsonNode props = schema.get("properties");
        if (props == null || !props.isObject()) {
            return;
        }
        for (Map.Entry<String, JsonNode> f : props.properties()) {
            String colName = f.getKey();
            JsonNode propSchema = resolveRef(f.getValue(), spec);
            DatasheetType dsType = mapJsonSchemaType(propSchema.path("type").asText());
            boolean isPk = colName.equalsIgnoreCase(pkField);
            out.add(new ColumnMetadata(colName, propSchema.path("type").asText("string"), dsType, !isPk, isPk, !isPk, null, null));
        }
    }

    private static JsonNode resolveRef(JsonNode node, JsonNode root) {
        if (node != null && node.has("$ref")) {
            String ref = node.get("$ref").asText();
            if (ref.startsWith("#/")) {
                return JsonPointerExtractor.extract(root, ref.substring(1));
            }
        }
        return node;
    }

    private static DatasheetType mapJsonSchemaType(String jsonType) {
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

    private static final class ResourceBuilder {
        final String listPath;
        String itemPath;
        String pkField = "id";
        String updateMethod = "PATCH";
        boolean hasWrite;
        final List<RestQueryParamSpec> queryParams = new ArrayList<>();
        final List<ColumnMetadata> columns = new ArrayList<>();

        ResourceBuilder(String listPath) {
            this.listPath = listPath;
        }
    }
}
