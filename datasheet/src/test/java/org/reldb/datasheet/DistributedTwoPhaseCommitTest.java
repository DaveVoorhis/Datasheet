package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

/**
 * Integration tests for Milestone 4: Full Two-Phase Commit (2PC) coordinator and
 * participant callbacks across H2 {@code XAResource} branches, SQLite JDBC branches,
 * and remote peer Sites.
 */
class DistributedTwoPhaseCommitTest {

    @Test
    void coordinates2PcCommitRollbackAndAbortAcrossLocalXaAndRemoteParticipantCell(@TempDir Path tempDir) throws Exception {
        SiteConfig cfgA = new SiteConfig("coord-cell", "127.0.0.1", 0, tempDir.resolve("coord"), true, null);
        SiteConfig cfgB = new SiteConfig("part-cell", "127.0.0.1", 0, tempDir.resolve("part"), true, null);

        try (SiteEngineServer cellA = new SiteEngineServer(cfgA);
             SiteEngineServer cellB = new SiteEngineServer(cfgB);
             HttpClient http = HttpClient.newHttpClient()) {
            cellA.start();
            cellB.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();

            // Register Peer Site B on Coordinator A and an H2 XA datasource on Cell A
            assertEquals(201, postJson(http, baseA + "/datasheets/default/api/v1/peers",
                    Map.of("siteId", "part-cell", "baseUrl", baseB)).statusCode());

            String h2Url = "jdbc:h2:file:" + tempDir.resolve("xa-ledger").toAbsolutePath() + ";DB_CLOSE_DELAY=-1";
            HttpResponse<String> regH2 = postJson(http, baseA + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "xa-h2",
                    "jdbcUrl", h2Url,
                    "driverClassName", "org.h2.Driver",
                    "username", "sa",
                    "password", "",
                    "xaDataSourceClassName", "org.h2.jdbcx.JdbcDataSource",
                    "readOnly", false));
            assertEquals(201, regH2.statusCode(), regH2.body());
            HttpResponse<String> mkLedger = postJson(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables", Map.of(
                    "tableName", "Ledger",
                    "columns", java.util.List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "name", "datasheetType", "STRING"))));
            assertEquals(201, mkLedger.statusCode(), mkLedger.body());

            // 1. Begin 2PC tx1 and write to both Cell A (H2 XA) and Cell B (SQLite participant)
            JsonNode tx1Node = JsonSupport.MAPPER.readTree(postJson(http, baseA + "/api/v1/transactions", Map.of()).body());
            String tx1 = tx1Node.get("txId").asText();
            assertEquals(200, postJson(http, baseA + "/api/v1/transactions/" + tx1 + "/enlist",
                    Map.of("participantUri", "ds://part-cell")).statusCode());

            // Local XA insert on Cell A
            assertEquals(201, postTxJson(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows", tx1,
                    Map.of("name", "XA Entry 1")).statusCode());
            // Remote SQLite insert on Cell B with X-Datasheet-Tx: tx1
            assertEquals(201, postTxJson(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", tx1,
                    Map.of("sku", "SKU-2PC-1", "name", "Remote TX Item", "category", "Hardware", "price", 150, "stock", 5, "status", "Active")).statusCode());

            // Verify uncommitted writes are NOT visible outside tx1
            String preCommitH2 = get(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows").body();
            assertFalse(preCommitH2.contains("XA Entry 1"), "H2 XA write leaked before 2PC commit: " + preCommitH2);

            // Prepare phase -> both local and remote participant report PREPARED
            HttpResponse<String> prep1 = postJson(http, baseA + "/api/v1/transactions/" + tx1 + "/prepare", Map.of());
            assertEquals(200, prep1.statusCode(), prep1.body());
            JsonNode prep1Json = JsonSupport.MAPPER.readTree(prep1.body());
            assertEquals("PREPARED", prep1Json.get("state").asText());
            assertEquals("PREPARED", prep1Json.get("participantStates").get("ds://part-cell").asText());

            // Commit phase -> durable on both Cell A H2 and Cell B SQLite
            HttpResponse<String> commit1 = postJson(http, baseA + "/api/v1/transactions/" + tx1 + "/commit", Map.of());
            assertEquals(200, commit1.statusCode(), commit1.body());
            JsonNode commit1Json = JsonSupport.MAPPER.readTree(commit1.body());
            assertEquals("COMMITTED", commit1Json.get("state").asText());
            assertEquals("COMMITTED", commit1Json.get("participantStates").get("ds://part-cell").asText());

            assertTrue(get(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows").body().contains("XA Entry 1"));
            assertTrue(get(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows").body().contains("SKU-2PC-1"));

            // 2. Rollback scenario: tx2 writes on both cells, then Coordinator rolls back
            String tx2 = JsonSupport.MAPPER.readTree(postJson(http, baseA + "/api/v1/transactions", Map.of()).body())
                    .get("txId").asText();
            assertEquals(200, postJson(http, baseA + "/api/v1/transactions/" + tx2 + "/enlist",
                    Map.of("participantUri", "ds://part-cell")).statusCode());

            assertEquals(201, postTxJson(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows", tx2,
                    Map.of("name", "XA Rollback Entry")).statusCode());
            assertEquals(201, postTxJson(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", tx2,
                    Map.of("sku", "SKU-2PC-RB", "name", "Rolled Back Item", "category", "Hardware", "price", 99, "stock", 2, "status", "Active")).statusCode());

            HttpResponse<String> rb2 = postJson(http, baseA + "/api/v1/transactions/" + tx2 + "/rollback", Map.of());
            assertEquals(200, rb2.statusCode(), rb2.body());
            assertEquals("ROLLED_BACK", JsonSupport.MAPPER.readTree(rb2.body()).get("state").asText());

            assertFalse(get(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows").body().contains("XA Rollback Entry"));
            assertFalse(get(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows").body().contains("SKU-2PC-RB"));

            // 3. Auto-abort on participant prepare failure: tx3 marked aborted on Cell B -> Prepare returns 409 & rolls back Cell A
            String tx3 = JsonSupport.MAPPER.readTree(postJson(http, baseA + "/api/v1/transactions", Map.of()).body())
                    .get("txId").asText();
            assertEquals(200, postJson(http, baseA + "/api/v1/transactions/" + tx3 + "/enlist",
                    Map.of("participantUri", "ds://part-cell")).statusCode());
            assertEquals(201, postTxJson(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows", tx3,
                    Map.of("name", "XA AutoAborted")).statusCode());

            // Simulate failure / abort vote on Participant B
            assertEquals(200, postJson(http, baseB + "/api/v1/transactions/participant/" + tx3 + "/abort",
                    Map.of("reason", "Simulated disk full on part-cell")).statusCode());

            HttpResponse<String> prep3 = postJson(http, baseA + "/api/v1/transactions/" + tx3 + "/prepare", Map.of());
            assertEquals(409, prep3.statusCode(), prep3.body());
            assertFalse(get(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows").body().contains("XA AutoAborted"));
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postTxJson(HttpClient http, String url, String txId, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .header("X-Datasheet-Tx", txId)
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
