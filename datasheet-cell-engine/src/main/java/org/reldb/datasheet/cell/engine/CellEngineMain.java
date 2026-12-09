package org.reldb.datasheet.cell.engine;

import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Main entry point for starting a standalone Datasheet Cell Engine.
 */
public final class CellEngineMain {

    private static final Logger log = LoggerFactory.getLogger(CellEngineMain.class);

    public static void main(String[] args) throws Exception {
        CellConfig config = CellConfig.fromEnvironment();
        CellEngineServer server = new CellEngineServer(config);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Shutting down Datasheet Cell Engine '{}'...", config.cellId());
            server.close();
        }));
        server.start();
    }
}
