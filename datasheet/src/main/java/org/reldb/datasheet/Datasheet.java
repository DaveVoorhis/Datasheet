package org.reldb.datasheet;

import org.reldb.datasheet.app.SplashSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.mcp.McpStdioTransport;
import org.reldb.datasheet.sdk.SdkVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.desktop.AppReopenedListener;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.reldb.datasheet.server.BrowserLauncher;
import org.reldb.datasheet.server.SiteEngineServer;
import org.reldb.datasheet.server.DesktopSplashController;
import org.reldb.datasheet.server.EarlyStartupHttpHost;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.server.SeedDataInitializer;
import org.reldb.datasheet.server.StartupProgress;
import org.reldb.datasheet.server.VertxRuntimeDefaults;

/**
 * Main entry point for starting a standalone Datasheet Site Engine,
 * or running as a local MCP stdio server ({@code --mcp-stdio}).
 *
 * <p>Automatically launches the default web browser once the HTTP server is
 * listening unless {@code --noopen} (or {@code DATASHEET_OPEN_BROWSER=false})
 * is specified, or {@code --mcp-stdio} mode is active.
 *
 * <p>By default, shuts down automatically once the frontend closes unless
 * {@code --daemon} (or {@code DATASHEET_DAEMON=true}) is specified.
 */
public final class Datasheet {

    static {
        VertxRuntimeDefaults.configure();
    }

    public static void main(String[] args) throws Exception {
        if (hasAnyFlag(args, "--version", "-V")) {
            System.out.println(formatVersionBanner());
            return;
        }
        if (hasAnyFlag(args, "--help", "-h", "-?")) {
            printUsage();
            return;
        }

        Map<String, String> env = System.getenv();
        boolean stdioMode = isStdioMode(args, env);
        boolean shutdownByHook = run(args, env, System.getProperties());
        if (!stdioMode && !shutdownByHook) {
            System.exit(0);
        }
    }

    static boolean run(String[] args, Map<String, String> env, Properties sysProps) throws Exception {
        boolean stdioMode = isStdioMode(args, env);
        boolean daemonMode = isDaemonMode(args, env);
        boolean openBrowser = !stdioMode && shouldOpenBrowser(args, env);
        boolean splashEnabled = isSplashEnabled(args, env, sysProps);

        InputStream protocolIn = System.in;
        PrintStream protocolOut = System.out;
        if (stdioMode) {
            // Configure logging to stderr BEFORE Logback initializes and reserve stdout strictly for MCP JSON-RPC.
            System.setProperty("DATASHEET_LOG_TARGET", "System.err");
            System.setOut(System.err);
        }

        Logger log = LoggerFactory.getLogger(Datasheet.class);
        SiteConfig config = SiteConfig.from(args, env, sysProps);
        SiteConfig.IamMigrationCliOptions iamMigrate = SiteConfig.resolveIamMigrationOptions(args, env, sysProps);
        if (iamMigrate.enabled()) {
            if (iamMigrate.targetUrl() == null || iamMigrate.targetUrl().isBlank()) {
                throw new IllegalArgumentException("--migrate-iam-db requires --iam-target-url (or DATASHEET_IAM_TARGET_URL)");
            }
            try (org.reldb.datasheet.iam.IamRepository srcRepo =
                         new org.reldb.datasheet.iam.IamRepository(config.dataDir(), config.iamStorage())) {
                var report = org.reldb.datasheet.iam.IamDatabaseMigrator.migrate(
                        srcRepo,
                        new org.reldb.datasheet.iam.IamDatabaseMigrator.TargetDbConfig(
                                iamMigrate.targetUrl(), iamMigrate.targetUser(),
                                iamMigrate.targetPassword(), iamMigrate.targetDriver()),
                        new org.reldb.datasheet.iam.IamDatabaseMigrator.MigrateOptions(
                                iamMigrate.includeSessions(), iamMigrate.includeAudit(), iamMigrate.replace()));
                System.out.println("IAM database migration complete: " + report.sourceDialect()
                        + " -> " + report.targetDialect() + " (" + report.targetJdbcUrl() + ")");
                System.out.println("Total rows copied: " + report.totalRowsCopied()
                        + " (verified=" + report.verified() + ", durationMs=" + report.durationMs() + ")");
                report.rowsCopied().forEach((tbl, count) -> System.out.println("  " + tbl + ": " + count));
            }
            return false;
        }
        SiteConfig.BackupCliOptions backupCli = SiteConfig.resolveBackupCliOptions(args);
        if (backupCli.enabled()) {
            runBackupCli(config, backupCli);
            return false;
        }
        if (stdioMode && !SiteConfig.hasExplicitPort(args, env, sysProps)) {
            config = config.withHostPort("127.0.0.1", 0);
        }

        Path seedDir = SiteConfig.resolveSeedDir(args, env, sysProps);
        Path deployAppPath = SiteConfig.resolveDeployAppPath(args, env, sysProps);

        if (stdioMode) {
            PrintStream originalOut = System.out;
            CountDownLatch stdioShutdown = new CountDownLatch(1);
            Thread shutdownHook = new Thread(stdioShutdown::countDown, "site-stdio-shutdown");
            try {
                if (seedDir != null) {
                    SeedDataInitializer.seedIfNeeded(config.dataDir(), seedDir);
                }
                Runtime.getRuntime().addShutdownHook(shutdownHook);
                try (SiteEngineServer server = new SiteEngineServer(config)) {
                    server.setStartupDeployAppPath(deployAppPath);
                    server.start();
                    new McpStdioTransport(server.getMcpService(), protocolIn, protocolOut).run();
                } finally {
                    removeShutdownHookQuietly(shutdownHook);
                }
            } finally {
                System.setOut(originalOut);
            }
            return false;
        }

        if (!splashEnabled) {
            if (seedDir != null) {
                SeedDataInitializer.seedIfNeeded(config.dataDir(), seedDir);
            }
            return runDirect(config, deployAppPath, daemonMode, openBrowser, log);
        }

        return runWithSplash(config, seedDir, deployAppPath, daemonMode, openBrowser, sysProps, log);
    }

