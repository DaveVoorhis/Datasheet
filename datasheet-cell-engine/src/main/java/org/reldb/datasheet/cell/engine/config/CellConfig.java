package org.reldb.datasheet.cell.engine.config;

import java.nio.file.Path;

/**
 * Runtime configuration for a Datasheet Cell instance.
 */
public record CellConfig(
        String cellId,
        String host,
        int port,
        Path dataDir,
        boolean bootstrapDemo,
        String workerBaseUrl) {

    public static CellConfig fromEnvironment() {
        String cellId = env("DATASHEET_CELL_ID", "local-cell");
        String host = env("DATASHEET_HOST", "0.0.0.0");
        int port = Integer.parseInt(env("DATASHEET_PORT", "8080"));
        Path dataDir = Path.of(env("DATASHEET_DATA_DIR", ".datasheet-data"));
        boolean bootstrapDemo = Boolean.parseBoolean(env("DATASHEET_BOOTSTRAP_DEMO", "true"));
        String workerBaseUrl = env("DATASHEET_WORKER_URL", "");
        return new CellConfig(
                cellId,
                host,
                port,
                dataDir,
                bootstrapDemo,
                workerBaseUrl.isBlank() ? null : workerBaseUrl);
    }

    public String selfBaseUrl() {
        String displayHost = "0.0.0.0".equals(host) ? "localhost" : host;
        return "http://" + displayHost + ":" + port;
    }

    private static String env(String key, String defaultValue) {
        String val = System.getenv(key);
        return (val == null || val.isBlank()) ? defaultValue : val;
    }
}
