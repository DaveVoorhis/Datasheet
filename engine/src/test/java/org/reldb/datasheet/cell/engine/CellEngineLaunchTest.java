package org.reldb.datasheet.cell.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.cell.engine.app.SplashSupport;
import org.reldb.datasheet.cell.engine.config.CellConfig;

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

class CellEngineLaunchTest {

    @Test
    void cellConfigResolvesCliEnvSysPropAndPackagedDefaults(@TempDir Path tempDir) {
        Properties props = new Properties();
        props.setProperty("user.home", tempDir.toString());
        props.setProperty("datasheet.packaged", "true");
        props.setProperty("datasheet.app.name", "Datasheet");
        props.setProperty("datasheet.port", "9090");

        CellConfig defaultPackaged = CellConfig.from(new String[0], Map.of(), props);
        assertEquals(tempDir.resolve(".datasheet-data"), defaultPackaged.dataDir());
        assertEquals(9090, defaultPackaged.port());
        assertTrue(defaultPackaged.bootstrapDemo());

        // Custom standalone datasheet app gets isolated default directory under ~/.datasheet-apps/<name>
        props.setProperty("datasheet.app.name", "Inventory Tracker");
        CellConfig customApp = CellConfig.from(new String[0], Map.of(), props);
        assertEquals(tempDir.resolve(".datasheet-apps").resolve("Inventory-Tracker"), customApp.dataDir());

        // CLI arguments take precedence over environment variables and system properties
        CellConfig cliOverride = CellConfig.from(
                new String[]{"--data-dir", "/tmp/cli-data", "--port=7070", "--host", "127.0.0.1", "--cell-id", "app-cell", "--no-bootstrap"},
                Map.of("DATASHEET_DATA_DIR", "/tmp/env-data", "DATASHEET_PORT", "8888", "DATASHEET_BOOTSTRAP_DEMO", "true"),
                props);
        assertEquals(Path.of("/tmp/cli-data"), cliOverride.dataDir());
        assertEquals(7070, cliOverride.port());
        assertEquals("127.0.0.1", cliOverride.host());
        assertEquals("app-cell", cliOverride.cellId());
        assertFalse(cliOverride.bootstrapDemo());
    }

    @Test
    void unpackagedDefaultRemainsRelativeDotDatasheetData() {
        assertNotNull(CellConfig.fromEnvironment());
        Properties props = new Properties();
        props.setProperty("user.home", "/Users/example");

        CellConfig config = CellConfig.from(new String[0], Map.of(), props);
        assertEquals(Path.of(".datasheet-data"), config.dataDir());
        assertFalse(CellConfig.hasExplicitPort(new String[0], Map.of(), props));
        assertTrue(CellConfig.hasExplicitPort(new String[]{"--port", "8181"}, Map.of(), props));
        assertNull(CellConfig.resolveSeedDir(new String[0], Map.of(), props));
        assertEquals(
                Path.of("lib/seed-data"),
                CellConfig.resolveSeedDir(new String[]{"--seed-dir", "lib/seed-data"}, Map.of(), props));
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
        assertEquals("orders-app", Files.readString(dataDir.resolve("datasheets/active.txt")));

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
        Files.writeString(seedDir.resolve("datasheets/active.txt"), "default");

        Path dataDir = tempDir.resolve("target-data");
        assertTrue(SeedDataInitializer.seedIfNeeded(dataDir, seedDir));
        assertTrue(Files.isRegularFile(dataDir.resolve("datasheets/default/manifest.json")));
        assertEquals("default", Files.readString(dataDir.resolve("datasheets/active.txt")));
        assertFalse(SeedDataInitializer.seedIfNeeded(dataDir, seedDir));
    }

    @Test
    void openFlagForcesBrowserOpenUnlessHeadlessOrStdio() {
        assertTrue(CellEngineMain.shouldOpenBrowser(
                new String[]{"--open"},
                Map.of("DATASHEET_OPEN_BROWSER", "false")));
        assertFalse(CellEngineMain.shouldOpenBrowser(
                new String[]{"--open", "--mcp-stdio"},
                Map.of()));
    }

    @Test
    void daemonModeDefaultsToFalseAndHonorsCliAndEnvFlags() {
        assertFalse(CellEngineMain.isDaemonMode(new String[0], Map.of()));
        assertTrue(CellEngineMain.isDaemonMode(new String[]{"--daemon"}, Map.of()));
        assertTrue(CellEngineMain.isDaemonMode(new String[]{"--DAEMON"}, Map.of()));
        assertTrue(CellEngineMain.isDaemonMode(new String[0], Map.of("DATASHEET_DAEMON", "true")));
        assertFalse(CellEngineMain.isDaemonMode(
                new String[]{"--no-daemon"},
                Map.of("DATASHEET_DAEMON", "true")));
        assertFalse(CellEngineMain.isDaemonMode(
                new String[]{"--daemon", "--no-daemon"},
                Map.of()));
        assertTrue(CellEngineMain.isDaemonMode(
                new String[]{"--no-daemon", "--daemon"},
                Map.of()));
    }

    @Test
    void splashEnabledHonorsFlagsEnvSysPropAndStdio() {
        assertTrue(CellEngineMain.isSplashEnabled(new String[0], Map.of(), new Properties()));
        assertFalse(CellEngineMain.isSplashEnabled(new String[]{"--no-splash"}, Map.of(), new Properties()));
        assertFalse(CellEngineMain.isSplashEnabled(new String[]{"--NOSPLASH"}, Map.of(), new Properties()));
        assertFalse(CellEngineMain.isSplashEnabled(new String[]{"--mcp-stdio"}, Map.of(), new Properties()));
        assertFalse(CellEngineMain.isSplashEnabled(new String[0], Map.of("DATASHEET_SPLASH", "false"), new Properties()));
        Properties sys = new Properties();
        sys.setProperty("datasheet.splash", "false");
        assertFalse(CellEngineMain.isSplashEnabled(new String[0], Map.of(), sys));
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
