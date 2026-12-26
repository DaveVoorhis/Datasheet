package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.ColorScheme;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.server.SiteEngineServer;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatastoreMigrationSqlViewsAndProceduresTest {

    private static Playwright playwright;
    private static Browser browser;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }

    @AfterAll
    static void closeBrowser() {
        if (browser != null) {
            browser.close();
        }
        if (playwright != null) {
            playwright.close();
        }
    }

    @Test
    void liquibaseTracksMigratorDdlAndSupportsAuditExportAndRevert(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path srcSqlite = tempDir.resolve("src.db");
        Path tgtSqlite = tempDir.resolve("tgt.db");

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + srcSqlite);
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
            st.execute("""
                    CREATE TABLE Customers (
                        id INTEGER PRIMARY KEY,
                        email TEXT NOT NULL
                    )""");
            st.execute("""
                    CREATE TABLE Orders (
                        id INTEGER PRIMARY KEY,
                        customer_id INTEGER NOT NULL,
                        total REAL NOT NULL,
                        FOREIGN KEY (customer_id) REFERENCES Customers(id) ON DELETE CASCADE
                    )""");
            st.execute("CREATE UNIQUE INDEX idx_cust_email ON Customers(email)");
            st.execute("INSERT INTO Customers (id, email) VALUES (1, 'a@example.com')");
            st.execute("INSERT INTO Orders (id, customer_id, total) VALUES (10, 1, 42.50)");
        }

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("lb-mig-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "src-lb", "jdbcUrl", "jdbc:sqlite:" + srcSqlite.toAbsolutePath())).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "tgt-lb", "jdbcUrl", "jdbc:sqlite:" + tgtSqlite.toAbsolutePath())).statusCode());

            HttpResponse<String> copyResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/src-lb/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-lb"));
            assertEquals(200, copyResp.statusCode(), copyResp.body());
            JsonNode copyJson = JsonSupport.MAPPER.readTree(copyResp.body());
            JsonNode changeSetIds = copyJson.path("liquibaseChangeSetIds");
            assertTrue(changeSetIds.isArray() && changeSetIds.size() >= 3,
                    "Expected Liquibase changeSet IDs for tables/index/FK: " + copyJson.toPrettyString());

            // Verify DATABASECHANGELOG actually contains applied changeSets
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + tgtSqlite);
                 Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM DATABASECHANGELOG")) {
                assertTrue(rs.next());
                assertTrue(rs.getInt(1) >= changeSetIds.size(), "Expected DATABASECHANGELOG rows >= " + changeSetIds.size());
            }

            // Inspect migrations list, audit, and export XML
            JsonNode listJson = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/tgt-lb/migrations");
            String historyStr = listJson.toString();
            assertTrue(historyStr.contains("CREATE_TABLE"), "Missing CREATE_TABLE in history: " + historyStr);
            assertTrue(historyStr.contains("CREATE_INDEX"), "Missing CREATE_INDEX in history: " + historyStr);

            JsonNode auditJson = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/tgt-lb/migrations/audit");
            assertNotNull(auditJson);

            JsonNode exportJson = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/tgt-lb/migrations/export?targetDbms=sqlite");
            String exportedXml = exportJson.path("changelogXml").asText();
            assertTrue(exportedXml.contains("<changeSet"), "Expected <changeSet in export XML: " + exportedXml);
            assertTrue(exportedXml.contains("Customers"), "Expected Customers in export XML");
            assertTrue(exportedXml.contains("Orders"), "Expected Orders in export XML");

            // Revert all migrator changeSets in reverse order
            List<String> ids = new ArrayList<>();
            changeSetIds.forEach(n -> ids.add(n.asText()));
            for (int i = ids.size() - 1; i >= 0; i--) {
                HttpResponse<String> revResp = postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/tgt-lb/migrations/" + ids.get(i) + "/revert",
                        Map.of());
                assertEquals(200, revResp.statusCode(), "Failed reverting " + ids.get(i) + ": " + revResp.body());
            }

            JsonNode remainingTables = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/tgt-lb/tables").path("tables");
            assertEquals(0, remainingTables.size(), "Expected all migrated tables dropped after reverting changeSets: " + remainingTables);
        }
    }

    @Test
    void nonSqlSourcesToSqlTableNewSqlDbAndFileDatasource(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path csvDir = tempDir.resolve("files");
        Files.createDirectories(csvDir);
        Path salesCsv = csvDir.resolve("sales.csv");
        Files.writeString(salesCsv, "sku,qty,price\nWIDGET-1,5,19.99\nWIDGET-2,10,9.50\n", StandardCharsets.UTF_8);

        Path targetSqlite = tempDir.resolve("target.db");
        Path newAutoDb = tempDir.resolve("auto_created.db");
        Path exportedCsv = tempDir.resolve("exported_suppliers.csv");
        Path exportedXlsx = tempDir.resolve("exported_inventory.xlsx");

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("nonsql-mig-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "tgt-sql", "jdbcUrl", "jdbc:sqlite:" + targetSqlite.toAbsolutePath())).statusCode());

            HttpResponse<String> regFile = postJson(http, baseUrl + "/datasheets/default/api/v1/files", Map.of(
                    "id", "sales-csv",
                    "filePath", salesCsv.toAbsolutePath().toString(),
                    "format", "CSV",
                    "hasHeader", true));
            assertEquals(201, regFile.statusCode(), regFile.body());

            // 1. File CSV -> SQL table via Liquibase with columnOverrides (rename + type override)
            HttpResponse<String> csvMigResp = postJson(http, baseUrl + "/datasheets/default/api/v1/migrator/execute", Map.of(
                    "scope", "TABLE",
                    "mode", "COPY",
                    "targetKind", "SQL_TABLE",
                    "sourceDatasourceId", "file:sales-csv",
                    "sourceTable", "sales",
                    "targetDatasourceId", "tgt-sql",
                    "targetTable", "ImportedSales",
                    "columnOverrides", List.of(
                            Map.of("sourceColumn", "sku", "targetName", "product_sku", "datasheetType", "STRING", "primaryKey", true, "nullable", false),
                            Map.of("sourceColumn", "qty", "targetName", "quantity", "datasheetType", "INTEGER"),
                            Map.of("sourceColumn", "price", "targetName", "unit_price", "datasheetType", "DECIMAL"))));
            assertEquals(200, csvMigResp.statusCode(), csvMigResp.body());
            JsonNode csvMig = JsonSupport.MAPPER.readTree(csvMigResp.body());
            assertEquals(2L, csvMig.path("totalRowsCopied").asLong());
            assertFalse(csvMig.path("liquibaseChangeSetIds").isEmpty());

            JsonNode importedSchema = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/tgt-sql/tables/ImportedSales/schema");
            assertEquals("INTEGER", findCol(importedSchema, "quantity").path("datasheetType").asText());
            assertTrue(findCol(importedSchema, "product_sku").path("primaryKey").asBoolean());
            JsonNode importedRows = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/tgt-sql/tables/ImportedSales/rows").path("rows");
            assertEquals(2, importedRows.size());
            assertEquals("WIDGET-1", importedRows.get(0).path("product_sku").asText());

            // 2. Programmatic prog:fx-rates -> SQL table via Liquibase
            JsonNode fxTables = getJson(http, baseUrl + "/datasheets/default/api/v1/programmatic/fx-rates/tables").path("tables");
            String fxTable = fxTables.get(0).asText();
            HttpResponse<String> progMigResp = postJson(http, baseUrl + "/datasheets/default/api/v1/migrator/execute", Map.of(
                    "scope", "TABLE",
                    "mode", "COPY",
                    "targetKind", "SQL_TABLE",
                    "sourceDatasourceId", "prog:fx-rates",
                    "sourceTable", fxTable,
                    "targetDatasourceId", "tgt-sql",
                    "targetTable", "FxRatesSnapshot"));
            assertEquals(200, progMigResp.statusCode(), progMigResp.body());
            JsonNode progMig = JsonSupport.MAPPER.readTree(progMigResp.body());
            assertTrue(progMig.path("totalRowsCopied").asLong() > 0);
            assertFalse(progMig.path("liquibaseChangeSetIds").isEmpty());

            // 3. Existing datastore -> NEW_SQL_DATABASE (auto-registered & populated)
            HttpResponse<String> newDbResp = postJson(http, baseUrl + "/datasheets/default/api/v1/migrator/execute", Map.of(
                    "scope", "TABLE",
                    "mode", "COPY",
                    "targetKind", "NEW_SQL_DATABASE",
                    "sourceDatasourceId", "inventory",
                    "sourceTable", "Suppliers",
                    "targetTable", "SuppliersSnap",
                    "newSqlDatabase", Map.of(
                            "id", "fresh-suppliers-db",
                            "jdbcUrl", "jdbc:sqlite:" + newAutoDb.toAbsolutePath())));
            assertEquals(200, newDbResp.statusCode(), newDbResp.body());
            JsonNode newDbJson = JsonSupport.MAPPER.readTree(newDbResp.body());
            assertEquals("fresh-suppliers-db", newDbJson.path("createdDatasourceId").asText());
            assertTrue(server.getCatalog().exists("fresh-suppliers-db"));
            assertFalse(getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fresh-suppliers-db/tables/SuppliersSnap/rows")
                    .path("rows").isEmpty());

            // 4. SQL table -> FILE_DATASOURCE (CSV single-table)
            HttpResponse<String> csvExpResp = postJson(http, baseUrl + "/datasheets/default/api/v1/migrator/execute", Map.of(
                    "scope", "TABLE",
                    "mode", "COPY",
                    "targetKind", "FILE_DATASOURCE",
                    "sourceDatasourceId", "inventory",
                    "sourceTable", "Suppliers",
                    "newFileTarget", Map.of(
                            "id", "suppliers-export",
                            "filePath", exportedCsv.toAbsolutePath().toString(),
                            "format", "CSV",
                            "hasHeader", true)));
            assertEquals(200, csvExpResp.statusCode(), csvExpResp.body());
            assertTrue(Files.exists(exportedCsv));
            assertTrue(Files.size(exportedCsv) > 10);

            // 5. Multi-table SQL DB -> FILE_DATASOURCE (CSV rejected; XLSX multi-sheet succeeds)
            HttpResponse<String> badCsvResp = postJson(http, baseUrl + "/datasheets/default/api/v1/migrator/plan", Map.of(
                    "scope", "DATABASE",
                    "mode", "COPY",
                    "targetKind", "FILE_DATASOURCE",
                    "sourceDatasourceId", "inventory",
                    "newFileTarget", Map.of(
                            "id", "bad-csv",
                            "filePath", tempDir.resolve("bad.csv").toAbsolutePath().toString(),
                            "format", "CSV")));
            assertEquals(200, badCsvResp.statusCode(), badCsvResp.body());
            assertFalse(JsonSupport.MAPPER.readTree(badCsvResp.body()).path("canExecute").asBoolean(),
                    "Multi-table CSV export must be blocked: " + badCsvResp.body());

            HttpResponse<String> xlsxResp = postJson(http, baseUrl + "/datasheets/default/api/v1/migrator/execute", Map.of(
                    "scope", "DATABASE",
                    "mode", "COPY",
                    "targetKind", "FILE_DATASOURCE",
                    "sourceDatasourceId", "inventory",
                    "newFileTarget", Map.of(
                            "id", "inv-workbook",
                            "filePath", exportedXlsx.toAbsolutePath().toString(),
                            "format", "XLSX",
                            "hasHeader", true)));
            assertEquals(200, xlsxResp.statusCode(), xlsxResp.body());
            assertTrue(Files.exists(exportedXlsx));
            try (InputStream in = Files.newInputStream(exportedXlsx);
                 Workbook wb = WorkbookFactory.create(in)) {
                assertEquals(6, wb.getNumberOfSheets(), "Expected 6 sheets in exported XLSX workbook");
            }
        }
    }

    @Test
    void sqlViewsCrudPreviewAndLiquibaseRevert(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path sqlitePath = tempDir.resolve("views_sqlite.db");
        Path h2Path = tempDir.resolve("views_h2");

        for (String[] pair : List.of(
                new String[]{"v-sqlite", "jdbc:sqlite:" + sqlitePath.toAbsolutePath(), ""},
                new String[]{"v-h2", "jdbc:h2:file:" + h2Path.toAbsolutePath() + ";MODE=PostgreSQL", "org.h2.Driver"})) {
            try (Connection conn = DriverManager.getConnection(pair[1], pair[2].isEmpty() ? null : "sa", pair[2].isEmpty() ? null : "");
                 Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE Items (id INTEGER PRIMARY KEY, name TEXT NOT NULL, price REAL NOT NULL)");
                st.execute("INSERT INTO Items (id, name, price) VALUES (1, 'Cheap', 5.0), (2, 'Pricey', 50.0)");
            }
        }

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("views-crud-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "v-sqlite", "jdbcUrl", "jdbc:sqlite:" + sqlitePath.toAbsolutePath())).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "v-h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Path.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa", "password", "", "driverClassName", "org.h2.Driver")).statusCode());

            for (String dsId : List.of("v-sqlite", "v-h2")) {
                // Preview
                HttpResponse<String> prev = postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/views/preview",
                        Map.of("selectSql", "SELECT id, name, price FROM Items WHERE price >= 10", "maxRows", 10));
                assertEquals(200, prev.statusCode(), dsId + " preview: " + prev.body());
                assertEquals(1, JsonSupport.MAPPER.readTree(prev.body()).path("rows").size());

                // Create
                HttpResponse<String> createResp = postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/views",
                        Map.of("viewName", "ExpensiveItems", "selectSql", "SELECT id, name FROM Items WHERE price >= 10"));
                assertEquals(201, createResp.statusCode(), dsId + " create: " + createResp.body());

                // List + /tables tableTypes
                JsonNode tablesMeta = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables");
                assertEquals("VIEW", tablesMeta.path("tableTypes").path("ExpensiveItems").asText());
                assertTrue(tablesMeta.path("views").toString().contains("ExpensiveItems"));

                // Get (selectSql cleanly extracted)
                JsonNode got = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/views/ExpensiveItems");
                assertTrue(got.path("selectSql").asText().toUpperCase().contains("SELECT"), got.toPrettyString());
                assertFalse(got.path("selectSql").asText().toUpperCase().startsWith("CREATE VIEW"), got.toPrettyString());

                // Update via PUT (records REPLACE_VIEW)
                HttpResponse<String> updResp = putJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/views/ExpensiveItems",
                        Map.of("selectSql", "SELECT id, name, price FROM Items WHERE price >= 1"));
                assertEquals(200, updResp.statusCode(), dsId + " update: " + updResp.body());
                assertEquals(2, getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/ExpensiveItems/rows")
                        .path("rows").size());

                // Replace via POST replaceIfExists=true (must record REPLACE_VIEW with archived prior SQL)
                HttpResponse<String> repResp = postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/views",
                        Map.of("viewName", "ExpensiveItems", "selectSql", "SELECT id FROM Items WHERE price >= 10", "replaceIfExists", true));
                assertEquals(201, repResp.statusCode(), dsId + " replace: " + repResp.body());
                assertEquals(1, getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/ExpensiveItems/rows")
                        .path("rows").size());

                // Drop
                HttpResponse<String> dropResp = delete(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/views/ExpensiveItems");
                assertEquals(200, dropResp.statusCode(), dsId + " drop: " + dropResp.body());

                JsonNode migrations = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/migrations");
                String migText = migrations.toString();
                assertTrue(migText.contains("CREATE_VIEW"), dsId + " missing CREATE_VIEW: " + migText);
                assertTrue(migText.contains("REPLACE_VIEW"), dsId + " missing REPLACE_VIEW: " + migText);
                assertTrue(migText.contains("DROP_VIEW"), dsId + " missing DROP_VIEW: " + migText);

                // Revert DROP_VIEW then REPLACE_VIEW (from replaceIfExists=true) -> back to 2-row view!
                List<String> csIds = new ArrayList<>();
                for (JsonNode cs : migrations.path("history")) {
                    csIds.add(cs.path("id").asText());
                }
                assertTrue(csIds.size() >= 4, "Expected at least 4 view changeSets: " + csIds);
                String dropCsId = csIds.getLast();
                assertEquals(200, postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/migrations/" + dropCsId + "/revert",
                        Map.of()).statusCode());
                assertEquals(1, getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/ExpensiveItems/rows")
                        .path("rows").size());

                String replaceCsId = csIds.get(csIds.size() - 2);
                HttpResponse<String> revRep = postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/migrations/" + replaceCsId + "/revert",
                        Map.of());
                assertEquals(200, revRep.statusCode(), dsId + " revert replace: " + revRep.body());
                assertEquals(2, getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/ExpensiveItems/rows")
                        .path("rows").size(), dsId + " expected revert of replaceIfExists=true to restore 2-row view");
            }
        }
    }

    @Test
    void bidirectionalDatasheetViewAndSqlViewMigration(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path db1Path = tempDir.resolve("db1.db");
        Path db2Path = tempDir.resolve("db2.db");

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db1Path);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE Products (id INTEGER PRIMARY KEY, name TEXT NOT NULL, stock INTEGER NOT NULL, category TEXT NOT NULL)");
            st.execute("INSERT INTO Products (id, name, stock, category) VALUES (1, 'Bolt', 5, 'hw'), (2, 'Nut', 200, 'hw'), (3, 'Book', 3, 'media')");
            st.execute("CREATE VIEW LowStockBase AS SELECT id, name, stock FROM Products WHERE stock < 10");
        }

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("bidir-views-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "db1", "jdbcUrl", "jdbc:sqlite:" + db1Path.toAbsolutePath())).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "db2", "jdbcUrl", "jdbc:sqlite:" + db2Path.toAbsolutePath())).statusCode());

            // 1. SQL_QUERY Datasheet View -> SQL View (MIGRATE with ref update & source deletion)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "hw-low",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "db1",
                    "sql", "SELECT id, name FROM Products WHERE category = 'hw' AND stock < 10")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "hw-low-form", "title", "HW Low", "datasourceId", "views", "tableName", "hw-low")).statusCode());

            HttpResponse<String> dsToSql = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/views/hw-low/migrate-to-sql-view",
                    Map.of("targetDatasourceId", "db1", "targetViewName", "HwLowView",
                            "mode", "MIGRATE", "dropSource", true, "updateReferences", true));
            assertEquals(200, dsToSql.statusCode(), dsToSql.body());
            assertFalse(server.getDerivedCatalog().contains("hw-low"));
            assertEquals(1, getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/db1/tables/HwLowView/rows")
                    .path("rows").size());
            assertEquals("db1", server.getFormCatalog().get("hw-low-form").datasourceId());
            assertEquals("HwLowView", server.getFormCatalog().get("hw-low-form").tableName());

            // 2. Same-DB CROSS_SOURCE_SQL Datasheet View -> SQL View (CTE alias rewrite)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "cross-same-db",
                    "kind", "CROSS_SOURCE_SQL",
                    "sql", "SELECT p.id, p.name FROM p_alias p WHERE p.stock > 100",
                    "inputs", List.of(Map.of("alias", "p_alias", "datasourceId", "db1", "tableName", "Products")))).statusCode());
            HttpResponse<String> cteResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/views/cross-same-db/migrate-to-sql-view",
                    Map.of("targetDatasourceId", "db1", "targetViewName", "HighStockCte", "mode", "COPY"));
            assertEquals(200, cteResp.statusCode(), cteResp.body());
            JsonNode cteRows = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/db1/tables/HighStockCte/rows").path("rows");
            assertEquals(1, cteRows.size());
            assertEquals("Nut", cteRows.get(0).path("name").asText());

            // 3. Parameterized Datasheet View -> SQL View (rejects missing param, succeeds with sourceParams)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "param-view",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "db1",
                    "sql", "SELECT id, name FROM Products WHERE stock < :maxStock",
                    "parameters", List.of(Map.of("name", "maxStock", "type", "INTEGER", "required", true)))).statusCode());
            HttpResponse<String> missingParamPlan = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/views/param-view/migrate-to-sql-view",
                    Map.of("targetDatasourceId", "db1", "targetViewName", "ParamSqlView", "dryRun", true));
            assertEquals(200, missingParamPlan.statusCode(), missingParamPlan.body());
            assertFalse(JsonSupport.MAPPER.readTree(missingParamPlan.body()).path("canExecute").asBoolean(),
                    "Expected missing param to block SQL view creation: " + missingParamPlan.body());

            HttpResponse<String> withParamExec = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/views/param-view/migrate-to-sql-view",
                    Map.of("targetDatasourceId", "db1", "targetViewName", "ParamSqlView",
                            "sourceParams", Map.of("maxStock", "10")));
            assertEquals(200, withParamExec.statusCode(), withParamExec.body());
            assertEquals(2, getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/db1/tables/ParamSqlView/rows")
                    .path("rows").size());

            // 4. Cross-DB / non-SQL Datasheet View -> SQL View blocked recommending SQL_TABLE
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "fx-cross-view",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "prog:fx-rates",
                    "sql", "SELECT * FROM ExchangeRates")).statusCode());
            HttpResponse<String> blockedCross = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/views/fx-cross-view/migrate-to-sql-view",
                    Map.of("targetDatasourceId", "db1", "targetViewName", "FxSqlView", "dryRun", true));
            assertEquals(200, blockedCross.statusCode(), blockedCross.body());
            JsonNode blockedJson = JsonSupport.MAPPER.readTree(blockedCross.body());
            assertFalse(blockedJson.path("canExecute").asBoolean());
            assertTrue(blockedJson.path("errors").toString().contains("SQL_TABLE"),
                    "Expected recommendation to use SQL_TABLE: " + blockedJson.toPrettyString());

            // 5. SQL View -> Datasheet View (live COPY, then materialized MIGRATE dropping SQL view via Liquibase)
            HttpResponse<String> liveCopy = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/db1/views/LowStockBase/migrate-to-datasheet-view",
                    Map.of("id", "low-stock-live", "materialized", false, "mode", "COPY"));
            assertEquals(200, liveCopy.statusCode(), liveCopy.body());
            assertTrue(server.getDerivedCatalog().contains("low-stock-live"));
            assertEquals(2, getJson(http, baseUrl + "/datasheets/default/api/v1/views/low-stock-live/rows")
                    .path("rows").size());

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "low-stock-form", "title", "Low Stock", "datasourceId", "db1", "tableName", "LowStockBase")).statusCode());
            HttpResponse<String> matMig = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/db1/views/LowStockBase/migrate-to-datasheet-view",
                    Map.of("id", "low-stock-mat", "materialized", true, "mode", "MIGRATE", "dropSource", true, "updateReferences", true));
            assertEquals(200, matMig.statusCode(), matMig.body());
            assertTrue(server.getDerivedCatalog().contains("low-stock-mat"));
            assertEquals("views", server.getFormCatalog().get("low-stock-form").datasourceId());
            assertEquals("low-stock-mat", server.getFormCatalog().get("low-stock-form").tableName());
            assertFalse(getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/db1/tables").path("tables").toString().contains("LowStockBase"));

            // 6. Whole-DB SQL migration: default includeSqlViews=false skips views; true migrates them via Liquibase
            JsonNode defaultPlan = JsonSupport.MAPPER.readTree(postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/db1/migrate/plan",
                    Map.of("mode", "COPY", "targetDatasourceId", "db2")).body());
            assertTrue(defaultPlan.path("skippedViews").toString().contains("HwLowView"));

            HttpResponse<String> withViewsExec = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/db1/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "db2", "includeSqlViews", true));
            assertEquals(200, withViewsExec.statusCode(), withViewsExec.body());
            JsonNode withViewsJson = JsonSupport.MAPPER.readTree(withViewsExec.body());
            assertTrue(withViewsJson.path("viewsMigrated").asInt() >= 2, withViewsJson.toPrettyString());
            assertEquals(1, getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/db2/tables/HwLowView/rows")
                    .path("rows").size());
        }
    }

    @Test
    void storedProceduresOnH2AndSqliteRejection(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path h2Path = tempDir.resolve("proc_h2");
        Path sqlitePath = tempDir.resolve("proc_sqlite.db");

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("proc-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "proc-h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Path.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa", "password", "", "driverClassName", "org.h2.Driver")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "proc-sqlite",
                    "jdbcUrl", "jdbc:sqlite:" + sqlitePath.toAbsolutePath())).statusCode());

            // SQLite reports unsupported and rejects create/template
            JsonNode sqliteTables = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-sqlite/tables");
            assertFalse(sqliteTables.path("supportsStoredProcedures").asBoolean());
            HttpResponse<String> sqliteCreate = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-sqlite/procedures",
                    Map.of("name", "bad_proc", "routineType", "FUNCTION", "definitionSql", "CREATE FUNCTION bad_proc() RETURNS INT"));
            assertEquals(400, sqliteCreate.statusCode(), sqliteCreate.body());

            // H2 template + scalar function CREATE ALIAS
            JsonNode tpl = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/template?name=greet_fn&routineType=FUNCTION");
            String templateSql = tpl.path("templateSql").asText();
            assertTrue(templateSql.contains("CREATE ALIAS"), templateSql);

            HttpResponse<String> createScalar = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures",
                    Map.of("name", "greet_fn", "routineType", "FUNCTION", "definitionSql", templateSql));
            assertEquals(201, createScalar.statusCode(), createScalar.body());

            // List & Get (parameters introspected)
            JsonNode procList = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures");
            assertTrue(procList.path("supportsStoredProcedures").asBoolean());
            assertTrue(procList.path("procedures").toString().toUpperCase().contains("GREET_FN"));

            JsonNode scalarMeta = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/greet_fn");
            assertEquals("FUNCTION", scalarMeta.path("routineType").asText(), scalarMeta.toPrettyString());
            assertFalse(scalarMeta.path("parameters").isEmpty(), "Expected introspected parameters: " + scalarMeta.toPrettyString());
            assertEquals("input", scalarMeta.path("parameters").get(0).path("name").asText(), scalarMeta.toPrettyString());
            assertEquals("STRING", scalarMeta.path("parameters").get(0).path("datasheetType").asText(), scalarMeta.toPrettyString());

            // Execute scalar function (no synthetic 1x1 resultSet)
            HttpResponse<String> execScalar = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/greet_fn/execute",
                    Map.of("positionalParams", List.of("Datasheet")));
            assertEquals(200, execScalar.statusCode(), execScalar.body());
            JsonNode execScalarJson = JsonSupport.MAPPER.readTree(execScalar.body());
            assertTrue(execScalarJson.path("hasReturnValue").asBoolean(), execScalar.body());
            assertEquals("Hello, Datasheet", execScalarJson.path("returnValue").asText());
            assertTrue(execScalarJson.path("resultSets").isEmpty(), execScalar.body());

            // Hosted REST endpoint HandlerKind.PROCEDURE invoking H2 alias over HTTP
            HttpResponse<String> regEp = postJson(http, baseUrl + "/datasheets/default/api/v1/endpoints", Map.of(
                    "endpointId", "greet-ep",
                    "method", "POST",
                    "pathTemplate", "/greet",
                    "handlerKind", "PROCEDURE",
                    "datasourceId", "proc-h2",
                    "tableName", "greet_fn"));
            assertEquals(201, regEp.statusCode(), regEp.body());
            HttpResponse<String> callEp = postJson(http, baseUrl + "/datasheets/default/endpoints/greet",
                    Map.of("params", List.of("EndpointUser")));
            assertEquals(200, callEp.statusCode(), callEp.body());
            assertEquals("Hello, EndpointUser", JsonSupport.MAPPER.readTree(callEp.body()).path("returnValue").asText());

            // ResultSet-returning H2 alias
            String rsAliasSql = """
                    CREATE ALIAS list_numbers AS $$
                    import java.sql.*;
                    import org.h2.tools.SimpleResultSet;
                    @CODE
                    ResultSet listNumbers(int count) {
                        SimpleResultSet rs = new SimpleResultSet();
                        rs.addColumn("n", Types.INTEGER, 10, 0);
                        rs.addColumn("label", Types.VARCHAR, 32, 0);
                        for (int i = 1; i <= count; i++) {
                            rs.addRow(i, "item-" + i);
                        }
                        return rs;
                    }
                    $$""";
            HttpResponse<String> createRs = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures",
                    Map.of("name", "list_numbers", "routineType", "FUNCTION", "definitionSql", rsAliasSql));
            assertEquals(201, createRs.statusCode(), createRs.body());
            JsonNode listNumbersMeta = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/list_numbers");
            assertEquals("PROCEDURE", listNumbersMeta.path("routineType").asText(), listNumbersMeta.toPrettyString());
            assertEquals("count", listNumbersMeta.path("parameters").get(0).path("name").asText(), listNumbersMeta.toPrettyString());
            assertEquals("INTEGER", listNumbersMeta.path("parameters").get(0).path("datasheetType").asText(), listNumbersMeta.toPrettyString());

            HttpResponse<String> execRs = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/list_numbers/execute",
                    Map.of("positionalParams", List.of(3)));
            assertEquals(200, execRs.statusCode(), execRs.body());
            JsonNode execRsJson = JsonSupport.MAPPER.readTree(execRs.body());
            assertFalse(execRsJson.path("hasReturnValue").asBoolean(), execRs.body());
            JsonNode rsRows = execRsJson.path("resultSets").get(0).path("rows");
            assertEquals(3, rsRows.size());
            assertEquals("item-2", rsRows.get(1).path("label").asText());

            // Scalar function returning null explicitly reports hasReturnValue=true and returnValue=null
            String nullFnSql = """
                    CREATE ALIAS null_fn AS $$
                    @CODE
                    String nullFn(String input) {
                        return null;
                    }
                    $$""";
            assertEquals(201, postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures",
                    Map.of("name", "null_fn", "routineType", "FUNCTION", "definitionSql", nullFnSql)).statusCode());
            HttpResponse<String> execNull = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/null_fn/execute",
                    Map.of("namedParams", Map.of()));
            assertEquals(200, execNull.statusCode(), execNull.body());
            JsonNode execNullJson = JsonSupport.MAPPER.readTree(execNull.body());
            assertTrue(execNullJson.path("hasReturnValue").asBoolean(), execNull.body());
            assertTrue(execNullJson.has("returnValue") && execNullJson.get("returnValue").isNull(), execNull.body());
            assertTrue(execNullJson.path("resultSets").isEmpty(), execNull.body());

            // ResultSet procedure returning a row with a NULL column value
            String rsNullSql = """
                    CREATE ALIAS list_with_null AS $$
                    import java.sql.*;
                    import org.h2.tools.SimpleResultSet;
                    @CODE
                    ResultSet listWithNull() {
                        SimpleResultSet rs = new SimpleResultSet();
                        rs.addColumn("id", Types.INTEGER, 10, 0);
                        rs.addColumn("note", Types.VARCHAR, 32, 0);
                        rs.addRow(1, null);
                        return rs;
                    }
                    $$""";
            assertEquals(201, postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures",
                    Map.of("name", "list_with_null", "routineType", "PROCEDURE", "definitionSql", rsNullSql)).statusCode());
            JsonNode rsNullMeta = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/list_with_null");
            assertEquals("PROCEDURE", rsNullMeta.path("routineType").asText(), rsNullMeta.toPrettyString());
            HttpResponse<String> execRsNull = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/list_with_null/execute",
                    Map.of());
            assertEquals(200, execRsNull.statusCode(), execRsNull.body());
            JsonNode execRsNullJson = JsonSupport.MAPPER.readTree(execRsNull.body());
            assertFalse(execRsNullJson.path("hasReturnValue").asBoolean(), execRsNull.body());
            JsonNode nullRow = execRsNullJson.path("resultSets").get(0).path("rows").get(0);
            assertTrue(nullRow.has("note") && nullRow.get("note").isNull(), execRsNull.body());

            // Update scalar function via PUT
            String updatedSql = """
                    CREATE ALIAS "GREET_FN" AS $$
                    @CODE
                    String greet_fn(String input) {
                        return "Hi, " + input + "!";
                    }
                    $$""";
            assertEquals(200, putJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/greet_fn",
                    Map.of("routineType", "FUNCTION", "definitionSql", updatedSql)).statusCode());
            HttpResponse<String> execUpdated = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/greet_fn/execute",
                    Map.of("positionalParams", List.of("World")));
            assertEquals("Hi, World!", JsonSupport.MAPPER.readTree(execUpdated.body()).path("returnValue").asText());

            // Drop + Liquibase revert restores dropped function
            assertEquals(200, delete(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/greet_fn").statusCode());
            JsonNode migrations = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/migrations");
            assertTrue(migrations.toString().contains("CREATE_PROCEDURE"));
            assertTrue(migrations.toString().contains("REPLACE_PROCEDURE"));
            assertTrue(migrations.toString().contains("DROP_PROCEDURE"));

            JsonNode history = migrations.path("history");
            String dropCsId = history.get(history.size() - 1).path("id").asText();
            HttpResponse<String> revDrop = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/migrations/" + dropCsId + "/revert",
                    Map.of());
            assertEquals(200, revDrop.statusCode(), revDrop.body());
            HttpResponse<String> execRestored = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/proc-h2/procedures/greet_fn/execute",
                    Map.of("positionalParams", List.of("Back")));
            assertEquals(200, execRestored.statusCode(), execRestored.body());
            assertEquals("Hi, Back!", JsonSupport.MAPPER.readTree(execRestored.body()).path("returnValue").asText());
        }
    }

    @Test
    void mcpToolsForSqlViewsProceduresAndGeneralizedMigrator(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path h2Path = tempDir.resolve("mcp_h2");
        Path outDbPath = tempDir.resolve("mcp_new_db.db");

        try (Connection conn = DriverManager.getConnection("jdbc:h2:file:" + h2Path.toAbsolutePath() + ";MODE=PostgreSQL", "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE \"Notes\" (id INTEGER PRIMARY KEY, body TEXT)");
            st.execute("INSERT INTO \"Notes\" (id, body) VALUES (1, 'alpha'), (2, 'beta')");
        }

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("mcp-obj-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = baseUrl + "/mcp";

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "mcp-h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Path.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa", "password", "", "driverClassName", "org.h2.Driver")).statusCode());

            HttpResponse<String> initResp = postJson(http, mcpUrl, Map.of(
                    "jsonrpc", "2.0", "id", 1, "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-06-18",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "test", "version", "1.0"))));
            assertEquals(200, initResp.statusCode(), initResp.body());
            String sessionId = initResp.headers().firstValue("Mcp-Session-Id").orElse("");

            // manage_sql_views: create -> list -> get -> preview -> update -> migrate_to_datasheet_view -> drop
            JsonNode createdView = callMcpTool(http, mcpUrl, sessionId, 2, "manage_sql_views", Map.of(
                    "action", "create", "datasourceId", "mcp-h2",
                    "viewName", "AlphaNotes", "selectSql", "SELECT id, body FROM \"Notes\" WHERE body = 'alpha'"));
            assertEquals("AlphaNotes", createdView.path("viewName").asText());

            JsonNode viewPreview = callMcpTool(http, mcpUrl, sessionId, 3, "manage_sql_views", Map.of(
                    "action", "preview", "datasourceId", "mcp-h2",
                    "selectSql", "SELECT id, body FROM \"AlphaNotes\""));
            assertEquals(1, viewPreview.path("rows").size());

            JsonNode toDsView = callMcpTool(http, mcpUrl, sessionId, 4, "manage_sql_views", Map.of(
                    "action", "migrate_to_datasheet_view", "datasourceId", "mcp-h2",
                    "viewName", "AlphaNotes", "datasheetViewId", "alpha-ds-view", "mode", "COPY"));
            assertEquals("alpha-ds-view", toDsView.path("createdDatasourceId").asText());

            callMcpTool(http, mcpUrl, sessionId, 5, "manage_sql_views", Map.of(
                    "action", "drop", "datasourceId", "mcp-h2", "viewName", "AlphaNotes"));

            // manage_stored_procedures: template -> create -> execute -> drop
            JsonNode tpl = callMcpTool(http, mcpUrl, sessionId, 6, "manage_stored_procedures", Map.of(
                    "action", "template", "datasourceId", "mcp-h2", "name", "echo_fn", "routineType", "FUNCTION"));
            callMcpTool(http, mcpUrl, sessionId, 7, "manage_stored_procedures", Map.of(
                    "action", "create", "datasourceId", "mcp-h2", "name", "echo_fn",
                    "routineType", "FUNCTION", "definitionSql", tpl.path("templateSql").asText()));
            JsonNode procExec = callMcpTool(http, mcpUrl, sessionId, 8, "manage_stored_procedures", Map.of(
                    "action", "execute", "datasourceId", "mcp-h2", "name", "echo_fn",
                    "positionalParams", List.of("MCP")));
            assertEquals("Hello, MCP", procExec.path("returnValue").asText());
            callMcpTool(http, mcpUrl, sessionId, 9, "manage_stored_procedures", Map.of(
                    "action", "drop", "datasourceId", "mcp-h2", "name", "echo_fn"));

            // migrate_database_or_table: NEW_SQL_DATABASE
            JsonNode migNewDb = callMcpTool(http, mcpUrl, sessionId, 10, "migrate_database_or_table", Map.of(
                    "action", "execute", "scope", "TABLE", "mode", "COPY",
                    "targetKind", "NEW_SQL_DATABASE",
                    "sourceDatasourceId", "mcp-h2", "sourceTable", "Notes", "targetTable", "NotesCopy",
                    "newSqlDatabase", Map.of("id", "mcp-out-db", "jdbcUrl", "jdbc:sqlite:" + outDbPath.toAbsolutePath())));
            assertEquals("mcp-out-db", migNewDb.path("createdDatasourceId").asText());
            assertEquals(2L, migNewDb.path("totalRowsCopied").asLong());
        }
    }

    @Test
    void playwrightEndToEndFlowsWithZeroConsoleErrors(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-pw");
        Path viewsLabPath = tempDir.resolve("views_lab.db");
        Path procLabPath = tempDir.resolve("proc_lab_h2");
        Path targetLabPath = tempDir.resolve("target_lab.db");

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + viewsLabPath);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE Catalog (id INTEGER PRIMARY KEY, title TEXT NOT NULL, price REAL NOT NULL)");
            st.execute("INSERT INTO Catalog (id, title, price) VALUES (1, 'Pen', 2.5), (2, 'Laptop', 1200.0)");
        }

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("pw-obj-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "views-lab", "jdbcUrl", "jdbc:sqlite:" + viewsLabPath.toAbsolutePath())).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "target-lab", "jdbcUrl", "jdbc:sqlite:" + targetLabPath.toAbsolutePath())).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "proc-lab",
                    "jdbcUrl", "jdbc:h2:file:" + procLabPath.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa", "password", "", "driverClassName", "org.h2.Driver")).statusCode());

            // Seed a SQL_QUERY Datasheet View on views-lab for 1-click To SQL View test
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "ds-cheap-items",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "views-lab",
                    "sql", "SELECT id, title FROM Catalog WHERE price < 10")).statusCode());

            // Seed H2 routines for NULL return, BOOLEAN select, and ResultSet NULL cell UI checks
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-lab/procedures", Map.of(
                    "name", "null_ui",
                    "routineType", "FUNCTION",
                    "definitionSql", """
                            CREATE ALIAS "null_ui" AS $$
                            @CODE
                            String nullUi(Boolean flag) {
                                return null;
                            }
                            $$""")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/proc-lab/procedures", Map.of(
                    "name", "rs_null_ui",
                    "routineType", "PROCEDURE",
                    "definitionSql", """
                            CREATE ALIAS "rs_null_ui" AS $$
                            import java.sql.*;
                            import org.h2.tools.SimpleResultSet;
                            @CODE
                            ResultSet rsNullUi() {
                                SimpleResultSet rs = new SimpleResultSet();
                                rs.addColumn("id", Types.INTEGER, 10, 0);
                                rs.addColumn("note", Types.VARCHAR, 32, 0);
                                rs.addRow(1, null);
                                return rs;
                            }
                            $$""")).statusCode());

            List<String> pageErrors = new ArrayList<>();
            List<String> consoleErrors = new ArrayList<>();
            List<String> httpErrors = new ArrayList<>();

            try (BrowserContext ctx = browser.newContext(new Browser.NewContextOptions()
                    .setViewportSize(1440, 900)
                    .setColorScheme(ColorScheme.DARK))) {
                Page page = ctx.newPage();
                page.onDialog(Dialog::accept);
                page.onPageError(pageErrors::add);
                page.onResponse(resp -> {
                    if (resp.status() >= 400) {
                        httpErrors.add(resp.status() + " " + resp.url());
                    }
                });
                page.onConsoleMessage(msg -> {
                    if ("error".equals(msg.type())) {
                        consoleErrors.add(msg.text());
                    }
                });

                page.navigate(baseUrl + "/");
                page.waitForSelector("#sql-nav .tree-group[data-group-key='sql:views-lab'] button.sql-add-view-btn");
                assertThat(page.locator("#open-migrator-global-btn")).isVisible();

                // 1. Create & edit native SQL View using reused #derive-modal (SQL/Graph/QBE + Preview)
                page.locator("#sql-nav .tree-group[data-group-key='sql:views-lab'] button.sql-add-view-btn").click();
                assertThat(page.locator("#derive-modal")).isVisible();
                assertThat(page.locator("#derive-sql-view-banner")).isVisible();
                page.locator("#derive-id").fill("ExpensiveCatalog");
                // Set SQL via CodeMirror content or fallback textarea
                setDeriveSql(page, "SELECT id, title, price FROM Catalog WHERE price >= 100");
                page.locator("#derive-mode-btn-qbe").click();
                page.locator("#derive-mode-btn-graph").click();
                page.locator("#derive-mode-btn-sql").click();
                page.locator("#derive-preview-btn").click();
                page.waitForSelector("#derive-preview-box table");
                page.locator("#derive-submit").click();
                page.waitForSelector("#sql-nav .nav-item[data-nav-key='sql:views-lab:ExpensiveCatalog']");

                Locator viewItem = page.locator("#sql-nav .nav-item[data-nav-key='sql:views-lab:ExpensiveCatalog']");
                assertThat(viewItem.locator(".ds-badge.view")).hasText("VIEW");
                assertThat(page.locator("#edit-sql-view-btn")).isVisible();

                // Edit native SQL View
                page.locator("#edit-sql-view-btn").click();
                assertThat(page.locator("#derive-modal")).isVisible();
                setDeriveSql(page, "SELECT id, title FROM Catalog WHERE price >= 100");
                page.locator("#derive-submit").click();
                page.waitForSelector("#derive-modal.hidden", new Page.WaitForSelectorOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.ATTACHED));
                assertThat(page.locator("#banner")).containsText("Updated SQL view");

                // 2. 1-click SQL View -> Datasheet View
                page.locator("#migrate-sql-view-to-derived-btn").click();
                assertThat(page.locator("#migrator-panel")).isVisible();
                page.locator("#migrator-new-view-id").fill("expensive-ds-copy");
                page.waitForSelector("#migrator-status.is-ok");
                page.locator("#migrator-execute-btn").click();
                page.waitForSelector("#migrator-result-section:not(.hidden)");
                page.locator("#migrator-open-target-btn").click();
                assertThat(page.locator("#migrator-panel")).isHidden();
                assertThat(page.locator("#grid-title")).containsText("expensive-ds-copy");

                // 3. 1-click Datasheet View -> SQL View
                page.locator("#derived-nav .nav-item[data-nav-key='views:ds-cheap-items']").click();
                page.waitForSelector("#migrate-derived-to-sql-view-btn:not(.hidden)");
                page.locator("#migrate-derived-to-sql-view-btn").click();
                assertThat(page.locator("#migrator-panel")).isVisible();
                page.locator("#migrator-target-ds").selectOption("views-lab");
                page.locator("#migrator-target-table").fill("CheapCatalogView");
                page.waitForSelector("#migrator-status.is-ok");
                page.locator("#migrator-execute-btn").click();
                page.waitForSelector("#migrator-result-section:not(.hidden)");
                page.locator("#migrator-open-target-btn").click();
                assertThat(page.locator("#sql-nav .nav-item[data-nav-key='sql:views-lab:CheapCatalogView'] .ds-badge.view")).hasText("VIEW");

                // 4. Non-SQL grid (prog:fx-rates) -> Migrate / Derive -> Liquibase SQL table
                Locator fxItem = page.locator("#prog-nav .nav-item[data-nav-key^='prog:fx-rates:']").first();
                fxItem.click();
                page.waitForSelector("#migrate-table-from-grid-btn:not(.hidden)");
                assertThat(page.locator("#migrate-table-from-grid-btn")).hasText("Migrate / Derive");
                page.locator("#migrate-table-from-grid-btn").click();
                assertThat(page.locator("#migrator-panel")).isVisible();
                page.locator("#migrator-target-ds").selectOption("target-lab");
                page.locator("#migrator-target-table").fill("FxFromUi");
                page.waitForSelector("#migrator-status.is-ok");
                page.locator("#migrator-execute-btn").click();
                page.waitForSelector("#migrator-result-section:not(.hidden)");
                assertThat(page.locator("#migrator-result-summary")).containsText("Liquibase");
                page.locator("#migrator-close-btn").click();
                assertThat(page.locator("#sql-nav .nav-item[data-nav-key='sql:target-lab:FxFromUi']")).isVisible();

                // 5. H2 Stored Procedure: + Proc -> template -> create -> run -> edit -> drop
                Locator addProcBtn = page.locator("#sql-nav .tree-group[data-group-key='sql:proc-lab'] button.sql-add-proc-btn");
                assertThat(addProcBtn).isVisible();
                addProcBtn.click();
                assertThat(page.locator("#sql-proc-modal")).isVisible();
                page.locator("#sql-proc-name").fill("greet_ui");
                page.locator("#sql-proc-template-btn").click();
                page.waitForFunction("() => (document.querySelector('#sql-proc-modal .cm-content')?.textContent || document.getElementById('sql-proc-sql')?.value || '').includes('greet_ui')");
                page.locator("#sql-proc-submit-btn").click();
                page.waitForSelector("#sql-proc-detail-view:not(.hidden)");
                assertThat(page.locator("#sql-proc-detail-name")).hasText("greet_ui");

                page.locator("#sql-proc-params-form .sql-proc-param-input").first().fill("Alice");
                assertThat(page.locator("#sql-proc-params-form .sql-proc-param-label").first()).containsText("input");
                page.locator("#sql-proc-run-btn").click();
                page.waitForSelector("#sql-proc-output-section:not(.hidden)");
                assertThat(page.locator("#sql-proc-output-body")).containsText("Hello, Alice");
                assertThat(page.locator("#sql-proc-output-body .sql-proc-result-table")).hasCount(0);

                page.locator("#edit-sql-proc-btn").click();
                assertThat(page.locator("#sql-proc-modal")).isVisible();
                page.locator("#sql-proc-submit-btn").click();
                page.waitForSelector("#sql-proc-modal.hidden", new Page.WaitForSelectorOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.ATTACHED));

                page.locator("#delete-sql-proc-btn").click();
                page.waitForSelector("#sql-nav .nav-item[data-nav-key='sql-proc:proc-lab:greet_ui']",
                        new Page.WaitForSelectorOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.DETACHED));

                // Verify BOOLEAN select input and explicit NULL scalar Return Value rendering
                page.locator("#sql-nav .nav-item[data-nav-key='sql-proc:proc-lab:null_ui']").click();
                page.waitForSelector("#sql-proc-detail-view:not(.hidden)");
                assertThat(page.locator("#sql-proc-detail-name")).hasText("null_ui");
                assertThat(page.locator("#sql-proc-params-form select.sql-proc-param-input")).isVisible();
                page.locator("#sql-proc-run-btn").click();
                page.waitForSelector("#sql-proc-output-section:not(.hidden)");
                assertThat(page.locator("#sql-proc-output-summary")).containsText("Return: NULL");
                assertThat(page.locator("#sql-proc-output-body .sql-proc-return-val.sql-cell-null")).hasText("NULL");
                assertThat(page.locator("#sql-proc-output-body .sql-proc-result-table")).hasCount(0);

                // Verify ResultSet procedure shows PROC badge and explicit NULL cell
                Locator rsNullNav = page.locator("#sql-nav .nav-item[data-nav-key='sql-proc:proc-lab:rs_null_ui']");
                assertThat(rsNullNav.locator(".ds-badge.proc")).hasText("PROC");
                rsNullNav.click();
                page.waitForSelector("#sql-proc-detail-view:not(.hidden)");
                assertThat(page.locator("#sql-proc-detail-name")).hasText("rs_null_ui");
                page.locator("#sql-proc-run-btn").click();
                page.waitForSelector("#sql-proc-output-section:not(.hidden)");
                assertThat(page.locator("#sql-proc-output-body td.sql-cell-null")).hasText("NULL");
            }

            assertTrue(pageErrors.isEmpty(), "Unexpected page errors: " + pageErrors);
            assertTrue(consoleErrors.isEmpty(), "Unexpected console errors: " + consoleErrors + " | HTTP errors: " + httpErrors);
        }
    }

    // ==================== Helpers ====================

    private static void setDeriveSql(Page page, String sql) {
        page.evaluate("""
                (sqlText) => {
                    const cmEl = document.querySelector('#derive-modal .cm-editor');
                    if (cmEl && cmEl.cmView && cmEl.cmView.view) {
                        const view = cmEl.cmView.view;
                        view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: sqlText } });
                        return;
                    }
                    const ta = document.getElementById('derive-sql');
                    if (ta) {
                        ta.value = sqlText;
                        ta.dispatchEvent(new Event('input', { bubbles: true }));
                    }
                }""", sql);
    }

    private static JsonNode findCol(JsonNode schema, String colName) {
        for (JsonNode c : schema.path("columns")) {
            if (colName.equalsIgnoreCase(c.path("name").asText())) {
                return c;
            }
        }
        throw new AssertionError("Column not found: " + colName);
    }

    @Test
    void seededDemoIncludesFulfillmentH2ViewsProceduresFilesGridReportAndManagedH2BackupClone(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("demo-cell");
        Path backupFile = tempDir.resolve("default-demo.dsbackup.zip");
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("demo-full-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Managed H2 fulfillment DB: Liquibase history, self-ref FK in ERD, custom types, auto-UUID, static lookups
            JsonNode migrations = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/migrations");
            assertTrue(migrations.path("history").size() >= 6, "Expected Liquibase history for fulfillment: " + migrations);
            assertTrue(migrations.path("databaseChangelog").size() >= 6, "Expected Liquibase databaseChangelog for fulfillment: " + migrations);

            JsonNode erd = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/erd");
            assertTrue(erd.path("canEdit").asBoolean());
            assertEquals(2, erd.path("stats").path("tableCount").asInt());
            assertEquals(2, erd.path("stats").path("viewCount").asInt());
            boolean foundSelfRef = false;
            for (JsonNode rel : erd.path("relationships")) {
                if (rel.path("selfReferential").asBoolean()) {
                    foundSelfRef = true;
                }
            }
            assertTrue(foundSelfRef, "Expected self-referential FK on Carriers in fulfillment ERD: " + erd.path("relationships"));

            JsonNode carriersSchema = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/tables/Carriers/schema");
            assertEquals("EMAIL", findCol(carriersSchema, "contact_email").path("customType").asText());
            assertEquals("CURRENCY", findCol(carriersSchema, "base_rate").path("customType").asText());
            JsonNode shipmentsSchema = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/tables/Shipments/schema");
            assertEquals("CURRENCY", findCol(shipmentsSchema, "shipping_cost").path("customType").asText());
            assertTrue(findCol(shipmentsSchema, "id").path("autoGenerated").asBoolean());
            assertTrue(shipmentsSchema.path("lookups").toString().contains("IN_TRANSIT"));

            JsonNode shipmentsRows = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/tables/Shipments/rows");
            assertEquals(4, shipmentsRows.path("rows").size(), shipmentsRows.toString());
            assertEquals(4, shipmentsRows.path("rowEtags").size(), shipmentsRows.toString());
            for (JsonNode etag : shipmentsRows.path("rowEtags")) {
                assertTrue(etag.isTextual() && !etag.asText().isBlank() && !etag.asText().startsWith("W/"),
                        "Expected strong non-blank row ETag, got: " + etag);
            }
            String firstShipmentNotes = null;
            for (JsonNode row : shipmentsRows.path("rows")) {
                if ("SHP-2026-1001".equals(row.path("tracking_number").asText())) {
                    assertTrue(row.path("notes").isTextual(), "Expected CLOB notes to serialize as string: " + row);
                    firstShipmentNotes = row.path("notes").asText();
                }
            }
            assertEquals("Air-express pallet cleared customs at Heathrow.", firstShipmentNotes);

            JsonNode singleShipment = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/tables/Shipments/rows/11111111-1111-4111-8111-000000000001");
            assertEquals("Air-express pallet cleared customs at Heathrow.", singleShipment.path("row").path("notes").asText(),
                    singleShipment.toString());

            // 2. Physical SQL views
            JsonNode activeRows = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/tables/ActiveShipments/rows");
            assertEquals(3, activeRows.path("rows").size(), activeRows.toString());
            JsonNode costRows = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/tables/CarrierCostSummary/rows");
            assertEquals(4, costRows.path("rows").size(), costRows.toString());

            // 3. Stored procedures & hosted PROCEDURE endpoint
            JsonNode quoteMeta = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/procedures/CalculateFreightQuote");
            assertEquals("FUNCTION", quoteMeta.path("routineType").asText(), quoteMeta.toPrettyString());
            assertEquals("serviceTier", quoteMeta.path("parameters").get(0).path("name").asText(), quoteMeta.toPrettyString());
            assertEquals("STRING", quoteMeta.path("parameters").get(0).path("datasheetType").asText(), quoteMeta.toPrettyString());
            assertEquals("weightKg", quoteMeta.path("parameters").get(1).path("name").asText(), quoteMeta.toPrettyString());
            assertEquals("DECIMAL", quoteMeta.path("parameters").get(1).path("datasheetType").asText(), quoteMeta.toPrettyString());
            assertEquals("express", quoteMeta.path("parameters").get(2).path("name").asText(), quoteMeta.toPrettyString());
            assertEquals("BOOLEAN", quoteMeta.path("parameters").get(2).path("datasheetType").asText(), quoteMeta.toPrettyString());

            JsonNode shipMeta = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/procedures/GetShipmentsByRegion");
            assertEquals("PROCEDURE", shipMeta.path("routineType").asText(), shipMeta.toPrettyString());
            assertEquals("region", shipMeta.path("parameters").get(0).path("name").asText(), shipMeta.toPrettyString());
            assertEquals("STRING", shipMeta.path("parameters").get(0).path("datasheetType").asText(), shipMeta.toPrettyString());

            HttpResponse<String> fnExec = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/procedures/CalculateFreightQuote/execute",
                    Map.of("positionalParams", List.of("EXPRESS", 12.5, true)));
            assertEquals(200, fnExec.statusCode(), fnExec.body());
            JsonNode fnExecJson = JsonSupport.MAPPER.readTree(fnExec.body());
            assertTrue(fnExecJson.path("hasReturnValue").asBoolean(), fnExec.body());
            assertEquals(68.13, fnExecJson.path("returnValue").asDouble(), 0.01);
            assertTrue(fnExecJson.path("resultSets").isEmpty(), fnExec.body());

            HttpResponse<String> fnNamed = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/procedures/CalculateFreightQuote/execute",
                    Map.of("namedParams", Map.of("serviceTier", "EXPRESS", "weightKg", 12.5, "express", true)));
            assertEquals(200, fnNamed.statusCode(), fnNamed.body());
            assertEquals(68.13, JsonSupport.MAPPER.readTree(fnNamed.body()).path("returnValue").asDouble(), 0.01);

            HttpResponse<String> fnLegacyNamed = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/procedures/CalculateFreightQuote/execute",
                    Map.of("namedParams", Map.of("P1", "EXPRESS", "P2", 12.5, "P3", true)));
            assertEquals(200, fnLegacyNamed.statusCode(), fnLegacyNamed.body());
            assertEquals(68.13, JsonSupport.MAPPER.readTree(fnLegacyNamed.body()).path("returnValue").asDouble(), 0.01);

            HttpResponse<String> fnEmpty = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/procedures/CalculateFreightQuote/execute",
                    Map.of());
            assertEquals(200, fnEmpty.statusCode(), fnEmpty.body());
            JsonNode fnEmptyJson = JsonSupport.MAPPER.readTree(fnEmpty.body());
            assertTrue(fnEmptyJson.path("hasReturnValue").asBoolean(), fnEmpty.body());
            assertEquals(18.00, fnEmptyJson.path("returnValue").asDouble(), 0.01);
            assertTrue(fnEmptyJson.path("resultSets").isEmpty(), fnEmpty.body());

            HttpResponse<String> procExec = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/fulfillment/procedures/GetShipmentsByRegion/execute",
                    Map.of("positionalParams", List.of("AMER")));
            assertEquals(200, procExec.statusCode(), procExec.body());
            assertEquals(2, JsonSupport.MAPPER.readTree(procExec.body()).path("resultSets").get(0).path("rows").size());

            JsonNode epQuote = getJson(http, baseUrl + "/datasheets/default/endpoints/fulfillment/freight-quote");
            assertEquals(68.13, epQuote.path("returnValue").asDouble(), 0.01, epQuote.toString());
            JsonNode epQuoteOverride = getJson(http, baseUrl + "/datasheets/default/endpoints/fulfillment/freight-quote?serviceTier=FREIGHT");
            assertEquals(72.66, epQuoteOverride.path("returnValue").asDouble(), 0.01, epQuoteOverride.toString());

            // 4. File datasources (CSV, TXT, XLSX with formula & per-tab offset)
            JsonNode salesCsv = getJson(http, baseUrl + "/datasheets/default/api/v1/files/regional-sales/tables/regional-sales/rows");
            assertEquals(6, salesCsv.path("rows").size());
            JsonNode checklist = getJson(http, baseUrl + "/datasheets/default/api/v1/files/dispatch-checklist/tables/dispatch-checklist/rows");
            assertTrue(checklist.path("rows").size() >= 8);
            JsonNode priceList = getJson(http, baseUrl + "/datasheets/default/api/v1/files/supplier-catalog/tables/PriceList/rows");
            assertEquals(4, priceList.path("rows").size(), priceList.toString());
            assertTrue(priceList.toString().contains("30.6"), "Expected evaluated formula ROUND(34*0.9,2)=30.6: " + priceList);
            JsonNode leadTimes = getJson(http, baseUrl + "/datasheets/default/api/v1/files/supplier-catalog/tables/LeadTimes/rows");
            assertEquals(3, leadTimes.path("rows").size());

            // 5. Cross-source File + SQL View and direct SQL-view Update dry-run
            JsonNode perfRows = getJson(http, baseUrl + "/datasheets/default/api/v1/views/regional-sales-performance/rows");
            assertEquals(6, perfRows.path("rows").size(), perfRows.toString());
            HttpResponse<String> updPreview = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/updates/log-delayed-shipments-work-notes/preview", Map.of());
            assertEquals(200, updPreview.statusCode(), updPreview.body());
            assertEquals(3, JsonSupport.MAPPER.readTree(updPreview.body()).path("insertedCount").asInt(), updPreview.body());

            // 6. Banded grid report + code-behind & 6th application player
            HttpResponse<String> rptPreview = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/reports/fulfillment-dispatch-sheet/preview", Map.of());
            assertEquals(200, rptPreview.statusCode(), rptPreview.body());
            JsonNode rptJson = JsonSupport.MAPPER.readTree(rptPreview.body());
            assertEquals(3, rptJson.path("totalRowCount").asInt());
            assertTrue(rptJson.toString().contains("AT_RISK"), rptPreview.body());
            assertTrue(rptJson.toString().contains("ON_TRACK"), rptPreview.body());

            HttpResponse<String> appPlayer = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/apps/fulfillment-hub")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, appPlayer.statusCode());

            // 7. Clone and Backup/Restore preserve managed H2 fulfillment (tables, views, procedures)
            HttpResponse<String> cloneRes = postJson(http, baseUrl + "/api/v1/datasheets", Map.of(
                    "id", "demo-clone", "name", "Demo Clone", "cloneFromId", "default"));
            assertEquals(201, cloneRes.statusCode(), cloneRes.body());
            assertEquals(3, getJson(http, baseUrl + "/datasheets/demo-clone/api/v1/datasources/fulfillment/tables/ActiveShipments/rows").path("rows").size());
            assertEquals(68.13, getJson(http, baseUrl + "/datasheets/demo-clone/endpoints/fulfillment/freight-quote").path("returnValue").asDouble(), 0.01);

            HttpResponse<byte[]> dl = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/datasheets/default/backup")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, dl.statusCode());
            Files.write(backupFile, dl.body());
            String restoreOpts = java.util.Base64.getEncoder().encodeToString(JsonSupport.MAPPER.writeValueAsBytes(Map.of(
                    "targetDatasheetId", "demo-restored", "overwrite", false, "activate", false)));
            HttpResponse<String> restored = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/datasheets/restore"))
                            .header("Content-Type", "application/zip")
                            .header("X-Datasheet-Restore-Options", restoreOpts)
                            .POST(HttpRequest.BodyPublishers.ofFile(backupFile))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, restored.statusCode(), restored.body());
            assertEquals(3, getJson(http, baseUrl + "/datasheets/demo-restored/api/v1/datasources/fulfillment/tables/ActiveShipments/rows").path("rows").size());
            assertEquals(68.13, getJson(http, baseUrl + "/datasheets/demo-restored/endpoints/fulfillment/freight-quote").path("returnValue").asDouble(), 0.01);
            assertEquals(6, getJson(http, baseUrl + "/datasheets/demo-restored/api/v1/files/regional-sales/tables/regional-sales/rows").path("rows").size());
        }
    }

    private static JsonNode callMcpTool(
            HttpClient http, String mcpUrl, String sessionId, int id,
            String toolName, Map<String, Object> arguments) throws Exception {
        String body = JsonSupport.MAPPER.writeValueAsString(Map.of(
                "jsonrpc", "2.0", "id", id, "method", "tools/call",
                "params", Map.of("name", toolName, "arguments", arguments)));
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(mcpUrl))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        if (sessionId != null && !sessionId.isBlank()) {
            req.header("Mcp-Session-Id", sessionId);
        }
        HttpResponse<String> resp = http.send(req.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        JsonNode root = JsonSupport.MAPPER.readTree(resp.body());
        assertFalse(root.path("result").path("isError").asBoolean(false), "MCP tool error (" + toolName + "): " + root.toPrettyString());
        String text = root.path("result").path("content").get(0).path("text").asText();
        return JsonSupport.MAPPER.readTree(text);
    }

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), url + ": " + resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Map<String, Object> body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> putJson(HttpClient http, String url, Map<String, Object> body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