    private static void runBackupCli(SiteConfig config, SiteConfig.BackupCliOptions opts) throws Exception {
        if (opts.inspectPath() != null) {
            var report = org.reldb.datasheet.backup.DatasheetBackupService.inspectOffline(
                    Path.of(opts.inspectPath()), config.dataDir(), opts.verifyChecksums());
            System.out.println(org.reldb.datasheet.api.JsonSupport.MAPPER
                    .writerWithDefaultPrettyPrinter()
                    .writeValueAsString(report));
            if (!report.valid()) {
                throw new IllegalStateException("Backup inspection failed: mismatched="
                        + report.mismatchedFiles() + ", missing=" + report.missingFiles());
            }
            return;
        }
        if (opts.restorePath() != null) {
            var restoreOpts = new org.reldb.datasheet.backup.RestoreOptions(
                    opts.targetDatasheetId(),
                    null,
                    opts.overwrite(),
                    opts.activate(),
                    opts.restoreDatabases(),
                    opts.externalDbStrategy(),
                    Map.of(),
                    true,
                    true,
                    true,
                    opts.verifyChecksums());
            var result = org.reldb.datasheet.backup.DatasheetBackupService.restoreOffline(
                    config.dataDir(), config.siteId(), Path.of(opts.restorePath()), restoreOpts);
            System.out.println("Restored datasheet '" + result.datasheetId() + "' (" + result.datasheetName()
                    + ") -> " + result.dataDir()
                    + " (overwritten=" + result.overwritten()
                    + ", activated=" + result.activated()
                    + ", databases=" + result.databaseResults().size()
                    + ", externalFiles=" + result.externalFilesRestored() + ")");
            result.warnings().forEach(w -> System.out.println("  WARNING: " + w));
            return;
        }
        var backupOpts = new org.reldb.datasheet.backup.BackupOptions(
                opts.includeDatabases(),
                opts.includeExternalDatabases(),
                opts.includeExternalFiles(),
                true,
                true,
                opts.includeUiState(),
                opts.includeSecrets(),
                true,
                true);
        String outputPath = opts.outputPath();
        if (opts.backupAll()) {
            Path outDir = outputPath != null ? Path.of(outputPath) : Path.of(".");
            var results = org.reldb.datasheet.backup.DatasheetBackupService.backupAllOffline(
                    config.dataDir(), config.siteId(), outDir, opts.timestamped(), backupOpts);
            System.out.println("Backed up " + results.size() + " datasheet(s) to " + outDir.toAbsolutePath().normalize());
            for (var r : results) {
                System.out.println("  " + r.manifest().datasheetId() + " -> " + r.outputFile()
                        + " (" + r.sizeBytes() + " bytes, sha256=" + r.sha256() + ")");
            }
            return;
        }
        String dsId = opts.backupDatasheetId();
        String fileName = org.reldb.datasheet.backup.DatasheetBackupService.buildBackupFileName(
                "active".equalsIgnoreCase(dsId) ? "active" : dsId, opts.timestamped());
        Path outFile = outputPath != null ? Path.of(outputPath) : Path.of(fileName);
        if (java.nio.file.Files.isDirectory(outFile)) {
            outFile = outFile.resolve(fileName);
        }
        var result = org.reldb.datasheet.backup.DatasheetBackupService.backupOffline(
                config.dataDir(), config.siteId(), dsId, outFile, backupOpts);
        System.out.println("Backed up datasheet '" + result.manifest().datasheetId() + "' -> " + result.outputFile()
                + " (" + result.sizeBytes() + " bytes, sha256=" + result.sha256()
                + ", secretsRedacted=" + result.manifest().secretsRedacted() + ")");
        result.manifest().warnings().forEach(w -> System.out.println("  WARNING: " + w));
    }

