package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.ColorScheme;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import org.reldb.datasheet.server.SiteEngineServer;

class ApplicationsIntegrationAndPlaywrightTest {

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

    private static byte[] createSamplePngBytes() throws Exception {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                img.setRGB(x, y, 0xFF0F766E);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "png", out));
        return out.toByteArray();
    }

    @Test
    void restCrudDatasourcesViewsSharingAndPersistenceAcrossRestart(@TempDir Path tempDir) throws Exception {
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("app-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Seeded demo apps exist + info & site:system/Datasources list them
            JsonNode info = getJson(http, baseUrl + "/datasheets/default/api/v1/info");
            assertTrue(info.path("applications").size() >= 6);
            Map<String, JsonNode> seededById = new java.util.HashMap<>();
            info.path("applications").forEach(a -> seededById.put(a.path("id").asText(), a));
            assertTrue(seededById.containsKey("operations-portal"));
            assertTrue(seededById.containsKey("finance-console"));
            assertTrue(seededById.containsKey("warehouse-kiosk"));
            assertTrue(seededById.containsKey("quote-calculator"));
            assertTrue(seededById.containsKey("work-notes-desk"));
            assertTrue(seededById.containsKey("fulfillment-hub"));
            assertTrue(seededById.get("warehouse-kiosk").path("readOnly").asBoolean());
            assertFalse(seededById.get("quote-calculator").path("showNavigation").asBoolean());
            assertEquals("minor", seededById.get("work-notes-desk").path("versionBumpMode").asText());
            assertEquals(2, seededById.get("work-notes-desk").path("releaseCount").asInt());
            List<String> opsReports = new ArrayList<>();
            seededById.get("operations-portal").path("reportIds").forEach(n -> opsReports.add(n.asText()));
            assertEquals(List.of("inventory-executive-summary", "orders-fulfillment-trends"), opsReports);
            assertEquals(2, seededById.get("finance-console").path("reportIds").size());
            assertEquals(2, seededById.get("warehouse-kiosk").path("reportIds").size());
            List<String> dsIds = new ArrayList<>();
            getJson(http, baseUrl + "/datasheets/default/api/v1/system/tables/Datasources/rows").path("rows")
                    .forEach(r -> dsIds.add(r.path("id").asText()));
            assertTrue(dsIds.contains("applications"));
            assertTrue(dsIds.contains("app:operations-portal"));
            assertTrue(dsIds.contains("app:warehouse-kiosk"));

            // 1b. Application icon REST preview, upload, rasterization, CSP, XSS rejection, and deletion
            HttpResponse<String> previewIconRes = postJson(http, baseUrl + "/datasheets/default/api/v1/applications/icon/generate", Map.of(
                    "id", "icon-http-test",
                    "name", "Icon Http Test"));
            assertEquals(200, previewIconRes.statusCode(), previewIconRes.body());
            assertTrue(JsonSupport.MAPPER.readTree(previewIconRes.body()).path("icon").asText()
                    .startsWith("data:image/svg+xml;base64,"), previewIconRes.body());

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "icon-http-test",
                    "name", "Icon Http Test",
                    "homeFormId", "inventory-manager-cb")).statusCode());
            assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<byte[]> fallbackIconResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon?fallback=auto"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, fallbackIconResp.statusCode());
            assertTrue(fallbackIconResp.headers().firstValue("Content-Type").orElse("").contains("image/svg+xml"));

            byte[] samplePng = createSamplePngBytes();
            HttpResponse<String> uploadPngResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon"))
                            .header("Content-Type", "image/png")
                            .PUT(HttpRequest.BodyPublishers.ofByteArray(samplePng))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, uploadPngResp.statusCode(), uploadPngResp.body());

            HttpResponse<byte[]> getPngResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, getPngResp.statusCode());
            assertTrue(getPngResp.headers().firstValue("Content-Type").orElse("").contains("image/png"));
            assertEquals((byte) 0x89, getPngResp.body()[0]);
            assertEquals((byte) 'P', getPngResp.body()[1]);

            HttpResponse<byte[]> getIcoResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon?format=ico")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, getIcoResp.statusCode());
            assertTrue(getIcoResp.headers().firstValue("Content-Type").orElse("").contains("image/x-icon"));
            assertEquals((byte) 0x00, getIcoResp.body()[0]);
            assertEquals((byte) 0x01, getIcoResp.body()[2]);

            HttpResponse<String> evilSvgResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon"))
                            .header("Content-Type", "image/svg+xml")
                            .PUT(HttpRequest.BodyPublishers.ofString(
                                    "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, evilSvgResp.statusCode(), evilSvgResp.body());

            HttpResponse<String> genAppliedResp = postJson(http, baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon/generate", Map.of(
                    "style", "glyph",
                    "shape", "circle",
                    "apply", true));
            assertEquals(200, genAppliedResp.statusCode(), genAppliedResp.body());
            assertEquals("generated", JsonSupport.MAPPER.readTree(genAppliedResp.body()).path("status").asText());

            HttpResponse<byte[]> getSvgResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, getSvgResp.statusCode());
            assertTrue(getSvgResp.headers().firstValue("Content-Type").orElse("").contains("image/svg+xml"));
            assertTrue(getSvgResp.headers().firstValue("Content-Security-Policy").orElse("").contains("default-src 'none'"));
            assertEquals("nosniff", getSvgResp.headers().firstValue("X-Content-Type-Options").orElse(""));

            HttpResponse<byte[]> svgToPngResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon?format=png&size=64"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, svgToPngResp.statusCode());
            assertTrue(svgToPngResp.headers().firstValue("Content-Type").orElse("").contains("image/png"));
            assertEquals((byte) 0x89, svgToPngResp.body()[0]);
            assertEquals((byte) 'P', svgToPngResp.body()[1]);

            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon")).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(404, http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/icon")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // 1c. Application release & smart auto-increment REST endpoints + Application_Releases virtual table
            HttpResponse<String> rel1 = postJson(http, baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/release", Map.of(
                    "bump", "auto",
                    "notes", "First REST release"));
            assertEquals(200, rel1.statusCode(), rel1.body());
            JsonNode rel1Json = JsonSupport.MAPPER.readTree(rel1.body());
            assertEquals("1.0.0", rel1Json.path("version").asText());
            assertFalse(rel1Json.path("versionBumped").asBoolean());

            HttpResponse<String> rel2 = postJson(http, baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/release", Map.of(
                    "bump", "auto",
                    "notes", "Second REST release"));
            assertEquals(200, rel2.statusCode(), rel2.body());
            JsonNode rel2Json = JsonSupport.MAPPER.readTree(rel2.body());
            assertEquals("1.0.0", rel2Json.path("previousVersion").asText());
            assertEquals("1.0.1", rel2Json.path("version").asText());
            assertTrue(rel2Json.path("versionBumped").asBoolean());

            JsonNode relList = getJson(http, baseUrl + "/datasheets/default/api/v1/applications/icon-http-test/releases");
            assertEquals(2, relList.path("releases").size());
            assertEquals("1.0.1", relList.path("lastReleasedVersion").asText());
            JsonNode catalogReleases = getJson(http, baseUrl + "/datasheets/default/api/v1/applications/tables/Application_Releases/rows");
            assertTrue(catalogReleases.path("rows").size() >= 2);

            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/icon-http-test")).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // 2. REST CRUD + duplicate + rename
            HttpResponse<String> createRes = postJson(http, baseUrl + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "warehouse-desk",
                    "name", "Warehouse Desk",
                    "version", "1.0.0",
                    "homeFormId", "inventory-manager-cb",
                    "formIds", List.of("inventory-manager-cb", "stock-search-view-form"),
                    "showNavigation", true,
                    "readOnly", false));
            assertEquals(201, createRes.statusCode(), createRes.body());

            HttpResponse<String> patchRes = patchJson(http, baseUrl + "/datasheets/default/api/v1/applications/warehouse-desk", Map.of(
                    "version", "1.1.0",
                    "description", "Updated warehouse desk"));
            assertEquals(200, patchRes.statusCode(), patchRes.body());
            assertEquals("1.1.0", JsonSupport.MAPPER.readTree(patchRes.body()).path("application").path("version").asText());

            HttpResponse<String> dupRes = postJson(http, baseUrl + "/datasheets/default/api/v1/applications/warehouse-desk/duplicate", Map.of(
                    "newId", "warehouse-clone"));
            assertEquals(201, dupRes.statusCode(), dupRes.body());

            HttpResponse<String> renRes = postJson(http, baseUrl + "/datasheets/default/api/v1/applications/warehouse-clone/rename", Map.of(
                    "newId", "warehouse-v2"));
            assertEquals(200, renRes.statusCode(), renRes.body());
            assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/warehouse-clone"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());

            // 3. Virtual datasource routes
            JsonNode appRows = getJson(http, baseUrl + "/datasheets/default/api/v1/applications/tables/Applications/rows");
            assertTrue(appRows.path("rows").size() >= 4);
            JsonNode perAppForms = getJson(http, baseUrl + "/datasheets/default/api/v1/applications/warehouse-desk/tables/Forms/rows");
            assertEquals(2, perAppForms.path("rows").size());
            JsonNode opsReportRows = getJson(http, baseUrl + "/datasheets/default/api/v1/applications/operations-portal/tables/Reports/rows");
            assertEquals(2, opsReportRows.path("rows").size());

            // 4. SQL View over applications / Applications + ds:// sharing
            HttpResponse<String> createViewRes = postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "app-catalog-view",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", List.of(Map.of("alias", "apps", "datasourceId", "applications", "tableName", "Applications")),
                    "sql", "SELECT id, name, homeFormId, version FROM apps ORDER BY id"));
            assertEquals(201, createViewRes.statusCode(), createViewRes.body());
            JsonNode viewRows = getJson(http, baseUrl + "/datasheets/default/api/v1/views/app-catalog-view/rows");
            assertTrue(viewRows.path("rows").size() >= 4);

            HttpResponse<String> shareRes = postJson(http, baseUrl + "/datasheets/default/api/v1/resources", Map.of(
                    "resourceName", "shared-apps",
                    "datasourceId", "applications",
                    "description", "Shared applications catalog",
                    "readOnly", true));
            assertEquals(201, shareRes.statusCode(), shareRes.body());
            JsonNode sharedRows = getJson(http, baseUrl + "/datasheets/default/api/v1/resources/shared-apps/tables/Applications/rows");
            assertTrue(sharedRows.path("rows").size() >= 4);

            // Runtime bundle contains resolved subforms + views + reports + updates
            JsonNode rt = getJson(http, baseUrl + "/datasheets/default/api/v1/applications/operations-portal/runtime");
            assertEquals("order-entry-master-detail", rt.path("homeFormId").asText());
            List<String> allowedIds = new ArrayList<>();
            rt.path("allowedFormIds").forEach(n -> allowedIds.add(n.asText()));
            assertTrue(allowedIds.contains("orderitems-subform"), "allowedIds=" + allowedIds);
            assertTrue(allowedIds.contains("stock-update-console"), "allowedIds=" + allowedIds);
            List<String> allowedUpdates = new ArrayList<>();
            rt.path("allowedUpdateIds").forEach(n -> allowedUpdates.add(n.asText()));
            assertTrue(allowedUpdates.contains("sync-inventory-from-search"), "allowedUpdates=" + allowedUpdates);
            assertTrue(allowedUpdates.contains("log-low-stock-work-notes"), "allowedUpdates=" + allowedUpdates);
            assertFalse(allowedUpdates.contains("delete-orders-from-pipeline"), "allowedUpdates=" + allowedUpdates);
            List<String> allowedReports = new ArrayList<>();
            rt.path("allowedReportIds").forEach(n -> allowedReports.add(n.asText()));
            assertTrue(allowedReports.contains("inventory-executive-summary"), "allowedReports=" + allowedReports);
            assertEquals(2, rt.path("reports").size());
            assertFalse(rt.path("views").isEmpty());

            // Delete renamed app so clean subset remains
            assertEquals(200, deleteReq(http, baseUrl + "/datasheets/default/api/v1/applications/warehouse-v2").statusCode());
        }

        // Restart against same tempDir -> custom application persisted across restart
        try (SiteEngineServer restarted = new SiteEngineServer(new SiteConfig("app-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();
            JsonNode fetched = getJson(http, baseUrl + "/datasheets/default/api/v1/applications/warehouse-desk");
            assertEquals("1.1.0", fetched.path("version").asText());
        }
    }

    @Test
    void packagesBundleAndStandaloneArchiveAndDeploysLocallyAndRemotely(@TempDir Path tempDir) throws Exception {
        Path sourceDir = tempDir.resolve("source");
        Path targetMergeDir = tempDir.resolve("target-merge");
        Path targetDsDir = tempDir.resolve("target-ds");
        Path startupDeployDir = tempDir.resolve("startup-deploy");

        try (SiteEngineServer source = new SiteEngineServer(new SiteConfig("source-site", "127.0.0.1", 0, sourceDir, true, null));
             SiteEngineServer target = new SiteEngineServer(new SiteConfig("target-site", "127.0.0.1", 0, targetMergeDir, false, null));
             SiteEngineServer isolatedTarget = new SiteEngineServer(new SiteConfig("isolated-cell", "127.0.0.1", 0, targetDsDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            source.start();
            target.start();
            isolatedTarget.start();
            String srcUrl = "http://127.0.0.1:" + source.getActualPort();
            String tgtUrl = "http://127.0.0.1:" + target.getActualPort();
            String isoUrl = "http://127.0.0.1:" + isolatedTarget.getActualPort();

            // 1. Export .dsapp.zip bundle
            HttpResponse<byte[]> bundleResp = http.send(
                    HttpRequest.newBuilder(URI.create(srcUrl + "/datasheets/default/api/v1/applications/operations-portal/package/bundle"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, bundleResp.statusCode());
            byte[] bundleBytes = bundleResp.body();
            Set<String> bundleEntries = readZipEntries(bundleBytes);
            assertTrue(bundleEntries.contains("application.json"));
            assertTrue(bundleEntries.contains("datasheet/manifest.json"));
            assertTrue(bundleEntries.contains("icon.svg"));
            assertTrue(bundleEntries.contains("icon.png"));
            assertTrue(bundleEntries.contains("icon.ico"));

            // 2. Deploy binary zip in MERGE_ACTIVE mode to clean Cell -> playable at /api/v1/applications/operations-portal/runtime
            HttpResponse<String> mergeDeploy = http.send(
                    HttpRequest.newBuilder(URI.create(tgtUrl + "/datasheets/default/api/v1/applications/deploy?mode=MERGE_ACTIVE"))
                            .header("Content-Type", "application/zip")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(bundleBytes))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, mergeDeploy.statusCode(), mergeDeploy.body());
            JsonNode tgtRt = getJson(http, tgtUrl + "/datasheets/default/api/v1/applications/operations-portal/runtime");
            assertEquals("order-entry-master-detail", tgtRt.path("homeFormId").asText());
            assertEquals(2, tgtRt.path("navigableReportIds").size(), tgtRt.toString());

            // 3. Push remotely in DATASHEET mode into isolatedTarget
            HttpResponse<String> remotePush = postJson(http, srcUrl + "/datasheets/default/api/v1/applications/operations-portal/deploy-remote", Map.of(
                    "targetSiteUrl", isoUrl,
                    "mode", "DATASHEET",
                    "targetDatasheetId", "deployed-ops",
                    "activate", true));
            assertEquals(200, remotePush.statusCode(), remotePush.body());
            assertEquals("deployed-ops", JsonSupport.MAPPER.readTree(remotePush.body()).path("datasheetId").asText());
            JsonNode isoDefault = getJson(http, isoUrl + "/datasheets/deployed-ops/api/v1/info").path("datasheet");
            assertEquals("deployed-ops", isoDefault.path("id").asText());

            // 4. Startup auto-deploy (--deploy-app equivalent)
            Path savedBundle = tempDir.resolve("ops.dsapp.zip");
            Files.write(savedBundle, bundleBytes);
            try (SiteEngineServer startupCell = new SiteEngineServer(
                    new SiteConfig("boot-deploy", "127.0.0.1", 0, startupDeployDir, false, null))) {
                startupCell.setStartupDeployAppPath(savedBundle);
                startupCell.start();
                String bootUrl = "http://127.0.0.1:" + startupCell.getActualPort();
                JsonNode bootApp = getJson(http, bootUrl + "/datasheets/default/api/v1/applications/operations-portal");
                assertEquals("Operations Portal", bootApp.path("name").asText());
            }

            // 5. Export standalone archive (point datasheet.engine.jar to a placeholder jar if shaded jar hasn't been built yet)
            String prevJarProp = System.getProperty("datasheet.engine.jar");
            Path tempDummyJar = Files.createTempFile("dummy-engine-", ".jar");
            Files.writeString(tempDummyJar, "stub-jar-content");
            try {
                if (prevJarProp == null || prevJarProp.isBlank()) {
                    System.setProperty("datasheet.engine.jar", tempDummyJar.toAbsolutePath().toString());
                }
                HttpResponse<byte[]> standaloneResp = http.send(
                        HttpRequest.newBuilder(URI.create(srcUrl + "/datasheets/default/api/v1/applications/operations-portal/package/standalone"))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, standaloneResp.statusCode());
                Set<String> saEntries = readZipEntries(standaloneResp.body());
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/lib/datasheet.jar")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/lib/seed-data/application.json")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/lib/seed-data/datasheet/manifest.json")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/lib/seed-data/icon.svg")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/lib/seed-data/icon.png")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/lib/seed-data/icon.ico")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/run.sh")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/run-server.sh")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/run.cmd")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/run-server.cmd")));
                assertTrue(saEntries.stream().anyMatch(e -> e.endsWith("/README.txt")));

                // 6. Auto-increment version on export/standalone/deploy-remote when versionBumpMode='patch'
                assertEquals(201, postJson(http, srcUrl + "/datasheets/default/api/v1/applications", Map.of(
                        "id", "auto-ver-app",
                        "name", "Auto Version App",
                        "version", "1.0.0",
                        "versionBumpMode", "patch",
                        "homeFormId", "inventory-manager-cb",
                        "formIds", List.of("inventory-manager-cb"))).statusCode());

                HttpResponse<byte[]> b1 = http.send(
                        HttpRequest.newBuilder(URI.create(srcUrl + "/datasheets/default/api/v1/applications/auto-ver-app/package/bundle"))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, b1.statusCode());
                assertEquals("1.0.0", b1.headers().firstValue("X-Application-Version").orElse(""));
                assertEquals("false", b1.headers().firstValue("X-Application-Version-Bumped").orElse(""));

                HttpResponse<byte[]> b2 = http.send(
                        HttpRequest.newBuilder(URI.create(srcUrl + "/datasheets/default/api/v1/applications/auto-ver-app/package/bundle"))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, b2.statusCode());
                assertEquals("1.0.1", b2.headers().firstValue("X-Application-Version").orElse(""));
                assertEquals("true", b2.headers().firstValue("X-Application-Version-Bumped").orElse(""));

                HttpResponse<byte[]> bSkip = http.send(
                        HttpRequest.newBuilder(URI.create(srcUrl + "/datasheets/default/api/v1/applications/auto-ver-app/package/bundle?bump=none"))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, bSkip.statusCode());
                assertEquals("1.0.1", bSkip.headers().firstValue("X-Application-Version").orElse(""));
                assertEquals("false", bSkip.headers().firstValue("X-Application-Version-Bumped").orElse(""));

                HttpResponse<byte[]> saAuto = http.send(
                        HttpRequest.newBuilder(URI.create(srcUrl + "/datasheets/default/api/v1/applications/auto-ver-app/package/standalone"))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, saAuto.statusCode());
                assertEquals("1.0.2", saAuto.headers().firstValue("X-Application-Version").orElse(""));
                assertEquals("true", saAuto.headers().firstValue("X-Application-Version-Bumped").orElse(""));
                assertTrue(readZipEntries(saAuto.body()).stream().anyMatch(e -> e.startsWith("auto-ver-app-1.0.2/")));

                HttpResponse<String> autoPush = postJson(http, srcUrl + "/datasheets/default/api/v1/applications/auto-ver-app/deploy-remote", Map.of(
                        "targetSiteUrl", isoUrl,
                        "mode", "MERGE_ACTIVE",
                        "overwrite", true));
                assertEquals(200, autoPush.statusCode(), autoPush.body());
                JsonNode autoPushJson = JsonSupport.MAPPER.readTree(autoPush.body());
                assertEquals("1.0.3", autoPushJson.path("version").asText());
                assertTrue(autoPushJson.path("versionBumped").asBoolean());
                String autoPushDsId = autoPushJson.path("datasheetId").asText();
                assertEquals("deployed-ops", autoPushDsId);
                assertEquals("1.0.3", getJson(http, isoUrl + "/datasheets/" + autoPushDsId + "/api/v1/applications/auto-ver-app").path("version").asText());
                assertEquals(4, getJson(http, srcUrl + "/datasheets/default/api/v1/applications/auto-ver-app/releases").path("releases").size());
                assertEquals(200, http.send(
                        HttpRequest.newBuilder(URI.create(srcUrl + "/datasheets/default/api/v1/applications/auto-ver-app")).DELETE().build(),
                        HttpResponse.BodyHandlers.ofString()).statusCode());
            } finally {
                if (prevJarProp == null) {
                    System.clearProperty("datasheet.engine.jar");
                } else {
                    System.setProperty("datasheet.engine.jar", prevJarProp);
                }
                Files.deleteIfExists(tempDummyJar);
            }
        }
    }

    @Test
    void enforcesStandaloneModeAndExposesMcpManageApplicationTool(@TempDir Path tempDir) throws Exception {
        Path mcpDir = tempDir.resolve("mcp-cell");
        Path standaloneDir = tempDir.resolve("standalone-cell");
        Path readOnlyDir = tempDir.resolve("readonly-cell");

        // 1. Test MCP manage_application + applications datasource via MCP
        try (SiteEngineServer mcpServer = new SiteEngineServer(new SiteConfig("mcp-app-cell", "127.0.0.1", 0, mcpDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            mcpServer.start();
            String mcpUrl = "http://127.0.0.1:" + mcpServer.getActualPort() + "/mcp";

            JsonNode toolsRes = rpcCall(http, mcpUrl, 1, "tools/list", Map.of());
            List<String> toolNames = new ArrayList<>();
            toolsRes.path("result").path("tools").forEach(t -> toolNames.add(t.path("name").asText()));
            assertTrue(toolNames.contains("manage_application"));

            JsonNode created = callTool(http, mcpUrl, 2, "manage_application", Map.of(
                    "action", "create",
                    "id", "mcp-created-app",
                    "name", "MCP Created",
                    "homeFormId", "quick-quote-calculator",
                    "reportIds", List.of("inventory-executive-summary")));
            assertFalse(created.path("isError").asBoolean(), created.toString());
            assertEquals("created", created.path("structuredContent").path("status").asText());
            assertEquals("inventory-executive-summary",
                    created.path("structuredContent").path("application").path("reportIds").get(0).asText());

            JsonNode rowsRes = callTool(http, mcpUrl, 3, "list_rows", Map.of(
                    "datasourceId", "applications",
                    "tableName", "Applications"));
            assertFalse(rowsRes.path("isError").asBoolean(), rowsRes.toString());
            assertTrue(rowsRes.path("structuredContent").path("rows").size() >= 3);

            JsonNode resourcesRes = rpcCall(http, mcpUrl, 4, "resources/list", Map.of());
            assertTrue(resourcesRes.toString().contains("/applications/Applications/rows"));

            JsonNode previewIcon = callTool(http, mcpUrl, 50, "manage_application", Map.of(
                    "action", "generate_icon",
                    "id", "mcp-created-app",
                    "apply", false));
            assertFalse(previewIcon.path("isError").asBoolean(), previewIcon.toString());
            assertEquals("preview", previewIcon.path("structuredContent").path("status").asText());
            assertTrue(previewIcon.path("structuredContent").path("icon").asText().startsWith("data:image/svg+xml;base64,"));

            JsonNode genApplied = callTool(http, mcpUrl, 51, "manage_application", Map.of(
                    "action", "generate_icon",
                    "id", "mcp-created-app",
                    "style", "monogram",
                    "apply", true));
            assertFalse(genApplied.path("isError").asBoolean(), genApplied.toString());
            assertEquals("icon_generated", genApplied.path("structuredContent").path("status").asText());

            JsonNode setPngIcon = callTool(http, mcpUrl, 52, "manage_application", Map.of(
                    "action", "set_icon",
                    "id", "mcp-created-app",
                    "mimeType", "image/png",
                    "dataBase64", Base64.getEncoder().encodeToString(createSamplePngBytes())));
            assertFalse(setPngIcon.path("isError").asBoolean(), setPngIcon.toString());
            assertEquals("icon_updated", setPngIcon.path("structuredContent").path("status").asText());
            assertTrue(setPngIcon.path("structuredContent").path("icon").asText().startsWith("data:image/png;base64,"));

            JsonNode clearedIcon = callTool(http, mcpUrl, 53, "manage_application", Map.of(
                    "action", "clear_icon",
                    "id", "mcp-created-app"));
            assertFalse(clearedIcon.path("isError").asBoolean(), clearedIcon.toString());
            assertEquals("icon_cleared", clearedIcon.path("structuredContent").path("status").asText());

            JsonNode mcpRel1 = callTool(http, mcpUrl, 54, "manage_application", Map.of(
                    "action", "release",
                    "id", "mcp-created-app",
                    "bump", "auto",
                    "notes", "MCP initial release"));
            assertFalse(mcpRel1.path("isError").asBoolean(), mcpRel1.toString());
            assertEquals("1.0.0", mcpRel1.path("structuredContent").path("version").asText());
            assertFalse(mcpRel1.path("structuredContent").path("versionBumped").asBoolean());

            JsonNode mcpRel2 = callTool(http, mcpUrl, 55, "manage_application", Map.of(
                    "action", "release",
                    "id", "mcp-created-app",
                    "bump", "auto",
                    "notes", "MCP auto bump"));
            assertFalse(mcpRel2.path("isError").asBoolean(), mcpRel2.toString());
            assertEquals("1.0.1", mcpRel2.path("structuredContent").path("version").asText());
            assertTrue(mcpRel2.path("structuredContent").path("versionBumped").asBoolean());

            JsonNode mcpExportMinor = callTool(http, mcpUrl, 56, "manage_application", Map.of(
                    "action", "export_bundle",
                    "id", "mcp-created-app",
                    "bump", "minor"));
            assertFalse(mcpExportMinor.path("isError").asBoolean(), mcpExportMinor.toString());
            assertEquals("1.1.0", mcpExportMinor.path("structuredContent").path("version").asText());
            assertTrue(mcpExportMinor.path("structuredContent").path("versionBumped").asBoolean());

            JsonNode mcpRelList = callTool(http, mcpUrl, 57, "manage_application", Map.of(
                    "action", "list_releases",
                    "id", "mcp-created-app"));
            assertFalse(mcpRelList.path("isError").asBoolean(), mcpRelList.toString());
            assertEquals(3, mcpRelList.path("structuredContent").path("releases").size());
            assertEquals("1.1.0", mcpRelList.path("structuredContent").path("lastReleasedVersion").asText());

            JsonNode deleted = callTool(http, mcpUrl, 5, "manage_application", Map.of(
                    "action", "delete",
                    "id", "mcp-created-app"));
            assertFalse(deleted.path("isError").asBoolean());
        }

        // 2. Test standalone bundled-engine mode blocks edit/workbench/MCP routes and serves app.html at /
        SiteConfig standaloneCfg = new SiteConfig("sa-cell", "127.0.0.1", 0, standaloneDir, true, null)
                .withStandaloneApp("operations-portal");
        try (SiteEngineServer server = new SiteEngineServer(standaloneCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            HttpResponse<String> rootHtml = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, rootHtml.statusCode());
            assertTrue(rootHtml.body().contains("app-runner-shell"));
            assertFalse(rootHtml.body().contains("form-editor-panel"));

            JsonNode saStatus = getJson(http, baseUrl + "/datasheets/default/api/v1/applications/standalone");
            assertTrue(saStatus.path("standaloneMode").asBoolean());
            assertEquals("operations-portal", saStatus.path("standaloneAppId").asText());

            // Allowed runtime calls return 200
            assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/runtime"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<byte[]> saSvgIcon = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/icon")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, saSvgIcon.statusCode());
            assertTrue(saSvgIcon.headers().firstValue("Content-Type").orElse("").contains("image/svg+xml"));
            HttpResponse<byte[]> saPngIcon = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/icon?format=png&size=64"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, saPngIcon.statusCode());
            assertTrue(saPngIcon.headers().firstValue("Content-Type").orElse("").contains("image/png"));
            assertEquals((byte) 0x89, saPngIcon.body()[0]);
            assertEquals((byte) 'P', saPngIcon.body()[1]);
            assertEquals((byte) 'N', saPngIcon.body()[2]);
            assertEquals((byte) 'G', saPngIcon.body()[3]);
            HttpResponse<byte[]> saIcoIcon = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/icon?format=ico"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, saIcoIcon.statusCode());
            assertTrue(saIcoIcon.headers().firstValue("Content-Type").orElse("").contains("image/x-icon"));
            assertEquals((byte) 0x00, saIcoIcon.body()[0]);
            assertEquals((byte) 0x00, saIcoIcon.body()[1]);
            assertEquals((byte) 0x01, saIcoIcon.body()[2]);
            assertEquals((byte) 0x00, saIcoIcon.body()[3]);
            assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/forms/order-entry-master-detail"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Orders/rows"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/inventory-executive-summary"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<String> allowedPreview = postJson(http, baseUrl + "/datasheets/default/api/v1/reports/inventory-executive-summary/preview", Map.of());
            assertEquals(200, allowedPreview.statusCode(), allowedPreview.body());
            HttpResponse<byte[]> allowedPdf = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/inventory-executive-summary/render?format=pdf"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, allowedPdf.statusCode());
            assertTrue(allowedPdf.headers().firstValue("Content-Type").orElse("").contains("application/pdf"));
            HttpResponse<byte[]> allowedChartPng = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/inventory-executive-summary/charts/inv-val-bar.png"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, allowedChartPng.statusCode());
            assertTrue(allowedChartPng.headers().firstValue("Content-Type").orElse("").contains("image/png"));
            HttpResponse<String> allowedUpdatePreview = postJson(http,
                    baseUrl + "/datasheets/default/api/v1/updates/sync-inventory-from-search/preview",
                    Map.of("paramValues", Map.of("min_stock", 100)));
            assertEquals(200, allowedUpdatePreview.statusCode(), allowedUpdatePreview.body());

            // Blocked design/workbench/MCP/disallowed-form/disallowed-report/icon-mutation routes return 403 STANDALONE_APP_MODE
            for (HttpRequest req : List.of(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/site/info")).GET().build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/finance-console/icon")).GET().build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/icon/generate"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/release"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"bump\":\"patch\"}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/releases"))
                            .GET().build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/icon"))
                            .DELETE().build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/forms/cost-center-budgets")).GET().build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/forms/order-entry-master-detail"))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/stock-3d-analytics")).GET().build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/stock-3d-analytics/preview"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/updates/delete-orders-from-pipeline/preview"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/inventory-executive-summary"))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/tables")).GET().build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpRequest.newBuilder(URI.create(baseUrl + "/mcp"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")).build()
            )) {
                HttpResponse<String> blocked = http.send(req, HttpResponse.BodyHandlers.ofString());
                assertEquals(403, blocked.statusCode(), "Expected 403 for " + req.uri() + " but got " + blocked.body());
                assertTrue(blocked.body().contains("STANDALONE_APP_MODE"), blocked.body());
            }
        }

        // 3. Test readOnly:true standalone app also blocks data writes with 403
        try (SiteEngineServer setup = new SiteEngineServer(new SiteConfig("ro-cell", "127.0.0.1", 0, readOnlyDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            setup.start();
            String setupUrl = "http://127.0.0.1:" + setup.getActualPort();
            assertEquals(201, postJson(http, setupUrl + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "ro-inventory-app",
                    "name", "ReadOnly Inventory",
                    "homeFormId", "inventory-manager-cb",
                    "formIds", List.of("inventory-manager-cb"),
                    "readOnly", true)).statusCode());
        }
        try (SiteEngineServer roStandalone = new SiteEngineServer(
                new SiteConfig("ro-cell", "127.0.0.1", 0, readOnlyDir, true, null).withStandaloneApp("ro-inventory-app"));
             HttpClient http = HttpClient.newHttpClient()) {
            roStandalone.start();
            String roUrl = "http://127.0.0.1:" + roStandalone.getActualPort();
            HttpResponse<String> writeAttempt = postJson(http, roUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows",
                    Map.of("sku", "RO-BLOCKED", "name", "Blocked"));
            assertEquals(403, writeAttempt.statusCode(), writeAttempt.body());
            assertTrue(writeAttempt.body().contains("STANDALONE_APP_MODE"));
        }
    }

    @Test
    void seedsDemoApplicationsIntoLegacyDemoDatasheet(@TempDir Path tempDir) throws Exception {
        try (SiteEngineServer initial = new SiteEngineServer(new SiteConfig("legacy-cell", "127.0.0.1", 0, tempDir, true, null))) {
            initial.start();
        }
        Path manifestFile = tempDir.resolve("datasheets").resolve("default").resolve("manifest.json");
        var rootNode = (com.fasterxml.jackson.databind.node.ObjectNode) JsonSupport.MAPPER.readTree(manifestFile.toFile());
        rootNode.putArray("applications");
        JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValue(manifestFile.toFile(), rootNode);

        try (SiteEngineServer upgraded = new SiteEngineServer(new SiteConfig("legacy-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            upgraded.start();
            String baseUrl = "http://127.0.0.1:" + upgraded.getActualPort();
            JsonNode appsJson = getJson(http, baseUrl + "/datasheets/default/api/v1/applications");
            assertEquals(6, appsJson.path("applications").size(), appsJson.toString());
        }
    }

    @Test
    void playwrightWorkbenchManagementDeployedPlayerAndStandalonePlayer(@TempDir Path tempDir) throws Exception {
        Path wbDir = tempDir.resolve("wb");
        Path roDir = tempDir.resolve("ro-ui");

        // 1. Workbench Applications UI + Deployed Player at /apps/<id>
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("ui-app-cell", "127.0.0.1", 0, wbDir, true, null));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            Page page = context.newPage();
            List<String> pageErrors = new ArrayList<>();
            attachErrorListeners(page, pageErrors);

            page.navigate(baseUrl + "/");
            try {
                assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:operations-portal\"]")).isVisible();
                assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:finance-console\"]")).isVisible();
                assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:warehouse-kiosk\"]")).isVisible();
                assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:warehouse-kiosk\"]")).containsText("RO");
                assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:quote-calculator\"]")).isVisible();
                assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:work-notes-desk\"]")).isVisible();
            } catch (AssertionError err) {
                throw new AssertionError(err.getMessage() + " | pageErrors=" + pageErrors, err);
            }

            // Select app -> opens detail view and renders seeded icon
            assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:operations-portal\"] img.app-nav-icon"))
                    .hasAttribute("src", Pattern.compile("^data:image/svg\\+xml"));
            page.locator("#apps-nav .nav-item[data-nav-key=\"app:operations-portal\"]").click();
            assertThat(page.locator("#app-detail-view")).isVisible();
            assertThat(page.locator("#grid-title")).hasText("App: Operations Portal (operations-portal)");
            assertThat(page.locator("#grid-subtitle")).isHidden();
            assertThat(page.locator(".subtitle-uri-chip")).hasCount(0);
            assertThat(page.locator("#ds-location-input")).hasValue(Pattern.compile(".*/apps/operations-portal$"));
            BoundingBox headingBox = page.locator(".toolbar-heading").boundingBox();
            BoundingBox actionsBox = page.locator(".toolbar-actions").boundingBox();
            assertNotNull(headingBox, "Expected .toolbar-heading bounding box");
            assertNotNull(actionsBox, "Expected .toolbar-actions bounding box");
            assertTrue(headingBox.y + headingBox.height <= actionsBox.y + 1.0,
                    "Expected .toolbar-heading (" + (headingBox.y + headingBox.height) + ") above .toolbar-actions (" + actionsBox.y + ")");
            Boolean titleTruncated = (Boolean) page.locator("#grid-title").evaluate("el => el.scrollWidth > el.clientWidth");
            assertNotEquals(Boolean.TRUE, titleTruncated, "Expected #grid-title not to be truncated");
            assertThat(page.locator("#app-detail-home-form")).hasText("order-entry-master-detail");
            assertThat(page.locator("#app-detail-badges")).containsText("FORMS & REPORTS");
            assertThat(page.locator("#app-detail-reports-list")).containsText("inventory-executive-summary");
            assertThat(page.locator("#app-detail-icon")).hasAttribute("src", Pattern.compile("^data:image/svg\\+xml"));

            // Edit Application replaces #app-detail-view cleanly below location bar and restores it on close
            page.locator("#edit-app-btn").click();
            assertInlineWorkspacePanel(page, "#app-editor-panel");
            assertThat(page.locator("#app-detail-view")).not().isVisible();
            page.locator("#app-editor-close").click();
            assertThat(page.locator("#app-editor-panel")).not().isVisible();
            assertThat(page.locator("#app-detail-view")).isVisible();

            // Create new app via inline #app-editor-panel with auto-generate, shuffle, and file upload
            page.locator("#add-app-btn").click();
            assertInlineWorkspacePanel(page, "#app-editor-panel");
            page.locator("#app-editor-id").fill("qa-portal");
            page.locator("#app-editor-name").fill("QA Portal");
            page.locator("#app-editor-home-form").selectOption("order-entry-master-detail");
            page.locator("#app-editor-reports-list input[type=\"checkbox\"][value=\"inventory-executive-summary\"]").check();
            page.locator("#app-editor-icon-generate-btn").click();
            assertThat(page.locator("#app-editor-icon-meta")).containsText("image/svg+xml");
            String firstGenSrc = page.locator("#app-editor-icon-preview").getAttribute("src");
            assertNotNull(firstGenSrc);
            page.locator("#app-editor-icon-shuffle-btn").click();
            assertThat(page.locator("#app-editor-icon-preview")).not().hasAttribute("src", firstGenSrc);
            Path uploadedPngPath = tempDir.resolve("qa-icon.png");
            Files.write(uploadedPngPath, createSamplePngBytes());
            page.locator("#app-editor-icon-file").setInputFiles(uploadedPngPath);
            assertThat(page.locator("#app-editor-icon-meta")).containsText("image/png");
            page.locator("#app-editor-submit-btn").click();
            assertThat(page.locator("#app-editor-panel")).not().isVisible();
            assertThat(page.locator("#app-detail-reports-list")).containsText("inventory-executive-summary");
            assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:qa-portal\"]")).isVisible();
            assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:qa-portal\"] img.app-nav-icon"))
                    .hasAttribute("src", Pattern.compile("^data:image/png"));

            // Release workflow: initial 1.0.0 + smart auto-bump to 1.0.1 + auto-bump policy change
            page.locator("#apps-nav .nav-item[data-nav-key=\"app:qa-portal\"]").click();
            page.locator("#release-app-btn").click();
            assertInlineWorkspacePanel(page, "#app-release-panel");
            assertThat(page.locator("#app-release-current-version")).hasText("1.0.0");
            assertThat(page.locator("#app-release-preview-version")).hasText("1.0.0");
            page.locator("#app-release-notes").fill("Initial Playwright release");
            page.locator("#app-release-submit-btn").click();
            assertThat(page.locator("#app-release-status")).containsText("v1.0.0");
            assertThat(page.locator("#app-release-last-released")).hasText("1.0.0");
            assertThat(page.locator("#app-release-preview-version")).hasText("1.0.1");
            assertThat(page.locator("#app-release-artifacts")).isVisible();

            page.locator("#app-release-notes").fill("Second Playwright release");
            page.locator("#app-release-submit-btn").click();
            assertThat(page.locator("#app-release-status")).containsText("v1.0.1");
            assertThat(page.locator("#app-release-history .app-release-row")).hasCount(2);
            page.locator("#app-release-close").click();
            assertThat(page.locator("#app-release-panel")).not().isVisible();
            assertThat(page.locator("#app-detail-version")).hasText("1.0.1");
            assertThat(page.locator("#app-detail-last-released")).hasText("1.0.1");
            assertThat(page.locator("#app-detail-releases-list .app-release-row")).hasCount(2);
            assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:qa-portal\"] .col-type")).hasText("v1.0.1");

            page.locator("#edit-app-btn").click();
            assertInlineWorkspacePanel(page, "#app-editor-panel");
            page.locator("#app-editor-version-bump-mode").selectOption("patch");
            page.locator("#app-editor-submit-btn").click();
            assertThat(page.locator("#app-editor-panel")).not().isVisible();
            assertThat(page.locator("#app-detail-version-policy")).containsText("Auto Patch");

            // Open deploy panel -> verify inline workspace panel invariant & uniform layout spacing
            page.locator("#deploy-app-btn").click();
            assertInlineWorkspacePanel(page, "#app-deploy-panel");
            @SuppressWarnings("unchecked")
            Map<String, Object> deployLayout = (Map<String, Object>) page.evaluate("""
                    () => {
                        const panel = document.querySelector('#app-deploy-panel');
                        const tabBar = panel.querySelector('.modal-card > .tab-bar');
                        const localTab = document.querySelector('#app-deploy-tab-local-btn');
                        const remoteTab = document.querySelector('#app-deploy-tab-remote-btn');
                        const form = panel.querySelector('.modal-card > .modal-form');
                        const h3 = panel.querySelector('.modal-header h3');
                        const formStyle = getComputedStyle(form);
                        const h3Style = getComputedStyle(h3);
                        const measurePane = (paneSel, btnSel) => {
                            const pane = document.querySelector(paneSel);
                            const kids = Array.from(pane.children).filter(el => getComputedStyle(el).display !== 'none');
                            const minGap = kids.slice(1).reduce((min, el, idx) => {
                                const prev = kids[idx].getBoundingClientRect();
                                const cur = el.getBoundingClientRect();
                                return Math.min(min, cur.top - prev.bottom);
                            }, Infinity);
                            const btn = document.querySelector(btnSel);
                            const btnParent = btn.parentElement;
                            const parentRect = btnParent.getBoundingClientRect();
                            const btnRect = btn.getBoundingClientRect();
                            return {
                                minGap,
                                rightAligned: Math.abs(parentRect.right - btnRect.right) <= 2,
                                inInlineActions: btnParent.classList.contains('modal-inline-actions')
                            };
                        };
                        const local = measurePane('#app-deploy-pane-local', '#app-deploy-local-submit');
                        remoteTab.click();
                        const remote = measurePane('#app-deploy-pane-remote', '#app-deploy-remote-submit');
                        localTab.click();
                        return {
                            hasTabBar: Boolean(tabBar),
                            localIsTabBtn: localTab.classList.contains('tab-btn'),
                            remoteIsTabBtn: remoteTab.classList.contains('tab-btn'),
                            paddingLeft: formStyle.paddingLeft,
                            h3MarginTop: h3Style.marginTop,
                            h3MarginBottom: h3Style.marginBottom,
                            local,
                            remote
                        };
                    }
                    """);
            assertNotNull(deployLayout);
            assertEquals(Boolean.TRUE, deployLayout.get("hasTabBar"), "#app-deploy-panel should use standard .tab-bar");
            assertEquals(Boolean.TRUE, deployLayout.get("localIsTabBtn"), "#app-deploy-tab-local-btn should use .tab-btn");
            assertEquals(Boolean.TRUE, deployLayout.get("remoteIsTabBtn"), "#app-deploy-tab-remote-btn should use .tab-btn");
            assertEquals("20px", deployLayout.get("paddingLeft"), "#app-deploy-panel .modal-form should align to 20px inset");
            assertEquals("0px", deployLayout.get("h3MarginTop"), "#app-deploy-panel h3 should have zero top margin");
            assertEquals("0px", deployLayout.get("h3MarginBottom"), "#app-deploy-panel h3 should have zero bottom margin");
            @SuppressWarnings("unchecked")
            Map<String, Object> localMetrics = (Map<String, Object>) deployLayout.get("local");
            @SuppressWarnings("unchecked")
            Map<String, Object> remoteMetrics = (Map<String, Object>) deployLayout.get("remote");
            assertTrue(((Number) localMetrics.get("minGap")).doubleValue() >= 10.0, "Local deploy pane gap too small: " + localMetrics);
            assertEquals(Boolean.TRUE, localMetrics.get("inInlineActions"), "Local submit should be inside .modal-inline-actions");
            assertEquals(Boolean.TRUE, localMetrics.get("rightAligned"), "Local submit should be right-aligned");
            assertTrue(((Number) remoteMetrics.get("minGap")).doubleValue() >= 10.0, "Remote deploy pane gap too small: " + remoteMetrics);
            assertEquals(Boolean.TRUE, remoteMetrics.get("inInlineActions"), "Remote submit should be inside .modal-inline-actions");
            assertEquals(Boolean.TRUE, remoteMetrics.get("rightAligned"), "Remote submit should be right-aligned");
            page.locator("#app-deploy-close").click();

            // Navigate to applications datasource via ds:// location bar
            page.locator("#ds-location-input").fill("ds://ui-app-cell/datasheets/default/applications/Applications");
            page.locator("#ds-location-go-btn").click();
            assertThat(page.locator("#grid-title")).hasText("applications / Applications");
            assertThat(page.locator("#data-grid")).isVisible();
            assertThat(page.locator("#grid-body tr:not(.new-row):not(.grid-empty-row) [data-col-name=\"id\"]")).hasCount(7);
            List<String> appIdsInGrid = page.locator("#grid-body tr:not(.new-row):not(.grid-empty-row) [data-col-name=\"id\"]")
                    .all().stream().map(Locator::inputValue).toList();
            assertTrue(appIdsInGrid.contains("qa-portal"), "Expected qa-portal in " + appIdsInGrid);

            // Delete qa-portal with confirmation dialog
            page.locator("#apps-nav .nav-item[data-nav-key=\"app:qa-portal\"]").click();
            page.onceDialog(Dialog::accept);
            page.locator("#delete-app-btn").click();
            assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:qa-portal\"]")).hasCount(0);

            // Launch Form-Only Player at /apps/operations-portal
            Page playerPage = context.newPage();
            attachErrorListeners(playerPage, pageErrors);
            playerPage.navigate(baseUrl + "/datasheets/default/apps/operations-portal");
            assertThat(playerPage.locator("#app-runner-shell")).isVisible();
            assertThat(playerPage.locator("#app-runner-title")).containsText("Operations Portal");
            assertThat(playerPage.locator("#app-runner-logo")).hasAttribute("src", Pattern.compile("^data:image/svg\\+xml"));
            assertThat(playerPage.locator("#app-runner-favicon")).hasAttribute("href", Pattern.compile("^data:image/svg\\+xml"));
            assertThat(playerPage.locator("#form-runtime-card-wrap")).isVisible();
            assertThat(playerPage.locator("#form-runtime-card-wrap .form-subform-box").first()).isVisible();

            // Verify ZERO edit/workbench/designer controls
            assertZeroEditControls(playerPage);

            // Navigate between forms and summary reports using header nav, Back, and Home
            assertThat(playerPage.locator("#app-form-nav .app-form-nav-btn[data-app-form-id=\"quick-quote-calculator\"]")).isVisible();
            playerPage.locator("#app-form-nav .app-form-nav-btn[data-app-form-id=\"quick-quote-calculator\"]").click();
            assertThat(playerPage.locator("#app-back-btn")).isEnabled();
            assertThat(playerPage.locator("#app-home-btn")).isEnabled();

            assertThat(playerPage.locator("#app-form-nav [data-app-report-id=\"inventory-executive-summary\"]")).isVisible();
            playerPage.locator("#app-form-nav [data-app-report-id=\"inventory-executive-summary\"]").click();
            assertThat(playerPage.locator("#app-report-viewer-view")).isVisible();
            assertThat(playerPage.locator("#form-runtime-view")).not().isVisible();
            assertThat(playerPage.locator("#app-report-viewer-body .rpt-doc")).isVisible();
            assertThat(playerPage.locator("#app-report-viewer-meta")).containsText("rows");
            playerPage.locator("#app-report-filter-input").fill("category = 'Hardware'");
            playerPage.locator("#app-report-filter-apply-btn").click();
            assertThat(playerPage.locator("#app-report-filter-clear-btn")).isVisible();
            assertThat(playerPage.locator("#app-report-viewer-body .rpt-doc")).containsText("Hardware");
            // Verify Builder mode in Application Player + export filter propagation
            playerPage.locator("#app-report-filter-clear-btn").click();
            assertThat(playerPage.locator("#app-report-filter-clear-btn")).not().isVisible();
            playerPage.locator("#app-report-filter-mode-builder-btn").click();
            assertThat(playerPage.locator("#app-report-filter-builder-panel")).isVisible();
            playerPage.locator("#app-report-filter-builder-panel [data-fb-field]").first().selectOption("category");
            playerPage.locator("#app-report-filter-builder-panel [data-fb-op]").first().selectOption("eq");
            playerPage.locator("#app-report-filter-builder-panel [data-fb-value]").first().fill("Hardware");
            playerPage.waitForResponse(
                    r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/preview") && r.status() == 200,
                    () -> playerPage.locator("#app-report-filter-apply-btn").click());
            assertThat(playerPage.locator("#app-report-filter-clear-btn")).isVisible();
            assertThat(playerPage.locator("#app-report-viewer-body .rpt-doc")).containsText("Hardware");
            Response jsonExportResp = playerPage.waitForResponse(
                    r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/render")
                            && r.url().contains("format=json"),
                    () -> playerPage.locator("#app-report-export-json-btn").click());
            assertEquals(200, jsonExportResp.status());
            String decodedExportUrl = java.net.URLDecoder.decode(jsonExportResp.url(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(decodedExportUrl.contains("filter=category = 'Hardware'"), "Expected filter in export URL: " + decodedExportUrl);
            playerPage.locator("#app-report-filter-mode-expr-btn").click();
            assertThat(playerPage.locator("#app-report-filter-input")).hasValue("category = 'Hardware'");
            playerPage.locator("#app-report-filter-clear-btn").click();
            assertThat(playerPage.locator("#app-report-filter-clear-btn")).not().isVisible();
            assertThat(playerPage.locator("#edit-report-btn")).hasCount(0);
            assertThat(playerPage.locator("#report-editor-panel")).hasCount(0);

            playerPage.locator("#app-back-btn").click();
            assertThat(playerPage.locator("#form-runtime-view")).isVisible();
            assertThat(playerPage.locator("#app-report-viewer-view")).not().isVisible();
            playerPage.locator("#app-home-btn").click();
            assertThat(playerPage.locator("#form-runtime-card-wrap .form-subform-box").first()).isVisible();

            playerPage.close();
            page.close();
            assertTrue(pageErrors.isEmpty(), "Unexpected Playwright errors: " + pageErrors);
        }

        // 2. Standalone Bundled Engine Player at / + ReadOnly mode check
        try (SiteEngineServer setup = new SiteEngineServer(new SiteConfig("ro-ui-cell", "127.0.0.1", 0, roDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            setup.start();
            assertEquals(201, postJson(http, "http://127.0.0.1:" + setup.getActualPort() + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "ro-kiosk",
                    "name", "ReadOnly Kiosk",
                    "homeFormId", "inventory-manager-cb",
                    "formIds", List.of("inventory-manager-cb"),
                    "showNavigation", false,
                    "readOnly", true)).statusCode());
        }
        try (SiteEngineServer saServer = new SiteEngineServer(
                new SiteConfig("ro-ui-cell", "127.0.0.1", 0, roDir, true, null).withStandaloneApp("ro-kiosk"));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            saServer.start();
            String baseUrl = "http://127.0.0.1:" + saServer.getActualPort();
            Page saPage = context.newPage();
            List<String> pageErrors = new ArrayList<>();
            attachErrorListeners(saPage, pageErrors);

            saPage.navigate(baseUrl + "/");
            assertThat(saPage.locator("#app-runner-shell")).isVisible();
            assertThat(saPage.locator("#app-runner-title")).hasText("ReadOnly Kiosk");
            assertThat(saPage.locator("#app-runner-logo")).hasAttribute("src", Pattern.compile("(^|.*/)logo\\.svg$"));
            assertThat(saPage.locator("#app-runner-favicon")).hasAttribute("href", Pattern.compile("(^|.*/)favicon\\.ico$"));
            assertThat(saPage.locator("#app-readonly-badge")).isVisible();
            assertZeroEditControls(saPage);
            assertThat(saPage.locator("#form-runtime-toolbar-wrap .btn-danger-mini")).hasCount(0);
            assertThat(saPage.locator("#form-runtime-toolbar-wrap button:has-text('Save Record')")).hasCount(0);
            assertTrue(pageErrors.isEmpty(), "Unexpected standalone Playwright errors: " + pageErrors);
            saPage.close();
        }
    }

    @Test
    void applicationPlayerFollowsBrowserThemeAndSharesToggleOverride(@TempDir Path tempDir) throws Exception {
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("app-theme-cell", "127.0.0.1", 0, tempDir, true, null));
             BrowserContext ctx = browser.newContext(new Browser.NewContextOptions()
                     .setViewportSize(1280, 860)
                     .setColorScheme(ColorScheme.LIGHT))) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            List<String> pageErrors = new ArrayList<>();
            Page playerPage = ctx.newPage();
            attachErrorListeners(playerPage, pageErrors);

            playerPage.navigate(baseUrl + "/datasheets/default/apps/operations-portal");
            assertThat(playerPage.locator("#app-runner-shell")).isVisible();
            assertThat(playerPage.locator("#app-runner-title")).not().hasText("Loading application…");
            assertThat(playerPage.locator("html")).hasAttribute("data-theme", "light");
            assertThat(playerPage.locator("html")).hasAttribute("data-theme-mode", "system");
            assertEquals("rgb(248, 250, 252)",
                    playerPage.evaluate("() => getComputedStyle(document.body).backgroundColor"));

            playerPage.emulateMedia(new Page.EmulateMediaOptions().setColorScheme(ColorScheme.DARK));
            assertThat(playerPage.locator("html")).hasAttribute("data-theme", "dark");
            assertThat(playerPage.locator("html")).hasAttribute("data-theme-mode", "system");
            assertEquals("rgb(15, 23, 42)",
                    playerPage.evaluate("() => getComputedStyle(document.body).backgroundColor"));

            playerPage.locator("#theme-mode-light-btn").click();
            assertThat(playerPage.locator("html")).hasAttribute("data-theme", "light");
            assertThat(playerPage.locator("html")).hasAttribute("data-theme-mode", "light");
            playerPage.reload();
            assertThat(playerPage.locator("#app-runner-shell")).isVisible();
            assertThat(playerPage.locator("html")).hasAttribute("data-theme", "light");
            assertThat(playerPage.locator("html")).hasAttribute("data-theme-mode", "light");

            Page workbenchPage = ctx.newPage();
            attachErrorListeners(workbenchPage, pageErrors);
            workbenchPage.navigate(baseUrl + "/");
            assertThat(workbenchPage.locator("#workspace-empty-view")).isVisible();
            assertThat(workbenchPage.locator("html")).hasAttribute("data-theme", "light");
            assertThat(workbenchPage.locator("html")).hasAttribute("data-theme-mode", "light");

            workbenchPage.locator("#theme-mode-dark-btn").click();
            assertThat(workbenchPage.locator("html")).hasAttribute("data-theme", "dark");
            assertThat(workbenchPage.locator("html")).hasAttribute("data-theme-mode", "dark");
            assertThat(playerPage.locator("html")).hasAttribute("data-theme", "dark");
            assertThat(playerPage.locator("html")).hasAttribute("data-theme-mode", "dark");

            playerPage.emulateMedia(new Page.EmulateMediaOptions().setColorScheme(ColorScheme.LIGHT));
            playerPage.locator("#theme-mode-auto-btn").click();
            assertThat(playerPage.locator("html")).hasAttribute("data-theme-mode", "system");
            assertThat(playerPage.locator("html")).hasAttribute("data-theme", "light");
            assertThat(workbenchPage.locator("html")).hasAttribute("data-theme-mode", "system");
            assertThat(workbenchPage.locator("html")).hasAttribute("data-theme", "light");

            assertTrue(pageErrors.isEmpty(), "Unexpected Playwright errors: " + pageErrors);
        }
    }

    private static void assertZeroEditControls(Page playerPage) {
        assertThat(playerPage.locator("#sidebar")).hasCount(0);
        assertThat(playerPage.locator(".location-bar")).hasCount(0);
        assertThat(playerPage.locator("#data-grid")).hasCount(0);
        assertThat(playerPage.locator("#edit-form-btn")).hasCount(0);
        assertThat(playerPage.locator("#form-editor-panel")).hasCount(0);
        assertThat(playerPage.locator("#edit-report-btn")).hasCount(0);
        assertThat(playerPage.locator("#report-editor-panel")).hasCount(0);
        assertThat(playerPage.locator(".form-track-resizer-col")).hasCount(0);
        assertThat(playerPage.locator(".form-track-resizer-row")).hasCount(0);
    }

    private static void attachErrorListeners(Page page, List<String> errors) {
        page.onPageError(err -> errors.add("pageerror: " + err));
        page.onConsoleMessage(msg -> {
            if ("error".equals(msg.type()) && !msg.text().contains("422")) {
                errors.add("console.error: " + msg.text());
            }
        });
    }

    private static void assertInlineWorkspacePanel(Page page, String selector) {
        Locator panel = page.locator(selector);
        assertThat(panel).isVisible();
        BoundingBox box = panel.boundingBox();
        assertNotNull(box);
        Object layoutObj = page.evaluate("""
                (sel) => {
                    const panel = document.querySelector(sel);
                    const ws = document.querySelector('main.workspace');
                    const sidebar = document.getElementById('sidebar');
                    const locBar = document.querySelector('.location-bar');
                    const banner = document.getElementById('banner');
                    const toolbar = document.querySelector('header.toolbar');
                    const appDetail = document.getElementById('app-detail-view');
                    const er = panel.getBoundingClientRect();
                    const wr = ws.getBoundingClientRect();
                    const sr = sidebar.getBoundingClientRect();
                    const lr = locBar.getBoundingClientRect();
                    const anchorBottom = banner && getComputedStyle(banner).display !== 'none'
                        ? banner.getBoundingClientRect().bottom
                        : lr.bottom;
                    const ps = getComputedStyle(panel);
                    return {
                        insideWorkspace: ws.contains(panel),
                        isFixed: ps.position === 'fixed',
                        hasModalClass: panel.classList.contains('modal'),
                        toolbarHidden: getComputedStyle(toolbar).display === 'none',
                        appDetailHidden: getComputedStyle(appDetail).display === 'none',
                        leftOk: er.left >= sr.right - 2,
                        topOk: er.top >= lr.bottom - 2 && er.top >= wr.top - 2,
                        topAligned: Math.abs(er.top - anchorBottom) <= 2
                    };
                }
                """, selector);
        @SuppressWarnings("unchecked")
        Map<String, Object> layout = (Map<String, Object>) layoutObj;
        assertNotNull(layout);
        assertEquals(Boolean.TRUE, layout.get("insideWorkspace"));
        assertEquals(Boolean.FALSE, layout.get("isFixed"));
        assertEquals(Boolean.FALSE, layout.get("hasModalClass"));
        assertEquals(Boolean.TRUE, layout.get("toolbarHidden"));
        assertEquals(Boolean.TRUE, layout.get("appDetailHidden"));
        assertEquals(Boolean.TRUE, layout.get("leftOk"));
        assertEquals(Boolean.TRUE, layout.get("topOk"));
        assertEquals(Boolean.TRUE, layout.get("topAligned"));
    }

    private static Set<String> readZipEntries(byte[] zipBytes) throws Exception {
        Set<String> names = new HashSet<>();
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                names.add(entry.getName());
                zis.closeEntry();
            }
        }
        return names;
    }

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(res.statusCode() >= 200 && res.statusCode() < 300,
                "GET " + url + " failed (" + res.statusCode() + "): " + res.body());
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

    private static HttpResponse<String> patchJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method("PATCH", HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> deleteReq(HttpClient http, String url) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode rpcCall(HttpClient http, String mcpUrl, int id, String method, Map<String, Object> params) throws Exception {
        HttpResponse<String> res = postJson(http, mcpUrl, Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", method,
                "params", params));
        assertEquals(200, res.statusCode(), res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static JsonNode callTool(HttpClient http, String mcpUrl, int id, String name, Map<String, Object> args) throws Exception {
        JsonNode root = rpcCall(http, mcpUrl, id, "tools/call", Map.of("name", name, "arguments", args));
        return root.path("result");
    }
}
