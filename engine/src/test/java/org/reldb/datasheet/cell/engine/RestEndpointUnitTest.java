package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.config.EnvPlaceholderResolver;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.endpoint.PathTemplateMatcher;
import org.reldb.datasheet.cell.engine.form.EndpointFormGenerator;
import org.reldb.datasheet.cell.engine.form.FormDefinition;
import org.reldb.datasheet.cell.engine.form.FormWidgetType;
import org.reldb.datasheet.cell.engine.rest.JsonPointerExtractor;
import org.reldb.datasheet.cell.engine.rest.OpenApiImporter;
import org.reldb.datasheet.cell.engine.rest.RestActionMapping;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;
import org.reldb.datasheet.cell.engine.rest.RestQueryParamSpec;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.TableMetadata;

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
                        "code", "abc1234", "jvm-inprocess", "List products",
                        null, null, true, true),
                new EndpointDefinition(
                        "ep-create", "POST", "/catalog/products", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "inventory", "Products", null, Map.of(),
                        "code", "abc1234", "jvm-inprocess", "Create product",
                        Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string"))),
                        null, true, true),
                new EndpointDefinition(
                        "ep-patch", "PATCH", "/catalog/products/:id", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "inventory", "Products", null, Map.of(),
                        "code", "abc1234", "jvm-inprocess", "Patch product",
                        null, null, true, true),
                new EndpointDefinition(
                        "ep-delete", "DELETE", "/catalog/products/:id", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                        null, "inventory", "Products", null, Map.of(),
                        "code", "abc1234", "jvm-inprocess", "Delete product",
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

    @Test
    void openApiImporterExtractsPathParamsTypedQueryParamsAndResolvedSchemas() {
        String yaml = """
                openapi: 3.1.0
                info:
                  title: Orders RPC API
                  version: "1.0"
                servers:
                  - url: https://orders.example.com/v1
                components:
                  schemas:
                    BaseRequest:
                      type: object
                      required: [reason]
                      properties:
                        reason:
                          type: string
                          minLength: 3
                          description: Refund reason
                    RefundRequest:
                      allOf:
                        - $ref: '#/components/schemas/BaseRequest'
                        - type: object
                          properties:
                            amount:
                              type: number
                              minimum: 0.01
                            mode:
                              type: string
                              enum: [FULL, PARTIAL]
                            notify:
                              type: boolean
                              default: true
                paths:
                  /orders/{orderId}/refund:
                    post:
                      operationId: refundOrder
                      summary: Issue refund for order
                      parameters:
                        - name: orderId
                          in: path
                          required: true
                          schema:
                            type: string
                            format: uuid
                        - name: dryRun
                          in: query
                          required: false
                          schema:
                            type: boolean
                            default: false
                        - name: priority
                          in: query
                          schema:
                            type: [string, "null"]
                            enum: [normal, urgent]
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema:
                              $ref: '#/components/schemas/RefundRequest'
                      responses:
                        "200":
                          description: OK
                """;
        JsonNode spec = OpenApiImporter.parseSpec(yaml);
        RestDatasourceConfig cfg = OpenApiImporter.fromOpenApi("orders-api", null, "NONE", null, null, spec);
        RestActionMapping op = cfg.operations().stream()
                .filter(o -> "refundOrder".equals(o.name()))
                .findFirst()
                .orElseThrow();

        assertEquals(1, op.pathParams().size());
        assertEquals("orderId", op.pathParams().getFirst().name());
        assertEquals("string", op.pathParams().getFirst().type());
        assertEquals("uuid", op.pathParams().getFirst().format());
        assertTrue(op.pathParams().getFirst().required());

        assertEquals(2, op.queryParams().size());
        RestQueryParamSpec dryRun = op.queryParams().stream().filter(q -> "dryRun".equals(q.name())).findFirst().orElseThrow();
        assertEquals("boolean", dryRun.type());
        assertEquals("false", dryRun.defaultValue());
        RestQueryParamSpec priority = op.queryParams().stream().filter(q -> "priority".equals(q.name())).findFirst().orElseThrow();
        assertEquals("string", priority.type());
        assertEquals(List.of("normal", "urgent"), priority.enumValues());

        assertNotNull(op.requestSchema());
        @SuppressWarnings("unchecked")
        Map<String, Object> props = (Map<String, Object>) op.requestSchema().get("properties");
        assertTrue(props.containsKey("reason"));
        assertTrue(props.containsKey("amount"));
        assertTrue(props.containsKey("mode"));
        assertTrue(props.containsKey("notify"));
        @SuppressWarnings("unchecked")
        List<String> req = (List<String>) op.requestSchema().get("required");
        assertTrue(req.contains("reason"));
    }

    @Test
    void endpointFormGeneratorCoversHostedAndRestOperationsAndLayouts() {
        // 1. Hosted SQL endpoint with path, query, and :body.* params
        EndpointDefinition sqlEp = new EndpointDefinition(
                "ep-sql-update", "POST", "/items/:id/adjust", EndpointDefinition.HandlerKind.SQL,
                null, "inventory", null,
                "UPDATE Inventory SET stock = :body.delta WHERE id = :id AND status = :status",
                Map.of("status", "Active"), null, null, null, "Adjust stock",
                null, null, true, false);
        var sqlDesc = EndpointFormGenerator.describeHostedEndpoint(sqlEp, null);
        assertEquals("HOSTED", sqlDesc.scope());
        assertEquals("FIELDS", sqlDesc.bodyMode());
        assertEquals(List.of("id"), sqlDesc.pathParams().stream().map(EndpointFormGenerator.FieldSpec::name).toList());
        assertEquals(List.of("status"), sqlDesc.queryParams().stream().map(EndpointFormGenerator.FieldSpec::name).toList());
        assertEquals(List.of("delta"), sqlDesc.bodyFields().stream().map(EndpointFormGenerator.FieldSpec::name).toList());

        // 2. Hosted TABLE_RESOURCE POST uses table columns
        EndpointDefinition tablePost = new EndpointDefinition(
                "ep-inv-post", "POST", "/inventory/items", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                null, "inventory", "Inventory", null, Map.of(), null, null, null, "Create item",
                null, null, true, false);
        TableMetadata meta = new TableMetadata(
                "inventory", "Inventory", "TABLE", List.of("id"),
                List.of(
                        new ColumnMetadata("id", "INTEGER", DatasheetType.INTEGER, false, true, false, null, null, null, true),
                        new ColumnMetadata("sku", "TEXT", DatasheetType.STRING, false, false, true, 64, null),
                        new ColumnMetadata("price", "REAL", DatasheetType.DECIMAL, false, false, true, null, null)),
                List.of());
        var tableDesc = EndpointFormGenerator.describeHostedEndpoint(tablePost, meta);
        assertEquals("FIELDS", tableDesc.bodyMode());
        assertEquals(List.of("sku", "price"), tableDesc.bodyFields().stream().map(EndpointFormGenerator.FieldSpec::name).toList());
        assertTrue(tableDesc.bodyFields().getFirst().required());

        // 3. External REST operation with colliding param names across path/query/body + nested object & array + layouts
        RestDatasourceConfig restCfg = new RestDatasourceConfig(
                "partner", "https://api.example.com", "NONE", null, null, Map.of(), List.of(), List.of(), false);
        RestActionMapping op = new RestActionMapping(
                "updateItem", "PATCH", "/items/{id}", "Update partner item",
                List.of(new RestQueryParamSpec("id", "q-1", "Filter id", false, "string", null, null)),
                Map.of("id", "b-1", "meta", Map.of("source", "ui"), "tags", List.of("a", "b")),
                List.of(new RestQueryParamSpec("id", "p-1", "Path id", true, "string", null, null)),
                Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "id", Map.of("type", "string"),
                                "mode", Map.of("type", "string", "enum", List.of("fast", "safe")),
                                "meta", Map.of("type", "object", "properties", Map.of("source", Map.of("type", "string"))),
                                "tags", Map.of("type", "array", "items", Map.of("type", "string")))),
                null);
        var restDesc = EndpointFormGenerator.describeRestOperation(restCfg, "https://api.example.com", op);
        assertEquals("REST_OPERATION", restDesc.scope());
        assertEquals("id", restDesc.pathParams().getFirst().fieldName());
        assertEquals("query_id", restDesc.queryParams().getFirst().fieldName());
        assertEquals("body_id", restDesc.bodyFields().stream().filter(f -> "id".equals(f.name())).findFirst().orElseThrow().fieldName());
        assertEquals("SELECT", restDesc.bodyFields().stream().filter(f -> "mode".equals(f.name())).findFirst().orElseThrow().widgetType());
        assertEquals("JSON_EDITOR", restDesc.bodyFields().stream().filter(f -> "tags".equals(f.name())).findFirst().orElseThrow().widgetType());
        assertEquals("meta.source", restDesc.bodyFields().stream().filter(f -> "source".equals(f.name())).findFirst().orElseThrow().jsonPath());

        for (String layout : List.of("TABLE_2COL", "COMPACT_2COL", "STACKED_1COL")) {
            FormDefinition form = EndpointFormGenerator.generateForm(restDesc, null, null, layout, Map.of("query_id", "override"));
            assertTrue(form.datasourceId() == null && form.tableName() == null);
            assertTrue(form.properties().containsKey("endpointBinding"));
            var sendBtn = form.cells().stream()
                    .filter(c -> c.widget() != null && c.widget().type() == FormWidgetType.BUTTON
                            && "CALL_ENDPOINT".equals(c.widget().properties().get("action")))
                    .findFirst().orElseThrow().widget();
            assertNotNull(sendBtn.properties().get("endpointCall"));
            assertEquals("override", form.cells().stream()
                    .filter(c -> c.widget() != null && "query_id".equals(c.widget().fieldName()))
                    .findFirst().orElseThrow().widget().defaultValue());
        }
    }
}
