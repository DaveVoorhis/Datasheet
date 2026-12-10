package org.reldb.datasheet.cell.engine.config;

import java.nio.file.Files;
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
        String workerBaseUrl,
        String pythonWorkerBaseUrl,
        String jsWorkerBaseUrl,
        boolean authEnabled,
        String jwtSecret,
        String jwtPublicKeyPem,
        String jwksJson,
        String jwtIssuer,
        String jwtAudience) {

    /**
     * Backward-compatible 6-argument constructor for local/test setup.
     */
    public CellConfig(
            String cellId,
            String host,
            int port,
            Path dataDir,
            boolean bootstrapDemo,
            String workerBaseUrl) {
        this(
                cellId,
                host,
                port,
                dataDir,
                bootstrapDemo,
                workerBaseUrl,
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                null);
    }

    public CellConfig withAuth(
            boolean authEnabled,
            String jwtSecret,
            String jwtPublicKeyPem,
            String jwksJson,
            String jwtIssuer,
            String jwtAudience) {
        return new CellConfig(
                cellId,
                host,
                port,
                dataDir,
                bootstrapDemo,
                workerBaseUrl,
                pythonWorkerBaseUrl,
                jsWorkerBaseUrl,
                authEnabled,
                jwtSecret,
                jwtPublicKeyPem,
                jwksJson,
                jwtIssuer,
                jwtAudience);
    }

    public CellConfig withHostPort(String newHost, int newPort) {
        return new CellConfig(
                cellId,
                newHost,
                newPort,
                dataDir,
                bootstrapDemo,
                workerBaseUrl,
                pythonWorkerBaseUrl,
                jsWorkerBaseUrl,
                authEnabled,
                jwtSecret,
                jwtPublicKeyPem,
                jwksJson,
                jwtIssuer,
                jwtAudience);
    }

    public static CellConfig fromEnvironment() {
        String cellId = env("DATASHEET_CELL_ID", "local-cell");
        String host = env("DATASHEET_HOST", "0.0.0.0");
        int port = Integer.parseInt(env("DATASHEET_PORT", "8080"));
        Path dataDir = Path.of(env("DATASHEET_DATA_DIR", ".datasheet-data"));
        boolean bootstrapDemo = Boolean.parseBoolean(env("DATASHEET_BOOTSTRAP_DEMO", "true"));
        String workerBaseUrl = blankToNull(env("DATASHEET_WORKER_URL", ""));
        String pythonWorkerUrl = blankToNull(env("DATASHEET_PYTHON_WORKER_URL", ""));
        String jsWorkerUrl = blankToNull(env("DATASHEET_JS_WORKER_URL", ""));

        boolean authEnabled = Boolean.parseBoolean(env("DATASHEET_AUTH_ENABLED", "false"));
        String jwtSecret = blankToNull(EnvPlaceholderResolver.resolve(env("DATASHEET_JWT_SECRET", "")));
        String jwtPublicKey = readEnvOrFile("DATASHEET_JWT_PUBLIC_KEY", "DATASHEET_JWT_PUBLIC_KEY_FILE");
        String jwksJson = readEnvOrFile("DATASHEET_JWKS_JSON", "DATASHEET_JWKS_FILE");
        String jwtIssuer = blankToNull(env("DATASHEET_JWT_ISSUER", ""));
        String jwtAudience = blankToNull(env("DATASHEET_JWT_AUDIENCE", ""));

        return new CellConfig(
                cellId,
                host,
                port,
                dataDir,
                bootstrapDemo,
                workerBaseUrl,
                pythonWorkerUrl,
                jsWorkerUrl,
                authEnabled,
                jwtSecret,
                jwtPublicKey,
                jwksJson,
                jwtIssuer,
                jwtAudience);
    }

    public String selfBaseUrl() {
        String displayHost = "0.0.0.0".equals(host) ? "localhost" : host;
        return "http://" + displayHost + ":" + port;
    }

    private static String readEnvOrFile(String valueKey, String fileKey) {
        String direct = blankToNull(EnvPlaceholderResolver.resolve(env(valueKey, "")));
        if (direct != null) {
            return direct;
        }
        String filePath = blankToNull(env(fileKey, ""));
        if (filePath != null) {
            try {
                return Files.readString(Path.of(filePath));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static String env(String key, String defaultValue) {
        String val = System.getenv(key);
        return (val == null || val.isBlank()) ? defaultValue : val;
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }
}
