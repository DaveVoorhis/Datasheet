package org.reldb.datasheet.cell.engine;

import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.mcp.McpStdioTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.desktop.AppReopenedListener;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;

/**
 * Main entry point for starting a standalone Datasheet Cell Engine,
 * or running as a local MCP stdio server ({@code --mcp-stdio}).
 *
 * <p>Automatically launches the default web browser once the HTTP server is
 * listening unless {@code --noopen} (or {@code DATASHEET_OPEN_BROWSER=false})
 * is specified, or {@code --mcp-stdio} mode is active.
 */
public final class CellEngineMain {

    public static void main(String[] args) throws Exception {
        if (hasAnyFlag(args, "--help", "-h", "-?")) {
            printUsage();
            return;
        }

        Map<String, String> env = System.getenv();
        Properties sysProps = System.getProperties();
        boolean stdioMode = isStdioMode(args, env);
        boolean openBrowser = !stdioMode && shouldOpenBrowser(args, env);

        InputStream protocolIn = System.in;
        PrintStream protocolOut = System.out;
        if (stdioMode) {
            // Configure logging to stderr BEFORE Logback initializes and reserve stdout strictly for MCP JSON-RPC.
            System.setProperty("DATASHEET_LOG_TARGET", "System.err");
            System.setOut(System.err);
        }

        Logger log = LoggerFactory.getLogger(CellEngineMain.class);
        CellConfig config = CellConfig.from(args, env, sysProps);
        if (stdioMode && !CellConfig.hasExplicitPort(args, env, sysProps)) {
            config = config.withHostPort("127.0.0.1", 0);
        }

        Path seedDir = CellConfig.resolveSeedDir(args, env, sysProps);
        if (seedDir != null) {
            SeedDataInitializer.seedIfNeeded(config.dataDir(), seedDir);
        }

        if (stdioMode) {
            try (CellEngineServer server = new CellEngineServer(config)) {
                server.start();
                new McpStdioTransport(server.getMcpService(), protocolIn, protocolOut).run();
            }
            return;
        }

        CountDownLatch shutdownLatch = new CountDownLatch(1);
        CountDownLatch closedLatch = new CountDownLatch(1);
        try (CellEngineServer server = new CellEngineServer(config)) {
            CellConfig finalConfig = config;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                log.info("Shutting down Datasheet Cell Engine '{}'...", finalConfig.cellId());
                shutdownLatch.countDown();
                try {
                    if (!closedLatch.await(15, java.util.concurrent.TimeUnit.SECONDS)) {
                        log.warn("Timed out waiting for Datasheet Cell Engine '{}' to finish shutting down", finalConfig.cellId());
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "cell-engine-shutdown"));
            server.start();
            if (openBrowser) {
                registerDesktopLifecycleHandlers(server, shutdownLatch);
                BrowserLauncher.openAsync(server.getSelfUrl());
            }
            shutdownLatch.await();
        } finally {
            closedLatch.countDown();
        }
    }

    static boolean isStdioMode(String[] args, Map<String, String> env) {
        return hasAnyFlag(args, "--mcp-stdio")
                || Boolean.parseBoolean(env.getOrDefault("DATASHEET_MCP_STDIO", "false"));
    }

    static boolean shouldOpenBrowser(String[] args, Map<String, String> env) {
        if (isStdioMode(args, env)) {
            return false;
        }
        if (hasAnyFlag(args, "--noopen", "--no-open")) {
            return false;
        }
        if (hasAnyFlag(args, "--open")) {
            return true;
        }
        return Boolean.parseBoolean(env.getOrDefault("DATASHEET_OPEN_BROWSER", "true"));
    }

    private static void registerDesktopLifecycleHandlers(CellEngineServer server, CountDownLatch shutdownLatch) {
        if (!"false".equalsIgnoreCase(System.getProperty("apple.awt.UIElement"))) {
            return;
        }
        try {
            if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) {
                return;
            }
            Desktop desktop = Desktop.getDesktop();
            if (desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
                desktop.setQuitHandler((event, response) -> {
                    shutdownLatch.countDown();
                    response.performQuit();
                });
            }
            if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) {
                desktop.addAppEventListener((AppReopenedListener) event ->
                        BrowserLauncher.openAsync(server.getSelfUrl()));
            }
        } catch (Throwable ignored) {
            // Desktop lifecycle integration is optional (e.g. headless or non-macOS environments).
        }
    }

    private static void printUsage() {
        System.out.println("""
                Usage: CellEngineMain [options]
                  --data-dir <path>      Root Datasheet data directory (env: DATASHEET_DATA_DIR)
                  --seed-dir <path>      Bundled seed datasheet/data dir copied on first launch (env: DATASHEET_SEED_DIR)
                  --host <addr>          HTTP bind address (default: 0.0.0.0, env: DATASHEET_HOST)
                  --port <port>          HTTP listen port (default: 8080, env: DATASHEET_PORT)
                  --cell-id <id>         Cell identifier (default: local-cell, env: DATASHEET_CELL_ID)
                  --bootstrap            Seed demo Inventory datasheet when empty (default: true)
                  --no-bootstrap         Do not seed demo Inventory datasheet when empty
                  --noopen, --no-open    Start without opening the default web browser
                  --open                 Force opening the default web browser on startup
                  --mcp-stdio            Run MCP JSON-RPC 2.0 server over stdin/stdout
                  -h, --help, -?         Show this help message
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
