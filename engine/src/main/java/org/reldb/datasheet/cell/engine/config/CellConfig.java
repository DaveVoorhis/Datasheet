package org.reldb.datasheet.cell.engine.config;

import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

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
        String jwtAudience,
        String standaloneAppId) {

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
                null,
                null);
    }

    /**
     * Backward-compatible 14-argument constructor prior to standalone application mode.
     */
    public CellConfig(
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
        this(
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
                jwtAudience,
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
                jwtAudience,
                standaloneAppId);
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
                jwtAudience,
                standaloneAppId);
    }

    public CellConfig withStandaloneApp(String newStandaloneAppId) {
        String normalized = blankToNull(newStandaloneAppId);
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
                jwtAudience,
                normalized == null ? null : ApplicationDefinition.normalizeId(normalized));
    }

    public static CellConfig fromEnvironment() {
        return from(new String[0], System.getenv(), System.getProperties());
    }

    public static CellConfig from(String[] args, Map<String, String> env, Properties sysProps) {
        Map<String, String> cli = parseCliOptions(args);
        String cellId = resolve(cli.get("cell-id"), env, sysProps, "DATASHEET_CELL_ID", "datasheet.cell.id", "local-cell");
        String host = resolve(cli.get("host"), env, sysProps, "DATASHEET_HOST", "datasheet.host", "0.0.0.0");
        int port = Integer.parseInt(resolve(cli.get("port"), env, sysProps, "DATASHEET_PORT", "datasheet.port", "8080"));
        String explicitDataDir = resolve(
                cli.get("data-dir"), env, sysProps, "DATASHEET_DATA_DIR", "datasheet.data.dir", null);
        Path dataDir = explicitDataDir != null
                ? Path.of(explicitDataDir)
                : resolveDefaultDataDir(env, sysProps);
        boolean bootstrapDemo = Boolean.parseBoolean(resolve(
                cli.get("bootstrap"), env, sysProps, "DATASHEET_BOOTSTRAP_DEMO", "datasheet.bootstrap.demo", "true"));
        String workerBaseUrl = blankToNull(resolve(null, env, sysProps, "DATASHEET_WORKER_URL", "datasheet.worker.url", ""));
        String pythonWorkerUrl = blankToNull(resolve(null, env, sysProps, "DATASHEET_PYTHON_WORKER_URL", "datasheet.python.worker.url", ""));
        String jsWorkerUrl = blankToNull(resolve(null, env, sysProps, "DATASHEET_JS_WORKER_URL", "datasheet.js.worker.url", ""));

        boolean authEnabled = Boolean.parseBoolean(resolve(null, env, sysProps, "DATASHEET_AUTH_ENABLED", "datasheet.auth.enabled", "false"));
        String jwtSecret = blankToNull(EnvPlaceholderResolver.resolve(env(env, "DATASHEET_JWT_SECRET")));
        String jwtPublicKey = readEnvOrFile(env, "DATASHEET_JWT_PUBLIC_KEY", "DATASHEET_JWT_PUBLIC_KEY_FILE");
        String jwksJson = readEnvOrFile(env, "DATASHEET_JWKS_JSON", "DATASHEET_JWKS_FILE");
        String jwtIssuer = blankToNull(env(env, "DATASHEET_JWT_ISSUER"));
        String jwtAudience = blankToNull(env(env, "DATASHEET_JWT_AUDIENCE"));
        String cliApp = cli.get("app") != null ? cli.get("app") : cli.get("standalone-app");
        String rawStandaloneApp = resolve(
                cliApp, env, sysProps, "DATASHEET_STANDALONE_APP", "datasheet.standalone.app", null);
        String standaloneAppId = rawStandaloneApp == null ? null : ApplicationDefinition.normalizeId(rawStandaloneApp);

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
                jwtAudience,
                blankToNull(standaloneAppId));
    }

    public static Path resolveSeedDir(String[] args, Map<String, String> env, Properties sysProps) {
        Map<String, String> cli = parseCliOptions(args);
        String raw = resolve(cli.get("seed-dir"), env, sysProps, "DATASHEET_SEED_DIR", "datasheet.seed.dir", null);
        return raw == null ? null : Path.of(raw);
    }

    public static Path resolveDeployAppPath(String[] args, Map<String, String> env, Properties sysProps) {
        Map<String, String> cli = parseCliOptions(args);
        String raw = resolve(cli.get("deploy-app"), env, sysProps, "DATASHEET_DEPLOY_APP", "datasheet.deploy.app", null);
        return raw == null ? null : Path.of(raw);
    }

    public static boolean hasExplicitPort(String[] args, Map<String, String> env, Properties sysProps) {
        Map<String, String> cli = parseCliOptions(args);
        return resolve(cli.get("port"), env, sysProps, "DATASHEET_PORT", "datasheet.port", null) != null;
    }

    public String selfBaseUrl() {
        String displayHost = "0.0.0.0".equals(host) ? "localhost" : host;
        return "http://" + displayHost + ":" + port;
    }

    private static Path resolveDefaultDataDir(Map<String, String> env, Properties sysProps) {
        boolean packaged = Boolean.parseBoolean(
                resolve(null, env, sysProps, "DATASHEET_PACKAGED", "datasheet.packaged", "false"));
        if (!packaged) {
            return Path.of(".datasheet-data");
        }
        String customDefault = resolve(
                null, env, sysProps, "DATASHEET_DEFAULT_DATA_DIR", "datasheet.default.data.dir", null);
        if (customDefault != null) {
            return Path.of(customDefault);
        }
        String userHome = sysProps != null ? blankToNull(sysProps.getProperty("user.home")) : null;
        if (userHome == null) {
            userHome = blankToNull(System.getProperty("user.home"));
        }
        Path homeBase = userHome != null ? Path.of(userHome) : Path.of(".");
        String appName = resolve(null, env, sysProps, "DATASHEET_APP_NAME", "datasheet.app.name", "Datasheet");
        if (appName == null || "Datasheet".equalsIgnoreCase(appName)) {
            return homeBase.resolve(".datasheet-data");
        }
        return homeBase.resolve(".datasheet-apps").resolve(sanitizeDirName(appName));
    }

    private static String sanitizeDirName(String raw) {
        String cleaned = raw.trim().replaceAll("[^A-Za-z0-9._-]+", "-");
        return cleaned.isEmpty() ? "app" : cleaned;
    }

    private static Map<String, String> parseCliOptions(String[] args) {
        Map<String, String> opts = new LinkedHashMap<>();
        if (args == null) {
            return opts;
        }
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || arg.isBlank()) {
                continue;
            }
            if ("--no-bootstrap".equalsIgnoreCase(arg)) {
                opts.put("bootstrap", "false");
                continue;
            }
            if ("--bootstrap".equalsIgnoreCase(arg)) {
                opts.put("bootstrap", "true");
                continue;
            }
            if (!arg.startsWith("--")) {
                continue;
            }
            String body = arg.substring(2);
            int eq = body.indexOf('=');
            if (eq > 0) {
                String key = body.substring(0, eq).toLowerCase(Locale.ROOT);
                String val = body.substring(eq + 1);
                opts.put(key, val);
                continue;
            }
            String key = body.toLowerCase(Locale.ROOT);
            if (("cell-id".equals(key) || "host".equals(key) || "port".equals(key)
                    || "data-dir".equals(key) || "seed-dir".equals(key) || "bootstrap".equals(key)
                    || "app".equals(key) || "standalone-app".equals(key) || "deploy-app".equals(key))
                    && i + 1 < args.length) {
                opts.put(key, args[++i]);
            }
        }
        return opts;
    }

    private static String resolve(
            String cliValue,
            Map<String, String> env,
            Properties sysProps,
            String envKey,
            String propKey,
            String defaultValue) {
        String val = blankToNull(cliValue);
        if (val != null) {
            return val;
        }
        if (env != null && envKey != null) {
            val = blankToNull(env.get(envKey));
            if (val != null) {
                return val;
            }
        }
        if (sysProps != null && propKey != null) {
            val = blankToNull(sysProps.getProperty(propKey));
            if (val != null) {
                return val;
            }
        }
        return defaultValue;
    }

    private static String readEnvOrFile(Map<String, String> env, String valueKey, String fileKey) {
        String direct = blankToNull(EnvPlaceholderResolver.resolve(env(env, valueKey)));
        if (direct != null) {
            return direct;
        }
        String filePath = blankToNull(env(env, fileKey));
        if (filePath != null) {
            try {
                return Files.readString(Path.of(filePath));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static String env(Map<String, String> env, String key) {
        String val = env == null ? null : env.get(key);
        return (val == null || val.isBlank()) ? "" : val;
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }
}
