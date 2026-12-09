package org.reldb.datasheet.cell.engine;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.config.CellConfig;

import java.util.concurrent.CountDownLatch;

/**
 * Main entry point for starting a standalone Datasheet Cell Engine.
 */
@Slf4j
public final class CellEngineMain {

    public static void main(String[] args) throws Exception {
        CellConfig config = CellConfig.fromEnvironment();
        CountDownLatch shutdownLatch = new CountDownLatch(1);
        try (CellEngineServer server = new CellEngineServer(config)) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                log.info("Shutting down Datasheet Cell Engine '{}'...", config.cellId());
                shutdownLatch.countDown();
            }));
            server.start();
            shutdownLatch.await();
        }
    }
}
