package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.rest.OpenApiImporter;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.rest.RestResourceMapping;
import org.reldb.datasheet.sdk.SiteResponse;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.sdk.http.RestSiteContext;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class EtagIntegrationTest {

    private static byte[] createSamplePngBytes(int argb) throws Exception {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                img.setRGB(x, y, argb);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "png", out));
        return out.toByteArray();
    }

    @Test
    void serverEndpointsImplementEtagsConditionalRequestsAndCors(@TempDir Path tempDir) throws Exception {
        SiteConfig config = new SiteConfig("etag-cell", "127.0.0.1", 0, tempDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // 1. CORS preflight allows If-None-Match / If-Match and exposes ETag
            HttpResponse<String> preflight = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/version"))
                            .header("Origin", "http://127.0.0.1:3000")
                            .header("Access-Control-Request-Method", "PUT")
                            .header("Access-Control-Request-Headers", "If-Match, If-None-Match, Content-Type")
                            .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertTrue(preflight.statusCode() == 200 || preflight.statusCode() == 204);
            String allowHeaders = preflight.headers().firstValue("Access-Control-Allow-Headers").orElse("").toLowerCase();
            assertTrue(allowHeaders.contains("if-match"), allowHeaders);
            assertTrue(allowHeaders.contains("if-none-match"), allowHeaders);

            HttpResponse<String> versionResp = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/version"))
                            .header("Origin", "http://127.0.0.1:3000")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, versionResp.statusCode());
            String versionEtag = versionResp.headers().firstValue("ETag").orElse("");
            assertTrue(HttpEtagSupport.isStrongEtag(versionEtag), "Expected strong ETag, got: " + versionEtag);
            assertTrue(versionResp.headers().firstValue("Access-Control-Expose-Headers").orElse("").toLowerCase().contains("etag"));
            HttpResponse<String> version304 = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/version"))
                            .header("If-None-Match", versionEtag)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(304, version304.statusCode());
            assertTrue(version304.body().isEmpty());

            // 2. Static webroot assets, Plotly bundle, manifests, cell/info, OpenAPI, ERD
            for (String path : List.of(
                    "/styles.css", "/logo.svg", "/vendor/plotly.min.js",
                    "/manifest.webmanifest", "/datasheets/default/apps/operations-portal/manifest.webmanifest",
                    "/api/v1/site/info", "/datasheets/default/api/v1/endpoints/openapi.json",
                    "/datasheets/default/api/v1/datasources/inventory/erd",
                    "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/schema")) {
                HttpResponse<byte[]> first = http.send(
                        HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, first.statusCode(), path);
                String etag = first.headers().firstValue("ETag").orElse("");
                assertTrue(HttpEtagSupport.isStrongEtag(etag), path + " missing strong ETag: " + etag);
                HttpResponse<byte[]> second = http.send(
                        HttpRequest.newBuilder(URI.create(base + path))
                                .header("If-None-Match", etag)
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(304, second.statusCode(), () -> {
                    String a = new String(first.body(), StandardCharsets.UTF_8);
                    String b = new String(second.body(), StandardCharsets.UTF_8);
                    int idx = 0;
                    int min = Math.min(a.length(), b.length());
                    while (idx < min && a.charAt(idx) == b.charAt(idx)) idx++;
                    String sa = a.substring(Math.max(0, idx - 60), Math.min(a.length(), idx + 120));
                    String sb = b.substring(Math.max(0, idx - 60), Math.min(b.length(), idx + 120));
                    return path + " firstEtag=" + etag + " secondEtag=" + second.headers().firstValue("ETag").orElse("")
                            + " diff@" + idx + " first=[" + sa + "] second=[" + sb + "]";
                });
                assertEquals(0, second.body().length, path);
                assertEquals(etag, second.headers().firstValue("ETag").orElse(""));
            }

            // 3. Content negotiation produces distinct ETags and Vary: Accept
            HttpResponse<byte[]> jsonSchema = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/schema"))
                            .header("Accept", "application/json")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            HttpResponse<byte[]> cborSchema = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/schema"))
                            .header("Accept", "application/cbor")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            String jsonEtag = jsonSchema.headers().firstValue("ETag").orElse("");
            String cborEtag = cborSchema.headers().firstValue("ETag").orElse("");
            assertNotEquals(jsonEtag, cborEtag);
            assertTrue(cborEtag.endsWith("-cbor\""), cborEtag);
            assertTrue(cborSchema.headers().firstValue("Vary").orElse("").toLowerCase().contains("accept"));
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/schema"))
                            .header("Accept", "application/cbor")
                            .header("If-None-Match", cborEtag)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).statusCode());
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/schema"))
                            .header("Accept", "application/cbor")
                            .header("If-None-Match", jsonEtag)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).statusCode());

            // 4. Application & PWA icons: 200 -> 304 -> icon change invalidates ETag
            assertEquals(201, sendJson(http, "POST", base + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "etag-icon-app", "name", "ETag Icon App", "homeFormId", "inventory-manager-cb"), null).statusCode());
            byte[] png1 = createSamplePngBytes(0xFF0F766E);
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/applications/etag-icon-app/icon"))
                            .header("Content-Type", "image/png")
                            .PUT(HttpRequest.BodyPublishers.ofByteArray(png1)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            for (String iconPath : List.of(
                    "/datasheets/default/api/v1/applications/etag-icon-app/icon",
                    "/datasheets/default/apps/etag-icon-app/icon.svg",
                    "/datasheets/default/apps/etag-icon-app/icons/icon-192.png")) {
                HttpResponse<byte[]> r1 = http.send(
                        HttpRequest.newBuilder(URI.create(base + iconPath)).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, r1.statusCode(), iconPath);
                String e1 = r1.headers().firstValue("ETag").orElse("");
                assertFalse(e1.isBlank(), iconPath);
                assertEquals(304, http.send(
                        HttpRequest.newBuilder(URI.create(base + iconPath))
                                .header("If-None-Match", e1).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray()).statusCode(), iconPath);
            }
            String oldIconEtag = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/applications/etag-icon-app/icon")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).headers().firstValue("ETag").orElse("");
            byte[] png2 = createSamplePngBytes(0xFF2563EB);
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/applications/etag-icon-app/icon"))
                            .header("Content-Type", "image/png")
                            .PUT(HttpRequest.BodyPublishers.ofByteArray(png2)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<byte[]> changedIcon = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/applications/etag-icon-app/icon"))
                            .header("If-None-Match", oldIconEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, changedIcon.statusCode());
            assertNotEquals(oldIconEtag, changedIcon.headers().firstValue("ETag").orElse(""));

            // 5. Code Workspace: quoted If-Match (200/412), weak (412), missing file * (412), expectedSha256 (409), DELETE If-Match
            String codeRel = "java/src/main/java/org/reldb/datasheet/workspace/endpoints/EtagEchoEndpointPlugin.java";
            String pluginSrc = """
                    package org.reldb.datasheet.workspace.endpoints;
                    import org.reldb.datasheet.sdk.*;
                    import java.util.Map;
                    public class EtagEchoEndpointPlugin implements RestEndpointPlugin {
                        @Override public void onAttach(SiteContext ctx) {}
                        @Override public ActionResponse handleTrigger(TriggerEvent ev) { return ActionResponse.approve(); }
                        @Override public EndpointResponse handleRequest(EndpointRequest req) {
                            return EndpointResponse.ok(Map.of("msg", "hello-etag"))
                                    .withEtag("\\"plugin-v1\\"")
                                    .withHeader("Cache-Control", "no-cache");
                        }
                    }
                    """;
            // Missing file with If-Match: * must return 412
            assertEquals(412, sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/missing-etag-file.txt",
                    Map.of("content", "x", "autoBuild", false), Map.of("If-Match", "*")).statusCode());

            HttpResponse<String> putPlugin = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + codeRel,
                    Map.of("content", pluginSrc, "autoBuild", true), null);
            assertEquals(200, putPlugin.statusCode(), putPlugin.body());
            String codeEtag1 = putPlugin.headers().firstValue("ETag").orElse("");
            assertTrue(HttpEtagSupport.isStrongEtag(codeEtag1), codeEtag1);

            HttpResponse<String> readPlugin304 = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/code/files/" + codeRel))
                            .header("If-None-Match", codeEtag1).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(304, readPlugin304.statusCode());

            // Weak If-Match rejected with 412
            assertEquals(412, sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + codeRel,
                    Map.of("content", pluginSrc + "// weak", "autoBuild", false),
                    Map.of("If-Match", "W/" + codeEtag1)).statusCode());

            // Stale If-Match rejected with 412 + current ETag
            HttpResponse<String> staleCodePut = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + codeRel,
                    Map.of("content", pluginSrc + "// stale", "autoBuild", false),
                    Map.of("If-Match", "\"0000\""));
            assertEquals(412, staleCodePut.statusCode());
            assertEquals(codeEtag1, staleCodePut.headers().firstValue("ETag").orElse(""));

            // Legacy JSON expectedSha256 mismatch still returns 409
            assertEquals(409, sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + codeRel,
                    Map.of("content", pluginSrc + "// sha", "expectedSha256", "deadbeef", "autoBuild", false),
                    null).statusCode());

            // Matching quoted If-Match succeeds with new ETag
            String tempRel = "temp-etag-check.txt";
            HttpResponse<String> putTemp1 = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + tempRel,
                    Map.of("content", "v1", "autoBuild", false), null);
            assertEquals(200, putTemp1.statusCode());
            String tempEtag1 = putTemp1.headers().firstValue("ETag").orElse("");
            HttpResponse<String> putTemp2 = sendJson(http, "PUT", base + "/datasheets/default/api/v1/code/files/" + tempRel,
                    Map.of("content", "v2", "autoBuild", false), Map.of("If-Match", tempEtag1));
            assertEquals(200, putTemp2.statusCode());
            String tempEtag2 = putTemp2.headers().firstValue("ETag").orElse("");
            assertNotEquals(tempEtag1, tempEtag2);
            assertEquals(412, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/code/files/" + tempRel))
                            .header("If-Match", tempEtag1).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/code/files/" + tempRel))
                            .header("If-Match", tempEtag2).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // 6. Definitions (Application, Form, Report, View) and raw .txt File datasource
            HttpResponse<String> getApp = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/applications/etag-icon-app")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            String appEtag = getApp.headers().firstValue("ETag").orElse("");
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/applications/etag-icon-app"))
                            .header("If-None-Match", appEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(412, sendJson(http, "PATCH", base + "/datasheets/default/api/v1/applications/etag-icon-app",
                    Map.of("name", "Bad"), Map.of("If-Match", "\"stale\"")).statusCode());
            HttpResponse<String> updApp = sendJson(http, "PATCH", base + "/datasheets/default/api/v1/applications/etag-icon-app",
                    Map.of("name", "ETag Icon App Updated"), Map.of("If-Match", appEtag));
            assertEquals(200, updApp.statusCode());
            String appEtag2 = updApp.headers().firstValue("ETag").orElse("");
            assertNotEquals(appEtag, appEtag2);
            assertEquals(412, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/applications/etag-icon-app"))
                            .header("If-Match", appEtag).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/applications/etag-icon-app"))
                            .header("If-Match", appEtag2).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // Form create -> GET 304 -> PATCH 412/200 -> DELETE 412/200
            HttpResponse<String> createForm = sendJson(http, "POST", base + "/datasheets/default/api/v1/forms",
                    Map.of("id", "etag-form", "title", "ETag Form"), null);
            assertEquals(201, createForm.statusCode(), createForm.body());
            String formEtag = createForm.headers().firstValue("ETag").orElse("");
            assertTrue(HttpEtagSupport.isStrongEtag(formEtag));
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/forms/etag-form"))
                            .header("If-None-Match", formEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(412, sendJson(http, "PATCH", base + "/datasheets/default/api/v1/forms/etag-form",
                    Map.of("title", "Fail"), Map.of("If-Match", "\"wrong\"")).statusCode());
            HttpResponse<String> patchForm = sendJson(http, "PATCH", base + "/datasheets/default/api/v1/forms/etag-form",
                    Map.of("title", "ETag Form v2"), Map.of("If-Match", formEtag));
            assertEquals(200, patchForm.statusCode());
            String formEtag2 = patchForm.headers().firstValue("ETag").orElse("");
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/forms/etag-form"))
                            .header("If-Match", formEtag2).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // Report create -> GET 304 -> PATCH 412/200 -> DELETE
            HttpResponse<String> createReport = sendJson(http, "POST", base + "/datasheets/default/api/v1/reports",
                    Map.of("id", "etag-report", "title", "ETag Report", "datasourceId", "inventory", "tableName", "Inventory"), null);
            assertEquals(201, createReport.statusCode(), createReport.body());
            String rptEtag = createReport.headers().firstValue("ETag").orElse("");
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/reports/etag-report"))
                            .header("If-None-Match", rptEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(412, sendJson(http, "PATCH", base + "/datasheets/default/api/v1/reports/etag-report",
                    Map.of("title", "Fail"), Map.of("If-Match", "\"wrong\"")).statusCode());
            HttpResponse<String> patchReport = sendJson(http, "PATCH", base + "/datasheets/default/api/v1/reports/etag-report",
                    Map.of("title", "ETag Report v2"), Map.of("If-Match", rptEtag));
            assertEquals(200, patchReport.statusCode());
            String rptEtag2 = patchReport.headers().firstValue("ETag").orElse("");
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/reports/etag-report"))
                            .header("If-Match", rptEtag2).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // View create -> GET 304 -> PATCH 412/200 -> DELETE
            HttpResponse<String> createView = sendJson(http, "POST", base + "/datasheets/default/api/v1/views",
                    Map.of("id", "etag-view", "kind", "SQL_QUERY", "sourceDatasourceId", "inventory",
                            "sql", "SELECT * FROM Inventory", "materialized", false), null);
            assertEquals(201, createView.statusCode(), createView.body());
            String viewEtag = createView.headers().firstValue("ETag").orElse("");
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/views/etag-view"))
                            .header("If-None-Match", viewEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(412, sendJson(http, "PATCH", base + "/datasheets/default/api/v1/views/etag-view",
                    Map.of("description", "bad"), Map.of("If-Match", "\"bad\"")).statusCode());
            HttpResponse<String> patchView = sendJson(http, "PATCH", base + "/datasheets/default/api/v1/views/etag-view",
                    Map.of("description", "updated"), Map.of("If-Match", viewEtag));
            assertEquals(200, patchView.statusCode());
            String viewEtag2 = patchView.headers().firstValue("ETag").orElse("");
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/views/etag-view"))
                            .header("If-Match", viewEtag2).DELETE().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // Raw .txt File datasource GET 304 + PUT If-Match 412/200
            Path txtFile = tempDir.resolve("etag-notes.txt");
            Files.writeString(txtFile, "line1\nline2\n", StandardCharsets.UTF_8);
            assertEquals(201, sendJson(http, "POST", base + "/datasheets/default/api/v1/files",
                    Map.of("id", "etag-notes", "filePath", txtFile.toString(), "format", "TXT", "txtMode", "TEXT"), null).statusCode());
            HttpResponse<String> getTxt = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/files/etag-notes/text")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, getTxt.statusCode(), getTxt.body());
            String txtEtag = getTxt.headers().firstValue("ETag").orElse("");
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/api/v1/files/etag-notes/text"))
                            .header("If-None-Match", txtEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(412, sendJson(http, "PUT", base + "/datasheets/default/api/v1/files/etag-notes/text",
                    Map.of("content", "bad"), Map.of("If-Match", "\"stale\"")).statusCode());
            HttpResponse<String> putTxt = sendJson(http, "PUT", base + "/datasheets/default/api/v1/files/etag-notes/text",
                    Map.of("content", "line1\nline2\nline3\n"), Map.of("If-Match", txtEtag));
            assertEquals(200, putTxt.statusCode(), putTxt.body());
            assertNotEquals(txtEtag, putTxt.headers().firstValue("ETag").orElse(""));

            // 7. Hosted endpoints: PLUGIN custom ETag -> 304, SQL GET -> 304, TABLE_RESOURCE GET 304 + PATCH/DELETE If-Match 412/200
            server.getEndpointRegistry().register(new EndpointDefinition(
                    "ep-etag-plugin", "GET", "/etag-plugin", EndpointDefinition.HandlerKind.PLUGIN,
                    "EtagEchoEndpointPlugin", null, null, null, Map.of(), null, null, "jvm-inprocess",
                    "ETag plugin test", null, null, true, false));
            HttpResponse<String> pl1 = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-plugin")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, pl1.statusCode(), pl1.body());
            assertEquals("\"plugin-v1\"", pl1.headers().firstValue("ETag").orElse(""));
            HttpResponse<String> pl304 = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-plugin"))
                            .header("If-None-Match", "\"plugin-v1\"").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(304, pl304.statusCode());
            assertTrue(pl304.body().isEmpty());

            server.getEndpointRegistry().register(new EndpointDefinition(
                    "ep-etag-sql", "GET", "/etag-sql", EndpointDefinition.HandlerKind.SQL,
                    null, "inventory", null, "SELECT sku, price FROM Inventory ORDER BY sku",
                    Map.of(), null, null, null, "ETag SQL test", null, null, true, false));
            HttpResponse<String> sql1 = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-sql")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, sql1.statusCode(), sql1.body());
            String sqlEtag = sql1.headers().firstValue("ETag").orElse("");
            assertTrue(HttpEtagSupport.isStrongEtag(sqlEtag));
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-sql"))
                            .header("If-None-Match", sqlEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());

            // Non-JSON content negotiation on hosted endpoint produces distinct ETag
            HttpResponse<byte[]> sqlCbor = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-sql"))
                            .header("Accept", "application/cbor").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, sqlCbor.statusCode());
            String sqlCborEtag = sqlCbor.headers().firstValue("ETag").orElse("");
            assertTrue(sqlCborEtag.endsWith("-cbor\""), sqlCborEtag);
            assertEquals(200, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-sql"))
                            .header("Accept", "application/cbor")
                            .header("If-None-Match", sqlEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).statusCode());
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-sql"))
                            .header("Accept", "application/cbor")
                            .header("If-None-Match", sqlCborEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).statusCode());

            server.getEndpointRegistry().register(new EndpointDefinition(
                    "ep-etag-tr-get", "GET", "/etag-inv/{id}", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                    null, "inventory", "Inventory", null, Map.of(), null, null, null, null, null, null, true, false));
            server.getEndpointRegistry().register(new EndpointDefinition(
                    "ep-etag-tr-patch", "PATCH", "/etag-inv/{id}", EndpointDefinition.HandlerKind.TABLE_RESOURCE,
                    null, "inventory", "Inventory", null, Map.of(), null, null, null, null, null, null, true, false));
            HttpResponse<String> tr1 = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-inv/1")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, tr1.statusCode(), tr1.body());
            String trEtag = tr1.headers().firstValue("ETag").orElse("");
            assertEquals(304, http.send(
                    HttpRequest.newBuilder(URI.create(base + "/datasheets/default/endpoints/etag-inv/1"))
                            .header("If-None-Match", trEtag).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(412, sendJson(http, "PATCH", base + "/datasheets/default/endpoints/etag-inv/1",
                    Map.of("stock", 50), Map.of("If-Match", "\"stale\"")).statusCode());
            HttpResponse<String> trPatch = sendJson(http, "PATCH", base + "/datasheets/default/endpoints/etag-inv/1",
                    Map.of("stock", 50), Map.of("If-Match", trEtag));
            assertEquals(200, trPatch.statusCode(), trPatch.body());
            assertNotEquals(trEtag, trPatch.headers().firstValue("ETag").orElse(""));

            // 8. RestSiteContext caches schema using ETag/304 & forwards conditional headers to /api/v1/peers/request
            RestSiteContext restCtx = new RestSiteContext("etag-cell", base + "/datasheets/default", "inventory");
            TableMetadata tm1 = restCtx.getTableMetadata("Inventory");
            TableMetadata tm2 = restCtx.getTableMetadata("Inventory");
            assertEquals(tm1.tableName(), tm2.tableName());

            SiteResponse peerGet = restCtx.callEndpoint("GET", "ds://etag-cell/datasheets/default/endpoints/etag-plugin", Map.of(), null);
            assertEquals(200, peerGet.statusCode());
            assertEquals("\"plugin-v1\"", peerGet.etag());
            SiteResponse peer304 = restCtx.callEndpoint(
                    "GET", "ds://etag-cell/datasheets/default/endpoints/etag-plugin", Map.of(), Map.of("If-None-Match", "\"plugin-v1\""), null);
            assertEquals(304, peer304.statusCode());
            assertTrue(peer304.success());
            assertEquals("\"plugin-v1\"", peer304.etag());
        }
    }

    @Test
    void outboundClientsHandleEtags304CachingPutIfMatchAnd412(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> currentEtag = new AtomicReference<>("\"item-v1\"");
        AtomicReference<String> currentName = new AtomicReference<>("Widget");
        AtomicInteger getListCount = new AtomicInteger();
        AtomicInteger getList304Count = new AtomicInteger();
        AtomicInteger getItem304Count = new AtomicInteger();
        AtomicReference<String> lastPutIfMatch = new AtomicReference<>();
        AtomicInteger openApi304Count = new AtomicInteger();
        AtomicInteger extSchema304Count = new AtomicInteger();
        AtomicReference<String> extSchemaJson = new AtomicReference<>("{}");

        HttpServer upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/items", ex -> {
            String path = ex.getRequestURI().getPath();
            if ("/items".equals(path) && "GET".equals(ex.getRequestMethod())) {
                getListCount.incrementAndGet();
                String inm = ex.getRequestHeaders().getFirst("If-None-Match");
                if (currentEtag.get().equals(inm)) {
                    getList304Count.incrementAndGet();
                    ex.getResponseHeaders().set("ETag", currentEtag.get());
                    ex.sendResponseHeaders(304, -1);
                    ex.close();
                    return;
                }
                String json = "[{\"id\":\"1\",\"name\":\"" + currentName.get() + "\"}]";
                writeJson(ex, 200, currentEtag.get(), json);
                return;
            }
            if ("/items/1".equals(path) && "GET".equals(ex.getRequestMethod())) {
                String inm = ex.getRequestHeaders().getFirst("If-None-Match");
                if (currentEtag.get().equals(inm)) {
                    getItem304Count.incrementAndGet();
                    ex.getResponseHeaders().set("ETag", currentEtag.get());
                    ex.sendResponseHeaders(304, -1);
                    ex.close();
                    return;
                }
                String json = "{\"id\":\"1\",\"name\":\"" + currentName.get() + "\"}";
                writeJson(ex, 200, currentEtag.get(), json);
                return;
            }
            if ("/items/1".equals(path) && "PUT".equals(ex.getRequestMethod())) {
                String ifMatch = ex.getRequestHeaders().getFirst("If-Match");
                lastPutIfMatch.set(ifMatch);
                if (ifMatch != null && !currentEtag.get().equals(ifMatch)) {
                    writeJson(ex, 412, currentEtag.get(), "{\"error\":\"stale etag\"}");
                    return;
                }
                JsonNode body = JsonSupport.MAPPER.readTree(ex.getRequestBody().readAllBytes());
                currentName.set(body.path("name").asText(currentName.get()));
                currentEtag.set("\"item-v2\"");
                writeJson(ex, 200, currentEtag.get(), "{\"id\":\"1\",\"name\":\"" + currentName.get() + "\"}");
                return;
            }
            if ("/items/1".equals(path) && "DELETE".equals(ex.getRequestMethod())) {
                writeJson(ex, 412, currentEtag.get(), "{\"error\":\"precondition failed\"}");
                return;
            }
            writeJson(ex, 404, null, "{\"error\":\"not found\"}");
        });
        upstream.createContext("/datasheets/default/api/v1/datasources/inventory/tables/Inventory", ex -> {
            String path = ex.getRequestURI().getPath();
            if (path.endsWith("/schema") && "GET".equals(ex.getRequestMethod())) {
                String inm = ex.getRequestHeaders().getFirst("If-None-Match");
                if ("\"ext-schema-v1\"".equals(inm)) {
                    extSchema304Count.incrementAndGet();
                    ex.getResponseHeaders().set("ETag", "\"ext-schema-v1\"");
                    ex.sendResponseHeaders(304, -1);
                    ex.close();
                    return;
                }
                writeJson(ex, 200, "\"ext-schema-v1\"", extSchemaJson.get());
                return;
            }
            if (path.endsWith("/rows/1") && "DELETE".equals(ex.getRequestMethod())) {
                writeJson(ex, 412, "\"ext-row-v2\"", "{\"error\":\"precondition failed\"}");
                return;
            }
            writeJson(ex, 404, null, "{\"error\":\"not found\"}");
        });
        upstream.createContext("/openapi.json", ex -> {
            String inm = ex.getRequestHeaders().getFirst("If-None-Match");
            if ("\"oas-v1\"".equals(inm)) {
                openApi304Count.incrementAndGet();
                ex.getResponseHeaders().set("ETag", "\"oas-v1\"");
                ex.sendResponseHeaders(304, -1);
                ex.close();
                return;
            }
            writeJson(ex, 200, "\"oas-v1\"",
                    "{\"openapi\":\"3.0.3\",\"info\":{\"title\":\"Demo\",\"version\":\"1.0\"},\"paths\":{\"/items\":{\"get\":{\"responses\":{\"200\":{\"description\":\"ok\"}}}}}}");
        });
        upstream.start();

        String upstreamUrl = "http://127.0.0.1:" + upstream.getAddress().getPort();
        SiteConfig config = new SiteConfig("client-cell", "127.0.0.1", 0, tempDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // 1. OpenApiImporter.fetchSpec caches and reuses spec on 304
            JsonNode spec1 = OpenApiImporter.fetchSpec(upstreamUrl + "/openapi.json", null, null, null);
            JsonNode spec2 = OpenApiImporter.fetchSpec(upstreamUrl + "/openapi.json", null, null, null);
            assertEquals("Demo", spec1.path("info").path("title").asText());
            assertEquals("Demo", spec2.path("info").path("title").asText());
            assertEquals(1, openApi304Count.get());

            // 2. RestDataService listRows/findByPrimaryKey cache via ETag + 304
            RestResourceMapping mapping = new RestResourceMapping(
                    "Items", "/items", "/items/{id}", "id", "", "",
                    "POST", "PUT", "DELETE", List.of(), List.of(), List.of(), false);
            server.getRestCatalog().register(new RestDatasourceConfig(
                    "etag-up", upstreamUrl, "NONE", null, null, Map.of(), List.of(mapping), List.of(), false));

            QueryResult qr1 = server.getRestDataService().listRows("etag-up", "Items", Map.of(), 50, 0, null, null);
            QueryResult qr2 = server.getRestDataService().listRows("etag-up", "Items", Map.of(), 50, 0, null, null);
            assertEquals(1, qr1.rowCount());
            assertEquals(1, qr2.rowCount());
            assertEquals("Widget", qr2.getRows().getFirst().get("name"));
            assertTrue(getList304Count.get() >= 1);

            Optional<Map<String, Object>> row1 = server.getRestDataService().findByPrimaryKey("etag-up", "Items", "1");
            Optional<Map<String, Object>> row2 = server.getRestDataService().findByPrimaryKey("etag-up", "Items", "1");
            assertTrue(row1.isPresent() && row2.isPresent());
            assertTrue(getItem304Count.get() >= 1);

            // 3. RestDataService PUT captures strong ETag and sends If-Match
            int updated = server.getRestDataService().updateRow("etag-up", "Items", "1", Map.of("name", "Gadget"), "PUT", null);
            assertEquals(1, updated);
            assertEquals("\"item-v1\"", lastPutIfMatch.get());

            // After mutation, cache is invalidated so listRows sees new data
            QueryResult qr3 = server.getRestDataService().listRows("etag-up", "Items", Map.of(), 50, 0, null, null);
            assertEquals("Gadget", qr3.getRows().getFirst().get("name"));

            // 4. Proxy forwards If-None-Match and returns valid HTTP 200 envelope for upstream 304
            HttpResponse<String> proxy304 = sendJson(http, "POST", base + "/datasheets/default/api/v1/rest/etag-up/proxy",
                    Map.of("method", "GET", "path", "/items", "headers", Map.of("If-None-Match", currentEtag.get())), null);
            assertEquals(200, proxy304.statusCode(), proxy304.body());
            JsonNode proxyJson = JsonSupport.MAPPER.readTree(proxy304.body());
            assertEquals(304, proxyJson.path("statusCode").asInt());
            assertTrue(proxyJson.path("success").asBoolean());
            assertEquals(currentEtag.get(), proxyJson.path("headers").path("ETag").asText());

            // 5. Proxy returns 412 envelope when If-Match fails upstream
            HttpResponse<String> proxy412 = sendJson(http, "POST", base + "/datasheets/default/api/v1/rest/etag-up/proxy",
                    Map.of("method", "PUT", "path", "/items/1",
                            "headers", Map.of("If-Match", "\"stale\""),
                            "body", Map.of("name", "ShouldFail")), null);
            assertEquals(412, proxy412.statusCode(), proxy412.body());
            assertEquals(currentEtag.get(), proxy412.headers().firstValue("ETag").orElse(""));

            // 6. RestDataService.deleteRow maps 412 to PreconditionFailedException
            PreconditionFailedException rest412 = assertThrows(
                    PreconditionFailedException.class,
                    () -> server.getRestDataService().deleteRow("etag-up", "Items", "1", null));
            assertEquals(412, rest412.getStatusCode());
            assertEquals(currentEtag.get(), rest412.getCurrentEtag());

            // 7. ExternalDsDataService caches GET schema via ETag/304 & maps 412 to PreconditionFailedException
            server.getExternalDsCatalog().register(new org.reldb.datasheet.resource.ExternalDsConfig(
                    "self-ds", "ds://client-cell/datasheets/default/inventory/Inventory", "client-cell", base,
                    "SQL_TABLE", "inventory", "Inventory", List.of("Inventory"), Map.of(), false, false, false, null));
            TableMetadata selfMeta = server.getExternalDsDataService().inspectTable("self-ds", "Inventory");
            extSchemaJson.set(JsonSupport.MAPPER.writeValueAsString(selfMeta));

            server.getExternalDsCatalog().register(new org.reldb.datasheet.resource.ExternalDsConfig(
                    "mock-ds", "ds://mock-cell/datasheets/default/inventory/Inventory", "mock-cell", upstreamUrl,
                    "SQL_TABLE", "inventory", "Inventory", List.of("Inventory"), Map.of(), false, false, false, null));
            TableMetadata ext1 = server.getExternalDsDataService().inspectTable("mock-ds", "Inventory");
            TableMetadata ext2 = server.getExternalDsDataService().inspectTable("mock-ds", "Inventory");
            assertEquals(ext1.tableName(), ext2.tableName());
            assertNotNull(ext2.columns());
            assertEquals(1, extSchema304Count.get());

            PreconditionFailedException ext412 = assertThrows(
                    PreconditionFailedException.class,
                    () -> server.getExternalDsDataService().deleteRow("mock-ds", "Inventory", "1", null));
            assertEquals(412, ext412.getStatusCode());
            assertEquals("\"ext-row-v2\"", ext412.getCurrentEtag());
        } finally {
            upstream.stop(0);
        }
    }

    private static void writeJson(HttpExchange ex, int status, String etag, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        if (etag != null) {
            ex.getResponseHeaders().set("ETag", etag);
        }
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static HttpResponse<String> sendJson(
            HttpClient http,
            String method,
            String url,
            Map<String, Object> body,
            Map<String, String> headers) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json");
        if (headers != null) {
            headers.forEach(req::header);
        }
        req.method(method, HttpRequest.BodyPublishers.ofString(json));
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }
}
