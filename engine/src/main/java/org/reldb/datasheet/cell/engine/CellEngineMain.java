package org.reldb.datasheet.cell.engine;

import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.mcp.McpStdioTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.PrintStream;
import java.util.Map;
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
        Map<String, String> env = System.getenv();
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
        CellConfig config = CellConfig.fromEnvironment();
        if (stdioMode && isBlank(System.getenv("DATASHEET_PORT"))) {
            config = config.withHostPort("127.0.0.1", 0);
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
        return Boolean.parseBoolean(env.getOrDefault("DATASHEET_OPEN_BROWSER", "true"));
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

    private static boolean isBlank(String val) {
        return val == null || val.isBlank();
    }
}
