package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.sdk.http.RestCellContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

/**
 * Integration tests covering:
 * <ul>
 *     <li>Programmatic datasources ({@code prog:<id>}): read-only vs update-able, config overrides,
 *         hooks ({@code 422 REJECTED}), SQL/query execution, Git-compiled {@code DatasourcePlugin},
 *         Views, {@code ds://} resource sharing, {@link RestCellContext}, Datasheet save/restart
 *         persistence, rename + {@code 410 Gone} advisory, and MCP tool lifecycle.</li>
 *     <li>Extended multi-table FK demo schema ({@code Inventory}, {@code Locations}, {@code Suppliers},
 *         {@code StockLevels}, {@code Orders}, {@code OrderItems}): introspection, FK lookups,
 *         {@code RESTRICT}, {@code SET NULL}, and {@code CASCADE} semantics.</li>
 * </ul>
 */
class ProgrammaticDatasourceIntegrationTest {

    private static final String GIT_COUNTER_PLUGIN_SOURCE = """
            package org.reldb.datasheet.dynamic;

            import org.reldb.datasheet.sdk.CellContext;
            import org.reldb.datasheet.sdk.ColumnMetadata;
            import org.reldb.datasheet.sdk.DatasheetType;
            import org.reldb.datasheet.sdk.DatasourcePlugin;
            import org.reldb.datasheet.sdk.DatasourceRequest;
            import org.reldb.datasheet.sdk.DatasourceResponse;
            import org.reldb.datasheet.sdk.QueryResult;
            import org.reldb.datasheet.sdk.TableMetadata;

            import java.util.LinkedHashMap;
            import java.util.List;
            import java.util.Map;
            import java.util.concurrent.ConcurrentHashMap;

            public class GitCounterDatasourcePlugin implements DatasourcePlugin {

                private final Map<String, Long> counters = new ConcurrentHashMap<>();

                @Override
                public String getName() {
                    return "GitCounterDatasourcePlugin";
                }

                @Override
                public boolean isReadOnly() {
                    return false;
                }

                @Override
                public void onAttach(CellContext context) {
                }

                @Override
                public DatasourceResponse handleDatasource(DatasourceRequest request) {
                    counters.putIfAbsent("alpha", request.getConfig() != null && request.getConfig().get("initial") instanceof Number n ? n.longValue() : 10L);
                    String table = request.getTableName();
                    return switch (request.getOperation()) {
                        case LIST_TABLES -> DatasourceResponse.tables(List.of("Counters"), false, false);
                        case INSPECT_TABLE -> {
                            TableMetadata meta = new TableMetadata(
                                    request.getDatasourceId() != null ? request.getDatasourceId() : "prog:git-counter",
                                    "Counters",
                                    "PROGRAMMATIC_VIRTUAL",
                                    List.of("name"),
                                    List.of(
                                            new ColumnMetadata("name", "STRING", DatasheetType.STRING, false, true, false, 64, null),
                                            new ColumnMetadata("count", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0")),
                                    List.of(),
                                    false);
                            yield DatasourceResponse.schema(meta, false);
                        }
                        case LIST_ROWS -> {
                            List<Map<String, Object>> rows = counters.entrySet().stream()
                                    .sorted(Map.Entry.comparingByKey())
                                    .map(e -> {
                                        Map<String, Object> r = new LinkedHashMap<>();
                                        r.put("name", e.getKey());
                                        r.put("count", e.getValue());
                                        return r;
                                    })
                                    .toList();
                            yield DatasourceResponse.rows(new QueryResult(List.of("name", "count"), rows));
                        }
                        case GET_ROW -> {
                            String pk = request.getPrimaryKey();
                            if (!counters.containsKey(pk)) {
                                yield DatasourceResponse.notFound("Unknown counter: " + pk);
                            }
                            yield DatasourceResponse.row(Map.of("name", pk, "count", counters.get(pk)));
                        }
                        case INSERT_ROW -> {
                            Map<String, Object> vals = request.getValues() != null ? request.getValues() : Map.of();
                            String name = String.valueOf(vals.getOrDefault("name", "")).trim();
                            if (name.isBlank()) {
                                yield DatasourceResponse.error(400, "Counter name is required");
                            }
                            long val = vals.get("count") instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(vals.getOrDefault("count", "0")));
                            counters.put(name, val);
                            yield DatasourceResponse.createdRow(Map.of("name", name, "count", val));
                        }
                        case UPDATE_ROW -> {
                            String pk = request.getPrimaryKey();
                            if (!counters.containsKey(pk)) {
                                yield DatasourceResponse.notFound("Unknown counter: " + pk);
                            }
                            Map<String, Object> vals = request.getValues() != null ? request.getValues() : Map.of();
                            long val = vals.get("count") instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(vals.getOrDefault("count", counters.get(pk))));
                            counters.put(pk, val);
                            yield DatasourceResponse.affected(1, Map.of("name", pk, "count", val));
                        }
                        case DELETE_ROW -> {
                            String pk = request.getPrimaryKey();
                            if (counters.remove(pk) == null) {
                                yield DatasourceResponse.notFound("Unknown counter: " + pk);
                            }
                            yield DatasourceResponse.affected(1);
                        }
                        case QUERY -> DatasourceResponse.error(405, "Query not supported");
                    };
                }
            }
            """;

