package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.AddColumnRequest;
import org.reldb.datasheet.catalog.CreateTableRequest;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.TableMetadata;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

/**
 * End-to-end integration tests for:
 * <ul>
 *     <li>Single &amp; composite Foreign Keys (CASCADE, SET NULL, RESTRICT) on SQLite &amp; H2</li>
 *     <li>Implicit Liquibase migrations, pre-drop archival &amp; non-destructive revert, audit, prune, export, deploy</li>
 *     <li>Automatic FK lookups (single &amp; composite) and manual STATIC / TABLE / CODE (incl. Git-compiled) lookups</li>
 *     <li>DatasheetManifest lookup persistence across save/switch/export/import</li>
 *     <li>MCP tools for FK schema, migrations/audit, and column lookups</li>
 * </ul>
 */
class SchemaFkMigrationLookupTest {

    private static final String GIT_LOOKUP_PLUGIN_SOURCE = """
            package org.reldb.datasheet.dynamic;

            import org.reldb.datasheet.sdk.ActionResponse;
            import org.reldb.datasheet.sdk.CellContext;
            import org.reldb.datasheet.sdk.CellPlugin;
            import org.reldb.datasheet.sdk.LookupOption;
            import org.reldb.datasheet.sdk.TriggerEvent;

            import java.util.List;
            import java.util.Map;

            public class RegionTierLookupPlugin implements CellPlugin {
                @Override
                public String getName() {
                    return "RegionTierLookupPlugin";
                }

                @Override
                public void onAttach(CellContext context) {
                }

                @Override
                public ActionResponse handleTrigger(TriggerEvent event) {
                    return ActionResponse.approve();
                }

                @Override
                public List<LookupOption> provideLookupOptions(
                        String datasourceId,
                        String tableName,
                        String columnName,
                        Map<String, Object> params) {
                    Object region = params != null ? params.get("region") : null;
                    String suffix = region != null ? String.valueOf(region) : "GLOBAL";
                    return List.of(
                            new LookupOption("GOLD-" + suffix, "Gold Tier (" + suffix + ")"),
                            new LookupOption("SILVER-" + suffix, "Silver Tier (" + suffix + ")")
                    );
                }
            }
            """;