    private static boolean runDirect(
            SiteConfig config,
            Path deployAppPath,
            boolean daemonMode,
            boolean openBrowser,
            Logger log) throws Exception {
        CountDownLatch shutdownLatch = new CountDownLatch(1);
        CountDownLatch closedLatch = new CountDownLatch(1);
        AtomicBoolean shutdownInitiatedByHook = new AtomicBoolean(false);
        try (SiteEngineServer server = new SiteEngineServer(config)) {
            server.setStartupDeployAppPath(deployAppPath);
            Thread shutdownHook = createShutdownHook(config, shutdownLatch, closedLatch, shutdownInitiatedByHook, log);
            Runtime.getRuntime().addShutdownHook(shutdownHook);

            if (!daemonMode) {
                server.setOnAllFrontendsClosed(() -> {
                    log.info("Frontend closed; shutting down Datasheet Site Engine '{}'...", config.siteId());
                    shutdownLatch.countDown();
                });
            }

            try {
                server.start();
                if (openBrowser) {
                    registerDesktopLifecycleHandlers(server, shutdownLatch);
                    BrowserLauncher.openAsync(server.getSelfUrl());
                }
                shutdownLatch.await();
            } finally {
                removeShutdownHookQuietly(shutdownHook);
            }
        } finally {
            closedLatch.countDown();
        }
        return shutdownInitiatedByHook.get();
    }

