package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.config.EnvPlaceholderResolver;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.endpoint.PathTemplateMatcher;
import org.reldb.datasheet.cell.engine.rest.JsonPointerExtractor;
import org.reldb.datasheet.cell.engine.rest.OpenApiImporter;
import org.reldb.datasheet.cell.engine.rest.RestActionMapping;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;
import org.reldb.datasheet.cell.sdk.DatasheetType;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
                        null, "inventory", "Products", null, Map.of("limit", 25),
                        "cell-logic", "abc1234", "jvm-inprocess", "List products",
                        null, null, true, true),
                new EndpointDefinition(
                        "ep-create", "POST", "/catalog/products", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "inventory", "Products", null, Map.of(),
                        "cell-logic", "abc1234", "jvm-inprocess", "Create product",
                        Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string"))),
                        null, true, true),
                new EndpointDefinition(
                        "ep-patch", "PATCH", "/catalog/products/:id", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "inventory", "Products", null, Map.of(),
                        "cell-logic", "abc1234", "jvm-inprocess", "Patch product",
                        null, null, true, true),
                new EndpointDefinition(
                        "ep-delete", "DELETE", "/catalog/products/:id", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "inventory", "Products", null, Map.of(),
                        "cell-logic", "abc1234", "jvm-inprocess", "Delete product",
                        null, null, true, true),
                new EndpointDefinition(
                        "ep-disabled", "GET", "/hidden", EndpointDefinition.HandlerKind.SQL,
                        null, "inventory", null, "SELECT 1", Map.of(),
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
        assertEquals(4, imported.operations().size());
    }

    @Test
    void openApiImporterParsesYamlDetectsEnvelopesExtractsRpcOperationsAndFilters() {
        String openAiYaml = """
                openapi: 3.1.0
                info:
                  title: OpenAI API
                  version: "2.0"
                servers:
                  - url: https://api.openai.com/v1
                paths:
                  /models:
                    get:
                      operationId: listModels
                      summary: List models
                      tags: [Models]
                      responses:
                        "200":
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  object:
                                    type: string
                                  data:
                                    type: array
                                    items:
                                      type: object
                                      properties:
                                        id:
                                          type: string
                                        owned_by:
                                          type: string
                  /chat/completions:
                    post:
                      operationId: createChatCompletion
                      summary: Create chat completion
                      tags: [Chat]
                      requestBody:
                        content:
                          application/json:
                            schema:
                              type: object
                              required: [model, messages]
                              properties:
                                model:
                                  type: string
                                  default: gpt-4o-mini
                                messages:
                                  type: array
                                  items:
                                    type: object
                                    properties:
                                      role:
                                        type: string
                                        enum: [user, system]
                                      content:
                                        type: string
                      responses:
                        "200":
                          description: OK
                """;

        JsonNode spec = OpenApiImporter.parseSpec(openAiYaml);
        RestDatasourceConfig full = OpenApiImporter.fromOpenApi(
                "openai", null, "BEARER", "${OPENAI_API_KEY}", null, spec);

        assertEquals("https://api.openai.com/v1", full.baseUrl());
        // Only /models is a GET list resource; /chat/completions is an RPC operation
        assertEquals(1, full.resources().size());
        assertEquals("Models", full.resources().getFirst().name());
        assertEquals("$.data", full.resources().getFirst().itemsPointer());
        assertEquals(2, full.resources().getFirst().columns().size());

        assertEquals(2, full.operations().size());
        RestActionMapping chatOp = full.operations().stream()
                .filter(op -> "createChatCompletion".equals(op.name()))
                .findFirst()
                .orElseThrow();
        assertEquals("POST", chatOp.method());
        assertEquals("/chat/completions", chatOp.pathTemplate());
        Map<?, ?> sampleMap = assertInstanceOf(Map.class, chatOp.sampleBody());
        assertEquals("gpt-4o-mini", sampleMap.get("model"));

        // Tag filter keeps only Chat operations
        Map<String, Object> preview = OpenApiImporter.preview(
                spec, null, new OpenApiImporter.ImportOptions(List.of(), List.of("Chat")));
        assertEquals("OpenAI API", preview.get("title"));
        @SuppressWarnings("unchecked")
        List<RestActionMapping> filteredOps = (List<RestActionMapping>) preview.get("operations");
        assertEquals(1, filteredOps.size());
        assertEquals("createChatCompletion", filteredOps.getFirst().name());
    }

    @Test
    void envPlaceholderResolverExpandsSystemPropertiesAndDefaults() {
        String key = "DATASHEET_TEST_TOKEN_98765";
        System.setProperty(key, "secret-xyz");
        try {
            assertEquals("Bearer secret-xyz", EnvPlaceholderResolver.resolve("Bearer ${" + key + "}"));
            assertEquals("fallback-val", EnvPlaceholderResolver.resolve("${DATASHEET_UNSET_KEY:fallback-val}"));
            assertEquals("plain", EnvPlaceholderResolver.resolve("plain"));
            assertThrows(IllegalStateException.class,
                    () -> EnvPlaceholderResolver.resolve("${DATASHEET_UNSET_NO_DEFAULT}"));
        } finally {
            System.clearProperty(key);
        }
    }

    @Test
    void openApiImporterMapsUuidFormatToDatasheetTypeUuid() {
        String yaml = """
                openapi: 3.1.0
                info:
                  title: UUID API
                  version: "1.0"
                servers:
                  - url: https://api.example.com
                paths:
                  /accounts:
                    get:
                      operationId: listAccounts
                      responses:
                        "200":
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: array
                                items:
                                  type: object
                                  properties:
                                    id:
                                      type: string
                                      format: uuid
                                    name:
                                      type: string
                    post:
                      operationId: createAccount
                      requestBody:
                        content:
                          application/json:
                            schema:
                              type: object
                              properties:
                                id:
                                  type: string
                                  format: uuid
                      responses:
                        "201":
                          description: Created
                """;
        JsonNode spec = OpenApiImporter.parseSpec(yaml);
        RestDatasourceConfig cfg = OpenApiImporter.fromOpenApi("uuid-api", null, "NONE", null, null, spec);
        assertEquals(1, cfg.resources().size());
        var idCol = cfg.resources().getFirst().columns().stream()
                .filter(c -> "id".equals(c.name()))
                .findFirst()
                .orElseThrow();
        assertEquals(DatasheetType.UUID, idCol.datasheetType());

        RestActionMapping createOp = cfg.operations().stream()
                .filter(op -> "createAccount".equals(op.name()))
                .findFirst()
                .orElseThrow();
        Map<?, ?> sampleBody = assertInstanceOf(Map.class, createOp.sampleBody());
        assertEquals("00000000-0000-4000-8000-000000000000", sampleBody.get("id"));
    }
}
