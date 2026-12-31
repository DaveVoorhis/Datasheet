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
import org.reldb.datasheet.mcp.McpPolicyConfig;
import org.reldb.datasheet.mcp.McpProfile;
import org.reldb.datasheet.server.SiteEngineServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PendingChangesIntegrationAndPlaywrightTest {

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
    void dryRunStageRequireApprovalPlaywrightReviewAndConflict(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("pending-site", "127.0.0.1", 0, tempDir, true, null)
                .withMcpProfile(McpProfile.OPERATOR);

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = base + "/mcp";

            // Initialize MCP session
            HttpResponse<String> init = postJson(http, mcpUrl, Map.of(
                    "jsonrpc", "2.0", "id", 1, "method", "initialize",
                    "params", Map.of("protocolVersion", "2025-06-18", "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "staging-agent", "version", "1.0"))));
            assertEquals(200, init.statusCode());
            String sid = init.headers().firstValue("Mcp-Session-Id").orElseThrow();

            // Capture original row price
            JsonNode origRow = callTool(http, mcpUrl, sid, 2, Map.of(
                    "name", "get_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1")))
                    .path("result").path("structuredContent").path("row");
            double origPrice = origRow.path("price").asDouble();

            // 1. Dry-run hook rejection (>20% jump rejected by PriceGuardPlugin) leaves live row unchanged
            JsonNode dryReject = callTool(http, mcpUrl, sid, 3, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1",
                            "updates", Map.of("price", origPrice * 5.0), "dryRun", true)));
            assertTrue(dryReject.path("result").path("isError").asBoolean(), dryReject.toPrettyString());
            assertTrue(dryReject.path("result").path("structuredContent").path("dryRun").asBoolean());
            assertEquals("REJECTED", dryReject.path("result").path("structuredContent").path("status").asText());

            // Verify live row unchanged
            double afterDryReject = callTool(http, mcpUrl, sid, 4, Map.of(
                    "name", "get_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1")))
                    .path("result").path("structuredContent").path("row").path("price").asDouble();
            assertEquals(origPrice, afterDryReject, 0.0001);

            // Verify Mcp_Audit recorded hook_status=REJECTED
            String auditBody = get(http, base + "/datasheets/default/api/v1/system/tables/Mcp_Audit/rows").body();
            assertTrue(auditBody.contains("\"hook_status\":\"REJECTED\""), auditBody);

            // 2. Stage valid update with stage=true -> live row untouched, visible via list_pending_changes, get_pending_change, site:system/Pending_Changes
            double targetPrice1 = Math.round((origPrice + 1.25) * 100.0) / 100.0;
            JsonNode staged1 = callTool(http, mcpUrl, sid, 5, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1",
                            "updates", Map.of("price", targetPrice1), "stage", true,
                            "stageSummary", "Bump item 1 price by $1")));
            assertFalse(staged1.path("result").path("isError").asBoolean(), staged1.toPrettyString());
            assertEquals("STAGED", staged1.path("result").path("structuredContent").path("status").asText());
            String chg1 = staged1.path("result").path("structuredContent").path("changeId").asText();

            // Live row still unchanged
            assertEquals(origPrice, callTool(http, mcpUrl, sid, 6, Map.of(
                    "name", "get_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1")))
                    .path("result").path("structuredContent").path("row").path("price").asDouble(), 0.0001);

            JsonNode listPending = callTool(http, mcpUrl, sid, 7, Map.of(
                    "name", "list_pending_changes", "arguments", Map.of("status", "PENDING")));
            assertEquals(1, listPending.path("result").path("structuredContent").path("pendingCount").asInt());

            JsonNode getPending = callTool(http, mcpUrl, sid, 8, Map.of(
                    "name", "get_pending_change", "arguments", Map.of("changeId", chg1)));
            assertEquals(chg1, getPending.path("result").path("structuredContent").path("changeId").asText());

            String sysPending = get(http, base + "/datasheets/default/api/v1/system/tables/Pending_Changes/rows").body();
            assertTrue(sysPending.contains(chg1), sysPending);

            // 3. Stage a second change implicitly via requireApproval=true policy
            server.getDatasheetManager().updateMetadata("default", null, null, null, false,
                    new McpPolicyConfig(McpProfile.OPERATOR, List.of(), List.of(), true, List.of()), true);
            double targetPrice2 = Math.round((targetPrice1 + 0.5) * 100.0) / 100.0;
            JsonNode staged2 = callTool(http, mcpUrl, sid, 9, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1",
                            "updates", Map.of("price", targetPrice2),
                            "stageSummary", "Reject me in UI")));
            assertEquals("STAGED", staged2.path("result").path("structuredContent").path("status").asText());
            String chg2 = staged2.path("result").path("structuredContent").path("changeId").asText();

            // 4. Playwright Grid UI flow: approve chg1 and reject chg2
            try (BrowserContext ctx = browser.newContext()) {
                Page page = ctx.newPage();
                page.navigate(base + "/");
                page.waitForSelector("#pending-changes-btn");
                assertThat(page.locator("#pending-changes-count")).hasText("2");

                page.click("#pending-changes-btn");
                assertThat(page.locator("#pending-changes-modal")).isVisible();
                // Select chg1 explicitly and approve
                page.click(".pending-list-item[data-change-id='" + chg1 + "']");
                assertThat(page.locator("#pending-changes-detail")).containsText("price");
                assertThat(page.locator("#pending-changes-detail")).containsText(String.valueOf(targetPrice1));
                page.click("#pending-approve-btn");
                assertThat(page.locator("#pending-changes-status")).containsText("Approved and committed " + chg1);

                // Select chg2 and reject with reason
                page.click(".pending-list-item[data-change-id='" + chg2 + "']");
                page.fill("#pending-reject-reason", "Margin review pending");
                page.click("#pending-reject-btn");
                assertThat(page.locator("#pending-changes-status")).containsText("Rejected " + chg2);
                assertThat(page.locator("#pending-changes-count")).hasText("0");
            }

            // Verify chg1 applied to live row & chg2 rejected
            double afterApprove = callTool(http, mcpUrl, sid, 10, Map.of(
                    "name", "get_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1")))
                    .path("result").path("structuredContent").path("row").path("price").asDouble();
            assertEquals(targetPrice1, afterApprove, 0.0001);
            assertEquals("REJECTED",
                    JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/pending-changes/" + chg2).body())
                            .path("status").asText());

            // 5. Conflict detection (HTTP 409 CONFLICT) when underlying row changes after staging
            double targetPrice3 = Math.round((targetPrice1 + 0.25) * 100.0) / 100.0;
            JsonNode staged3 = callTool(http, mcpUrl, sid, 11, Map.of(
                    "name", "update_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1",
                            "updates", Map.of("price", targetPrice3))));
            String chg3 = staged3.path("result").path("structuredContent").path("changeId").asText();

            // Mutate underlying row directly via REST
            double concurrentPrice = Math.round((targetPrice1 + 0.75) * 100.0) / 100.0;
            HttpResponse<String> patch = http.send(HttpRequest.newBuilder(
                    URI.create(base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/1"))
                    .header("Content-Type", "application/json")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(
                            JsonSupport.MAPPER.writeValueAsString(Map.of("price", concurrentPrice))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, patch.statusCode(), patch.body());

            HttpResponse<String> conflictApprove = postJson(http,
                    base + "/datasheets/default/api/v1/pending-changes/" + chg3 + "/approve", Map.of());
            assertEquals(409, conflictApprove.statusCode(), conflictApprove.body());
            assertEquals("CONFLICT", JsonSupport.MAPPER.readTree(conflictApprove.body()).path("code").asText());
            assertEquals("CONFLICT",
                    JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/pending-changes/" + chg3).body())
                            .path("status").asText());
            // Concurrent value preserved
            double finalPrice = callTool(http, mcpUrl, sid, 12, Map.of(
                    "name", "get_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1")))
                    .path("result").path("structuredContent").path("row").path("price").asDouble();
            assertEquals(concurrentPrice, finalPrice, 0.0001);
        }
    }

    private static JsonNode callTool(HttpClient http, String url, String sid, int id, Map<String, Object> params) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(
                        Map.of("jsonrpc", "2.0", "id", id, "method", "tools/call", "params", params))));
        if (sid != null) b.header("Mcp-Session-Id", sid);
        HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