    private static boolean runWithSplash(
            SiteConfig config,
            Path seedDir,
            Path deployAppPath,
            boolean daemonMode,
            boolean openBrowser,
            Properties sysProps,
            Logger log) throws Exception {
        SplashSupport.SplashConfig branding = SplashSupport.resolvePreStartup(config, seedDir, sysProps);
        boolean firstLaunch = StartupProgress.detectFirstLaunch(config.dataDir());
        StartupProgress progress = new StartupProgress(firstLaunch, branding.message());

        CountDownLatch shutdownLatch = new CountDownLatch(1);
        CountDownLatch closedLatch = new CountDownLatch(1);
        AtomicBoolean shutdownInitiatedByHook = new AtomicBoolean(false);
        Thread shutdownHook = createShutdownHook(config, shutdownLatch, closedLatch, shutdownInitiatedByHook, log);
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        SiteEngineServer server = null;
        try (DesktopSplashController desktopSplash = DesktopSplashController.attach(
                branding, progress, openBrowser && branding.enabled());
             EarlyStartupHttpHost earlyHost = new EarlyStartupHttpHost(
                     branding, progress, desktopSplash::markBrowserConnected)) {
            try {
                earlyHost.start(config.host(), config.port());
            } catch (Exception bindErr) {
                progress.markFailed(bindErr.getMessage());
                desktopSplash.showStartupError(
                        branding.title() + " — Startup Error",
                        "Unable to start local server on port " + config.port() + ": " + bindErr.getMessage(),
                        openBrowser);
                throw bindErr;
            }

            if (openBrowser) {
                progress.update(StartupProgress.Phase.OPENING_BROWSER, "Opening browser…", 12);
                BrowserLauncher.openAsync(earlyHost.getSelfUrl());
                desktopSplash.scheduleAutoDismiss(Duration.ofSeconds(6));
            }

            try {
                if (seedDir != null) {
                    progress.update(
                            StartupProgress.Phase.SEEDING,
                            firstLaunch ? "Installing initial application data (first launch)…" : "Checking workspace data…");
                    SeedDataInitializer.seedIfNeeded(config.dataDir(), seedDir);
                }

                server = new SiteEngineServer(config, earlyHost, progress);
                server.setStartupDeployAppPath(deployAppPath);
                if (!daemonMode) {
                    server.setOnAllFrontendsClosed(() -> {
                        log.info("Frontend closed; shutting down Datasheet Site Engine '{}'...", config.siteId());
                        shutdownLatch.countDown();
                    });
                }
                if (openBrowser) {
                    registerDesktopLifecycleHandlers(server, shutdownLatch);
                    server.getFrontendSessionTracker().setOnFirstFrontendActivity(desktopSplash::markBrowserConnected);
                }
                server.start();
            } catch (Exception startErr) {
                progress.markFailed(startErr.getMessage());
                if (openBrowser) {
                    desktopSplash.showStartupError(
                            branding.title() + " — Startup Error",
                            "Failed to initialize application: " + startErr.getMessage(),
                            true);
                }
                throw startErr;
            }

            shutdownLatch.await();
        } finally {
            if (server != null) {
                try {
                    server.close();
                } catch (Throwable e) {
                    log.warn("Error closing Datasheet Site Engine '{}'", config.siteId(), e);
                }
            }
            removeShutdownHookQuietly(shutdownHook);
            closedLatch.countDown();
        }
        return shutdownInitiatedByHook.get();
    }

