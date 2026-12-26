package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.sdk.QueryResult;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

/**
 * Integration tests for Milestone 2: Polyglot Workers ({@code ds-runtime-python}
 * and {@code ds-runtime-js}) with dynamic {@code X-Site-Api-Url} callbacks and
 * Git-commit artifact loading ({@code .py} / {@code .js}).
 */
class PolyglotWorkersIntegrationTest {

    private static final String PY_GIT_PLUGIN = """
            class PyPromoGuardPlugin:
                def get_name(self):
                    return "PyPromoGuardPlugin"

                def on_attach(self, context):
                    self.ctx = context

                def handle_trigger(self, event):
                    val = str(event.get("newValue") or "")
                    if val.startswith("FREE"):
                        return {"status": "REJECTED", "reason": "Promo prefix FREE blocked by Python Git plugin"}
                    return {"status": "APPROVED"}
            """;

    private static final String JS_GIT_PLUGIN = """
            "use strict";
            class JsBadgePlugin {
                getName() {
                    return "JsBadgePlugin";
                }
                onAttach(context) {
                    this.ctx = context;
                }
                async handleRequest(request) {
                    const sku = (request.queryParams && request.queryParams.sku) || "SKU-1001";
                    const qr = await this.ctx.executeQuery(
                        "SELECT sku, name, stock FROM Inventory WHERE sku = ?",
                        [sku]
                    );
                    return {
                        statusCode: 200,
                        body: {
                            plugin: "JsBadgePlugin",
                            cellId: this.ctx.getSiteId(),
                            matches: qr.rows || []
                        }
                    };
                }
            }
            module.exports = { JsBadgePlugin };
            """;

    @Test
    void executesPythonAndJsHooksEndpointsAndGitArtifacts(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeTrue(isCommandAvailable("python3", "--version"), "python3 required");
        Assumptions.assumeTrue(isCommandAvailable("node", "--version"), "node required");

        Path pyWorkerScript = resolveSiblingWorker("worker-python", "worker.py");
        Path jsWorkerScript = resolveSiblingWorker("worker-js", "worker.js");
        Assumptions.assumeTrue(Files.isRegularFile(pyWorkerScript), "Python worker script not found");
        Assumptions.assumeTrue(Files.isRegularFile(jsWorkerScript), "JS worker script not found");

        int pyPort = findFreePort();
        int jsPort = findFreePort();

        Path pyDir = tempDir.resolve("py-plugins");
        Path jsDir = tempDir.resolve("js-plugins");
        Files.createDirectories(pyDir);
        Files.createDirectories(jsDir);

        Process pyProc = null;
        Process jsProc = null;
        SiteConfig config = new SiteConfig("polyglot-cell", "127.0.0.1", 0, tempDir.resolve("cell"), true, null);

        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            pyProc = startProcess(
                    pyWorkerScript.getParent(),
                    Map.of(
                            "DATASHEET_WORKER_PORT", String.valueOf(pyPort),
                            "DATASHEET_SITE_ID", "polyglot-cell",
                            "DATASHEET_SITE_API_URL", baseUrl,
                            "DATASHEET_PLUGIN_DIR", pyDir.toString()),
                    tempDir.resolve("py-worker.log"),
                    "python3", pyWorkerScript.getFileName().toString());
            jsProc = startProcess(
                    jsWorkerScript.getParent(),
                    Map.of(
                            "DATASHEET_WORKER_PORT", String.valueOf(jsPort),
                            "DATASHEET_SITE_ID", "polyglot-cell",
                            "DATASHEET_SITE_API_URL", baseUrl,
                            "DATASHEET_PLUGIN_DIR", jsDir.toString()),
                    tempDir.resolve("js-worker.log"),
                    "node", jsWorkerScript.getFileName().toString());

            waitForHealth(http, "http://127.0.0.1:" + pyPort + "/health");
            waitForHealth(http, "http://127.0.0.1:" + jsPort + "/health");

            // Register both polyglot workers
            assertEquals(201, postJson(http, baseUrl + "/api/v1/logic/workers", Map.of(
                    "id", "py-1",
                    "runtime", "python",
                    "baseUrl", "http://127.0.0.1:" + pyPort)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/api/v1/logic/workers", Map.of(
                    "id", "js-1",
                    "runtime", "js",
                    "baseUrl", "http://127.0.0.1:" + jsPort)).statusCode());

