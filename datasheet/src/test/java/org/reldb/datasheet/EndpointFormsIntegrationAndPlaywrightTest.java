package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class EndpointFormsIntegrationAndPlaywrightTest {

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
    void formSpecInvokeGenerateRenameAndMcpWorkForBothScopes(@TempDir Path tempDir) throws Exception {
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("ep-form-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Hosted endpoint form-spec (PLUGIN, SQL, TABLE_RESOURCE)
            JsonNode quoteSpec = getJson(http, baseUrl + "/datasheets/default/api/v1/endpoints/ep-get-quote/form-spec");
            assertEquals("HOSTED", quoteSpec.path("scope").asText());
            assertEquals("GET", quoteSpec.path("method").asText());
            assertEquals("NONE", quoteSpec.path("bodyMode").asText());
            assertEquals(1, quoteSpec.path("pathParams").size());
            assertEquals("sku", quoteSpec.path("pathParams").get(0).path("name").asText());
            assertTrue(quoteSpec.path("queryParams").size() >= 2);

            JsonNode patchPriceSpec = getJson(http, baseUrl + "/datasheets/default/api/v1/endpoints/ep-patch-quote-price/form-spec");
            assertEquals("FIELDS", patchPriceSpec.path("bodyMode").asText());
            assertEquals("price", patchPriceSpec.path("bodyFields").get(0).path("name").asText());
            assertEquals("NUMBER_INPUT", patchPriceSpec.path("bodyFields").get(0).path("widgetType").asText());

            JsonNode invPostSpec = getJson(http, baseUrl + "/datasheets/default/api/v1/endpoints/ep-inventory-create/form-spec");
            assertEquals("FIELDS", invPostSpec.path("bodyMode").asText());
            assertTrue(invPostSpec.path("bodyFields").size() >= 5);

            // 2. External REST operation form-spec and invoke
            JsonNode restQuoteSpec = getJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/operations/getQuote/form-spec");
            assertEquals("REST_OPERATION", restQuoteSpec.path("scope").asText());
            assertEquals("inventory-api", restQuoteSpec.path("restId").asText());
            assertEquals("getQuote", restQuoteSpec.path("operationName").asText());
            assertEquals("sku", restQuoteSpec.path("pathParams").get(0).path("name").asText());

            JsonNode restAdjustSpec = getJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/operations/adjustSkuPrice/form-spec");
            assertEquals("FIELDS", restAdjustSpec.path("bodyMode").asText());
            assertEquals("price", restAdjustSpec.path("bodyFields").get(0).path("name").asText());

            HttpResponse<String> invokeGet = postJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/operations/getQuote/invoke", Map.of(
                    "pathParams", Map.of("sku", "SKU-1001"),
                    "queryParams", Map.of("qty", "3", "discount", "0.1")));
            assertEquals(200, invokeGet.statusCode(), invokeGet.body());
            assertTrue(invokeGet.body().contains("SKU-1001"), invokeGet.body());

            HttpResponse<String> invokePatch = postJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/operations/adjustSkuPrice/invoke", Map.of(
                    "pathParams", Map.of("sku", "SKU-1001"),
                    "body", Map.of("price", 47.0)));
            assertEquals(200, invokePatch.statusCode(), invokePatch.body());

            HttpResponse<String> invokeMissingPath = postJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/operations/getQuote/invoke", Map.of(
                    "pathParams", Map.of()));
            assertEquals(400, invokeMissingPath.statusCode(), invokeMissingPath.body());

            HttpResponse<String> invokeUnknownOp = postJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/operations/nonexistent/invoke", Map.of());
            assertEquals(404, invokeUnknownOp.statusCode(), invokeUnknownOp.body());

            // Read-only REST datasource blocks mutating operation invoke
            HttpResponse<String> regRo = postJson(http, baseUrl + "/datasheets/default/api/v1/rest", Map.of(
                    "id", "ro-api",
                    "baseUrl", baseUrl + "/datasheets/default/endpoints",
                    "authType", "NONE",
                    "readOnly", true,
                    "resources", List.of(),
                    "operations", List.of(Map.of(
                            "name", "mutatePrice",
                            "method", "PATCH",
                            "pathTemplate", "/quotes/{sku}/price",
                            "pathParams", List.of(Map.of("name", "sku", "required", true, "type", "string"))))));
            assertEquals(201, regRo.statusCode(), regRo.body());
            HttpResponse<String> blockedRo = postJson(http, baseUrl + "/datasheets/default/api/v1/rest/ro-api/operations/mutatePrice/invoke", Map.of(
                    "pathParams", Map.of("sku", "SKU-1001"),
                    "body", Map.of("price", 46.0)));
            assertEquals(403, blockedRo.statusCode(), blockedRo.body());

            // 3. Generate forms (preview & save) via /api/v1/forms/generate
            HttpResponse<String> genHostedPreview = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "endpointId", "ep-patch-quote-price",
                    "layout", "COMPACT_2COL",
                    "save", false));
            assertEquals(200, genHostedPreview.statusCode(), genHostedPreview.body());
            JsonNode hostedPreviewNode = JsonSupport.MAPPER.readTree(genHostedPreview.body());
            assertEquals("generated", hostedPreviewNode.path("status").asText());
            assertEquals("HOSTED", hostedPreviewNode.path("form").path("properties").path("endpointBinding").path("scope").asText());

            HttpResponse<String> genRestSaved = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "id", "partner-adjust-form",
                    "restId", "inventory-api",
                    "operationName", "adjustSkuPrice",
                    "layout", "TABLE_2COL",
                    "save", true));
            assertEquals(201, genRestSaved.statusCode(), genRestSaved.body());

            // 4. Rename REST datasource updates generated form's endpointBinding and endpointCall.restId
            HttpResponse<String> renameRes = postJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/rename", Map.of(
                    "newId", "warehouse-api"));
            assertEquals(200, renameRes.statusCode(), renameRes.body());
            JsonNode reloadedForm = getJson(http, baseUrl + "/datasheets/default/api/v1/forms/partner-adjust-form");
            assertEquals("warehouse-api", reloadedForm.path("properties").path("endpointBinding").path("restId").asText());
            String callRestId = findFirstEndpointCallRestId(reloadedForm.path("cells"));
            assertEquals("warehouse-api", callRestId);

            // 5. MCP manage_form action=generate_from_endpoint works for both scopes
            HttpResponse<String> mcpInit = postJson(http, baseUrl + "/mcp", Map.of(
                    "jsonrpc", "2.0", "id", 1, "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-06-18",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "ep-form-test", "version", "1.0"))));
            assertEquals(200, mcpInit.statusCode(), mcpInit.body());
            String sessionId = mcpInit.headers().firstValue("Mcp-Session-Id").orElseThrow();

            JsonNode mcpHosted = callManageFormMcpTool(http, baseUrl + "/mcp", sessionId, 2, Map.of(
                    "action", "generate_from_endpoint",
                    "endpointId", "ep-get-quote",
                    "id", "mcp-hosted-quote-form",
                    "save", true));
            assertEquals("created", mcpHosted.path("status").asText());
            assertEquals("mcp-hosted-quote-form", mcpHosted.path("form").path("id").asText());

            JsonNode mcpRest = callManageFormMcpTool(http, baseUrl + "/mcp", sessionId, 3, Map.of(
                    "action", "generate_from_endpoint",
                    "restId", "warehouse-api",
                    "operationName", "getQuote",
                    "id", "mcp-rest-quote-form",
                    "save", true));
            assertEquals("created", mcpRest.path("status").asText());
            assertEquals("warehouse-api", mcpRest.path("descriptor").path("restId").asText());
        }
    }

    @Test
    void standaloneAppAllowsReferencedEndpointsAndOperationsOnly(@TempDir Path tempDir) throws Exception {
        // Seed forms & standalone app referencing hosted getQuote and external REST getQuote
        try (SiteEngineServer setup = new SiteEngineServer(new SiteConfig("sa-ep-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            setup.start();
            String baseUrl = "http://127.0.0.1:" + setup.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "id", "sa-hosted-quote",
                    "endpointId", "ep-get-quote",
                    "save", true)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "id", "sa-rest-quote",
                    "restId", "inventory-api",
                    "operationName", "getQuote",
                    "save", true)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "quote-only-app",
                    "name", "Quote Only App",
                    "homeFormId", "sa-hosted-quote",
                    "formIds", List.of("sa-hosted-quote", "sa-rest-quote"),
                    "readOnly", true)).statusCode());
        }

        try (SiteEngineServer standalone = new SiteEngineServer(
                new SiteConfig("sa-ep-cell", "127.0.0.1", 0, tempDir, true, null).withStandaloneApp("quote-only-app"));
             HttpClient http = HttpClient.newHttpClient()) {
            standalone.start();
            String baseUrl = "http://127.0.0.1:" + standalone.getActualPort();

            // Allowed hosted GET endpoint
            HttpResponse<String> allowedHosted = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/quotes/SKU-1001?qty=2")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, allowedHosted.statusCode(), allowedHosted.body());

            // Blocked unreferenced hosted endpoint & blocked mutation in readOnly standalone app
            HttpResponse<String> blockedUnref = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/inventory/low-stock")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, blockedUnref.statusCode(), blockedUnref.body());
            assertTrue(blockedUnref.body().contains("STANDALONE_APP_MODE"));

            HttpResponse<String> blockedMut = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/quotes/SKU-1001/price"))
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"price\":50}"))
                            .header("Content-Type", "application/json")
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, blockedMut.statusCode(), blockedMut.body());

            // Allowed read-only REST operation invoke
            HttpResponse<String> allowedRestOp = postJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/operations/getQuote/invoke", Map.of(
                    "pathParams", Map.of("sku", "SKU-1001"),
                    "queryParams", Map.of("qty", "2")));
            assertEquals(200, allowedRestOp.statusCode(), allowedRestOp.body());

            // Blocked unreferenced REST operation invoke
            HttpResponse<String> blockedRestOp = postJson(http, baseUrl + "/datasheets/default/api/v1/rest/inventory-api/operations/adjustSkuPrice/invoke", Map.of(
                    "pathParams", Map.of("sku", "SKU-1001"),
                    "body", Map.of("price", 46)));
            assertEquals(403, blockedRestOp.statusCode(), blockedRestOp.body());
            assertTrue(blockedRestOp.body().contains("STANDALONE_APP_MODE"));
        }
    }

    @Test
    void playwrightTryEndpointAndGeneratedFormsWorkEndToEnd(@TempDir Path tempDir) throws Exception {
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("pw-ep-cell", "127.0.0.1", 0, tempDir, true, null));
             BrowserContext ctx = browser.newContext();
             Page page = ctx.newPage()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            List<String> pageErrors = new ArrayList<>();
            page.onPageError(pageErrors::add);

            page.navigate(baseUrl);
            assertThat(page.locator("#site-badge")).containsText("pw-ep-cell");

            // 1. Hosted Endpoint Try Endpoint: Form tab active by default, live URL sync, invoke GET /quotes/:sku
            page.locator("#endpoints-nav .nav-item").click();
            assertThat(page.locator("#grid-title")).hasText("site:system / Endpoints");

            Locator quoteRow = page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("ep-get-quote"));
            quoteRow.locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
            assertThat(page.locator("#try-endpoint")).isVisible();
            assertTryEndpointFillsWorkspaceBelowLocationBar(page);
            assertThat(page.locator("#try-mode-form-btn")).hasClass(java.util.regex.Pattern.compile(".*active.*"));
            assertThat(page.locator("#try-form-pane")).isVisible();

            page.locator("#try-field-qty").fill("4");
            page.locator("#try-field-discount").fill("0.10");
            assertThat(page.locator("#try-url-input")).hasValue(java.util.regex.Pattern.compile(".*qty=4.*"));
            assertThat(page.locator("#try-url-input")).hasValue(java.util.regex.Pattern.compile(".*discount=0\\.10.*"));
            page.locator("#try-send-btn").click();
            assertThat(page.locator("#try-status-badge")).hasText("HTTP 200");
            assertThat(page.locator("#try-response-body")).containsText("SKU-1001");

            // Missing required path parameter shows inline validation error without calling server
            page.locator("#try-field-sku").fill("");
            page.locator("#try-send-btn").click();
            assertThat(page.locator("#try-status-badge")).hasText("Invalid input");
            assertThat(page.locator(".try-form-field[data-try-field=\"sku\"] .try-field-error")).containsText("required");
            page.locator("#try-close-btn").click();
            assertThat(page.locator("#try-endpoint")).not().isVisible();
            assertThat(page.locator("header.toolbar")).isVisible();
            assertThat(page.locator("#grid-container")).isVisible();

            // 2. Hosted Endpoint low-stock response Table toggle
            Locator lowStockRow = page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("ep-low-stock"));
            lowStockRow.locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
            page.locator("#try-send-btn").click();
            assertThat(page.locator("#try-status-badge")).hasText("HTTP 200");
            assertThat(page.locator("#try-resp-view-toggle")).isVisible();
            page.locator("#try-resp-table-btn").click();
            assertThat(page.locator("#try-response-table")).isVisible();
            assertThat(page.locator("#try-response-table")).containsText("SKU-1002");
            page.locator("#try-close-btn").click();

            // 3. Hosted Endpoint PATCH /quotes/:sku/price -> Form <-> Raw sync -> Create Form -> save -> invoke from Form Runtime
            Locator patchRow = page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("ep-patch-quote-price"));
            patchRow.locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
            page.locator("#try-field-price").fill("47.5");
            page.locator("#try-mode-raw-btn").click();
            assertThat(page.locator("#try-raw-pane")).isVisible();
            page.locator("#try-mode-form-btn").click();
            assertThat(page.locator("#try-field-price")).hasValue("47.5");

            page.locator("#try-generate-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();
            page.locator("#form-editor-settings-btn").click();
            assertThat(page.locator("#form-editor-id")).hasValue("ep-patch-quote-price-form");
            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-editor-panel")).not().isVisible();

            Locator savedHostedBtn = page.locator("#forms-nav .nav-item[data-nav-key=\"forms:ep-patch-quote-price-form\"]");
            assertThat(savedHostedBtn).isVisible();
            assertThat(savedHostedBtn).containsText("API");
            savedHostedBtn.click();
            assertThat(page.locator("#form-runtime-view")).isVisible();
            page.locator("#form-runtime-view button:has-text(\"Send PATCH\")").click();
            assertThat(page.locator("#form-action-result")).isVisible();
            assertThat(page.locator("#form-action-result")).containsText("HTTP 200");

            // 4. External REST Operation Try Endpoint + Create Form -> save -> invoke
            page.locator("#rest-nav .nav-item[data-nav-key=\"rest-ops:inventory-api:Operations\"]").click();
            assertThat(page.locator("#grid-title")).hasText("rest:inventory-api / Operations");
            Locator opRow = page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("getQuote"));
            opRow.locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
            assertThat(page.locator("#try-endpoint")).isVisible();
            assertTryEndpointFillsWorkspaceBelowLocationBar(page);
            page.locator("#try-field-qty").fill("3");
            page.locator("#try-send-btn").click();
            assertThat(page.locator("#try-status-badge")).hasText("HTTP 200");
            assertThat(page.locator("#try-response-body")).containsText("SKU-1001");

            page.locator("#try-generate-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();
            page.locator("#form-editor-settings-btn").click();
            page.locator("#form-editor-id").fill("rest-getquote-custom");
            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-editor-panel")).not().isVisible();

            Locator savedRestBtn = page.locator("#forms-nav .nav-item[data-nav-key=\"forms:rest-getquote-custom\"]");
            assertThat(savedRestBtn).isVisible();
            assertThat(savedRestBtn).containsText("API");
            savedRestBtn.click();
            page.locator("#form-runtime-view button:has-text(\"Send GET\")").click();
            assertThat(page.locator("#form-action-result")).isVisible();
            assertThat(page.locator("#form-action-result")).containsText("HTTP 200");
            assertThat(page.locator("#form-action-result")).containsText("SKU-1001");

            // 5. Form Designer endpoint selector ("Populate from Endpoint" in Settings drawer)
            page.locator("#add-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();
            page.locator("#form-editor-settings-btn").click();
            Locator epSelect = page.locator("#form-editor-endpoint-select");
            assertThat(epSelect.locator("optgroup[label=\"Hosted REST Endpoints\"]")).hasCount(1);
            assertThat(epSelect.locator("optgroup[label=\"External REST Operations\"]")).hasCount(1);
            String adjustOptVal = epSelect.locator("option", new Locator.LocatorOptions().setHasText("adjustSkuPrice"))
                    .getAttribute("value");
            assertNotNull(adjustOptVal);
            epSelect.selectOption(adjustOptVal);
            page.locator("#form-editor-populate-endpoint-btn").click();
            assertThat(page.locator("#form-editor-id")).hasValue("rest-inventory-api-adjustskuprice-form");
            page.locator("#form-editor-close").click();

            // 6. rest:site-directory / Operations Try Endpoint fills workspace below location bar and closes via Escape
            page.locator("#rest-nav .nav-item[data-nav-key=\"rest-ops:site-directory:Operations\"]").click();
            assertThat(page.locator("#grid-title")).hasText("rest:site-directory / Operations");
            page.locator("#grid-body tr").nth(0).locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
            assertThat(page.locator("#try-endpoint")).isVisible();
            assertTryEndpointFillsWorkspaceBelowLocationBar(page);
            page.keyboard().press("Escape");
            assertThat(page.locator("#try-endpoint")).not().isVisible();
            assertThat(page.locator("header.toolbar")).isVisible();
            assertThat(page.locator("#grid-container")).isVisible();

            assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
        }
    }

    @Test
    void tryEndpointPreservesFocusAndInputWhenFormSpecResolvesLate(@TempDir Path tempDir) throws Exception {
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("pw-ep-race", "127.0.0.1", 0, tempDir, true, null));
             BrowserContext ctx = browser.newContext();
             Page page = ctx.newPage()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            List<String> pageErrors = new ArrayList<>();
            page.onPageError(pageErrors::add);

            page.addInitScript("""
                    (() => {
                        const origFetch = window.fetch.bind(window);
                        window.__holdFormSpecFor = null;
                        window.__formSpecIntercepted = false;
                        window.__formSpecSettled = false;
                        window.__releaseFormSpec = null;
                        window.fetch = async (input, init) => {
                            const url = typeof input === "string" ? input : (input?.url || "");
                            const match = url.match(/\\/api\\/v1\\/endpoints\\/([^/?#]+)\\/form-spec/);
                            if (match && window.__holdFormSpecFor === match[1]) {
                                window.__formSpecIntercepted = true;
                                window.__formSpecSettled = false;
                                let release;
                                const gate = new Promise(resolve => { release = resolve; });
                                window.__releaseFormSpec = () => release();
                                const resp = await origFetch(input, init);
                                const bodyText = await resp.text();
                                await gate;
                                setTimeout(() => { window.__formSpecSettled = true; }, 50);
                                return new Response(bodyText, {
                                    status: resp.status,
                                    statusText: resp.statusText,
                                    headers: resp.headers
                                });
                            }
                            return origFetch(input, init);
                        };
                    })();
                    """);

            page.navigate(baseUrl);
            assertThat(page.locator("#site-badge")).containsText("pw-ep-race");
            page.locator("#endpoints-nav .nav-item").click();
            assertThat(page.locator("#grid-title")).hasText("site:system / Endpoints");

            // 1. Structurally identical /form-spec resolving between focus() and Input.insertText() must not drop focus
            page.evaluate("""
                    () => {
                        window.__holdFormSpecFor = "ep-patch-quote-price";
                        window.__formSpecIntercepted = false;
                        window.__formSpecSettled = false;
                        window.__releaseFormSpec = null;
                    }
                    """);
            Locator patchRow = page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("ep-patch-quote-price"));
            patchRow.locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
            page.waitForFunction("() => window.__formSpecIntercepted === true");
            assertThat(page.locator("#try-field-price")).isVisible();

            page.locator("#try-field-price").focus();
            assertEquals("try-field-price", page.evaluate("() => document.activeElement?.id"));

            page.evaluate("() => window.__releaseFormSpec()");
            page.waitForFunction("() => window.__formSpecSettled === true");
            assertEquals("try-field-price", page.evaluate("() => document.activeElement?.id"),
                    "Late /form-spec resolution must not drop focus from #try-field-price");

            page.keyboard().insertText("47.5");
            page.locator("#try-mode-raw-btn").click();
            assertThat(page.locator("#try-raw-pane")).isVisible();
            page.locator("#try-mode-form-btn").click();
            assertThat(page.locator("#try-field-price")).hasValue("47.5");
            page.locator("#try-close-btn").click();

            // 2. Structure-changing /form-spec (RAW_JSON -> FIELDS) must preserve focus on existing #try-field-id
            page.evaluate("""
                    () => {
                        window.__holdFormSpecFor = "ep-inventory-put";
                        window.__formSpecIntercepted = false;
                        window.__formSpecSettled = false;
                        window.__releaseFormSpec = null;
                    }
                    """);
            Locator putRow = page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("ep-inventory-put"));
            putRow.locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
            page.waitForFunction("() => window.__formSpecIntercepted === true");
            assertThat(page.locator("#try-field-body")).isVisible();

            page.locator("#try-field-id").focus();
            assertEquals("try-field-id", page.evaluate("() => document.activeElement?.id"));

            page.evaluate("() => window.__releaseFormSpec()");
            page.waitForFunction("() => window.__formSpecSettled === true");
            assertThat(page.locator("#try-field-body")).hasCount(0);
            assertThat(page.locator("#try-field-sku")).isVisible();
            assertEquals("try-field-id", page.evaluate("() => document.activeElement?.id"),
                    "Structure-changing /form-spec re-render must preserve focus on #try-field-id");

            page.locator("#try-close-btn").click();
            assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
        }
    }

    private static void assertTryEndpointFillsWorkspaceBelowLocationBar(Page page) {
        assertThat(page.locator("header.toolbar")).not().isVisible();
        assertThat(page.locator("#grid-container")).not().isVisible();
        Object layoutObj = page.evaluate("""
                () => {
                    const el = document.querySelector('#try-endpoint');
                    const ws = document.querySelector('main.workspace');
                    const sidebar = document.getElementById('sidebar');
                    const loc = document.querySelector('.location-bar');
                    const toolbar = document.querySelector('header.toolbar');
                    const grid = document.getElementById('grid-container');
                    const cs = getComputedStyle(el);
                    const er = el.getBoundingClientRect();
                    const wr = ws.getBoundingClientRect();
                    const sr = sidebar.getBoundingClientRect();
                    const lr = loc.getBoundingClientRect();
                    return {
                        insideWorkspace: ws.contains(el),
                        isFixed: cs.position === 'fixed',
                        hasWorkspacePanelClass: el.classList.contains('workspace-panel'),
                        toolbarHidden: getComputedStyle(toolbar).display === 'none',
                        gridHidden: getComputedStyle(grid).display === 'none',
                        leftOk: er.left >= sr.right - 2,
                        topAlignedToLocationBar: Math.abs(er.top - lr.bottom) <= 2,
                        fillsClientHeight: Math.abs(er.bottom - wr.bottom) <= 2
                    };
                }
                """);
        @SuppressWarnings("unchecked")
        Map<String, Object> layout = (Map<String, Object>) layoutObj;
        assertNotNull(layout);
        assertEquals(Boolean.TRUE, layout.get("insideWorkspace"), "#try-endpoint must be inside <main.workspace>");
        assertEquals(Boolean.FALSE, layout.get("isFixed"), "#try-endpoint must not use position: fixed");
        assertEquals(Boolean.TRUE, layout.get("hasWorkspacePanelClass"), "#try-endpoint must use .workspace-panel");
        assertEquals(Boolean.TRUE, layout.get("toolbarHidden"), "#try-endpoint must hide header.toolbar");
        assertEquals(Boolean.TRUE, layout.get("gridHidden"), "#try-endpoint must hide #grid-container");
        assertEquals(Boolean.TRUE, layout.get("leftOk"), "#try-endpoint must sit inside main area right of #sidebar");
        assertEquals(Boolean.TRUE, layout.get("topAlignedToLocationBar"),
                "#try-endpoint must start immediately below .location-bar");
        assertEquals(Boolean.TRUE, layout.get("fillsClientHeight"),
                "#try-endpoint must fill client height below .location-bar");
    }

    private static String findFirstEndpointCallRestId(JsonNode cells) {
        for (JsonNode cell : cells) {
            JsonNode restId = cell.path("widget").path("properties").path("endpointCall").path("restId");
            if (restId.isTextual()) {
                return restId.asText();
            }
        }
        return null;
    }

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode(), "GET " + url + " failed: " + res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode callManageFormMcpTool(
            HttpClient http, String mcpUrl, String sessionId, int id, Map<String, Object> arguments)
            throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(mcpUrl))
                        .header("Content-Type", "application/json")
                        .header("Mcp-Session-Id", sessionId)
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                "jsonrpc", "2.0",
                                "id", id,
                                "method", "tools/call",
                                "params", Map.of("name", "manage_form", "arguments", arguments)))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode(), res.body());
        JsonNode root = JsonSupport.MAPPER.readTree(res.body());
        assertTrue(root.path("error").isMissingNode(), root.toPrettyString());
        JsonNode content = root.path("result").path("content");
        assertTrue(content.isArray() && !content.isEmpty(), root.toPrettyString());
        return JsonSupport.MAPPER.readTree(content.get(0).path("text").asText());
    }
}