    private static Thread createShutdownHook(
            SiteConfig config,
            CountDownLatch shutdownLatch,
            CountDownLatch closedLatch,
            AtomicBoolean shutdownInitiatedByHook,
            Logger log) {
        return new Thread(() -> {
            shutdownInitiatedByHook.set(true);
            log.info("Shutting down Datasheet Site Engine '{}'...", config.siteId());
            shutdownLatch.countDown();
            try {
                if (!closedLatch.await(15, TimeUnit.SECONDS)) {
                    log.warn("Timed out waiting for Datasheet Site Engine '{}' to finish shutting down", config.siteId());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "site-engine-shutdown");
    }

    private static void removeShutdownHookQuietly(Thread shutdownHook) {
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException ignored) {
            // JVM shutdown already in progress.
        }
    }

    static boolean isSplashEnabled(String[] args, Map<String, String> env, Properties sysProps) {
        if (isStdioMode(args, env)) {
            return false;
        }
        if (hasAnyFlag(args, "--no-splash", "--nosplash")) {
            return false;
        }
        String envVal = env != null ? env.get("DATASHEET_SPLASH") : null;
        if (envVal != null && !envVal.isBlank()) {
            return Boolean.parseBoolean(envVal.trim());
        }
        String propVal = sysProps != null ? sysProps.getProperty("datasheet.splash") : null;
        if (propVal != null && !propVal.isBlank()) {
            return Boolean.parseBoolean(propVal.trim());
        }
        return true;
    }

    static boolean isStdioMode(String[] args, Map<String, String> env) {
        return hasAnyFlag(args, "--mcp-stdio")
                || (env != null && Boolean.parseBoolean(env.getOrDefault("DATASHEET_MCP_STDIO", "false")));
    }

    static boolean isDaemonMode(String[] args, Map<String, String> env) {
        boolean daemon = env != null && Boolean.parseBoolean(env.getOrDefault("DATASHEET_DAEMON", "false"));
        if (args != null) {
            for (String arg : args) {
                if ("--daemon".equalsIgnoreCase(arg)) {
                    daemon = true;
                } else if ("--no-daemon".equalsIgnoreCase(arg) || "--nodaemon".equalsIgnoreCase(arg)) {
                    daemon = false;
                }
            }
        }
        return daemon;
    }

    static boolean shouldOpenBrowser(String[] args, Map<String, String> env) {
        if (isStdioMode(args, env)) {
            return false;
        }
        boolean open = env == null || Boolean.parseBoolean(env.getOrDefault("DATASHEET_OPEN_BROWSER", "true"));
        if (args != null) {
            for (String arg : args) {
                if ("--noopen".equalsIgnoreCase(arg) || "--no-open".equalsIgnoreCase(arg)) {
                    open = false;
                } else if ("--open".equalsIgnoreCase(arg)) {
                    open = true;
                }
            }
        }
        return open;
    }

    private static void registerDesktopLifecycleHandlers(SiteEngineServer server, CountDownLatch shutdownLatch) {
        if (!"false".equalsIgnoreCase(System.getProperty("apple.awt.UIElement"))) {
            return;
        }
        try {
            if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) {
                return;
            }
            Desktop desktop = Desktop.getDesktop();
            if (desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
                desktop.setQuitHandler((_, response) -> {
                    shutdownLatch.countDown();
                    response.performQuit();
                });
            }
            if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) {
                desktop.addAppEventListener((AppReopenedListener) _ -> {
                    server.getFrontendSessionTracker().notePageLoad();
                    BrowserLauncher.openAsync(server.getSelfUrl());
                });
            }
        } catch (Throwable ignored) {
            // Desktop lifecycle integration is optional (e.g. headless or non-macOS environments).
        }
    }

    static String formatVersionBanner() {
        return "Datasheet Site Engine " + EngineVersion.versionString()
                + " (SDK " + SdkVersion.versionString() + ")";
    }