            // 1. Register built-in Python trigger hook (PythonStockGuardPlugin) & JS trigger hook (JsSkuGuardPlugin)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/logic/hooks", Map.of(
                    "hookId", "py-stock-hook",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "stock",
                    "pluginName", "PythonStockGuardPlugin",
                    "runtime", "python")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/logic/hooks", Map.of(
                    "hookId", "js-sku-hook",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "sku",
                    "pluginName", "JsSkuGuardPlugin",
                    "runtime", "js")).statusCode());

            // Negative stock -> rejected by Python worker
            HttpResponse<String> negStock = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows",
                    Map.of("sku", "SKU-500", "name", "Switch", "category", "Hardware", "price", 30, "stock", -3, "status", "Active"));
            assertEquals(422, negStock.statusCode(), negStock.body());
            assertTrue(negStock.body().contains("PythonStockGuardPlugin"));

            // Bad SKU -> rejected by JS worker
            HttpResponse<String> badSku = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows",
                    Map.of("sku", "BAD-CODE", "name", "Switch", "category", "Hardware", "price", 30, "stock", 5, "status", "Active"));
            assertEquals(422, badSku.statusCode(), badSku.body());
            assertTrue(badSku.body().contains("JsSkuGuardPlugin"));

            // Valid row passes both Python & JS hooks
            HttpResponse<String> validRow = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows",
                    Map.of("sku", "SKU-500", "name", "Switch", "category", "Hardware", "price", 30, "stock", 5, "status", "Active"));
            assertEquals(201, validRow.statusCode(), validRow.body());

            // 2. Built-in hosted endpoints using RestSiteContext callbacks over X-Site-Api-Url
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/endpoints", Map.of(
                    "endpointId", "py-summary",
                    "method", "GET",
                    "pathTemplate", "/py/summary",
                    "handlerKind", "PLUGIN",
                    "pluginName", "PythonInventorySummaryPlugin",
                    "datasourceId", "inventory",
                    "runtime", "python")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/endpoints", Map.of(
                    "endpointId", "js-stats",
                    "method", "GET",
                    "pathTemplate", "/js/stats",
                    "handlerKind", "PLUGIN",
                    "pluginName", "JsCatalogStatsPlugin",
                    "datasourceId", "inventory",
                    "runtime", "js")).statusCode());

            HttpResponse<String> pyEp = get(http, baseUrl + "/datasheets/default/endpoints/py/summary");
            assertEquals(200, pyEp.statusCode(), pyEp.body());
            JsonNode pyJson = JsonSupport.MAPPER.readTree(pyEp.body());
            assertEquals("python", pyJson.get("runtime").asText());
            assertEquals(5, pyJson.get("summary").get("item_count").asInt());

            HttpResponse<String> jsEp = get(http, baseUrl + "/datasheets/default/endpoints/js/stats");
            assertEquals(200, jsEp.statusCode(), jsEp.body());
            JsonNode jsJson = JsonSupport.MAPPER.readTree(jsEp.body());
            assertEquals("js", jsJson.get("runtime").asText());
            assertEquals(5, jsJson.get("stats").get("row_count").asInt());

            // 3. Dynamic Git-committed .py and .js plugins pushed to Python & JS workers
            String pyCommit = JsonSupport.MAPPER.readTree(putJson(http,
                    baseUrl + "/datasheets/default/api/v1/logic/repos/code/files/plugins/promo_guard.py",
                    Map.of("content", PY_GIT_PLUGIN, "message", "Add Python Git plugin")).body())
                    .get("commitHash").asText();
            String jsCommit = JsonSupport.MAPPER.readTree(putJson(http,
                    baseUrl + "/datasheets/default/api/v1/logic/repos/code/files/plugins/badge_plugin.js",
                    Map.of("content", JS_GIT_PLUGIN, "message", "Add JS Git plugin")).body())
                    .get("commitHash").asText();

            HttpResponse<String> pyBuild = postJson(http, baseUrl + "/datasheets/default/api/v1/logic/artifacts/build", Map.of(
                    "gitRepo", "code",
                    "commitHash", pyCommit,
                    "runtime", "python",
                    "loadWorkers", true));
            assertEquals(200, pyBuild.statusCode(), pyBuild.body());
            assertTrue(pyBuild.body().contains("promo_guard.py"), pyBuild.body());
            assertTrue(get(http, "http://127.0.0.1:" + pyPort + "/health").body().contains("PyPromoGuardPlugin"));

            HttpResponse<String> pyGitInvoke = postJson(http, baseUrl + "/datasheets/default/api/v1/logic/invoke/PyPromoGuardPlugin", Map.of(
                    "runtime", "python",
                    "gitRepo", "code",
                    "gitCommitHash", pyCommit,
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "name",
                    "eventType", "INSERT",
                    "newValue", "FREE-SAMPLE"));
            assertEquals(200, pyGitInvoke.statusCode(), pyGitInvoke.body());
            assertEquals("REJECTED", JsonSupport.MAPPER.readTree(pyGitInvoke.body()).get("status").asText());

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/endpoints", Map.of(
                    "endpointId", "js-badge",
                    "method", "GET",
                    "pathTemplate", "/js/badge",
                    "handlerKind", "PLUGIN",
                    "pluginName", "JsBadgePlugin",
                    "datasourceId", "inventory",
                    "runtime", "js",
                    "gitRepo", "code",
                    "gitCommitHash", jsCommit)).statusCode());

            HttpResponse<String> jsBadge = get(http, baseUrl + "/datasheets/default/endpoints/js/badge?sku=SKU-500");
            assertEquals(200, jsBadge.statusCode(), jsBadge.body());
            JsonNode jsBadgeJson = JsonSupport.MAPPER.readTree(jsBadge.body());
            assertEquals("JsBadgePlugin", jsBadgeJson.get("plugin").asText());
            assertEquals(1, jsBadgeJson.get("matches").size());
            assertEquals("Switch", jsBadgeJson.get("matches").get(0).get("name").asText());

            // 9. Register & exercise Python programmatic datasources (RO metrics + RW scratchpad)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/programmatic", Map.of(
                    "id", "py-metrics",
                    "pluginName", "PythonMetricsDatasourcePlugin",
                    "runtime", "python",
                    "readOnly", true,
                    "config", Map.of("scale", 2.0))).statusCode());
            QueryResult pyMetrics = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/programmatic/py-metrics/tables/RuntimeMetrics/rows").body(),
                    QueryResult.class);
            assertEquals(2, pyMetrics.rowCount());
            assertEquals(241.0, pyMetrics.getValue(0, "value").asDouble(), 0.01);
            assertEquals(403, postJson(http, baseUrl + "/datasheets/default/api/v1/programmatic/py-metrics/tables/RuntimeMetrics/rows",
                    Map.of("metric", "cpu", "value", 1.0, "unit", "%")).statusCode());

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/programmatic", Map.of(
                    "id", "py-notes",
                    "pluginName", "PythonScratchpadDatasourcePlugin",
                    "runtime", "python",
                    "readOnly", false)).statusCode());
            HttpResponse<String> pyInsert = postJson(http, baseUrl + "/datasheets/default/api/v1/programmatic/py-notes/tables/Scratchpad/rows",
                    Map.of("label", "Python Row 2", "score", 42));
            assertEquals(201, pyInsert.statusCode(), pyInsert.body());
            String pyRowId = JsonSupport.MAPPER.readTree(pyInsert.body()).path("row").path("id").asText();
            assertEquals(200, patchJson(http, baseUrl + "/datasheets/default/api/v1/programmatic/py-notes/tables/Scratchpad/rows/" + pyRowId,
                    Map.of("score", 99)).statusCode());
            assertEquals(200, delete(http, baseUrl + "/datasheets/default/api/v1/programmatic/py-notes/tables/Scratchpad/rows/" + pyRowId).statusCode());

            // 10. Register & exercise JS programmatic datasources (RO env + RW todos)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/programmatic", Map.of(
                    "id", "js-env",
                    "pluginName", "JsBuildInfoDatasourcePlugin",
                    "runtime", "js",
                    "readOnly", true,
                    "config", Map.of("envLabel", "polyglot-test"))).statusCode());
            QueryResult jsEnv = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/programmatic/js-env/tables/RuntimeEnv/rows").body(),
                    QueryResult.class);
            assertEquals(3, jsEnv.rowCount());
            assertEquals(403, postJson(http, baseUrl + "/datasheets/default/api/v1/programmatic/js-env/tables/RuntimeEnv/rows",
                    Map.of("key", "k", "value", "v")).statusCode());

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/programmatic", Map.of(
                    "id", "js-todos",
                    "pluginName", "JsTodoDatasourcePlugin",
                    "runtime", "js",
                    "readOnly", false)).statusCode());
            HttpResponse<String> jsInsert = postJson(http, baseUrl + "/datasheets/default/api/v1/programmatic/js-todos/tables/Todos/rows",
                    Map.of("task", "Verify JS programmatic CRUD", "done", false));
            assertEquals(201, jsInsert.statusCode(), jsInsert.body());
            String jsRowId = JsonSupport.MAPPER.readTree(jsInsert.body()).path("row").path("id").asText();
            assertEquals(200, patchJson(http, baseUrl + "/datasheets/default/api/v1/programmatic/js-todos/tables/Todos/rows/" + jsRowId,
                    Map.of("done", true)).statusCode());
            assertEquals(200, delete(http, baseUrl + "/datasheets/default/api/v1/programmatic/js-todos/tables/Todos/rows/" + jsRowId).statusCode());

            // 11. Programmatic polyglot DatasheetTypePlugins (Python SEMVER & JS HEX_COLOR)
            HttpResponse<String> pyTypeReg = postJson(http, baseUrl + "/datasheets/default/api/v1/types", Map.of(
                    "name", "SEMVER",
                    "baseType", "STRING",
                    "pluginName", "PythonSemverTypePlugin",
                    "runtime", "python",
                    "shareable", true));
            assertEquals(201, pyTypeReg.statusCode(), pyTypeReg.body());

            HttpResponse<String> jsTypeReg = postJson(http, baseUrl + "/datasheets/default/api/v1/types", Map.of(
                    "name", "HEX_COLOR",
                    "baseType", "STRING",
                    "pluginName", "JsHexColorTypePlugin",
                    "runtime", "js",
                    "shareable", true));
            assertEquals(201, jsTypeReg.statusCode(), jsTypeReg.body());

            HttpResponse<String> pyValid = postJson(http, baseUrl + "/datasheets/default/api/v1/types/SEMVER/validate", Map.of("value", "v1.2.3"));
            assertEquals(200, pyValid.statusCode(), pyValid.body());
            assertTrue(JsonSupport.MAPPER.readTree(pyValid.body()).path("valid").asBoolean());
            assertEquals("1.2.3", JsonSupport.MAPPER.readTree(pyValid.body()).path("normalizedValue").asText());

            HttpResponse<String> pyInvalid = postJson(http, baseUrl + "/datasheets/default/api/v1/types/SEMVER/validate", Map.of("value", "not-semver"));
            assertEquals(422, pyInvalid.statusCode(), pyInvalid.body());
            assertFalse(JsonSupport.MAPPER.readTree(pyInvalid.body()).path("valid").asBoolean());

            HttpResponse<String> jsValid = postJson(http, baseUrl + "/datasheets/default/api/v1/types/HEX_COLOR/validate", Map.of("value", "#abc"));
            assertEquals(200, jsValid.statusCode(), jsValid.body());
            assertTrue(JsonSupport.MAPPER.readTree(jsValid.body()).path("valid").asBoolean());
            assertEquals("#AABBCC", JsonSupport.MAPPER.readTree(jsValid.body()).path("normalizedValue").asText());

            // 12. Polyglot Code-Behind-Forms (JVM in-process, Git-compiled Java, Python worker, Node.js worker)
            HttpResponse<String> cbListRes = get(http, baseUrl + "/datasheets/default/api/v1/forms/code-behind/plugins");
            assertEquals(200, cbListRes.statusCode(), cbListRes.body());
            assertTrue(cbListRes.body().contains("InventoryFormCodeBehindPlugin"));
            assertTrue(cbListRes.body().contains("PythonInventoryFormCodeBehindPlugin"));
            assertTrue(cbListRes.body().contains("JsInventoryFormCodeBehindPlugin"));

            // 12a. JVM built-in code-behind
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "cb-jvm-form",
                    "title", "JVM Code-Behind Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "codeBehind", Map.of(
                            "enabled", true,
                            "pluginName", "InventoryFormCodeBehindPlugin",
                            "runtime", "jvm-inprocess",
                            "config", Map.of("discountPct", 20, "restockDelta", 15)),
                    "columns", java.util.List.of(Map.of("width", 1, "unit", "FR")),
                    "rows", java.util.List.of(Map.of("unit", "AUTO")),
                    "cells", java.util.List.of())).statusCode());

            HttpResponse<String> jvmDesc = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-jvm-form/code-behind/describe", Map.of());
            assertEquals(200, jvmDesc.statusCode(), jvmDesc.body());
            assertTrue(jvmDesc.body().contains("btnApplyDiscount_Click"));

            HttpResponse<String> jvmDiscount = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-jvm-form/events", Map.of(
                    "eventType", "WIDGET_CLICK",
                    "widgetId", "btnApplyDiscount",
                    "values", Map.of("price", 100.0)));
            assertEquals(200, jvmDiscount.statusCode(), jvmDiscount.body());
            assertEquals(80.0, JsonSupport.MAPPER.readTree(jvmDiscount.body()).path("setValues").path("price").asDouble(), 0.01);

            HttpResponse<String> jvmRestock = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-jvm-form/events", Map.of(
                    "eventType", "WIDGET_CLICK",
                    "widgetId", "btnRestock",
                    "primaryKey", "1",
                    "values", Map.of("id", 1, "stock", 100)));
            assertEquals(200, jvmRestock.statusCode(), jvmRestock.body());
            assertEquals(115, JsonSupport.MAPPER.readTree(jvmRestock.body()).path("setValues").path("stock").asInt());

            // 12b. Scaffold + compile Java code-behind artifact in Git
            HttpResponse<String> scaffoldRes = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-jvm-form/code-behind/scaffold", Map.of(
                    "language", "java",
                    "pluginName", "ScaffoldedFormCodeBehindPlugin",
                    "gitRepo", "code",
                    "commitToGit", true,
                    "buildArtifact", true));
            assertEquals(200, scaffoldRes.statusCode(), scaffoldRes.body());
            JsonNode scaffoldJson = JsonSupport.MAPPER.readTree(scaffoldRes.body());
            String scaffoldSha = scaffoldJson.path("gitCommitHash").asText();
            assertFalse(scaffoldSha.isBlank());
            assertTrue(scaffoldJson.path("artifact").path("pluginNames").toString().contains("ScaffoldedFormCodeBehindPlugin"));

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "cb-git-form",
                    "title", "Git Compiled Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "codeBehind", Map.of(
                            "enabled", true,
                            "pluginName", "ScaffoldedFormCodeBehindPlugin",
                            "runtime", "jvm-inprocess",
                            "gitRepo", "code",
                            "gitCommitHash", scaffoldSha),
                    "columns", java.util.List.of(Map.of("width", 1, "unit", "FR")),
                    "rows", java.util.List.of(Map.of("unit", "AUTO")),
                    "cells", java.util.List.of())).statusCode());
            HttpResponse<String> gitOpenRes = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-git-form/events", Map.of(
                    "eventType", "FORM_OPEN"));
            assertEquals(200, gitOpenRes.statusCode(), gitOpenRes.body());

            // 12c. Python worker code-behind (PythonInventoryFormCodeBehindPlugin + RestSiteContext DB mutation)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "cb-py-form",
                    "title", "Python Code-Behind Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "codeBehind", Map.of(
                            "enabled", true,
                            "pluginName", "PythonInventoryFormCodeBehindPlugin",
                            "runtime", "python",
                            "config", Map.of("restockDelta", 5)),
                    "columns", java.util.List.of(Map.of("width", 1, "unit", "FR")),
                    "rows", java.util.List.of(Map.of("unit", "AUTO")),
                    "cells", java.util.List.of())).statusCode());

            HttpResponse<String> pyDesc = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-py-form/code-behind/describe", Map.of());
            assertEquals(200, pyDesc.statusCode(), pyDesc.body());
            assertTrue(pyDesc.body().contains("btn_restock_click"));

            HttpResponse<String> pyBadPrice = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-py-form/events", Map.of(
                    "eventType", "FIELD_CHANGE",
                    "fieldName", "price",
                    "newValue", -10));
            assertEquals(200, pyBadPrice.statusCode(), pyBadPrice.body());
            JsonNode pyBadJson = JsonSupport.MAPPER.readTree(pyBadPrice.body());
            assertTrue(pyBadJson.path("cancel").asBoolean());
            assertFalse(pyBadJson.path("fieldErrors").path("price").asText().isBlank());

            HttpResponse<String> pyRestock = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-py-form/events", Map.of(
                    "eventType", "WIDGET_CLICK",
                    "widgetId", "btnRestock",
                    "primaryKey", "1",
                    "values", Map.of("id", 1, "stock", 115)));
            assertEquals(200, pyRestock.statusCode(), pyRestock.body());
            assertEquals(120, JsonSupport.MAPPER.readTree(pyRestock.body()).path("setValues").path("stock").asInt());

            HttpResponse<String> pyRejectedSave = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-py-form/records/save", Map.of(
                    "isNewRecord", false,
                    "primaryKey", "1",
                    "values", Map.of("id", 1, "price", -2)));
            assertEquals(422, pyRejectedSave.statusCode(), pyRejectedSave.body());
            assertTrue(JsonSupport.MAPPER.readTree(pyRejectedSave.body()).path("cancel").asBoolean());

            // 12d. Node.js worker code-behind (JsInventoryFormCodeBehindPlugin + RestSiteContext DB mutation)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "cb-js-form",
                    "title", "JS Code-Behind Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "codeBehind", Map.of(
                            "enabled", true,
                            "pluginName", "JsInventoryFormCodeBehindPlugin",
                            "runtime", "js",
                            "config", Map.of("discountPct", 25, "restockDelta", 7)),
                    "columns", java.util.List.of(Map.of("width", 1, "unit", "FR")),
                    "rows", java.util.List.of(Map.of("unit", "AUTO")),
                    "cells", java.util.List.of())).statusCode());

            HttpResponse<String> jsDesc = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-js-form/code-behind/describe", Map.of());
            assertEquals(200, jsDesc.statusCode(), jsDesc.body());
            assertTrue(jsDesc.body().contains("btnDiscount_Click"));

            HttpResponse<String> jsDiscount = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-js-form/events", Map.of(
                    "eventType", "WIDGET_CLICK",
                    "widgetId", "btnDiscount",
                    "values", Map.of("price", 80.0)));
            assertEquals(200, jsDiscount.statusCode(), jsDiscount.body());
            assertEquals(60.0, JsonSupport.MAPPER.readTree(jsDiscount.body()).path("setValues").path("price").asDouble(), 0.01);

            HttpResponse<String> jsRestock = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/cb-js-form/events", Map.of(
                    "eventType", "WIDGET_CLICK",
                    "widgetId", "btnRestock",
                    "primaryKey", "1",
                    "values", Map.of("id", 1, "stock", 120)));
            assertEquals(200, jsRestock.statusCode(), jsRestock.body());
            assertEquals(127, JsonSupport.MAPPER.readTree(jsRestock.body()).path("setValues").path("stock").asInt());

            QueryResult invAfter = JsonSupport.MAPPER.readValue(
                    get(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?filterColumn=id&filter=1").body(),
                    QueryResult.class);
            assertEquals(127, invAfter.getValue(0, "stock").asInt());
        } finally {
            if (pyProc != null) {
                pyProc.destroyForcibly();
            }
            if (jsProc != null) {
                jsProc.destroyForcibly();
            }
        }
    }

    private static Path resolveSiblingWorker(String folder, String filename) {
        Path direct = Path.of(folder, filename).toAbsolutePath().normalize();
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        return Path.of("..", folder, filename).toAbsolutePath().normalize();
    }

    private static boolean isCommandAvailable(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static Process startProcess(Path workDir, Map<String, String> env, Path logFile, String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir.toFile());
        pb.environment().putAll(env);
        pb.redirectErrorStream(true);
        pb.redirectOutput(logFile.toFile());
        return pb.start();
    }

    private static void waitForHealth(HttpClient http, String url) {
        long deadline = System.currentTimeMillis() + 15_000L;
        Throwable lastErr = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpResponse<String> res = http.send(
                        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() == 200) {
                    return;
                }
            } catch (Throwable t) {
                lastErr = t;
            }
            java.util.concurrent.locks.LockSupport.parkNanos(100_000_000L);
        }
        throw new AssertionError("Polyglot worker did not become healthy at " + url, lastErr);
    }

    private static int findFreePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> putJson(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> patchJson(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method("PATCH", HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient http, String url) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void pythonAndJsWorkersAcceptLegacyCellHeaders(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeTrue(isCommandAvailable("python3", "--version"), "python3 required");
        Assumptions.assumeTrue(isCommandAvailable("node", "--version"), "node required");

        Path pyWorkerScript = resolveSiblingWorker("worker-python", "worker.py");
        Path jsWorkerScript = resolveSiblingWorker("worker-js", "worker.js");
        int pyPort = findFreePort();
        int jsPort = findFreePort();
        Path pyDir = tempDir.resolve("py-legacy");
        Path jsDir = tempDir.resolve("js-legacy");
        Files.createDirectories(pyDir);
        Files.createDirectories(jsDir);

        Process pyProc = null;
        Process jsProc = null;
        SiteConfig config = new SiteConfig("legacy-hdr-site", "127.0.0.1", 0, tempDir.resolve("site"), true, null);
        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort() + "/datasheets/default";

            pyProc = startProcess(
                    pyWorkerScript.getParent(),
                    Map.of(
                            "DATASHEET_WORKER_PORT", String.valueOf(pyPort),
                            "DATASHEET_CELL_ID", "legacy-hdr-site",
                            "DATASHEET_PLUGIN_DIR", pyDir.toString()),
                    tempDir.resolve("py-legacy.log"),
                    "python3", pyWorkerScript.getFileName().toString());
            jsProc = startProcess(
                    jsWorkerScript.getParent(),
                    Map.of(
                            "DATASHEET_WORKER_PORT", String.valueOf(jsPort),
                            "DATASHEET_CELL_ID", "legacy-hdr-site",
                            "DATASHEET_PLUGIN_DIR", jsDir.toString()),
                    tempDir.resolve("js-legacy.log"),
                    "node", jsWorkerScript.getFileName().toString());

            waitForHealth(http, "http://127.0.0.1:" + pyPort + "/health");
            waitForHealth(http, "http://127.0.0.1:" + jsPort + "/health");

            String pyBody = "{\"method\":\"GET\",\"path\":\"/py/summary\",\"datasourceId\":\"inventory\",\"queryParams\":{}}";
            HttpResponse<String> pyRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + pyPort + "/endpoint/PythonInventorySummaryPlugin"))
                            .header("Content-Type", "application/json")
                            .header("X-Cell-Api-Url", baseUrl)
                            .header("X-Cell-Auth", "Bearer unused-in-noauth")
                            .POST(HttpRequest.BodyPublishers.ofString(pyBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, pyRes.statusCode(), pyRes.body());
            assertTrue(pyRes.body().contains("item_count"), pyRes.body());

            String jsBody = "{\"method\":\"GET\",\"path\":\"/js/stats\",\"datasourceId\":\"inventory\",\"queryParams\":{}}";
            HttpResponse<String> jsRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + jsPort + "/endpoint/JsCatalogStatsPlugin"))
                            .header("Content-Type", "application/json")
                            .header("X-Cell-Api-Url", baseUrl)
                            .header("X-Cell-Auth", "Bearer unused-in-noauth")
                            .POST(HttpRequest.BodyPublishers.ofString(jsBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, jsRes.statusCode(), jsRes.body());
            assertTrue(jsRes.body().contains("row_count"), jsRes.body());
        } finally {
            if (pyProc != null) pyProc.destroyForcibly();
            if (jsProc != null) jsProc.destroyForcibly();
        }
    }
}
