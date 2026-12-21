package org.reldb.datasheet.sdk;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SdkTypesTest {

    @Test
    void cellValueConversions() {
        assertEquals(42, CellValue.of(42L).asInt());
        assertEquals(17, CellValue.of(" 17 ").asInt());
        assertThrows(IllegalStateException.class, () -> CellValue.empty().asInt());

        BigDecimal exact = new BigDecimal("19.99");
        assertEquals(exact, CellValue.of(exact).asDecimal());
        assertEquals(BigDecimal.valueOf(12.5), CellValue.of(12.5).asDecimal());
        assertEquals(new BigDecimal("3.14"), CellValue.of("3.14").asDecimal());
        assertThrows(IllegalStateException.class, () -> CellValue.empty().asDecimal());

        assertTrue(CellValue.of(true).asBoolean());
        assertTrue(CellValue.of("true").asBoolean());
        assertFalse(CellValue.empty().asBoolean());
    }

    @Test
    void actionResponseModifyWithReason() {
        ActionResponse resp = ActionResponse.modify(99.5, "Clamped to minimum margin");
        assertTrue(resp.isModified());
        assertTrue(resp.isApproved());
        assertFalse(resp.isRejected());
        assertEquals(99.5, resp.getModifiedValue());
        assertEquals("Clamped to minimum margin", resp.getReason());
    }

    @Test
    void endpointRequestAndResponseHelpers() {
        EndpointRequest req = EndpointRequest.builder()
                .method("POST")
                .path("/quotes/SKU-1")
                .pathTemplate("/quotes/{sku}")
                .queryParams(Map.of("currency", "EUR"))
                .headers(Map.of("X-Request-Id", "req-123"))
                .rawBody("{\"qty\":2}")
                .body(Map.of("qty", 2))
                .build();

        assertEquals(Map.of("X-Request-Id", "req-123"), req.getHeaders());
        assertEquals("{\"qty\":2}", req.getRawBody());
        assertEquals("EUR", req.queryParam("currency", "USD"));
        assertEquals("USD", req.queryParam("missing", "USD"));
        assertEquals("req-123", req.header("x-request-id"));
        assertNull(req.header("X-Missing"));

        EndpointResponse noContent = EndpointResponse.noContent();
        assertEquals(204, noContent.getStatusCode());
        assertTrue(noContent.isSuccess());
        assertNull(noContent.getBody());

        EndpointResponse error = EndpointResponse.error(400, "Bad input");
        assertFalse(error.isSuccess());

        EndpointResponse withEtag = EndpointResponse.ok(Map.of("ok", true)).withEtag("\"abc123\"");
        assertEquals("\"abc123\"", withEtag.getEtag());
        assertEquals("\"abc123\"", withEtag.header("etag"));
        assertFalse(withEtag.isNotModified());

        EndpointResponse notMod = EndpointResponse.notModified("\"abc123\"");
        assertEquals(304, notMod.getStatusCode());
        assertTrue(notMod.isNotModified());
        assertEquals("\"abc123\"", notMod.getEtag());
        assertNull(notMod.getBody());

        EndpointResponse precond = EndpointResponse.preconditionFailed("Stale ETag");
        assertEquals(412, precond.getStatusCode());
        assertFalse(precond.isSuccess());

        CellResponse crPlain = CellResponse.ok(Map.of("v", 1));
        assertNull(crPlain.headers());
        assertNull(crPlain.etag());

        CellResponse crHeaders = crPlain.withHeaders(Map.of("ETag", "\"tag-1\"", "X-Custom", "yes"));
        assertEquals("\"tag-1\"", crHeaders.etag());
        assertEquals("yes", crHeaders.header("x-custom"));

        CellResponse crNotMod = CellResponse.notModified("\"tag-1\"");
        assertEquals(304, crNotMod.statusCode());
        assertTrue(crNotMod.success());
        assertNull(crNotMod.body());
        assertEquals("\"tag-1\"", crNotMod.etag());
    }

    @Test
    void cellResponseJacksonRoundTripAndBackwardCompat() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        CellResponse legacy = new CellResponse(200, true, Map.of("k", "v"), null);
        String legacyJson = mapper.writeValueAsString(legacy);
        assertFalse(legacyJson.contains("headers"));
        CellResponse decodedLegacy = mapper.readValue(legacyJson, CellResponse.class);
        assertEquals(200, decodedLegacy.statusCode());
        assertNull(decodedLegacy.headers());

        CellResponse withHeaders = new CellResponse(304, true, null, null, Map.of("ETag", "\"xyz\""));
        String headersJson = mapper.writeValueAsString(withHeaders);
        assertTrue(headersJson.contains("\"headers\""));
        CellResponse decodedHeaders = mapper.readValue(headersJson, CellResponse.class);
        assertEquals(304, decodedHeaders.statusCode());
        assertEquals("\"xyz\"", decodedHeaders.etag());
    }

    @Test
    void cellContextAndPluginLifecycleDefaults() {
        CellContext stubContext = new CellContext() {
            private String txId;

            @Override
            public String getCellId() {
                return "test-cell";
            }

            @Override
            public QueryResult executeQuery(String sql, Object... params) {
                return QueryResult.empty();
            }

            @Override
            public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
                return QueryResult.empty();
            }

            @Override
            public TableMetadata getTableMetadata(String tableName) {
                return getTableMetadata("default", tableName);
            }

            @Override
            public TableMetadata getTableMetadata(String datasourceId, String tableName) {
                return new TableMetadata(datasourceId, tableName, "TABLE",
                        List.of(), List.of(), List.of());
            }

            @Override
            public CellResponse callRemoteCell(String cellUri, String function, Object payload) {
                return CellResponse.ok(Map.of("uri", cellUri, "fn", function));
            }

            @Override
            public CellResponse callEndpoint(String method, String cellUri, Map<String, String> queryParams, Object payload) {
                return CellResponse.ok(Map.of("method", method, "uri", cellUri, "query", queryParams));
            }

            @Override
            public void joinTransaction(String txId) {
                this.txId = txId;
            }

            @Override
            public Optional<String> getActiveTransactionId() {
                return Optional.ofNullable(txId);
            }
        };

        assertEquals("products", stubContext.getTableMetadata("products").tableName());
        assertTrue(stubContext.getActiveTransactionId().isEmpty());
        stubContext.joinTransaction("tx-1");
        assertEquals(Optional.of("tx-1"), stubContext.getActiveTransactionId());

        CellResponse postResp = stubContext.callEndpoint("POST", "ds://test-cell/endpoints/items", Map.of("x", 1));
        assertTrue(postResp.success());
        CellResponse getResp = stubContext.getEndpoint("ds://test-cell/endpoints/items", Map.of("q", "a"));
        assertTrue(getResp.success());

        CellPlugin plugin = new CellPlugin() {
            @Override
            public void onAttach(CellContext context) {
                assertEquals("test-cell", context.getCellId());
            }

            @Override
            public ActionResponse handleTrigger(TriggerEvent event) {
                return ActionResponse.approve();
            }
        };
        plugin.onAttach(stubContext);
        assertTrue(plugin.handleTrigger(TriggerEvent.builder().tableName("products").build()).isApproved());
        plugin.onDetach();
    }

    @Test
    void datasourceRequestResponseAndPluginDefaults() {
        DatasourceRequest req = DatasourceRequest.builder()
                .operation(DatasourceRequest.Operation.LIST_ROWS)
                .datasourceId("prog:rates")
                .tableName("ExchangeRates")
                .queryParams(Map.of("base", "USD"))
                .config(Map.of("precision", 4))
                .limit(25)
                .offset(0)
                .build();
        assertEquals(DatasourceRequest.Operation.LIST_ROWS, req.getOperation());
        assertEquals("USD", req.queryParam("base"));
        assertEquals("USD", req.queryParam("base", "EUR"));
        assertEquals("EUR", req.queryParam("missing", "EUR"));
        assertEquals(4, req.configValue("precision"));
        assertEquals("4", req.configString("precision", "2"));

        DatasourceResponse created = DatasourceResponse.createdRow(Map.of("id", 1));
        assertEquals(201, created.getStatusCode());
        assertEquals(1, created.getAffected());
        assertEquals(1, created.getRow().get("id"));

        DatasourceResponse tablesResp = DatasourceResponse.tables(List.of("ExchangeRates"), true, false);
        assertTrue(tablesResp.isSuccess());
        assertEquals(Boolean.TRUE, tablesResp.getReadOnly());
        assertEquals(Boolean.FALSE, tablesResp.getSupportsQuery());
        assertEquals(List.of("ExchangeRates"), tablesResp.getTables());

        DatasourceResponse roResp = DatasourceResponse.readOnly("Read-only datasource");
        assertFalse(roResp.isSuccess());
        assertEquals(403, roResp.getStatusCode());

        DatasourcePlugin plugin = new DatasourcePlugin() {
            @Override
            public void onAttach(CellContext context) {
            }

            @Override
            public DatasourceResponse handleDatasource(DatasourceRequest request) {
                return DatasourceResponse.tables(List.of("Items"), isReadOnly(), supportsQuery());
            }
        };
        assertFalse(plugin.isReadOnly());
        assertFalse(plugin.supportsQuery());
        assertTrue(plugin.handleTrigger(TriggerEvent.builder().tableName("Items").build()).isApproved());
        assertEquals(List.of("Items"), plugin.handleDatasource(req).getTables());
    }

    @Test
    void datasheetTypeRequestConfigHelpers() {
        DatasheetTypeRequest req = DatasheetTypeRequest.builder()
                .operation(DatasheetTypeRequest.Operation.VALIDATE)
                .typeName("SKU")
                .config(Map.of("prefix", "AB", "minLen", 4, "maxLen", "12", "badNum", "oops"))
                .build();
        assertEquals("AB", req.configString("prefix", "ZZ"));
        assertEquals("ZZ", req.configString("missing", "ZZ"));
        assertEquals(4, req.configInt("minLen", 0));
        assertEquals(12, req.configInt("maxLen", 0));
        assertEquals(7, req.configInt("badNum", 7));
        assertEquals(9, req.configInt("missing", 9));
    }
}