    private static void printUsage() {
        System.out.println("""
                Usage: Datasheet [options]
                  --data-dir <path>         Root Datasheet data directory (env: DATASHEET_DATA_DIR)
                  --seed-dir <path>         Bundled seed datasheet/app dir or .dsapp.zip copied on first launch (env: DATASHEET_SEED_DIR)
                  --app, --standalone-app <id>
                                            Run in form-only standalone application mode for app <id> (env: DATASHEET_STANDALONE_APP)
                  --datasheet, --standalone-datasheet <id>
                                            Target datasheet for standalone app mode or --deploy-app (env: DATASHEET_STANDALONE_DATASHEET)
                  --deploy-app <path>       Deploy a .dsapp.zip bundle on startup (env: DATASHEET_DEPLOY_APP)
                  --host <addr>             HTTP bind address (default: 127.0.0.1, env: DATASHEET_HOST)
                  --port <port>             HTTP listen port (default: 8080, env: DATASHEET_PORT)
                  --site-id <id>            Site identifier (default: local-site, env: DATASHEET_SITE_ID; alias: --cell-id)
                  --cors-origins <list>     Comma-separated allowed CORS origins (env: DATASHEET_CORS_ORIGINS)
                  --bootstrap               Seed demo Inventory datasheet when empty (default: true)
                  --no-bootstrap            Do not seed demo Inventory datasheet when empty
                  --noopen, --no-open       Start without opening the default web browser
                  --no-splash, --nosplash   Disable native JVM splash screen and early startup page (env: DATASHEET_SPLASH=false)
                  --open                    Force opening the default web browser on startup
                  --daemon                  Keep backend running after the frontend closes (env: DATASHEET_DAEMON)
                  --no-daemon, --nodaemon   Shut down backend when the frontend closes
                  --mcp-stdio               Run MCP JSON-RPC 2.0 server over stdin/stdout
                  --mcp-profile <profile>   MCP tool profile: readonly, analyst, operator, admin (env: DATASHEET_MCP_PROFILE)
                  --mcp-tools-allow <list>  Comma-separated MCP tool allowlist overrides (env: DATASHEET_MCP_TOOLS_ALLOW)
                  --mcp-tools-deny <list>   Comma-separated MCP tool denylist overrides (env: DATASHEET_MCP_TOOLS_DENY)
                  --core-only               Disable Tier 3 Forms/Reports/Apps/Graph/QBE routes & UI (env: DATASHEET_CORE_ONLY)
                  --iam-db-url <jdbcUrl>    IAM database JDBC URL (default: sqlite <dataDir>/iam.db; env: DATASHEET_IAM_DB_URL)
                  --iam-db-user <user>      IAM database username (env: DATASHEET_IAM_DB_USER)
                  --iam-db-password <pass>  IAM database password (env: DATASHEET_IAM_DB_PASSWORD)
                  --iam-db-driver <class>   IAM database JDBC driver class (env: DATASHEET_IAM_DB_DRIVER)
                  --bootstrap-admin <id>    Bootstrap site-admin email or provider:sub (env: DATASHEET_BOOTSTRAP_ADMIN)
                  --public-base-url <url>   External base URL for OAuth/OIDC callbacks (env: DATASHEET_PUBLIC_BASE_URL)
                  --migrate-iam-db          Migrate current IAM DB into --iam-target-url and exit
                  --iam-target-url <url>    Target JDBC URL for --migrate-iam-db (env: DATASHEET_IAM_TARGET_URL)
                  --iam-target-user <user>  Target JDBC username for --migrate-iam-db
                  --iam-target-password <p> Target JDBC password for --migrate-iam-db
                  --iam-target-driver <cls> Target JDBC driver class for --migrate-iam-db
                  --iam-include-sessions    Include active iam_sessions during --migrate-iam-db
                  --iam-replace             Overwrite non-empty target IAM DB during --migrate-iam-db
                  --backup-datasheet <id>   Create a full offline .dsbackup.zip for datasheet <id> (or 'active') and exit
                  --backup-all-datasheets   Create offline .dsbackup.zip backups for all datasheets into --backup-output dir
                  --backup-output <path>    Output file or directory for offline backup
                  --backup-include-secrets  Include unredacted credentials in offline backup
                  --backup-no-databases     Exclude SQL database files/snapshots from offline backup
                  --backup-no-external-dbs  Exclude external non-SQLite JDBC snapshots from offline backup
                  --backup-no-external-files Exclude external file datasources from offline backup
                  --backup-include-ui-state Include per-user ui-state.json in offline backup
                  --backup-no-timestamp     Omit UTC timestamp from generated backup filename(s)
                  --inspect-backup <zip>    Inspect and verify SHA-256 checksums of a .dsbackup.zip archive and exit
                  --restore-datasheet <zip> Restore a .dsbackup.zip archive offline into --data-dir and exit
                  --target-datasheet-id <id> Override destination datasheet ID on offline restore
                  --external-db-strategy <s> CONVERT_TO_SQLITE (default), RESTORE_TO_TARGET, or SKIP_DATA
                  --restore-overwrite       Overwrite existing datasheet ID on offline restore
                  --restore-activate        Mark restored datasheet as default in default.txt
                  --restore-no-databases    Skip database restoration on offline restore
                  --restore-no-verify       Skip SHA-256 integrity checks on inspect/restore
                  --version, -V             Print Datasheet Engine and SDK version and exit
                  -h, --help, -?            Show this help message
                """);
    }

    private static boolean hasAnyFlag(String[] args, String... flags) {
        if (args == null) {
            return false;
        }
        for (String arg : args) {
            for (String flag : flags) {
                if (flag.equalsIgnoreCase(arg)) {
                    return true;
                }
            }
        }
        return false;
    }
}
