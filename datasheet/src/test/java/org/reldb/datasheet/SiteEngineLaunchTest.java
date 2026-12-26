package org.reldb.datasheet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.app.SplashSupport;
import org.reldb.datasheet.config.SiteConfig;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.EarlyStartupHttpHost;
import org.reldb.datasheet.server.SeedDataInitializer;
import org.reldb.datasheet.server.StartupProgress;

class SiteEngineLaunchTest {

    @Test
    void cellConfigResolvesCliEnvSysPropAndPackagedDefaults(@TempDir Path tempDir) {
        Properties props = new Properties();
        props.setProperty("user.home", tempDir.toString());
        props.setProperty("datasheet.packaged", "true");
        props.setProperty("datasheet.app.name", "Datasheet");
        props.setProperty("datasheet.port", "9090");

        SiteConfig defaultPackaged = SiteConfig.from(new String[0], Map.of(), props);
        assertEquals(tempDir.resolve(".datasheet-data"), defaultPackaged.dataDir());
        assertEquals(9090, defaultPackaged.port());
        assertTrue(defaultPackaged.bootstrapDemo());

        // Custom standalone datasheet app gets isolated default directory under ~/.datasheet-apps/<name>
        props.setProperty("datasheet.app.name", "Inventory Tracker");
        SiteConfig customApp = SiteConfig.from(new String[0], Map.of(), props);
        assertEquals(tempDir.resolve(".datasheet-apps").resolve("Inventory-Tracker"), customApp.dataDir());

        // CLI arguments take precedence over environment variables and system properties
        SiteConfig cliOverride = SiteConfig.from(
                new String[]{"--data-dir", "/tmp/cli-data", "--port=7070", "--host", "127.0.0.1", "--site-id", "app-cell", "--no-bootstrap"},
                Map.of("DATASHEET_DATA_DIR", "/tmp/env-data", "DATASHEET_PORT", "8888", "DATASHEET_BOOTSTRAP_DEMO", "true"),
                props);
        assertEquals(Path.of("/tmp/cli-data"), cliOverride.dataDir());
        assertEquals(7070, cliOverride.port());
        assertEquals("127.0.0.1", cliOverride.host());
        assertEquals("app-cell", cliOverride.siteId());
        assertFalse(cliOverride.bootstrapDemo());
    }

    @Test
    void siteConfigSupportsLegacyCellIdFlagEnvAndPrecedence() {
        Properties emptyProps = new Properties();

        // Legacy --cell-id flag still works
        SiteConfig fromLegacyFlag = SiteConfig.from(new String[]{"--cell-id", "legacy-flag-site"}, Map.of(), emptyProps);
        assertEquals("legacy-flag-site", fromLegacyFlag.siteId());

        // --site-id takes precedence over --cell-id
        SiteConfig siteWins = SiteConfig.from(
                new String[]{"--cell-id", "legacy-id", "--site-id", "canonical-id"}, Map.of(), emptyProps);
        assertEquals("canonical-id", siteWins.siteId());

        // Legacy DATASHEET_CELL_ID env fallback works; DATASHEET_SITE_ID takes precedence
        SiteConfig fromLegacyEnv = SiteConfig.from(new String[0], Map.of("DATASHEET_CELL_ID", "legacy-env-site"), emptyProps);
        assertEquals("legacy-env-site", fromLegacyEnv.siteId());

        SiteConfig siteEnvWins = SiteConfig.from(
                new String[0],
                Map.of("DATASHEET_CELL_ID", "legacy-env", "DATASHEET_SITE_ID", "canonical-env"),
                emptyProps);
        assertEquals("canonical-env", siteEnvWins.siteId());
    }

    @Test
    void unpackagedDefaultRemainsRelativeDotDatasheetData() {
        assertNotNull(SiteConfig.fromEnvironment());
        Properties props = new Properties();
        props.setProperty("user.home", "/Users/example");

        SiteConfig config = SiteConfig.from(new String[0], Map.of(), props);
        assertEquals(Path.of(".datasheet-data"), config.dataDir());
        assertFalse(SiteConfig.hasExplicitPort(new String[0], Map.of(), props));
        assertTrue(SiteConfig.hasExplicitPort(new String[]{"--port", "8181"}, Map.of(), props));
        assertNull(SiteConfig.resolveSeedDir(new String[0], Map.of(), props));
        assertEquals(
                Path.of("lib/seed-data"),
                SiteConfig.resolveSeedDir(new String[]{"--seed-dir", "lib/seed-data"}, Map.of(), props));
    }

