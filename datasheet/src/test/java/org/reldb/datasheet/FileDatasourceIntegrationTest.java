package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.sdk.http.RestCellContext;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

/**
 * End-to-end integration tests for CSV (.csv) and Excel (.xls/.xlsx) datasources:
 * <ul>
 *     <li>Read-only and update-able modes across CSV, XLS (HSSF), and XLSX (XSSF)</li>
 *     <li>UTF-8 BOM, custom delimiters, headerless CSV, type inference, pagination/sort/filter</li>
 *     <li>Multi-sheet Excel workbooks, formula evaluation, style preservation, row insertion/update/deletion</li>
 *     <li>Synthetic {@code _row} primary key vs explicit/auto-detected {@code id} primary key</li>
 *     <li>Create-if-missing and Base64 file upload</li>
 *     <li>GuardedMutationService hooks (422 REJECTED), Cross-Source Views, {@code ds://} sharing & linking</li>
 *     <li>{@link RestCellContext}, {@code cell:system}, Datasheet save/restart/clone, rename + 410 Gone, and MCP</li>
 * </ul>
 */
class FileDatasourceIntegrationTest {

    private static final String GUARD_PLUGIN_SOURCE = """
            package org.reldb.datasheet.dynamic;

            import org.reldb.datasheet.sdk.ActionResponse;
            import org.reldb.datasheet.sdk.CellContext;
            import org.reldb.datasheet.sdk.CellPlugin;
            import org.reldb.datasheet.sdk.TriggerEvent;

            public class NegativePriceGuardPlugin implements CellPlugin {
                @Override
                public String getName() {
                    return "NegativePriceGuardPlugin";
                }

                @Override
                public void onAttach(CellContext context) {
                }

                @Override
                public ActionResponse handleTrigger(TriggerEvent event) {
                    if ("price".equalsIgnoreCase(event.getColumnName())
                            && event.getNewValue() != null
                            && !event.getNewValue().isNull()) {
                        if (event.getNewValue().asDouble() < 0) {
                            return ActionResponse.reject("Price must not be negative");
                        }
                    }
                    return ActionResponse.approve();
                }
            }
            """;

