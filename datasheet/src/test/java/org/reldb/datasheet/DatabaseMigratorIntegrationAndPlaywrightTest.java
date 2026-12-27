package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.ColorScheme;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.migrator.DbmsDialect;
import org.reldb.datasheet.migrator.DbmsDialect.ColumnBlueprint;
import org.reldb.datasheet.migrator.DbmsDialect.TableBlueprint;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class DatabaseMigratorIntegrationAndPlaywrightTest {

    private static final String SHARED_SECRET = "migrator-test-jwt-secret-key-at-least-32-bytes-long";
    private static final String ISSUER = "https://idp.migrator.local";
    private static final String AUDIENCE = "datasheet-cells";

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
    void dbmsDialectTypeMappingAndDdlGeneration() {
        // Detection
        assertEquals(DbmsDialect.SQLITE, DbmsDialect.detect("SQLite", "jdbc:sqlite:test.db"));
        assertEquals(DbmsDialect.POSTGRESQL, DbmsDialect.detect("PostgreSQL", null));
        assertEquals(DbmsDialect.MARIADB, DbmsDialect.detect("MariaDB", "jdbc:mariadb://localhost/db"));
        assertEquals(DbmsDialect.MYSQL, DbmsDialect.detect("MySQL", "jdbc:mysql://localhost/db"));
        assertEquals(DbmsDialect.H2, DbmsDialect.detect("H2", "jdbc:h2:mem:test"));
        assertEquals(DbmsDialect.SQLSERVER, DbmsDialect.detect("Microsoft SQL Server", null));
        assertEquals(DbmsDialect.ORACLE, DbmsDialect.detect("Oracle", null));
        assertEquals(DbmsDialect.SYBASE, DbmsDialect.detect("Adaptive Server Enterprise", null));
        assertEquals(DbmsDialect.STANDARD, DbmsDialect.detect("CustomDB", "jdbc:custom://host/db"));

        // Identifier quoting
        assertEquals("\"col\"\"name\"", DbmsDialect.POSTGRESQL.quoteIdentifier("col\"name"));
        assertEquals("`col``name`", DbmsDialect.MYSQL.quoteIdentifier("col`name"));
        assertEquals("`col`", DbmsDialect.MARIADB.quoteIdentifier("col"));
        assertEquals("[col]]name]", DbmsDialect.SQLSERVER.quoteIdentifier("col]name"));

        // Type mappings across all 8 named dialects
        ColumnBlueprint uuidCol = new ColumnBlueprint("id", DatasheetType.UUID, "UUID", null, true, false, true, false, 36, 36, null, null);
        assertEquals("UUID", DbmsDialect.SQLITE.mapColumnType(uuidCol, true, null));
        assertEquals("UUID", DbmsDialect.POSTGRESQL.mapColumnType(uuidCol, true, null));
        assertEquals("UUID", DbmsDialect.H2.mapColumnType(uuidCol, true, null));
        assertEquals("UNIQUEIDENTIFIER", DbmsDialect.SQLSERVER.mapColumnType(uuidCol, true, null));
        assertEquals("CHAR(36)", DbmsDialect.MYSQL.mapColumnType(uuidCol, true, null));
        assertEquals("CHAR(36)", DbmsDialect.MARIADB.mapColumnType(uuidCol, true, null));
        assertEquals("CHAR(36)", DbmsDialect.SYBASE.mapColumnType(uuidCol, true, null));
        assertEquals("VARCHAR2(36)", DbmsDialect.ORACLE.mapColumnType(uuidCol, true, null));

        ColumnBlueprint jsonCol = new ColumnBlueprint("meta", DatasheetType.JSON, "JSONB", null, false, false, false, true, null, null, null, null);
        assertEquals("JSONB", DbmsDialect.POSTGRESQL.mapColumnType(jsonCol, false, null));
        assertEquals("JSON", DbmsDialect.MYSQL.mapColumnType(jsonCol, false, null));
        assertEquals("JSON", DbmsDialect.SQLITE.mapColumnType(jsonCol, false, null));
        assertEquals("NVARCHAR(MAX)", DbmsDialect.SQLSERVER.mapColumnType(jsonCol, false, null));
        assertEquals("CLOB", DbmsDialect.ORACLE.mapColumnType(jsonCol, false, null));
        assertEquals("TEXT", DbmsDialect.H2.mapColumnType(jsonCol, false, null));

        ColumnBlueprint decCol = new ColumnBlueprint("price", DatasheetType.DECIMAL, "DECIMAL", null, false, false, false, false, 12, 12, 2, "0::numeric");
        assertEquals("DECIMAL(12,2)", DbmsDialect.POSTGRESQL.mapColumnType(decCol, false, null));
        assertEquals("NUMBER(12,2)", DbmsDialect.ORACLE.mapColumnType(decCol, false, null));
        assertEquals("REAL", DbmsDialect.SQLITE.mapColumnType(decCol, false, null));

        ColumnBlueprint binCol = new ColumnBlueprint("blob_data", DatasheetType.BINARY, "BLOB", null, false, false, false, true, null, null, null, null);
        assertEquals("BYTEA", DbmsDialect.POSTGRESQL.mapColumnType(binCol, false, null));
        assertEquals("LONGBLOB", DbmsDialect.MYSQL.mapColumnType(binCol, false, null));
        assertEquals("VARBINARY(MAX)", DbmsDialect.SQLSERVER.mapColumnType(binCol, false, null));
        assertEquals("IMAGE", DbmsDialect.SYBASE.mapColumnType(binCol, false, null));
        assertEquals("BINARY LARGE OBJECT", DbmsDialect.H2.mapColumnType(binCol, false, null));

        // Default literal translation & warnings
        List<String> warnings = new ArrayList<>();
        assertEquals("0", DbmsDialect.H2.translateDefault("Items", decCol, DbmsDialect.POSTGRESQL, warnings));
        ColumnBlueprint tsCol = new ColumnBlueprint("created_at", DatasheetType.TIMESTAMP, "DATETIME", null, false, false, false, false, null, null, null, "now()");
        assertEquals("CURRENT_TIMESTAMP", DbmsDialect.SQLITE.translateDefault("Items", tsCol, DbmsDialect.POSTGRESQL, warnings));
        assertEquals("SYSTIMESTAMP", DbmsDialect.ORACLE.translateDefault("Items", tsCol, DbmsDialect.POSTGRESQL, warnings));
        ColumnBlueprint weirdCol = new ColumnBlueprint("code", DatasheetType.STRING, "TEXT", null, false, false, false, true, 50, null, null, "custom_fn_xyz()");
        assertNull(DbmsDialect.MYSQL.translateDefault("Items", weirdCol, DbmsDialect.POSTGRESQL, warnings));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("custom_fn_xyz()")));

        // DDL generation with auto-inc PK and FK quirks
        ColumnBlueprint autoPk = new ColumnBlueprint("id", DatasheetType.INTEGER, "INTEGER", null, true, true, false, false, null, null, null, null);
        TableBlueprint bp = new TableBlueprint("Orders", "Orders", "TABLE", List.of("id"), List.of(autoPk, decCol), List.of(), List.of());
        assertTrue(DbmsDialect.SQLITE.buildCreateTableDdl(bp, false, DbmsDialect.H2, null, warnings).contains("INTEGER PRIMARY KEY AUTOINCREMENT"));
        assertTrue(DbmsDialect.POSTGRESQL.buildCreateTableDdl(bp, false, DbmsDialect.SQLITE, null, warnings).contains("BIGINT GENERATED BY DEFAULT AS IDENTITY NOT NULL"));
        assertTrue(DbmsDialect.MYSQL.buildCreateTableDdl(bp, false, DbmsDialect.SQLITE, null, warnings).contains("BIGINT AUTO_INCREMENT NOT NULL"));
        assertTrue(DbmsDialect.SQLSERVER.buildCreateTableDdl(bp, false, DbmsDialect.SQLITE, null, warnings).contains("BIGINT IDENTITY(1,1) NOT NULL"));
        assertTrue(DbmsDialect.ORACLE.buildCreateTableDdl(bp, false, DbmsDialect.SQLITE, null, warnings).contains("NUMBER(19) GENERATED BY DEFAULT AS IDENTITY NOT NULL"));
        assertTrue(DbmsDialect.SYBASE.buildCreateTableDdl(bp, false, DbmsDialect.SQLITE, null, warnings).contains("NUMERIC(19,0) IDENTITY NOT NULL"));

        // FK quirks: Oracle omits ON UPDATE and RESTRICT; SQL Server maps RESTRICT -> NO ACTION
        ForeignKeyMetadata fk = new ForeignKeyMetadata("fk_o_c", List.of("c_id"), "Customers", List.of("id"), "RESTRICT", "CASCADE");
        List<String> fkWarnings = new ArrayList<>();
        String oracleFk = DbmsDialect.ORACLE.buildAddForeignKeyDdl("Orders", fk, fkWarnings);
        assertFalse(oracleFk.contains("ON UPDATE"));
        assertFalse(oracleFk.contains("RESTRICT"));
        assertEquals(2, fkWarnings.size());
        String mssqlFk = DbmsDialect.SQLSERVER.buildAddForeignKeyDdl("Orders", fk, fkWarnings);
        assertFalse(mssqlFk.contains("RESTRICT"));
        assertTrue(mssqlFk.contains("ON UPDATE CASCADE"));
    }

    @Test
    void wholeDatabaseCrossDbmsCopySqliteToH2AndBack(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path srcSqlite = tempDir.resolve("src.db");
        Path h2Path = tempDir.resolve("mid-h2");
        Path roundTripSqlite = tempDir.resolve("rt.db");

        UUID uuid1 = UUID.fromString("11111111-1111-4111-8111-111111111111");
        UUID uuid2 = UUID.fromString("22222222-2222-4222-8222-222222222222");
        byte[] bin1 = new byte[]{1, 2, 3, 4, 127, -128};
        byte[] bin2 = "hello-binary".getBytes(StandardCharsets.UTF_8);

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + srcSqlite);
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
            st.execute("""
                    CREATE TABLE Tenants (
                        tenant_id INTEGER NOT NULL,
                        region_code TEXT NOT NULL,
                        name TEXT NOT NULL,
                        PRIMARY KEY (tenant_id, region_code)
                    )""");
            st.execute("""
                    CREATE TABLE Employees (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        tenant_id INTEGER NOT NULL,
                        region_code TEXT NOT NULL,
                        manager_id INTEGER,
                        email TEXT NOT NULL,
                        salary REAL NOT NULL,
                        active INTEGER NOT NULL,
                        hire_date TEXT,
                        created_ts TEXT,
                        ext_id UUID,
                        metadata JSON,
                        avatar BLOB,
                        notes TEXT,
                        FOREIGN KEY (tenant_id, region_code) REFERENCES Tenants(tenant_id, region_code) ON DELETE CASCADE,
                        FOREIGN KEY (manager_id) REFERENCES Employees(id) ON DELETE SET NULL
                    )""");
            st.execute("CREATE UNIQUE INDEX idx_emp_email ON Employees(email)");
            st.execute("CREATE INDEX idx_emp_salary ON Employees(salary)");
            st.execute("CREATE VIEW ActiveEmployees AS SELECT id, email FROM Employees WHERE active = 1");

            st.execute("INSERT INTO Tenants (tenant_id, region_code, name) VALUES (1, 'US', 'Acme US'), (2, 'EU', 'Acme EU')");
            // Intentionally insert row 10 referencing manager row 20 (self-ref forward pointer!)
            st.execute("PRAGMA foreign_keys = OFF");
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO Employees (id, tenant_id, region_code, manager_id, email, salary, active, hire_date, created_ts, ext_id, metadata, avatar, notes)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
                ps.setLong(1, 10);
                ps.setLong(2, 1);
                ps.setString(3, "US");
                ps.setLong(4, 20);
                ps.setString(5, "alice@acme.example");
                ps.setDouble(6, 125000.50);
                ps.setInt(7, 1);
                ps.setString(8, "2024-03-15");
                ps.setString(9, "2024-03-15T10:20:30Z");
                ps.setString(10, uuid1.toString());
                ps.setString(11, "{\"team\":\"core\"}");
                ps.setBytes(12, bin1);
                ps.setString(13, "Multi\nline note");
                ps.executeUpdate();

                ps.setLong(1, 20);
                ps.setLong(2, 2);
                ps.setString(3, "EU");
                ps.setNull(4, java.sql.Types.INTEGER);
                ps.setString(5, "bob@acme.example");
                ps.setDouble(6, 150000.75);
                ps.setInt(7, 0);
                ps.setString(8, "2023-07-01");
                ps.setString(9, "2023-07-01T08:00:00Z");
                ps.setString(10, uuid2.toString());
                ps.setString(11, "{\"team\":\"platform\"}");
                ps.setBytes(12, bin2);
                ps.setNull(13, java.sql.Types.VARCHAR);
                ps.executeUpdate();
            }
            st.execute("PRAGMA foreign_keys = ON");
        }

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("mig-rt-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "src-sqlite",
                    "jdbcUrl", "jdbc:sqlite:" + srcSqlite.toAbsolutePath())).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "mid-h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Path.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa",
                    "password", "",
                    "driverClassName", "org.h2.Driver")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "rt-sqlite",
                    "jdbcUrl", "jdbc:sqlite:" + roundTripSqlite.toAbsolutePath())).statusCode());

            // Attach custom type, UUID auto-gen, and manual lookup to source table
            assertEquals(200, putJson(http, baseUrl + "/datasheets/default/api/v1/types/columns", Map.of(
                    "datasourceId", "src-sqlite", "tableName", "Employees", "columnName", "email", "typeName", "EMAIL")).statusCode());
            server.getTypeService().setColumnAutoGenerated("src-sqlite", "Employees", "ext_id", true);
            HttpResponse<String> lookupResp = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups", Map.of(
                    "datasourceId", "src-sqlite",
                    "tableName", "Employees",
                    "columnName", "region_code",
                    "sourceType", "TABLE",
                    "targetDatasourceId", "src-sqlite",
                    "targetTable", "Tenants",
                    "valueColumn", "region_code",
                    "displayColumns", List.of("name")));
            assertEquals(200, lookupResp.statusCode(), lookupResp.body());

            // 1. Dry-run plan (must have zero side effects)
            HttpResponse<String> planResp = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/src-sqlite/migrate/plan", Map.of(
                    "mode", "COPY",
                    "targetDatasourceId", "mid-h2"));
            assertEquals(200, planResp.statusCode(), planResp.body());
            JsonNode plan = JsonSupport.MAPPER.readTree(planResp.body());
            assertTrue(plan.path("canExecute").asBoolean(), plan.toPrettyString());
            assertEquals("SQLITE", plan.path("sourceDialect").asText());
            assertEquals("H2", plan.path("targetDialect").asText());
            assertEquals(2, plan.path("totalTables").asInt());
            assertEquals(4, plan.path("totalEstimatedRows").asLong());
            assertEquals(2, plan.path("totalForeignKeys").asInt());
            assertEquals(2, plan.path("totalIndexes").asInt());
            assertEquals("Tenants", plan.path("tables").get(0).path("sourceTable").asText());
            assertEquals("Employees", plan.path("tables").get(1).path("sourceTable").asText());
            assertTrue(plan.path("skippedViews").toString().contains("ActiveEmployees"));
            assertTrue(plan.path("ddlScript").asText().contains("CREATE TABLE"));
            assertEquals(0, getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/mid-h2/tables").path("tables").size());

            // 2. Execute SQLite -> H2
            HttpResponse<String> execResp = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/src-sqlite/migrate", Map.of(
                    "mode", "COPY",
                    "targetDatasourceId", "mid-h2"));
            assertEquals(200, execResp.statusCode(), execResp.body());
            JsonNode res = JsonSupport.MAPPER.readTree(execResp.body());
            assertEquals(2, res.path("tablesMigrated").asInt());
            assertEquals(4, res.path("totalRowsCopied").asLong());
            assertEquals(2, res.path("foreignKeysCreated").asInt());
            assertEquals(2, res.path("indexesCreated").asInt());
            assertEquals(1, res.path("metadataCopied").path("customTypes").asInt());
            assertEquals(1, res.path("metadataCopied").path("autoGeneratedColumns").asInt());
            assertEquals(1, res.path("metadataCopied").path("lookups").asInt());

            // Verify lookup target repointed to mid-h2 on copied metadata
            var copiedLookup = server.getLookupRegistry().find("mid-h2", "Employees", "region_code");
            assertTrue(copiedLookup.isPresent());
            assertEquals("mid-h2", copiedLookup.get().targetDatasourceId());

            // Verify identity sequence reset on H2: inserting a new Employee without id gets >= 21
            HttpResponse<String> insH2 = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/mid-h2/tables/Employees/rows", Map.of(
                    "tenant_id", 1, "region_code", "US", "email", "carol@acme.example", "salary", 90000.0, "active", true));
            assertEquals(201, insH2.statusCode(), insH2.body());
            long newId = JsonSupport.MAPPER.readTree(insH2.body()).path("row").path("id").asLong();
            assertTrue(newId >= 21L, "Expected identity sequence restarted past 20, got " + newId + " body=" + insH2.body());

            // Verify H2 schema has FKs and custom type enriched
            JsonNode h2EmpSchema = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/mid-h2/tables/Employees/schema");
            assertEquals(2, h2EmpSchema.path("foreignKeys").size());
            assertEquals("EMAIL", findCol(h2EmpSchema, "email").path("customType").asText());
            assertTrue(findCol(h2EmpSchema, "ext_id").path("autoGenerated").asBoolean());

            // 3. Round-trip back H2 -> fresh SQLite
            HttpResponse<String> backResp = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/mid-h2/migrate", Map.of(
                    "mode", "COPY",
                    "targetDatasourceId", "rt-sqlite"));
            assertEquals(200, backResp.statusCode(), backResp.body());
            JsonNode backRes = JsonSupport.MAPPER.readTree(backResp.body());
            assertEquals(2, backRes.path("tablesMigrated").asInt());
            assertEquals(5, backRes.path("totalRowsCopied").asLong());

            // Verify binary, UUID, JSON, notes, and PRAGMA foreign_key_check on round-trip SQLite
            try (Connection rtConn = DriverManager.getConnection("jdbc:sqlite:" + roundTripSqlite);
                 Statement st = rtConn.createStatement()) {
                try (ResultSet fkChk = st.executeQuery("PRAGMA foreign_key_check")) {
                    assertFalse(fkChk.next(), "Expected zero FK violations on round-trip SQLite DB");
                }
                try (ResultSet rs = st.executeQuery("SELECT email, avatar, ext_id, metadata, notes FROM Employees WHERE id = 10")) {
                    assertTrue(rs.next());
                    assertEquals("alice@acme.example", rs.getString("email"));
                    assertArrayEquals(bin1, rs.getBytes("avatar"));
                    assertEquals(uuid1.toString(), rs.getString("ext_id"));
                    assertTrue(rs.getString("metadata").contains("core"));
                    assertEquals("Multi\nline note", rs.getString("notes"));
                }
            }
        }
    }

    @Test
    void singleTableCopyConflictPoliciesAndSchemaOnly(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path h2Path = tempDir.resolve("tgt-h2");
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("tbl-copy-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "tgt-h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Path.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa",
                    "password", "",
                    "driverClassName", "org.h2.Driver")).statusCode());

            // 1. Copy Orders (has external FKs to Suppliers/Locations/Inventory not yet in tgt-h2) with rename
            HttpResponse<String> planResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/migrate/plan",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "OrdersCopy"));
            assertEquals(200, planResp.statusCode(), planResp.body());
            JsonNode plan = JsonSupport.MAPPER.readTree(planResp.body());
            assertTrue(plan.path("canExecute").asBoolean());
            assertTrue(plan.path("warnings").toString().contains("Skipping FK"), "Expected skipped FK warning: " + plan.path("warnings"));

            HttpResponse<String> copyResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "OrdersCopy"));
            assertEquals(200, copyResp.statusCode(), copyResp.body());
            long origOrdersCount = JsonSupport.MAPPER.readTree(copyResp.body()).path("totalRowsCopied").asLong();
            assertTrue(origOrdersCount > 0);

            // 2. FAIL policy returns 409
            HttpResponse<String> failResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "OrdersCopy", "ifTableExists", "FAIL"));
            assertEquals(409, failResp.statusCode(), failResp.body());

            // 3. SKIP policy skips cleanly
            HttpResponse<String> skipResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "OrdersCopy", "ifTableExists", "SKIP"));
            assertEquals(200, skipResp.statusCode(), skipResp.body());
            assertEquals(1, JsonSupport.MAPPER.readTree(skipResp.body()).path("tablesSkipped").asInt());

            // 4. APPEND adds rows into an existing target table without conflicting keys
            try (Connection h2Conn = DriverManager.getConnection(
                    "jdbc:h2:file:" + h2Path.toAbsolutePath() + ";MODE=PostgreSQL", "sa", "");
                 Statement st = h2Conn.createStatement()) {
                st.execute("DELETE FROM \"OrdersCopy\"");
            }
            HttpResponse<String> appendResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "OrdersCopy", "ifTableExists", "APPEND"));
            assertEquals(200, appendResp.statusCode(), appendResp.body());
            assertEquals(origOrdersCount,
                    JsonSupport.MAPPER.readTree(appendResp.body()).path("tableResults").get(0).path("targetRowsAfter").asLong());

            // 5. TRUNCATE_AND_LOAD resets row count back to original
            HttpResponse<String> truncResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "OrdersCopy", "ifTableExists", "TRUNCATE_AND_LOAD"));
            assertEquals(200, truncResp.statusCode(), truncResp.body());
            assertEquals(origOrdersCount,
                    JsonSupport.MAPPER.readTree(truncResp.body()).path("tableResults").get(0).path("targetRowsAfter").asLong());

            // 6. REPLACE with copyData=false creates empty table
            HttpResponse<String> schemaOnlyResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "OrdersCopy",
                            "ifTableExists", "REPLACE", "copyData", false));
            assertEquals(200, schemaOnlyResp.statusCode(), schemaOnlyResp.body());
            assertEquals(0L,
                    JsonSupport.MAPPER.readTree(schemaOnlyResp.body()).path("tableResults").get(0).path("targetRowsAfter").asLong());

            // 7. When parent table exists in target, FK IS preserved!
            assertEquals(200, postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Suppliers/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "Suppliers")).statusCode());
            HttpResponse<String> withParentResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/migrate",
                    Map.of("mode", "COPY", "targetDatasourceId", "tgt-h2", "targetTable", "OrdersWithFk"));
            assertEquals(200, withParentResp.statusCode(), withParentResp.body());
            assertEquals(1, JsonSupport.MAPPER.readTree(withParentResp.body()).path("foreignKeysCreated").asInt());
        }
    }

    @Test
    void singleTableMigrateMovesTableAndUpdatesReferences(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path srcDb = tempDir.resolve("src.db");
        Path tgtH2 = tempDir.resolve("tgt-h2");
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("tbl-mig-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "src-db", "jdbcUrl", "jdbc:sqlite:" + srcDb.toAbsolutePath())).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "tgt-db",
                    "jdbcUrl", "jdbc:h2:file:" + tgtH2.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa", "password", "", "driverClassName", "org.h2.Driver")).statusCode());

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/src-db/tables", Map.of(
                    "tableName", "Items",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                            Map.of("name", "title", "datasheetType", "STRING", "nullable", false)))).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/src-db/tables/Items/rows",
                    Map.of("title", "Widget")).statusCode());

            // Create Form, Report, Derived View, Hook, and Lookup referencing (src-db, Items)
            HttpResponse<String> formResp = postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "items-form", "title", "Items Form", "datasourceId", "src-db", "tableName", "Items"));
            assertEquals(201, formResp.statusCode(), formResp.body());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/reports", Map.of(
                    "id", "items-report", "title", "Items Report", "datasourceId", "src-db", "tableName", "Items")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "items-view", "kind", "SQL_QUERY", "sourceDatasourceId", "src-db",
                    "sql", "SELECT id, title FROM Items",
                    "inputs", List.of(Map.of("alias", "Items", "datasourceId", "src-db", "tableName", "Items")))).statusCode());
            server.getHookRegistry().register(new org.reldb.datasheet.execution.PluginHook(
                    "hook-items", "src-db", "Items", "title", "PriceGuardPlugin", null, null, null, "jvm-inprocess"));
            HttpResponse<String> lookupResp = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups", Map.of(
                    "datasourceId", "src-db", "tableName", "Items", "columnName", "title",
                    "sourceType", "STATIC", "staticOptions", List.of(Map.of("value", "Widget", "label", "Widget"))));
            assertEquals(200, lookupResp.statusCode(), lookupResp.body());

            // Execute MIGRATE with DROP_TABLES and reference updates
            HttpResponse<String> migResp = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/src-db/tables/Items/migrate",
                    Map.of(
                            "mode", "MIGRATE",
                            "targetDatasourceId", "tgt-db",
                            "targetTable", "ItemsMoved",
                            "updateReferences", true,
                            "sourceAction", "DROP_TABLES"));
            assertEquals(200, migResp.statusCode(), migResp.body());
            JsonNode migJson = JsonSupport.MAPPER.readTree(migResp.body());
            assertEquals(1, migJson.path("sourceTablesDropped").asInt());
            assertEquals(1, migJson.path("totalRowsCopied").asLong());
            assertTrue(migJson.path("updatedReferences").path("total").asInt() >= 4);

            // Verify source table dropped and target table populated
            assertFalse(getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/src-db/tables").path("tables").toString().contains("Items"));
            JsonNode tgtRows = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/tgt-db/tables/ItemsMoved/rows");
            assertEquals(1, tgtRows.path("rows").size());
            assertEquals("Widget", tgtRows.path("rows").get(0).path("title").asText());

            // Verify Form, Report, View, Hook, Lookup all updated to (tgt-db, ItemsMoved)
            var form = server.getFormCatalog().get("items-form");
            assertEquals("tgt-db", form.datasourceId());
            assertEquals("ItemsMoved", form.tableName());
            var report = server.getReportCatalog().get("items-report");
            assertEquals("tgt-db", report.datasourceId());
            assertEquals("ItemsMoved", report.tableName());
            var view = server.getDerivedCatalog().get("items-view");
            assertEquals("tgt-db", view.sourceDatasourceId());
            assertEquals("tgt-db", view.inputs().getFirst().datasourceId());
            assertEquals("ItemsMoved", view.inputs().getFirst().tableName());
            assertTrue(view.sql().contains("ItemsMoved"));
            assertEquals(1, server.getHookRegistry().findForTable("tgt-db", "ItemsMoved").size());
            assertTrue(server.getLookupRegistry().find("tgt-db", "ItemsMoved", "title").isPresent());
        }
    }

    @Test
    void wholeDatabaseMigrateUpdatesReferencesAndDisconnectsSource(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path tgtH2 = tempDir.resolve("inv-h2");
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("db-mig-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "inventory-h2",
                    "jdbcUrl", "jdbc:h2:file:" + tgtH2.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa", "password", "", "driverClassName", "org.h2.Driver")).statusCode());

            HttpResponse<String> migResp = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/migrate", Map.of(
                    "mode", "MIGRATE",
                    "targetDatasourceId", "inventory-h2",
                    "updateReferences", true,
                    "sourceAction", "DISCONNECT_SOURCE"));
            assertEquals(200, migResp.statusCode(), migResp.body());
            JsonNode migJson = JsonSupport.MAPPER.readTree(migResp.body());
            assertEquals(6, migJson.path("tablesMigrated").asInt());
            assertEquals(6, migJson.path("foreignKeysCreated").asInt());
            assertTrue(migJson.path("sourceDisconnected").asBoolean());

            // Verify inventory disconnected and inventory-h2 ERD shows 6 entities & 6 relationships
            assertFalse(server.getCatalog().exists("inventory"));
            JsonNode erd = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory-h2/erd");
            assertEquals(6, erd.path("entities").size());
            assertEquals(6, erd.path("relationships").size());

            // Any seeded forms/views/reports that pointed to 'inventory' should now point to 'inventory-h2'
            boolean anyInventoryLeftInForms = server.getFormCatalog().listForms().stream()
                    .anyMatch(f -> "inventory".equalsIgnoreCase(f.datasourceId()));
            assertFalse(anyInventoryLeftInForms, "Expected seeded forms migrated off 'inventory'");
        }
    }

    @Test
    void readOnlyGuardsIamAndMcpTool(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("mig-iam-cell", "127.0.0.1", 0, tempDir.resolve("cell"), true, null)
                .withAuth(true, SHARED_SECRET, null, null, ISSUER, AUDIENCE);
        long now = Instant.now().getEpochSecond();
        String adminToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "admin", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600, "roles", List.of("admin")));
        String readerToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "reader", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600, "roles", List.of("reader")));

        Path roSqlite = tempDir.resolve("ro.db");
        Path rwSqlite = tempDir.resolve("rw.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + roSqlite);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE Notes (id INTEGER PRIMARY KEY, body TEXT)");
            st.execute("INSERT INTO Notes (id, body) VALUES (1, 'Read-only note')");
        }

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postAuthJson(http, baseUrl + "/datasheets/default/api/v1/datasources", adminToken, Map.of(
                    "id", "ro-src", "jdbcUrl", "jdbc:sqlite:" + roSqlite.toAbsolutePath(), "readOnly", true)).statusCode());
            assertEquals(201, postAuthJson(http, baseUrl + "/datasheets/default/api/v1/datasources", adminToken, Map.of(
                    "id", "rw-tgt", "jdbcUrl", "jdbc:sqlite:" + rwSqlite.toAbsolutePath(), "readOnly", false)).statusCode());

            // Non-admin gets 403 on execute
            HttpResponse<String> denied = postAuthJson(http, baseUrl + "/datasheets/default/api/v1/migrator/execute", readerToken, Map.of(
                    "scope", "TABLE", "mode", "COPY", "sourceDatasourceId", "ro-src",
                    "targetDatasourceId", "rw-tgt", "sourceTable", "Notes"));
            assertEquals(403, denied.statusCode(), denied.body());

            // Copying INTO read-only target is blocked (409)
            HttpResponse<String> roTarget = postAuthJson(http, baseUrl + "/datasheets/default/api/v1/migrator/execute", adminToken, Map.of(
                    "scope", "TABLE", "mode", "COPY", "sourceDatasourceId", "ro-src",
                    "targetDatasourceId", "ro-src", "sourceTable", "Notes", "targetTable", "NotesCopy"));
            assertEquals(409, roTarget.statusCode(), roTarget.body());

            // Dropping from read-only source is blocked on plan
            HttpResponse<String> roDropPlan = postAuthJson(http, baseUrl + "/datasheets/default/api/v1/migrator/plan", adminToken, Map.of(
                    "scope", "TABLE", "mode", "MIGRATE", "sourceDatasourceId", "ro-src",
                    "targetDatasourceId", "rw-tgt", "sourceTable", "Notes", "sourceAction", "DROP_TABLES"));
            assertEquals(200, roDropPlan.statusCode());
            assertFalse(JsonSupport.MAPPER.readTree(roDropPlan.body()).path("canExecute").asBoolean());

            // Copying FROM read-only source via MCP tool works cleanly
            String mcpUrl = baseUrl + "/mcp";
            HttpResponse<String> initResp = postAuthJson(http, mcpUrl, adminToken, Map.of(
                    "jsonrpc", "2.0", "id", 1, "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-06-18",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "test", "version", "1.0"))));
            assertEquals(200, initResp.statusCode(), initResp.body());
            String sessionId = initResp.headers().firstValue("Mcp-Session-Id").orElse("");

            JsonNode mcpPlan = callMigratorTool(http, mcpUrl, adminToken, sessionId, 2, Map.of(
                    "action", "plan", "scope", "DATABASE", "mode", "COPY",
                    "sourceDatasourceId", "ro-src", "targetDatasourceId", "rw-tgt"));
            assertTrue(mcpPlan.path("canExecute").asBoolean(), mcpPlan.toPrettyString());

            JsonNode mcpExec = callMigratorTool(http, mcpUrl, adminToken, sessionId, 3, Map.of(
                    "action", "execute", "scope", "DATABASE", "mode", "COPY",
                    "sourceDatasourceId", "ro-src", "targetDatasourceId", "rw-tgt"));
            assertEquals(1, mcpExec.path("tablesMigrated").asInt(), mcpExec.toPrettyString());
            assertEquals(1, mcpExec.path("totalRowsCopied").asLong());
        }
    }

    @Test
    void playwrightDatabaseAndTableMigratorUiFlows(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-pw");
        Path h2Target = tempDir.resolve("pw-h2");
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("mig-pw-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "target-h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Target.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa", "password", "", "driverClassName", "org.h2.Driver")).statusCode());

            try (BrowserContext ctx = browser.newContext(new Browser.NewContextOptions()
                    .setViewportSize(1440, 900)
                    .setColorScheme(ColorScheme.DARK))) {
                Page page = ctx.newPage();
                page.onDialog(Dialog::accept);
                page.navigate(baseUrl + "/");
                page.waitForSelector("#sql-nav .tree-group[data-group-key='sql:inventory'] button.sql-migrate-open-btn");

                // 1. Sidebar button layout: Migrate sits alongside ERD, SQL, + Table, Edit with 0 .btn-icon
                assertEquals(0, page.locator("#sql-nav .btn-icon").count());
                Locator invGroup = page.locator("#sql-nav .tree-group[data-group-key='sql:inventory']");
                Locator invToggle = invGroup.locator(":scope > .nav-group-header > .nav-group-toggle");
                Locator invActions = invGroup.locator(":scope > .nav-group-header > .nav-group-actions");
                Locator migrateBtn = invActions.locator("button.sql-migrate-open-btn");
                assertThat(migrateBtn).isVisible();
                assertThat(migrateBtn).hasText("Migrate");
                BoundingBox toggleBox = invToggle.boundingBox();
                BoundingBox migBox = migrateBtn.boundingBox();
                assertNotNull(toggleBox);
                assertNotNull(migBox);
                assertTrue(migBox.y >= toggleBox.y + toggleBox.height - 2.0);

                // 2. Open Database Migrator from sidebar, preview plan & DDL, execute Copy Database -> target-h2
                migrateBtn.click();
                assertThat(page.locator("#migrator-panel")).isVisible();
                assertEquals("row", page.evaluate("() => getComputedStyle(document.querySelector('.migrator-mode-bar')).flexDirection"),
                        ".migrator-mode-bar should lay out horizontally as a row");
                page.locator("#migrator-target-ds").selectOption("target-h2");
                assertThat(page.locator("#migrator-target-ds")).hasValue("target-h2");
                page.waitForSelector("#migrator-status.is-ok");
                page.waitForSelector("#migrator-plan-tables .migrator-table-card");
                String ddlPreview = page.locator("#migrator-ddl-preview").textContent();
                assertNotNull(ddlPreview);
                assertTrue(ddlPreview.contains("CREATE TABLE"));
                page.locator("#migrator-execute-btn").click();
                page.waitForSelector("#migrator-result-section:not(.hidden)");
                assertThat(page.locator("#migrator-result-summary")).containsText("6 table(s) processed");
                page.locator("#migrator-close-btn").click();
                assertThat(page.locator("#migrator-panel")).isHidden();

                // Sidebar should now list all 6 tables under target-h2
                assertThat(page.locator("#sql-nav .tree-group[data-group-key='sql:target-h2'] .nav-item")).hasCount(6);

                // 3. Migrate Table button hidden on non-SQL view (ERD), visible on SQL table
                page.locator("#sql-nav .tree-group[data-group-key='sql:inventory'] button.sql-erd-open-btn").click();
                assertThat(page.locator("#erd-viewer-view")).isVisible();
                assertThat(page.locator("#migrate-table-from-grid-btn")).isHidden();

                // Dropping CostCenters alone is blocked because Budgets has a foreign key referencing it
                page.locator("#sql-nav .nav-item[data-nav-key='sql:finance:CostCenters']").click();
                page.waitForSelector("#migrate-table-from-grid-btn:not(.hidden)");
                assertThat(page.locator("#migrate-table-from-grid-btn")).hasText("Migrate Table");
                page.locator("#migrate-table-from-grid-btn").click();
                assertThat(page.locator("#migrator-panel")).isVisible();
                page.locator("#migrator-target-ds").selectOption("target-h2");
                page.locator("#migrator-mode-migrate-btn").click();
                page.locator("#migrator-source-action").selectOption("DROP_TABLES");
                page.waitForSelector("#migrator-status.is-error");
                assertThat(page.locator("#migrator-execute-btn")).isDisabled();
                assertThat(page.locator("#migrator-messages")).containsText("Blocked:");
                page.locator("#migrator-close-btn").click();

                // 4. Open leaf table Invoices, click Migrate Table, switch to Migrate mode, drop source table, execute, and open target
                page.locator("#sql-nav .nav-item[data-nav-key='sql:finance:Invoices']").click();
                page.waitForSelector("#migrate-table-from-grid-btn:not(.hidden)");
                page.locator("#migrate-table-from-grid-btn").click();
                assertThat(page.locator("#migrator-panel")).isVisible();
                assertThat(page.locator("#migrator-scope-table-btn")).hasAttribute("aria-pressed", "true");
                assertThat(page.locator("#migrator-source-table")).hasValue("Invoices");
                page.locator("#migrator-target-ds").selectOption("target-h2");
                page.locator("#migrator-mode-migrate-btn").click();
                page.locator("#migrator-source-action").selectOption("DROP_TABLES");
                page.waitForSelector("#migrator-status.is-ok");
                assertThat(page.locator("#migrator-execute-btn")).isEnabled();
                page.locator("#migrator-execute-btn").click();
                page.waitForSelector("#migrator-result-section:not(.hidden)");
                assertThat(page.locator("#migrator-result-summary")).containsText("1 source table(s) dropped");

                page.locator("#migrator-open-target-btn").click();
                assertThat(page.locator("#migrator-panel")).isHidden();
                assertThat(page.locator("#grid-title")).containsText("Invoices");
                assertThat(page.locator("#sql-nav .nav-item[data-nav-key='sql:finance:Invoices']")).hasCount(0);
            }
        }
    }

    // ==================== Helpers ====================

    private static JsonNode findCol(JsonNode schema, String colName) {
        for (JsonNode c : schema.path("columns")) {
            if (colName.equalsIgnoreCase(c.path("name").asText())) {
                return c;
            }
        }
        throw new AssertionError("Column not found: " + colName);
    }

    private static JsonNode callMigratorTool(
            HttpClient http, String mcpUrl, String token, String sessionId, int id,
            Map<String, Object> arguments) throws Exception {
        String body = JsonSupport.MAPPER.writeValueAsString(Map.of(
                "jsonrpc", "2.0", "id", id, "method", "tools/call",
                "params", Map.of("name", "migrate_database_or_table", "arguments", arguments)));
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(mcpUrl))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token);
        if (sessionId != null && !sessionId.isBlank()) {
            req.header("Mcp-Session-Id", sessionId);
        }
        HttpResponse<String> resp = http.send(req.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        JsonNode root = JsonSupport.MAPPER.readTree(resp.body());
        assertFalse(root.path("result").path("isError").asBoolean(false), "MCP tool error: " + root.toPrettyString());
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

    private static HttpResponse<String> postAuthJson(
            HttpClient http, String url, String token, Map<String, Object> body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
