package org.reldb.datasheet.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.server.SeedDataInitializer;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.store.DatasheetManifest;
import org.reldb.datasheet.form.FormCatalog;
import org.reldb.datasheet.form.FormCell;
import org.reldb.datasheet.form.FormColumn;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormRow;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.form.FormWidget;
import org.reldb.datasheet.form.FormWidgetType;
import org.reldb.datasheet.form.SubformRef;
import org.reldb.datasheet.provider.ApplicationGridDataProvider;
import org.reldb.datasheet.report.ReportCatalog;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplicationModelAndDatasourceTest {

    @Test
    void validatesApplicationDefinitionAndNormalizesFields() {
        assertThrows(IllegalArgumentException.class, () ->
                new ApplicationDefinition("  ", "Blank", null, null, "home", List.of(), true, false, null));
        assertThrows(IllegalArgumentException.class, () ->
                new ApplicationDefinition("bad/id", "Bad", null, null, "home", List.of(), true, false, null));
        assertThrows(IllegalArgumentException.class, () ->
                new ApplicationDefinition("valid-id", "No Home", null, null, "   ", List.of(), true, false, null));

        ApplicationDefinition app = new ApplicationDefinition(
                "app:sales-console",
                null,
                "  Customer order entry ",
                null,
                "form:order-home",
                List.of("form:reports-view", "quotes-form", "REPORTS-VIEW"),
                null,
                null,
                null);

        assertEquals("sales-console", app.id());
        assertEquals("sales-console", app.name());
        assertEquals("Customer order entry", app.description());
        assertEquals("1.0.0", app.version());
        assertEquals("order-home", app.homeFormId());
        assertEquals("app:sales-console", app.fullDatasourceId());
        assertTrue(app.isShowNavigation());
        assertFalse(app.isReadOnly());
        assertEquals(List.of("order-home", "reports-view", "quotes-form"), app.effectiveNavigableFormIds());
        assertTrue(app.effectiveNavigableReportIds().isEmpty());

        ApplicationDefinition appWithReports = new ApplicationDefinition(
                "ops-with-reports",
                "Ops With Reports",
                null,
                "1.0.0",
                "order-home",
                List.of("order-home"),
                List.of("report:exec-summary", "budget-rpt", "EXEC-SUMMARY"),
                true,
                false,
                Map.of(),
                null,
                null,
                null,
                List.of(),
                null,
                null);
        assertEquals(List.of("exec-summary", "budget-rpt"), appWithReports.reportIds());
        assertEquals(List.of("exec-summary", "budget-rpt"), appWithReports.effectiveNavigableReportIds());
    }

    @Test
    void resolvesTransitiveFormsAndMaintainsFormReferentialIntegrity() {
        FormCatalog formCatalog = new FormCatalog();
        FormService formService = new FormService(formCatalog);
        ApplicationCatalog appCatalog = new ApplicationCatalog();
        ReportCatalog reportCatalog = new ReportCatalog();
        ReportService reportService = new ReportService("test-site", reportCatalog);
        ApplicationService appService = new ApplicationService("test-site", appCatalog, formCatalog, reportCatalog);

        formService.setOnFormRenamed(appService::renameFormReferences);
        formService.setBeforeFormDelete(appService::handleFormDeletion);
        reportService.setOnReportRenamed(appService::renameReportReferences);
        reportService.setOnReportDeleted(appService::handleReportDeletion);

        // Leaf subform + button-navigable target + unbound form outside nav list
        formService.saveForm(new FormDefinition(
                "order-lines", "Lines", null, "inv", "OrderLines", false,
                List.of(FormColumn.fr(1), FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(
                        FormCell.widget(0, 0, FormWidget.textInput("sku", "SKU")),
                        FormCell.widget(0, 1, FormWidget.runUpdateButton("Line Sync", "updates/subform-sync"))),
                Map.of()));

        formService.saveForm(new FormDefinition(
                "customer-popup", "Customer", null, "views", "CustomerSummary", false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.textInput("name", "Customer"))), Map.of()));

        formService.saveForm(new FormDefinition(
                "order-home", "Orders", null, "inv", "Orders", false,
                List.of(FormColumn.fr(1), FormColumn.fr(1), FormColumn.fr(1), FormColumn.fr(1)), List.of(FormRow.auto(), FormRow.auto()),
                List.of(
                        FormCell.subform(0, 0, SubformRef.of("order-lines", Map.of("id", "order_id"))),
                        FormCell.widget(0, 1, new FormWidget(FormWidgetType.BUTTON, null, "Open Customer", null, null, null,
                                false, false, false, true, null, List.of(), null, null,
                                Map.of("action", "OPEN_FORM", "targetFormId", "customer-popup"), null)),
                        FormCell.widget(1, 0, new FormWidget(FormWidgetType.BUTTON, null, "Direct URI", null, null, null,
                                false, false, false, true, null, List.of(), null, null,
                                Map.of("action", "OPEN_URI", "targetUri", "ds://test-site/datasheets/default/forms/extra-audit"), null)),
                        FormCell.widget(1, 1, new FormWidget(FormWidgetType.BUTTON, null, "Open Summary Report", null, null, null,
                                false, false, false, true, null, List.of(), null, null,
                                Map.of("action", "OPEN_URI", "targetUri", "ds://test-site/datasheets/default/reports/linked-summary"), null)),
                        FormCell.widget(1, 2, FormWidget.runUpdateButton("Run Home Sync", "home-sync")),
                        FormCell.widget(1, 3, new FormWidget(FormWidgetType.BUTTON, null, "Dynamic Sync", null, null, null,
                                false, false, false, true, null, List.of(), null, null,
                                Map.of("action", "RUN_UPDATE", "updateId", "sync-{{region}}"), null))
                ), Map.of()));

        reportService.saveReport(new ReportDefinition(
                "exec-summary", "Exec Summary", null, null, "views", "ExecSummaryView",
                null, null, null, null, null,
                List.of(), List.of(), List.of(), List.of(), null, Map.of(), null, null));
        reportService.saveReport(new ReportDefinition(
                "linked-summary", "Linked Summary", null, null, "inv", "Orders",
                null, null, null, null, null,
                List.of(), List.of(), List.of(), List.of(), null, Map.of(), null, null));

        formService.saveForm(new FormDefinition(
                "extra-audit", "Audit", null, null, null, true,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.label("Audit Log"))), Map.of()));

        formService.saveForm(new FormDefinition(
                "settings-form", "Settings", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.label("Settings"))), Map.of()));

        ApplicationDefinition saved = appService.saveApplication(new ApplicationDefinition(
                "ops-app", "Operations", "Ops portal", "2.0.0",
                "order-home", List.of("order-home", "settings-form"), List.of("exec-summary"),
                true, false, Map.of("theme", "slate"), null, null, null, List.of(), null, null));

        // Transitive resolution finds home + nav + subform + OPEN_FORM + OPEN_URI (form & report) + referencing views
        ApplicationService.ResolvedApplicationForms resolved = appService.resolveApplicationForms(saved);
        assertEquals(List.of("order-home", "settings-form"), resolved.navigableFormIds());
        assertEquals(
                List.of("order-home", "settings-form", "order-lines", "customer-popup", "extra-audit"),
                resolved.includedFormIds());
        assertEquals(List.of("exec-summary"), resolved.navigableReportIds());
        assertEquals(List.of("exec-summary", "linked-summary"), resolved.allowedReportIds());
        assertEquals(java.util.Set.of("home-sync", "subform-sync"), resolved.referencedUpdateIds());
        assertTrue(resolved.referencedViewNames().contains("CustomerSummary"));
        assertTrue(resolved.referencedViewNames().contains("ExecSummaryView"));

        // Unknown home/nav forms and unknown reports are rejected
        assertThrows(IllegalArgumentException.class, () -> appService.saveApplication(new ApplicationDefinition(
                "bad-app", "Bad", null, "1.0.0", "missing-form", List.of(), true, false, Map.of())));
        assertThrows(IllegalArgumentException.class, () -> appService.saveApplication(new ApplicationDefinition(
                "bad-rpt-app", "BadRpt", null, "1.0.0", "order-home", List.of(), List.of("missing-report"),
                true, false, Map.of(), null, null, null, List.of(), null, null)));

        // Renaming & deleting report cascades onto application.reportIds()
        reportService.renameReport("exec-summary", "exec-summary-v2");
        assertEquals(List.of("exec-summary-v2"), appService.getApplication("ops-app").reportIds());
        assertTrue(reportService.deleteReport("exec-summary-v2"));
        assertTrue(appService.getApplication("ops-app").reportIds().isEmpty());

        // Deleting a form that is homeFormId of an app is blocked unless force=true
        assertThrows(IllegalStateException.class, () -> formService.deleteForm("order-home"));

        // Renaming homeFormId updates application references
        formService.renameForm("order-home", "orders-main");
        ApplicationDefinition afterRename = appService.getApplication("ops-app");
        assertEquals("orders-main", afterRename.homeFormId());
        assertEquals(List.of("orders-main", "settings-form"), afterRename.formIds());

        // Non-force delete removes secondary navigable form from formIds
        assertTrue(formService.deleteForm("settings-form", false));
        ApplicationDefinition afterSecDelete = appService.getApplication("ops-app");
        assertEquals(List.of("orders-main"), afterSecDelete.formIds());

        // Force delete throws on removing homeFormId without replacing it or removes app? Verify behavior!
        // Note: handleFormDeletion blocks non-force deletion of homeFormId, and force=true removes it cleanly
        assertTrue(formService.deleteForm("orders-main", true));
    }

    @Test
    void exposesApplicationsAndPerAppVirtualDatasourcesWithCrudSortFilterPagination() {
        FormCatalog formCatalog = new FormCatalog();
        FormService formService = new FormService(formCatalog);
        formService.saveForm(new FormDefinition(
                "f-alpha", "Alpha", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()), List.of(), Map.of()));
        formService.saveForm(new FormDefinition(
                "f-beta", "Beta", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()), List.of(), Map.of()));
        formService.saveForm(new FormDefinition(
                "f-gamma", "Gamma", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()), List.of(), Map.of()));

        ReportCatalog reportCatalog = new ReportCatalog();
        ReportService reportService = new ReportService("ds-cell", reportCatalog);
        reportService.saveReport(new ReportDefinition(
                "r-one", "Report One", null, null, "db", "Orders",
                null, null, null, null, null,
                List.of(), List.of(), List.of(), List.of(), null, Map.of(), null, null));
        reportService.saveReport(new ReportDefinition(
                "r-two", "Report Two", null, null, "db", "Orders",
                null, null, null, null, null,
                List.of(), List.of(), List.of(), List.of(), null, Map.of(), null, null));

        ApplicationCatalog catalog = new ApplicationCatalog();
        ApplicationService service = new ApplicationService("ds-cell", catalog, formCatalog, reportCatalog);
        ApplicationGridDataProvider provider = new ApplicationGridDataProvider(service);

        assertEquals("APPLICATION", provider.sourceKind());
        assertTrue(provider.supportsDatasource("applications"));

        // Insert via applications / Applications
        Map<String, Object> insertedA = provider.insertRow("applications", "Applications", Map.of(
                "id", "app-alpha",
                "name", "Alpha App",
                "version", "1.2.0",
                "homeFormId", "f-alpha",
                "formIds", List.of("f-alpha", "f-beta"),
                "reportIds", List.of("r-one"),
                "showNavigation", true,
                "readOnly", false), null);
        assertEquals("app-alpha", insertedA.get("id"));

        provider.insertRow("applications", "Applications", Map.of(
                "id", "app-zeta",
                "name", "Zeta App",
                "version", "2.0.0",
                "homeFormId", "f-gamma",
                "readOnly", true), null);

        assertTrue(provider.supportsDatasource("app:app-alpha"));
        assertEquals(List.of("Applications", "Application_Forms", "Application_Reports", "Application_Releases"),
                provider.listTables("applications"));
        assertEquals(List.of("Application", "Forms", "Reports", "Releases"), provider.listTables("app:app-alpha"));

        TableMetadata appSchema = provider.inspectTable("applications", "Applications");
        assertEquals(List.of("id"), appSchema.primaryKeyColumns());
        List<String> appColumns = appSchema.columns().stream().map(ColumnMetadata::name).toList();
        assertTrue(appColumns.contains("reportIds"));
        assertTrue(appColumns.contains("icon"));
        assertTrue(appColumns.contains("iconUrl"));
        assertTrue(appColumns.contains("versionBumpMode"));
        assertTrue(appColumns.contains("lastReleasedVersion"));
        assertTrue(appColumns.contains("releaseCount"));

        // Filter & sort on applications / Applications
        QueryResult filtered = provider.listRows(
                "applications", "Applications", Map.of(), 10, 0, null, "id", "DESC", "Zeta", null, true);
        assertEquals(1, filtered.getRows().size());
        assertEquals("app-zeta", filtered.getRows().getFirst().get("id"));

        // Cursor pagination (page size 1)
        QueryResult p1 = provider.listRows("applications", "Applications", Map.of(), 1, 0, null, "id", "ASC", null, null, true);
        assertEquals(1, p1.getRows().size());
        assertTrue(p1.getPageInfo().hasMore());
        assertNotNull(p1.getPageInfo().nextCursor());
        QueryResult p2 = provider.listRows("applications", "Applications", Map.of(), 1, 0,
                p1.getPageInfo().nextCursor(), "id", "ASC", null, null, true);
        assertEquals(1, p2.getRows().size());
        assertEquals("app-zeta", p2.getRows().getFirst().get("id"));

        // Add/update form via per-app Forms table and promote home form
        provider.insertRow("app:app-alpha", "Forms", Map.of("formId", "f-gamma"), null);
        assertEquals(3, service.getApplication("app-alpha").effectiveNavigableFormIds().size());

        provider.updateRow("app:app-alpha", "Forms", "f-gamma", Map.of("isHome", true), null, null);
        assertEquals("f-gamma", service.getApplication("app-alpha").homeFormId());

        // Update via per-app Application table
        provider.updateRow("app:app-alpha", "Application", "app-alpha", Map.of("readOnly", true, "version", "1.3.0"), null, null);
        ApplicationDefinition updated = service.getApplication("app-alpha");
        assertTrue(updated.isReadOnly());
        assertEquals("1.3.0", updated.version());

        // Set, read back, and clear icon via datasource row update and service helpers
        ApplicationIconSupport.GeneratedIcon generatedIcon = ApplicationIconSupport.generateIcon(
                "app-alpha", "App Alpha", "Alpha app", null);
        provider.updateRow("app:app-alpha", "Application", "app-alpha", Map.of("icon", generatedIcon.dataUri()), null, null);
        assertEquals(generatedIcon.dataUri(), service.getApplication("app-alpha").icon());
        assertTrue(service.getApplication("app-alpha").hasIcon());
        provider.updateRow("app:app-alpha", "Application", "app-alpha", Map.of("icon", ""), null, null);
        assertFalse(service.getApplication("app-alpha").hasIcon());
        service.generateApplicationIcon(
                "app-alpha",
                new ApplicationIconSupport.IconSpec("glyph", "circle", "sparkles", "AA", "#1e3a8a", "#06b6d4", "alpha-seed"),
                true);
        assertTrue(service.getApplication("app-alpha").hasIcon());
        service.clearApplicationIcon("app-alpha");
        assertFalse(service.getApplication("app-alpha").hasIcon());

        // Delete form entry via applications / Application_Forms
        provider.deleteRow("applications", "Application_Forms", "app-alpha:f-beta", null);
        assertFalse(service.getApplication("app-alpha").effectiveNavigableFormIds().contains("f-beta"));

        // Insert, reorder, list, and delete report entries via app:<id>/Reports and applications/Application_Reports
        provider.insertRow("app:app-alpha", "Reports", Map.of("reportId", "r-two"), null);
        assertEquals(List.of("r-one", "r-two"), service.getApplication("app-alpha").reportIds());
        provider.updateRow("applications", "Application_Reports", "app-alpha:r-two", Map.of("orderIndex", 0), null, null);
        assertEquals(List.of("r-two", "r-one"), service.getApplication("app-alpha").reportIds());
        assertEquals(2, provider.listRows("app:app-alpha", "Reports", Map.of(), 50, 0, null, null, null, null, null, true).getRows().size());
        provider.deleteRow("app:app-alpha", "Reports", "r-two", null);
        assertEquals(List.of("r-one"), service.getApplication("app-alpha").reportIds());
        provider.deleteRow("applications", "Application_Reports", "app-alpha:r-one", null);
        assertTrue(service.getApplication("app-alpha").reportIds().isEmpty());

        // Delete application via Applications table
        assertEquals(1, provider.deleteRow("applications", "Applications", "app-zeta", null));
        assertTrue(service.findApplication("app-zeta").isEmpty());
    }

    @Test
    void seedsFromBundleDirectoryAndZipArchiveWhileBlockingZipSlip(@TempDir Path tempDir) throws Exception {
        ApplicationDefinition bundledApp = new ApplicationDefinition(
                "seeded-app", "Seeded App", "Packaged bundle", "1.0.0",
                "main-form", List.of("main-form"), true, false, Map.of());
        ApplicationBundleManifest appBundleManifest = new ApplicationBundleManifest(
                1, "2026-01-01T00:00:00Z", "src-cell", "default", "Default", true,
                List.of("main-form"), bundledApp);
        DatasheetManifest dsManifest = DatasheetManifest.empty("default", "Default", null);

        // Layout 3: extracted bundle directory
        Path bundleDir = tempDir.resolve("bundle-dir");
        Files.createDirectories(bundleDir.resolve("datasheet"));
        Files.writeString(bundleDir.resolve("application.json"),
                JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(appBundleManifest));
        Files.writeString(bundleDir.resolve("datasheet/manifest.json"),
                JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(dsManifest));

        Path targetDir1 = tempDir.resolve("data-dir-1");
        assertTrue(SeedDataInitializer.seedIfNeeded(targetDir1, bundleDir));
        Path installedManifest1 = targetDir1.resolve("datasheets/default/manifest.json");
        assertTrue(Files.isRegularFile(installedManifest1));
        DatasheetManifest loaded1 = JsonSupport.MAPPER.readValue(installedManifest1.toFile(), DatasheetManifest.class);
        assertEquals(1, loaded1.applications().size());
        assertEquals("seeded-app", loaded1.applications().getFirst().id());

        // Layout 4: .dsapp.zip archive (also test idempotency when already initialized)
        Path zipPath = tempDir.resolve("seeded.dsapp.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath), StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("application.json"));
            zos.write(JsonSupport.MAPPER.writeValueAsBytes(appBundleManifest));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("datasheet/manifest.json"));
            zos.write(JsonSupport.MAPPER.writeValueAsBytes(dsManifest));
            zos.closeEntry();
        }
        Path targetDir2 = tempDir.resolve("data-dir-2");
        assertTrue(SeedDataInitializer.seedIfNeeded(targetDir2, zipPath));
        assertFalse(SeedDataInitializer.seedIfNeeded(targetDir2, zipPath));
        DatasheetManifest loaded2 = JsonSupport.MAPPER.readValue(
                targetDir2.resolve("datasheets/default/manifest.json").toFile(), DatasheetManifest.class);
        assertEquals("seeded-app", loaded2.applications().getFirst().id());

        // Zip-Slip path traversal must throw IOException
        Path evilZip = tempDir.resolve("evil.zip");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("../../escape.txt"));
            zos.write("bad".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        Files.write(evilZip, baos.toByteArray());
        Path targetDir3 = tempDir.resolve("data-dir-3");
        assertThrows(java.io.IOException.class, () -> SeedDataInitializer.seedIfNeeded(targetDir3, evilZip));
    }

    @Test
    void resolvesStandaloneAppAndDeployAppCliAndEnvOptions() {
        Properties props = new Properties();
        props.setProperty("datasheet.standalone.app", "prop-app");
        props.setProperty("datasheet.deploy.app", "/tmp/prop.dsapp.zip");

        SiteConfig fromCli = SiteConfig.from(
                new String[]{"--app", "cli-app", "--deploy-app", "/tmp/cli.dsapp.zip"},
                Map.of("DATASHEET_STANDALONE_APP", "env-app"),
                props);
        assertEquals("cli-app", fromCli.standaloneAppId());
        assertEquals(Path.of("/tmp/cli.dsapp.zip"),
                SiteConfig.resolveDeployAppPath(new String[]{"--deploy-app", "/tmp/cli.dsapp.zip"}, Map.of(), props));

        SiteConfig fromEnv = SiteConfig.from(
                new String[0],
                Map.of("DATASHEET_STANDALONE_APP", "env-app", "DATASHEET_DEPLOY_APP", "/tmp/env.dsapp.zip"),
                props);
        assertEquals("env-app", fromEnv.standaloneAppId());
        assertEquals(Path.of("/tmp/env.dsapp.zip"),
                SiteConfig.resolveDeployAppPath(new String[0],
                        Map.of("DATASHEET_DEPLOY_APP", "/tmp/env.dsapp.zip"), props));

        SiteConfig fromSysProp = SiteConfig.from(new String[0], Map.of(), props);
        assertEquals("prop-app", fromSysProp.standaloneAppId());

        SiteConfig plain = SiteConfig.from(new String[0], Map.of(), new Properties());
        assertNull(plain.standaloneAppId());
        assertEquals("my-app", plain.withStandaloneApp("app:my-app").standaloneAppId());
    }

    @Test
    void validatesSanitizesAutoGeneratesAndRasterizesApplicationIcons() throws Exception {
        ApplicationIconSupport.GeneratedIcon badge1 = ApplicationIconSupport.generateIcon(
                "inventory-ops", "Inventory Operations", "Track warehouse stock", null);
        ApplicationIconSupport.GeneratedIcon badge2 = ApplicationIconSupport.generateIcon(
                "inventory-ops", "Inventory Operations", "Track warehouse stock", null);
        assertEquals(ApplicationIconSupport.MIME_SVG, badge1.mimeType());
        assertEquals(badge1.dataUri(), badge2.dataUri());
        assertTrue(badge1.dataUri().startsWith("data:image/svg+xml;base64,"));

        ApplicationIconSupport.GeneratedIcon varied = ApplicationIconSupport.generateIcon(
                "inventory-ops", "Inventory Operations", "Track warehouse stock",
                new ApplicationIconSupport.IconSpec("monogram", "circle", "cube", "IO", "#0f766e", "#22c55e", "custom-seed"));
        assertEquals("monogram", varied.resolvedSpec().style());
        assertEquals("circle", varied.resolvedSpec().shape());
        assertEquals("IO", varied.resolvedSpec().initials());
        assertNotEquals(badge1.dataUri(), varied.dataUri());

        for (String style : List.of("badge", "glyph", "monogram", "geometric")) {
            ApplicationIconSupport.GeneratedIcon styled = ApplicationIconSupport.generateIcon(
                    "style-app", "Style App", "",
                    new ApplicationIconSupport.IconSpec(style, "square", "chart", null, null, null, null));
            assertTrue(styled.dataUri().startsWith("data:image/svg+xml;base64,"));
            byte[] png = ApplicationIconSupport.rasterizeToPng(styled.dataUri(), 64).orElseThrow();
            assertEquals((byte) 0x89, png[0]);
            assertEquals((byte) 'P', png[1]);
            assertEquals((byte) 'N', png[2]);
            assertEquals((byte) 'G', png[3]);
            byte[] ico = ApplicationIconSupport.rasterizeToIco(styled.dataUri()).orElseThrow();
            assertEquals((byte) 0x00, ico[0]);
            assertEquals((byte) 0x00, ico[1]);
            assertEquals((byte) 0x01, ico[2]);
            assertEquals((byte) 0x00, ico[3]);
        }

        // Valid real PNG upload round-trip
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.io.ByteArrayOutputStream pngOut = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(img, "png", pngOut));
        ApplicationIconSupport.ParsedIcon parsedPng = ApplicationIconSupport.fromRawBytes(pngOut.toByteArray(), "image/png");
        assertEquals(ApplicationIconSupport.MIME_PNG, parsedPng.mimeType());
        assertEquals(parsedPng.dataUri(), ApplicationIconSupport.normalizeAndValidateIconDataUri(parsedPng.dataUri()));

        // Reject oversized, corrupt magic bytes, and unsafe SVG payloads
        byte[] tooLarge = new byte[ApplicationIconSupport.MAX_ICON_BYTES + 1];
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> ApplicationIconSupport.fromRawBytes(tooLarge, "image/png"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> ApplicationIconSupport.fromRawBytes(
                        "not-a-png".getBytes(java.nio.charset.StandardCharsets.UTF_8), "image/png"));
        for (String unsafeSvg : List.of(
                "<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>",
                "<svg xmlns='http://www.w3.org/2000/svg' onload='alert(1)'/>",
                "<svg xmlns='http://www.w3.org/2000/svg'><a href='javascript:alert(1)'><rect width='10' height='10'/></a></svg>",
                "<svg xmlns='http://www.w3.org/2000/svg'><foreignObject/></svg>",
                "<!DOCTYPE svg SYSTEM 'http://example.com/xxe'><svg xmlns='http://www.w3.org/2000/svg'/>")) {
            byte[] unsafeBytes = unsafeSvg.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> ApplicationIconSupport.validateSafeSvg(unsafeBytes),
                    "Expected SVG rejection for: " + unsafeSvg);
        }

        // ApplicationDefinition icon preservation & validation
        ApplicationDefinition appDef = new ApplicationDefinition(
                "app-icon", "App Icon", "Desc", "1.0.0", "main-form", List.of("main-form"),
                true, false, null, badge1.dataUri(), null, null);
        assertTrue(appDef.hasIcon());
        assertEquals(badge1.dataUri(), appDef.withId("app-icon-2").icon());
        assertNull(appDef.withIcon(null).icon());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> appDef.withIcon("https://example.com/evil.png"));
    }

    @Test
    void autoIncrementsVersionsAndRecordsReleaseHistory() {
        // SemVer & fallback version increment behavior
        assertEquals("1.0.1", ApplicationVersionSupport.bumpVersion("1.0.0", "patch"));
        assertEquals("1.1.0", ApplicationVersionSupport.bumpVersion("1.0.5", "minor"));
        assertEquals("2.0.0", ApplicationVersionSupport.bumpVersion("1.4.9", "major"));
        assertEquals("v1.3.0", ApplicationVersionSupport.bumpVersion("v1.2.3", "minor"));
        assertEquals("1.0.0-rc02", ApplicationVersionSupport.bumpVersion("1.0.0-rc01", "patch"));
        assertEquals("1.0.0", ApplicationVersionSupport.bumpVersion("1.0.0-alpha", "patch"));
        assertEquals("2026.2", ApplicationVersionSupport.bumpVersion("2026.1", "patch"));
        assertEquals("2027.0", ApplicationVersionSupport.bumpVersion("2026.1", "major"));
        assertEquals("1.0-rc2", ApplicationVersionSupport.bumpVersion("1.0-rc1", "patch"));
        assertEquals("alpha.1", ApplicationVersionSupport.bumpVersion("alpha", "patch"));

        // Smart lastReleasedVersion guard
        var first = ApplicationVersionSupport.resolveNextVersion("1.0.0", null, "patch", null, false);
        assertEquals("1.0.0", first.targetVersion());
        assertFalse(first.bumped());
        var second = ApplicationVersionSupport.resolveNextVersion("1.0.0", "1.0.0", "patch", null, false);
        assertEquals("1.0.1", second.targetVersion());
        assertTrue(second.bumped());
        var manualPreBump = ApplicationVersionSupport.resolveNextVersion("2.0.0", "1.0.1", "patch", null, false);
        assertEquals("2.0.0", manualPreBump.targetVersion());
        assertFalse(manualPreBump.bumped());

        FormCatalog formCatalog = new FormCatalog();
        FormService formService = new FormService(formCatalog);
        formService.saveForm(new FormDefinition(
                "rel-form", "Rel Form", null, "db", "Items", false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.textInput("id", "ID"))), Map.of()));
        ApplicationCatalog appCatalog = new ApplicationCatalog();
        ApplicationService service = new ApplicationService("cell-rel", appCatalog, formCatalog);
        ApplicationGridDataProvider provider = new ApplicationGridDataProvider(service);

        provider.insertRow("applications", "Applications", Map.of(
                "id", "rel-app",
                "name", "Release App",
                "homeFormId", "rel-form"), null);

        // Initial release keeps 1.0.0; subsequent auto release bumps to 1.0.1
        ApplicationService.ReleaseResult r1 = service.releaseApplication(
                "rel-app", "auto", null, "Initial release", "release", null, false);
        assertEquals("1.0.0", r1.version());
        assertFalse(r1.versionBumped());
        assertEquals("1.0.0", service.getApplication("rel-app").lastReleasedVersion());

        ApplicationService.ReleaseResult r2 = service.releaseApplication(
                "rel-app", "auto", null, "Bugfix release", "release", null, false);
        assertEquals("1.0.1", r2.version());
        assertTrue(r2.versionBumped());
        assertEquals("1.0.1", service.getApplication("rel-app").version());
        assertEquals("1.0.1", service.getApplication("rel-app").lastReleasedVersion());

        // Manual pre-bump via datasource row update followed by smart release ships 2.0.0 without double-bumping
        provider.updateRow("app:rel-app", "Application", "rel-app", Map.of("version", "2.0.0"), null, null);
        ApplicationService.ReleaseResult r3 = service.releaseApplication(
                "rel-app", "auto", null, "Major launch", "release", null, false);
        assertEquals("2.0.0", r3.version());
        assertFalse(r3.versionBumped());

        // Explicit forced minor bump -> 2.1.0
        ApplicationService.ReleaseResult r4 = service.releaseApplication(
                "rel-app", "minor", null, "Feature drop", "release", null, true);
        assertEquals("2.1.0", r4.version());
        assertTrue(r4.versionBumped());

        // Verify virtual release tables & read-only enforcement
        assertTrue(provider.isTableReadOnly("applications", "Application_Releases"));
        assertTrue(provider.isTableReadOnly("app:rel-app", "Releases"));
        QueryResult catReleases = provider.listRows(
                "applications", "Application_Releases", Map.of(), 50, 0, null, "releaseNumber", "ASC", null, null, true);
        assertEquals(4, catReleases.getRows().size());
        QueryResult perAppReleases = provider.listRows(
                "app:rel-app", "Releases", Map.of(), 50, 0, null, "releaseNumber", "ASC", null, null, true);
        assertEquals(List.of("1.0.0", "1.0.1", "2.0.0", "2.1.0"),
                perAppReleases.getRows().stream().map(r -> String.valueOf(r.get("version"))).toList());
        assertThrows(IllegalArgumentException.class, () ->
                provider.insertRow("app:rel-app", "Releases", Map.of("version", "9.9.9"), null));
        assertThrows(IllegalArgumentException.class, () ->
                provider.updateRow("app:rel-app", "Releases", "1", Map.of("notes", "edit"), null, null));
        assertThrows(IllegalArgumentException.class, () ->
                provider.deleteRow("applications", "Application_Releases", "rel-app:1", null));

        // Per-app auto-bump policy for artifacts + bump=none override + duplicate reset
        provider.updateRow("app:rel-app", "Application", "rel-app", Map.of("versionBumpMode", "patch"), null, null);
        assertTrue(service.willArtifactExportMutateVersion("rel-app", null));
        assertFalse(service.willArtifactExportMutateVersion("rel-app", "none"));
        assertTrue(service.maybeAutoReleaseForArtifact("rel-app", "none", "Skip", "bundle", null, false).isEmpty());
        ApplicationService.ReleaseResult autoBundle = service
                .maybeAutoReleaseForArtifact("rel-app", null, "Auto bundle", "bundle", null, false)
                .orElseThrow();
        assertEquals("2.1.1", autoBundle.version());
        assertTrue(autoBundle.versionBumped());

        ApplicationDefinition clone = service.duplicateApplication("rel-app", "rel-clone", null);
        assertEquals("2.1.1", clone.version());
        assertEquals("patch", clone.effectiveVersionBumpMode());
        assertNull(clone.lastReleasedVersion());
        assertTrue(clone.releases().isEmpty());
    }

    @Test
    void supportsHierarchicalGroupsAcrossModelLifecycleAndVirtualDatasource() {
        FormCatalog formCatalog = new FormCatalog();
        FormService formService = new FormService(formCatalog);
        formService.saveForm(new FormDefinition(
                "grp-form", "Group Form", null, "db", "Items", false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()),
                List.of(FormCell.widget(0, 0, FormWidget.textInput("id", "ID"))), Map.of()));
        ApplicationCatalog appCatalog = new ApplicationCatalog();
        ApplicationService service = new ApplicationService("cell-grp", appCatalog, formCatalog);
        ApplicationGridDataProvider provider = new ApplicationGridDataProvider(service);

        // Virtual schema exposes editable group column
        TableMetadata schema = provider.inspectTable("applications", "Applications");
        assertTrue(schema.columns().stream().anyMatch(c -> "group".equals(c.name()) && c.editable()));

        // Insert with unnormalized group path
        provider.insertRow("applications", "Applications", Map.of(
                "id", "ops-app",
                "name", "Ops App",
                "homeFormId", "grp-form",
                "group", " Operations \\ Portals / Core "), null);
        ApplicationDefinition saved = service.getApplication("ops-app");
        assertEquals("Operations/Portals/Core", saved.group());

        // withGroup updates and clears cleanly
        assertEquals("Sales/Field", saved.withGroup("Sales / Field").group());
        assertNull(saved.withGroup("   ").group());

        // Duplicate and rename preserve group
        ApplicationDefinition dup = service.duplicateApplication("ops-app", "ops-app-copy", "Ops App Copy");
        assertEquals("Operations/Portals/Core", dup.group());
        ApplicationDefinition renamed = service.renameApplication("ops-app-copy", "ops-app-renamed");
        assertEquals("Operations/Portals/Core", renamed.group());

        // Update group via virtual datasource row (catalog and per-app)
        provider.updateRow("applications", "Applications", "ops-app", Map.of("group", "Finance/Reporting"), null, null);
        assertEquals("Finance/Reporting", service.getApplication("ops-app").group());
        provider.updateRow("app:ops-app", "Application", "ops-app", Map.of("group", ""), null, null);
        assertNull(service.getApplication("ops-app").group());
    }
}
