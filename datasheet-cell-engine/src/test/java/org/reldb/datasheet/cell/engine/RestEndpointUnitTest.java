package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.endpoint.PathTemplateMatcher;
import org.reldb.datasheet.cell.engine.rest.JsonPointerExtractor;
import org.reldb.datasheet.cell.engine.rest.OpenApiImporter;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestEndpointUnitTest {

    @Test
    void pathTemplateMatcherSupportsColonAndBraceParamsAndLiteralScoring() {
        var matchColon = PathTemplateMatcher.match("/quotes/:sku/price", "/quotes/SKU-1001/price");
        assertTrue(matchColon.isPresent());
        assertEquals("SKU-1001", matchColon.get().pathParams().get("sku"));
        assertEquals(2, matchColon.get().literalScore());

        var matchBrace = PathTemplateMatcher.match("/orders/{orgId}/items/{itemId}", "/orders/acme/items/42");
        assertTrue(matchBrace.isPresent());
        assertEquals("acme", matchBrace.get().pathParams().get("orgId"));
        assertEquals("42", matchBrace.get().pathParams().get("itemId"));

        assertTrue(PathTemplateMatcher.match("/quotes/:sku", "/quotes/SKU-1001/extra").isEmpty());
        assertEquals("/quotes/{sku}/price", PathTemplateMatcher.toOpenApiPath("/quotes/:sku/price"));
        assertEquals(List.of("orgId", "itemId"), PathTemplateMatcher.extractParamNames("/orders/:orgId/items/{itemId}"));
    }

    @Test
    void jsonPointerExtractorUnwrapsJsonPathAndSlashPointers() throws Exception {
        JsonNode root = JsonSupport.MAPPER.readTree("""
                {
                  "meta": { "total": 2 },
                  "data": {
                    "items": [
                      { "id": 1, "name": "Alpha" },
                      { "id": 2, "name": "Beta" }
                    ]
                  }
                }
                """);

        JsonNode viaJsonPath = JsonPointerExtractor.extract(root, "$.data.items");
        assertNotNull(viaJsonPath);
        assertTrue(viaJsonPath.isArray());
        assertEquals(2, viaJsonPath.size());

        JsonNode viaSlash = JsonPointerExtractor.extract(root, "/data/items/1/name");
        assertEquals("Beta", viaSlash.asText());

        JsonNode viaDot = JsonPointerExtractor.extract(root, "meta.total");
        assertEquals(2, viaDot.asInt());

        assertEquals(root, JsonPointerExtractor.extract(root, "$"));
    }

    @Test
    void openApiGeneratorAndImporterRoundTrip() {
        List<EndpointDefinition> defs = List.of(
                new EndpointDefinition(
                        "ep-list", "GET", "/catalog/products", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "demo-sqlite", "Products", null, Map.of("limit", 25),
                        "cell-logic", "abc1234", "jvm-inprocess", "List products",
                        null, null, true, true),
                new EndpointDefinition(
                        "ep-create", "POST", "/catalog/products", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "demo-sqlite", "Products", null, Map.of(),
                        "cell-logic", "abc1234", "jvm-inprocess", "Create product",
                        Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string"))),
                        null, true, true),
                new EndpointDefinition(
                        "ep-patch", "PATCH", "/catalog/products/:id", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "demo-sqlite", "Products", null, Map.of(),
                        "cell-logic", "abc1234", "jvm-inprocess", "Patch product",
                        null, null, true, true),
                new EndpointDefinition(
                        "ep-delete", "DELETE", "/catalog/products/:id", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "demo-sqlite", "Products", null, Map.of(),
                        "cell-logic", "abc1234", "jvm-inprocess", "Delete product",
                        null, null, true, true),
                new EndpointDefinition(
                        "ep-disabled", "GET", "/hidden", EndpointDefinition.HandlerKind.SQL,
                        null, "demo-sqlite", null, "SELECT 1", Map.of(),
                        null, null, null, "Disabled",
                        null, null, false, false)
        );

        Map<String, Object> specMap = OpenApiGenerator.generate("cell-alpha", "http://localhost:8080", defs);
        assertEquals("3.1.0", specMap.get("openapi"));

        JsonNode specNode = JsonSupport.MAPPER.valueToTree(specMap);
        assertTrue(specNode.path("paths").has("/catalog/products"));
        assertTrue(specNode.path("paths").has("/catalog/products/{id}"));
        assertFalse(specNode.path("paths").has("/hidden"));

        RestDatasourceConfig imported = OpenApiImporter.fromOpenApi(
                "imported-alpha", null, "NONE", null, null, specNode);
        assertEquals("imported-alpha", imported.id());
        assertEquals("http://localhost:8080/endpoints", imported.baseUrl());
        assertFalse(imported.resources().isEmpty());
        var productRes = imported.resources().stream()
                .filter(r -> r.listPath().equals("/catalog/products"))
                .findFirst()
                .orElseThrow();
        assertEquals("/catalog/products/{id}", productRes.itemPath());
        assertEquals("POST", productRes.createMethod());
        assertEquals("PATCH", productRes.updateMethod());
        assertEquals("DELETE", productRes.deleteMethod());
    }
}