    @Test
    void foreignKeysCascadeCompositeAndIntrospectionOnSqliteAndH2(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("fk-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Register writable H2 datasource alongside a fresh SQLite datasource
            Path sqlitePath = tempDir.resolve("fk-sqlite.db");
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "fk-sqlite",
                    "jdbcUrl", "jdbc:sqlite:" + sqlitePath,
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false)).statusCode());

            Path h2Path = tempDir.resolve("fk-h2");
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "fk-h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Path + ";MODE=PostgreSQL",
                    "username", "sa",
                    "password", "",
                    "driverClassName", "org.h2.Driver",
                    "readOnly", false)).statusCode());

            for (String dsId : List.of("fk-sqlite", "fk-h2")) {
                // 1. Parent table with single PK
                HttpResponse<String> custRes = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables", Map.of(
                        "tableName", "customers",
                        "columns", List.of(
                                Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                                Map.of("name", "name", "datasheetType", "STRING", "nullable", false)
                        )));
                assertEquals(201, custRes.statusCode(), custRes.body());

                // 2. Parent table with composite PK (tenant_id, dept_code)
                HttpResponse<String> deptRes = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables", Map.of(
                        "tableName", "departments",
                        "columns", List.of(
                                Map.of("name", "tenant_id", "datasheetType", "INTEGER", "primaryKey", true, "nullable", false),
                                Map.of("name", "dept_code", "datasheetType", "STRING", "primaryKey", true, "nullable", false),
                                Map.of("name", "dept_name", "datasheetType", "STRING", "nullable", false)
                        )));
                assertEquals(201, deptRes.statusCode(), deptRes.body());

                // 3. Child table with single FK (CASCADE) AND composite FK (CASCADE/CASCADE)
                HttpResponse<String> ordersRes = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables", Map.of(
                        "tableName", "orders",
                        "columns", List.of(
                                Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                                Map.of("name", "customer_id", "datasheetType", "INTEGER", "nullable", false),
                                Map.of("name", "tenant_id", "datasheetType", "INTEGER", "nullable", false),
                                Map.of("name", "dept_code", "datasheetType", "STRING", "nullable", false),
                                Map.of("name", "total", "datasheetType", "DECIMAL", "nullable", false)
                        ),
                        "foreignKeys", List.of(
                                Map.of(
                                        "name", "fk_orders_customer",
                                        "columns", List.of("customer_id"),
                                        "referencedTable", "customers",
                                        "referencedColumns", List.of("id"),
                                        "onDelete", "CASCADE",
                                        "onUpdate", "NO ACTION"
                                ),
                                Map.of(
                                        "name", "fk_orders_dept_comp",
                                        "columns", List.of("tenant_id", "dept_code"),
                                        "referencedTable", "departments",
                                        "referencedColumns", List.of("tenant_id", "dept_code"),
                                        "onDelete", "CASCADE",
                                        "onUpdate", "CASCADE"
                                )
                        )));
                assertEquals(201, ordersRes.statusCode(), ordersRes.body());

                TableMetadata ordersMeta = JsonSupport.MAPPER.readValue(ordersRes.body(), TableMetadata.class);
                assertEquals(2, ordersMeta.foreignKeys().size());
                assertTrue(ordersMeta.foreignKeys().stream().anyMatch(fk ->
                        fk.columns().equals(List.of("tenant_id", "dept_code"))
                                && fk.referencedColumns().equals(List.of("tenant_id", "dept_code"))
                                && "CASCADE".equalsIgnoreCase(fk.onDelete())
                                && "CASCADE".equalsIgnoreCase(fk.onUpdate())));

                // 4. Add nullable column with SET NULL FK via ADD COLUMN endpoint
                HttpResponse<String> addColFk = postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/orders/columns",
                        Map.of(
                                "name", "secondary_customer_id",
                                "datasheetType", "INTEGER",
                                "nullable", true,
                                "foreignKey", Map.of(
                                        "name", "fk_orders_sec_cust",
                                        "referencedTable", "customers",
                                        "referencedColumns", List.of("id"),
                                        "onDelete", "SET NULL",
                                        "onUpdate", "NO ACTION"
                                )));
                assertEquals(201, addColFk.statusCode(), addColFk.body());
                TableMetadata afterAddCol = JsonSupport.MAPPER.readValue(addColFk.body(), TableMetadata.class);
                assertEquals(3, afterAddCol.foreignKeys().size());

                // 5. Insert parent & child rows, then test CASCADE delete & FK lookup resolution
                assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/customers/rows",
                        Map.of("name", "Acme Corp")).statusCode());
                assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/customers/rows",
                        Map.of("name", "Beta Inc")).statusCode());
                assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/departments/rows",
                        Map.of("tenant_id", 10, "dept_code", "ENG", "dept_name", "Engineering")).statusCode());
                assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/departments/rows",
                        Map.of("tenant_id", 10, "dept_code", "FIN", "dept_name", "Finance")).statusCode());

                assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/orders/rows",
                        Map.of("customer_id", 1, "tenant_id", 10, "dept_code", "ENG", "total", 250.0, "secondary_customer_id", 2)).statusCode());

                // Invalid FK row must be rejected by database constraint
                HttpResponse<String> badFkInsert = postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/orders/rows",
                        Map.of("customer_id", 999, "tenant_id", 10, "dept_code", "ENG", "total", 10.0));
                assertTrue(badFkInsert.statusCode() >= 400, "Invalid FK insert should fail: " + badFkInsert.body());

                // Deleting customer 2 should SET NULL secondary_customer_id
                assertEquals(200, delete(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/customers/rows/2").statusCode());
                HttpResponse<String> ordersAfterSetNull = get(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/orders/rows");
                assertEquals(200, ordersAfterSetNull.statusCode());
                JsonNode rowsJson = JsonSupport.MAPPER.readTree(ordersAfterSetNull.body()).get("rows");
                assertEquals(1, rowsJson.size());
                assertTrue(rowsJson.get(0).get("secondary_customer_id").isNull());

                // Deleting customer 1 should CASCADE delete order 1
                assertEquals(200, delete(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/customers/rows/1").statusCode());
                HttpResponse<String> ordersAfterCascade = get(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/orders/rows");
                assertEquals(0, JsonSupport.MAPPER.readTree(ordersAfterCascade.body()).get("rows").size());

                // 6. Drop and re-add explicit composite FK via FK endpoints
                HttpResponse<String> dropFk = delete(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/orders/foreign-keys/fk_orders_dept_comp");
                assertEquals(200, dropFk.statusCode(), dropFk.body());
                TableMetadata afterDropFk = JsonSupport.MAPPER.readValue(dropFk.body(), TableMetadata.class);
                assertEquals(2, afterDropFk.foreignKeys().size());

                HttpResponse<String> reAddFk = postJson(http,
                        baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/orders/foreign-keys",
                        Map.of(
                                "name", "fk_orders_dept_restrict",
                                "columns", List.of("tenant_id", "dept_code"),
                                "referencedTable", "departments",
                                "referencedColumns", List.of("tenant_id", "dept_code"),
                                "onDelete", "RESTRICT",
                                "onUpdate", "NO ACTION"));
                assertEquals(201, reAddFk.statusCode(), reAddFk.body());
                TableMetadata afterReAddFk = JsonSupport.MAPPER.readValue(reAddFk.body(), TableMetadata.class);
                assertTrue(afterReAddFk.foreignKeys().stream().anyMatch(fk ->
                        "fk_orders_dept_restrict".equalsIgnoreCase(fk.name())
                                && "RESTRICT".equalsIgnoreCase(fk.onDelete())));

                // Verify Liquibase system tables are hidden from listTables
                HttpResponse<String> tablesRes = get(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables");
                assertEquals(200, tablesRes.statusCode());
                String tablesBody = tablesRes.body().toUpperCase();
                assertFalse(tablesBody.contains("DATABASECHANGELOG"));
            }
        }
    }

    @Test
    void implicitLiquibaseMigrationsArchiveRevertAuditPruneExportAndDeploySafely(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("mig-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Two databases: dev-db (source of migrations) & prod-db (pre-existing target database)
            Path devDb = tempDir.resolve("dev.db");
            Path prodDb = tempDir.resolve("prod.db");
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "dev-db",
                    "jdbcUrl", "jdbc:sqlite:" + devDb,
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "prod-db",
                    "jdbcUrl", "jdbc:sqlite:" + prodDb,
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false)).statusCode());

            // 1. Create baseline table on dev-db and add 'notes' column
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/dev-db/tables", Map.of(
                    "tableName", "accounts",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                            Map.of("name", "owner", "datasheetType", "STRING", "nullable", false),
                            Map.of("name", "notes", "datasheetType", "STRING", "nullable", true)
                    ))).statusCode());

            // Deploy initial baseline to prod-db and insert a pre-existing production row
            HttpResponse<String> initialDeploy = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/dev-db/migrations/deploy",
                    Map.of("targetDatasourceId", "prod-db", "pruneReversions", false, "force", false));
            assertEquals(200, initialDeploy.statusCode(), initialDeploy.body());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/prod-db/tables/accounts/rows",
                    Map.of("owner", "Prod Customer", "notes", "Important production note")).statusCode());

            // Insert local dev rows into dev-db
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/dev-db/tables/accounts/rows",
                    Map.of("owner", "Alice", "notes", "Keep me safe")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/dev-db/tables/accounts/rows",
                    Map.of("owner", "Bob", "notes", "Archived value")).statusCode());

            // 2. Drop column 'notes' on dev-db (implicitly tracked by Liquibase & archived)
            HttpResponse<String> dropNotes = delete(http, baseUrl + "/datasheets/default/api/v1/datasources/dev-db/tables/accounts/columns/notes");
            assertEquals(200, dropNotes.statusCode(), dropNotes.body());
            TableMetadata afterDrop = JsonSupport.MAPPER.readValue(dropNotes.body(), TableMetadata.class);
            assertTrue(afterDrop.findColumn("notes").isEmpty());

            // Find the DROP_COLUMN changeSet ID in migration history
            HttpResponse<String> migListRes = get(http, baseUrl + "/datasheets/default/api/v1/datasources/dev-db/migrations");
            assertEquals(200, migListRes.statusCode(), migListRes.body());
            JsonNode migJson = JsonSupport.MAPPER.readTree(migListRes.body());
            assertTrue(migJson.get("databaseChangelog").size() >= 2);
            String dropChangeSetId = null;
            for (JsonNode rec : migJson.get("history")) {
                if ("DROP_COLUMN".equals(rec.get("operation").asText())
                        && "notes".equalsIgnoreCase(rec.get("columnName").asText())) {
                    dropChangeSetId = rec.get("id").asText();
                }
            }
            assertNotNull(dropChangeSetId);

            // 3. Revert the DROP_COLUMN locally -> column AND archived row values are restored!
            HttpResponse<String> revertRes = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/dev-db/migrations/" + dropChangeSetId + "/revert",
                    Map.of());
            assertEquals(200, revertRes.statusCode(), revertRes.body());
            JsonNode revertJson = JsonSupport.MAPPER.readTree(revertRes.body());
            assertEquals(2, revertJson.get("restoredRowCount").asInt());

            HttpResponse<String> devRowsAfterRevert = get(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/dev-db/tables/accounts/rows?sortBy=id&sortDir=ASC");
            JsonNode devRows = JsonSupport.MAPPER.readTree(devRowsAfterRevert.body()).get("rows");
            assertEquals("Keep me safe", devRows.get(0).get("notes").asText());
            assertEquals("Archived value", devRows.get(1).get("notes").asText());

            // 4. Add a valid new column after the reversion pair, and inspect Audit
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/dev-db/tables/accounts/columns",
                    Map.of("name", "tier", "datasheetType", "STRING", "nullable", false, "defaultValue", "gold")).statusCode());

            HttpResponse<String> auditRes = get(http, baseUrl + "/datasheets/default/api/v1/datasources/dev-db/migrations/audit");
            assertEquals(200, auditRes.statusCode(), auditRes.body());
            JsonNode audit = JsonSupport.MAPPER.readTree(auditRes.body());
            assertFalse(audit.get("safeToDeploy").asBoolean());
            assertTrue(audit.get("destructiveReversionRisks").asInt() >= 1);
            assertEquals("REVERSION_DATA_LOSS_RISK", audit.get("issues").get(0).get("issueCode").asText());

            // 5. Attempting raw unpruned deploy to prod-db must be BLOCKED with 409 Conflict!
            HttpResponse<String> blockedDeploy = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/dev-db/migrations/deploy",
                    Map.of("targetDatasourceId", "prod-db", "pruneReversions", false, "force", false));
            assertEquals(409, blockedDeploy.statusCode(), blockedDeploy.body());

            // 6. Prune cancelled reversions -> audit turns clean & PostgreSQL export omits the cancelled drop+re-add pair
            HttpResponse<String> pruneRes = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/dev-db/migrations/prune-reversions",
                    Map.of());
            assertEquals(200, pruneRes.statusCode(), pruneRes.body());
            JsonNode pruneJson = JsonSupport.MAPPER.readTree(pruneRes.body());
            assertEquals(2, pruneJson.get("prunedCount").asInt());
            assertTrue(pruneJson.get("audit").get("safeToDeploy").asBoolean());

            HttpResponse<String> pgExport = get(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/dev-db/migrations/export?targetDbms=postgresql&pruneReversions=true");
            assertEquals(200, pgExport.statusCode(), pgExport.body());
            String pgXml = JsonSupport.MAPPER.readTree(pgExport.body()).get("changelogXml").asText();
            assertFalse(pgXml.contains("<dropColumn"), "Exported clean XML must not contain pruned dropColumn");
            assertTrue(pgXml.contains("tier"));

            // 7. Deploy cleaned changelog to prod-db -> adds 'tier' without touching prod-db's pre-existing 'notes' data!
            HttpResponse<String> cleanDeploy = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/dev-db/migrations/deploy",
                    Map.of("targetDatasourceId", "prod-db", "pruneReversions", false, "force", false));
            assertEquals(200, cleanDeploy.statusCode(), cleanDeploy.body());

            HttpResponse<String> prodRowsRes = get(http, baseUrl + "/datasheets/default/api/v1/datasources/prod-db/tables/accounts/rows");
            assertEquals(200, prodRowsRes.statusCode());
            JsonNode prodRows = JsonSupport.MAPPER.readTree(prodRowsRes.body()).get("rows");
            assertEquals(1, prodRows.size());
            assertEquals("Important production note", prodRows.get(0).get("notes").asText());
            assertEquals("gold", prodRows.get(0).get("tier").asText());
        }
    }

    @Test
    void automaticCompositeFkAndManualStaticTableCodeLookupsPersistInDatasheetManifest(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("lkp-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Create parent & child table with composite FK on inventory
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables", Map.of(
                    "tableName", "warehouses",
                    "columns", List.of(
                            Map.of("name", "region", "datasheetType", "STRING", "primaryKey", true, "nullable", false),
                            Map.of("name", "code", "datasheetType", "STRING", "primaryKey", true, "nullable", false),
                            Map.of("name", "city", "datasheetType", "STRING", "nullable", false)
                    ))).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/warehouses/rows",
                    Map.of("region", "US", "code", "WEST-1", "city", "Seattle")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/warehouses/rows",
                    Map.of("region", "EU", "code", "CENT-1", "city", "Berlin")).statusCode());

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables", Map.of(
                    "tableName", "shipments",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                            Map.of("name", "region", "datasheetType", "STRING", "nullable", false),
                            Map.of("name", "wh_code", "datasheetType", "STRING", "nullable", false),
                            Map.of("name", "priority", "datasheetType", "STRING", "nullable", true),
                            Map.of("name", "service_tier", "datasheetType", "STRING", "nullable", true),
                            Map.of("name", "item_sku", "datasheetType", "STRING", "nullable", true)
                    ),
                    "foreignKeys", List.of(
                            Map.of(
                                    "name", "fk_shipments_wh",
                                    "columns", List.of("region", "wh_code"),
                                    "referencedTable", "warehouses",
                                    "referencedColumns", List.of("region", "code"),
                                    "onDelete", "RESTRICT",
                                    "onUpdate", "CASCADE"
                            )
                    ))).statusCode());

            // 2. Check automatic composite FK lookup metadata and resolveOptions values map
            HttpResponse<String> schemaRes = get(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/shipments/schema");
            assertEquals(200, schemaRes.statusCode());
            TableMetadata schema = JsonSupport.MAPPER.readValue(schemaRes.body(), TableMetadata.class);
            assertTrue(schema.findLookupForColumn("wh_code").isPresent());
            assertTrue(schema.findLookupForColumn("wh_code").get().automatic());
            assertEquals("warehouses", schema.findLookupForColumn("wh_code").get().targetTable());

            HttpResponse<String> fkOptsRes = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups/options", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "shipments",
                    "columnName", "wh_code",
                    "query", "Seattle"));
            assertEquals(200, fkOptsRes.statusCode(), fkOptsRes.body());
            JsonNode fkOpts = JsonSupport.MAPPER.readTree(fkOptsRes.body()).get("options");
            assertEquals(1, fkOpts.size());
            assertEquals("WEST-1", fkOpts.get(0).get("value").asText());
            assertEquals("US", fkOpts.get(0).get("values").get("region").asText());
            assertEquals("WEST-1", fkOpts.get(0).get("values").get("wh_code").asText());

            int baselineLookups = JsonSupport.MAPPER.readTree(get(http, baseUrl + "/datasheets/default/api/v1/lookups").body()).get("lookups").size();

            // 3. Manual STATIC lookup on shipments.priority
            assertEquals(200, putJson(http, baseUrl + "/datasheets/default/api/v1/lookups", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "shipments",
                    "columnName", "priority",
                    "sourceType", "STATIC",
                    "staticOptions", List.of(
                            Map.of("value", "HIGH", "label", "High Priority"),
                            Map.of("value", "LOW", "label", "Low Priority")
                    ))).statusCode());
            HttpResponse<String> staticOpts = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups/options", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "shipments",
                    "columnName", "priority",
                    "query", "high"));
            assertEquals(1, JsonSupport.MAPPER.readTree(staticOpts.body()).get("options").size());

            // 4. Manual TABLE lookup on shipments.item_sku -> Inventory
            assertEquals(200, putJson(http, baseUrl + "/datasheets/default/api/v1/lookups", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "shipments",
                    "columnName", "item_sku",
                    "sourceType", "TABLE",
                    "targetDatasourceId", "inventory",
                    "targetTable", "Inventory",
                    "valueColumn", "sku",
                    "displayColumns", List.of("name"))).statusCode());
            HttpResponse<String> tableOpts = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups/options", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "shipments",
                    "columnName", "item_sku"));
            assertTrue(JsonSupport.MAPPER.readTree(tableOpts.body()).get("options").size() >= 4);

            // 5. Manual CODE lookup via built-in InventoryQuotePlugin on Inventory.status
            assertEquals(200, putJson(http, baseUrl + "/datasheets/default/api/v1/lookups", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "status",
                    "sourceType", "CODE",
                    "pluginName", "InventoryQuotePlugin")).statusCode());
            HttpResponse<String> invStatusOpts = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups/options", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "status"));
            JsonNode invOpts = JsonSupport.MAPPER.readTree(invStatusOpts.body()).get("options");
            assertEquals(3, invOpts.size());
            assertEquals("ACTIVE", invOpts.get(0).get("value").asText());

            // 6. Manual CODE lookup via dynamically compiled Git Java plugin with rowContext!
            HttpResponse<String> commitPlugin = putJson(http,
                    baseUrl + "/datasheets/default/api/v1/logic/repos/code/files/plugins/RegionTierLookupPlugin.java",
                    Map.of("content", GIT_LOOKUP_PLUGIN_SOURCE, "message", "Add RegionTierLookupPlugin"));
            assertEquals(200, commitPlugin.statusCode(), commitPlugin.body());
            String commitHash = JsonSupport.MAPPER.readTree(commitPlugin.body()).get("commitHash").asText();

            assertEquals(200, postJson(http, baseUrl + "/datasheets/default/api/v1/logic/artifacts/build",
                    Map.of("gitRepo", "code", "commitHash", commitHash, "runtime", "jvm-inprocess")).statusCode());

            assertEquals(200, putJson(http, baseUrl + "/datasheets/default/api/v1/lookups", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "shipments",
                    "columnName", "service_tier",
                    "sourceType", "CODE",
                    "pluginName", "RegionTierLookupPlugin",
                    "runtime", "jvm-inprocess",
                    "gitRepo", "code",
                    "gitCommitHash", commitHash)).statusCode());

            HttpResponse<String> codeOpts = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups/options", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "shipments",
                    "columnName", "service_tier",
                    "rowContext", Map.of("region", "EU")));
            assertEquals(200, codeOpts.statusCode(), codeOpts.body());
            JsonNode tierOpts = JsonSupport.MAPPER.readTree(codeOpts.body()).get("options");
            assertEquals(2, tierOpts.size());
            assertEquals("GOLD-EU", tierOpts.get(0).get("value").asText());

            // 7. Verify lookups persist in DatasheetManifest export & survive workspace switch
            HttpResponse<String> exportDs = get(http, baseUrl + "/api/v1/datasheets/default/export");
            assertEquals(200, exportDs.statusCode());
            JsonNode manifestLookups = JsonSupport.MAPPER.readTree(exportDs.body()).get("lookups");
            assertNotNull(manifestLookups);
            assertEquals(baselineLookups + 4, manifestLookups.size());

            // Create blank workspace 'clean-ws' -> lookups isolated from 'default'
            assertEquals(201, postJson(http, baseUrl + "/api/v1/datasheets", Map.of(
                    "id", "clean-ws", "name", "Clean")).statusCode());
            assertEquals(0, JsonSupport.MAPPER.readTree(get(http, baseUrl + "/datasheets/clean-ws/api/v1/lookups").body()).get("lookups").size());
            assertEquals(baselineLookups + 4, JsonSupport.MAPPER.readTree(get(http, baseUrl + "/datasheets/default/api/v1/lookups").body()).get("lookups").size());
        }
    }

    @Test
    void mcpToolsSupportForeignKeysMigrationsAuditAndLookups(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("mcp-fk-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = baseUrl + "/mcp";

            HttpResponse<String> initRes = postMcp(http, mcpUrl, null, Map.of(
                    "jsonrpc", "2.0", "id", 1, "method", "initialize",
                    "params", Map.of("protocolVersion", "2025-03-26", "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "junit", "version", "1.0"))));
            String sessionId = initRes.headers().firstValue("Mcp-Session-Id").orElseThrow();
            postMcp(http, mcpUrl, sessionId, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));

            // Create parent & child tables with FK via create_table tool
            JsonNode createCats = callTool(http, mcpUrl, sessionId, 2, "create_table", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "categories",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "title", "datasheetType", "STRING", "nullable", false))));
            assertFalse(createCats.path("isError").asBoolean());

            JsonNode createProducts = callTool(http, mcpUrl, sessionId, 3, "create_table", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "products",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "cat_id", "datasheetType", "INTEGER", "nullable", false),
                            Map.of("name", "sku", "datasheetType", "STRING", "nullable", false)),
                    "foreignKeys", List.of(Map.of(
                            "name", "fk_prod_cat",
                            "columns", List.of("cat_id"),
                            "referencedTable", "categories",
                            "referencedColumns", List.of("id"),
                            "onDelete", "CASCADE"))));
            assertFalse(createProducts.path("isError").asBoolean());
            assertEquals(1, createProducts.path("structuredContent").path("foreignKeys").size());
            assertFalse(createProducts.path("structuredContent").path("lookups").isEmpty());

            // Insert category & resolve automatic FK lookup options via manage_column_lookup
            assertFalse(callTool(http, mcpUrl, sessionId, 4, "insert_row", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "categories",
                    "values", Map.of("title", "Electronics"))).path("isError").asBoolean());

            JsonNode fkOpts = callTool(http, mcpUrl, sessionId, 5, "manage_column_lookup", Map.of(
                    "action", "resolve_options",
                    "datasourceId", "inventory",
                    "tableName", "products",
                    "columnName", "cat_id"));
            assertFalse(fkOpts.path("isError").asBoolean());
            assertEquals(1, fkOpts.path("structuredContent").path("options").size());

            // Configure STATIC lookup via manage_column_lookup
            JsonNode setLkp = callTool(http, mcpUrl, sessionId, 6, "manage_column_lookup", Map.of(
                    "action", "set",
                    "datasourceId", "inventory",
                    "tableName", "products",
                    "columnName", "sku",
                    "sourceType", "STATIC",
                    "staticOptions", List.of(Map.of("value", "P-1", "label", "Product 1"))));
            assertFalse(setLkp.path("isError").asBoolean());

            // Drop FK and rename column via manage_table_schema
            JsonNode dropFk = callTool(http, mcpUrl, sessionId, 7, "manage_table_schema", Map.of(
                    "action", "drop_foreign_key",
                    "datasourceId", "inventory",
                    "tableName", "products",
                    "foreignKeyName", "fk_prod_cat"));
            assertFalse(dropFk.path("isError").asBoolean());
            assertEquals(0, dropFk.path("structuredContent").path("foreignKeys").size());

            // List & export migrations via manage_schema_migrations
            JsonNode migList = callTool(http, mcpUrl, sessionId, 8, "manage_schema_migrations", Map.of(
                    "action", "list",
                    "datasourceId", "inventory"));
            assertFalse(migList.path("isError").asBoolean());
            assertTrue(migList.path("structuredContent").path("history").size() >= 3);

            JsonNode migExport = callTool(http, mcpUrl, sessionId, 9, "manage_schema_migrations", Map.of(
                    "action", "export",
                    "datasourceId", "inventory",
                    "targetDbms", "h2",
                    "pruneReversions", true));
            assertFalse(migExport.path("isError").asBoolean());
            assertTrue(migExport.path("structuredContent").path("changelogXml").asText().contains("databaseChangeLog"));
        }
    }

    @Test
    void createTableAndAddBinaryColumnOnH2PostgreSqlMode(@TempDir Path tempDir) throws Exception {
        // Direct unit assertions for H2 / PostgreSQL / SQLite base SQL mapping
        assertEquals("BINARY LARGE OBJECT", DatasheetTypeService.mapBaseSqlType(DatasheetType.BINARY, false, false, true));
        assertEquals("BYTEA", DatasheetTypeService.mapBaseSqlType(DatasheetType.BINARY, false, true, false));
        assertEquals("BLOB", DatasheetTypeService.mapBaseSqlType(DatasheetType.BINARY, true, false, false));

        CellConfig config = new CellConfig("h2-bin-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            HttpResponse<String> typeRes = postJson(http, baseUrl + "/datasheets/default/api/v1/types", Map.of(
                    "name", "AVATAR_BLOB",
                    "baseType", "BINARY",
                    "defaultSqlType", "BLOB",
                    "description", "Binary avatar payload"));
            assertEquals(201, typeRes.statusCode(), typeRes.body());

            DatasheetTypeService types = server.getTypeService();
            assertEquals("BINARY LARGE OBJECT", types.resolveSqlColumnType("BINARY", DatasheetType.BINARY, false, false, true));
            assertEquals("BYTEA", types.resolveSqlColumnType("BINARY", DatasheetType.BINARY, false, true, false));
            assertEquals("BLOB", types.resolveSqlColumnType("BINARY", DatasheetType.BINARY, true, false, false));
            assertEquals("BINARY LARGE OBJECT", types.resolveSqlColumnType("AVATAR_BLOB", DatasheetType.BINARY, false, false, true));
            assertEquals("BYTEA", types.resolveSqlColumnType("AVATAR_BLOB", DatasheetType.BINARY, false, true, false));
            assertEquals("BLOB", types.resolveSqlColumnType("AVATAR_BLOB", DatasheetType.BINARY, true, false, false));

            Path h2PgPath = tempDir.resolve("h2-pg");
            Path h2DefaultPath = tempDir.resolve("h2-default");
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "h2-pg",
                    "jdbcUrl", "jdbc:h2:file:" + h2PgPath.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa",
                    "password", "",
                    "driverClassName", "org.h2.Driver",
                    "readOnly", false)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "h2-default",
                    "jdbcUrl", "jdbc:h2:file:" + h2DefaultPath.toAbsolutePath(),
                    "username", "sa",
                    "password", "",
                    "driverClassName", "org.h2.Driver",
                    "readOnly", false)).statusCode());

            // Liquibase + REST path on both H2 MODE=PostgreSQL and H2 default mode
            for (String dsId : List.of("h2-pg", "h2-default")) {
                HttpResponse<String> createRes = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables", Map.of(
                        "tableName", "media",
                        "columns", List.of(
                                Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                                Map.of("name", "raw_bin", "datasheetType", "BINARY", "nullable", true),
                                Map.of("name", "builtin_bin", "datasheetType", "BINARY", "customType", "BINARY", "nullable", true),
                                Map.of("name", "custom_bin", "datasheetType", "BINARY", "customType", "AVATAR_BLOB", "nullable", true)
                        )));
                assertEquals(201, createRes.statusCode(), dsId + ": " + createRes.body());
                TableMetadata created = JsonSupport.MAPPER.readValue(createRes.body(), TableMetadata.class);
                assertEquals(DatasheetType.BINARY, created.findColumn("raw_bin").orElseThrow().datasheetType());
                assertEquals(DatasheetType.BINARY, created.findColumn("builtin_bin").orElseThrow().datasheetType());
                assertEquals(DatasheetType.BINARY, created.findColumn("custom_bin").orElseThrow().datasheetType());

                HttpResponse<String> addRawRes = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/media/columns", Map.of(
                        "name", "extra_bin",
                        "datasheetType", "BINARY",
                        "nullable", true));
                assertEquals(201, addRawRes.statusCode(), dsId + ": " + addRawRes.body());
                TableMetadata afterRaw = JsonSupport.MAPPER.readValue(addRawRes.body(), TableMetadata.class);
                assertEquals(DatasheetType.BINARY, afterRaw.findColumn("extra_bin").orElseThrow().datasheetType());

                HttpResponse<String> addCustomRes = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables/media/columns", Map.of(
                        "name", "extra_custom_bin",
                        "datasheetType", "BINARY",
                        "customType", "AVATAR_BLOB",
                        "nullable", true));
                assertEquals(201, addCustomRes.statusCode(), dsId + ": " + addCustomRes.body());
                TableMetadata afterCustom = JsonSupport.MAPPER.readValue(addCustomRes.body(), TableMetadata.class);
                assertEquals(DatasheetType.BINARY, afterCustom.findColumn("extra_custom_bin").orElseThrow().datasheetType());
            }

            // Verify exported Liquibase XML for H2 uses BINARY LARGE OBJECT instead of BLOB
            HttpResponse<String> exportRes = get(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/h2-pg/migrations/export?targetDbms=h2&pruneReversions=true");
            assertEquals(200, exportRes.statusCode(), exportRes.body());
            String h2Xml = JsonSupport.MAPPER.readTree(exportRes.body()).path("changelogXml").asText();
            assertTrue(h2Xml.contains("type=\"BINARY LARGE OBJECT\""), h2Xml);
            assertFalse(h2Xml.contains("type=\"BLOB\""), h2Xml);

            // Direct JdbcDataService fallback path (no LiquibaseMigrationService) on H2 MODE=PostgreSQL
            SchemaIntrospector introspector = new SchemaIntrospector(server.getCatalog(), server.getHookRegistry());
            JdbcDataService fallback = new JdbcDataService(server.getCatalog(), introspector);
            fallback.setTypeService(types);

            TableMetadata directCreated = fallback.createTable("h2-pg", new CreateTableRequest(
                    "media_direct",
                    List.of(
                            new CreateTableRequest.ColumnSpec("id", DatasheetType.INTEGER, true, true, false, null, null, null),
                            new CreateTableRequest.ColumnSpec("raw_bin", DatasheetType.BINARY, false, false, true, null, null, null),
                            new CreateTableRequest.ColumnSpec("builtin_bin", DatasheetType.BINARY, false, false, true, null, null, "BINARY"),
                            new CreateTableRequest.ColumnSpec("custom_bin", DatasheetType.BINARY, false, false, true, null, null, "AVATAR_BLOB")),
                    List.of()));
            assertEquals(DatasheetType.BINARY, directCreated.findColumn("raw_bin").orElseThrow().datasheetType());
            assertEquals(DatasheetType.BINARY, directCreated.findColumn("builtin_bin").orElseThrow().datasheetType());
            assertEquals(DatasheetType.BINARY, directCreated.findColumn("custom_bin").orElseThrow().datasheetType());

            TableMetadata directAfterRaw = fallback.addColumn("h2-pg", "media_direct",
                    new AddColumnRequest("extra_bin", DatasheetType.BINARY, true, null, null, null));
            assertEquals(DatasheetType.BINARY, directAfterRaw.findColumn("extra_bin").orElseThrow().datasheetType());

            TableMetadata directAfterCustom = fallback.addColumn("h2-pg", "media_direct",
                    new AddColumnRequest("extra_custom_bin", DatasheetType.BINARY, true, null, null, "AVATAR_BLOB"));
            assertEquals(DatasheetType.BINARY, directAfterCustom.findColumn("extra_custom_bin").orElseThrow().datasheetType());
        }
    }

    // ==================== HTTP / MCP Helpers ====================

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> putJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postMcp(
            HttpClient http, String url, String sessionId, Object payload) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)));
        if (sessionId != null) {
            b.header("Mcp-Session-Id", sessionId);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode callTool(
            HttpClient http, String mcpUrl, String sessionId, int id,
            String toolName, Map<String, Object> arguments) throws Exception {
        HttpResponse<String> res = postMcp(http, mcpUrl, sessionId, Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", "tools/call",
                "params", Map.of("name", toolName, "arguments", arguments)));
        assertEquals(200, res.statusCode(), res.body());
        return JsonSupport.MAPPER.readTree(res.body()).path("result");
    }
}
