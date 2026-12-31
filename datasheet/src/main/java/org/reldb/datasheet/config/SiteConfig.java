package org.reldb.datasheet.config;

import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.iam.IamStorageConfig;
import org.reldb.datasheet.mcp.McpPolicyConfig;
import org.reldb.datasheet.mcp.McpProfile;
import org.reldb.datasheet.util.UrlPathSupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Runtime configuration for a Datasheet Site instance.
 */
public record SiteConfig(
        String siteId,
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
        String standaloneAppId,
        String corsOrigins,
        String workerSecret,
        IamStorageConfig iamStorage,
        String standaloneDatasheetId,
        McpPolicyConfig mcpPolicy,
        boolean coreOnly) {

    public SiteConfig {
        if (iamStorage == null) {
            iamStorage = IamStorageConfig.defaults();
        }
        standaloneDatasheetId = blankToNull(standaloneDatasheetId);
        if (mcpPolicy == null) {
            mcpPolicy = McpPolicyConfig.empty();
        }
        if (coreOnly && blankToNull(standaloneAppId) != null) {
            throw new IllegalArgumentException("--core-only cannot be combined with --app / standaloneAppId");
        }
    }

    /**
     * Backward-compatible 20-argument constructor prior to {@code --core-only} mode.
     */
    public SiteConfig(
            String siteId,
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
            String standaloneAppId,
            String corsOrigins,
            String workerSecret,
            IamStorageConfig iamStorage,
            String standaloneDatasheetId,
            McpPolicyConfig mcpPolicy) {
        this(siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience,
                standaloneAppId, corsOrigins, workerSecret, iamStorage,
                standaloneDatasheetId, mcpPolicy, false);
    }

    /**
     * Backward-compatible 19-argument constructor prior to MCP tool profiles.
     */
    public SiteConfig(
            String siteId,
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
            String standaloneAppId,
            String corsOrigins,
            String workerSecret,
            IamStorageConfig iamStorage,
            String standaloneDatasheetId) {
        this(siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience,
                standaloneAppId, corsOrigins, workerSecret, iamStorage,
                standaloneDatasheetId, McpPolicyConfig.empty(), false);
    }

    /**
     * Backward-compatible 18-argument constructor prior to standalone datasheet scoping.
     */
    public SiteConfig(
            String siteId,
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
            String standaloneAppId,
            String corsOrigins,
            String workerSecret,
            IamStorageConfig iamStorage) {
        this(siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience,
                standaloneAppId, corsOrigins, workerSecret, iamStorage, null);
    }

    /**
     * Backward-compatible 17-argument constructor prior to portable IAM storage config.
     */
    public SiteConfig(
            String siteId,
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
            String standaloneAppId,
            String corsOrigins,
            String workerSecret) {
        this(siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience,
                standaloneAppId, corsOrigins, workerSecret, IamStorageConfig.defaults());
    }

    /**
     * Backward-compatible 6-argument constructor for local/test setup.
     */
    public SiteConfig(
            String siteId,
            String host,
            int port,
            Path dataDir,
            boolean bootstrapDemo,
            String workerBaseUrl) {
        this(siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                null, null, false, null, null, null, null, null, null, null, null);
    }

    /**
     * Backward-compatible 14-argument constructor prior to standalone application mode.
     */
    public SiteConfig(
            String siteId,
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
        this(siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience, null, null, null);
    }

    /**
     * Backward-compatible 15-argument constructor prior to CORS/worker-secret config.
     */
    public SiteConfig(
            String siteId,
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
        this(siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience, standaloneAppId, null, null);
    }

    public SiteConfig withAuth(
            boolean authEnabled,
            String jwtSecret,
            String jwtPublicKeyPem,
            String jwksJson,
            String jwtIssuer,
            String jwtAudience) {
        return new SiteConfig(
                siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience, standaloneAppId, corsOrigins, workerSecret,
                iamStorage, standaloneDatasheetId, mcpPolicy, coreOnly);
    }

    public SiteConfig withIamStorage(IamStorageConfig newIamStorage) {
        return new SiteConfig(
                siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience, standaloneAppId, corsOrigins, workerSecret,
                newIamStorage == null ? IamStorageConfig.defaults() : newIamStorage,
                standaloneDatasheetId, mcpPolicy, coreOnly);
    }

    public SiteConfig withHostPort(String newHost, int newPort) {
        return new SiteConfig(
                siteId, newHost, newPort, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience, standaloneAppId, corsOrigins, workerSecret,
                iamStorage, standaloneDatasheetId, mcpPolicy, coreOnly);
    }

    public SiteConfig withStandaloneApp(String newStandaloneAppId) {
        return withStandaloneApp(newStandaloneAppId, standaloneDatasheetId);
    }

    public SiteConfig withStandaloneApp(String newStandaloneAppId, String newStandaloneDatasheetId) {
        String normalized = blankToNull(newStandaloneAppId);
        return new SiteConfig(
                siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience,
                normalized == null ? null : ApplicationDefinition.normalizeId(normalized),
                corsOrigins, workerSecret, iamStorage, blankToNull(newStandaloneDatasheetId),
                mcpPolicy, coreOnly);
    }

    public SiteConfig withMcpPolicy(McpPolicyConfig newMcpPolicy) {
        return new SiteConfig(
                siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience, standaloneAppId, corsOrigins, workerSecret,
                iamStorage, standaloneDatasheetId,
                newMcpPolicy == null ? McpPolicyConfig.empty() : newMcpPolicy, coreOnly);
    }

    public SiteConfig withMcpProfile(McpProfile profile) {
        return withMcpPolicy(new McpPolicyConfig(
                profile, mcpPolicy.allowTools(), mcpPolicy.denyTools(),
                mcpPolicy.requireApproval(), mcpPolicy.requireApprovalRoles()));
    }

    public SiteConfig withCoreOnly(boolean newCoreOnly) {
        return new SiteConfig(
                siteId, host, port, dataDir, bootstrapDemo, workerBaseUrl,
                pythonWorkerBaseUrl, jsWorkerBaseUrl, authEnabled, jwtSecret,
                jwtPublicKeyPem, jwksJson, jwtIssuer, jwtAudience, standaloneAppId, corsOrigins, workerSecret,
                iamStorage, standaloneDatasheetId, mcpPolicy, newCoreOnly);
    }

    public static SiteConfig fromEnvironment() {
        return from(new String[0], System.getenv(), System.getProperties());
    }

    public static SiteConfig from(String[] args, Map<String, String> env, Properties sysProps) {
        Map<String, String> cli = parseCliOptions(args);
        String cliSiteId = cli.get("site-id") != null ? cli.get("site-id") : cli.get("cell-id");
        String siteId = resolve(cliSiteId, env, sysProps, "DATASHEET_SITE_ID", "datasheet.site.id", null);
        if (siteId == null) {
            siteId = resolve(null, env, sysProps, "DATASHEET_CELL_ID", "datasheet.cell.id", "local-site");
        }
        String host = resolve(cli.get("host"), env, sysProps, "DATASHEET_HOST", "datasheet.host", "127.0.0.1");
        String rawPort = resolve(cli.get("port"), env, sysProps, "DATASHEET_PORT", "datasheet.port", "8080");
        int port;
        try {
            port = Integer.parseInt(rawPort);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid port value '" + rawPort + "': expected integer between 0 and 65535", e);
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Port out of range (" + port + "): expected integer between 0 and 65535");
        }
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
        String jwtSecret = blankToNull(resolve(null, env, sysProps, "DATASHEET_JWT_SECRET", "datasheet.jwt.secret", null));
        String jwtPublicKey = readEnvOrFile(env, sysProps,
                "DATASHEET_JWT_PUBLIC_KEY", "datasheet.jwt.public.key",
                "DATASHEET_JWT_PUBLIC_KEY_FILE", "datasheet.jwt.public.key.file");
        String jwksJson = readEnvOrFile(env, sysProps,
                "DATASHEET_JWKS_JSON", "datasheet.jwks.json",
                "DATASHEET_JWKS_FILE", "datasheet.jwks.file");
        String jwtIssuer = blankToNull(resolve(null, env, sysProps, "DATASHEET_JWT_ISSUER", "datasheet.jwt.issuer", null));
        String jwtAudience = blankToNull(resolve(null, env, sysProps, "DATASHEET_JWT_AUDIENCE", "datasheet.jwt.audience", null));
        String corsOrigins = blankToNull(resolve(cli.get("cors-origins"), env, sysProps,
                "DATASHEET_CORS_ORIGINS", "datasheet.cors.origins", null));
        String workerSecret = blankToNull(resolve(null, env, sysProps,
                "DATASHEET_WORKER_SECRET", "datasheet.worker.secret", null));
        String cliApp = cli.get("app") != null ? cli.get("app") : cli.get("standalone-app");
        String rawStandaloneApp = resolve(
                cliApp, env, sysProps, "DATASHEET_STANDALONE_APP", "datasheet.standalone.app", null);
        String standaloneAppId = rawStandaloneApp == null ? null : ApplicationDefinition.normalizeId(rawStandaloneApp);
        String cliDs = cli.get("datasheet") != null ? cli.get("datasheet") : cli.get("standalone-datasheet");
        String standaloneDatasheetId = blankToNull(resolve(
                cliDs, env, sysProps, "DATASHEET_STANDALONE_DATASHEET", "datasheet.standalone.datasheet", null));

        String iamDbUrl = blankToNull(resolve(cli.get("iam-db-url"), env, sysProps,
                "DATASHEET_IAM_DB_URL", "datasheet.iam.db.url", null));
        String iamDbUser = blankToNull(resolve(cli.get("iam-db-user"), env, sysProps,
                "DATASHEET_IAM_DB_USER", "datasheet.iam.db.user", null));
        String iamDbPass = resolve(cli.get("iam-db-password"), env, sysProps,
                "DATASHEET_IAM_DB_PASSWORD", "datasheet.iam.db.password", null);
        String iamDbDriver = blankToNull(resolve(cli.get("iam-db-driver"), env, sysProps,
                "DATASHEET_IAM_DB_DRIVER", "datasheet.iam.db.driver", null));
        String rawIamPool = blankToNull(resolve(null, env, sysProps,
                "DATASHEET_IAM_DB_POOL_SIZE", "datasheet.iam.db.pool.size", null));
        Integer iamPoolSize = rawIamPool != null ? parsePositiveInt(rawIamPool) : null;
        String bootstrapAdmin = blankToNull(resolve(cli.get("bootstrap-admin"), env, sysProps,
                "DATASHEET_BOOTSTRAP_ADMIN", "datasheet.bootstrap.admin", null));
        String publicBaseUrl = blankToNull(resolve(cli.get("public-base-url"), env, sysProps,
                "DATASHEET_PUBLIC_BASE_URL", "datasheet.public.base.url", null));
        String sessionSecret = blankToNull(resolve(null, env, sysProps,
                "DATASHEET_IAM_SESSION_SECRET", "datasheet.iam.session.secret", null));
        long sessionTtl = parsePositiveLong(
                resolve(null, env, sysProps, "DATASHEET_IAM_SESSION_TTL", "datasheet.iam.session.ttl", null),
                IamStorageConfig.DEFAULT_SESSION_TTL_SECONDS);
        long sessionIdleTtl = parsePositiveLong(
                resolve(null, env, sysProps, "DATASHEET_IAM_SESSION_IDLE_TTL", "datasheet.iam.session.idle.ttl", null),
                IamStorageConfig.DEFAULT_SESSION_IDLE_TTL_SECONDS);
        boolean allowPrivateIdp = Boolean.parseBoolean(resolve(null, env, sysProps,
                "DATASHEET_IAM_ALLOW_PRIVATE_IDP", "datasheet.iam.allow.private.idp", "true"));
        IamStorageConfig iamStorage = new IamStorageConfig(
                iamDbUrl, iamDbUser, iamDbPass, iamDbDriver, iamPoolSize,
                bootstrapAdmin, publicBaseUrl, sessionSecret,
                sessionTtl, sessionIdleTtl, allowPrivateIdp);

        String rawMcpProfile = blankToNull(resolve(cli.get("mcp-profile"), env, sysProps,
                "DATASHEET_MCP_PROFILE", "datasheet.mcp.profile", null));
        McpProfile mcpProfile = McpProfile.parseStrict(rawMcpProfile);
        String rawMcpAllow = resolve(cli.get("mcp-tools-allow"), env, sysProps,
                "DATASHEET_MCP_TOOLS_ALLOW", "datasheet.mcp.tools.allow", null);
        String rawMcpDeny = resolve(cli.get("mcp-tools-deny"), env, sysProps,
                "DATASHEET_MCP_TOOLS_DENY", "datasheet.mcp.tools.deny", null);
        McpPolicyConfig mcpPolicy = new McpPolicyConfig(
                mcpProfile,
                McpPolicyConfig.parseCsvToolList(rawMcpAllow),
                McpPolicyConfig.parseCsvToolList(rawMcpDeny));

        boolean coreOnly = Boolean.parseBoolean(resolve(cli.get("core-only"), env, sysProps,
                "DATASHEET_CORE_ONLY", "datasheet.core.only", "false"));

        return new SiteConfig(
                siteId,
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
                blankToNull(standaloneAppId),
                corsOrigins,
                workerSecret,
                iamStorage,
                standaloneDatasheetId,
                mcpPolicy,
                coreOnly);
    }

    public record IamMigrationCliOptions(
            boolean enabled,
            String targetUrl,
            String targetUser,
            String targetPassword,
            String targetDriver,
            boolean includeSessions,
            boolean includeAudit,
            boolean replace) {
    }

    public static IamMigrationCliOptions resolveIamMigrationOptions(
            String[] args, Map<String, String> env, Properties sysProps) {
        Map<String, String> cli = parseCliOptions(args);
        boolean enabled = Boolean.parseBoolean(cli.getOrDefault("migrate-iam-db", "false"));
        if (!enabled) {
            return new IamMigrationCliOptions(false, null, null, null, null, false, false, false);
        }
        String targetUrl = blankToNull(resolve(cli.get("iam-target-url"), env, sysProps,
                "DATASHEET_IAM_TARGET_URL", "datasheet.iam.target.url", null));
        String targetUser = blankToNull(resolve(cli.get("iam-target-user"), env, sysProps,
                "DATASHEET_IAM_TARGET_USER", "datasheet.iam.target.user", null));
        String targetPassword = resolve(cli.get("iam-target-password"), env, sysProps,
                "DATASHEET_IAM_TARGET_PASSWORD", "datasheet.iam.target.password", null);
        String targetDriver = blankToNull(resolve(cli.get("iam-target-driver"), env, sysProps,
                "DATASHEET_IAM_TARGET_DRIVER", "datasheet.iam.target.driver", null));
        boolean includeSessions = Boolean.parseBoolean(cli.getOrDefault("iam-include-sessions", "false"));
        boolean includeAudit = Boolean.parseBoolean(cli.getOrDefault("iam-include-audit", "true"));
        boolean replace = Boolean.parseBoolean(cli.getOrDefault("iam-replace", "false"));
        return new IamMigrationCliOptions(
                true, targetUrl, targetUser, targetPassword, targetDriver,
                includeSessions, includeAudit, replace);
    }

    public record BackupCliOptions(
            boolean enabled,
            String backupDatasheetId,
            boolean backupAll,
            String outputPath,
            String inspectPath,
            String restorePath,
            String targetDatasheetId,
            String externalDbStrategy,
            boolean includeSecrets,
            boolean includeDatabases,
            boolean includeExternalDatabases,
            boolean includeExternalFiles,
            boolean includeUiState,
            boolean timestamped,
            boolean overwrite,
            boolean activate,
            boolean restoreDatabases,
            boolean verifyChecksums) {
    }

    public static BackupCliOptions resolveBackupCliOptions(String[] args) {
        Map<String, String> cli = parseCliOptions(args);
        String backupDs = blankToNull(cli.get("backup-datasheet"));
        boolean backupAll = Boolean.parseBoolean(cli.getOrDefault("backup-all-datasheets", "false"));
        String inspectPath = blankToNull(cli.get("inspect-backup"));
        String restorePath = blankToNull(cli.get("restore-datasheet"));
        boolean enabled = backupDs != null || backupAll || inspectPath != null || restorePath != null;
        if (!enabled) {
            return new BackupCliOptions(false, null, false, null, null, null, null,
                    "CONVERT_TO_SQLITE", false, true, true, true, false, true, false, false, true, true);
        }
        String outputPath = blankToNull(cli.get("backup-output"));
        String targetId = blankToNull(cli.get("target-datasheet-id"));
        String extStrategy = blankToNull(cli.get("external-db-strategy"));
        return new BackupCliOptions(
                true,
                backupDs,
                backupAll,
                outputPath,
                inspectPath,
                restorePath,
                targetId,
                extStrategy == null ? "CONVERT_TO_SQLITE" : extStrategy,
                Boolean.parseBoolean(cli.getOrDefault("backup-include-secrets", "false")),
                !Boolean.parseBoolean(cli.getOrDefault("backup-no-databases", "false")),
                !Boolean.parseBoolean(cli.getOrDefault("backup-no-external-dbs", "false")),
                !Boolean.parseBoolean(cli.getOrDefault("backup-no-external-files", "false")),
                Boolean.parseBoolean(cli.getOrDefault("backup-include-ui-state", "false")),
                !Boolean.parseBoolean(cli.getOrDefault("backup-no-timestamp", "false")),
                Boolean.parseBoolean(cli.getOrDefault("restore-overwrite", "false")),
                Boolean.parseBoolean(cli.getOrDefault("restore-activate", "false")),
                !Boolean.parseBoolean(cli.getOrDefault("restore-no-databases", "false")),
                !Boolean.parseBoolean(cli.getOrDefault("restore-no-verify", "false")));
    }

    private static int parsePositiveInt(String raw) {
        try {
            int val = Integer.parseInt(raw.trim());
            if (val <= 0) {
                throw new IllegalArgumentException("DATASHEET_IAM_DB_POOL_SIZE must be > 0, got: " + raw);
            }
            return val;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for DATASHEET_IAM_DB_POOL_SIZE: " + raw, e);
        }
    }

    private static long parsePositiveLong(String raw, long defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            long val = Long.parseLong(raw.trim());
            return val > 0 ? val : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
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
        String displayHost = "0.0.0.0".equals(host) || "::".equals(host) ? "localhost" : host;
        return UrlPathSupport.formatHttpUrl(displayHost, port);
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
        String cleaned = raw == null ? "" : raw.trim().replaceAll("[^A-Za-z0-9._-]+", "-");
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "app";
        }
        return cleaned;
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
            if ("--core-only".equalsIgnoreCase(arg)) {
                opts.put("core-only", "true");
                continue;
            }
            if ("--bootstrap".equalsIgnoreCase(arg)) {
                opts.put("bootstrap", "true");
                continue;
            }
            if ("--migrate-iam-db".equalsIgnoreCase(arg)) {
                opts.put("migrate-iam-db", "true");
                continue;
            }
            if ("--iam-include-sessions".equalsIgnoreCase(arg)) {
                opts.put("iam-include-sessions", "true");
                continue;
            }
            if ("--iam-include-audit".equalsIgnoreCase(arg)) {
                opts.put("iam-include-audit", "true");
                continue;
            }
            if ("--iam-replace".equalsIgnoreCase(arg)) {
                opts.put("iam-replace", "true");
                continue;
            }
            if ("--backup-all-datasheets".equalsIgnoreCase(arg)) {
                opts.put("backup-all-datasheets", "true");
                continue;
            }
            if ("--backup-include-secrets".equalsIgnoreCase(arg)) {
                opts.put("backup-include-secrets", "true");
                continue;
            }
            if ("--backup-no-databases".equalsIgnoreCase(arg)) {
                opts.put("backup-no-databases", "true");
                continue;
            }
            if ("--backup-no-external-dbs".equalsIgnoreCase(arg)) {
                opts.put("backup-no-external-dbs", "true");
                continue;
            }
            if ("--backup-no-external-files".equalsIgnoreCase(arg)) {
                opts.put("backup-no-external-files", "true");
                continue;
            }
            if ("--backup-include-ui-state".equalsIgnoreCase(arg)) {
                opts.put("backup-include-ui-state", "true");
                continue;
            }
            if ("--backup-no-timestamp".equalsIgnoreCase(arg)) {
                opts.put("backup-no-timestamp", "true");
                continue;
            }
            if ("--restore-overwrite".equalsIgnoreCase(arg)) {
                opts.put("restore-overwrite", "true");
                continue;
            }
            if ("--restore-activate".equalsIgnoreCase(arg)) {
                opts.put("restore-activate", "true");
                continue;
            }
            if ("--restore-no-databases".equalsIgnoreCase(arg)) {
                opts.put("restore-no-databases", "true");
                continue;
            }
            if ("--restore-no-verify".equalsIgnoreCase(arg)) {
                opts.put("restore-no-verify", "true");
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
            if ("site-id".equals(key) || "cell-id".equals(key) || "host".equals(key) || "port".equals(key)
                    || "data-dir".equals(key) || "seed-dir".equals(key) || "bootstrap".equals(key)
                    || "app".equals(key) || "standalone-app".equals(key) || "deploy-app".equals(key)
                    || "datasheet".equals(key) || "standalone-datasheet".equals(key)
                    || "cors-origins".equals(key)
                    || "iam-db-url".equals(key) || "iam-db-user".equals(key) || "iam-db-password".equals(key)
                    || "iam-db-driver".equals(key) || "public-base-url".equals(key) || "bootstrap-admin".equals(key)
                    || "iam-target-url".equals(key) || "iam-target-user".equals(key)
                    || "iam-target-password".equals(key) || "iam-target-driver".equals(key)
                    || "backup-datasheet".equals(key) || "backup-output".equals(key)
                    || "inspect-backup".equals(key) || "restore-datasheet".equals(key)
                    || "target-datasheet-id".equals(key) || "external-db-strategy".equals(key)
                    || "mcp-profile".equals(key) || "mcp-tools-allow".equals(key) || "mcp-tools-deny".equals(key)) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value for option --" + key);
                }
                String next = args[i + 1];
                if (next != null && next.startsWith("--") && !"bootstrap".equals(key)) {
                    throw new IllegalArgumentException("Missing value for option --" + key + " (got flag '" + next + "')");
                }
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

    private static String readEnvOrFile(
            Map<String, String> env,
            Properties sysProps,
            String valueEnvKey,
            String valuePropKey,
            String fileEnvKey,
            String filePropKey) {
        String direct = blankToNull(resolve(null, env, sysProps, valueEnvKey, valuePropKey, null));
        if (direct != null) {
            return direct;
        }
        String filePath = blankToNull(resolve(null, env, sysProps, fileEnvKey, filePropKey, null));
        if (filePath != null) {
            Path path = Path.of(filePath);
            try {
                return Files.readString(path);
            } catch (IOException e) {
                throw new IllegalArgumentException("Failed to read " + fileEnvKey + " file '" + path + "': " + e.getMessage(), e);
            }
        }
        return null;
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }
}
