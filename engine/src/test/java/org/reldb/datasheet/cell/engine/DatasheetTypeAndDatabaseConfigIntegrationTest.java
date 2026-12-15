package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.config.EnvPlaceholderResolver;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests covering:
 * <ul>
 *     <li>Programmatically extensible and cross-Cell shareable {@code ds://} Datasheet types</li>
 *     <li>{@code DB_URL} / {@code DB_USERNAME} / {@code DB_PASSWORD} and {@code DATASOURCE_ID_*} env resolution</li>
 *     <li>Automatic database table inclusion, discovery, and filtering</li>
 * </ul>
 */
class DatasheetTypeAndDatabaseConfigIntegrationTest {

    @Test
    void resolvesDatasourceScopedAndGenericDbPlaceholders() {
        String prefixProp = "ANALYTICS_PG";
        System.setProperty("DB_URL", "jdbc:sqlite:default.db");
        System.setProperty("DB_USERNAME", "generic_user");
        System.setProperty("DB_PASSWORD", "generic_pass");
        System.setProperty(prefixProp + "_DB_URL", "jdbc:postgresql://pg-host:5432/analytics");
        System.setProperty(prefixProp + "_DB_USERNAME", "pg_svc_user");
        System.setProperty(prefixProp + "_DB_PASSWORD", "pg_svc_secret");
        try {
            assertEquals("jdbc:postgresql://pg-host:5432/analytics",
                    EnvPlaceholderResolver.resolveForDatasource("analytics-pg", "${DB_URL}"));
            assertEquals("pg_svc_user",
                    EnvPlaceholderResolver.resolveForDatasource("analytics-pg", "${DB_USERNAME}"));
            assertEquals("pg_svc_secret",
                    EnvPlaceholderResolver.resolveForDatasource("analytics-pg", "${DB_PASSWORD}"));

            // Second database without its own overrides falls back to generic placeholders
            assertEquals("jdbc:sqlite:default.db",
                    EnvPlaceholderResolver.resolveForDatasource("orders-db", "${DB_URL}"));
            assertEquals("generic_user",
                    EnvPlaceholderResolver.resolveForDatasource("orders-db", "${DB_USERNAME}"));

            // Explicit scoped name inside placeholder works directly too
            assertEquals("pg_svc_secret",
                    EnvPlaceholderResolver.resolveForDatasource("analytics-pg", "${ANALYTICS_PG_DB_PASSWORD}"));
        } finally {
            System.clearProperty("DB_URL");
            System.clearProperty("DB_USERNAME");
            System.clearProperty("DB_PASSWORD");
            System.clearProperty(prefixProp + "_DB_URL");
            System.clearProperty(prefixProp + "_DB_USERNAME");
            System.clearProperty(prefixProp + "_DB_PASSWORD");
        }
    }

    @Test
    void supportsProgrammaticAndSharedDatasheetTypesAndAutoTableInclusion(@TempDir Path tempDir) throws Exception {
        CellConfig providerCfg = new CellConfig("provider-cell", "127.0.0.1", 0, tempDir.resolve("provider"), true, null);
        CellConfig consumerCfg = new CellConfig("consumer-cell", "127.0.0.1", 0, tempDir.resolve("consumer"), true, null);

        Path multiTableDb = tempDir.resolve("multi-tables.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + multiTableDb);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE Alpha (id INTEGER PRIMARY KEY, label TEXT)");
            st.execute("CREATE TABLE Beta (id INTEGER PRIMARY KEY, amount REAL)");
            st.execute("CREATE TABLE Gamma (id INTEGER PRIMARY KEY, contact TEXT)");
        }

        try (CellEngineServer provider = new CellEngineServer(providerCfg);
             CellEngineServer consumer = new CellEngineServer(consumerCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            provider.start();
            consumer.start();

            String providerUrl = "http://127.0.0.1:" + provider.getActualPort();
            String consumerUrl = "http://127.0.0.1:" + consumer.getActualPort();

            // 1. Verify EmailTypePlugin and CurrencyTypePlugin are active and shareable on provider
            HttpResponse<String> providerTypesRes = get(http, providerUrl + "/api/v1/types");
            assertEquals(200, providerTypesRes.statusCode());
            assertTrue(providerTypesRes.body().contains("\"EMAIL\""));
            assertTrue(providerTypesRes.body().contains("\"CURRENCY\""));

            // Register an additional programmatic/declarative custom type on provider and share it
            HttpResponse<String> regTypeRes = postJson(http, providerUrl + "/api/v1/types", Map.of(
                    "name", "SKU_TAG",
                    "baseType", "STRING",
                    "description", "Stock keeping tag",
                    "pattern", "^TAG-[0-9]{4}$",
                    "shareable", true));
            assertEquals(201, regTypeRes.statusCode(), regTypeRes.body());
            assertTrue(regTypeRes.body().contains("ds://provider-cell/types/SKU_TAG"));

            // 2. Discover shared types from provider and link EMAIL + SKU_TAG on consumer
            HttpResponse<String> discRes = postJson(http, consumerUrl + "/api/v1/types/discover",
                    Map.of("peerBaseUrl", providerUrl));
            assertEquals(200, discRes.statusCode(), discRes.body());
            assertTrue(discRes.body().contains("SKU_TAG"));
            assertTrue(discRes.body().contains("EMAIL"));

            HttpResponse<String> linkEmailRes = postJson(http, consumerUrl + "/api/v1/types/link", Map.of(
                    "typeUri", "ds://provider-cell/types/EMAIL",
                    "peerBaseUrl", providerUrl,
                    "localName", "CORP_EMAIL"));
            assertEquals(201, linkEmailRes.statusCode(), linkEmailRes.body());

            HttpResponse<String> linkTagRes = postJson(http, consumerUrl + "/api/v1/types/link", Map.of(
                    "typeUri", "ds://provider-cell/types/SKU_TAG",
                    "peerBaseUrl", providerUrl));
            assertEquals(201, linkTagRes.statusCode(), linkTagRes.body());

            // 3. Create table on consumer using linked CORP_EMAIL & SKU_TAG -> mutation validation + normalization work!
            HttpResponse<String> createTbl = postJson(http, consumerUrl + "/api/v1/datasources/inventory/tables", Map.of(
                    "tableName", "Contacts",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                            Map.of("name", "email", "datasheetType", "CORP_EMAIL", "nullable", false),
                            Map.of("name", "tag", "datasheetType", "SKU_TAG", "nullable", true))));
            assertEquals(201, createTbl.statusCode(), createTbl.body());

            HttpResponse<String> badInsert = postJson(http,
                    consumerUrl + "/api/v1/datasources/inventory/tables/Contacts/rows",
                    Map.of("email", "not-an-email", "tag", "TAG-1234"));
            assertEquals(422, badInsert.statusCode(), badInsert.body());

            HttpResponse<String> goodInsert = postJson(http,
                    consumerUrl + "/api/v1/datasources/inventory/tables/Contacts/rows",
                    Map.of("email", "  Alice.Doe@Example.COM ", "tag", "TAG-1234"));
            assertEquals(201, goodInsert.statusCode(), goodInsert.body());
            // Normalized lowercase email stored via remote EmailTypePlugin execution!
            assertTrue(goodInsert.body().contains("alice.doe@example.com"), goodInsert.body());

            // Verify cell:system / Types virtual table exposes local + linked types
            HttpResponse<String> sysTypes = get(http, consumerUrl + "/api/v1/system/tables/Types/rows");
            assertEquals(200, sysTypes.statusCode());
            assertTrue(sysTypes.body().contains("CORP_EMAIL"));
            assertTrue(sysTypes.body().contains("ds://provider-cell/types/EMAIL"));

            // 4. Test autoIncludeTables = false + discover + sync on multi-table DB using scoped env placeholders
            System.setProperty("SCOPED_MULTI_DB_URL", "jdbc:sqlite:" + multiTableDb);
            try {
                HttpResponse<String> connectRes = postJson(http, consumerUrl + "/api/v1/datasources", Map.of(
                        "id", "scoped-multi",
                        "driverClassName", "org.sqlite.JDBC",
                        "jdbcUrl", "${DB_URL}",
                        "autoIncludeTables", false,
                        "includedTables", List.of("Alpha")));
                assertEquals(201, connectRes.statusCode(), connectRes.body());

                JsonNode includedOnly = JsonSupport.MAPPER.readTree(
                        get(http, consumerUrl + "/api/v1/datasources/scoped-multi/tables").body());
                assertEquals(1, includedOnly.path("tables").size());
                assertEquals("Alpha", includedOnly.path("tables").get(0).asText());

                JsonNode discovered = JsonSupport.MAPPER.readTree(
                        get(http, consumerUrl + "/api/v1/datasources/scoped-multi/tables?discover=true").body());
                assertEquals(3, discovered.path("allTables").size());

                // Sync to autoIncludeTables = true -> all 3 tables become visible
                HttpResponse<String> syncRes = postJson(http,
                        consumerUrl + "/api/v1/datasources/scoped-multi/tables/sync",
                        Map.of("autoIncludeTables", true));
                assertEquals(200, syncRes.statusCode(), syncRes.body());
                JsonNode syncJson = JsonSupport.MAPPER.readTree(syncRes.body());
                assertEquals(3, syncJson.path("tables").size());
            } finally {
                System.clearProperty("SCOPED_MULTI_DB_URL");
            }
        }
    }

    @Test
    void supportsBuiltInUuidColumnTypeAcrossSqliteH2MigrationsValidationAndCustomTypes(@TempDir Path tempDir) throws Exception {
        CellConfig cfg = new CellConfig("uuid-cell", "127.0.0.1", 0, tempDir.resolve("uuid-cell"), true, null);
        try (CellEngineServer server = new CellEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. UUID appears as built-in type and validates/normalizes/formats values
            JsonNode typesJson = JsonSupport.MAPPER.readTree(get(http, baseUrl + "/api/v1/types").body());
            boolean foundUuid = false;
            for (JsonNode t : typesJson.path("types")) {
                if ("UUID".equals(t.path("name").asText())) {
                    foundUuid = true;
                    assertTrue(t.path("builtIn").asBoolean());
                    assertEquals("UUID", t.path("baseType").asText());
                    assertEquals(36, t.path("maxLength").asInt());
                }
            }
            assertTrue(foundUuid, "Expected built-in UUID type in /api/v1/types");

            HttpResponse<String> validUpper = postJson(http, baseUrl + "/api/v1/types/UUID/validate",
                    Map.of("value", "  550E8400-E29B-41D4-A716-446655440000  "));
            assertEquals(200, validUpper.statusCode(), validUpper.body());
            assertEquals("550e8400-e29b-41d4-a716-446655440000",
                    JsonSupport.MAPPER.readTree(validUpper.body()).path("normalizedValue").asText());

            assertEquals(422, postJson(http, baseUrl + "/api/v1/types/UUID/validate",
                    Map.of("value", "not-a-uuid")).statusCode());
            assertEquals(422, postJson(http, baseUrl + "/api/v1/types/UUID/validate",
                    Map.of("value", "1-2-3-4-5")).statusCode());

            HttpResponse<String> fmtRes = postJson(http, baseUrl + "/api/v1/types/UUID/format",
                    Map.of("value", "550E8400-E29B-41D4-A716-446655440000"));
            assertEquals(200, fmtRes.statusCode());
            assertEquals("550e8400-e29b-41d4-a716-446655440000",
                    JsonSupport.MAPPER.readTree(fmtRes.body()).path("formattedValue").asText());

            // 2. Reject invalid UUID default literal on SQLite table creation
            HttpResponse<String> badDefaultTbl = postJson(http, baseUrl + "/api/v1/datasources/inventory/tables", Map.of(
                    "tableName", "BadUuidDefaults",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "UUID", "primaryKey", true, "nullable", false,
                                    "defaultValue", "bad-default"))));
            assertEquals(400, badDefaultTbl.statusCode(), badDefaultTbl.body());

            // 3. Create SQLite table with UUID PK and nullable UUID column with valid default
            String defaultCorr = "11111111-2222-4333-8444-555555555555";
            HttpResponse<String> createSqlite = postJson(http, baseUrl + "/api/v1/datasources/inventory/tables", Map.of(
                    "tableName", "UuidEvents",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "UUID", "primaryKey", true, "nullable", false),
                            Map.of("name", "correlation_id", "datasheetType", "UUID", "nullable", true,
                                    "defaultValue", defaultCorr.toUpperCase()),
                            Map.of("name", "label", "datasheetType", "STRING", "nullable", false))));
            assertEquals(201, createSqlite.statusCode(), createSqlite.body());
            JsonNode sqliteSchema = JsonSupport.MAPPER.readTree(createSqlite.body());
            assertEquals("UUID", sqliteSchema.path("columns").get(0).path("datasheetType").asText());
            assertEquals("UUID", sqliteSchema.path("columns").get(1).path("datasheetType").asText());

            // Reject invalid UUID on insert
            assertEquals(422, postJson(http, baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows", Map.of(
                    "id", "bad-uuid",
                    "label", "fail")).statusCode());

            // Insert valid uppercase UUID -> normalized to lowercase; default correlation_id applied
            String eventIdUpper = "550E8400-E29B-41D4-A716-446655440000";
            String eventIdLower = eventIdUpper.toLowerCase();
            HttpResponse<String> insOk = postJson(http, baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows", Map.of(
                    "id", eventIdUpper,
                    "label", "created"));
            assertEquals(201, insOk.statusCode(), insOk.body());
            assertEquals(eventIdLower, JsonSupport.MAPPER.readTree(insOk.body()).path("row").path("id").asText());

            JsonNode listRows = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows").body());
            assertEquals(1, listRows.path("rows").size());
            assertEquals(eventIdLower, listRows.path("rows").get(0).path("id").asText());
            assertEquals(defaultCorr, listRows.path("rows").get(0).path("correlation_id").asText());

            // PATCH invalid UUID rejected with 422; valid uppercase UUID normalized; empty string clears nullable UUID
            String updatedCorrUpper = "AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE";
            assertEquals(422, patchJson(http,
                    baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows/" + eventIdLower,
                    Map.of("correlation_id", "1-2-3-4-5")).statusCode());
            HttpResponse<String> patchOk = patchJson(http,
                    baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows/" + eventIdLower,
                    Map.of("correlation_id", updatedCorrUpper));
            assertEquals(200, patchOk.statusCode(), patchOk.body());
            assertEquals(updatedCorrUpper.toLowerCase(),
                    JsonSupport.MAPPER.readTree(patchOk.body()).path("row").path("correlation_id").asText());

            HttpResponse<String> clearPatch = patchJson(http,
                    baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows/" + eventIdLower,
                    Map.of("correlation_id", ""));
            assertEquals(200, clearPatch.statusCode(), clearPatch.body());
            assertTrue(JsonSupport.MAPPER.readTree(clearPatch.body()).path("row").path("correlation_id").isNull());

            // Re-set correlation_id, then drop and revert via Liquibase migrations
            assertEquals(200, patchJson(http,
                    baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows/" + eventIdLower,
                    Map.of("correlation_id", updatedCorrUpper.toLowerCase())).statusCode());

            // SQL Session reports UUID columnType
            HttpResponse<String> sessRes = postJson(http, baseUrl + "/api/v1/datasources/inventory/sql-sessions", Map.of());
            assertEquals(201, sessRes.statusCode(), sessRes.body());
            String sessId = JsonSupport.MAPPER.readTree(sessRes.body()).path("sessionId").asText();
            HttpResponse<String> execRes = postJson(http,
                    baseUrl + "/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    Map.of("sql", "SELECT id, correlation_id FROM UuidEvents"));
            assertEquals(200, execRes.statusCode(), execRes.body());
            JsonNode colTypes = JsonSupport.MAPPER.readTree(execRes.body()).path("results").get(0).path("columnTypes");
            assertEquals("UUID", colTypes.get(0).asText());
            assertEquals("UUID", colTypes.get(1).asText());

            // 4. Connect H2 database, create table with native UUID PK + UUID column, CRUD + Liquibase drop/revert
            String h2Url = "jdbc:h2:mem:uuid_h2_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
            HttpResponse<String> regH2 = postJson(http, baseUrl + "/api/v1/datasources", Map.of(
                    "id", "h2-uuid",
                    "jdbcUrl", h2Url,
                    "driverClassName", "org.h2.Driver",
                    "readOnly", false));
            assertEquals(201, regH2.statusCode(), regH2.body());

            HttpResponse<String> createH2 = postJson(http, baseUrl + "/api/v1/datasources/h2-uuid/tables", Map.of(
                    "tableName", "H2Entities",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "UUID", "primaryKey", true, "nullable", false),
                            Map.of("name", "trace_id", "datasheetType", "UUID", "nullable", true),
                            Map.of("name", "title", "datasheetType", "STRING", "nullable", false))));
            assertEquals(201, createH2.statusCode(), createH2.body());
            JsonNode h2Schema = JsonSupport.MAPPER.readTree(createH2.body());
            assertEquals("UUID", h2Schema.path("columns").get(0).path("datasheetType").asText());
            assertEquals("UUID", h2Schema.path("columns").get(1).path("datasheetType").asText());

            String h2Id = "123e4567-e89b-12d3-a456-426614174000";
            String h2Trace = "987e6543-e21b-12d3-a456-426614174111";
            assertEquals(201, postJson(http, baseUrl + "/api/v1/datasources/h2-uuid/tables/H2Entities/rows", Map.of(
                    "id", h2Id.toUpperCase(),
                    "trace_id", h2Trace.toUpperCase(),
                    "title", "Alpha")).statusCode());

            JsonNode h2Rows = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/api/v1/datasources/h2-uuid/tables/H2Entities/rows").body());
            JsonNode h2Row = h2Rows.path("rows").get(0);
            assertEquals(h2Id, h2Row.path("id").asText());
            assertEquals(h2Trace, h2Row.path("trace_id").asText());

            // Verify PATCH by UUID primary key on H2 works
            HttpResponse<String> h2Patch = patchJson(http,
                    baseUrl + "/api/v1/datasources/h2-uuid/tables/H2Entities/rows/" + h2Id,
                    Map.of("title", "Alpha-Updated"));
            assertEquals(200, h2Patch.statusCode(), h2Patch.body());

            // Drop trace_id on H2 and revert via Liquibase to verify UUID archive restore
            HttpResponse<String> dropH2Col = http.send(HttpRequest.newBuilder(
                            URI.create(baseUrl + "/api/v1/datasources/h2-uuid/tables/H2Entities/columns/trace_id"))
                    .timeout(Duration.ofSeconds(15))
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, dropH2Col.statusCode(), dropH2Col.body());

            JsonNode migList = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/api/v1/datasources/h2-uuid/migrations").body());
            String dropChangeId = null;
            for (JsonNode cs : migList.path("history")) {
                if ("DROP_COLUMN".equals(cs.path("operation").asText())) {
                    dropChangeId = cs.path("id").asText();
                }
            }
            assertFalse(dropChangeId == null || dropChangeId.isBlank());
            HttpResponse<String> revertRes = postJson(http,
                    baseUrl + "/api/v1/datasources/h2-uuid/migrations/" + dropChangeId + "/revert",
                    Map.of());
            assertEquals(200, revertRes.statusCode(), revertRes.body());

            JsonNode h2RestoredRows = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/api/v1/datasources/h2-uuid/tables/H2Entities/rows").body());
            JsonNode h2Restored = h2RestoredRows.path("rows").get(0);
            assertEquals(h2Trace, h2Restored.path("trace_id").asText());
            assertEquals("Alpha-Updated", h2Restored.path("title").asText());

            // Verify DELETE by UUID primary key on H2 works
            HttpResponse<String> h2Del = http.send(HttpRequest.newBuilder(
                            URI.create(baseUrl + "/api/v1/datasources/h2-uuid/tables/H2Entities/rows/" + h2Id))
                    .timeout(Duration.ofSeconds(15))
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, h2Del.statusCode(), h2Del.body());

            // 5. Custom type with baseType UUID enforces UUID validation + normalization
            assertEquals(201, postJson(http, baseUrl + "/api/v1/types", Map.of(
                    "name", "TENANT_UUID",
                    "baseType", "UUID",
                    "description", "Tenant UUID identifier")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/columns", Map.of(
                    "name", "tenant_id",
                    "datasheetType", "TENANT_UUID",
                    "nullable", true)).statusCode());
            assertEquals(422, patchJson(http,
                    baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows/" + eventIdLower,
                    Map.of("tenant_id", "invalid-tenant")).statusCode());
            HttpResponse<String> patchTenant = patchJson(http,
                    baseUrl + "/api/v1/datasources/inventory/tables/UuidEvents/rows/" + eventIdLower,
                    Map.of("tenant_id", "ABCDEF01-2345-4678-9ABC-DEF012345678"));
            assertEquals(200, patchTenant.statusCode(), patchTenant.body());
            assertEquals("abcdef01-2345-4678-9abc-def012345678",
                    JsonSupport.MAPPER.readTree(patchTenant.body()).path("row").path("tenant_id").asText());

            // 6. Derived View over UuidEvents preserves UUID column type
            HttpResponse<String> viewRes = postJson(http, baseUrl + "/api/v1/views", Map.of(
                    "id", "uuid-events-view",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, correlation_id, label FROM UuidEvents",
                    "materialized", true,
                    "primaryKeyColumn", "id"));
            assertEquals(201, viewRes.statusCode(), viewRes.body());
            JsonNode viewSchema = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/api/v1/views/uuid-events-view/schema").body());
            assertEquals("UUID", viewSchema.path("columns").get(0).path("datasheetType").asText());
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> patchJson(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .method("PATCH", HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