    @Test
    void seedDataInitializerCopiesSingleDatasheetAndPreservesExistingUserData(@TempDir Path tempDir) throws Exception {
        Path seedDir = tempDir.resolve("seed-single");
        Files.createDirectories(seedDir.resolve("db"));
        Files.writeString(seedDir.resolve("manifest.json"), """
                {
                  "id": "orders-app",
                  "name": "Orders App"
                }
                """);
        Files.writeString(seedDir.resolve("db/orders.db"), "seed-db-v1");

        Path dataDir = tempDir.resolve("user-data");
        assertTrue(SeedDataInitializer.seedIfNeeded(dataDir, seedDir));

        Path installedDir = dataDir.resolve("datasheets").resolve("orders-app");
        assertTrue(Files.isRegularFile(installedDir.resolve("manifest.json")));
        assertEquals("seed-db-v1", Files.readString(installedDir.resolve("db/orders.db")));
        assertEquals("orders-app", Files.readString(dataDir.resolve("datasheets/default.txt")));

        // Subsequent launch must not overwrite user modifications
        Files.writeString(installedDir.resolve("db/orders.db"), "user-modified-db");
        assertFalse(SeedDataInitializer.seedIfNeeded(dataDir, seedDir));
        assertEquals("user-modified-db", Files.readString(installedDir.resolve("db/orders.db")));
    }

    @Test
    void seedDataInitializerCopiesFullDataDirectoryLayout(@TempDir Path tempDir) throws Exception {
        Path seedDir = tempDir.resolve("seed-full");
        Path dsDir = seedDir.resolve("datasheets").resolve("default");
        Files.createDirectories(dsDir);
        Files.writeString(dsDir.resolve("manifest.json"), "{\"id\":\"default\",\"name\":\"Seeded\"}");
        Files.writeString(seedDir.resolve("datasheets/default.txt"), "default");

        Path dataDir = tempDir.resolve("target-data");
        assertTrue(SeedDataInitializer.seedIfNeeded(dataDir, seedDir));
        assertTrue(Files.isRegularFile(dataDir.resolve("datasheets/default/manifest.json")));
        assertEquals("default", Files.readString(dataDir.resolve("datasheets/default.txt")));
        assertFalse(SeedDataInitializer.seedIfNeeded(dataDir, seedDir));
    }

    @Test
    void datasheetParsesOpenBrowserFlagsAndEnv() {
        // Default launches browser unless --noopen, DATASHEET_OPEN_BROWSER=false, or --mcp-stdio is set
        assertTrue(Datasheet.shouldOpenBrowser(new String[0], Map.of()));
        assertFalse(Datasheet.shouldOpenBrowser(new String[]{"--noopen"}, Map.of()));
        assertFalse(Datasheet.shouldOpenBrowser(new String[]{"--NOOPEN"}, Map.of()));
        assertFalse(Datasheet.shouldOpenBrowser(new String[]{"--no-open"}, Map.of()));
        assertFalse(Datasheet.shouldOpenBrowser(new String[0], Map.of("DATASHEET_OPEN_BROWSER", "false")));
        assertTrue(Datasheet.shouldOpenBrowser(new String[0], Map.of("DATASHEET_OPEN_BROWSER", "true")));
        assertFalse(Datasheet.shouldOpenBrowser(
                new String[]{"--noopen"}, Map.of("DATASHEET_OPEN_BROWSER", "true")));

        // MCP stdio mode never opens a browser automatically
        assertFalse(Datasheet.shouldOpenBrowser(new String[]{"--mcp-stdio"}, Map.of()));
        assertFalse(Datasheet.shouldOpenBrowser(
                new String[0], Map.of("DATASHEET_MCP_STDIO", "true", "DATASHEET_OPEN_BROWSER", "true")));
    }

