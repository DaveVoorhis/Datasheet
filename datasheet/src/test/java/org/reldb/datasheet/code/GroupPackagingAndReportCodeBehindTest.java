package org.reldb.datasheet.code;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.server.CellEngineServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroupPackagingAndReportCodeBehindTest {

    private static String previousDisableIdeProp;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void disableIdeLaunches() {
        previousDisableIdeProp = System.getProperty("datasheet.disable.ide.launch");
        System.setProperty("datasheet.disable.ide.launch", "true");
    }

    @AfterAll
    static void restoreIdeLaunchProperty() {
        if (previousDisableIdeProp == null) {
            System.clearProperty("datasheet.disable.ide.launch");
        } else {
            System.setProperty("datasheet.disable.ide.launch", previousDisableIdeProp);
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> sendJson(HttpClient http, String method, String url, Object body) throws Exception {
        String json = body == null ? "" : JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void persistsGroupsAcrossRestartAndExposesGroupColumnInVirtualSchemas() throws Exception {
        Path dataDir = tempDir.resolve("persist-groups");
        CellConfig cfg = new CellConfig("grp-persist-cell", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();

        try (CellEngineServer server = new CellEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            HttpResponse<String> viewResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/views", Map.of(
                    "id", "sales-summary-view",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT * FROM Inventory",
                    "group", "Sales / Invoicing"
            ));
            assertEquals(201, viewResp.statusCode(), viewResp.body());
            assertEquals("Sales/Invoicing", JsonSupport.MAPPER.readTree(viewResp.body()).path("group").asText());

            HttpResponse<String> formResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "sales-order-form",
                    "title", "Sales Order Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "group", "Sales\\Orders"
            ));
            assertEquals(201, formResp.statusCode(), formResp.body());
            assertEquals("Sales/Orders", JsonSupport.MAPPER.readTree(formResp.body()).path("form").path("group").asText());

            HttpResponse<String> rptResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/reports", Map.of(
                    "id", "ops-kpi-report",
                    "title", "Ops KPI Report",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "group", "Operations/Core"
            ));
            assertEquals(201, rptResp.statusCode(), rptResp.body());
            assertEquals("Operations/Core", JsonSupport.MAPPER.readTree(rptResp.body()).path("report").path("group").asText());

            HttpResponse<String> appResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "sales-portal-app",
                    "name", "Sales Portal",
                    "homeFormId", "sales-order-form",
                    "group", "Sales \\ Portals"
            ));
            assertEquals(201, appResp.statusCode(), appResp.body());
            assertEquals("Sales/Portals", JsonSupport.MAPPER.readTree(appResp.body()).path("application").path("group").asText());

            HttpResponse<String> updResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/updates", Map.of(
                    "id", "ops-sync-update",
                    "operation", "MERGE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "sales-summary-view",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "Inventory",
                    "group", "Operations \\ Sync"
            ));
            assertEquals(201, updResp.statusCode(), updResp.body());
            assertEquals("Operations/Sync", JsonSupport.MAPPER.readTree(updResp.body()).path("group").asText());

            HttpResponse<String> updPutResp = sendJson(http, "PUT", base + "/datasheets/default/api/v1/updates/ops-sync-update", Map.of(
                    "group", "Operations / Pipelines"
            ));
            assertEquals(200, updPutResp.statusCode(), updPutResp.body());
            assertEquals("Operations/Pipelines", JsonSupport.MAPPER.readTree(updPutResp.body()).path("group").asText());

            // Check virtual schemas expose 'group'
            JsonNode formsSchema = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/forms/tables/Forms/schema").body());
            assertTrue(hasColumn(formsSchema, "group"), "forms.Forms schema must include group column");
            JsonNode reportsSchema = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/reports/tables/Reports/schema").body());
            assertTrue(hasColumn(reportsSchema, "group"), "reports.Reports schema must include group column");
            assertTrue(hasColumn(reportsSchema, "codeBehind"), "reports.Reports schema must include codeBehind column");
            JsonNode appsSchema = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/applications/tables/Applications/schema").body());
            assertTrue(hasColumn(appsSchema, "group"), "applications.Applications schema must include group column");

            JsonNode formRows = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/forms/tables/Forms/rows").body());
            assertEquals("Sales/Orders", findRowGroupById(formRows, "sales-order-form"));
            JsonNode reportRows = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/reports/tables/Reports/rows").body());
            assertEquals("Operations/Core", findRowGroupById(reportRows, "ops-kpi-report"));
            JsonNode appRows = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/applications/tables/Applications/rows").body());
            assertEquals("Sales/Portals", findRowGroupById(appRows, "sales-portal-app"));
        }

        // Restart and verify persistence
        try (CellEngineServer restarted = new CellEngineServer(cfg)) {
            restarted.start();
            String base = "http://127.0.0.1:" + restarted.getActualPort();
            JsonNode view = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/views/sales-summary-view").body());
            assertEquals("Sales/Invoicing", view.path("group").asText());
            JsonNode form = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/forms/sales-order-form").body());
            assertEquals("Sales/Orders", form.path("group").asText());
            JsonNode report = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/reports/ops-kpi-report").body());
            assertEquals("Operations/Core", report.path("group").asText());
            JsonNode app = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/applications/sales-portal-app").body());
            assertEquals("Sales/Portals", app.path("group").asText());
            JsonNode upd = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/updates/ops-sync-update").body());
            assertEquals("Operations/Pipelines", upd.path("group").asText());
        }
    }

    @Test
    void scaffoldsAndRepackagesFormAndReportAcrossLanguagesAndGuardsSharedPlugins() throws Exception {
        Path dataDir = tempDir.resolve("repackage-cell");
        CellConfig cfg = new CellConfig("grp-repack-cell", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();

        try (CellEngineServer server = new CellEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            Path codeDir = server.getCodeWorkspaceManager().getActiveCodeDir();

            // Create ungrouped form & report
            assertEquals(201, sendJson(http, "POST", base + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "invoice-form",
                    "title", "Invoice Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory"
            )).statusCode());
            assertEquals(201, sendJson(http, "POST", base + "/datasheets/default/api/v1/reports", Map.of(
                    "id", "ops-report",
                    "title", "Ops Report",
                    "datasourceId", "inventory",
                    "tableName", "Inventory"
            )).statusCode());

            // 1. Scaffold Java FORM (ungrouped) -> verify root forms/ path
            HttpResponse<String> formScaff = sendJson(http, "POST", base + "/datasheets/default/api/v1/code/scaffold", Map.of(
                    "kind", "FORM",
                    "language", "java",
                    "pluginName", "InvoiceFormPlugin",
                    "target", Map.of("formId", "invoice-form"),
                    "withTest", true,
                    "bind", true
            ));
            assertEquals(201, formScaff.statusCode(), formScaff.body());
            String formRootRel = "java/src/main/java/org/reldb/datasheet/workspace/forms/InvoiceFormPlugin.java";
            String formRootTestRel = "java/src/test/java/org/reldb/datasheet/workspace/forms/InvoiceFormPluginTest.java";
            assertTrue(Files.isRegularFile(codeDir.resolve(formRootRel)));
            assertTrue(Files.isRegularFile(codeDir.resolve(formRootTestRel)));

            // Add a consumer Java file referencing InvoiceFormPlugin to verify import rewrite
            Path consumerFile = codeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/hooks/InvoiceRefHook.java");
            Files.writeString(consumerFile, """
                    package org.reldb.datasheet.workspace.hooks;

                    import org.reldb.datasheet.sdk.ActionResponse;
                    import org.reldb.datasheet.sdk.CellContext;
                    import org.reldb.datasheet.sdk.CellPlugin;
                    import org.reldb.datasheet.sdk.TriggerEvent;
                    import org.reldb.datasheet.workspace.forms.InvoiceFormPlugin;

                    public class InvoiceRefHook implements CellPlugin {
                        private final Class<?> ref = InvoiceFormPlugin.class;
                        @Override public String getName() { return "InvoiceRefHook"; }
                        @Override public void onAttach(CellContext context) {}
                        @Override public ActionResponse handleTrigger(TriggerEvent event) { return ActionResponse.approve(); }
                    }
                    """, StandardCharsets.UTF_8);

            // Repackage FORM: null -> Sales/Invoicing
            JsonNode formJson = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/forms/invoice-form").body());
            ((ObjectNode) formJson).put("group", "Sales/Invoicing");
            HttpResponse<String> move1 = sendJson(http, "PUT", base + "/datasheets/default/api/v1/forms/invoice-form", formJson);
            assertEquals(200, move1.statusCode(), move1.body());
            String salesRel = "java/src/main/java/org/reldb/datasheet/workspace/forms/sales/invoicing/InvoiceFormPlugin.java";
            String salesTestRel = "java/src/test/java/org/reldb/datasheet/workspace/forms/sales/invoicing/InvoiceFormPluginTest.java";
            assertEquals(salesRel, JsonSupport.MAPPER.readTree(move1.body()).path("form").path("codeBehind").path("sourcePath").asText());
            assertFalse(Files.exists(codeDir.resolve(formRootRel)));
            assertFalse(Files.exists(codeDir.resolve(formRootTestRel)));
            assertTrue(Files.isRegularFile(codeDir.resolve(salesRel)));
            assertTrue(Files.isRegularFile(codeDir.resolve(salesTestRel)));
            assertTrue(Files.readString(codeDir.resolve(salesRel)).contains("package org.reldb.datasheet.workspace.forms.sales.invoicing;"));
            assertTrue(Files.readString(codeDir.resolve(salesTestRel)).contains("package org.reldb.datasheet.workspace.forms.sales.invoicing;"));
            assertTrue(Files.readString(consumerFile).contains("import org.reldb.datasheet.workspace.forms.sales.invoicing.InvoiceFormPlugin;"));

            // Verify live compilation/reload and descriptor group in /api/v1/code/workspace
            JsonNode ws1 = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/code/workspace").body());
            JsonNode invoiceComp = findArrayObjByField(ws1.path("components"), "pluginName", "InvoiceFormPlugin");
            assertNotNull(invoiceComp);
            assertEquals("Sales/Invoicing", invoiceComp.path("group").asText());
            assertEquals(salesRel, invoiceComp.path("relativePath").asText());
            HttpResponse<String> invokeAfterMove1 = sendJson(http, "POST", base + "/datasheets/default/api/v1/forms/invoice-form/events", Map.of(
                    "eventType", "DESCRIBE"
            ));
            assertEquals(200, invokeAfterMove1.statusCode(), invokeAfterMove1.body());

            // Repackage FORM: Sales/Invoicing -> Operations/Core (old intermediate dirs pruned)
            JsonNode formJson2 = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/forms/invoice-form").body());
            ((ObjectNode) formJson2).put("group", "Operations/Core");
            HttpResponse<String> move2 = sendJson(http, "PUT", base + "/datasheets/default/api/v1/forms/invoice-form", formJson2);
            assertEquals(200, move2.statusCode(), move2.body());
            String opsRel = "java/src/main/java/org/reldb/datasheet/workspace/forms/operations/core/InvoiceFormPlugin.java";
            assertEquals(opsRel, JsonSupport.MAPPER.readTree(move2.body()).path("form").path("codeBehind").path("sourcePath").asText());
            assertFalse(Files.exists(codeDir.resolve(salesRel)));
            assertFalse(Files.exists(codeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/forms/sales")));
            assertTrue(Files.isRegularFile(codeDir.resolve(opsRel)));
            assertTrue(Files.readString(codeDir.resolve(opsRel)).contains("package org.reldb.datasheet.workspace.forms.operations.core;"));
            assertTrue(Files.readString(consumerFile).contains("import org.reldb.datasheet.workspace.forms.operations.core.InvoiceFormPlugin;"));

            // Repackage FORM: Operations/Core -> null (back to root forms/, empty ops dir pruned, root forms/ preserved)
            JsonNode formJson3 = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/forms/invoice-form").body());
            ((ObjectNode) formJson3).putNull("group");
            HttpResponse<String> move3 = sendJson(http, "PUT", base + "/datasheets/default/api/v1/forms/invoice-form", formJson3);
            assertEquals(200, move3.statusCode(), move3.body());
            assertEquals(formRootRel, JsonSupport.MAPPER.readTree(move3.body()).path("form").path("codeBehind").path("sourcePath").asText());
            assertTrue(Files.isRegularFile(codeDir.resolve(formRootRel)));
            assertTrue(Files.isDirectory(codeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/forms")));
            assertFalse(Files.exists(codeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/forms/operations")));
            assertTrue(Files.readString(consumerFile).contains("import org.reldb.datasheet.workspace.forms.InvoiceFormPlugin;"));

            // Shared-plugin safety guard: second form binds InvoiceFormPlugin in a different group -> must NOT move shared file
            assertEquals(201, sendJson(http, "POST", base + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "invoice-form-shared",
                    "title", "Invoice Form Shared",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "codeBehind", Map.of(
                            "enabled", true,
                            "pluginName", "InvoiceFormPlugin",
                            "runtime", "jvm-inprocess",
                            "sourcePath", formRootRel
                    )
            )).statusCode());
            JsonNode formTryMove = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/forms/invoice-form").body());
            ((ObjectNode) formTryMove).put("group", "SharedGuard");
            HttpResponse<String> guardedResp = sendJson(http, "PUT", base + "/datasheets/default/api/v1/forms/invoice-form", formTryMove);
            assertEquals(200, guardedResp.statusCode(), guardedResp.body());
            assertTrue(Files.isRegularFile(codeDir.resolve(formRootRel)), "Shared plugin must remain at original path");
            assertEquals(formRootRel, JsonSupport.MAPPER.readTree(guardedResp.body()).path("form").path("codeBehind").path("sourcePath").asText());

            // 2. Python REPORT scaffold & repackage (verifies test import rewrite)
            assertEquals(201, sendJson(http, "POST", base + "/datasheets/default/api/v1/reports", Map.of(
                    "id", "py-rpt",
                    "title", "Python Report",
                    "group", "Sales/Invoicing",
                    "datasourceId", "inventory",
                    "tableName", "Inventory"
            )).statusCode());
            HttpResponse<String> pyScaff = sendJson(http, "POST", base + "/datasheets/default/api/v1/code/scaffold", Map.of(
                    "kind", "REPORT",
                    "language", "python",
                    "pluginName", "PySalesReport",
                    "target", Map.of("reportId", "py-rpt"),
                    "withTest", true,
                    "bind", true
            ));
            assertEquals(201, pyScaff.statusCode(), pyScaff.body());
            String pyOldRel = "python/reports/sales/invoicing/py_sales_report.py";
            Path pyTest = codeDir.resolve("python/tests/test_py_sales_report.py");
            assertTrue(Files.isRegularFile(codeDir.resolve(pyOldRel)));
            assertTrue(Files.readString(pyTest).contains("from reports.sales.invoicing.py_sales_report import PySalesReport"));

            HttpResponse<String> pyMove = sendJson(http, "PUT", base + "/datasheets/default/api/v1/reports/py-rpt", Map.of("group", "Finance/Audit"));
            assertEquals(200, pyMove.statusCode(), pyMove.body());
            String pyNewRel = "python/reports/finance/audit/py_sales_report.py";
            assertEquals(pyNewRel, JsonSupport.MAPPER.readTree(pyMove.body()).path("report").path("codeBehind").path("sourcePath").asText());
            assertFalse(Files.exists(codeDir.resolve(pyOldRel)));
            assertFalse(Files.exists(codeDir.resolve("python/reports/sales")));
            assertTrue(Files.isRegularFile(codeDir.resolve(pyNewRel)));
            assertTrue(Files.readString(pyTest).contains("from reports.finance.audit.py_sales_report import PySalesReport"));

            // 3. JS REPORT scaffold & repackage (verifies test require rewrite)
            assertEquals(201, sendJson(http, "POST", base + "/datasheets/default/api/v1/reports", Map.of(
                    "id", "js-rpt",
                    "title", "JS Report",
                    "group", "Analytics/Weekly",
                    "datasourceId", "inventory",
                    "tableName", "Inventory"
            )).statusCode());
            HttpResponse<String> jsScaff = sendJson(http, "POST", base + "/datasheets/default/api/v1/code/scaffold", Map.of(
                    "kind", "REPORT",
                    "language", "js",
                    "pluginName", "JsWeeklyReport",
                    "target", Map.of("reportId", "js-rpt"),
                    "withTest", true,
                    "bind", true
            ));
            assertEquals(201, jsScaff.statusCode(), jsScaff.body());
            String jsOldRel = "js/reports/analytics/weekly/js-weekly-report.js";
            Path jsTest = codeDir.resolve("js/tests/js-weekly-report.test.js");
            assertTrue(Files.isRegularFile(codeDir.resolve(jsOldRel)));
            assertTrue(Files.readString(jsTest).contains("../reports/analytics/weekly/js-weekly-report.js"));

            HttpResponse<String> jsMove = sendJson(http, "PUT", base + "/datasheets/default/api/v1/reports/js-rpt", Map.of("group", "Exec/Board"));
            assertEquals(200, jsMove.statusCode(), jsMove.body());
            String jsNewRel = "js/reports/exec/board/js-weekly-report.js";
            assertEquals(jsNewRel, JsonSupport.MAPPER.readTree(jsMove.body()).path("report").path("codeBehind").path("sourcePath").asText());
            assertFalse(Files.exists(codeDir.resolve(jsOldRel)));
            assertFalse(Files.exists(codeDir.resolve("js/reports/analytics")));
            assertTrue(Files.isRegularFile(codeDir.resolve(jsNewRel)));
            assertTrue(Files.readString(jsTest).contains("../reports/exec/board/js-weekly-report.js"));

            // Also verify /api/v1/reports/code-behind/plugins lists both live report plugins with group
            JsonNode plugins = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/reports/code-behind/plugins").body()).path("plugins");
            assertNotNull(findArrayObjByField(plugins, "pluginName", "PySalesReport"));
            assertEquals("Finance/Audit", findArrayObjByField(plugins, "pluginName", "PySalesReport").path("group").asText());
            assertEquals("Exec/Board", findArrayObjByField(plugins, "pluginName", "JsWeeklyReport").path("group").asText());
        }
    }

    @Test
    void executesJavaReportCodeBehindHooksRestEndpointsAndCancelGuard() throws Exception {
        Path dataDir = tempDir.resolve("report-cb-cell");
        CellConfig cfg = new CellConfig("rpt-cb-cell", "127.0.0.1", 0, dataDir, true, null);
        HttpClient http = HttpClient.newHttpClient();

        try (CellEngineServer server = new CellEngineServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            Path codeDir = server.getCodeWorkspaceManager().getActiveCodeDir();

            // Create report grouped under Finance/Quarterly
            assertEquals(201, sendJson(http, "POST", base + "/datasheets/default/api/v1/reports", Map.of(
                    "id", "quarterly-inv",
                    "title", "Original Title",
                    "subtitle", "Original Subtitle",
                    "group", "Finance/Quarterly",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "summaryBar", Map.of(
                            "enabled", true,
                            "label", "Original Totals",
                            "position", "BOTTOM",
                            "showRowCount", true,
                            "metrics", List.of()
                    )
            )).statusCode());

            // Scaffold via /api/v1/reports/:id/code-behind/scaffold
            HttpResponse<String> scaffResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/reports/quarterly-inv/code-behind/scaffold", Map.of(
                    "language", "java",
                    "pluginName", "QuarterlyInvPlugin"
            ));
            assertEquals(200, scaffResp.statusCode(), scaffResp.body());
            String relPath = JsonSupport.MAPPER.readTree(scaffResp.body()).path("filePath").asText();
            assertEquals("java/src/main/java/org/reldb/datasheet/workspace/reports/finance/quarterly/QuarterlyInvPlugin.java", relPath);

            // Replace with active hook logic
            String pluginSource = """
                    package org.reldb.datasheet.workspace.reports.finance.quarterly;

                    import org.reldb.datasheet.sdk.CellContext;
                    import org.reldb.datasheet.sdk.ReportCodeBehindPlugin;
                    import org.reldb.datasheet.sdk.ReportEventRequest;
                    import org.reldb.datasheet.sdk.ReportEventResponse;

                    import java.util.ArrayList;
                    import java.util.LinkedHashMap;
                    import java.util.List;
                    import java.util.Map;

                    public class QuarterlyInvPlugin implements ReportCodeBehindPlugin {
                        @Override public String getName() { return "QuarterlyInvPlugin"; }
                        @Override public String getDescription() { return "Quarterly hook plugin"; }
                        @Override public void onAttach(CellContext context) {}

                        @Override
                        public ReportEventResponse onBeforeExecute(ReportEventRequest req) {
                            if ("true".equalsIgnoreCase(req.getViewParams().get("cancel"))) {
                                return ReportEventResponse.cancel("Blocked by policy");
                            }
                            return ReportEventResponse.builder()
                                    .statusCode(200)
                                    .titleOverride("Hooked Title")
                                    .subtitleOverride("Hooked Subtitle")
                                    .setViewParams(Map.of("hookParam", "applied"))
                                    .build();
                        }

                        @Override
                        public ReportEventResponse onTransformRows(ReportEventRequest req) {
                            List<Map<String, Object>> out = new ArrayList<>();
                            for (Map<String, Object> r : req.getRows()) {
                                Map<String, Object> copy = new LinkedHashMap<>(r);
                                copy.put("codeBehindTag", "TRANSFORMED");
                                out.add(copy);
                                if (out.size() == 2) break;
                            }
                            return ReportEventResponse.withRows(out);
                        }

                        @Override
                        public ReportEventResponse onAfterEvaluate(ReportEventRequest req) {
                            return ReportEventResponse.builder()
                                    .statusCode(200)
                                    .headerOverrides(Map.of("leftText", "HDR-LEFT"))
                                    .footerOverrides(Map.of("rightText", "FTR-RIGHT"))
                                    .summaryBarLabelOverride("Hooked Totals")
                                    .build();
                        }
                    }
                    """;
            Files.writeString(codeDir.resolve(relPath), pluginSource, StandardCharsets.UTF_8);
            HttpResponse<String> buildResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/code/build", Map.of("language", "java"));
            assertEquals(200, buildResp.statusCode(), buildResp.body());
            JsonNode buildJson = JsonSupport.MAPPER.readTree(buildResp.body());
            JsonNode javaProj = findArrayObjByField(buildJson.path("projects"), "language", "java");
            assertNotNull(javaProj, buildResp.body());
            assertEquals("OK", javaProj.path("status").asText(), buildResp.body());

            // Bind plugin to report
            Map<String, Object> cb = new LinkedHashMap<>();
            cb.put("enabled", true);
            cb.put("pluginName", "QuarterlyInvPlugin");
            cb.put("runtime", "jvm-inprocess");
            cb.put("sourcePath", relPath);
            assertEquals(200, sendJson(http, "PUT", base + "/datasheets/default/api/v1/reports/quarterly-inv", Map.of("codeBehind", cb)).statusCode());

            // List & describe & direct event dispatch
            JsonNode plugins = JsonSupport.MAPPER.readTree(get(http, base + "/datasheets/default/api/v1/reports/code-behind/plugins").body()).path("plugins");
            JsonNode entry = findArrayObjByField(plugins, "pluginName", "QuarterlyInvPlugin");
            assertNotNull(entry);
            assertEquals("Finance/Quarterly", entry.path("group").asText());

            HttpResponse<String> describeResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/reports/quarterly-inv/code-behind/describe", Map.of());
            assertEquals(200, describeResp.statusCode(), describeResp.body());
            assertEquals("Quarterly hook plugin", JsonSupport.MAPPER.readTree(describeResp.body()).path("description").asText());

            HttpResponse<String> eventResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/reports/quarterly-inv/events", Map.of(
                    "eventType", "BEFORE_EXECUTE"
            ));
            assertEquals(200, eventResp.statusCode(), eventResp.body());
            assertEquals("Hooked Title", JsonSupport.MAPPER.readTree(eventResp.body()).path("titleOverride").asText());

            // Preview executes BEFORE_EXECUTE, TRANSFORM_ROWS, and AFTER_EVALUATE
            HttpResponse<String> previewResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/reports/quarterly-inv/preview", Map.of());
            assertEquals(200, previewResp.statusCode(), previewResp.body());
            JsonNode ev = JsonSupport.MAPPER.readTree(previewResp.body());
            assertEquals("Hooked Title", ev.path("report").path("title").asText());
            assertEquals("Hooked Subtitle", ev.path("report").path("subtitle").asText());
            assertEquals("applied", ev.path("resolvedViewParameters").path("hookParam").asText());
            assertEquals(2, ev.path("totalRowCount").asInt());
            assertEquals("TRANSFORMED", ev.path("flatRows").get(0).path("codeBehindTag").asText());
            assertEquals("HDR-LEFT", ev.path("resolvedHeader").path("leftText").asText());
            assertEquals("FTR-RIGHT", ev.path("resolvedFooter").path("rightText").asText());
            assertEquals("Hooked Totals", ev.path("summaryBar").path("label").asText());

            // Cancel flag aborts execution
            HttpResponse<String> cancelResp = sendJson(http, "POST", base + "/datasheets/default/api/v1/reports/quarterly-inv/preview", Map.of(
                    "viewParams", Map.of("cancel", "true")
            ));
            assertTrue(cancelResp.statusCode() >= 400, "Expected cancel to fail report preview: " + cancelResp.body());
            assertTrue(cancelResp.body().contains("Blocked by policy"), cancelResp.body());
        }
    }

    private static boolean hasColumn(JsonNode schemaJson, String columnName) {
        for (JsonNode col : schemaJson.path("columns")) {
            if (columnName.equals(col.path("name").asText())) {
                return true;
            }
        }
        return false;
    }

    private static String findRowGroupById(JsonNode rowsJson, String id) {
        for (JsonNode row : rowsJson.path("rows")) {
            if (id.equals(row.path("id").asText())) {
                return row.path("group").asText();
            }
        }
        return null;
    }

    private static JsonNode findArrayObjByField(JsonNode array, String field, String expected) {
        if (array != null && array.isArray()) {
            for (JsonNode node : array) {
                if (expected.equals(node.path(field).asText())) {
                    return node;
                }
            }
        }
        return null;
    }
}
