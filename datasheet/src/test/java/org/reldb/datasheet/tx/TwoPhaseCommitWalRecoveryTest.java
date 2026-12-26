package org.reldb.datasheet.tx;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.server.SiteEngineServer;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end crash recovery tests verifying the persistent 2PC Write-Ahead Recovery Log (WAL)
 * across H2 {@code XAResource} branches, SQLite JDBC branches, and peer Sites.
 */
class TwoPhaseCommitWalRecoveryTest {

    @Test
    void coordinatorCrashAfterPrepareTriggersPresumedAbortOnRestart(@TempDir Path tempDir) throws Exception {
        Path coordDir = tempDir.resolve("coord");
        Path partDir = tempDir.resolve("part");
        String h2Url = "jdbc:h2:file:" + tempDir.resolve("coord-ledger").toAbsolutePath();

        SiteConfig cfgA = new SiteConfig("coord-cell", "127.0.0.1", 0, coordDir, true, null);
        SiteConfig cfgB = new SiteConfig("part-cell", "127.0.0.1", 0, partDir, true, null);

        String txId;
        try (SiteEngineServer cellB = new SiteEngineServer(cfgB);
             HttpClient http = HttpClient.newHttpClient()) {
            cellB.start();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();

            SiteEngineServer cellA = new SiteEngineServer(cfgA);
            cellA.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();

            registerPeer(http, baseA, "part-cell", baseB);
            registerH2XaLedger(http, baseA, "xa-h2", h2Url);

            txId = beginTx(http, baseA);
            enlistPartCell(http, baseA, txId);
            assertEquals(201, postTxJson(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows", txId,
                    Map.of("name", "CrashAfterPrepare")).statusCode());
            assertEquals(201, postTxJson(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", txId,
                    Map.of("sku", "SKU-ABORT-REC", "name", "Should Abort", "category", "Hardware",
                            "price", 45, "stock", 2, "status", "Active")).statusCode());

            HttpResponse<String> prep = postJson(http, baseA + "/api/v1/transactions/" + txId + "/prepare", Map.of());
            assertEquals(200, prep.statusCode(), prep.body());
            assertEquals("PREPARED", JsonSupport.MAPPER.readTree(prep.body()).path("state").asText());

            // Simulate abrupt coordinator crash after Phase 1 PREPARED
            shutdownH2Immediately(h2Url);
            cellA.close();

            assertTrue(Files.exists(coordDir.resolve("tx-wal").resolve(TxWriteAheadLog.WAL_FILE_NAME)));

            // Restart coordinator on same dataDir -> Presumed Abort rolls back both H2 XA and Cell B
            try (SiteEngineServer restartedA = new SiteEngineServer(cfgA)) {
                restartedA.start();
                String restartedBaseA = "http://127.0.0.1:" + restartedA.getActualPort();

                HttpResponse<String> txRes = get(http, restartedBaseA + "/api/v1/transactions/" + txId);
                assertEquals(200, txRes.statusCode(), txRes.body());
                JsonNode txJson = JsonSupport.MAPPER.readTree(txRes.body());
                assertEquals("ROLLED_BACK", txJson.path("state").asText());
                assertTrue(txJson.path("recoveredFromWal").asBoolean());
                assertTrue(txJson.path("recoveryAttempts").asInt() >= 1);

                assertFalse(get(http, restartedBaseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows").body()
                        .contains("CrashAfterPrepare"));
                assertFalse(get(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows").body()
                        .contains("SKU-ABORT-REC"));
                assertEquals(0, countH2InDoubt(h2Url));
            }
        }
    }

    @Test
    void coordinatorCrashAfterCommittingWalFsyncRollsForwardCommitOnRestart(@TempDir Path tempDir) throws Exception {
        Path coordDir = tempDir.resolve("coord");
        Path partDir = tempDir.resolve("part");
        String h2Url = "jdbc:h2:file:" + tempDir.resolve("coord-ledger-cf").toAbsolutePath();

        SiteConfig cfgA = new SiteConfig("coord-cell", "127.0.0.1", 0, coordDir, true, null);
        SiteConfig cfgB = new SiteConfig("part-cell", "127.0.0.1", 0, partDir, true, null);

        try (SiteEngineServer cellB = new SiteEngineServer(cfgB);
             HttpClient http = HttpClient.newHttpClient()) {
            cellB.start();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();

            SiteEngineServer cellA = new SiteEngineServer(cfgA);
            cellA.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();

            registerPeer(http, baseA, "part-cell", baseB);
            registerH2XaLedger(http, baseA, "xa-h2", h2Url);

            String txId = beginTx(http, baseA);
            enlistPartCell(http, baseA, txId);
            assertEquals(201, postTxJson(http, baseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows", txId,
                    Map.of("name", "CrashAfterCommitting")).statusCode());
            assertEquals(201, postTxJson(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", txId,
                    Map.of("sku", "SKU-COMMIT-REC", "name", "Should Commit", "category", "Hardware",
                            "price", 120, "stock", 7, "status", "Active")).statusCode());

            assertEquals(200, postJson(http, baseA + "/api/v1/transactions/" + txId + "/prepare", Map.of()).statusCode());

            // Simulate crash immediately after TX_COMMITTING is fsynced, before Phase 2 executes
            cellA.getTxCoordinator().setBeforePhase2Hook((id, state) -> {
                if (txId.equals(id) && state == DistributedTransaction.State.COMMITTING) {
                    throw new Error("Simulated coordinator crash after COMMITTING WAL fsync");
                }
            });
            assertThrows(Error.class, () -> cellA.getTxCoordinator().commit(txId));

            // Verify uncommitted before recovery
            assertFalse(get(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows").body()
                    .contains("SKU-COMMIT-REC"));

            // Persist H2 prepared branch as IN_DOUBT and drop crashed coordinator
            shutdownH2Immediately(h2Url);
            cellA.close();

            try (SiteEngineServer restartedA = new SiteEngineServer(cfgA)) {
                restartedA.start();
                String restartedBaseA = "http://127.0.0.1:" + restartedA.getActualPort();

                HttpResponse<String> txRes = get(http, restartedBaseA + "/api/v1/transactions/" + txId);
                assertEquals(200, txRes.statusCode(), txRes.body());
                JsonNode txJson = JsonSupport.MAPPER.readTree(txRes.body());
                assertEquals("COMMITTED", txJson.path("state").asText());
                assertTrue(txJson.path("recoveredFromWal").asBoolean());

                assertTrue(get(http, restartedBaseA + "/datasheets/default/api/v1/datasources/xa-h2/tables/Ledger/rows").body()
                        .contains("CrashAfterCommitting"));
                assertTrue(get(http, baseB + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows").body()
                        .contains("SKU-COMMIT-REC"));
                assertEquals(0, countH2InDoubt(h2Url));
            }
        }
    }

    @Test
    void partialPhase2FailureKeepsCommittingAndCompletesWhenParticipantReturns(@TempDir Path tempDir) throws Exception {
        Path coordDir = tempDir.resolve("coord");
        Path partDir = tempDir.resolve("part");
        String h2UrlA = "jdbc:h2:file:" + tempDir.resolve("coord-h2").toAbsolutePath();
        String h2UrlB = "jdbc:h2:file:" + tempDir.resolve("part-h2").toAbsolutePath();

        SiteConfig cfgA = new SiteConfig("coord-cell", "127.0.0.1", 0, coordDir, true, null);
        SiteConfig cfgB = new SiteConfig("part-cell", "127.0.0.1", 0, partDir, true, null);

        try (SiteEngineServer cellA = new SiteEngineServer(cfgA);
             HttpClient http = HttpClient.newHttpClient()) {
            cellA.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();
            registerH2XaLedger(http, baseA, "xa-a", h2UrlA);

            SiteEngineServer cellB = new SiteEngineServer(cfgB);
            cellB.start();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();
            registerPeer(http, baseA, "part-cell", baseB);
            registerH2XaLedger(http, baseB, "xa-b", h2UrlB);

            String txId = beginTx(http, baseA);
            enlistPartCell(http, baseA, txId);
            assertEquals(201, postTxJson(http, baseA + "/datasheets/default/api/v1/datasources/xa-a/tables/Ledger/rows", txId,
                    Map.of("name", "CoordSideRow")).statusCode());
            assertEquals(201, postTxJson(http, baseB + "/datasheets/default/api/v1/datasources/xa-b/tables/Ledger/rows", txId,
                    Map.of("name", "PartSideRow")).statusCode());

            assertEquals(200, postJson(http, baseA + "/api/v1/transactions/" + txId + "/prepare", Map.of()).statusCode());

            // Crash Participant B (without coord-cell registered in B so B awaits coordinator recovery)
            shutdownH2Immediately(h2UrlB);
            cellB.close();

            // Coordinator Phase 2 commit fails on unreachable B -> stays COMMITTING (never downgraded to ROLLED_BACK)
            HttpResponse<String> commitFail = postJson(http, baseA + "/api/v1/transactions/" + txId + "/commit", Map.of());
            assertEquals(409, commitFail.statusCode(), commitFail.body());

            JsonNode pendingTx = JsonSupport.MAPPER.readTree(get(http, baseA + "/api/v1/transactions/" + txId).body());
            assertEquals("COMMITTING", pendingTx.path("state").asText());
            assertEquals("COMMITTED", pendingTx.path("participantStates").path("local:xa-a").asText());
            assertEquals("FAILED", pendingTx.path("participantStates").path("ds://part-cell").asText());

            JsonNode walBefore = JsonSupport.MAPPER.readTree(get(http, baseA + "/api/v1/transactions/wal").body());
            assertEquals(1, walBefore.path("inDoubtCount").asInt());
            assertTrue(walBefore.path("enabled").asBoolean());

            assertTrue(get(http, baseA + "/datasheets/default/api/v1/datasources/xa-a/tables/Ledger/rows").body().contains("CoordSideRow"));

            // Restart Participant B on same dataDir -> holds prepared PARTICIPANT record from WAL and H2 IN_DOUBT
            try (SiteEngineServer restartedB = new SiteEngineServer(cfgB)) {
                restartedB.start();
                String restartedBaseB = "http://127.0.0.1:" + restartedB.getActualPort();

                JsonNode partTx = JsonSupport.MAPPER.readTree(get(http, restartedBaseB + "/api/v1/transactions/" + txId).body());
                assertEquals("PARTICIPANT", partTx.path("role").asText());
                assertEquals("PREPARED", partTx.path("state").asText());
                assertTrue(partTx.path("recoveredFromWal").asBoolean());
                assertEquals(1, countH2InDoubt(h2UrlB));

                // Update peer URL on Coordinator A and trigger recovery
                registerPeer(http, baseA, "part-cell", restartedBaseB);
                HttpResponse<String> recRes = postJson(http, baseA + "/api/v1/transactions/recover", Map.of());
                assertEquals(200, recRes.statusCode(), recRes.body());
                JsonNode report = JsonSupport.MAPPER.readTree(recRes.body());
                assertEquals(1, report.path("recoveredCommitted").asInt());
                assertEquals(0, report.path("stillInDoubt").asInt());

                assertEquals("COMMITTED",
                        JsonSupport.MAPPER.readTree(get(http, baseA + "/api/v1/transactions/" + txId).body()).path("state").asText());
                assertEquals("COMMITTED",
                        JsonSupport.MAPPER.readTree(get(http, restartedBaseB + "/api/v1/transactions/" + txId).body()).path("state").asText());
                assertTrue(get(http, restartedBaseB + "/datasheets/default/api/v1/datasources/xa-b/tables/Ledger/rows").body()
                        .contains("PartSideRow"));
                assertEquals(0, countH2InDoubt(h2UrlA));
                assertEquals(0, countH2InDoubt(h2UrlB));
            }
        }
    }

    @Test
    void participantProactivelyQueriesCoordinatorAndExposesWalSystemTableAndMcp(@TempDir Path tempDir) throws Exception {
        Path coordDir = tempDir.resolve("coord");
        Path partDir = tempDir.resolve("part");
        String h2UrlA = "jdbc:h2:file:" + tempDir.resolve("coord-proactive").toAbsolutePath();
        String h2UrlB = "jdbc:h2:file:" + tempDir.resolve("part-proactive").toAbsolutePath();

        SiteConfig cfgA = new SiteConfig("coord-cell", "127.0.0.1", 0, coordDir, true, null);
        SiteConfig cfgB = new SiteConfig("part-cell", "127.0.0.1", 0, partDir, true, null);

        try (SiteEngineServer cellA = new SiteEngineServer(cfgA);
             HttpClient http = HttpClient.newHttpClient()) {
            cellA.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();
            registerH2XaLedger(http, baseA, "xa-a", h2UrlA);

            SiteEngineServer cellB = new SiteEngineServer(cfgB);
            cellB.start();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();
            registerPeer(http, baseA, "part-cell", baseB);
            // Register coordinator peer on Participant B so proactive recovery can query decision
            registerPeer(http, baseB, "coord-cell", baseA);
            registerH2XaLedger(http, baseB, "xa-b", h2UrlB);

            String txId = beginTx(http, baseA);
            enlistPartCell(http, baseA, txId);
            assertEquals(201, postTxJson(http, baseA + "/datasheets/default/api/v1/datasources/xa-a/tables/Ledger/rows", txId,
                    Map.of("name", "ProactiveCoordRow")).statusCode());
            assertEquals(201, postTxJson(http, baseB + "/datasheets/default/api/v1/datasources/xa-b/tables/Ledger/rows", txId,
                    Map.of("name", "ProactivePartRow")).statusCode());

            assertEquals(200, postJson(http, baseA + "/api/v1/transactions/" + txId + "/prepare", Map.of()).statusCode());

            // Crash Participant B; Coordinator commits local and stays COMMITTING
            shutdownH2Immediately(h2UrlB);
            cellB.close();
            assertEquals(409, postJson(http, baseA + "/api/v1/transactions/" + txId + "/commit", Map.of()).statusCode());

            // Restart Participant B -> startup recovery queries Coordinator A, sees COMMITTING, commits its own XA branch!
            try (SiteEngineServer restartedB = new SiteEngineServer(cfgB)) {
                restartedB.start();
                String restartedBaseB = "http://127.0.0.1:" + restartedB.getActualPort();

                JsonNode partTx = JsonSupport.MAPPER.readTree(get(http, restartedBaseB + "/api/v1/transactions/" + txId).body());
                assertEquals("COMMITTED", partTx.path("state").asText());
                assertEquals("PARTICIPANT", partTx.path("role").asText());
                assertTrue(partTx.path("recoveredFromWal").asBoolean());
                assertTrue(partTx.path("recoveryAttempts").asInt() >= 1);
                assertTrue(get(http, restartedBaseB + "/datasheets/default/api/v1/datasources/xa-b/tables/Ledger/rows").body()
                        .contains("ProactivePartRow"));
                assertEquals(0, countH2InDoubt(h2UrlB));

                // Verify site:system/Transactions exposes the new columns
                JsonNode sysTx = JsonSupport.MAPPER.readTree(
                        get(http, restartedBaseB + "/datasheets/default/api/v1/system/tables/Transactions/rows").body());
                JsonNode row = null;
                for (JsonNode r : sysTx.path("rows")) {
                    if (txId.equals(r.path("txId").asText())) {
                        row = r;
                        break;
                    }
                }
                assertNotNull(row, "Expected transaction row in site:system/Transactions");
                assertEquals("PARTICIPANT", row.path("role").asText());
                assertTrue(row.path("recoveredFromWal").asBoolean());
                assertTrue(row.path("recoveryAttempts").asInt() >= 1);

                // Point Coordinator A at restarted B and recover via MCP manage_transactions
                registerPeer(http, baseA, "part-cell", restartedBaseB);
                String mcpUrl = baseA + "/mcp";
                HttpResponse<String> initRes = postMcp(http, mcpUrl, null, Map.of(
                        "jsonrpc", "2.0", "id", 1, "method", "initialize",
                        "params", Map.of("protocolVersion", "2025-03-26", "capabilities", Map.of(),
                                "clientInfo", Map.of("name", "wal-test", "version", "1.0"))));
                assertEquals(200, initRes.statusCode());
                String sessionId = initRes.headers().firstValue("Mcp-Session-Id").orElseThrow();
                postMcp(http, mcpUrl, sessionId, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));

                JsonNode walStatus = callManageTransactionsTool(http, mcpUrl, sessionId, 2,
                        Map.of("action", "wal_status"));
                assertFalse(walStatus.path("isError").asBoolean());
                assertEquals(1, walStatus.path("structuredContent").path("inDoubtCount").asInt());

                JsonNode recovered = callManageTransactionsTool(http, mcpUrl, sessionId, 3,
                        Map.of("action", "recover"));
                assertFalse(recovered.path("isError").asBoolean());
                assertEquals(1, recovered.path("structuredContent").path("report").path("recoveredCommitted").asInt());

                JsonNode compacted = callManageTransactionsTool(http, mcpUrl, sessionId, 4,
                        Map.of("action", "compact_wal"));
                assertFalse(compacted.path("isError").asBoolean());
                assertEquals("COMPACTED", compacted.path("structuredContent").path("status").asText());

                // Also verify REST WAL compact endpoint
                HttpResponse<String> restCompact = postJson(http, baseA + "/api/v1/transactions/wal/compact", Map.of());
                assertEquals(200, restCompact.statusCode(), restCompact.body());
                assertTrue(JsonSupport.MAPPER.readTree(restCompact.body()).path("enabled").asBoolean());
                assertEquals("COMMITTED",
                        JsonSupport.MAPPER.readTree(get(http, baseA + "/api/v1/transactions/" + txId).body()).path("state").asText());
            }
        }
    }

    private static void registerPeer(HttpClient http, String baseUrl, String peerId, String peerUrl) throws Exception {
        HttpResponse<String> res = postJson(http, baseUrl + "/datasheets/default/api/v1/peers",
                Map.of("siteId", peerId, "baseUrl", peerUrl));
        assertEquals(201, res.statusCode(), res.body());
    }

    private static void registerH2XaLedger(HttpClient http, String baseUrl, String dsId, String h2Url) throws Exception {
        HttpResponse<String> reg = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                "id", dsId,
                "jdbcUrl", h2Url,
                "driverClassName", "org.h2.Driver",
                "username", "sa",
                "password", "",
                "xaDataSourceClassName", "org.h2.jdbcx.JdbcDataSource",
                "readOnly", false));
        assertEquals(201, reg.statusCode(), reg.body());
        HttpResponse<String> mk = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables", Map.of(
                "tableName", "Ledger",
                "columns", List.of(
                        Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                        Map.of("name", "name", "datasheetType", "STRING"))));
        assertEquals(201, mk.statusCode(), mk.body());
    }

    private static String beginTx(HttpClient http, String baseUrl) throws Exception {
        HttpResponse<String> res = postJson(http, baseUrl + "/api/v1/transactions", Map.of());
        assertEquals(201, res.statusCode(), res.body());
        return JsonSupport.MAPPER.readTree(res.body()).path("txId").asText();
    }

    private static void enlistPartCell(HttpClient http, String baseUrl, String txId) throws Exception {
        HttpResponse<String> res = postJson(http, baseUrl + "/api/v1/transactions/" + txId + "/enlist",
                Map.of("participantUri", "ds://part-cell"));
        assertEquals(200, res.statusCode(), res.body());
    }

    private static void shutdownH2Immediately(String h2Url) {
        try (Connection conn = DriverManager.getConnection(h2Url, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("SHUTDOWN IMMEDIATELY");
        } catch (Exception ignored) {
            // Expected as H2 drops active connections immediately
        }
    }

    private static int countH2InDoubt(String h2Url) throws Exception {
        try (Connection conn = DriverManager.getConnection(h2Url, "sa", "");
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM INFORMATION_SCHEMA.IN_DOUBT")) {
            rs.next();
            return rs.getInt(1);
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

    private static HttpResponse<String> postMcp(HttpClient http, String url, String sessionId, Map<String, Object> payload) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)));
        if (sessionId != null) {
            b.header("Mcp-Session-Id", sessionId);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode callManageTransactionsTool(HttpClient http, String url, String sessionId, int id, Map<String, Object> args) throws Exception {
        HttpResponse<String> res = postMcp(http, url, sessionId, Map.of(
                "jsonrpc", "2.0", "id", id, "method", "tools/call",
                "params", Map.of("name", "manage_transactions", "arguments", args)));
        assertEquals(200, res.statusCode(), res.body());
        return JsonSupport.MAPPER.readTree(res.body()).path("result");
    }

    @Test
    void walRecordAndDistributedTransactionAcceptLegacyCoordinatorCellIdAlias() throws Exception {
        var wal = JsonSupport.MAPPER.readValue(
                "{\"txId\":\"tx-legacy-1\",\"coordinatorCellId\":\"legacy-coord\",\"state\":\"PREPARED\"}",
                TxWalRecord.class);
        assertEquals("legacy-coord", wal.coordinatorSiteId());
    }
}
