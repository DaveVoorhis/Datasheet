package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.iam.IamRole;
import org.reldb.datasheet.iam.IamUser;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.mcp.McpPolicyConfig;
import org.reldb.datasheet.mcp.McpProfile;
import org.reldb.datasheet.pending.PendingChange;
import org.reldb.datasheet.pending.PendingChangeService;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.SitePlugin;
import org.reldb.datasheet.sdk.TriggerEvent;
import org.reldb.datasheet.sdk.http.RestSiteContext;
import org.reldb.datasheet.server.SiteEngineServer;
import org.reldb.datasheet.store.DatasheetRuntime;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PendingChangesSecurityAndConcurrencyTest {

    private static final String SECRET = "pending-security-concurrency-secret-32-bytes!!";
    private static Playwright playwright;
    private static Browser browser;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }

    @AfterAll
    static void closeBrowser() {
        if (browser != null) browser.close();
        if (playwright != null) playwright.close();
    }

    @Test
    void concurrentDoubleApproveAndApproveRejectRaceAndRetentionPruning(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("race.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE Items (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL)");
            st.execute("CREATE TABLE Orders (id INTEGER PRIMARY KEY AUTOINCREMENT, note TEXT NOT NULL)");
        }

        SiteConfig cfg = new SiteConfig("race-site", "127.0.0.1", 0, tempDir, false, null)
                .withMcpProfile(McpProfile.ADMIN);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            DatasheetRuntime rt = server.getDatasheetManager().getOrLoadRuntime("default");
            rt.getCatalog().register(new org.reldb.datasheet.catalog.DatasourceConfig(
                    "race", "jdbc:sqlite:" + dbFile, null, null, null, false, 1, null, Map.of(), true, List.of()));
            rt.persist();

            PendingChangeService pcs = rt.getPendingChangeService();
            PendingChange insertChg = pcs.stage("agent", "c", "HTTP", "ds://race", "Single insert", "APPROVED", null,
                    List.of(new PendingChange.ProposedOperation(
                            "INSERT", "race", "Items", null, Map.of("name", "once-only"),
                            null, null, Map.of("name", "once-only"), null, null, null, null)));

            // 1. Concurrent double-approve across 6 threads -> exactly 1 wins, exactly 1 SQL row inserted
            int threads = 6;
            CyclicBarrier barrier = new CyclicBarrier(threads);
            AtomicInteger wins = new AtomicInteger();
            AtomicInteger conflicts = new AtomicInteger();
            List<Throwable> unexpected = new CopyOnWriteArrayList<>();
            try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    String reviewer = "rev-" + i;
                    futures.add(pool.submit(() -> {
                        try {
                            barrier.await(5, TimeUnit.SECONDS);
                            pcs.approve(insertChg.changeId(), reviewer, null);
                            wins.incrementAndGet();
                        } catch (IllegalStateException ise) {
                            conflicts.incrementAndGet();
                        } catch (Throwable t) {
                            unexpected.add(t);
                        }
                    }));
                }
                for (Future<?> f : futures) {
                    f.get(15, TimeUnit.SECONDS);
                }
            }
            assertTrue(unexpected.isEmpty(), "Unexpected failures: " + unexpected);
            assertEquals(1, wins.get(), "Exactly one concurrent approve must succeed");
            assertEquals(threads - 1, conflicts.get());
            assertEquals(1, rt.getDataService().listRows("race", "Items", 50, 0, null, null).rowCount());

            // 2. Approve/reject race while approve() is in-flight inside a blocking hook
            CountDownLatch hookEntered = new CountDownLatch(1);
            CountDownLatch allowHookProceed = new CountDownLatch(1);
            org.reldb.datasheet.execution.CompositeLogicExecutor exec =
                    (org.reldb.datasheet.execution.CompositeLogicExecutor) rt.getLogicExecutor();
            var inProcField = exec.getClass().getDeclaredField("inProcessExecutor");
            inProcField.setAccessible(true);
            org.reldb.datasheet.execution.InProcessLogicExecutor inProc =
                    (org.reldb.datasheet.execution.InProcessLogicExecutor) inProcField.get(exec);
            inProc.register(new SitePlugin() {
                @Override
                public String getName() {
                    return "PauseHook";
                }

                @Override
                public void onAttach(SiteContext context) {
                }

                @Override
                public ActionResponse handleTrigger(TriggerEvent event) {
                    hookEntered.countDown();
                    try {
                        if (!allowHookProceed.await(5, TimeUnit.SECONDS)) {
                            return ActionResponse.reject("Timed out waiting to release pause hook");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return ActionResponse.approve();
                }
            });
            rt.getHookRegistry().register(new PluginHook(
                    "pause-h", "race", "Orders", null, "PauseHook", null, null, null, "jvm-inprocess"));

            PendingChange raceChg = pcs.stage("agent", "c", "HTTP", "ds://race", "Race order", "APPROVED", null,
                    List.of(new PendingChange.ProposedOperation(
                            "INSERT", "race", "Orders", null, Map.of("note", "order-1"),
                            null, null, Map.of("note", "order-1"), null, null, null, null)));

            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                Future<PendingChange> approveFuture = pool.submit(() -> pcs.approve(raceChg.changeId(), "approver", null));
                assertTrue(hookEntered.await(5, TimeUnit.SECONDS), "Approve hook did not start");
                IllegalStateException rejectRace = assertThrows(IllegalStateException.class,
                        () -> pcs.reject(raceChg.changeId(), "rejector", "too late"));
                assertTrue(rejectRace.getMessage().contains("already being processed"), rejectRace.getMessage());
                allowHookProceed.countDown();
                PendingChange approved = approveFuture.get(10, TimeUnit.SECONDS);
                assertEquals(PendingChange.Status.APPROVED, approved.status());
            }
            assertEquals(PendingChange.Status.APPROVED, pcs.get(raceChg.changeId()).orElseThrow().status());

            // 3. Retention pruning caps terminal entries at MAX_TERMINAL_ENTRIES while retaining PENDING entries
            PendingChange keptPending = pcs.stage("agent", "c", "HTTP", "ds://race", "Keep pending", "APPROVED", null,
                    List.of(new PendingChange.ProposedOperation(
                            "INSERT", "race", "Items", null, Map.of("name", "pending"),
                            null, null, Map.of("name", "pending"), null, null, null, null)));
            for (int i = 0; i < PendingChangeService.MAX_TERMINAL_ENTRIES + 15; i++) {
                PendingChange tmp = pcs.stage("agent", "c", "HTTP", "ds://race", "Term " + i, "APPROVED", null,
                        List.of(new PendingChange.ProposedOperation(
                                "INSERT", "race", "Items", null, Map.of("name", "t" + i),
                                null, null, Map.of("name", "t" + i), null, null, null, null)));
                pcs.reject(tmp.changeId(), "pruner", "bulk");
            }
            long terminalCount = pcs.list("ALL").stream()
                    .filter(c -> c.status() != PendingChange.Status.PENDING)
                    .count();
            assertEquals(PendingChangeService.MAX_TERMINAL_ENTRIES, terminalCount);
            assertEquals(PendingChange.Status.PENDING, pcs.get(keptPending.changeId()).orElseThrow().status());
        }
    }

    @Test
    void pendingRbacStrictBooleansDbRolesDryRunCallbacksAndUpdateBatchDigest(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("rbac.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE TableA (id INTEGER PRIMARY KEY, label TEXT, qty INTEGER)");
            st.execute("INSERT INTO TableA VALUES (1, 'Alpha', 10)");
            st.execute("CREATE TABLE TableB (id INTEGER PRIMARY KEY, secret_note TEXT)");
            st.execute("INSERT INTO TableB VALUES (1, 'TopSecret')");
            st.execute("CREATE TABLE SrcA (id INTEGER PRIMARY KEY, label TEXT, qty INTEGER)");
            st.execute("INSERT INTO SrcA VALUES (1, 'AlphaUpdated', 25)");
        }

        SiteConfig cfg = new SiteConfig("sec-site", "127.0.0.1", 0, tempDir, false, null)
                .withAuth(true, SECRET, null, null, "https://iss.example.test", "aud")
                .withMcpProfile(McpProfile.OPERATOR);

        long now = Instant.now().getEpochSecond();
        String adminTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "admin", "iss", "https://iss.example.test", "aud", "aud",
                "exp", now + 600, "roles", List.of("site-admin")));
        String readerATok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "reader-a", "iss", "https://iss.example.test", "aud", "aud",
                "exp", now + 600, "roles", List.of("reader-a-role")));
        String editorATok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "editor-a", "iss", "https://iss.example.test", "aud", "aud",
                "exp", now + 600, "roles", List.of("editor-a-role")));
        String dbRoleUserTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "db-role-user", "iss", "https://iss.example.test", "aud", "aud",
                "exp", now + 600,
                "permissions", List.of("table:appdb:TableA:read", "table:appdb:TableA:update")));
        String roleIdUserTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "role-id-user", "iss", "https://iss.example.test", "aud", "aud",
                "exp", now + 600,
                "roles", List.of("role_guarded"),
                "permissions", List.of("table:appdb:TableA:read", "table:appdb:TableA:update")));

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = base + "/mcp";

            DatasheetRuntime rt = server.getDatasheetManager().getOrLoadRuntime("default");
            rt.getCatalog().register(new org.reldb.datasheet.catalog.DatasourceConfig(
                    "appdb", "jdbc:sqlite:" + dbFile, null, null, null, false, 1, null, Map.of(), true, List.of()));
            rt.getUpdateService().createOrUpdate(new org.reldb.datasheet.update.UpdateConfig(
                    "sync-a", org.reldb.datasheet.update.UpdateConfig.UpdateOperation.MERGE,
                    "appdb", "SrcA", Map.of(), "appdb", "TableA", Map.of(), List.of("id"), false, "Sync A", null));
            rt.persist();

            // Create IAM user & DB-assigned role for requireApprovalRoles resolution test
            var repo = server.getIamService().getRepository();
            IamRole guardedRole = repo.createRole(
                    "role_guarded", "guarded-ops", "Requires approval", false);
            IamUser dbUser = repo.createUser(
                    "usr_db_role", "db-role-user", "DB Role User", "db-role-user@example.test",
                    IamUser.Status.ACTIVE);
            repo.assignUserRole(dbUser.id(), guardedRole.id(), "LOCAL", "admin", null);
            server.getIamService().reloadSnapshot();

            // Permissions
            postJson(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "reader-a-role", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "appdb:TableA",
                    "actions", List.of("read"), "effect", "ALLOW"));
            postJson(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "reader-a-role", "datasheetId", "*",
                    "resourceType", "UPDATE", "resourceId", "sync-a",
                    "actions", List.of("read"), "effect", "ALLOW"));
            postJson(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "reader-a-role", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "appdb:SrcA",
                    "actions", List.of("read"), "effect", "ALLOW"));
            postJson(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "reader-a-role", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "site:system:Pending_Changes",
                    "actions", List.of("read"), "effect", "ALLOW"));
            postJson(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "editor-a-role", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "appdb:TableA",
                    "actions", List.of("read", "insert", "update", "delete"), "effect", "ALLOW"));
            postJson(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "guarded-ops", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "appdb:TableA",
                    "actions", List.of("read", "update"), "effect", "ALLOW"));

            // 1. Non-boolean dryRun / stage rejected fail-closed with zero live mutation
            for (String tool : List.of("insert_row", "update_row", "delete_row", "execute_update")) {
                Map<String, Object> badArgs = switch (tool) {
                    case "insert_row" -> Map.of("datasourceId", "appdb", "tableName", "TableA",
                            "values", Map.of("id", 99, "label", "Bad", "qty", 1), "dryRun", "true");
                    case "update_row" -> Map.of("datasourceId", "appdb", "tableName", "TableA",
                            "primaryKey", "1", "updates", Map.of("label", "Bad"), "stage", "true");
                    case "delete_row" -> Map.of("datasourceId", "appdb", "tableName", "TableA",
                            "primaryKey", "1", "dryRun", 1);
                    default -> Map.of("id", "sync-a", "dryRun", "true");
                };
                JsonNode errResp = callTool(http, mcpUrl, adminTok, 1, Map.of("name", tool, "arguments", badArgs));
                assertTrue(errResp.path("result").path("isError").asBoolean(), tool + " should fail-closed: " + errResp);
            }
            assertEquals("Alpha", rt.getDataService().findByPrimaryKey("appdb", "TableA", "1").orElseThrow().get("label"));
            assertTrue(rt.getDataService().findByPrimaryKey("appdb", "TableA", "99").isEmpty());

            // 2. Read-only user cannot stage UPDATE_BATCH (execute_update with stage=true requires WRITE)
            JsonNode roStage = callTool(http, mcpUrl, readerATok, 2, Map.of(
                    "name", "execute_update", "arguments", Map.of("id", "sync-a", "stage", true)));
            assertTrue(roStage.path("error").path("code").asInt() == -32003
                    || roStage.path("result").path("isError").asBoolean(), roStage.toPrettyString());
            assertEquals(0, rt.getPendingChangeService().countPending());

            // 3. Stage TableA (admin) and TableB (admin) changes
            String chgA = callTool(http, mcpUrl, adminTok, 3, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "appdb", "tableName", "TableA", "primaryKey", "1",
                            "updates", Map.of("label", "AlphaStaged"), "stage", true)))
                    .path("result").path("structuredContent").path("changeId").asText();
            String chgB = callTool(http, mcpUrl, adminTok, 4, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "appdb", "tableName", "TableB", "primaryKey", "1",
                            "updates", Map.of("secret_note", "Leaked"), "stage", true)))
                    .path("result").path("structuredContent").path("changeId").asText();

            // 4. Reader A sees only chgA across REST, MCP, and site:system/Pending_Changes; cannot get chgB or reject chgA
            String restListA = get(http, base + "/datasheets/default/api/v1/pending-changes", readerATok).body();
            assertTrue(restListA.contains(chgA));
            assertFalse(restListA.contains(chgB), restListA);
            assertEquals(403, get(http, base + "/datasheets/default/api/v1/pending-changes/" + chgB, readerATok).statusCode());
            JsonNode mcpListA = callTool(http, mcpUrl, readerATok, 5, Map.of("name", "list_pending_changes", "arguments", Map.of()));
            assertTrue(mcpListA.toString().contains(chgA));
            assertFalse(mcpListA.toString().contains(chgB), mcpListA.toPrettyString());
            JsonNode mcpGetB = callTool(http, mcpUrl, readerATok, 6, Map.of("name", "get_pending_change", "arguments", Map.of("changeId", chgB)));
            assertEquals(-32003, mcpGetB.path("error").path("code").asInt(), mcpGetB.toPrettyString());
            String sysGridA = get(http, base + "/datasheets/default/api/v1/system/tables/Pending_Changes/rows", readerATok).body();
            assertTrue(sysGridA.contains(chgA));
            assertFalse(sysGridA.contains(chgB), sysGridA);
            assertEquals(403, postJson(http, base + "/datasheets/default/api/v1/pending-changes/" + chgA + "/reject",
                    readerATok, Map.of("reason", "nope")).statusCode());

            // Editor A can reject chgA (200) but still gets 403 on chgB
            assertEquals(200, postJson(http, base + "/datasheets/default/api/v1/pending-changes/" + chgA + "/reject",
                    editorATok, Map.of("reason", "ok")).statusCode());
            assertEquals(403, postJson(http, base + "/datasheets/default/api/v1/pending-changes/" + chgB + "/reject",
                    editorATok, Map.of("reason", "forbidden")).statusCode());

            // 5. DB-assigned role triggers requireApprovalRoles for API token, LOCAL_JWT (no roles claim), and role-ID claim
            String dbApiTok = String.valueOf(
                    server.getIamService().createApiToken(dbUser.id(), "agent-tok", List.of(), null).get("token"));
            server.getDatasheetManager().updateMetadata("default", null, null, null, false,
                    new McpPolicyConfig(McpProfile.OPERATOR, List.of(), List.of(), false, List.of("guarded-ops")), true);
            JsonNode autoStagedApi = callTool(http, mcpUrl, dbApiTok, 7, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "appdb", "tableName", "TableA", "primaryKey", "1",
                            "updates", Map.of("label", "AutoStagedByApiToken"))));
            assertEquals("STAGED", autoStagedApi.path("result").path("structuredContent").path("status").asText(),
                    autoStagedApi.toPrettyString());
            JsonNode autoStagedJwt = callTool(http, mcpUrl, dbRoleUserTok, 71, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "appdb", "tableName", "TableA", "primaryKey", "1",
                            "updates", Map.of("label", "AutoStagedByDbRole"))));
            assertEquals("STAGED", autoStagedJwt.path("result").path("structuredContent").path("status").asText(),
                    autoStagedJwt.toPrettyString());
            JsonNode autoStagedRoleId = callTool(http, mcpUrl, roleIdUserTok, 72, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "appdb", "tableName", "TableA", "primaryKey", "1",
                            "updates", Map.of("label", "AutoStagedByRoleId"))));
            assertEquals("STAGED", autoStagedRoleId.path("result").path("structuredContent").path("status").asText(),
                    autoStagedRoleId.toPrettyString());
            assertEquals("Alpha", rt.getDataService().findByPrimaryKey("appdb", "TableA", "1").orElseThrow().get("label"));

            // 6. UPDATE_BATCH preview digest + Playwright rendering + drift -> 409 CONFLICT
            JsonNode stagedBatch = callTool(http, mcpUrl, adminTok, 8, Map.of(
                    "name", "execute_update",
                    "arguments", Map.of("id", "sync-a", "stage", true, "stageSummary", "Sync Alpha")));
            String batchChgId = stagedBatch.path("result").path("structuredContent").path("changeId").asText();
            JsonNode batchOp = stagedBatch.path("result").path("structuredContent")
                    .path("pendingChange").path("operations").get(0);
            assertTrue(batchOp.path("previewDigest").asText().startsWith("sha256:"), batchOp.toPrettyString());
            assertEquals(1, batchOp.path("previewSummary").path("updatedCount").asInt());

            // Verify Playwright renders UPDATE_BATCH preview summary
            try (BrowserContext ctx = browser.newContext()) {
                Page page = ctx.newPage();
                page.route("**/*", route -> {
                    var req = route.request();
                    if (req.url().startsWith(base)) {
                        var headers = new java.util.HashMap<>(req.headers());
                        headers.put("authorization", "Bearer " + adminTok);
                        route.resume(new com.microsoft.playwright.Route.ResumeOptions().setHeaders(headers));
                    } else {
                        route.resume();
                    }
                });
                page.navigate(base + "/");
                page.waitForSelector("#pending-changes-btn");
                page.click("#pending-changes-btn");
                page.click(".pending-list-item[data-change-id='" + batchChgId + "']");
                assertThat(page.locator("#pending-changes-detail")).containsText("Preview Digest:");
                assertThat(page.locator("#pending-changes-detail")).containsText("AlphaUpdated");
            }

            // Drift source row after staging -> approve returns 409 CONFLICT without applying batch
            rt.getDataService().updateRow("appdb", "SrcA", "1", Map.of("label", "AlphaDrifted"));
            HttpResponse<String> driftApprove = postJson(http,
                    base + "/datasheets/default/api/v1/pending-changes/" + batchChgId + "/approve",
                    adminTok, Map.of());
            assertEquals(409, driftApprove.statusCode(), driftApprove.body());
            assertEquals("CONFLICT", JsonSupport.MAPPER.readTree(driftApprove.body()).path("code").asText());
            assertEquals("Alpha", rt.getDataService().findByPrimaryKey("appdb", "TableA", "1").orElseThrow().get("label"));

            // Re-stage and approve cleanly when unchanged
            String freshBatchId = callTool(http, mcpUrl, adminTok, 9, Map.of(
                    "name", "execute_update",
                    "arguments", Map.of("id", "sync-a", "stage", true)))
                    .path("result").path("structuredContent").path("changeId").asText();
            HttpResponse<String> okApprove = postJson(http,
                    base + "/datasheets/default/api/v1/pending-changes/" + freshBatchId + "/approve",
                    adminTok, Map.of());
            assertEquals(200, okApprove.statusCode(), okApprove.body());
            assertEquals("AlphaDrifted", rt.getDataService().findByPrimaryKey("appdb", "TableA", "1").orElseThrow().get("label"));

            // 7. RestSiteContext dry-run guard + SiteRouter X-Datasheet-Dry-Run middleware
            RestSiteContext dryCtx = new RestSiteContext("sec-site", base + "/datasheets/default", "appdb", adminTok);
            dryCtx.setDryRun(true);
            assertTrue(dryCtx.insertRow("TableA", Map.of("id", 77, "label", "Nope", "qty", 1)).isRejected());
            assertTrue(dryCtx.updateRow("TableA", "1", Map.of("label", "Nope")).isRejected());
            assertTrue(dryCtx.deleteRow("TableA", "1").isRejected());
            assertEquals(403, dryCtx.callRemoteSite("ds://sec-site/datasheets/default/Fn", "fn", Map.of()).statusCode());
            assertEquals(403, dryCtx.callEndpoint("POST", "ds://sec-site/datasheets/default/endpoints/x", Map.of()).statusCode());

            HttpResponse<String> dryPatch = http.send(HttpRequest.newBuilder(
                    URI.create(base + "/datasheets/default/api/v1/datasources/appdb/tables/TableA/rows/1"))
                    .header("Authorization", "Bearer " + adminTok)
                    .header("X-Datasheet-Dry-Run", "true")
                    .header("Content-Type", "application/json")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"label\":\"BlockedByHeader\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, dryPatch.statusCode(), dryPatch.body());
            assertEquals("AlphaDrifted", rt.getDataService().findByPrimaryKey("appdb", "TableA", "1").orElseThrow().get("label"));
        }
    }

    private static JsonNode callTool(HttpClient http, String url, String bearer, int id, Map<String, Object> params) throws Exception {
        HttpResponse<String> resp = postJson(http, url, bearer,
                Map.of("jsonrpc", "2.0", "id", id, "method", "tools/call", "params", params));
        assertEquals(200, resp.statusCode(), resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, String bearer, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + bearer)
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient http, String url, String bearer) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + bearer)
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