    @Test
    void csvAndExcelReadOnlyAndUpdateAbleModes(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-files");
        Path dataFiles = tempDir.resolve("external-files");
        Files.createDirectories(dataFiles);

        // 1. CSV with UTF-8 BOM, quoted commas, and varied types (no explicit PK)
        Path csvRoPath = dataFiles.resolve("catalog-ro.csv");
        Files.writeString(csvRoPath,
                String.join("\n",
                        "\uFEFFsku,title,price,in_stock,released",
                        "SKU-1,\"Widget, Pro\",19.99,true,2026-01-15",
                        "SKU-2,\"Gadget \"\"Lite\"\"\",45.00,false,2026-02-20",
                        "SKU-3,Cable,5.50,true,2026-03-01",
                        ""),
                StandardCharsets.UTF_8);

        // 2. Semicolon-delimited CSV with unique 'id' column (update-able)
        Path csvRwPath = dataFiles.resolve("orders-rw.csv");
        Files.writeString(csvRwPath,
                String.join("\n",
                        "id;customer;qty;total",
                        "101;Alice;2;39.98",
                        "102;Bob;5;125.00",
                        ""),
                StandardCharsets.UTF_8);

        // 3. Headerless CSV (read-only)
        Path csvNoHeaderPath = dataFiles.resolve("raw-lines.csv");
        Files.writeString(csvNoHeaderPath, "alpha,10\nbeta,20\n", StandardCharsets.UTF_8);

        // 4. Multi-sheet .xlsx workbook (update-able + formula + formatting + secondary sheet)
        Path xlsxPath = dataFiles.resolve("inventory.xlsx");
        createSampleWorkbook(xlsxPath, false);

        // 5. Legacy .xls workbook (update-able)
        Path xlsPath = dataFiles.resolve("legacy.xls");
        createSampleWorkbook(xlsPath, true);

        try (CellEngineServer server = new CellEngineServer(
                new CellConfig("file-cell", "127.0.0.1", 0, cellDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Register read-only CSV
            HttpResponse<String> regCsvRo = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "catalog-ro",
                    "filePath", csvRoPath.toString(),
                    "readOnly", true,
                    "description", "Read-only product catalog CSV"));
            assertEquals(201, regCsvRo.statusCode(), regCsvRo.body());
            JsonNode csvRoNode = JsonSupport.MAPPER.readTree(regCsvRo.body());
            assertEquals("CSV", csvRoNode.path("format").asText());
            assertTrue(csvRoNode.path("readOnly").asBoolean());
            assertEquals("catalog-ro", csvRoNode.path("tables").get(0).asText());

            // Inspect read-only CSV schema: BOM stripped, types inferred, no primary key, all non-editable
            HttpResponse<String> roSchemaRes = sendGet(http, baseUrl + "/datasheets/default/api/v1/files/catalog-ro/tables/catalog-ro/schema");
            assertEquals(200, roSchemaRes.statusCode(), roSchemaRes.body());
            TableMetadata csvRoSchema = JsonSupport.MAPPER.readValue(roSchemaRes.body(), TableMetadata.class);
            assertTrue(csvRoSchema.primaryKeyColumns().isEmpty());
            assertTrue(csvRoSchema.columns().stream().noneMatch(ColumnMetadata::primaryKey));
            assertTrue(csvRoSchema.columns().stream().noneMatch(ColumnMetadata::editable));
            assertEquals(DatasheetType.DECIMAL, csvRoSchema.findColumn("price").orElseThrow().datasheetType());
            assertEquals(DatasheetType.BOOLEAN, csvRoSchema.findColumn("in_stock").orElseThrow().datasheetType());
            assertEquals(DatasheetType.DATE, csvRoSchema.findColumn("released").orElseThrow().datasheetType());

            // Read-only CSV supports filter, sort, pagination, and rejects mutations with 403
            QueryResult filteredCsv = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/catalog-ro/tables/catalog-ro/rows?filter=pro&sortBy=price&sortDir=DESC").body(),
                    QueryResult.class);
            assertEquals(1, filteredCsv.rowCount());
            assertEquals("Widget, Pro", filteredCsv.getRows().getFirst().get("title"));

            assertEquals(403, sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/catalog-ro/tables/catalog-ro/rows",
                    Map.of("sku", "SKU-9", "title", "Blocked", "price", 1.0)).statusCode());
            assertEquals(403, sendJson(http, "PATCH", baseUrl + "/datasheets/default/api/v1/files/catalog-ro/tables/catalog-ro/rows/1",
                    Map.of("title", "Blocked")).statusCode());
            assertEquals(403, sendDelete(http, baseUrl + "/datasheets/default/api/v1/files/catalog-ro/tables/catalog-ro/rows/1").statusCode());
            assertEquals(403, sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/catalog-ro/tables/catalog-ro/columns",
                    Map.of("name", "blocked_col")).statusCode());
            TableMetadata roSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/catalog-ro/tables/catalog-ro/schema").body(),
                    TableMetadata.class);
            assertFalse(roSchema.canAddColumns());

            // Toggle read-only -> update-able via PATCH, verify edit succeeds, then toggle back
            HttpResponse<String> toggleRw = sendJson(http, "PATCH", baseUrl + "/datasheets/default/api/v1/files/catalog-ro",
                    Map.of("readOnly", false));
            assertEquals(200, toggleRw.statusCode(), toggleRw.body());
            assertFalse(JsonSupport.MAPPER.readTree(toggleRw.body()).path("readOnly").asBoolean());
            HttpResponse<String> patchCsvRow = sendJson(http, "PATCH",
                    baseUrl + "/datasheets/default/api/v1/files/catalog-ro/tables/catalog-ro/rows/2",
                    Map.of("title", "Gadget Updated"));
            assertEquals(200, patchCsvRow.statusCode(), patchCsvRow.body());
            assertTrue(Files.readString(csvRoPath).contains("Gadget Updated"));

            // Headerless CSV
            HttpResponse<String> regNoHdr = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "raw-lines",
                    "filePath", csvNoHeaderPath.toString(),
                    "readOnly", true,
                    "hasHeader", false));
            assertEquals(201, regNoHdr.statusCode(), regNoHdr.body());
            QueryResult noHdrRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/raw-lines/tables/raw-lines/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("col_1", "col_2"), noHdrRows.getColumns());
            assertEquals("alpha", noHdrRows.getRows().get(0).get("col_1"));
            assertEquals(20, ((Number) noHdrRows.getRows().get(1).get("col_2")).intValue());

            // Semicolon-delimited update-able CSV with explicitly configured 'id' PK
            HttpResponse<String> regCsvRw = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "orders-rw",
                    "filePath", csvRwPath.toString(),
                    "delimiter", ";",
                    "primaryKeyColumn", "id",
                    "readOnly", false));
            assertEquals(201, regCsvRw.statusCode(), regCsvRw.body());
            TableMetadata csvRwSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/orders-rw/tables/orders-rw/schema").body(),
                    TableMetadata.class);
            assertEquals(List.of("id"), csvRwSchema.primaryKeyColumns());
            assertTrue(csvRwSchema.canAddColumns());

            // Insert, update, delete on update-able CSV
            HttpResponse<String> insCsv = sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/orders-rw/tables/orders-rw/rows",
                    Map.of("id", 103, "customer", "Charlie", "qty", 3, "total", 75.25));
            assertEquals(201, insCsv.statusCode(), insCsv.body());

            // Duplicate PK rejected
            HttpResponse<String> dupCsv = sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/orders-rw/tables/orders-rw/rows",
                    Map.of("id", 103, "customer", "Dup", "qty", 1, "total", 1.0));
            assertEquals(400, dupCsv.statusCode());

            assertEquals(200, sendJson(http, "PATCH",
                    baseUrl + "/datasheets/default/api/v1/files/orders-rw/tables/orders-rw/rows/101",
                    Map.of("qty", 4)).statusCode());
            assertEquals(200, sendDelete(http,
                    baseUrl + "/datasheets/default/api/v1/files/orders-rw/tables/orders-rw/rows/102").statusCode());

            String persistedCsv = Files.readString(csvRwPath);
            assertTrue(persistedCsv.contains(";"), "Semicolon delimiter must be preserved: " + persistedCsv);
            assertTrue(persistedCsv.contains("101;Alice;4;39.98"), persistedCsv);
            assertTrue(persistedCsv.contains("103;Charlie;3;75.25"), persistedCsv);
            assertFalse(persistedCsv.contains("102;Bob"), persistedCsv);

            // Add column to update-able CSV (no column type required)
            HttpResponse<String> addCsvCol = sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/orders-rw/tables/orders-rw/columns",
                    Map.of("name", "notes", "defaultValue", "pending"));
            assertEquals(201, addCsvCol.statusCode(), addCsvCol.body());
            TableMetadata csvAfterAddCol = JsonSupport.MAPPER.readValue(addCsvCol.body(), TableMetadata.class);
            assertTrue(csvAfterAddCol.findColumn("notes").isPresent());
            assertEquals(400, sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/orders-rw/tables/orders-rw/columns",
                    Map.of("name", "NOTES")).statusCode());
            String persistedCsvAfterCol = Files.readString(csvRwPath);
            assertTrue(persistedCsvAfterCol.contains("notes"), persistedCsvAfterCol);
            assertTrue(persistedCsvAfterCol.contains("pending"), persistedCsvAfterCol);

            // Create-if-missing empty CSV (no initial columns, no PK): adding columns must NOT add a PK
            HttpResponse<String> regEmptyCsv = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "empty-csv",
                    "filePath", "files/empty.csv",
                    "createIfMissing", true,
                    "readOnly", false));
            assertEquals(201, regEmptyCsv.statusCode(), regEmptyCsv.body());
            HttpResponse<String> addEmptyCol1 = sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/empty-csv/tables/empty/columns",
                    Map.of("name", "title"));
            assertEquals(201, addEmptyCol1.statusCode(), addEmptyCol1.body());
            TableMetadata emptySchema1 = JsonSupport.MAPPER.readValue(addEmptyCol1.body(), TableMetadata.class);
            assertTrue(emptySchema1.primaryKeyColumns().isEmpty(), "CSV should have no PK after adding column");
            assertEquals(List.of("title"), emptySchema1.columns().stream().map(ColumnMetadata::name).toList());
            assertTrue(emptySchema1.columns().stream().noneMatch(ColumnMetadata::primaryKey));
            assertEquals(201, sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/empty-csv/tables/empty/columns",
                    Map.of("name", "priority")).statusCode());
            assertEquals(201, sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/empty-csv/tables/empty/rows",
                    Map.of("title", "First Task", "priority", 1)).statusCode());
            // Positional edit & delete without a PK still work via 1-based row number
            assertEquals(200, sendJson(http, "PATCH",
                    baseUrl + "/datasheets/default/api/v1/files/empty-csv/tables/empty/rows/1",
                    Map.of("priority", 2)).statusCode());
            QueryResult emptyAfterEdit = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/empty-csv/tables/empty/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("title", "priority"), emptyAfterEdit.getColumns());
            assertEquals(2L, ((Number) emptyAfterEdit.getRows().getFirst().get("priority")).longValue());
            assertEquals(200, sendDelete(http,
                    baseUrl + "/datasheets/default/api/v1/files/empty-csv/tables/empty/rows/1").statusCode());

            // Create-if-missing CSV
            HttpResponse<String> regCreatedCsv = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "created-csv",
                    "filePath", "files/created.csv",
                    "createIfMissing", true,
                    "columns", List.of("code", "amount")));
            assertEquals(201, regCreatedCsv.statusCode(), regCreatedCsv.body());
            assertTrue(Files.isRegularFile(cellDir.resolve("datasheets/default/files/created.csv")));
            assertEquals(201, sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/created-csv/tables/created/rows",
                    Map.of("code", "A1", "amount", 42)).statusCode());

            // Base64 file upload
            String uploadedCsvB64 = Base64.getEncoder().encodeToString("name,score\nAda,99\n".getBytes(StandardCharsets.UTF_8));
            HttpResponse<String> regUploaded = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "uploaded-scores",
                    "fileName", "scores.csv",
                    "contentBase64", uploadedCsvB64,
                    "readOnly", true));
            assertEquals(201, regUploaded.statusCode(), regUploaded.body());
            assertTrue(Files.isRegularFile(cellDir.resolve("datasheets/default/files/scores.csv")));

            // Directory browse endpoint for "Choose file" UI
            HttpResponse<String> browseBase = sendGet(http, baseUrl + "/datasheets/default/api/v1/files/browse?dir=files");
            assertEquals(200, browseBase.statusCode(), browseBase.body());
            JsonNode browseJson = JsonSupport.MAPPER.readTree(browseBase.body());
            assertTrue(browseJson.path("entries").toString().contains("scores.csv"), browseJson.toString());
            assertTrue(browseJson.path("entries").toString().contains("files/scores.csv"), browseJson.toString());
            assertEquals(400, sendGet(http, baseUrl + "/datasheets/default/api/v1/files/browse?dir=no-such-folder-xyz").statusCode());

            // Excel .xlsx & .xls: multi-sheet, formula eval, CRUD, style & sheet preservation
            for (String[] spec : new String[][] {
                    {"xlsx-inv", xlsxPath.toString(), "XLSX"},
                    {"xls-legacy", xlsPath.toString(), "XLS"}
            }) {
                String dsId = spec[0];
                String pathStr = spec[1];
                String expectedFmt = spec[2];

                HttpResponse<String> regExcel = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                        "id", dsId,
                        "filePath", pathStr,
                        "readOnly", false));
                assertEquals(201, regExcel.statusCode(), regExcel.body());
                JsonNode excelJson = JsonSupport.MAPPER.readTree(regExcel.body());
                assertEquals(expectedFmt, excelJson.path("format").asText());
                assertEquals(List.of("Items", "Notes"),
                        JsonSupport.MAPPER.convertValue(excelJson.path("tables"), List.class));

                // Inspect Items sheet (no configured primaryKeyColumn -> primaryKeyColumns is empty; positional row addressing works)
                TableMetadata itemsSchema = JsonSupport.MAPPER.readValue(
                        sendGet(http, baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/schema").body(),
                        TableMetadata.class);
                assertTrue(itemsSchema.canAddColumns());
                assertTrue(itemsSchema.primaryKeyColumns().isEmpty());
                assertEquals(DatasheetType.INTEGER, itemsSchema.findColumn("qty").orElseThrow().datasheetType());
                assertEquals(DatasheetType.DECIMAL, itemsSchema.findColumn("price").orElseThrow().datasheetType());
                assertEquals(DatasheetType.BOOLEAN, itemsSchema.findColumn("active").orElseThrow().datasheetType());

                // Formula evaluation check on Notes sheet (no synthetic _row column)
                QueryResult notesRows = JsonSupport.MAPPER.readValue(
                        sendGet(http, baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Notes/rows").body(),
                        QueryResult.class);
                assertEquals(1, notesRows.rowCount());
                assertFalse(notesRows.getColumns().contains("_row"));
                assertEquals(30L, ((Number) notesRows.getRows().getFirst().get("sum_val")).longValue());

                // Insert, update, delete on Items sheet
                HttpResponse<String> insItem = sendJson(http, "POST",
                        baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/rows",
                        Map.of("id", 3, "name", "Gamma", "qty", 7, "price", 12.50, "active", true, "added", "2026-04-01"));
                assertEquals(201, insItem.statusCode(), insItem.body());

                assertEquals(200, sendJson(http, "PATCH",
                        baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/rows/1",
                        Map.of("qty", 15, "name", "Alpha-Updated")).statusCode());

                // Delete middle row (id=2) to exercise shiftRows on both HSSF and XSSF
                assertEquals(200, sendDelete(http,
                        baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/rows/2").statusCode());

                QueryResult afterMut = JsonSupport.MAPPER.readValue(
                        sendGet(http, baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/rows?sortBy=id&sortDir=ASC").body(),
                        QueryResult.class);
                assertEquals(2, afterMut.rowCount());
                assertEquals("Alpha-Updated", afterMut.getRows().get(0).get("name"));
                assertEquals(15L, ((Number) afterMut.getRows().get(0).get("qty")).longValue());
                assertEquals("Gamma", afterMut.getRows().get(1).get("name"));

                // Add column to update-able Excel sheet
                HttpResponse<String> addExcelCol = sendJson(http, "POST",
                        baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/columns",
                        Map.of("name", "category", "defaultValue", "general"));
                assertEquals(201, addExcelCol.statusCode(), addExcelCol.body());
                TableMetadata afterExcelCol = JsonSupport.MAPPER.readValue(addExcelCol.body(), TableMetadata.class);
                assertTrue(afterExcelCol.findColumn("category").isPresent());
                assertEquals(400, sendJson(http, "POST",
                        baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/columns",
                        Map.of("name", "category")).statusCode());

                // Verify physical workbook on disk still opens cleanly in POI with Notes sheet & header font preserved
                try (InputStream in = Files.newInputStream(Path.of(pathStr));
                     Workbook wb = WorkbookFactory.create(in)) {
                    assertEquals(2, wb.getNumberOfSheets());
                    Sheet itemsSheet = wb.getSheet("Items");
                    assertTrue(wb.getFontAt(itemsSheet.getRow(0).getCell(0).getCellStyle().getFontIndex()).getBold());
                    assertEquals("category", itemsSheet.getRow(0).getCell(6).getStringCellValue());
                    assertNotNull(wb.getSheet("Notes").getRow(1).getCell(2).getCellFormula());
                }

                // Switch Excel datasource to read-only and verify mutations are blocked with 403
                assertEquals(200, sendJson(http, "PATCH", baseUrl + "/datasheets/default/api/v1/files/" + dsId,
                        Map.of("readOnly", true)).statusCode());
                TableMetadata roExcelSchema = JsonSupport.MAPPER.readValue(
                        sendGet(http, baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/schema").body(),
                        TableMetadata.class);
                assertFalse(roExcelSchema.canAddColumns());
                assertEquals(403, sendJson(http, "POST",
                        baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/columns",
                        Map.of("name", "blocked_col")).statusCode());
                assertEquals(403, sendJson(http, "PATCH",
                        baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/rows/1",
                        Map.of("qty", 99)).statusCode());
                assertEquals(403, sendDelete(http,
                        baseUrl + "/datasheets/default/api/v1/files/" + dsId + "/tables/Items/rows/1").statusCode());
            }

            // Probe multi-sheet workbook & mount each tab as a distinct datasource (splitSheets=true)
            HttpResponse<String> probeRes = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/probe", Map.of(
                    "filePath", xlsxPath.toString(),
                    "format", "AUTO"));
            assertEquals(200, probeRes.statusCode(), probeRes.body());
            JsonNode probeJson = JsonSupport.MAPPER.readTree(probeRes.body());
            assertEquals("XLSX", probeJson.path("format").asText());
            assertEquals(List.of("Items", "Notes"),
                    JsonSupport.MAPPER.convertValue(probeJson.path("sheets"), List.class));

            HttpResponse<String> splitRes = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "splitbook",
                    "filePath", xlsxPath.toString(),
                    "splitSheets", true,
                    "readOnly", false));
            assertEquals(201, splitRes.statusCode(), splitRes.body());
            JsonNode splitJson = JsonSupport.MAPPER.readTree(splitRes.body());
            assertTrue(splitJson.path("splitSheets").asBoolean());
            assertEquals(2, splitJson.path("fileDatasources").size());
            assertEquals("splitbook-Items", splitJson.path("fileDatasources").get(0).path("id").asText());
            assertEquals("Items", splitJson.path("fileDatasources").get(0).path("sheetName").asText());
            assertEquals("splitbook-Notes", splitJson.path("fileDatasources").get(1).path("id").asText());
            assertEquals("Notes", splitJson.path("fileDatasources").get(1).path("sheetName").asText());

            // Each split datasource exposes ONLY its own sheet
            JsonNode itemsOnlyTables = JsonSupport.MAPPER.readTree(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/splitbook-Items/tables").body());
            assertEquals(List.of("Items"), JsonSupport.MAPPER.convertValue(itemsOnlyTables.path("tables"), List.class));
            JsonNode notesOnlyTables = JsonSupport.MAPPER.readTree(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/splitbook-Notes/tables").body());
            assertEquals(List.of("Notes"), JsonSupport.MAPPER.convertValue(notesOnlyTables.path("tables"), List.class));
            assertEquals(404, sendGet(http, baseUrl + "/datasheets/default/api/v1/files/splitbook-Items/tables/Notes/rows").statusCode());

            // Single explicit sheet mount via sheetName
            HttpResponse<String> singleSheetRes = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "only-notes",
                    "filePath", xlsxPath.toString(),
                    "sheetName", "Notes",
                    "readOnly", true));
            assertEquals(201, singleSheetRes.statusCode(), singleSheetRes.body());
            assertEquals(List.of("Notes"),
                    JsonSupport.MAPPER.convertValue(JsonSupport.MAPPER.readTree(singleSheetRes.body()).path("tables"), List.class));
        }
    }

    @Test
    void fileDatasourcesIntegrateWithHooksViewsSharingRestContextSystemRenameMcpAndRestart(
            @TempDir Path tempDir) throws Exception {
        Path cellADir = tempDir.resolve("cell-a");
        Path cellBDir = tempDir.resolve("cell-b");

        try (CellEngineServer cellA = new CellEngineServer(new CellConfig("file-cell-a", "127.0.0.1", 0, cellADir, true, null));
             CellEngineServer cellB = new CellEngineServer(new CellConfig("file-cell-b", "127.0.0.1", 0, cellBDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            cellA.start();
            cellB.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();

            // Create a portable XLSX inside cellA's datasheet directory
            Path dsFilesDir = cellADir.resolve("datasheets/default/files");
            Files.createDirectories(dsFilesDir);
            Path xlsxFile = dsFilesDir.resolve("prices.xlsx");
            try (Workbook wb = new XSSFWorkbook()) {
                Sheet s = wb.createSheet("Prices");
                Row h = s.createRow(0);
                h.createCell(0).setCellValue("sku");
                h.createCell(1).setCellValue("price");
                Row r1 = s.createRow(1);
                r1.createCell(0).setCellValue("SKU-1001");
                r1.createCell(1).setCellValue(25.0);
                try (OutputStream out = Files.newOutputStream(xlsxFile)) {
                    wb.write(out);
                }
            }

            // Register XLSX via relative path (update-able)
            HttpResponse<String> regXlsx = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/files", Map.of(
                    "id", "sheet-prices",
                    "filePath", "files/prices.xlsx",
                    "primaryKeyColumn", "sku",
                    "readOnly", false));
            assertEquals(201, regXlsx.statusCode(), regXlsx.body());

            // Register CSV via MCP tool (createIfMissing)
            JsonNode mcpReg = callMcpTool(http, baseA, "register_file_datasource", Map.of(
                    "id", "csv-notes",
                    "filePath", "files/notes.csv",
                    "createIfMissing", true,
                    "columns", List.of("id", "note")));
            assertFalse(mcpReg.path("isError").asBoolean());

            callMcpTool(http, baseA, "insert_row", Map.of(
                    "datasourceId", "file:csv-notes",
                    "tableName", "notes",
                    "values", Map.of("id", "n1", "note", "Initial note")));

            // Attach Git-compiled hook to file:sheet-prices/Prices.price
            HttpResponse<String> guardPut = sendJson(http, "PUT",
                    baseA + "/datasheets/default/api/v1/logic/repos/code/files/plugins/NegativePriceGuardPlugin.java",
                    Map.of("content", GUARD_PLUGIN_SOURCE, "message", "Add NegativePriceGuardPlugin"));
            assertEquals(200, guardPut.statusCode(), guardPut.body());
            JsonNode buildJson = JsonSupport.MAPPER.readTree(sendJson(http, "POST",
                    baseA + "/datasheets/default/api/v1/logic/artifacts/build", Map.of("gitRepo", "code")).body());
            String commitHash = buildJson.path("gitCommitHash").asText();

            assertEquals(201, sendJson(http, "POST", baseA + "/datasheets/default/api/v1/logic/hooks", Map.of(
                    "datasourceId", "file:sheet-prices",
                    "tableName", "Prices",
                    "columnName", "price",
                    "pluginName", "NegativePriceGuardPlugin",
                    "gitRepo", "code",
                    "gitCommitHash", commitHash,
                    "runtime", "jvm-inprocess")).statusCode());

            // Negative price rejected with 422 REJECTED
            HttpResponse<String> rej = sendJson(http, "PATCH",
                    baseA + "/datasheets/default/api/v1/files/sheet-prices/tables/Prices/rows/SKU-1001",
                    Map.of("price", -5.0));
            assertEquals(422, rej.statusCode(), rej.body());

            // RestCellContext works transparently against file:sheet-prices
            RestCellContext restCtx = new RestCellContext("file-cell-a", baseA + "/datasheets/default", "file:sheet-prices");
            TableMetadata viaCtx = restCtx.getTableMetadata("file:sheet-prices", "Prices");
            assertEquals("Prices", viaCtx.tableName());
            ActionResponse ctxIns = restCtx.insertRow("Prices", Map.of("sku", "SKU-1002", "price", 99.5));
            assertEquals(ActionResponse.Status.APPROVED, ctxIns.getStatus());
            ActionResponse ctxRej = restCtx.updateRow("Prices", "SKU-1002", Map.of("price", -1));
            assertEquals(ActionResponse.Status.REJECTED, ctxRej.getStatus());

            // Cross-source View joining SQL inventory + file:sheet-prices
            HttpResponse<String> viewRes = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/views", Map.of(
                    "id", "inv-with-excel-prices",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", List.of(
                            Map.of("alias", "inv", "datasourceId", "inventory", "tableName", "Inventory"),
                            Map.of("alias", "xp", "datasourceId", "file:sheet-prices", "tableName", "Prices")),
                    "sql", "SELECT inv.sku, inv.name, xp.price AS sheet_price FROM inv JOIN xp ON inv.sku = xp.sku"));
            assertEquals(201, viewRes.statusCode(), viewRes.body());
            QueryResult viewRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseA + "/datasheets/default/api/v1/views/inv-with-excel-prices/rows?sortBy=sku&sortDir=ASC").body(),
                    QueryResult.class);
            assertEquals(2, viewRows.rowCount());
            assertEquals(25.0, ((Number) viewRows.getRows().get(0).get("sheet_price")).doubleValue());
            assertEquals(99.5, ((Number) viewRows.getRows().get(1).get("sheet_price")).doubleValue());

            // Share file:sheet-prices via ds:// and link from cellB
            HttpResponse<String> expRes = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/resources", Map.of(
                    "resourceName", "shared-excel-prices",
                    "datasourceId", "file:sheet-prices",
                    "readOnly", false));
            assertEquals(201, expRes.statusCode(), expRes.body());

            HttpResponse<String> linkRes = sendJson(http, "POST", baseB + "/datasheets/default/api/v1/ds", Map.of(
                    "id", "remote-prices",
                    "resourceUri", "ds://file-cell-a/datasheets/default/resources/shared-excel-prices",
                    "peerBaseUrl", baseA,
                    "readOnly", false));
            assertEquals(201, linkRes.statusCode(), linkRes.body());
            assertEquals(200, sendJson(http, "PATCH",
                    baseB + "/datasheets/default/api/v1/ds/remote-prices/tables/Prices/rows/SKU-1001",
                    Map.of("price", 30.0)).statusCode());

            // Direct ds:// link to file:csv-notes
            HttpResponse<String> linkDirect = sendJson(http, "POST", baseB + "/datasheets/default/api/v1/ds", Map.of(
                    "id", "direct-csv-notes",
                    "resourceUri", "ds://file-cell-a/datasheets/default/file:csv-notes/notes",
                    "peerBaseUrl", baseA,
                    "readOnly", false));
            assertEquals(201, linkDirect.statusCode(), linkDirect.body());
            QueryResult directRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseB + "/datasheets/default/api/v1/ds/direct-csv-notes/tables/notes/rows").body(),
                    QueryResult.class);
            assertEquals("Initial note", directRows.getRows().getFirst().get("note"));

            // cell:system Datasources & Datasheets reflect FILE datasources
            String sysDsBody = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Datasources/rows").body();
            assertTrue(sysDsBody.contains("file:sheet-prices"));
            assertTrue(sysDsBody.contains("\"kind\":\"FILE\""));
            String sysSheetsBody = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Datasheets/rows").body();
            assertTrue(sysSheetsBody.contains("\"fileCount\":2"), sysSheetsBody);

            // Rename file:sheet-prices -> file:workbook-prices, verify reference updates & 410 Gone
            HttpResponse<String> renRes = sendJson(http, "POST",
                    baseA + "/datasheets/default/api/v1/files/sheet-prices/rename",
                    Map.of("newId", "workbook-prices"));
            assertEquals(200, renRes.statusCode(), renRes.body());
            assertTrue(JsonSupport.MAPPER.readTree(renRes.body()).path("updatedReferences").path("total").asInt() >= 3);
            assertEquals(410, sendGet(http, baseA + "/datasheets/default/api/v1/files/sheet-prices/tables").statusCode());

            // MCP resources/list and resources/read for file:workbook-prices
            JsonNode resList = callMcpMethod(http, baseA, "resources/list", Map.of());
            assertTrue(resList.toString().contains("ds://file-cell-a/datasheets/default/file:workbook-prices/Prices/rows"));
            JsonNode resRead = callMcpMethod(http, baseA, "resources/read",
                    Map.of("uri", "ds://file-cell-a/datasheets/default/file:workbook-prices/Prices/rows"));
            assertTrue(resRead.toString().contains("SKU-1001"));

            // MCP add_column on update-able file:csv-notes (no type required)
            JsonNode mcpAddCol = callMcpMethod(http, baseA, "tools/call", Map.of(
                    "name", "add_column",
                    "arguments", Map.of(
                            "datasourceId", "file:csv-notes",
                            "tableName", "notes",
                            "name", "author",
                            "defaultValue", "dave")));
            assertTrue(mcpAddCol.toString().contains("author"), mcpAddCol.toString());

            // Clone Datasheet workspace and verify portable file datasources were cloned
            HttpResponse<String> cloneRes = sendJson(http, "POST", baseA + "/api/v1/datasheets", Map.of(
                    "id", "cloned-ws",
                    "name", "Cloned With Files",
                    "cloneFromId", "default"));
            assertEquals(201, cloneRes.statusCode(), cloneRes.body());
            assertTrue(Files.isRegularFile(cellADir.resolve("datasheets/cloned-ws/files/prices.xlsx")));
            assertTrue(Files.isRegularFile(cellADir.resolve("datasheets/cloned-ws/files/notes.csv")));
        }

            // Restart cellA and verify persisted file datasources survive restart
        try (CellEngineServer restarted = new CellEngineServer(new CellConfig("file-cell-a", "127.0.0.1", 0, cellADir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();
            String infoBody = sendGet(http, baseUrl + "/datasheets/default/api/v1/info").body();
            assertTrue(infoBody.contains("file:workbook-prices"), infoBody);
            assertTrue(infoBody.contains("file:csv-notes"), infoBody);
        }
    }

    @Test
    void txtFileDatasourceReadOnlyAndUpdateAbleModes(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-txt");
        Path dataFiles = tempDir.resolve("txt-files");
        Files.createDirectories(dataFiles);

        Path roTxtPath = dataFiles.resolve("server-log.txt");
        Files.writeString(roTxtPath, "\uFEFFalpha line\n\n42\nomega line\n", StandardCharsets.UTF_8);

        Path rwTxtPath = dataFiles.resolve("todo-lines.txt");
        Files.writeString(rwTxtPath, "Buy milk\nWrite tests\n", StandardCharsets.UTF_8);

        CellConfig cfg = new CellConfig("txt-cell", "127.0.0.1", 0, cellDir, false, null);
        try (CellEngineServer server = new CellEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Directory browse & probe include .txt
            HttpResponse<String> browseRes = sendGet(http, baseUrl + "/datasheets/default/api/v1/files/browse?dir=" + java.net.URLEncoder.encode(dataFiles.toString(), StandardCharsets.UTF_8));
            assertEquals(200, browseRes.statusCode(), browseRes.body());
            assertTrue(browseRes.body().contains("server-log.txt"), browseRes.body());

            HttpResponse<String> probeRes = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/probe", Map.of(
                    "filePath", roTxtPath.toString()));
            assertEquals(200, probeRes.statusCode(), probeRes.body());
            JsonNode probeJson = JsonSupport.MAPPER.readTree(probeRes.body());
            assertEquals("TXT", probeJson.path("format").asText());
            assertEquals(0, probeJson.path("sheets").size());

            // 1. Register read-only .txt file
            HttpResponse<String> regRo = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "log-ro",
                    "filePath", roTxtPath.toString(),
                    "readOnly", true));
            assertEquals(201, regRo.statusCode(), regRo.body());
            JsonNode roJson = JsonSupport.MAPPER.readTree(regRo.body());
            assertEquals("TXT", roJson.path("format").asText());
            assertEquals(List.of("server-log"), JsonSupport.MAPPER.convertValue(roJson.path("tables"), List.class));

            TableMetadata roSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/log-ro/tables/server-log/schema").body(),
                    TableMetadata.class);
            assertEquals("TXT_FILE", roSchema.tableType());
            assertFalse(roSchema.canAddColumns());
            assertTrue(roSchema.primaryKeyColumns().isEmpty());
            assertEquals(1, roSchema.columns().size());
            ColumnMetadata roCol = roSchema.columns().getFirst();
            assertEquals("line", roCol.name());
            assertEquals(DatasheetType.STRING, roCol.datasheetType());
            assertFalse(roCol.editable());

            QueryResult roRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/log-ro/tables/server-log/rows?includeTotal=true").body(),
                    QueryResult.class);
            assertEquals(4L, roRows.getPageInfo().totalCount());
            assertEquals(List.of("line"), roRows.getColumns());
            assertEquals("alpha line", roRows.getRows().get(0).get("line"));
            assertEquals("", roRows.getRows().get(1).get("line"));
            assertEquals("42", roRows.getRows().get(2).get("line"));
            assertEquals("omega line", roRows.getRows().get(3).get("line"));

            // Read-only .txt rejects mutations (both row and raw text)
            assertEquals(403, sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/log-ro/tables/server-log/rows",
                    Map.of("line", "blocked")).statusCode());
            assertEquals(403, sendJson(http, "PUT", baseUrl + "/datasheets/default/api/v1/files/log-ro/text",
                    Map.of("content", "blocked")).statusCode());
            HttpResponse<String> roTextRes = sendGet(http, baseUrl + "/datasheets/default/api/v1/files/log-ro/text");
            assertEquals(200, roTextRes.statusCode(), roTextRes.body());
            JsonNode roTextJson = JsonSupport.MAPPER.readTree(roTextRes.body());
            assertEquals("alpha line\n\n42\nomega line\n", roTextJson.path("content").asText());
            assertTrue(roTextJson.path("readOnly").asBoolean());

            // 2. Register update-able .txt file
            HttpResponse<String> regRw = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "todo-rw",
                    "filePath", rwTxtPath.toString(),
                    "readOnly", false));
            assertEquals(201, regRw.statusCode(), regRw.body());
            assertEquals("ROWS", JsonSupport.MAPPER.readTree(regRw.body()).path("txtMode").asText());

            TableMetadata rwSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/todo-rw/tables/todo-lines/schema").body(),
                    TableMetadata.class);
            assertEquals(1, rwSchema.columns().size());
            assertEquals("line", rwSchema.columns().getFirst().name());
            assertEquals(DatasheetType.STRING, rwSchema.columns().getFirst().datasheetType());
            assertTrue(rwSchema.columns().getFirst().editable());
            assertFalse(rwSchema.canAddColumns());

            // Adding a column to .txt is rejected
            assertEquals(400, sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/todo-rw/tables/todo-lines/columns",
                    Map.of("name", "extra")).statusCode());

            // Insert, update, delete rows
            HttpResponse<String> insRes = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/todo-rw/tables/todo-lines/rows",
                    Map.of("line", "Ship release"));
            assertEquals(201, insRes.statusCode(), insRes.body());

            HttpResponse<String> updRes = sendJson(http, "PATCH", baseUrl + "/datasheets/default/api/v1/files/todo-rw/tables/todo-lines/rows/2",
                    Map.of("line", "Write thorough tests"));
            assertEquals(200, updRes.statusCode(), updRes.body());

            HttpResponse<String> delRes = sendDelete(http, baseUrl + "/datasheets/default/api/v1/files/todo-rw/tables/todo-lines/rows/1");
            assertEquals(200, delRes.statusCode(), delRes.body());

            // Newline in 'line' value is rejected
            assertEquals(400, sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/todo-rw/tables/todo-lines/rows",
                    Map.of("line", "one\ntwo")).statusCode());

            List<String> diskLines = Files.readAllLines(rwTxtPath, StandardCharsets.UTF_8);
            assertEquals(List.of("Write thorough tests", "Ship release"), diskLines);

            // Switch txtMode to TEXT and edit raw text via /api/v1/files/:id/text
            HttpResponse<String> patchModeRes = sendJson(http, "PATCH", baseUrl + "/datasheets/default/api/v1/files/todo-rw",
                    Map.of("txtMode", "TEXT"));
            assertEquals(200, patchModeRes.statusCode(), patchModeRes.body());
            assertEquals("TEXT", JsonSupport.MAPPER.readTree(patchModeRes.body()).path("txtMode").asText());

            HttpResponse<String> putTextRes = sendJson(http, "PUT", baseUrl + "/datasheets/default/api/v1/files/todo-rw/text",
                    Map.of("content", "Edited line A\nEdited line B\nEdited line C\n"));
            assertEquals(200, putTextRes.statusCode(), putTextRes.body());
            assertEquals(3, JsonSupport.MAPPER.readTree(putTextRes.body()).path("lineCount").asInt());
            assertEquals(List.of("Edited line A", "Edited line B", "Edited line C"),
                    Files.readAllLines(rwTxtPath, StandardCharsets.UTF_8));

            // 3. Create-if-missing empty .txt file still exposes single 'line' STRING attribute
            HttpResponse<String> createEmpty = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "scratch-txt",
                    "filePath", "files/scratch.txt",
                    "createIfMissing", true));
            assertEquals(201, createEmpty.statusCode(), createEmpty.body());
            TableMetadata emptySchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/scratch-txt/tables/scratch/schema").body(),
                    TableMetadata.class);
            assertEquals(1, emptySchema.columns().size());
            assertEquals("line", emptySchema.columns().getFirst().name());
            assertEquals(DatasheetType.STRING, emptySchema.columns().getFirst().datasheetType());

            HttpResponse<String> insEmpty = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files/scratch-txt/tables/scratch/rows",
                    Map.of("line", "First line"));
            assertEquals(201, insEmpty.statusCode(), insEmpty.body());
            assertEquals(List.of("First line"), Files.readAllLines(cellDir.resolve("datasheets/default/files/scratch.txt")));
        }
    }

    @Test
    void excelStartRowAndColumnAndPerTabOffsetsSkipHeadingsAndLegends(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-excel-offsets");
        Path dataFiles = tempDir.resolve("excel-files");
        Files.createDirectories(dataFiles);

        // 1. Multi-tab .xlsx where Tab1 has 3 heading rows + 1 left legend column (startRow=4, startColumn=2)
        //    and Tab2 has 1 heading row + 2 left legend columns (startRow=2, startColumn=3)
        Path multiXlsx = dataFiles.resolve("report.xlsx");
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet tab1 = wb.createSheet("Quarterly");
            tab1.createRow(0).createCell(0).setCellValue("ACME CORP CONFIDENTIAL REPORT");
            tab1.createRow(1).createCell(0).setCellValue("Generated: 2026-12-15");
            Row r3 = tab1.createRow(3);
            r3.createCell(0).setCellValue("Legend:");
            r3.createCell(1).setCellValue("dept");
            r3.createCell(2).setCellValue("revenue");
            Row r4 = tab1.createRow(4);
            r4.createCell(0).setCellValue("North = US/CA");
            r4.createCell(1).setCellValue("North");
            r4.createCell(2).setCellValue(1200);
            Row r5 = tab1.createRow(5);
            r5.createCell(0).setCellValue("EMEA = EU/UK");
            r5.createCell(1).setCellValue("EMEA");
            r5.createCell(2).setCellValue(950);

            Sheet tab2 = wb.createSheet("Targets");
            tab2.createRow(0).createCell(0).setCellValue("Annual Targets Banner");
            Row t1 = tab2.createRow(1);
            t1.createCell(0).setCellValue("Key");
            t1.createCell(1).setCellValue("Notes");
            t1.createCell(2).setCellValue("year");
            t1.createCell(3).setCellValue("goal");
            Row t2 = tab2.createRow(2);
            t2.createCell(0).setCellValue("L1");
            t2.createCell(1).setCellValue("Baseline");
            t2.createCell(2).setCellValue(2026);
            t2.createCell(3).setCellValue(5000);

            try (OutputStream out = Files.newOutputStream(multiXlsx)) {
                wb.write(out);
            }
        }

        // 2. Legacy .xls single sheet with headings & left legend (startRow=3, startColumn="B")
        Path legacyXls = dataFiles.resolve("legacy-offset.xls");
        try (Workbook wb = new HSSFWorkbook()) {
            Sheet s = wb.createSheet("Ledger");
            s.createRow(0).createCell(0).setCellValue("Legacy Ledger");
            Row hr = s.createRow(2);
            hr.createCell(0).setCellValue("Code");
            hr.createCell(1).setCellValue("acct");
            hr.createCell(2).setCellValue("balance");
            Row dr = s.createRow(3);
            dr.createCell(0).setCellValue("L-1");
            dr.createCell(1).setCellValue("Cash");
            dr.createCell(2).setCellValue(420.5);
            try (OutputStream out = Files.newOutputStream(legacyXls)) {
                wb.write(out);
            }
        }

        try (CellEngineServer server = new CellEngineServer(
                new CellConfig("excel-offset-cell", "127.0.0.1", 0, cellDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Register multi-tab workbook with per-tab offsets
            HttpResponse<String> regMulti = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "report-wb",
                    "filePath", multiXlsx.toString(),
                    "readOnly", false,
                    "sheetOffsets", Map.of(
                            "Quarterly", Map.of("startRow", 4, "startColumn", 2),
                            "Targets", Map.of("startRow", 2, "startColumn", "C"))));
            assertEquals(201, regMulti.statusCode(), regMulti.body());
            JsonNode regNode = JsonSupport.MAPPER.readTree(regMulti.body());
            assertEquals(4, regNode.path("sheetOffsets").path("Quarterly").path("startRow").asInt());
            assertEquals(2, regNode.path("sheetOffsets").path("Quarterly").path("startColumn").asInt());
            assertEquals(2, regNode.path("sheetOffsets").path("Targets").path("startRow").asInt());
            assertEquals(3, regNode.path("sheetOffsets").path("Targets").path("startColumn").asInt());

            // Verify Quarterly reads only B4:C6
            QueryResult qRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/report-wb/tables/Quarterly/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("dept", "revenue"), qRows.getColumns());
            assertEquals(2, qRows.rowCount());
            assertEquals("North", qRows.getRows().get(0).get("dept"));
            assertEquals(1200L, ((Number) qRows.getRows().get(0).get("revenue")).longValue());
            assertEquals("EMEA", qRows.getRows().get(1).get("dept"));

            // Verify Targets reads only C2:D3
            QueryResult tRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/report-wb/tables/Targets/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("year", "goal"), tRows.getColumns());
            assertEquals(1, tRows.rowCount());
            assertEquals(2026L, ((Number) tRows.getRows().getFirst().get("year")).longValue());
            assertEquals(5000L, ((Number) tRows.getRows().getFirst().get("goal")).longValue());

            // Insert, update, add column, and delete on Quarterly; confirm headings & left legend survive intact
            assertEquals(201, sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/report-wb/tables/Quarterly/rows",
                    Map.of("dept", "APAC", "revenue", 800)).statusCode());
            assertEquals(200, sendJson(http, "PATCH",
                    baseUrl + "/datasheets/default/api/v1/files/report-wb/tables/Quarterly/rows/1",
                    Map.of("revenue", 1350)).statusCode());
            assertEquals(201, sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/report-wb/tables/Quarterly/columns",
                    Map.of("name", "status", "defaultValue", "active")).statusCode());
            assertEquals(200, sendDelete(http,
                    baseUrl + "/datasheets/default/api/v1/files/report-wb/tables/Quarterly/rows/2").statusCode());

            QueryResult qAfter = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/report-wb/tables/Quarterly/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("dept", "revenue", "status"), qAfter.getColumns());
            assertEquals(2, qAfter.rowCount());
            assertEquals("North", qAfter.getRows().getFirst().get("dept"));
            assertEquals(1350L, ((Number) qAfter.getRows().getFirst().get("revenue")).longValue());
            assertEquals("active", qAfter.getRows().getFirst().get("status"));
            assertEquals("APAC", qAfter.getRows().get(1).get("dept"));
            assertEquals(800L, ((Number) qAfter.getRows().get(1).get("revenue")).longValue());

            try (InputStream in = Files.newInputStream(multiXlsx);
                 Workbook wb = WorkbookFactory.create(in)) {
                Sheet s = wb.getSheet("Quarterly");
                assertEquals("ACME CORP CONFIDENTIAL REPORT", s.getRow(0).getCell(0).getStringCellValue());
                assertEquals("Generated: 2026-12-15", s.getRow(1).getCell(0).getStringCellValue());
                assertEquals("Legend:", s.getRow(3).getCell(0).getStringCellValue());
                assertEquals("North = US/CA", s.getRow(4).getCell(0).getStringCellValue());
                assertEquals("EMEA = EU/UK", s.getRow(5).getCell(0).getStringCellValue());
                assertEquals("status", s.getRow(3).getCell(3).getStringCellValue());
            }

            // Register splitSheets with per-tab offsets and verify each split datasource gets its tab's startRow/startColumn
            HttpResponse<String> regSplit = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "split-rep",
                    "filePath", multiXlsx.toString(),
                    "splitSheets", true,
                    "sheetOffsets", Map.of(
                            "Quarterly", Map.of("startRow", 4, "startColumn", 2),
                            "Targets", Map.of("startRow", 2, "startColumn", 3))));
            assertEquals(201, regSplit.statusCode(), regSplit.body());
            QueryResult splitTargets = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/split-rep-Targets/tables/Targets/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("year", "goal"), splitTargets.getColumns());
            assertEquals(5000L, ((Number) splitTargets.getRows().getFirst().get("goal")).longValue());

            // Register legacy .xls via MCP with startRow & startColumn letter
            JsonNode mcpReg = callMcpTool(http, baseUrl, "register_file_datasource", Map.of(
                    "id", "legacy-off",
                    "filePath", legacyXls.toString(),
                    "startRow", 3,
                    "startColumn", "B"));
            assertFalse(mcpReg.path("isError").asBoolean(false), mcpReg.toString());
            QueryResult ledgerRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/legacy-off/tables/Ledger/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("acct", "balance"), ledgerRows.getColumns());
            assertEquals("Cash", ledgerRows.getRows().getFirst().get("acct"));
            assertEquals(420.5, ((Number) ledgerRows.getRows().getFirst().get("balance")).doubleValue(), 0.001);
        }

        // Verify sheetOffsets & startRow/startColumn persist across restart
        try (CellEngineServer restarted = new CellEngineServer(
                new CellConfig("excel-offset-cell", "127.0.0.1", 0, cellDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();

            QueryResult tRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/report-wb/tables/Targets/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("year", "goal"), tRows.getColumns());
            assertEquals(5000L, ((Number) tRows.getRows().getFirst().get("goal")).longValue());

            QueryResult ledgerRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/legacy-off/tables/Ledger/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("acct", "balance"), ledgerRows.getColumns());
        }
    }

    @Test
    void multiTabWorkbookHasHeaderAppliesAfterRowOffset(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-multi-hdr");
        Path xlsxPath = tempDir.resolve("multi-hdr.xlsx");
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet s1 = wb.createSheet("Alpha");
            s1.createRow(0).createCell(0).setCellValue("Alpha Report Banner");
            s1.createRow(1).createCell(0).setCellValue("Subtitle");
            Row h1 = s1.createRow(2);
            h1.createCell(0).setCellValue("sku");
            h1.createCell(1).setCellValue("price");
            Row d1 = s1.createRow(3);
            d1.createCell(0).setCellValue("A-1");
            d1.createCell(1).setCellValue(12.5);

            Sheet s2 = wb.createSheet("Beta");
            s2.createRow(0).createCell(0).setCellValue("Beta Banner 1");
            s2.createRow(1).createCell(0).setCellValue("Beta Banner 2");
            s2.createRow(2).createCell(0).setCellValue("Beta Banner 3");
            Row h2 = s2.createRow(3);
            h2.createCell(0).setCellValue("region");
            h2.createCell(1).setCellValue("units");
            Row d2 = s2.createRow(4);
            d2.createCell(0).setCellValue("West");
            d2.createCell(1).setCellValue(99);

            try (OutputStream out = Files.newOutputStream(xlsxPath)) {
                wb.write(out);
            }
        }

        try (CellEngineServer server = new CellEngineServer(
                new CellConfig("multi-hdr-cell", "127.0.0.1", 0, cellDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. hasHeader = true: headers come from startRow (row 3 on Alpha, row 4 on Beta), NOT row 1
            HttpResponse<String> reg = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "multi-hdr",
                    "filePath", xlsxPath.toString(),
                    "hasHeader", true,
                    "sheetOffsets", Map.of(
                            "Alpha", Map.of("startRow", 3),
                            "Beta", Map.of("startRow", 4))));
            assertEquals(201, reg.statusCode(), reg.body());

            QueryResult alphaRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Alpha/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("sku", "price"), alphaRows.getColumns());
            assertEquals(1, alphaRows.rowCount());
            assertEquals("A-1", alphaRows.getRows().getFirst().get("sku"));

            QueryResult betaRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Beta/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("region", "units"), betaRows.getColumns());
            assertEquals(1, betaRows.rowCount());
            assertEquals("West", betaRows.getRows().getFirst().get("region"));

            // 2. hasHeader = false: synthetic col_1/col_2 headers, and data starts at startRow (NOT row 1)
            HttpResponse<String> patchNoHdr = sendJson(http, "PATCH", baseUrl + "/datasheets/default/api/v1/files/multi-hdr",
                    Map.of("hasHeader", false));
            assertEquals(200, patchNoHdr.statusCode(), patchNoHdr.body());

            QueryResult alphaNoHdr = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Alpha/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("col_1", "col_2"), alphaNoHdr.getColumns());
            assertEquals(2, alphaNoHdr.rowCount());
            assertEquals("sku", alphaNoHdr.getRows().get(0).get("col_1"));
            assertEquals("A-1", alphaNoHdr.getRows().get(1).get("col_1"));

            QueryResult betaNoHdr = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Beta/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("col_1", "col_2"), betaNoHdr.getColumns());
            assertEquals(2, betaNoHdr.rowCount());
            assertEquals("region", betaNoHdr.getRows().get(0).get("col_1"));
            assertEquals("West", betaNoHdr.getRows().get(1).get("col_1"));

            // 3. Mixed per-tab hasHeader: Alpha has headers (true), Beta does NOT (false)
            HttpResponse<String> patchMixed = sendJson(http, "PATCH", baseUrl + "/datasheets/default/api/v1/files/multi-hdr", Map.of(
                    "hasHeader", true,
                    "sheetOffsets", Map.of(
                            "Alpha", Map.of("startRow", 3, "hasHeader", true),
                            "Beta", Map.of("startRow", 5, "hasHeader", false))));
            assertEquals(200, patchMixed.statusCode(), patchMixed.body());

            TableMetadata alphaMixedSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Alpha/schema").body(),
                    TableMetadata.class);
            assertTrue(alphaMixedSchema.canAddColumns());
            QueryResult alphaMixedRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Alpha/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("sku", "price"), alphaMixedRows.getColumns());
            assertEquals(1, alphaMixedRows.rowCount());
            assertEquals("A-1", alphaMixedRows.getRows().getFirst().get("sku"));

            TableMetadata betaMixedSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Beta/schema").body(),
                    TableMetadata.class);
            assertFalse(betaMixedSchema.canAddColumns());
            assertEquals(400, sendJson(http, "POST",
                    baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Beta/columns",
                    Map.of("name", "blocked_col")).statusCode());
            QueryResult betaMixedRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/multi-hdr/tables/Beta/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("col_1", "col_2"), betaMixedRows.getColumns());
            assertEquals(1, betaMixedRows.rowCount());
            assertEquals("West", betaMixedRows.getRows().getFirst().get("col_1"));

            // 4. Split-sheets inherits per-tab hasHeader onto each split datasource
            HttpResponse<String> regSplitMixed = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "split-hdr",
                    "filePath", xlsxPath.toString(),
                    "splitSheets", true,
                    "sheetOffsets", Map.of(
                            "Alpha", Map.of("startRow", 3, "hasHeader", true),
                            "Beta", Map.of("startRow", 5, "hasHeader", false))));
            assertEquals(201, regSplitMixed.statusCode(), regSplitMixed.body());
            QueryResult splitAlpha = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/split-hdr-Alpha/tables/Alpha/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("sku", "price"), splitAlpha.getColumns());
            QueryResult splitBeta = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/files/split-hdr-Beta/tables/Beta/rows").body(),
                    QueryResult.class);
            assertEquals(List.of("col_1", "col_2"), splitBeta.getColumns());
            assertEquals("West", splitBeta.getRows().getFirst().get("col_1"));
        }
    }

    @Test
    void viewsSupportSpreadsheetColumnNamesWithSpacesAndSpecialCharacters(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-spaces");
        Path xlsxPath = tempDir.resolve("sales_workbook.xlsx");
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet tx = wb.createSheet("Sales_Transactions");
            Row h1 = tx.createRow(0);
            h1.createCell(0).setCellValue("Transaction ID");
            h1.createCell(1).setCellValue("Order Count");
            h1.createCell(2).setCellValue("Unit Price ($)");
            h1.createCell(3).setCellValue("Col \"Quote\"");
            Row r1 = tx.createRow(1);
            r1.createCell(0).setCellValue("TX-100");
            r1.createCell(1).setCellValue(4);
            r1.createCell(2).setCellValue(12.5);
            r1.createCell(3).setCellValue("Alpha");
            Row r2 = tx.createRow(2);
            r2.createCell(0).setCellValue("TX-101");
            r2.createCell(1).setCellValue(9);
            r2.createCell(2).setCellValue(7.25);
            r2.createCell(3).setCellValue("Beta");

            try (OutputStream out = Files.newOutputStream(xlsxPath)) {
                wb.write(out);
            }
        }

        try (CellEngineServer server = new CellEngineServer(
                new CellConfig("spaces-cell", "127.0.0.1", 0, cellDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            HttpResponse<String> reg = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "sample_test_workbook",
                    "filePath", xlsxPath.toString()));
            assertEquals(201, reg.statusCode(), reg.body());

            List<Map<String, Object>> inputs = List.of(Map.of(
                    "alias", "test",
                    "datasourceId", "file:sample_test_workbook",
                    "tableName", "Sales_Transactions"));

            // 1. Preview Query on virtual CROSS_SOURCE_SQL view with spaces/quotes in column names
            HttpResponse<String> previewResp = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/views/preview", Map.of(
                    "id", "Blat",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", inputs,
                    "sql", "SELECT * FROM test",
                    "materialized", false));
            assertEquals(200, previewResp.statusCode(), previewResp.body());
            JsonNode previewJson = JsonSupport.MAPPER.readTree(previewResp.body());
            assertEquals(2, previewJson.path("rowCount").asInt());
            assertEquals("Transaction ID", previewJson.path("columns").get(0).asText());
            assertEquals("Order Count", previewJson.path("columns").get(1).asText());
            assertEquals("Unit Price ($)", previewJson.path("columns").get(2).asText());
            assertEquals("Col \"Quote\"", previewJson.path("columns").get(3).asText());

            // 2. Create virtual view, inspect schema, list/sort/filter rows, and recompute/refresh
            HttpResponse<String> createVirtual = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "Blat",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", inputs,
                    "sql", "SELECT * FROM test",
                    "materialized", false,
                    "readOnly", true));
            assertEquals(201, createVirtual.statusCode(), createVirtual.body());

            TableMetadata virtualSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/views/Blat/schema").body(),
                    TableMetadata.class);
            assertEquals(4, virtualSchema.columns().size());
            assertEquals("Transaction ID", virtualSchema.columns().getFirst().name());

            HttpResponse<String> refreshVirtual = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/views/Blat/refresh", Map.of());
            assertEquals(200, refreshVirtual.statusCode(), refreshVirtual.body());

            QueryResult virtualSorted = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/views/Blat/rows?sortBy=Order%20Count&sortDir=DESC").body(),
                    QueryResult.class);
            assertEquals(2, virtualSorted.rowCount());
            assertEquals("TX-101", virtualSorted.getRows().getFirst().get("Transaction ID"));

            // 3. Create materialized & editable view with explicit PK column containing a space
            HttpResponse<String> createMat = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "Blat_Mat",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", inputs,
                    "sql", "SELECT \"Transaction ID\", \"Order Count\", \"Unit Price ($)\" FROM test",
                    "primaryKeyColumn", "Transaction ID",
                    "materialized", true,
                    "editable", true,
                    "readOnly", false));
            assertEquals(201, createMat.statusCode(), createMat.body());

            TableMetadata matSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/views/Blat_Mat/schema").body(),
                    TableMetadata.class);
            assertEquals(List.of("Transaction ID"), matSchema.primaryKeyColumns());

            // List, sort, filter, and refresh materialized view via JdbcDataService
            QueryResult matRows = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseUrl + "/datasheets/default/api/v1/views/Blat_Mat/rows?sortBy=Order%20Count&sortDir=DESC&filter=9&filterColumn=Order%20Count").body(),
                    QueryResult.class);
            assertEquals(1, matRows.rowCount());
            assertEquals("TX-101", matRows.getRows().getFirst().get("Transaction ID"));

            // Insert, update, and delete on materialized editable view with spaced PK & columns
            HttpResponse<String> insResp = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/views/Blat_Mat/rows", Map.of(
                    "Transaction ID", "TX-102",
                    "Order Count", 15,
                    "Unit Price ($)", 3.5));
            assertEquals(201, insResp.statusCode(), insResp.body());

            HttpResponse<String> updResp = sendJson(http, "PATCH", baseUrl + "/datasheets/default/api/v1/views/Blat_Mat/rows/TX-102", Map.of(
                    "Order Count", 18));
            assertEquals(200, updResp.statusCode(), updResp.body());

            HttpResponse<String> delResp = sendDelete(http, baseUrl + "/datasheets/default/api/v1/views/Blat_Mat/rows/TX-102");
            assertEquals(200, delResp.statusCode(), delResp.body());

            HttpResponse<String> refreshMat = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/views/Blat_Mat/refresh", Map.of());
            assertEquals(200, refreshMat.statusCode(), refreshMat.body());

            // 4. Query across views using /api/v1/views/query
            HttpResponse<String> queryViewsResp = sendJson(http, "POST", baseUrl + "/datasheets/default/api/v1/views/query", Map.of(
                    "sql", "SELECT \"Transaction ID\", \"Order Count\" FROM \"Blat\" WHERE \"Order Count\" > 5"));
            assertEquals(200, queryViewsResp.statusCode(), queryViewsResp.body());
            QueryResult queryResult = JsonSupport.MAPPER.readValue(queryViewsResp.body(), QueryResult.class);
            assertEquals(1, queryResult.rowCount());
            assertEquals("TX-101", queryResult.getRows().getFirst().get("Transaction ID"));
        }
    }

    private static void createSampleWorkbook(Path target, boolean legacyXls) throws Exception {
        try (Workbook wb = legacyXls ? new HSSFWorkbook() : new XSSFWorkbook()) {
            Sheet items = wb.createSheet("Items");
            CellStyle boldStyle = wb.createCellStyle();
            Font boldFont = wb.createFont();
            boldFont.setBold(true);
            boldStyle.setFont(boldFont);

            Row header = items.createRow(0);
            String[] cols = {"id", "name", "qty", "price", "active", "added"};
            for (int c = 0; c < cols.length; c++) {
                Cell cell = header.createCell(c);
                cell.setCellValue(cols[c]);
                cell.setCellStyle(boldStyle);
            }

            CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));

            Row r1 = items.createRow(1);
            r1.createCell(0).setCellValue(1);
            r1.createCell(1).setCellValue("Alpha");
            r1.createCell(2).setCellValue(10);
            r1.createCell(3).setCellValue(19.99);
            r1.createCell(4).setCellValue(true);
            Cell d1 = r1.createCell(5);
            d1.setCellValue(LocalDate.of(2026, 1, 10));
            d1.setCellStyle(dateStyle);

            Row r2 = items.createRow(2);
            r2.createCell(0).setCellValue(2);
            r2.createCell(1).setCellValue("Beta");
            r2.createCell(2).setCellValue(5);
            r2.createCell(3).setCellValue(49.50);
            r2.createCell(4).setCellValue(false);
            Cell d2 = r2.createCell(5);
            d2.setCellValue(LocalDate.of(2026, 2, 20));
            d2.setCellStyle(dateStyle);

            Sheet notes = wb.createSheet("Notes");
            Row nh = notes.createRow(0);
            nh.createCell(0).setCellValue("a");
            nh.createCell(1).setCellValue("b");
            nh.createCell(2).setCellValue("sum_val");
            Row nr = notes.createRow(1);
            nr.createCell(0).setCellValue(12);
            nr.createCell(1).setCellValue(18);
            nr.createCell(2).setCellFormula("A2+B2");

            try (OutputStream out = Files.newOutputStream(target)) {
                wb.write(out);
            }
        }
    }

    private static HttpResponse<String> sendGet(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> sendDelete(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> sendJson(HttpClient http, String method, String url, Object payload) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(payload);
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode callMcpTool(HttpClient http, String baseUrl, String toolName, Map<String, Object> args) throws Exception {
        JsonNode result = callMcpMethod(http, baseUrl, "tools/call", Map.of("name", toolName, "arguments", args));
        return result.path("result");
    }

    private static JsonNode callMcpMethod(HttpClient http, String baseUrl, String method, Map<String, Object> params) throws Exception {
        HttpResponse<String> resp = sendJson(http, "POST", baseUrl + "/mcp", Map.of(
                "jsonrpc", "2.0",
                "id", 1,
                "method", method,
                "params", params));
        assertEquals(200, resp.statusCode(), resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }
}
