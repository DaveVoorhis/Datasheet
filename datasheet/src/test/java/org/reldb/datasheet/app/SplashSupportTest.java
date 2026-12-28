package org.reldb.datasheet.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.server.SiteEngineServer;
import org.reldb.datasheet.server.StartupProgress;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.form.FormColumn;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormRow;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SplashSupportTest {

    @TempDir
    Path tempDir;

    @Test
    void rendersSplashPngsForDatasheetCustomIconAndGeneratedSvgIcon() throws Exception {
        // 1. Default Datasheet splash (1x and @2x)
        SplashSupport.SplashConfig dsCfg = SplashSupport.resolveForDatasheet();
        assertTrue(dsCfg.enabled());
        assertEquals("The Datasheet", dsCfg.title());
        assertPngDimensions(SplashSupport.renderSplashPng(dsCfg, SplashSupport.DEFAULT_WIDTH, SplashSupport.DEFAULT_HEIGHT),
                SplashSupport.DEFAULT_WIDTH, SplashSupport.DEFAULT_HEIGHT);
        assertPngDimensions(SplashSupport.renderSplashPng(dsCfg, SplashSupport.RETINA_WIDTH, SplashSupport.RETINA_HEIGHT),
                SplashSupport.RETINA_WIDTH, SplashSupport.RETINA_HEIGHT);

        // 2. App with auto-generated SVG icon and custom splash colors/message
        ApplicationIconSupport.GeneratedIcon gen = ApplicationIconSupport.generateIcon(
                "ops-app", "Operations", "Ops console",
                new ApplicationIconSupport.IconSpec("badge", "rounded", "boxes", "OP", "#1D4ED8", "#06B6D4", null));
        ApplicationDefinition svgApp = new ApplicationDefinition(
                "ops-app", "Operations", "Ops console", "2.1.0", "home", List.of("home"),
                true, false,
                Map.of(
                        SplashSupport.PROP_SPLASH_MESSAGE, "Warming up operations…",
                        SplashSupport.PROP_SPLASH_BACKGROUND_COLOR, "#f8fafc",
                        SplashSupport.PROP_SPLASH_ACCENT_COLOR, "#0284c7"
                ),
                gen.dataUri(), null, null);
        SplashSupport.SplashConfig svgCfg = SplashSupport.resolveForApplication(svgApp);
        assertEquals("Warming up operations…", svgCfg.message());
        assertEquals("#f8fafc", svgCfg.backgroundColor());
        assertEquals("#0284c7", svgCfg.accentColor());
        assertTrue(svgCfg.customBackgroundColor());
        assertTrue(svgCfg.customAccentColor());
        assertPngDimensions(SplashSupport.renderSplashPng(svgCfg, SplashSupport.DEFAULT_WIDTH, SplashSupport.DEFAULT_HEIGHT),
                SplashSupport.DEFAULT_WIDTH, SplashSupport.DEFAULT_HEIGHT);

        // 3. App with custom raster PNG icon and overlay repainting
        BufferedImage iconImg = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D ig = iconImg.createGraphics();
        ig.setColor(new Color(0x10, 0xB9, 0x81));
        ig.fillRect(0, 0, 64, 64);
        ig.dispose();
        ByteArrayOutputStream iconOut = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(iconImg, "png", iconOut));
        String pngUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(iconOut.toByteArray());
        ApplicationDefinition pngApp = new ApplicationDefinition(
                "inv-app", "Inventory", null, "1.0.0", "home", List.of("home"),
                true, false, Map.of(), pngUri, null, null);
        SplashSupport.SplashConfig pngCfg = SplashSupport.resolveForApplication(pngApp);
        byte[] rendered = SplashSupport.renderSplashPng(pngCfg, SplashSupport.DEFAULT_WIDTH, SplashSupport.DEFAULT_HEIGHT);
        BufferedImage canvas = ImageIO.read(new ByteArrayInputStream(rendered));
        Graphics2D cg = canvas.createGraphics();
        try {
            SplashSupport.paintStatusOverlay(cg, canvas.getWidth(), canvas.getHeight(), pngCfg,
                    new StartupProgress(true, "Seeding…").snapshot(), 0.45f);
        } finally {
            cg.dispose();
        }
        assertEquals(SplashSupport.DEFAULT_WIDTH, canvas.getWidth());
        assertEquals(SplashSupport.DEFAULT_HEIGHT, canvas.getHeight());
    }

    @Test
    void resolvePreStartupFollowsManifestSeedSysPropAndDefaultPrecedence() throws Exception {
        // Fallback to Datasheet default
        SiteConfig defaultCfg = new SiteConfig("c1", "127.0.0.1", 0, tempDir.resolve("empty-data"), false, null);
        assertEquals("The Datasheet", SplashSupport.resolvePreStartup(defaultCfg, null, new Properties()).title());

        // datasheet.app.name fallback
        Properties appNameProps = new Properties();
        appNameProps.setProperty("datasheet.app.name", "Field Tracker");
        SplashSupport.SplashConfig propCfg = SplashSupport.resolvePreStartup(defaultCfg, null, appNameProps);
        assertEquals("Field Tracker", propCfg.title());
        assertTrue(propCfg.standaloneApp());

        // Uncompressed seedDir/application.json beats datasheet.app.name
        Path seedDir = tempDir.resolve("seed-bundle");
        Files.createDirectories(seedDir);
        Files.writeString(seedDir.resolve("application.json"), """
                {
                  "application": {
                    "id": "orders-portal",
                    "name": "Orders Portal",
                    "description": "Seeded portal",
                    "version": "1.2.3",
                    "homeFormId": "home",
                    "formIds": ["home"],
                    "properties": { "splashMessage": "Booting Orders…" }
                  }
                }
                """);
        SiteConfig saCfg = defaultCfg.withStandaloneApp("orders-portal");
        SplashSupport.SplashConfig seedCfg = SplashSupport.resolvePreStartup(saCfg, seedDir, appNameProps);
        assertEquals("Orders Portal", seedCfg.title());
        assertEquals("Booting Orders…", seedCfg.message());

        // Existing dataDir active datasheet manifest.json beats seedDir
        Path dataDir = tempDir.resolve("active-data");
        Path dsDir = dataDir.resolve("datasheets").resolve("prod");
        Files.createDirectories(dsDir);
        Files.writeString(dataDir.resolve("datasheets").resolve("active.txt"), "prod");
        Files.writeString(dsDir.resolve("manifest.json"), """
                {
                  "id": "prod",
                  "name": "Production",
                  "applications": [
                    {
                      "id": "orders-portal",
                      "name": "Orders Portal Live",
                      "version": "2.0.0",
                      "homeFormId": "home",
                      "formIds": ["home"],
                      "properties": { "splashMessage": "Resuming live workspace…" }
                    }
                  ]
                }
                """);
        SiteConfig liveCfg = new SiteConfig("c1", "127.0.0.1", 0, dataDir, false, null).withStandaloneApp("orders-portal");
        SplashSupport.SplashConfig manifestCfg = SplashSupport.resolvePreStartup(liveCfg, seedDir, appNameProps);
        assertEquals("Orders Portal Live", manifestCfg.title());
        assertEquals("Resuming live workspace…", manifestCfg.message());
    }

    @Test
    void cliMainGenerates1xAnd2xSplashPngs() throws Exception {
        Path outDir = tempDir.resolve("cli-splash");
        SplashSupport.main(new String[]{
                "--out-dir", outDir.toString(),
                "--app-name", "CLI Demo App",
                "--version", "3.4.5"
        });
        assertTrue(Files.isRegularFile(outDir.resolve("splash.png")));
        assertTrue(Files.isRegularFile(outDir.resolve("splash@2x.png")));
        assertPngDimensions(Files.readAllBytes(outDir.resolve("splash.png")),
                SplashSupport.DEFAULT_WIDTH, SplashSupport.DEFAULT_HEIGHT);
        assertPngDimensions(Files.readAllBytes(outDir.resolve("splash@2x.png")),
                SplashSupport.RETINA_WIDTH, SplashSupport.RETINA_HEIGHT);
    }

    @Test
    void exportedBundleAndStandaloneZipsIncludeSplashAssetsAndConditionalLauncherFlag() throws Exception {
        Path fakeEngineJar = tempDir.resolve("fake-engine.jar");
        Files.writeString(fakeEngineJar, "placeholder");
        String prevProp = System.getProperty("datasheet.engine.jar");
        System.setProperty("datasheet.engine.jar", fakeEngineJar.toString());

        SiteConfig config = new SiteConfig("pkg-splash-cell", "127.0.0.1", 0, tempDir.resolve("pkg-data"), false, null);
        try (SiteEngineServer server = new SiteEngineServer(config)) {
            server.start();
            FormDefinition homeForm = new FormDefinition(
                    "home-form", "Home", null, null, null, false,
                    List.of(FormColumn.fr(1)), List.of(FormRow.auto()), List.of(), Map.of());
            server.getFormService().saveForm(homeForm);
            ApplicationDefinition app = new ApplicationDefinition(
                    "splash-app", "Splash App", "Demo splash", "1.0.0",
                    "home-form", List.of("home-form"), true, false, Map.of());
            server.getApplicationService().saveApplication(app);

            ApplicationPackageService.BundlePackage bundle =
                    server.getApplicationPackageService().exportBundleZip("splash-app", true);
            Map<String, byte[]> bundleEntries = readZipEntries(bundle.zipBytes());
            assertTrue(bundleEntries.containsKey("splash.png"));
            assertTrue(bundleEntries.containsKey("splash@2x.png"));
            assertPngDimensions(bundleEntries.get("splash.png"),
                    SplashSupport.DEFAULT_WIDTH, SplashSupport.DEFAULT_HEIGHT);

            ApplicationPackageService.StandalonePackage standalone =
                    server.getApplicationPackageService().exportStandaloneZip("splash-app", true);
            Map<String, byte[]> saEntries = readZipEntries(standalone.zipBytes());
            String prefix = "splash-app-1.0.0/";
            assertTrue(saEntries.containsKey(prefix + "lib/splash.png"));
            assertTrue(saEntries.containsKey(prefix + "lib/splash@2x.png"));
            assertTrue(saEntries.containsKey(prefix + "lib/seed-data/splash.png"));
            assertTrue(saEntries.containsKey(prefix + "THIRD-PARTY-NOTICES.txt"));

            String readme = new String(saEntries.get(prefix + "README.txt"), StandardCharsets.UTF_8);
            assertTrue(readme.contains("THIRD-PARTY-NOTICES.txt"));

            String runSh = new String(saEntries.get(prefix + "run.sh"), StandardCharsets.UTF_8);
            String runServerSh = new String(saEntries.get(prefix + "run-server.sh"), StandardCharsets.UTF_8);
            String runCmd = new String(saEntries.get(prefix + "run.cmd"), StandardCharsets.UTF_8);
            String runServerCmd = new String(saEntries.get(prefix + "run-server.cmd"), StandardCharsets.UTF_8);

            assertTrue(runSh.contains("-splash:\"$DIR/lib/splash.png\""));
            assertTrue(runSh.contains("--no-splash"));
            assertFalse(runServerSh.contains("-splash:"));
            assertTrue(runCmd.contains("-splash:lib\\splash.png"));
            assertTrue(runCmd.contains("--no-splash"));
            assertFalse(runServerCmd.contains("-splash:"));
        } finally {
            if (prevProp == null) {
                System.clearProperty("datasheet.engine.jar");
            } else {
                System.setProperty("datasheet.engine.jar", prevProp);
            }
        }
    }

    private static void assertPngDimensions(byte[] pngBytes, int expectedW, int expectedH) throws Exception {
        assertNotNull(pngBytes);
        assertTrue(pngBytes.length > 0);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(pngBytes));
        assertNotNull(img);
        assertEquals(expectedW, img.getWidth());
        assertEquals(expectedH, img.getHeight());
    }

    private static Map<String, byte[]> readZipEntries(byte[] zipBytes) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    entries.put(entry.getName(), zis.readAllBytes());
                }
                zis.closeEntry();
            }
        }
        return entries;
    }
}