    private static final String WORK_NOTE_GUARD_SOURCE = """
            package org.reldb.datasheet.dynamic;

            import org.reldb.datasheet.sdk.ActionResponse;
            import org.reldb.datasheet.sdk.CellContext;
            import org.reldb.datasheet.sdk.CellPlugin;
            import org.reldb.datasheet.sdk.TriggerEvent;

            public class WorkNoteGuardPlugin implements CellPlugin {
                @Override
                public String getName() {
                    return "WorkNoteGuardPlugin";
                }

                @Override
                public void onAttach(CellContext context) {
                }

                @Override
                public ActionResponse handleTrigger(TriggerEvent event) {
                    if (event.getNewValue() != null && !event.getNewValue().isNull()
                            && event.getNewValue().asString().toUpperCase().contains("FORBIDDEN")) {
                        return ActionResponse.reject("Work note title cannot contain FORBIDDEN");
                    }
                    return ActionResponse.approve();
                }
            }
            """;

    @Test
    void programmaticDatasourcesReadOnlyUpdateAbleGitHooksViewsSharingRenameMcpAndPersistence(
            @TempDir Path tempDir) throws Exception {
        Path cellADir = tempDir.resolve("cell-a");
        Path cellBDir = tempDir.resolve("cell-b");

        try (CellEngineServer cellA = new CellEngineServer(new CellConfig("prog-cell-a", "127.0.0.1", 0, cellADir, true, null));
             CellEngineServer cellB = new CellEngineServer(new CellConfig("prog-cell-b", "127.0.0.1", 0, cellBDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            cellA.start();
            cellB.start();
            String urlA = "http://127.0.0.1:" + cellA.getActualPort();
            String urlB = "http://127.0.0.1:" + cellB.getActualPort();

            // 1. Seeded programmatic datasources in cell-info and /api/v1/programmatic
            HttpResponse<String> infoRes = get(http, urlA + "/datasheets/default/api/v1/info");
            assertEquals(200, infoRes.statusCode());
            JsonNode infoJson = JsonSupport.MAPPER.readTree(infoRes.body());
            assertTrue(infoJson.has("programmaticDatasources"));
            assertTrue(infoJson.get("programmaticDatasources").size() >= 2);

            // 2. Read-only programmatic datasource (prog:fx-rates / ExchangeRates)
            HttpResponse<String> fxSchemaRes = get(http, urlA + "/datasheets/default/api/v1/programmatic/fx-rates/tables/ExchangeRates/schema");
            assertEquals(200, fxSchemaRes.statusCode());
            TableMetadata fxSchema = JsonSupport.MAPPER.readValue(fxSchemaRes.body(), TableMetadata.class);
            assertEquals("prog:fx-rates", fxSchema.datasourceId());
            assertEquals("ExchangeRates", fxSchema.tableName());
            assertEquals("PROGRAMMATIC_VIRTUAL", fxSchema.tableType());
            assertTrue(fxSchema.columns().stream().noneMatch(ColumnMetadata::editable), "Read-only columns must not be editable");

            HttpResponse<String> fxRowsRes = get(http, urlA + "/datasheets/default/api/v1/programmatic/fx-rates/tables/ExchangeRates/rows");
            assertEquals(200, fxRowsRes.statusCode());
            QueryResult fxRows = JsonSupport.MAPPER.readValue(fxRowsRes.body(), QueryResult.class);
            assertEquals(5, fxRows.rowCount());
            assertEquals("USD", fxRows.getValue(0, "base_currency").asString());

            // Verify query execution works and mutation returns 403 Forbidden
            HttpResponse<String> fxQueryRes = postJson(http, urlA + "/datasheets/default/api/v1/programmatic/fx-rates/query",
                    Map.of("sql", "currency=EUR"));
            assertEquals(200, fxQueryRes.statusCode(), fxQueryRes.body());
            QueryResult eurQuery = JsonSupport.MAPPER.readValue(fxQueryRes.body(), QueryResult.class);
            assertEquals(1, eurQuery.rowCount());
            assertEquals("EUR", eurQuery.getValue(0, "quote_currency").asString());

            assertEquals(403, postJson(http, urlA + "/datasheets/default/api/v1/programmatic/fx-rates/tables/ExchangeRates/rows",
                    Map.of("pair", "USD/AUD", "base_currency", "USD", "quote_currency", "AUD", "rate", 1.5, "inverse_rate", 0.66)).statusCode());
            assertEquals(403, patchJson(http, urlA + "/datasheets/default/api/v1/programmatic/fx-rates/tables/ExchangeRates/rows/USD%2FEUR",
                    Map.of("rate", 1.25)).statusCode());
            assertEquals(403, delete(http, urlA + "/datasheets/default/api/v1/programmatic/fx-rates/tables/ExchangeRates/rows/USD%2FEUR").statusCode());

            // 3. Update-able programmatic datasource (prog:work-notes / WorkNotes): full CRUD
            HttpResponse<String> wnSchemaRes = get(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/schema");
            assertEquals(200, wnSchemaRes.statusCode());
            TableMetadata wnSchema = JsonSupport.MAPPER.readValue(wnSchemaRes.body(), TableMetadata.class);
            assertTrue(wnSchema.columns().stream().anyMatch(c -> c.name().equals("title") && c.editable()));

            HttpResponse<String> wnInsert = postJson(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows",
                    Map.of("title", "Inspect London Bay 4", "owner", "claire", "priority", "LOW", "completed", false));
            assertEquals(201, wnInsert.statusCode(), wnInsert.body());
            String insertedId = JsonSupport.MAPPER.readTree(wnInsert.body()).path("row").path("id").asText();
            assertFalse(insertedId.isBlank());

            HttpResponse<String> wnPatch = patchJson(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows/" + insertedId,
                    Map.of("completed", true, "priority", "HIGH"));
            assertEquals(200, wnPatch.statusCode(), wnPatch.body());
            assertTrue(JsonSupport.MAPPER.readTree(wnPatch.body()).path("row").path("completed").asBoolean());

            // Pagination & filter on programmatic rows
            HttpResponse<String> wnFiltered = get(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows?filter=London");
            assertEquals(200, wnFiltered.statusCode());
            QueryResult wnFilteredQr = JsonSupport.MAPPER.readValue(wnFiltered.body(), QueryResult.class);
            assertEquals(1, wnFilteredQr.rowCount());

            assertEquals(200, delete(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows/" + insertedId).statusCode());

            // 4. Attach a Git-compiled validation hook to prog:work-notes/WorkNotes.title -> 422 REJECTED
            HttpResponse<String> guardPut = putJson(http, urlA + "/datasheets/default/api/v1/logic/repos/code/files/plugins/WorkNoteGuardPlugin.java",
                    Map.of("content", WORK_NOTE_GUARD_SOURCE, "message", "Add WorkNoteGuardPlugin"));
            assertEquals(200, guardPut.statusCode());
            String guardCommit = JsonSupport.MAPPER.readTree(guardPut.body()).path("commitHash").asText();

            HttpResponse<String> hookReg = postJson(http, urlA + "/datasheets/default/api/v1/logic/hooks", Map.of(
                    "hookId", "hook-work-note-guard",
                    "datasourceId", "prog:work-notes",
                    "tableName", "WorkNotes",
                    "columnName", "title",
                    "pluginName", "WorkNoteGuardPlugin",
                    "className", "org.reldb.datasheet.dynamic.WorkNoteGuardPlugin",
                    "gitRepo", "code",
                    "gitCommitHash", guardCommit,
                    "runtime", "jvm-inprocess"));
            assertEquals(201, hookReg.statusCode(), hookReg.body());

            HttpResponse<String> guardReject = patchJson(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows/1",
                    Map.of("title", "This is FORBIDDEN content"));
            assertEquals(422, guardReject.statusCode(), guardReject.body());
            assertTrue(guardReject.body().contains("FORBIDDEN"));

            // 5. Config-enforced readOnly toggle on an update-able plugin (prog:work-notes)
            HttpResponse<String> makeRo = patchJson(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes",
                    Map.of("readOnly", true));
            assertEquals(200, makeRo.statusCode(), makeRo.body());
            assertEquals(403, patchJson(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows/1",
                    Map.of("owner", "blocked-user")).statusCode());

            HttpResponse<String> makeRw = patchJson(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes",
                    Map.of("readOnly", false));
            assertEquals(200, makeRw.statusCode(), makeRw.body());
            HttpResponse<String> okAfterToggle = patchJson(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows/1",
                    Map.of("owner", "alice-v2"));
            assertEquals(200, okAfterToggle.statusCode(), okAfterToggle.body());

            // 6. Git-compiled DatasourcePlugin mounted dynamically as prog:git-counter
            HttpResponse<String> gitPluginPut = putJson(http, urlA + "/datasheets/default/api/v1/logic/repos/code/files/plugins/GitCounterDatasourcePlugin.java",
                    Map.of("content", GIT_COUNTER_PLUGIN_SOURCE, "message", "Add GitCounterDatasourcePlugin"));
            assertEquals(200, gitPluginPut.statusCode(), gitPluginPut.body());
            String counterCommit = JsonSupport.MAPPER.readTree(gitPluginPut.body()).path("commitHash").asText();

            HttpResponse<String> regCounter = postJson(http, urlA + "/datasheets/default/api/v1/programmatic", Map.of(
                    "id", "git-counter",
                    "pluginName", "GitCounterDatasourcePlugin",
                    "runtime", "jvm-inprocess",
                    "gitRepo", "code",
                    "gitCommitHash", counterCommit,
                    "readOnly", false,
                    "description", "Git-compiled programmatic counters",
                    "config", Map.of("initial", 25)));
            assertEquals(201, regCounter.statusCode(), regCounter.body());

            HttpResponse<String> counterRowsRes = get(http, urlA + "/datasheets/default/api/v1/programmatic/git-counter/tables/Counters/rows");
            assertEquals(200, counterRowsRes.statusCode(), counterRowsRes.body());
            QueryResult counterRows = JsonSupport.MAPPER.readValue(counterRowsRes.body(), QueryResult.class);
            assertEquals(1, counterRows.rowCount());
            assertEquals(25L, counterRows.getValue(0, "count").asLong());

            HttpResponse<String> insertBeta = postJson(http, urlA + "/datasheets/default/api/v1/programmatic/git-counter/tables/Counters/rows",
                    Map.of("name", "beta", "count", 77));
            assertEquals(201, insertBeta.statusCode(), insertBeta.body());

            // 7. RestCellContext over prog: datasource
            RestCellContext fxCtx = new RestCellContext("prog-cell-a", urlA + "/datasheets/default", "prog:fx-rates");
            assertEquals("ExchangeRates", fxCtx.getTableMetadata("ExchangeRates").tableName());
            QueryResult fxRestQr = fxCtx.executeQuery("prog:fx-rates", "SELECT * FROM ExchangeRates WHERE quote_currency = ?", "GBP");
            assertEquals(1, fxRestQr.rowCount());

            // 8. Derived View over programmatic datasource (prog:fx-rates)
            HttpResponse<String> derivedRes = postJson(http, urlA + "/datasheets/default/api/v1/views", Map.of(
                    "id", "major-fx",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", List.of(Map.of(
                            "alias", "fx",
                            "datasourceId", "prog:fx-rates",
                            "tableName", "ExchangeRates")),
                    "sql", "SELECT pair, quote_currency, rate FROM fx WHERE quote_currency IN ('EUR', 'GBP', 'JPY') ORDER BY quote_currency",
                    "materialized", false,
                    "refresh", true));
            assertEquals(201, derivedRes.statusCode(), derivedRes.body());
            HttpResponse<String> derivedRowsRes = get(http, urlA + "/datasheets/default/api/v1/views/major-fx/rows");
            assertEquals(200, derivedRowsRes.statusCode(), derivedRowsRes.body());
            QueryResult derivedQr = JsonSupport.MAPPER.readValue(derivedRowsRes.body(), QueryResult.class);
            assertEquals(3, derivedQr.rowCount());

            // 9. Expose prog:work-notes over ds:// on cellA and mount as ds:remote-notes on cellB
            HttpResponse<String> exposeRes = postJson(http, urlA + "/datasheets/default/api/v1/resources", Map.of(
                    "resourceName", "work-notes-feed",
                    "datasourceId", "prog:work-notes",
                    "includedTables", List.of("WorkNotes"),
                    "readOnly", false,
                    "allowQuery", true,
                    "enabled", true));
            assertEquals(201, exposeRes.statusCode(), exposeRes.body());
            String dsUri = JsonSupport.MAPPER.readTree(exposeRes.body()).path("resourceUri").asText();
            assertEquals("ds://prog-cell-a/datasheets/default/resources/work-notes-feed", dsUri);

            HttpResponse<String> linkRes = postJson(http, urlB + "/datasheets/default/api/v1/ds", Map.of(
                    "id", "remote-notes",
                    "resourceUri", dsUri,
                    "peerBaseUrl", urlA));
            assertEquals(201, linkRes.statusCode(), linkRes.body());

            QueryResult remoteRows = JsonSupport.MAPPER.readValue(
                    get(http, urlB + "/datasheets/default/api/v1/ds/remote-notes/tables/WorkNotes/rows").body(), QueryResult.class);
            assertEquals(2, remoteRows.rowCount());

            HttpResponse<String> remoteInsert = postJson(http, urlB + "/datasheets/default/api/v1/ds/remote-notes/tables/WorkNotes/rows",
                    Map.of("title", "Inserted via ds:// peer", "owner", "dave", "priority", "MEDIUM", "completed", false));
            assertEquals(201, remoteInsert.statusCode(), remoteInsert.body());

            // 10. Rename prog:work-notes -> prog:ops-notes + 410 Gone advisory on old path
            HttpResponse<String> renameRes = postJson(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/rename",
                    Map.of("newId", "ops-notes"));
            assertEquals(200, renameRes.statusCode(), renameRes.body());
            assertEquals(200, get(http, urlA + "/datasheets/default/api/v1/programmatic/ops-notes/tables/WorkNotes/rows").statusCode());
            HttpResponse<String> goneRes = get(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows");
            assertEquals(410, goneRes.statusCode(), goneRes.body());
            assertEquals("prog:ops-notes", JsonSupport.MAPPER.readTree(goneRes.body()).path("newId").asText());

            // 11. MCP tool lifecycle on programmatic datasources
            String mcpUrl = urlA + "/mcp";
            HttpResponse<String> initRes = postMcp(http, mcpUrl, null, Map.of(
                    "jsonrpc", "2.0", "id", 1, "method", "initialize",
                    "params", Map.of("protocolVersion", "2025-03-26", "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "prog-test", "version", "1.0"))));
            String mcpSid = initRes.headers().firstValue("Mcp-Session-Id").orElseThrow();
            postMcp(http, mcpUrl, mcpSid, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));

            JsonNode mcpReg = callMcpTool(http, mcpUrl, mcpSid, 2, "register_programmatic_datasource", Map.of(
                    "id", "mcp-fx",
                    "pluginName", "FxRatesDatasourcePlugin",
                    "readOnly", true,
                    "config", Map.of("baseCurrency", "EUR")));
            assertFalse(mcpReg.path("isError").asBoolean(), mcpReg.toString());
            assertEquals("prog:mcp-fx", mcpReg.path("structuredContent").path("datasourceId").asText());

            JsonNode mcpEdit = callMcpTool(http, mcpUrl, mcpSid, 3, "edit_datasource", Map.of(
                    "datasourceId", "prog:mcp-fx",
                    "description", "EUR-based FX rates",
                    "config", Map.of("baseCurrency", "GBP")));
            assertFalse(mcpEdit.path("isError").asBoolean(), mcpEdit.toString());

            JsonNode mcpUnreg = callMcpTool(http, mcpUrl, mcpSid, 4, "unregister_datasource", Map.of(
                    "datasourceId", "prog:mcp-fx"));
            assertFalse(mcpUnreg.path("isError").asBoolean(), mcpUnreg.toString());

            // 12. Save and reload Datasheet persistence on cellA restart
            assertEquals(200, postJson(http, urlA + "/api/v1/datasheets/default/save", Map.of()).statusCode());
        }

        // Restart cellA pointing at same cellADir (bootstrapDemo=true loads existing default datasheet)
        try (CellEngineServer restarted = new CellEngineServer(new CellConfig("prog-cell-a", "127.0.0.1", 0, cellADir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String urlA = "http://127.0.0.1:" + restarted.getActualPort();
            assertEquals(200, get(http, urlA + "/datasheets/default/api/v1/programmatic/ops-notes/tables/WorkNotes/rows").statusCode());
            assertEquals(200, get(http, urlA + "/datasheets/default/api/v1/programmatic/git-counter/tables/Counters/rows").statusCode());
            assertEquals(410, get(http, urlA + "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows").statusCode());
        }
    }

    @Test
    void extendedMultiTableFkDemoSchemaLookupsAndReferentialIntegrity(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("fk-demo-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Verify all 6 tables in inventory (Inventory still first alphabetically)
            JsonNode tablesResp = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables").body());
            JsonNode tables = tablesResp.path("tables");
            assertEquals(6, tables.size());
            assertEquals("Inventory", tables.get(0).asText());
            List<String> tableNames = new java.util.ArrayList<>();
            tables.forEach(n -> tableNames.add(n.asText()));
            assertTrue(tableNames.containsAll(List.of("Inventory", "Locations", "Suppliers", "StockLevels", "Orders", "OrderItems")));

            // 2. Inspect FKs on Orders, OrderItems, and StockLevels
            TableMetadata ordersSchema = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/schema").body(),
                    TableMetadata.class);
            assertEquals(2, ordersSchema.foreignKeys().size());
            assertTrue(ordersSchema.foreignKeys().stream().anyMatch(fk ->
                    fk.referencedTable().equals("Locations") && "RESTRICT".equalsIgnoreCase(fk.onDelete())));
            assertTrue(ordersSchema.foreignKeys().stream().anyMatch(fk ->
                    fk.referencedTable().equals("Suppliers") && "SET NULL".equalsIgnoreCase(fk.onDelete())));

            TableMetadata stockSchema = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/StockLevels/schema").body(),
                    TableMetadata.class);
            assertEquals(java.util.Set.of("location_id", "inventory_id"), java.util.Set.copyOf(stockSchema.primaryKeyColumns()));
            assertEquals(2, stockSchema.foreignKeys().size());

            // 3. Automatic FK lookups on Orders resolve display labels for Locations & Suppliers
            assertTrue(ordersSchema.lookups().stream().anyMatch(l -> "location_id".equalsIgnoreCase(l.columnName())));
            assertTrue(ordersSchema.lookups().stream().anyMatch(l -> "supplier_id".equalsIgnoreCase(l.columnName())));
            HttpResponse<String> lookupsRes = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups/options", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Orders",
                    "columnName", "location_id"));
            assertEquals(200, lookupsRes.statusCode(), lookupsRes.body());
            JsonNode lookupsJson = JsonSupport.MAPPER.readTree(lookupsRes.body());
            assertTrue(lookupsJson.path("options").toString().contains("London Hub"));

            // 4. RESTRICT: deleting Location 1 referenced by Order 1 fails
            HttpResponse<String> restrictDel = delete(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Locations/rows/1");
            assertTrue(restrictDel.statusCode() >= 400 && restrictDel.body().contains("FOREIGN KEY"),
                    "Expected FK RESTRICT to block deleting Locations row 1, got " + restrictDel.statusCode() + ": " + restrictDel.body());

            // 5. SET NULL: deleting Supplier 1 sets Orders(id=1).supplier_id to null
            HttpResponse<String> setNullDel = delete(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Suppliers/rows/1");
            assertEquals(200, setNullDel.statusCode(), setNullDel.body());
            QueryResult order1After = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/rows?filter=PO-2026-001").body(),
                    QueryResult.class);
            assertEquals(1, order1After.rowCount());
            assertTrue(order1After.getValue(0, "supplier_id").isNull());

            // 6. CASCADE: deleting Order 1 removes OrderItems rows belonging to order_id=1 (rows 1 & 2)
            HttpResponse<String> cascadeDel = delete(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/rows/1");
            assertEquals(200, cascadeDel.statusCode(), cascadeDel.body());
            QueryResult remainingItems = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/OrderItems/rows").body(),
                    QueryResult.class);
            assertEquals(4, remainingItems.rowCount());
            for (int i = 0; i < remainingItems.rowCount(); i++) {
                assertNotEquals(1L, remainingItems.getValue(i, "order_id").asLong());
            }

            // 7. Second SQL datasource (finance: CostCenters, Budgets, Invoices)
            JsonNode finTables = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/datasheets/default/api/v1/datasources/finance/tables").body()).path("tables");
            assertEquals(3, finTables.size());
            QueryResult budgetsQr = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/datasources/finance/tables/Budgets/rows").body(),
                    QueryResult.class);
            assertEquals(4, budgetsQr.rowCount());

            // 8. Seeded loopback REST datasources & operations (rest:inventory-api RW/RO, rest:cell-directory RO)
            HttpResponse<String> restItemsRes = get(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/resources/Items/rows");
            assertEquals(200, restItemsRes.statusCode(), restItemsRes.body());
            QueryResult restItems = JsonSupport.MAPPER.readValue(restItemsRes.body(), QueryResult.class);
            assertEquals(4, restItems.rowCount());

            HttpResponse<String> restEndpointsRes = get(http, baseUrl + "/datasheets/default/api/v1/rest/cell-directory/resources/HostedEndpoints/rows");
            assertEquals(200, restEndpointsRes.statusCode(), restEndpointsRes.body());
            assertEquals(8, JsonSupport.MAPPER.readTree(restEndpointsRes.body()).path("rows").size());

            // 8b. REST summaries expose resolved live self-URL while raw config keeps portable template
            JsonNode cellInfoNode = JsonSupport.MAPPER.readTree(get(http, baseUrl + "/datasheets/default/api/v1/info").body());
            String cellDirSummaryUrl = null;
            String invApiSummaryUrl = null;
            for (JsonNode rs : cellInfoNode.path("restDatasources")) {
                if ("cell-directory".equals(rs.path("id").asText())) {
                    cellDirSummaryUrl = rs.path("baseUrl").asText();
                } else if ("inventory-api".equals(rs.path("id").asText())) {
                    invApiSummaryUrl = rs.path("baseUrl").asText();
                }
            }
            assertNotNull(cellDirSummaryUrl);
            assertNotNull(invApiSummaryUrl);
            assertEquals(baseUrl + "/datasheets/default/api/v1", cellDirSummaryUrl);
            assertEquals(baseUrl + "/datasheets/default/endpoints", invApiSummaryUrl);
            assertFalse(cellDirSummaryUrl.contains("${DATASHEET_SELF_URL"));
            assertFalse(invApiSummaryUrl.contains("${DATASHEET_SELF_URL"));

            JsonNode cellDirCfgNode = JsonSupport.MAPPER.readTree(get(http, baseUrl + "/datasheets/default/api/v1/rest/cell-directory/config").body());
            assertEquals("${DATASHEET_SELF_URL:http://127.0.0.1:8080}/datasheets/${DATASHEET_ID:default}/api/v1", cellDirCfgNode.path("baseUrl").asText());

            // 9. Seeded linked ds:// datasources (ds:shared-finance RO, ds:shared-notes RW)
            HttpResponse<String> dsFinRes = get(http, baseUrl + "/datasheets/default/api/v1/ds/shared-finance/tables/Budgets/rows");
            assertEquals(200, dsFinRes.statusCode(), dsFinRes.body());
            assertEquals(4, JsonSupport.MAPPER.readValue(dsFinRes.body(), QueryResult.class).rowCount());

            HttpResponse<String> dsNotesInsert = postJson(http, baseUrl + "/datasheets/default/api/v1/ds/shared-notes/tables/WorkNotes/rows",
                    Map.of("title", "Loopback ds:// note", "owner", "ops", "priority", "LOW", "completed", false));
            assertEquals(201, dsNotesInsert.statusCode(), dsNotesInsert.body());

            // 10. Third programmatic datasource (prog:fx-rates-eur with EUR baseCurrency)
            QueryResult eurRates = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/programmatic/fx-rates-eur/tables/ExchangeRates/rows").body(),
                    QueryResult.class);
            assertEquals(5, eurRates.rowCount());
            assertEquals("EUR", eurRates.getValue(0, "base_currency").asString());

            // 11. Multiple seeded Views across SQL, GRAPH, QBE, and SQL+Programmatic cross-source
            assertTrue(JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/views/low-stock-alerts/rows").body(), QueryResult.class).rowCount() >= 1);
            // Orders row 1 was deleted in step 6, so live GRAPH view orders-pipeline reflects 3 rows
            assertEquals(3, JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/views/orders-pipeline/rows").body(), QueryResult.class).rowCount());
            assertEquals(4, JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/views/budget-utilization-qbe/rows").body(), QueryResult.class).rowCount());
            QueryResult eurInvView = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/views/inventory-eur-rates/rows").body(), QueryResult.class);
            assertEquals(4, eurInvView.rowCount());
            assertTrue(eurInvView.getColumns().contains("price_eur"));

            // 12. Second Git repo (git:ops-policies) with 2 commits and polyglot source files
            QueryResult opsCommits = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/logic/repos/ops-policies/commits").body(), QueryResult.class);
            assertEquals(2, opsCommits.rowCount());
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> putJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> patchJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postMcp(HttpClient http, String mcpUrl, String sessionId, Map<String, Object> payload) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(mcpUrl))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)));
        if (sessionId != null) {
            builder.header("Mcp-Session-Id", sessionId);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode callMcpTool(
            HttpClient http,
            String mcpUrl,
            String sessionId,
            int id,
            String toolName,
            Map<String, Object> arguments) throws Exception {
        HttpResponse<String> res = postMcp(http, mcpUrl, sessionId, Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", "tools/call",
                "params", Map.of("name", toolName, "arguments", arguments)));
        assertEquals(200, res.statusCode(), res.body());
        JsonNode result = JsonSupport.MAPPER.readTree(res.body()).path("result");
        assertNotNull(result);
        return result;
    }
}
