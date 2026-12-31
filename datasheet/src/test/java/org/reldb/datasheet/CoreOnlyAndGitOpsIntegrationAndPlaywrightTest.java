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
import org.reldb.datasheet.mcp.McpProfile;
import org.reldb.datasheet.server.SiteEngineServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreOnlyAndGitOpsIntegrationAndPlaywrightTest {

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
    void coreOnlyBlocksTier3AndHidesSidebarSectionsAndRejectsStandaloneAppCombo(@TempDir Path tempDir) throws Exception {
        assertThrows(IllegalArgumentException.class, () ->
                new SiteConfig("bad", "127.0.0.1", 0, tempDir, false, null)
                        .withCoreOnly(true)
                        .withStandaloneApp("my-app"));

        SiteConfig cfg = new SiteConfig("core-site", "127.0.0.1", 0, tempDir, true, null)
                .withCoreOnly(true)
                .withMcpProfile(McpProfile.ADMIN);

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // Site info reports coreOnly=true
            JsonNode siteInfo = JsonSupport.MAPPER.readTree(get(http, base + "/api/v1/site/info").body());
            assertTrue(siteInfo.path("coreOnly").asBoolean());

            // Datasheet info omits forms/reports/apps and Tier 3 systemDatasources
            JsonNode dsInfo = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/info").body());
            assertTrue(dsInfo.path("coreOnly").asBoolean());
            assertEquals(0, dsInfo.path("forms").size());
            assertEquals(0, dsInfo.path("reports").size());
            assertEquals(0, dsInfo.path("applications").size());
            assertEquals(1, dsInfo.path("systemDatasources").size());
            assertEquals("site:system", dsInfo.path("systemDatasources").get(0).path("id").asText());

            // Tier 3 HTTP routes return 403 CORE_ONLY_MODE
            for (String path : List.of(
                    "/datasheets/default/api/v1/forms",
                    "/datasheets/default/api/v1/reports",
                    "/datasheets/default/api/v1/applications",
                    "/api/v1/applications",
                    "/datasheets/default/apps/operations-portal",
                    "/app.html",
                    "/forms/order-entry-master-detail",
                    "/forms/extra/sub",
                    "/reports/inventory-executive-summary",
                    "/reports/extra/sub",
                    "/datasheets/default/api/v1/views/translate")) {
                HttpResponse<String> resp = get(http, base + path);
                assertEquals(403, resp.statusCode(), "Expected 403 on " + path + ": " + resp.body());
                assertEquals("CORE_ONLY_MODE", JsonSupport.MAPPER.readTree(resp.body()).path("code").asText());
            }

            // MCP hides and rejects Tier 3 tools
            JsonNode listRes = rpc(http, base + "/mcp", 1, "tools/list", Map.of());
            String toolNames = listRes.path("result").path("tools").toString();
            for (String t3 : List.of("manage_form", "manage_report", "manage_application", "translate_derived_definition")) {
                assertFalse(toolNames.contains("\"" + t3 + "\""), "Tier 3 tool should be hidden: " + t3);
                JsonNode deny = rpc(http, base + "/mcp", 2, "tools/call", Map.of("name", t3, "arguments", Map.of()));
                assertEquals(-32003, deny.path("error").path("code").asInt());
                assertEquals("CORE_ONLY_MODE", deny.path("error").path("data").path("reason").asText());
            }

            // MCP list_datasources and resources/list omit Tier 3 virtual datasources
            String dsListBody = rpc(http, base + "/mcp", 3, "tools/call", Map.of(
                    "name", "list_datasources", "arguments", Map.of())).toString();
            for (String forbidden : List.of("\"id\":\"forms\"", "\"id\":\"reports\"", "\"id\":\"applications\"", "\"form:", "\"report:", "\"app:")) {
                assertFalse(dsListBody.contains(forbidden), "Tier 3 datasource leaked in list_datasources: " + forbidden);
            }
            String resListBody = rpc(http, base + "/mcp", 4, "resources/list", Map.of()).toString();
            for (String forbidden : List.of("/forms/", "/reports/", "/applications/", "/form:", "/report:", "/app:")) {
                assertFalse(resListBody.contains(forbidden), "Tier 3 resource leaked in resources/list: " + forbidden);
            }

            // MCP virtual-datasource tools fail-closed (-32003) on Tier 3 datasources
            for (String t3Ds : List.of("forms", "form:order-entry-master-detail", "reports", "report:inventory-executive-summary", "applications", "app:operations-portal")) {
                JsonNode listTbls = rpc(http, base + "/mcp", 5, "tools/call", Map.of(
                        "name", "list_tables", "arguments", Map.of("datasourceId", t3Ds)));
                assertEquals(-32003, listTbls.path("error").path("code").asInt(), "list_tables must block " + t3Ds + ": " + listTbls);
                JsonNode schema = rpc(http, base + "/mcp", 6, "tools/call", Map.of(
                        "name", "get_table_schema", "arguments", Map.of("datasourceId", t3Ds, "tableName", "Forms")));
                assertEquals(-32003, schema.path("error").path("code").asInt(), "get_table_schema must block " + t3Ds + ": " + schema);
                JsonNode rows = rpc(http, base + "/mcp", 7, "tools/call", Map.of(
                        "name", "list_rows", "arguments", Map.of("datasourceId", t3Ds, "tableName", "Forms")));
                assertEquals(-32003, rows.path("error").path("code").asInt(), "list_rows must block " + t3Ds + ": " + rows);
                JsonNode ins = rpc(http, base + "/mcp", 8, "tools/call", Map.of(
                        "name", "insert_row", "arguments", Map.of("datasourceId", t3Ds, "tableName", "Forms", "values", Map.of("id", "x"))));
                assertEquals(-32003, ins.path("error").path("code").asInt(), "insert_row must block " + t3Ds + ": " + ins);
            }

            // MCP resources/read fails closed (-32003 CORE_ONLY_MODE) on Tier 3 URIs
            for (String uri : List.of(
                    "ds://core-site/datasheets/default/forms/Forms/rows",
                    "ds://core-site/datasheets/default/form:order-entry-master-detail/Fields/rows",
                    "ds://core-site/datasheets/default/reports",
                    "ds://core-site/datasheets/default/report:inventory-executive-summary/Charts/rows",
                    "ds://core-site/datasheets/default/applications/Applications/rows",
                    "ds://core-site/datasheets/default/app:operations-portal/Forms/rows")) {
                JsonNode readDeny = rpc(http, base + "/mcp", 9, "resources/read", Map.of("uri", uri));
                assertEquals(-32003, readDeny.path("error").path("code").asInt(), "resources/read must block " + uri + ": " + readDeny);
                assertEquals("CORE_ONLY_MODE", readDeny.path("error").path("data").path("reason").asText(), readDeny.toPrettyString());
            }

            // Playwright Grid UI hides Forms, Reports, Applications sections while SQL/system remain visible
            try (BrowserContext ctx = browser.newContext()) {
                Page page = ctx.newPage();
                page.navigate(base + "/");
                page.waitForSelector("#app-shell.is-core-only");
                assertThat(page.locator("section.nav-section[data-section-key='forms']")).isHidden();
                assertThat(page.locator("section.nav-section[data-section-key='reports']")).isHidden();
                assertThat(page.locator("section.nav-section[data-section-key='applications']")).isHidden();
                assertThat(page.locator("section.nav-section[data-section-key='datasources']")).isVisible();
                assertThat(page.locator("#pending-changes-btn")).isVisible();
            }
        }
    }

    @Test
    void singleDirectoryGitOpsWorkspaceBootsAndEnforcesHookAndPolicy(@TempDir Path tempDir) throws Exception {
        Path exampleSrc = Path.of("..", "deploy", "gitops-example").toAbsolutePath().normalize();
        if (!Files.isDirectory(exampleSrc)) {
            exampleSrc = Path.of("deploy", "gitops-example").toAbsolutePath().normalize();
        }
        assertTrue(Files.isDirectory(exampleSrc), "Expected deploy/gitops-example at " + exampleSrc);

        Path wsDir = tempDir.resolve("gitops-ws");
        copyDir(exampleSrc, wsDir);
        Path dbFile = wsDir.resolve("data").resolve("products.db");
        Files.createDirectories(dbFile.getParent());
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE Inventory (sku TEXT PRIMARY KEY, name TEXT, price REAL, stock INTEGER)");
            st.execute("INSERT INTO Inventory VALUES ('SKU-1001', 'Industrial Valve', 120.0, 40)");
        }

        SiteConfig cfg = new SiteConfig("gitops-test", "127.0.0.1", 0, wsDir, false, null)
                .withCoreOnly(true);

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            assertFalse(Files.isDirectory(wsDir.resolve("datasheets")),
                    "GitOps single-directory workspace should not create datasheets/ subdir");
            assertEquals("gitops-products", server.getDatasheetManager().getDefaultDatasheetId());

            String base = "http://127.0.0.1:" + server.getActualPort();
            JsonNode dsInfo = JsonSupport.MAPPER.readTree(
                    get(http, base + "/datasheets/gitops-products/api/v1/info").body());
            assertEquals("operator", dsInfo.path("mcp").path("effectiveProfile").asText());

            // Compile StockGuardPlugin from code/ so it's live-loaded if not auto-built on boot
            assertTrue(server.getDatasheetManager().getOrLoadRuntime("gitops-products")
                    .getLogicExecutor().listAvailablePlugins().contains("StockGuardPlugin"),
                    "Expected StockGuardPlugin compiled & loaded from code/ on GitOps boot");

            // Negative stock rejected by StockGuardPlugin via MCP
            JsonNode rejStock = rpc(http, base + "/mcp", 1, "tools/call", Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Inventory",
                            "primaryKey", "SKU-1001", "updates", Map.of("stock", -5))));
            assertTrue(rejStock.path("result").path("isError").asBoolean(), rejStock.toPrettyString());
            assertTrue(rejStock.path("result").path("content").get(0).path("text").asText().contains("negative"));

            // >20% price jump rejected
            JsonNode rejPrice = rpc(http, base + "/mcp", 2, "tools/call", Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Inventory",
                            "primaryKey", "SKU-1001", "updates", Map.of("price", 500.0))));
            assertTrue(rejPrice.path("result").path("isError").asBoolean(), rejPrice.toPrettyString());

            // Valid update succeeds
            JsonNode ok = rpc(http, base + "/mcp", 3, "tools/call", Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Inventory",
                            "primaryKey", "SKU-1001", "updates", Map.of("price", 125.0))));
            assertFalse(ok.path("result").path("isError").asBoolean(), ok.toPrettyString());

            // DDL blocked by manifest mcpPolicy.profile=operator
            JsonNode ddlDeny = rpc(http, base + "/mcp", 4, "tools/call", Map.of(
                    "name", "create_table",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Nope")));
            assertEquals(-32003, ddlDeny.path("error").path("code").asInt());
        }
    }

    @Test
    void coldLaunchGitOpsExampleSeedsInventoryAndEnforcesHooksOnSqlAndCsv(@TempDir Path tempDir) throws Exception {
        Path exampleSrc = Path.of("..", "deploy", "gitops-example").toAbsolutePath().normalize();
        if (!Files.isDirectory(exampleSrc)) {
            exampleSrc = Path.of("deploy", "gitops-example").toAbsolutePath().normalize();
        }
        assertTrue(Files.isDirectory(exampleSrc), "Expected deploy/gitops-example at " + exampleSrc);

        Path wsDir = tempDir.resolve("gitops-cold");
        copyDir(exampleSrc, wsDir);
        assertFalse(Files.exists(wsDir.resolve("data").resolve("products.db")),
                "Cold launch fixture must not contain a pre-built products.db");

        SiteConfig cfg = new SiteConfig("gitops-cold", "127.0.0.1", 0, wsDir, false, null)
                .withCoreOnly(true);

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // 1. Seeded Inventory rows exist immediately on cold boot
            JsonNode listed = rpc(http, base + "/mcp", 1, "tools/call", Map.of(
                    "name", "list_rows",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Inventory")));
            assertFalse(listed.path("result").path("isError").asBoolean(), listed.toPrettyString());
            JsonNode rows = listed.path("result").path("structuredContent").path("rows");
            assertEquals(3, rows.size(), rows.toPrettyString());
            String rowsText = rows.toString();
            assertTrue(rowsText.contains("SKU-1001"), rowsText);
            assertTrue(rowsText.contains("SKU-1002"), rowsText);
            assertTrue(rowsText.contains("SKU-1003"), rowsText);

            // 2. StockGuardPlugin rejects negative stock & >20% price jump on SQL and CSV, approves small update on both
            for (String[] target : List.of(
                    new String[]{"products", "Inventory"},
                    new String[]{"file:products-csv", "products"})) {
                String dsId = target[0];
                String tbl = target[1];

                JsonNode rejStock = rpc(http, base + "/mcp", 2, "tools/call", Map.of(
                        "name", "update_row",
                        "arguments", Map.of("datasourceId", dsId, "tableName", tbl,
                                "primaryKey", "SKU-1001", "updates", Map.of("stock", -5))));
                assertTrue(rejStock.path("result").path("isError").asBoolean(), dsId + ": " + rejStock.toPrettyString());
                assertTrue(rejStock.path("result").path("content").get(0).path("text").asText().contains("negative"));

                JsonNode rejPrice = rpc(http, base + "/mcp", 3, "tools/call", Map.of(
                        "name", "update_row",
                        "arguments", Map.of("datasourceId", dsId, "tableName", tbl,
                                "primaryKey", "SKU-1001", "updates", Map.of("price", 500.0))));
                assertTrue(rejPrice.path("result").path("isError").asBoolean(), dsId + ": " + rejPrice.toPrettyString());
                assertTrue(rejPrice.path("result").path("content").get(0).path("text").asText().contains("20%"));

                JsonNode ok = rpc(http, base + "/mcp", 4, "tools/call", Map.of(
                        "name", "update_row",
                        "arguments", Map.of("datasourceId", dsId, "tableName", tbl,
                                "primaryKey", "SKU-1001", "updates", Map.of("price", 125.0))));
                assertFalse(ok.path("result").path("isError").asBoolean(), dsId + ": " + ok.toPrettyString());
            }

            // 3. dryRun previews rejection without mutating SQLite; stage queues PENDING row in Pending_Changes
            JsonNode dryRej = rpc(http, base + "/mcp", 5, "tools/call", Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Inventory",
                            "primaryKey", "SKU-1001", "updates", Map.of("price", 500.0), "dryRun", true)));
            assertTrue(dryRej.path("result").path("isError").asBoolean(), dryRej.toPrettyString());
            JsonNode afterDry = rpc(http, base + "/mcp", 6, "tools/call", Map.of(
                    "name", "get_row",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Inventory", "primaryKey", "SKU-1001")));
            assertEquals(125.0, afterDry.path("result").path("structuredContent").path("row").path("price").asDouble(), 0.001);

            JsonNode staged = rpc(http, base + "/mcp", 7, "tools/call", Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Inventory",
                            "primaryKey", "SKU-1001", "updates", Map.of("price", 130.0), "stage", true)));
            assertFalse(staged.path("result").path("isError").asBoolean(), staged.toPrettyString());
            JsonNode pending = JsonSupport.MAPPER.readTree(
                    get(http, base + "/datasheets/gitops-products/api/v1/system/tables/Pending_Changes/rows").body());
            assertEquals(1, pending.path("rows").size(), pending.toPrettyString());
            assertEquals("PENDING", pending.path("rows").get(0).path("status").asText());
        }

        // 4. Restart on same workspace verifies seed-changelog.xml is idempotent and preserves updated price
        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            JsonNode afterRestart = rpc(http, base + "/mcp", 8, "tools/call", Map.of(
                    "name", "get_row",
                    "arguments", Map.of("datasourceId", "products", "tableName", "Inventory", "primaryKey", "SKU-1001")));
            assertFalse(afterRestart.path("result").path("isError").asBoolean(), afterRestart.toPrettyString());
            assertEquals(125.0, afterRestart.path("result").path("structuredContent").path("row").path("price").asDouble(), 0.001);
        }
    }

    private static void copyDir(Path src, Path dst) throws Exception {
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : walk.toList()) {
                Path target = dst.resolve(src.relativize(p));
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target);
                }
            }
        }
    }

    private static JsonNode rpc(HttpClient http, String url, int id, String method, Map<String, Object> params) throws Exception {
        HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(
                        Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
