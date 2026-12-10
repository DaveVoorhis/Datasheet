package org.reldb.datasheet.cell.engine;

import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.mcp.McpStdioTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.PrintStream;
import java.util.concurrent.CountDownLatch;

/**
 * Main entry point for starting a standalone Datasheet Cell Engine,
 * or running as a local MCP stdio server ({@code --mcp-stdio}).
 */
public final class CellEngineMain {

    public static void main(String[] args) throws Exception {
        boolean stdioMode = hasMcpStdioFlag(args)
                || Boolean.parseBoolean(System.getenv().getOrDefault("DATASHEET_MCP_STDIO", "false"));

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
            config = new CellConfig(
                    config.cellId(),
                    "127.0.0.1",
                    0,
                    config.dataDir(),
                    config.bootstrapDemo(),
                    config.workerBaseUrl());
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
            shutdownLatch.await();
        } finally {
            closedLatch.countDown();
        }
    }

    private static boolean hasMcpStdioFlag(String[] args) {
        if (args == null) {
            return false;
        }
        for (String arg : args) {
            if ("--mcp-stdio".equalsIgnoreCase(arg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlank(String val) {
        return val == null || val.isBlank();
    }
}