    @Test
    void openFlagForcesBrowserOpenUnlessHeadlessOrStdio() {
        assertTrue(Datasheet.shouldOpenBrowser(
                new String[]{"--open"},
                Map.of("DATASHEET_OPEN_BROWSER", "false")));
        assertFalse(Datasheet.shouldOpenBrowser(
                new String[]{"--open", "--mcp-stdio"},
                Map.of()));
    }

    @Test
    void daemonModeDefaultsToFalseAndHonorsCliAndEnvFlags() {
        assertFalse(Datasheet.isDaemonMode(new String[0], Map.of()));
        assertTrue(Datasheet.isDaemonMode(new String[]{"--daemon"}, Map.of()));
        assertTrue(Datasheet.isDaemonMode(new String[]{"--DAEMON"}, Map.of()));
        assertTrue(Datasheet.isDaemonMode(new String[0], Map.of("DATASHEET_DAEMON", "true")));
        assertFalse(Datasheet.isDaemonMode(
                new String[]{"--no-daemon"},
                Map.of("DATASHEET_DAEMON", "true")));
        assertFalse(Datasheet.isDaemonMode(
                new String[]{"--daemon", "--no-daemon"},
                Map.of()));
        assertTrue(Datasheet.isDaemonMode(
                new String[]{"--no-daemon", "--daemon"},
                Map.of()));
    }

    @Test
    void splashEnabledHonorsFlagsEnvSysPropAndStdio() {
        assertTrue(Datasheet.isSplashEnabled(new String[0], Map.of(), new Properties()));
        assertFalse(Datasheet.isSplashEnabled(new String[]{"--no-splash"}, Map.of(), new Properties()));
        assertFalse(Datasheet.isSplashEnabled(new String[]{"--NOSPLASH"}, Map.of(), new Properties()));
        assertFalse(Datasheet.isSplashEnabled(new String[]{"--mcp-stdio"}, Map.of(), new Properties()));
        assertFalse(Datasheet.isSplashEnabled(new String[0], Map.of("DATASHEET_SPLASH", "false"), new Properties()));
        Properties sys = new Properties();
        sys.setProperty("datasheet.splash", "false");
        assertFalse(Datasheet.isSplashEnabled(new String[0], Map.of(), sys));
    }

    @Test
    void earlyStartupHostSuppressesNettyUnsafeAndDnsWarningsInCleanJvm() throws Exception {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path javaBin = Path.of(System.getProperty("java.home"), "bin", isWindows ? "java.exe" : "java");
        String classpath = System.getProperty("java.class.path");

        ProcessBuilder pb = new ProcessBuilder(
                javaBin.toString(),
                "--enable-native-access=ALL-UNNAMED",
                "-cp",
                classpath,
                EarlyStartupWarningProbe.class.getName());
        pb.redirectErrorStream(true);

        Process process = pb.start();
        String output;
        try (var in = process.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        boolean finished = process.waitFor(30, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new AssertionError("EarlyStartupWarningProbe timed out. Output:\n" + output);
        }
        assertEquals(0, process.exitValue(), "Probe exited abnormally. Output:\n" + output);
        assertFalse(output.contains("sun.misc.Unsafe"), "Unexpected Unsafe warning:\n" + output);
        assertFalse(output.contains("MacOSDnsServerAddressStreamProvider"), "Unexpected DNS warning:\n" + output);
        assertFalse(output.contains("DnsServerAddressStreamProviders"), "Unexpected DNS provider warning:\n" + output);
    }

    public static final class EarlyStartupWarningProbe {
        static void main() throws Exception {
            StartupProgress progress = new StartupProgress(false, "Probing startup warnings…");
            try (EarlyStartupHttpHost earlyHost = new EarlyStartupHttpHost(
                    SplashSupport.resolveForDatasheet(), progress, null)) {
                earlyHost.start("127.0.0.1", 0);
                if (earlyHost.getActualPort() <= 0) {
                    throw new IllegalStateException("Expected bound ephemeral port > 0");
                }
            }
        }
    }
}
