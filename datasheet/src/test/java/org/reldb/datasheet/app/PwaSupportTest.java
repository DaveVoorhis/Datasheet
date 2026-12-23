package org.reldb.datasheet.app;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.form.FormColumn;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormRow;
import org.reldb.datasheet.report.ReportDefinition;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PwaSupportTest {

    @Test
    void rasterizesMaskablePngIconsWithOpaqueCornersAndExtractsIcoPngFrames() throws Exception {
        ApplicationIconSupport.GeneratedIcon gen = ApplicationIconSupport.generateIcon(
                "ops-portal", "Operations Portal", "Order management",
                new ApplicationIconSupport.IconSpec("badge", "rounded", "boxes", "OP", "#1D4ED8", "#06B6D4", null));

        for (int size : List.of(192, 512)) {
            byte[] maskable = ApplicationIconSupport.rasterizeToPng(gen.dataUri(), size, true).orElseThrow();
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(maskable));
            assertNotNull(img);
            assertEquals(size, img.getWidth());
            assertEquals(size, img.getHeight());
            int topLeftAlpha = (img.getRGB(0, 0) >>> 24) & 0xFF;
            int bottomRightAlpha = (img.getRGB(size - 1, size - 1) >>> 24) & 0xFF;
            assertEquals(255, topLeftAlpha);
            assertEquals(255, bottomRightAlpha);
        }

        // Transparent-corner uploaded PNG gets dark opaque backdrop when maskable=true
        BufferedImage transparentPng = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = transparentPng.createGraphics();
        g.setColor(new Color(0x22, 0xC5, 0x5E, 255));
        g.fillRect(16, 16, 32, 32);
        g.dispose();
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(transparentPng, "png", pngOut));
        String pngUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(pngOut.toByteArray());

        byte[] rasterMask = ApplicationIconSupport.rasterizeToPng(pngUri, 192, true).orElseThrow();
        BufferedImage rasterMaskImg = ImageIO.read(new ByteArrayInputStream(rasterMask));
        assertEquals(0xFF0F172A, rasterMaskImg.getRGB(0, 0));
        assertEquals(0xFF22C55E, rasterMaskImg.getRGB(96, 96));

        // ICO with PNG frame can be rasterized directly to PNG
        byte[] icoBytes = wrapSinglePngIco(pngOut.toByteArray());
        String icoUri = "data:image/x-icon;base64," + Base64.getEncoder().encodeToString(icoBytes);
        byte[] icoToPng = ApplicationIconSupport.rasterizeToPng(icoUri, 192, false).orElseThrow();
        BufferedImage icoImg = ImageIO.read(new ByteArrayInputStream(icoToPng));
        assertEquals(192, icoImg.getWidth());
        assertEquals(192, icoImg.getHeight());
        assertEquals(0xFF22C55E, icoImg.getRGB(96, 96));

        // Arbitrary custom SVG without metadata falls back to deterministic generated PNG for PWA
        String customSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\"><circle cx=\"12\" cy=\"12\" r=\"10\"/></svg>";
        String customSvgUri = "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(customSvg.getBytes(StandardCharsets.UTF_8));
        ApplicationDefinition customApp = new ApplicationDefinition(
                "custom-svg-app", "Custom SVG App", "Custom icon", "1.0.0",
                "home-form", List.of("home-form"), true, false, Map.of(), customSvgUri, null, null);
        byte[] fallbackPng = ApplicationIconSupport.rasterizeAppIconForPwa(customApp, 192, true, null);
        BufferedImage fallbackImg = ImageIO.read(new ByteArrayInputStream(fallbackPng));
        assertEquals(192, fallbackImg.getWidth());
        assertEquals(255, (fallbackImg.getRGB(0, 0) >>> 24) & 0xFF);
    }

    @Test
    void buildsWorkbenchHostedAndStandaloneManifestsServiceWorkersAndHtmlMetadata() {
        Map<String, Object> wb = PwaSupport.buildDatasheetManifest();
        assertEquals("/", wb.get("id"));
        assertEquals("/", wb.get("start_url"));
        assertEquals("/", wb.get("scope"));
        assertEquals("The Datasheet", wb.get("name"));
        assertEquals("Datasheet", wb.get("short_name"));
        assertEquals("standalone", wb.get("display"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> wbIcons = (List<Map<String, Object>>) wb.get("icons");
        assertTrue(wbIcons.stream().anyMatch(i -> "/icons/datasheet-icon-192.png".equals(i.get("src"))));
        assertTrue(wbIcons.stream().anyMatch(i -> "maskable".equals(i.get("purpose"))));
        assertTrue(wb.containsKey("protocol_handlers"));

        ApplicationDefinition app = new ApplicationDefinition(
                "field-ops",
                "Field Operations & Maintenance Console",
                "Work with <orders> & $totals",
                "2.4.1",
                "home-orders",
                List.of("home-orders", "stock-audit"),
                List.of("exec-report"),
                true,
                false,
                Map.of(
                        PwaSupport.PROP_SHORT_NAME, "FieldOps",
                        PwaSupport.PROP_DISPLAY, "minimal-ui",
                        PwaSupport.PROP_THEME_COLOR, "#1E40AF",
                        PwaSupport.PROP_BACKGROUND_COLOR, "#0B1120",
                        PwaSupport.PROP_CATEGORIES, List.of("operations", "logistics")
                ),
                null, null, null, List.of(), null, null);

        FormDefinition homeForm = new FormDefinition(
                "home-orders", "Home Orders", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()), List.of(), Map.of());
        FormDefinition auditForm = new FormDefinition(
                "stock-audit", "Stock Audit", null, null, null, false,
                List.of(FormColumn.fr(1)), List.of(FormRow.auto()), List.of(), Map.of());
        ReportDefinition report = new ReportDefinition(
                "exec-report", "Executive Report", null, null, "inv", "Orders",
                null, null, null, null, null,
                List.of(), List.of(), List.of(), List.of(), null, Map.of(), null, null);
        ApplicationService.ResolvedApplicationForms resolved = new ApplicationService.ResolvedApplicationForms(
                List.of("home-orders", "stock-audit"),
                List.of("home-orders", "stock-audit"),
                List.of("home-orders", "stock-audit"),
                List.of(homeForm, auditForm),
                java.util.Set.of(),
                List.of("exec-report"),
                List.of("exec-report"),
                List.of(report));

        // Hosted subpath manifest with shortcuts
        Map<String, Object> hosted = PwaSupport.buildApplicationManifest("default", app, resolved, false, true);
        assertEquals("/datasheets/default/apps/field-ops", hosted.get("id"));
        assertEquals("/datasheets/default/apps/field-ops", hosted.get("start_url"));
        assertEquals("/datasheets/default/apps/field-ops", hosted.get("scope"));
        assertEquals("FieldOps", hosted.get("short_name"));
        assertEquals("minimal-ui", hosted.get("display"));
        assertEquals("#1e40af", hosted.get("theme_color"));
        assertEquals("#0b1120", hosted.get("background_color"));
        assertEquals(List.of("operations", "logistics"), hosted.get("categories"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> shortcuts = (List<Map<String, Object>>) hosted.get("shortcuts");
        assertEquals(3, shortcuts.size());
        assertEquals("/datasheets/default/apps/field-ops/forms/home-orders", shortcuts.get(0).get("url"));
        assertEquals("/datasheets/default/apps/field-ops/reports/exec-report", shortcuts.get(2).get("url"));

        // Hosted manifest without shortcuts (unauthenticated IAM)
        Map<String, Object> unauth = PwaSupport.buildApplicationManifest("default", app, resolved, false, false);
        assertFalse(unauth.containsKey("shortcuts"));

        // Standalone root-scope manifest + fallback validation for invalid PWA properties
        ApplicationDefinition badPropsApp = new ApplicationDefinition(
                "simple-app",
                "Very Long Application Title Beyond Limit",
                null,
                "1.0.0",
                "home-orders",
                List.of("home-orders"),
                true,
                false,
                Map.of(
                        PwaSupport.PROP_DISPLAY, "bogus-mode",
                        PwaSupport.PROP_THEME_COLOR, "not-a-hex"
                ));
        Map<String, Object> standalone = PwaSupport.buildApplicationManifest("default", badPropsApp, resolved, true, true);
        assertEquals("/", standalone.get("id"));
        assertEquals("/", standalone.get("start_url"));
        assertEquals("/", standalone.get("scope"));
        assertEquals("standalone", standalone.get("display"));
        assertEquals("#0f172a", standalone.get("theme_color"));
        assertTrue(String.valueOf(standalone.get("short_name")).length() <= 16);

        // HTML injection preserves favicon and escapes special characters ($ and < > &)
        String templateHtml = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                    <title>Datasheet Application</title>
                    <meta id="app-runner-meta-description" name="description" content="Default">
                    <meta id="app-runner-meta-app-name" name="application-name" content="Default">
                    <meta id="app-runner-meta-theme-color" name="theme-color" content="#0f172a" data-theme-color-auto="true">
                    <meta id="app-runner-meta-apple-title" name="apple-mobile-web-app-title" content="Datasheet">
                    <link id="app-runner-manifest" rel="manifest" href="/manifest.webmanifest">
                    <link id="app-runner-apple-touch-icon" rel="apple-touch-icon" sizes="180x180" href="/icons/datasheet-icon-180.png">
                    <link id="app-runner-favicon" rel="icon" href="favicon.ico" sizes="any">
                </head>
                </html>
                """;
        String injectedHosted = PwaSupport.injectAppShellMetadata(templateHtml, "default", app, false);
        assertTrue(injectedHosted.contains("data-pwa-datasheet-id=\"default\""));
        assertTrue(injectedHosted.contains("data-pwa-app-id=\"field-ops\""));
        assertTrue(injectedHosted.contains("data-pwa-sw-url=\"/datasheets/default/apps/field-ops/sw.js\""));
        assertTrue(injectedHosted.contains("data-pwa-sw-scope=\"/datasheets/default/apps/field-ops\""));
        assertTrue(injectedHosted.contains("<title>Field Operations &amp; Maintenance Console</title>"));
        assertTrue(injectedHosted.contains("Work with &lt;orders&gt; &amp; $totals"));
        assertTrue(injectedHosted.contains("data-theme-color-custom=\"#1e40af\""));
        assertFalse(injectedHosted.contains("data-theme-color-auto=\"true\""));
        assertTrue(injectedHosted.contains("href=\"/datasheets/default/apps/field-ops/manifest.webmanifest\""));
        assertTrue(injectedHosted.contains("<link id=\"app-runner-favicon\" rel=\"icon\" href=\"favicon.ico\" sizes=\"any\">"));

        // Service Worker scripts have distinct cache prefixes, precache header, and /api/ bypass
        String wbSw = PwaSupport.buildWorkbenchServiceWorker("0.1.0");
        String appSwHosted = PwaSupport.buildApplicationServiceWorker("default", app, false, "0.1.0");
        String appSwStandalone = PwaSupport.buildApplicationServiceWorker("default", app, true, "0.1.0");
        assertNotEquals(wbSw, appSwHosted);
        assertTrue(wbSw.contains("datasheet-workbench-"));
        assertTrue(wbSw.contains("url.pathname.startsWith(\"/api/\")"));
        assertTrue(wbSw.contains("X-Datasheet-SW-Precache"));
        assertTrue(appSwHosted.contains("datasheet-app-default-field-ops-"));
        assertTrue(appSwHosted.contains("\"/datasheets/default/apps/field-ops\""));
        assertTrue(appSwStandalone.contains("\"/\""));
        assertTrue(appSwStandalone.contains("\"/manifest.webmanifest\""));
        assertTrue(wbSw.contains("/api/v1/startup-status"));

        // Full template with Layer 2 splash markup receives branded title, subtitle, colors, icon & hidden toggle
        String splashTemplate = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                    <title>Datasheet Application</title>
                </head>
                <body>
                    <div id="app-boot-splash" class="boot-splash" role="status" aria-live="polite" aria-label="Loading application">
                        <div class="boot-splash-card">
                            <div class="boot-splash-logo"><img id="app-boot-splash-icon" src="logo.svg" alt="Application icon"></div>
                            <div id="app-boot-splash-title" class="boot-splash-title">Datasheet Application</div>
                            <div id="app-boot-splash-subtitle" class="boot-splash-subtitle">Loading application…</div>
                        </div>
                    </div>
                </body>
                </html>
                """;
        ApplicationDefinition splashApp = new ApplicationDefinition(
                "brand-app",
                "Brand & Co",
                "Branded desc",
                "1.0.0",
                "home-orders",
                List.of("home-orders"),
                true,
                false,
                Map.of(
                        SplashSupport.PROP_SPLASH_MESSAGE, "Opening Brand & Co…",
                        SplashSupport.PROP_SPLASH_BACKGROUND_COLOR, "#0b1120",
                        SplashSupport.PROP_SPLASH_ACCENT_COLOR, "#22c55e"
                ));
        String injectedSplash = PwaSupport.injectAppShellMetadata(splashTemplate, "default", splashApp, false);
        assertTrue(injectedSplash.contains("--splash-bg:#0b1120;"));
        assertTrue(injectedSplash.contains("--splash-accent:#22c55e;"));
        assertTrue(injectedSplash.contains("<div id=\"app-boot-splash-title\" class=\"boot-splash-title\">Brand &amp; Co</div>"));
        assertTrue(injectedSplash.contains("Opening Brand &amp; Co…"));
        assertTrue(injectedSplash.contains("src=\"/logo.svg\""));

        ApplicationDefinition disabledSplashApp = new ApplicationDefinition(
                "nosplash-app",
                "No Splash",
                null,
                "1.0.0",
                "home-orders",
                List.of("home-orders"),
                true,
                false,
                Map.of(SplashSupport.PROP_SPLASH_ENABLED, false));
        String injectedHidden = PwaSupport.injectAppShellMetadata(splashTemplate, "default", disabledSplashApp, true);
        assertTrue(injectedHidden.contains("class=\"boot-splash hidden\""));
    }

    private static byte[] wrapSinglePngIco(byte[] pngBytes) {
        ByteBuffer buf = ByteBuffer.allocate(6 + 16 + pngBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0);
        buf.putShort((short) 1);
        buf.putShort((short) 1);
        buf.put((byte) 64);
        buf.put((byte) 64);
        buf.put((byte) 0);
        buf.put((byte) 0);
        buf.putShort((short) 1);
        buf.putShort((short) 32);
        buf.putInt(pngBytes.length);
        buf.putInt(22);
        buf.put(pngBytes);
        return buf.array();
    }
}
