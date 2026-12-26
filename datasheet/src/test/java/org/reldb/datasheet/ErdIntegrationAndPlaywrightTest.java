package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Download;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.ColorScheme;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.erd.ErdCanvasRenderer;
import org.reldb.datasheet.erd.ErdLayoutEngine;
import org.reldb.datasheet.erd.ErdMode;
import org.reldb.datasheet.erd.ErdModel;
import org.reldb.datasheet.erd.ErdSvgRenderer;
import org.reldb.datasheet.iam.JwtVerifier;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.geom.Point2D;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class ErdIntegrationAndPlaywrightTest {

    private static final String SHARED_SECRET = "erd-test-jwt-secret-key-at-least-32-bytes-long";
    private static final String ISSUER = "https://idp.erd.local";
    private static final String AUDIENCE = "datasheet-cells";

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
    void erdModelIntrospectionLayoutsComplexSchemasAndEmptyDb(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path complexDb = tempDir.resolve("complex.db");
        Path diamondDb = tempDir.resolve("diamond.db");
        Path emptyDb = tempDir.resolve("empty.db");

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + complexDb);
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
            st.execute("""
                    CREATE TABLE Tenant (
                        tenant_id INTEGER NOT NULL,
                        region_code TEXT NOT NULL,
                        name TEXT NOT NULL,
                        PRIMARY KEY (tenant_id, region_code)
                    )""");
            st.execute("""
                    CREATE TABLE Member (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        tenant_id INTEGER NOT NULL,
                        region_code TEXT NOT NULL,
                        manager_id INTEGER,
                        email TEXT NOT NULL UNIQUE,
                        FOREIGN KEY (tenant_id, region_code) REFERENCES Tenant(tenant_id, region_code) ON DELETE CASCADE,
                        FOREIGN KEY (manager_id) REFERENCES Member(id) ON DELETE SET NULL
                    )""");
            st.execute("""
                    CREATE TABLE MemberProfile (
                        member_id INTEGER PRIMARY KEY NOT NULL,
                        bio TEXT,
                        FOREIGN KEY (member_id) REFERENCES Member(id) ON DELETE CASCADE
                    )""");
            st.execute("""
                    CREATE TABLE Handoff (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        sender_id INTEGER NOT NULL,
                        receiver_id INTEGER NOT NULL,
                        note TEXT,
                        FOREIGN KEY (sender_id) REFERENCES Member(id) ON DELETE RESTRICT,
                        FOREIGN KEY (receiver_id) REFERENCES Member(id) ON DELETE RESTRICT
                    )""");
            st.execute("CREATE TABLE Standalone (id INTEGER PRIMARY KEY, label TEXT)");
            st.execute("CREATE VIEW ActiveMembers AS SELECT id, email FROM Member");
        }
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + diamondDb);
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
            st.execute("CREATE TABLE Org (id INTEGER PRIMARY KEY NOT NULL, name TEXT NOT NULL)");
            st.execute("""
                    CREATE TABLE Dept (
                        id INTEGER PRIMARY KEY NOT NULL,
                        org_id INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        FOREIGN KEY (org_id) REFERENCES Org(id)
                    )""");
            st.execute("""
                    CREATE TABLE Team (
                        id INTEGER PRIMARY KEY NOT NULL,
                        dept_id INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        FOREIGN KEY (dept_id) REFERENCES Dept(id)
                    )""");
            st.execute("""
                    CREATE TABLE Project (
                        id INTEGER PRIMARY KEY NOT NULL,
                        org_id INTEGER NOT NULL,
                        dept_id INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        FOREIGN KEY (org_id) REFERENCES Org(id),
                        FOREIGN KEY (dept_id) REFERENCES Dept(id)
                    )""");
            st.execute("""
                    CREATE TABLE Task (
                        id INTEGER PRIMARY KEY NOT NULL,
                        team_id INTEGER NOT NULL,
                        project_id INTEGER NOT NULL,
                        title TEXT NOT NULL,
                        FOREIGN KEY (team_id) REFERENCES Team(id),
                        FOREIGN KEY (project_id) REFERENCES Project(id)
                    )""");
        }
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + emptyDb);
             Statement st = conn.createStatement()) {
            // Intentionally empty schema
            assertNotNull(st);
        }

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("erd-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Seeded inventory database (6 tables, 6 FK relationships)
            JsonNode inv = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd");
            assertEquals("inventory", inv.path("datasourceId").asText());
            assertTrue(inv.path("canEdit").asBoolean(), "Writable inventory ERD must report canEdit=true");
            assertEquals(6, inv.path("entities").size());
            assertEquals(6, inv.path("relationships").size());
            assertEquals(6, inv.path("stats").path("tableCount").asInt());
            assertEquals(6, inv.path("stats").path("relationshipCount").asInt());
            assertNoBoxOverlaps(inv.path("detailedLayout"), "inventory-detailed");
            assertNoBoxOverlaps(inv.path("overviewLayout"), "inventory-overview");
            assertNoEdgeCrossings(inv.path("detailedLayout"), "inventory-detailed");
            assertNoEdgeCrossings(inv.path("overviewLayout"), "inventory-overview");
            assertNoEdgesThroughBoxes(inv.path("detailedLayout"), "inventory-detailed");
            assertNoEdgesThroughBoxes(inv.path("overviewLayout"), "inventory-overview");
            String orderItemsToInvId = null;
            for (JsonNode r : inv.path("relationships")) {
                if ("OrderItems".equals(r.path("fromTable").asText())
                        && "Inventory".equals(r.path("toTable").asText())) {
                    orderItemsToInvId = r.path("id").asText();
                    break;
                }
            }
            assertNotNull(orderItemsToInvId, "Expected OrderItems -> Inventory relationship");
            for (String layoutKey : List.of("detailedLayout", "overviewLayout")) {
                JsonNode edge = null;
                for (JsonNode e : inv.path(layoutKey).path("edges")) {
                    if (orderItemsToInvId.equals(e.path("relationshipId").asText())) {
                        edge = e;
                        break;
                    }
                }
                assertNotNull(edge, "Missing edge route for OrderItems -> Inventory in " + layoutKey);
                assertTrue(edge.path("points").size() <= 4,
                        "Expected OrderItems -> Inventory in " + layoutKey
                                + " to have <= 4 points (no unnecessary jog), got " + edge.path("points"));
            }

            boolean sawIdentifyingStock = false;
            boolean sawOptionalSupplier = false;
            for (JsonNode r : inv.path("relationships")) {
                if ("StockLevels".equals(r.path("fromTable").asText())) {
                    assertTrue(r.path("identifying").asBoolean(), "StockLevels FK must be identifying: " + r);
                    sawIdentifyingStock = true;
                }
                if ("Orders".equals(r.path("fromTable").asText())
                        && "Suppliers".equals(r.path("toTable").asText())) {
                    assertTrue(r.path("optionalParent").asBoolean(), "Orders.supplier_id is nullable");
                    assertEquals("0..1 : N", r.path("cardinalityLabel").asText());
                    sawOptionalSupplier = true;
                }
            }
            assertTrue(sawIdentifyingStock && sawOptionalSupplier);

            // Verify StockLevels PK+FK flags and Locations.code unique flag
            JsonNode stockEnt = findEntity(inv, "StockLevels");
            assertTrue(findColumn(stockEnt, "location_id").path("primaryKey").asBoolean());
            assertTrue(findColumn(stockEnt, "location_id").path("foreignKey").asBoolean());
            JsonNode locEnt = findEntity(inv, "Locations");
            assertTrue(findColumn(locEnt, "code").path("unique").asBoolean());

            // 2. Seeded finance database (3 tables, 2 FK relationships)
            JsonNode fin = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/finance/erd");
            assertEquals(3, fin.path("entities").size());
            assertEquals(2, fin.path("relationships").size());
            assertNoBoxOverlaps(fin.path("detailedLayout"), "finance-detailed");
            assertNoBoxOverlaps(fin.path("overviewLayout"), "finance-overview");
            assertNoEdgeCrossings(fin.path("detailedLayout"), "finance-detailed");
            assertNoEdgeCrossings(fin.path("overviewLayout"), "finance-overview");
            assertNoEdgesThroughBoxes(fin.path("detailedLayout"), "finance-detailed");
            assertNoEdgesThroughBoxes(fin.path("overviewLayout"), "finance-overview");

            // 3. Register complex custom database
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "complex",
                    "jdbcUrl", "jdbc:sqlite:" + complexDb.toAbsolutePath())).statusCode());
            JsonNode cx = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/complex/erd");
            assertEquals(5, cx.path("stats").path("tableCount").asInt());
            assertEquals(1, cx.path("stats").path("viewCount").asInt());
            assertEquals(6, cx.path("entities").size());
            assertTrue(cx.path("canEdit").asBoolean());
            assertTrue(findEntity(cx, "Member").path("canAlter").asBoolean());
            assertFalse(findEntity(cx, "ActiveMembers").path("canAlter").asBoolean());
            assertEquals(5, cx.path("relationships").size(), "cx rels=" + cx.path("relationships"));
            assertNoBoxOverlaps(cx.path("detailedLayout"), "complex-detailed");
            assertNoBoxOverlaps(cx.path("overviewLayout"), "complex-overview");
            assertNoEdgeCrossings(cx.path("detailedLayout"), "complex-detailed");
            assertNoEdgeCrossings(cx.path("overviewLayout"), "complex-overview");
            assertNoEdgesThroughBoxes(cx.path("detailedLayout"), "complex-detailed");
            assertNoEdgesThroughBoxes(cx.path("overviewLayout"), "complex-overview");

            boolean sawComposite = false;
            boolean sawSelfRef = false;
            boolean sawOneToOne = false;
            int handoffCount = 0;
            for (JsonNode r : cx.path("relationships")) {
                if ("Member".equals(r.path("fromTable").asText()) && "Tenant".equals(r.path("toTable").asText())) {
                    assertEquals(2, r.path("fromColumns").size());
                    assertEquals(2, r.path("toColumns").size());
                    sawComposite = true;
                }
                if (r.path("selfReferential").asBoolean()) {
                    assertEquals("Member", r.path("fromTable").asText());
                    assertEquals("0..1 : N", r.path("cardinalityLabel").asText());
                    sawSelfRef = true;
                }
                if ("MemberProfile".equals(r.path("fromTable").asText())) {
                    assertTrue(r.path("oneToOne").asBoolean());
                    assertTrue(r.path("identifying").asBoolean());
                    assertEquals("1 : 0..1", r.path("cardinalityLabel").asText());
                    sawOneToOne = true;
                }
                if ("Handoff".equals(r.path("fromTable").asText()) && "Member".equals(r.path("toTable").asText())) {
                    handoffCount++;
                }
            }
            assertTrue(sawComposite, "Expected composite FK Member -> Tenant");
            assertTrue(sawSelfRef, "Expected self-referential FK on Member");
            assertTrue(sawOneToOne, "Expected 1:1 FK MemberProfile -> Member");
            assertEquals(2, handoffCount, "Expected two parallel FKs Handoff -> Member");

            // 3b. Planar multi-layer diamond schema (Org -> Dept -> Team -> Task, Org -> Project -> Task, Dept -> Project)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "diamond",
                    "jdbcUrl", "jdbc:sqlite:" + diamondDb.toAbsolutePath())).statusCode());
            JsonNode dia = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/diamond/erd");
            assertEquals(5, dia.path("entities").size());
            assertEquals(6, dia.path("relationships").size());
            assertNoBoxOverlaps(dia.path("detailedLayout"), "diamond-detailed");
            assertNoBoxOverlaps(dia.path("overviewLayout"), "diamond-overview");
            assertNoEdgeCrossings(dia.path("detailedLayout"), "diamond-detailed");
            assertNoEdgeCrossings(dia.path("overviewLayout"), "diamond-overview");
            assertNoEdgesThroughBoxes(dia.path("detailedLayout"), "diamond-detailed");
            assertNoEdgesThroughBoxes(dia.path("overviewLayout"), "diamond-overview");

            // 4. Empty database succeeds across /erd and all 4 export formats
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "empty_db",
                    "jdbcUrl", "jdbc:sqlite:" + emptyDb.toAbsolutePath())).statusCode());
            JsonNode emptyErd = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/empty_db/erd");
            assertEquals(0, emptyErd.path("entities").size());
            assertEquals(0, emptyErd.path("relationships").size());
            for (String fmt : List.of("html", "pdf", "docx", "doc")) {
                HttpResponse<byte[]> resp = getBytes(http, baseUrl + "/datasheets/default/api/v1/datasources/empty_db/erd/export?format=" + fmt + "&mode=detailed");
                assertEquals(200, resp.statusCode(), "Empty export failed for " + fmt);
                assertTrue(resp.body().length > 100);
            }

            // 5. Read-only datasource reports canEdit=false and canAlter=false
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "ro_db",
                    "jdbcUrl", "jdbc:sqlite:" + complexDb.toAbsolutePath(),
                    "readOnly", true)).statusCode());
            JsonNode roErd = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/ro_db/erd");
            assertFalse(roErd.path("canEdit").asBoolean());
            for (JsonNode ent : roErd.path("entities")) {
                assertFalse(ent.path("canAlter").asBoolean(), "Read-only entity must report canAlter=false: " + ent);
            }

            // 6. Unknown datasource returns 404
            assertEquals(404, getBytes(http, baseUrl + "/datasheets/default/api/v1/datasources/does_not_exist/erd").statusCode());
        }
    }

    @Test
    void erdExportsHtmlPdfDocxDocInDetailedAndOverviewModesAndWithCustomPositions(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-exports");
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("erd-exp-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            for (String mode : List.of("detailed", "overview")) {
                // HTML
                HttpResponse<String> htmlResp = getString(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd/export?format=html&mode=" + mode);
                assertEquals(200, htmlResp.statusCode());
                assertTrue(htmlResp.headers().firstValue("Content-Type").orElse("").contains("text/html"));
                assertTrue(htmlResp.headers().firstValue("Content-Disposition").orElse("").contains("inventory-erd-" + mode + ".html"));
                String html = htmlResp.body();
                assertTrue(html.contains("<!DOCTYPE html>"));
                assertTrue(html.contains("<svg "));
                assertTrue(html.contains("erd-zin") && html.contains("erd-zout"));
                for (String tbl : List.of("Inventory", "Locations", "Suppliers", "StockLevels", "Orders", "OrderItems")) {
                    assertTrue(html.contains(tbl), "HTML missing table " + tbl);
                }
                if ("detailed".equals(mode)) {
                    assertTrue(html.contains("bin_code") && html.contains("lead_time_days") && html.contains("order_number"));
                } else {
                    assertFalse(html.contains("bin_code"), "Overview HTML must omit attribute bin_code");
                    assertFalse(html.contains("lead_time_days"), "Overview HTML must omit attribute lead_time_days");
                }

                // PDF
                HttpResponse<byte[]> pdfResp = getBytes(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd/export?format=pdf&mode=" + mode);
                assertEquals(200, pdfResp.statusCode());
                assertTrue(pdfResp.headers().firstValue("Content-Type").orElse("").contains("application/pdf"));
                try (PDDocument pdf = Loader.loadPDF(pdfResp.body())) {
                    assertTrue(pdf.getNumberOfPages() >= 1);
                    assertEquals(1, countDrawnImagesWithinPageBounds(pdf, "inventory-" + mode));
                    String text = new PDFTextStripper().getText(pdf);
                    assertTrue(text.contains("Inventory") && text.contains("StockLevels"));
                    if ("detailed".equals(mode)) {
                        assertTrue(text.contains("bin_code") && text.contains("lead_time_days"));
                    } else {
                        assertFalse(text.contains("bin_code"), "Overview PDF must omit attribute bin_code");
                        assertFalse(text.contains("lead_time_days"), "Overview PDF must omit attribute lead_time_days");
                    }
                }

                // DOCX
                HttpResponse<byte[]> docxResp = getBytes(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd/export?format=docx&mode=" + mode);
                assertEquals(200, docxResp.statusCode());
                assertTrue(docxResp.headers().firstValue("Content-Type").orElse("")
                        .contains("application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
                try (XWPFDocument docx = new XWPFDocument(new ByteArrayInputStream(docxResp.body()))) {
                    assertEquals(1, docx.getAllPictures().size(), "DOCX should embed 1 diagram PNG");
                    String allText = extractDocxText(docx);
                    assertTrue(allText.contains("Inventory") && allText.contains("Orders"));
                    if ("detailed".equals(mode)) {
                        assertTrue(allText.contains("bin_code") && allText.contains("lead_time_days"));
                    } else {
                        assertFalse(allText.contains("bin_code"), "Overview DOCX must omit attribute bin_code");
                        assertFalse(allText.contains("lead_time_days"), "Overview DOCX must omit attribute lead_time_days");
                    }
                }
                assertValidDocxStructure(docxResp.body(), "inventory-" + mode);

                // DOC (RFC 2557 MHTML)
                HttpResponse<String> docResp = getString(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd/export?format=doc&mode=" + mode);
                assertEquals(200, docResp.statusCode());
                assertTrue(docResp.headers().firstValue("Content-Type").orElse("").contains("application/msword"));
                String mht = docResp.body();
                assertTrue(mht.contains("MIME-Version: 1.0"));
                assertTrue(mht.contains("Content-Location: erd-diagram.png"));
                assertTrue(mht.contains("Content-Type: image/png"));
                if ("detailed".equals(mode)) {
                    assertTrue(mht.contains("bin_code") && mht.contains("lead_time_days"));
                } else {
                    assertFalse(mht.contains("bin_code"), "Overview DOC must omit attribute bin_code");
                    assertFalse(mht.contains("lead_time_days"), "Overview DOC must omit attribute lead_time_days");
                }
            }

            // POST export with custom entity positions
            Map<String, Object> postPayload = Map.of(
                    "format", "svg",
                    "mode", "overview",
                    "positions", Map.of(
                            "Inventory", Map.of("x", 920, "y", 40),
                            "Locations", Map.of("x", 40, "y", 400)));
            HttpResponse<String> customSvgResp = postString(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd/export", postPayload);
            assertEquals(200, customSvgResp.statusCode());
            assertTrue(customSvgResp.body().contains("<svg "), "Custom SVG response missing svg root");
            assertTrue(customSvgResp.body().contains("data-erd-entity=\"Inventory\""));

            for (String fmt : List.of("html", "pdf", "docx", "doc")) {
                HttpResponse<byte[]> customExport = postBytes(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd/export", Map.of(
                        "format", fmt,
                        "mode", "overview",
                        "positions", Map.of("Inventory", Map.of("x", 600, "y", 100))));
                assertEquals(200, customExport.statusCode(), "POST custom position export failed for " + fmt);
                assertTrue(customExport.body().length > 200);
            }
        }
    }

    @Test
    void erdEnforcesIamRbacFilteringAndDeniesUnpermittedDatabase(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("erd-iam-cell", "127.0.0.1", 0, tempDir.resolve("cell-iam"), true, null)
                .withAuth(true, SHARED_SECRET, null, null, ISSUER, AUDIENCE);
        long now = Instant.now().getEpochSecond();
        String adminToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "admin",
                "iss", ISSUER,
                "aud", AUDIENCE,
                "exp", now + 600,
                "roles", List.of("admin")));
        String limitedToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "limited",
                "iss", ISSUER,
                "aud", AUDIENCE,
                "exp", now + 600,
                "roles", List.of("limited-reader")));
        String noneToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "nobody",
                "iss", ISSUER,
                "aud", AUDIENCE,
                "exp", now + 600,
                "roles", List.of("no-access")));

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Allow limited-reader to read ONLY inventory:Orders (not Locations or Suppliers)
            assertEquals(201, postAuthJson(http, baseUrl + "/api/v1/iam/policies", adminToken, Map.of(
                    "principal", "role:limited-reader",
                    "targetType", "TABLE",
                    "targetPattern", "inventory:Orders",
                    "actions", List.of("read"),
                    "effect", "ALLOW")).statusCode());

            // Limited user sees only Orders and no dangling relationships to restricted tables
            HttpResponse<String> limitedErd = getAuthString(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd", limitedToken);
            assertEquals(200, limitedErd.statusCode(), limitedErd.body());
            JsonNode json = JsonSupport.MAPPER.readTree(limitedErd.body());
            assertEquals(1, json.path("entities").size());
            assertEquals("Orders", json.path("entities").get(0).path("name").asText());
            assertFalse(json.path("canEdit").asBoolean(), "Read-only IAM user must get canEdit=false");
            assertFalse(json.path("entities").get(0).path("canAlter").asBoolean());
            assertEquals(0, json.path("relationships").size());
            assertFalse(limitedErd.body().contains("Locations"));
            assertFalse(limitedErd.body().contains("Suppliers"));

            HttpResponse<String> adminErd = getAuthString(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd", adminToken);
            assertEquals(200, adminErd.statusCode());
            assertTrue(JsonSupport.MAPPER.readTree(adminErd.body()).path("canEdit").asBoolean());

            // Unpermitted user receives 403
            assertEquals(403, getAuthString(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd", noneToken).statusCode());
            assertEquals(403, getAuthString(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/erd/export?format=html", noneToken).statusCode());
        }
    }

    @Test
    void erdViewerPlaywrightEndToEnd(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-pw");
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("erd-pw-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            try (BrowserContext ctx = browser.newContext(new Browser.NewContextOptions()
                    .setViewportSize(1440, 900)
                    .setColorScheme(ColorScheme.DARK)
                    .setAcceptDownloads(true))) {
                Page page = ctx.newPage();
                page.navigate(baseUrl + "/");
                page.waitForSelector("#sql-nav .tree-group[data-group-key='sql:inventory'] button.sql-erd-open-btn");

                // 0. Sidebar layout: no "Schema ERD" item in table list, no .btn-icon in #sql-nav,
                //    and ERD, SQL, + Table, Edit buttons sit below the SQL database title
                assertEquals(0, page.locator("#sql-nav .sql-erd-nav-item").count());
                assertEquals(0, page.locator("#sql-nav .btn-icon").count());
                assertEquals(0, page.locator("#sql-nav .nav-item", new Page.LocatorOptions().setHasText("Schema ERD")).count());
                Locator invGroup = page.locator("#sql-nav .tree-group[data-group-key='sql:inventory']");
                Locator invToggle = invGroup.locator(":scope > .nav-group-header > .nav-group-toggle");
                Locator invActions = invGroup.locator(":scope > .nav-group-header > .nav-group-actions");
                Locator invErdBtn = invActions.locator("button.sql-erd-open-btn");
                assertThat(invErdBtn).isVisible();
                assertThat(invErdBtn).hasText("ERD");
                BoundingBox toggleBox = invToggle.boundingBox();
                assertNotNull(toggleBox, "Expected bounding box for SQL database toggle");
                for (String btnLabel : List.of("ERD", "SQL", "+ Table", "Edit")) {
                    Locator btn = invActions.locator("button", new Locator.LocatorOptions().setHasText(btnLabel)).first();
                    assertThat(btn).isVisible();
                    BoundingBox btnBox = btn.boundingBox();
                    assertNotNull(btnBox, "Expected bounding box for button " + btnLabel);
                    assertTrue(btnBox.y >= toggleBox.y + toggleBox.height - 2.0,
                            "Expected button '" + btnLabel + "' (y=" + btnBox.y + ") below database title (bottom="
                                    + (toggleBox.y + toggleBox.height) + ")");
                }

                // 1. Open inventory ERD from sidebar ERD button and confirm active highlight
                invErdBtn.click();
                assertThat(invErdBtn).hasClass(java.util.regex.Pattern.compile(".*\\bactive\\b.*"));
                assertThat(page.locator("#erd-viewer-view")).isVisible();
                assertThat(page.locator("#ds-location-input")).hasValue("ds://erd-pw-cell/datasheets/default/inventory/erd");
                page.waitForSelector("#erd-svg [data-erd-entity='Inventory']");
                assertEquals(6, page.locator("#erd-svg [data-erd-entity]").count());
                assertEquals(6, page.locator("#erd-svg [data-erd-rel]").count());

                // 1b. Clicking SQL, + Table, or Edit while ERD is open must replace ERD completely
                BoundingBox workspaceBox = page.locator(".workspace").boundingBox();
                BoundingBox locBarBox = page.locator(".location-bar").boundingBox();
                assertNotNull(workspaceBox, "Expected bounding box for .workspace");
                assertNotNull(locBarBox, "Expected bounding box for .location-bar");
                double expectedTop = locBarBox.y + locBarBox.height;
                double expectedHeight = workspaceBox.height - locBarBox.height;
                String[][] panelChecks = {
                        {"SQL", "#sql-session-panel", "#sql-session-close-btn"},
                        {"+ Table", "#table-modal", "#table-modal-close"},
                        {"Edit", "#sql-modal", "#sql-modal-close"}
                };
                for (String[] check : panelChecks) {
                    String btnLabel = check[0];
                    String panelSel = check[1];
                    String closeSel = check[2];
                    invActions.locator("button", new Locator.LocatorOptions().setHasText(btnLabel)).first().click();
                    Locator panel = page.locator(panelSel);
                    assertThat(panel).isVisible();
                    assertThat(page.locator("#erd-viewer-view")).isHidden();
                    BoundingBox panelBox = panel.boundingBox();
                    assertNotNull(panelBox, "Expected bounding box for panel " + panelSel);
                    assertTrue(panelBox.y <= expectedTop + 4.0,
                            "Expected panel " + panelSel + " (y=" + panelBox.y + ") immediately below .location-bar (bottom=" + expectedTop + ")");
                    assertTrue(panelBox.height >= expectedHeight - 8.0,
                            "Expected panel " + panelSel + " (h=" + panelBox.height + ") to fill workspace below .location-bar (h=" + expectedHeight + ")");
                    page.locator(closeSel).click();
                    assertThat(panel).isHidden();
                    assertThat(page.locator("#erd-viewer-view")).isVisible();
                }

                // 1c. Drag entity box and verify Auto-Layout restores original position
                Locator invEntity = page.locator("#erd-svg [data-erd-entity='Inventory']");
                String initialTransform = invEntity.getAttribute("transform");
                BoundingBox entBox = invEntity.boundingBox();
                assertNotNull(entBox);
                double startX = entBox.x + entBox.width / 2.0;
                double startY = entBox.y + 18.0;
                page.mouse().move(startX, startY);
                page.mouse().down();
                page.mouse().move(startX + 120.0, startY + 60.0, new com.microsoft.playwright.Mouse.MoveOptions().setSteps(6));
                page.mouse().up();
                String movedTransform = invEntity.getAttribute("transform");
                assertNotEquals(initialTransform, movedTransform,
                        "Expected dragging Inventory to change transform from " + initialTransform);
                page.locator("#erd-reset-layout-btn").click();
                assertEquals(initialTransform, invEntity.getAttribute("transform"),
                        "Expected Auto-Layout to restore Inventory transform");

                // 2. Detailed mode shows attributes; Overview mode hides all attributes
                assertTrue(page.locator("#erd-svg [data-erd-attr]").count() > 20);
                String alignmentCheckError = (String) page.evaluate("""
                        () => {
                            const svg = document.querySelector('#erd-svg');
                            const entities = Array.from(svg.querySelectorAll('[data-erd-entity]'));
                            if (entities.length === 0) return 'No entities rendered';
                            for (const g of entities) {
                                const name = g.getAttribute('data-erd-entity');
                                const attrs = Array.from(g.querySelectorAll('[data-erd-attr]'));
                                if (attrs.length === 0) return `Entity ${name} has no attributes`;
                                const attrXs = attrs.map(a => parseFloat(a.getAttribute('x')));
                                const firstAttrX = attrXs[0];
                                for (const x of attrXs) {
                                    if (Math.abs(x - firstAttrX) > 0.01) {
                                        return `Entity ${name} misaligned attr x values: ${attrXs.join(', ')}`;
                                    }
                                }
                                if (name === 'Orders' && Math.abs(firstAttrX - 35.0) > 0.01) {
                                    return `Expected Orders attr x=35.0, got ${firstAttrX}`;
                                }
                                if (name === 'StockLevels' && Math.abs(firstAttrX - 41.0) > 0.01) {
                                    return `Expected StockLevels attr x=41.0, got ${firstAttrX}`;
                                }
                                const screenXs = attrs.map(a => a.getBoundingClientRect().x);
                                const firstScreenX = screenXs[0];
                                for (const sx of screenXs) {
                                    if (Math.abs(sx - firstScreenX) > 0.5) {
                                        return `Entity ${name} misaligned screen x values: ${screenXs.join(', ')}`;
                                    }
                                }
                                const badges = Array.from(g.querySelectorAll('rect'))
                                    .filter(r => r.getAttribute('height') === '15');
                                const minAttrLeft = Math.min(...attrs.map(a => a.getBoundingClientRect().left));
                                for (const b of badges) {
                                    const br = b.getBoundingClientRect();
                                    if (br.right > minAttrLeft + 0.01) {
                                        return `Entity ${name} badge overlaps attribute (badge.right=${br.right}, attr.left=${minAttrLeft})`;
                                    }
                                }
                            }
                            return null;
                        }
                        """);
                assertNull(alignmentCheckError, "Playwright ERD attribute alignment failed: " + alignmentCheckError);
                page.locator("#erd-mode-overview-btn").click();
                assertEquals(6, page.locator("#erd-svg [data-erd-entity]").count());
                assertEquals(0, page.locator("#erd-svg [data-erd-attr]").count());

                // Download HTML in Overview mode and assert attributes omitted
                Download ovHtmlDl = page.waitForDownload(() -> page.locator("#export-erd-html-btn").click());
                assertEquals("inventory-erd-overview.html", ovHtmlDl.suggestedFilename());
                String ovHtml = Files.readString(ovHtmlDl.path(), StandardCharsets.UTF_8);
                assertTrue(ovHtml.contains("<!DOCTYPE html>"));
                assertTrue(ovHtml.contains("Inventory") && ovHtml.contains("StockLevels"));
                assertFalse(ovHtml.contains("bin_code"));

                // Switch back to Detailed mode
                page.locator("#erd-mode-detailed-btn").click();
                assertTrue(page.locator("#erd-svg [data-erd-attr]").count() > 20);

                // 3. Zoom In / Zoom Out / Reset / Fit controls
                page.locator("#erd-zoom-label").click();
                assertThat(page.locator("#erd-zoom-label")).hasText("100%");
                double z0 = readZoom(page);
                assertEquals(1.0, z0, 0.01);

                page.locator("#erd-zoom-in-btn").click();
                double zIn = readZoom(page);
                assertTrue(zIn > z0, "Zoom in should increase scale");

                page.locator("#erd-zoom-out-btn").click();
                double zOut = readZoom(page);
                assertTrue(zOut < zIn, "Zoom out should decrease scale");

                page.locator("#erd-zoom-fit-btn").click();
                assertTrue(readZoom(page) >= 0.2);

                // 4. Download all 4 formats in Detailed mode and validate magic bytes
                Download htmlDl = page.waitForDownload(() -> page.locator("#export-erd-html-btn").click());
                assertEquals("inventory-erd-detailed.html", htmlDl.suggestedFilename());
                assertTrue(Files.readString(htmlDl.path(), StandardCharsets.UTF_8).startsWith("<!DOCTYPE html"));

                Download pdfDl = page.waitForDownload(() -> page.locator("#export-erd-pdf-btn").click());
                assertEquals("inventory-erd-detailed.pdf", pdfDl.suggestedFilename());
                byte[] pdfBytes = Files.readAllBytes(pdfDl.path());
                assertEquals("%PDF", new String(pdfBytes, 0, 4, StandardCharsets.US_ASCII));

                Download docxDl = page.waitForDownload(() -> page.locator("#export-erd-docx-btn").click());
                assertEquals("inventory-erd-detailed.docx", docxDl.suggestedFilename());
                byte[] docxBytes = Files.readAllBytes(docxDl.path());
                assertEquals("PK", new String(docxBytes, 0, 2, StandardCharsets.US_ASCII));

                Download docDl = page.waitForDownload(() -> page.locator("#export-erd-doc-btn").click());
                assertEquals("inventory-erd-detailed.doc", docDl.suggestedFilename());
                assertTrue(Files.readString(docDl.path(), StandardCharsets.UTF_8).startsWith("MIME-Version: 1.0"));

                // 5. Switch to finance database ERD via selector
                page.locator("#erd-db-select").selectOption("finance");
                page.waitForSelector("#erd-svg [data-erd-entity='CostCenters']");
                assertEquals(3, page.locator("#erd-svg [data-erd-entity]").count());
                assertEquals(2, page.locator("#erd-svg [data-erd-rel]").count());
                assertThat(page.locator("#ds-location-input")).hasValue("ds://erd-pw-cell/datasheets/default/finance/erd");

                // 6. Double-clicking entity card opens that SQL table; toolbar ERD button jumps back
                Locator costCenters = page.locator("#erd-svg [data-erd-entity='CostCenters']");
                costCenters.dblclick();
                assertThat(page.locator("#grid-title")).hasText("finance / CostCenters");
                assertThat(page.locator("#sql-erd-btn")).isVisible();
                page.locator("#sql-erd-btn").click();
                assertThat(page.locator("#erd-viewer-view")).isVisible();
                page.waitForSelector("#erd-svg [data-erd-entity='CostCenters']");

                // 7. Creating a new table with FK updates ERD on refresh
                assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/finance/tables", Map.of(
                        "tableName", "AuditNotes",
                        "primaryKey", "id",
                        "columns", List.of(
                                Map.of("name", "id", "type", "INTEGER"),
                                Map.of("name", "cost_center_id", "type", "INTEGER"),
                                Map.of("name", "note", "type", "TEXT")),
                        "foreignKeys", List.of(Map.of(
                                "name", "fk_audit_cost_center",
                                "columns", List.of("cost_center_id"),
                                "referencedTable", "CostCenters",
                                "referencedColumns", List.of("id"))))).statusCode());
                page.locator("#refresh-erd-btn").click();
                page.waitForSelector("#erd-svg [data-erd-entity='AuditNotes']");
                assertEquals(4, page.locator("#erd-svg [data-erd-entity]").count());
                assertEquals(3, page.locator("#erd-svg [data-erd-rel]").count());
            }
        }
    }

    @Test
    void erdEntityAttributeNamesAlignHorizontally() throws Exception {
        List<ErdModel.ErdEntity> entities = List.of(
                new ErdModel.ErdEntity("PkEntity", "TABLE", List.of("id"), List.of(
                        new ErdModel.ErdColumn("id", "INTEGER", "INTEGER", "LONG", true, false, true, false, true, null, null),
                        new ErdModel.ErdColumn("label", "TEXT", "TEXT", "STRING", false, false, false, true, false, null, null)
                )),
                new ErdModel.ErdEntity("PfkEntity", "TABLE", List.of("parent_id"), List.of(
                        new ErdModel.ErdColumn("parent_id", "INTEGER", "INTEGER", "LONG", true, true, true, false, false, null, null),
                        new ErdModel.ErdColumn("note_with_a_long_unbadged_name", "TEXT", "TEXT", "STRING", false, false, false, true, false, null, null)
                )),
                new ErdModel.ErdEntity("FkUqEntity", "TABLE", List.of(), List.of(
                        new ErdModel.ErdColumn("ref_id", "INTEGER", "INTEGER", "LONG", false, true, true, false, false, null, null),
                        new ErdModel.ErdColumn("other_id", "INTEGER", "INTEGER", "LONG", false, true, false, true, false, null, null),
                        new ErdModel.ErdColumn("code", "TEXT", "TEXT", "STRING", false, false, true, false, false, null, null),
                        new ErdModel.ErdColumn("description", "TEXT", "TEXT", "STRING", false, false, false, true, false, null, null)
                )),
                new ErdModel.ErdEntity("UnbadgedView", "VIEW", List.of(), List.of(
                        new ErdModel.ErdColumn("col_a", "TEXT", "TEXT", "STRING", false, false, false, true, false, null, null),
                        new ErdModel.ErdColumn("col_b", "INTEGER", "INTEGER", "LONG", false, false, false, true, false, null, null)
                ))
        );
        ErdModel.ErdLayout layout = ErdLayoutEngine.computeLayout(entities, List.of(), ErdMode.DETAILED, null);
        ErdModel model = new ErdModel(
                "align-test",
                "SQLite",
                false,
                "2026-12-21T00:00:00Z",
                entities,
                List.of(),
                layout,
                ErdLayoutEngine.computeLayout(entities, List.of(), ErdMode.OVERVIEW, null),
                new ErdModel.ErdStats(3, 1, 10, 2, 0));

        String svg = ErdSvgRenderer.renderSvg(model, layout, ErdMode.DETAILED, false);
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(svg.getBytes(StandardCharsets.UTF_8)));

        Map<String, Double> expectedOffsets = Map.of(
                "UnbadgedView", 10.0,
                "PkEntity", 35.0,
                "PfkEntity", 41.0,
                "FkUqEntity", 60.0
        );
        Map<String, ErdModel.EntityBox> boxesByName = new java.util.HashMap<>();
        for (ErdModel.EntityBox box : layout.boxes()) {
            boxesByName.put(box.entityName(), box);
        }

        NodeList entityGroups = doc.getElementsByTagNameNS("*", "g");
        int checkedEntities = 0;
        for (int i = 0; i < entityGroups.getLength(); i++) {
            Element g = (Element) entityGroups.item(i);
            String entityName = g.getAttribute("data-erd-entity");
            if (entityName.isEmpty()) {
                continue;
            }
            checkedEntities++;
            ErdModel.EntityBox box = boxesByName.get(entityName);
            assertNotNull(box, "Missing box for " + entityName);
            double expectedX = box.x() + expectedOffsets.get(entityName);

            NodeList texts = g.getElementsByTagNameNS("*", "text");
            int attrCount = 0;
            for (int t = 0; t < texts.getLength(); t++) {
                Element textEl = (Element) texts.item(t);
                if (!textEl.hasAttribute("data-erd-attr")) {
                    continue;
                }
                attrCount++;
                double attrX = Double.parseDouble(textEl.getAttribute("x"));
                assertEquals(expectedX, attrX, 0.1,
                        entityName + "." + textEl.getAttribute("data-erd-attr") + " x coordinate mismatch");
            }
            assertTrue(attrCount > 0, "Expected attribute elements for " + entityName);

            NodeList rects = g.getElementsByTagNameNS("*", "rect");
            for (int r = 0; r < rects.getLength(); r++) {
                Element rectEl = (Element) rects.item(r);
                double rh = Double.parseDouble(rectEl.getAttribute("height"));
                double ry = Double.parseDouble(rectEl.getAttribute("y"));
                if (Math.abs(rh - 15.0) < 0.01 && ry > box.y() + box.headerHeight()) {
                    double rx = Double.parseDouble(rectEl.getAttribute("x"));
                    double rw = Double.parseDouble(rectEl.getAttribute("width"));
                    assertTrue(rx + rw <= expectedX - 4.5,
                            entityName + " badge overlaps nameX (badgeRight=" + (rx + rw) + ", nameX=" + expectedX + ")");
                }
            }
        }
        assertEquals(entities.size(), checkedEntities, "Expected all entities checked in SVG DOM");

        for (boolean dark : List.of(false, true)) {
            ErdCanvasRenderer.RenderedImage png = ErdCanvasRenderer.renderPng(model, layout, ErdMode.DETAILED, dark);
            assertTrue(png.pngBytes().length > 100, "Expected non-empty PNG bytes for dark=" + dark);
            assertTrue(png.pixelWidth() > 0 && png.pixelHeight() > 0, "Expected positive PNG dimensions for dark=" + dark);
        }
    }

    // ==================== Helpers ====================

    private static JsonNode findEntity(JsonNode erd, String name) {
        for (JsonNode e : erd.path("entities")) {
            if (name.equals(e.path("name").asText())) {
                return e;
            }
        }
        throw new AssertionError("Entity not found: " + name);
    }

    private static JsonNode findColumn(JsonNode entity, String name) {
        for (JsonNode c : entity.path("columns")) {
            if (name.equals(c.path("name").asText())) {
                return c;
            }
        }
        throw new AssertionError("Column not found: " + name + " in " + entity.path("name").asText());
    }

    private static void assertNoBoxOverlaps(JsonNode layout, String label) {
        List<double[]> rects = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (JsonNode b : layout.path("boxes")) {
            double x = b.path("x").asDouble();
            double y = b.path("y").asDouble();
            double w = b.path("width").asDouble();
            double h = b.path("height").asDouble();
            rects.add(new double[]{x, y, x + w, y + h});
            names.add(b.path("entityName").asText());
        }
        for (int i = 0; i < rects.size(); i++) {
            for (int j = i + 1; j < rects.size(); j++) {
                double[] a = rects.get(i);
                double[] b = rects.get(j);
                boolean overlap = a[2] > b[0] && a[0] < b[2] && a[3] > b[1] && a[1] < b[3];
                assertFalse(overlap, label + ": overlapping boxes " + names.get(i) + " and " + names.get(j));
            }
        }
    }

    private static void assertNoEdgeCrossings(JsonNode layout, String label) {
        List<String> relIds = new ArrayList<>();
        List<List<double[]>> segsByEdge = new ArrayList<>();
        for (JsonNode edge : layout.path("edges")) {
            String relId = edge.path("relationshipId").asText();
            JsonNode pts = edge.path("points");
            List<double[]> segs = new ArrayList<>();
            for (int i = 0; i < pts.size() - 1; i++) {
                JsonNode p1 = pts.get(i);
                JsonNode p2 = pts.get(i + 1);
                segs.add(new double[]{
                        p1.path("x").asDouble(), p1.path("y").asDouble(),
                        p2.path("x").asDouble(), p2.path("y").asDouble()
                });
            }
            relIds.add(relId);
            segsByEdge.add(segs);
        }
        for (int i = 0; i < segsByEdge.size(); i++) {
            for (int j = i + 1; j < segsByEdge.size(); j++) {
                if (relIds.get(i).equals(relIds.get(j))) {
                    continue;
                }
                for (double[] a : segsByEdge.get(i)) {
                    for (double[] b : segsByEdge.get(j)) {
                        assertFalse(segmentsIntersectOrOverlap(a, b),
                                label + ": edge crossing between " + relIds.get(i) + " "
                                        + java.util.Arrays.toString(a) + " and " + relIds.get(j) + " "
                                        + java.util.Arrays.toString(b));
                    }
                }
            }
        }
    }

    @Test
    void selfReferentialForeignKeyOnCreateTableViaLiquibase(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-self-fk");
        Path sqliteDb = tempDir.resolve("self-fk.db");
        Path h2Db = tempDir.resolve("self-fk-h2");
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("erd-self-fk-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "sf_sqlite",
                    "jdbcUrl", "jdbc:sqlite:" + sqliteDb.toAbsolutePath(),
                    "readOnly", false)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "sf_h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Db.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa",
                    "password", "",
                    "driverClassName", "org.h2.Driver",
                    "readOnly", false)).statusCode());

            for (String dsId : List.of("sf_sqlite", "sf_h2")) {
                HttpResponse<String> createRes = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables", Map.of(
                        "tableName", "Categories",
                        "columns", List.of(
                                Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                                Map.of("name", "parent_id", "datasheetType", "INTEGER", "nullable", true),
                                Map.of("name", "name", "datasheetType", "STRING", "nullable", false)),
                        "foreignKeys", List.of(Map.of(
                                "name", "fk_categories_parent",
                                "columns", List.of("parent_id"),
                                "referencedTable", "Categories",
                                "referencedColumns", List.of("id"),
                                "onDelete", "SET NULL",
                                "onUpdate", "NO ACTION"))));
                assertEquals(201, createRes.statusCode(), dsId + ": " + createRes.body());

                HttpResponse<String> createOmittedRefRes = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/tables", Map.of(
                        "tableName", "Employees",
                        "columns", List.of(
                                Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                                Map.of("name", "manager_id", "datasheetType", "INTEGER", "nullable", true),
                                Map.of("name", "name", "datasheetType", "STRING", "nullable", false)),
                        "foreignKeys", List.of(Map.of(
                                "name", "fk_employees_manager",
                                "columns", List.of("manager_id"),
                                "referencedTable", "Employees",
                                "referencedColumns", List.of(),
                                "onDelete", "SET NULL",
                                "onUpdate", "NO ACTION"))));
                assertEquals(201, createOmittedRefRes.statusCode(), dsId + ": " + createOmittedRefRes.body());

                JsonNode erd = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/erd");
                assertEquals(2, erd.path("entities").size());
                assertEquals(2, erd.path("relationships").size());
                for (JsonNode rel : erd.path("relationships")) {
                    assertTrue(rel.path("selfReferential").asBoolean(), dsId + " expected selfReferential=true: " + rel);
                }

                JsonNode migs = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/" + dsId + "/migrations");
                assertTrue(migs.path("databaseChangelog").size() >= 2, dsId + " expected Liquibase changelog rows: " + migs);
            }
        }
    }

    @Test
    void erdEditingCreatesTablesAndForeignKeysViaLiquibase(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-erd-edit-pw");
        Path sqliteDb = tempDir.resolve("edit.db");
        Path h2Db = tempDir.resolve("edit-h2");
        Path roDb = tempDir.resolve("ro.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + roDb);
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE ReadOnlyItems (id INTEGER PRIMARY KEY, name TEXT)");
        }

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("erd-edit-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "erd_edit_sqlite",
                    "jdbcUrl", "jdbc:sqlite:" + sqliteDb.toAbsolutePath(),
                    "readOnly", false)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "erd_edit_h2",
                    "jdbcUrl", "jdbc:h2:file:" + h2Db.toAbsolutePath() + ";MODE=PostgreSQL",
                    "username", "sa",
                    "password", "",
                    "driverClassName", "org.h2.Driver",
                    "readOnly", false)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "erd_ro",
                    "jdbcUrl", "jdbc:sqlite:" + roDb.toAbsolutePath(),
                    "readOnly", true)).statusCode());

            try (BrowserContext ctx = browser.newContext(new Browser.NewContextOptions()
                    .setViewportSize(1440, 900)
                    .setColorScheme(ColorScheme.DARK))) {
                Page page = ctx.newPage();
                page.navigate(baseUrl + "/");
                page.waitForSelector("#sql-nav .tree-group[data-group-key='sql:erd_edit_sqlite'] button.sql-erd-open-btn");

                // 1. Open empty SQLite ERD and create first table via empty-state CTA
                page.locator("#sql-nav .tree-group[data-group-key='sql:erd_edit_sqlite'] button.sql-erd-open-btn").click();
                assertThat(page.locator("#erd-viewer-view")).isVisible();
                assertThat(page.locator("#erd-empty-create-table-btn")).isVisible();
                page.locator("#erd-empty-create-table-btn").click();
                assertThat(page.locator("#table-modal")).isVisible();
                page.locator("#table-name-input").fill("Customers");
                page.locator("#table-create-submit").click();
                assertThat(page.locator("#table-modal")).isHidden();
                assertThat(page.locator("#erd-viewer-view")).isVisible();
                page.waitForSelector("#erd-svg [data-erd-entity='Customers']");

                // 2. Select Customers -> + Child Table creates Projects with pre-filled FK
                page.locator("#erd-svg [data-erd-entity='Customers']").click();
                assertThat(page.locator("#erd-ctx-new-child-table-btn")).isVisible();
                page.locator("#erd-ctx-new-child-table-btn").click();
                assertThat(page.locator("#table-modal")).isVisible();
                page.locator("#table-name-input").fill("Projects");
                page.waitForFunction("() => { const s = document.querySelector('#table-fks-list .fk-ref-col'); return s && s.value === 'id'; }");
                page.locator("#table-create-submit").click();
                assertThat(page.locator("#table-modal")).isHidden();
                assertThat(page.locator("#erd-viewer-view")).isVisible();
                page.waitForSelector("#erd-svg [data-erd-entity='Projects']");
                assertEquals(1, page.locator("#erd-svg [data-erd-rel]").count());

                // 3. Create standalone Tags table via toolbar + Table
                page.locator("#erd-new-table-btn").click();
                assertThat(page.locator("#table-modal")).isVisible();
                page.locator("#table-name-input").fill("Tags");
                page.locator("#table-create-submit").click();
                assertThat(page.locator("#table-modal")).isHidden();
                page.waitForSelector("#erd-svg [data-erd-entity='Tags']");
                assertEquals(3, page.locator("#erd-svg [data-erd-entity]").count());

                // 4. Connect FK mode (click-to-connect): Tags -> Projects creates new FK column project_id
                page.locator("#erd-connect-fk-btn").click();
                assertThat(page.locator("#erd-context-bar")).containsText("Connect FK mode");
                page.locator("#erd-svg [data-erd-entity='Tags'] .erd-entity-hdr").click();
                assertThat(page.locator("#erd-context-bar")).containsText("Connect FK from Tags");
                page.locator("#erd-svg [data-erd-entity='Projects'] .erd-entity-hdr").click();
                assertThat(page.locator("#erd-fk-modal")).isVisible();
                assertThat(page.locator("#erd-fk-mode-new-col-btn")).hasAttribute("aria-pressed", "true");
                assertThat(page.locator("#erd-fk-new-col-name")).hasValue("project_id");
                page.locator("#erd-fk-submit-btn").click();
                assertThat(page.locator("#erd-fk-modal")).isHidden();
                page.waitForSelector("#erd-svg [data-erd-rel][data-from='Tags'][data-to='Projects']");
                page.locator("#erd-connect-fk-btn").click(); // Exit connect mode

                // 5. Add nullable column parent_tag_id on Tags from ERD context bar
                page.locator("#erd-svg [data-erd-entity='Tags']").click();
                page.locator("#erd-ctx-add-col-btn").click();
                assertThat(page.locator("#add-column-modal")).isVisible();
                page.locator("#add-col-name").fill("parent_tag_id");
                page.locator("#add-col-type").selectOption("INTEGER");
                page.locator("#add-col-submit").click();
                assertThat(page.locator("#add-column-modal")).isHidden();
                assertThat(page.locator("#erd-viewer-view")).isVisible();
                page.waitForSelector("#erd-svg [data-erd-entity='Tags'] [data-erd-attr='parent_tag_id']");

                // 6. Click FK handle on Tags -> click Tags to create self-referential FK using existing column
                page.locator("#erd-svg [data-erd-entity='Tags']").hover();
                page.locator("#erd-svg [data-erd-fk-handle='Tags']").click();
                assertThat(page.locator("#erd-context-bar")).containsText("Connect FK from Tags");
                page.locator("#erd-svg [data-erd-entity='Tags'] .erd-entity-hdr").click();
                assertThat(page.locator("#erd-fk-modal")).isVisible();
                page.locator("#erd-fk-mode-existing-btn").click();
                page.locator("#erd-fk-existing-host .fk-local-col").selectOption("parent_tag_id");
                page.waitForFunction("() => { const s = document.querySelector('#erd-fk-existing-host .fk-ref-col'); return s && Array.from(s.options).some(o => o.value === 'id'); }");
                page.locator("#erd-fk-existing-host .fk-ref-col").selectOption("id");
                page.locator("#erd-fk-submit-btn").click();
                assertThat(page.locator("#erd-fk-modal")).isHidden();
                page.waitForSelector("#erd-svg [data-erd-rel][data-from='Tags'][data-to='Tags']");
                page.locator("#erd-connect-fk-btn").click(); // Exit connect mode

                // 7. Create composite PK + child tables and link with composite FK via + FK modal
                assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/erd_edit_sqlite/tables", Map.of(
                        "tableName", "TenantRegions",
                        "columns", List.of(
                                Map.of("name", "tenant_id", "datasheetType", "INTEGER", "primaryKey", true, "nullable", false),
                                Map.of("name", "region_code", "datasheetType", "STRING", "primaryKey", true, "nullable", false),
                                Map.of("name", "title", "datasheetType", "STRING", "nullable", false)))).statusCode());
                assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/erd_edit_sqlite/tables", Map.of(
                        "tableName", "RegionalItems",
                        "columns", List.of(
                                Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                                Map.of("name", "tenant_id", "datasheetType", "INTEGER", "nullable", false),
                                Map.of("name", "region_code", "datasheetType", "STRING", "nullable", false)))).statusCode());
                page.locator("#refresh-erd-btn").click();
                page.waitForSelector("#erd-svg [data-erd-entity='RegionalItems']");
                page.locator("#erd-add-fk-btn").click();
                assertThat(page.locator("#erd-fk-modal")).isVisible();
                page.locator("#erd-fk-source-table").selectOption("RegionalItems");
                page.locator("#erd-fk-existing-host .fk-ref-table").selectOption("TenantRegions");
                page.waitForFunction("() => { const s = document.querySelector('#erd-fk-existing-host .fk-ref-col'); return s && Array.from(s.options).some(o => o.value === 'tenant_id'); }");
                page.locator("#erd-fk-existing-host .fk-add-pair-btn").click();
                Locator localSelects = page.locator("#erd-fk-existing-host .fk-local-col");
                Locator refSelects = page.locator("#erd-fk-existing-host .fk-ref-col");
                localSelects.nth(0).selectOption("tenant_id");
                refSelects.nth(0).selectOption("tenant_id");
                localSelects.nth(1).selectOption("region_code");
                refSelects.nth(1).selectOption("region_code");
                page.locator("#erd-fk-submit-btn").click();
                assertThat(page.locator("#erd-fk-modal")).isHidden();
                page.waitForSelector("#erd-svg [data-erd-rel][data-from='RegionalItems'][data-to='TenantRegions']");

                // 8. Select FK edge Tags -> Projects and drop it via context bar
                page.locator("#erd-svg [data-erd-label]").filter(new Locator.FilterOptions().setHasText("project_id")).click();
                assertThat(page.locator("#erd-ctx-drop-fk-btn")).isVisible();
                page.onceDialog(Dialog::accept);
                page.locator("#erd-ctx-drop-fk-btn").click();
                assertThat(page.locator("#erd-svg [data-erd-rel][data-from='Tags'][data-to='Projects']")).hasCount(0);

                // 9. Open Migrations modal from ERD -> verify migrations-only mode + revert DROP_FOREIGN_KEY
                page.locator("#erd-migrations-btn").click();
                assertThat(page.locator("#schema-modal")).isVisible();
                assertThat(page.locator("#schema-tab-btn-structure")).isHidden();
                assertThat(page.locator("#schema-tab-btn-lookups")).isHidden();
                assertThat(page.locator("#schema-drop-table-btn")).isHidden();
                page.waitForSelector("#schema-mig-history-list .migration-card");
                String migText = page.locator("#schema-mig-history-list").textContent();
                assertNotNull(migText, "Expected migration history text");
                assertTrue(migText.contains("CREATE_TABLE") && migText.contains("ADD_COLUMN")
                        && migText.contains("ADD_FOREIGN_KEY") && migText.contains("DROP_FOREIGN_KEY"),
                        "Expected all migration ops in history: " + migText);
                Locator dropFkCard = page.locator("#schema-mig-history-list .migration-card")
                        .filter(new Locator.FilterOptions().setHasText("DROP_FOREIGN_KEY")).first();
                page.onceDialog(Dialog::accept);
                dropFkCard.locator("button", new Locator.LocatorOptions().setHasText("Revert")).click();
                page.waitForSelector("#schema-status-ok:not(.hidden)");
                page.locator("#schema-modal-close").click();
                assertThat(page.locator("#schema-modal")).isHidden();
                page.waitForSelector("#erd-svg [data-erd-rel][data-from='Tags'][data-to='Projects']");

                JsonNode sqliteMigs = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/erd_edit_sqlite/migrations");
                assertTrue(sqliteMigs.path("databaseChangelog").size() >= 6, "Expected Liquibase DATABASECHANGELOG rows: " + sqliteMigs);

                // 10. Switch to H2 database and verify table + child table FK creation via ERD UI
                page.locator("#erd-db-select").selectOption("erd_edit_h2");
                assertThat(page.locator("#erd-empty-create-table-btn")).isVisible();
                page.locator("#erd-empty-create-table-btn").click();
                page.locator("#table-name-input").fill("Accounts");
                page.locator("#table-create-submit").click();
                page.waitForSelector("#erd-svg [data-erd-entity='Accounts']");
                page.locator("#erd-svg [data-erd-entity='Accounts']").click();
                page.locator("#erd-ctx-new-child-table-btn").click();
                page.locator("#table-name-input").fill("Entries");
                page.waitForFunction("() => { const s = document.querySelector('#table-fks-list .fk-ref-col'); return s && s.value === 'id'; }");
                page.locator("#table-create-submit").click();
                page.waitForSelector("#erd-svg [data-erd-entity='Entries']");
                assertEquals(1, page.locator("#erd-svg [data-erd-rel]").count());
                JsonNode h2Migs = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/erd_edit_h2/migrations");
                assertTrue(h2Migs.path("databaseChangelog").size() >= 2, "Expected H2 Liquibase changelog rows: " + h2Migs);

                // 11. Switch to read-only database and verify edit buttons and FK handles are hidden
                page.locator("#erd-db-select").selectOption("erd_ro");
                page.waitForSelector("#erd-svg [data-erd-entity='ReadOnlyItems']");
                assertThat(page.locator("#erd-edit-tools")).isHidden();
                assertEquals(0, page.locator("#erd-svg [data-erd-fk-handle]").count());
            }
        }
    }

    private static boolean segmentsIntersectOrOverlap(double[] a, double[] b) {
        double eps = 0.5;
        boolean aHoriz = Math.abs(a[1] - a[3]) < eps;
        boolean aVert = Math.abs(a[0] - a[2]) < eps;
        boolean bHoriz = Math.abs(b[1] - b[3]) < eps;
        boolean bVert = Math.abs(b[0] - b[2]) < eps;

        double ax1 = Math.min(a[0], a[2]), ax2 = Math.max(a[0], a[2]);
        double ay1 = Math.min(a[1], a[3]), ay2 = Math.max(a[1], a[3]);
        double bx1 = Math.min(b[0], b[2]), bx2 = Math.max(b[0], b[2]);
        double by1 = Math.min(b[1], b[3]), by2 = Math.max(b[1], b[3]);

        if (aHoriz && bVert) {
            double y = (a[1] + a[3]) / 2.0;
            double x = (b[0] + b[2]) / 2.0;
            return x >= ax1 - eps && x <= ax2 + eps && y >= by1 - eps && y <= by2 + eps;
        }
        if (aVert && bHoriz) {
            double x = (a[0] + a[2]) / 2.0;
            double y = (b[1] + b[3]) / 2.0;
            return x >= bx1 - eps && x <= bx2 + eps && y >= ay1 - eps && y <= ay2 + eps;
        }
        if (aHoriz && bHoriz) {
            return Math.abs(a[1] - b[1]) < eps && Math.min(ax2, bx2) > Math.max(ax1, bx1) + eps;
        }
        if (aVert && bVert) {
            return Math.abs(a[0] - b[0]) < eps && Math.min(ay2, by2) > Math.max(ay1, by1) + eps;
        }
        // General segment fallback via orientation tests
        double d1 = cross(b[0], b[1], b[2], b[3], a[0], a[1]);
        double d2 = cross(b[0], b[1], b[2], b[3], a[2], a[3]);
        double d3 = cross(a[0], a[1], a[2], a[3], b[0], b[1]);
        double d4 = cross(a[0], a[1], a[2], a[3], b[2], b[3]);
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0))
                && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
    }

    private static double cross(double ax, double ay, double bx, double by, double cx, double cy) {
        return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
    }

    private static void assertNoEdgesThroughBoxes(JsonNode layout, String label) {
        double inset = 1.0;
        for (JsonNode edge : layout.path("edges")) {
            String relId = edge.path("relationshipId").asText();
            JsonNode pts = edge.path("points");
            for (int i = 0; i < pts.size() - 1; i++) {
                double x1 = pts.get(i).path("x").asDouble();
                double y1 = pts.get(i).path("y").asDouble();
                double x2 = pts.get(i + 1).path("x").asDouble();
                double y2 = pts.get(i + 1).path("y").asDouble();
                double sx1 = Math.min(x1, x2), sx2 = Math.max(x1, x2);
                double sy1 = Math.min(y1, y2), sy2 = Math.max(y1, y2);
                for (JsonNode box : layout.path("boxes")) {
                    String name = box.path("entityName").asText();
                    double bx1 = box.path("x").asDouble() + inset;
                    double by1 = box.path("y").asDouble() + inset;
                    double bx2 = box.path("x").asDouble() + box.path("width").asDouble() - inset;
                    double by2 = box.path("y").asDouble() + box.path("height").asDouble() - inset;
                    boolean hits;
                    if (Math.abs(x1 - x2) < 0.5) {
                        double x = (x1 + x2) / 2.0;
                        hits = x > bx1 && x < bx2 && sy2 > by1 && sy1 < by2;
                    } else if (Math.abs(y1 - y2) < 0.5) {
                        double y = (y1 + y2) / 2.0;
                        hits = y > by1 && y < by2 && sx2 > bx1 && sx1 < bx2;
                    } else {
                        hits = sx2 > bx1 && sx1 < bx2 && sy2 > by1 && sy1 < by2;
                    }
                    assertFalse(hits, label + ": edge " + relId + " passes through box " + name
                            + " segment=(" + x1 + "," + y1 + ")->(" + x2 + "," + y2 + ")");
                }
            }
        }
    }

    private static String extractDocxText(XWPFDocument docx) {
        StringBuilder sb = new StringBuilder();
        docx.getParagraphs().forEach(p -> sb.append(p.getText()).append('\n'));
        for (XWPFTable t : docx.getTables()) {
            sb.append(t.getText()).append('\n');
        }
        return sb.toString();
    }

    private static double readZoom(Page page) {
        String raw = page.locator("#erd-svg").getAttribute("data-zoom");
        assertNotNull(raw, "Expected data-zoom attribute on #erd-svg");
        return Double.parseDouble(raw);
    }

    private static int countDrawnImagesWithinPageBounds(PDDocument doc, String label) throws IOException {
        int total = 0;
        for (PDPage page : doc.getPages()) {
            PDRectangle mb = page.getMediaBox();
            int[] cnt = {0};
            new PDFGraphicsStreamEngine(page) {
                @Override
                public void drawImage(PDImage pdImage) {
                    if (!(pdImage instanceof PDImageXObject)) {
                        return;
                    }
                    Matrix ctm = getGraphicsState().getCurrentTransformationMatrix();
                    float x = ctm.getTranslateX();
                    float y = ctm.getTranslateY();
                    float w = Math.abs(ctm.getScalingFactorX());
                    float h = Math.abs(ctm.getScalingFactorY());
                    assertTrue(x >= -1.0f && y >= -1.0f
                                    && x + w <= mb.getWidth() + 1.0f
                                    && y + h <= mb.getHeight() + 1.0f,
                            label + ": image outside page bounds (" + x + "," + y + " " + w + "x" + h
                                    + " vs " + mb.getWidth() + "x" + mb.getHeight() + ")");
                    cnt[0]++;
                }

                @Override public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {}
                @Override public void clip(int windingRule) {}
                @Override public void moveTo(float x, float y) {}
                @Override public void lineTo(float x, float y) {}
                @Override public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {}
                @Override public Point2D getCurrentPoint() { return new Point2D.Float(0, 0); }
                @Override public void closePath() {}
                @Override public void endPath() {}
                @Override public void strokePath() {}
                @Override public void fillPath(int windingRule) {}
                @Override public void fillAndStrokePath(int windingRule) {}
                @Override public void shadingFill(COSName shadingName) {}
            }.processPage(page);
            total += cnt[0];
        }
        return total;
    }

    private static void assertValidDocxStructure(byte[] docxBytes, String label) throws Exception {
        byte[] stylesXml = null;
        byte[] docXml = null;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(docxBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("word/styles.xml".equals(entry.getName())) {
                    stylesXml = zis.readAllBytes();
                } else if ("word/document.xml".equals(entry.getName())) {
                    docXml = zis.readAllBytes();
                }
            }
        }
        assertNotNull(stylesXml, label + ": missing word/styles.xml");
        assertNotNull(docXml, label + ": missing word/document.xml");

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document dom = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(docXml));
        Element body = (Element) dom.getElementsByTagNameNS("*", "body").item(0);
        assertNotNull(body);
        Element lastElem = null;
        for (int i = 0; i < body.getChildNodes().getLength(); i++) {
            Node n = body.getChildNodes().item(i);
            if (n instanceof Element el) {
                lastElem = el;
            }
        }
        assertNotNull(lastElem);
        assertEquals("sectPr", lastElem.getLocalName(), label + ": <w:sectPr> must be last");

        Set<Long> docPrIds = new HashSet<>();
        NodeList docPrs = dom.getElementsByTagNameNS("*", "docPr");
        for (int i = 0; i < docPrs.getLength(); i++) {
            long id = Long.parseLong(((Element) docPrs.item(i)).getAttribute("id"));
            assertTrue(id >= 1 && docPrIds.add(id), label + ": invalid/duplicate docPr id " + id);
        }
        Set<Long> cNvPrIds = new HashSet<>();
        NodeList cNvPrs = dom.getElementsByTagNameNS("*", "cNvPr");
        for (int i = 0; i < cNvPrs.getLength(); i++) {
            long id = Long.parseLong(((Element) cNvPrs.item(i)).getAttribute("id"));
            assertTrue(id >= 1 && cNvPrIds.add(id), label + ": invalid/duplicate cNvPr id " + id);
        }
    }

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> resp = getString(http, url);
        assertEquals(200, resp.statusCode(), url + ": " + resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> getString(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> getAuthString(HttpClient http, String url, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + token)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<byte[]> getBytes(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Map<String, Object> body) throws Exception {
        return postString(http, url, body);
    }

    private static HttpResponse<String> postString(HttpClient http, String url, Map<String, Object> body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postAuthJson(HttpClient http, String url, String token, Map<String, Object> body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<byte[]> postBytes(HttpClient http, String url, Map<String, Object> body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }
}
