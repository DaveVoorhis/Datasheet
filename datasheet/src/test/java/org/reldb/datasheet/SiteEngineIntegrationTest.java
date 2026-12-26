package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.sdk.http.RestSiteContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class SiteEngineIntegrationTest {

    @Test
    void fullVerticalSliceRestPatchPluginGitAndTransactions(@TempDir Path tempDir) throws Exception {
        SiteConfig config = new SiteConfig("test-site", "127.0.0.1", 0, tempDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Verify schema introspection + attached plugin metadata
            HttpResponse<String> schemaRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/schema"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, schemaRes.statusCode());
            TableMetadata schema = JsonSupport.MAPPER.readValue(schemaRes.body(), TableMetadata.class);
            assertEquals("Inventory", schema.tableName());
            assertEquals(1, schema.attachedPlugins().size());
            assertEquals("PriceGuardPlugin", schema.attachedPlugins().getFirst().pluginId());

            // 2. Verify valid price update (+11% -> approved)
            HttpResponse<String> okPatch = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/1"))
                            .header("Content-Type", "application/json")
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"price\": 50.00}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, okPatch.statusCode());
            JsonNode okBody = JsonSupport.MAPPER.readTree(okPatch.body());
            assertEquals("APPROVED", okBody.get("status").asText());
            assertEquals(50.0, okBody.get("row").get("price").asDouble(), 0.001);

            // 3. Verify excessive price increase (+100% -> rejected by PriceGuardPlugin with HTTP 422)
            HttpResponse<String> rejectedPatch = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/1"))
                            .header("Content-Type", "application/json")
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"price\": 99.99}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(422, rejectedPatch.statusCode());
            JsonNode rejBody = JsonSupport.MAPPER.readTree(rejectedPatch.body());
            assertEquals("REJECTED", rejBody.get("status").asText());
            assertTrue(rejBody.get("reason").asText().contains("20%"));

            // 4. Verify RestSiteContext (used by containerized workers) can query the Cell over REST
            RestSiteContext restCtx = new RestSiteContext("test-site", baseUrl + "/datasheets/default", "inventory");
            QueryResult checkPrice = restCtx.executeQuery("SELECT price FROM Inventory WHERE id = ?", 1);
            assertEquals(1, checkPrice.rowCount());
            assertEquals(50.0, checkPrice.getValue(0, "price").asDouble(), 0.001);

            // 5. Verify Git-as-a-Database: edit a file via REST -> new Git commit appears in Commits grid
            HttpResponse<String> putFile = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/logic/repos/code/files/plugins/AuditRule.java"))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString(
                                    "{\"content\":\"public class AuditRule {}\",\"message\":\"Add AuditRule\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, putFile.statusCode());

            HttpResponse<String> commitsRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/logic/repos/code/commits"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, commitsRes.statusCode());
            QueryResult commits = JsonSupport.MAPPER.readValue(commitsRes.body(), QueryResult.class);
            assertEquals(2, commits.rowCount());
            assertEquals("Add AuditRule", commits.getValue(0, "message").asString());

            // 6. Verify 2PC distributed transaction lifecycle
            HttpResponse<String> beginTx = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/transactions"))
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, beginTx.statusCode());
            String txId = JsonSupport.MAPPER.readTree(beginTx.body()).get("txId").asText();
            assertFalse(txId.isBlank());

            HttpResponse<String> prepareTx = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/transactions/" + txId + "/prepare"))
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, prepareTx.statusCode());
            assertEquals("PREPARED", JsonSupport.MAPPER.readTree(prepareTx.body()).get("state").asText());

            HttpResponse<String> commitTx = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/transactions/" + txId + "/commit"))
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, commitTx.statusCode());
            assertEquals("COMMITTED", JsonSupport.MAPPER.readTree(commitTx.body()).get("state").asText());

            // 7. Verify canonical /api/v1/site/info and legacy alias /api/v1/cell/info return identical payload
            HttpResponse<String> siteInfoRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/site/info")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, siteInfoRes.statusCode());
            assertEquals("test-site", JsonSupport.MAPPER.readTree(siteInfoRes.body()).path("siteId").asText());

            HttpResponse<String> legacyCellInfoRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/cell/info")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, legacyCellInfoRes.statusCode());
            assertEquals("test-site", JsonSupport.MAPPER.readTree(legacyCellInfoRes.body()).path("siteId").asText());
        }
    }

    @Test
    void legacyCellInfoAliasIsBlockedInStandaloneAppMode(@TempDir Path tempDir) throws Exception {
        SiteConfig config = new SiteConfig("standalone-site", "127.0.0.1", 0, tempDir, true, null)
                .withStandaloneApp("operations-portal");
        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            HttpResponse<String> siteInfoRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/site/info")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, siteInfoRes.statusCode());

            HttpResponse<String> legacyCellInfoRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/cell/info")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, legacyCellInfoRes.statusCode());
        }
    }
}
