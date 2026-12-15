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
}
