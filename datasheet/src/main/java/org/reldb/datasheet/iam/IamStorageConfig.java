package org.reldb.datasheet.iam;

/**
 * Storage, session, and IDAM runtime configuration for the portable IAM subsystem.
 *
 * <p>When {@code jdbcUrl} is null or blank, Datasheet defaults to an embedded SQLite database
 * at {@code <dataDir>/iam.db}. Server deployments can point this to PostgreSQL, SQL Server,
 * MySQL/MariaDB, Oracle, or cloud-managed DBMSs via environment variables or CLI flags.</p>
 */
public record IamStorageConfig(
        String jdbcUrl,
        String username,
        String password,
        String driverClassName,
        Integer maxPoolSize,
        String bootstrapAdmin,
        String publicBaseUrl,
        String sessionSecret,
        long sessionTtlSeconds,
        long sessionIdleTtlSeconds,
        boolean allowPrivateIdpUrls) {

    public static final long DEFAULT_SESSION_TTL_SECONDS = 28_800L;      // 8 hours
    public static final long DEFAULT_SESSION_IDLE_TTL_SECONDS = 3_600L;  // 1 hour
    public static final int DEFAULT_SQLITE_POOL_SIZE = 4;
    public static final int DEFAULT_SERVER_POOL_SIZE = 16;

    public IamStorageConfig {
        jdbcUrl = blankToNull(jdbcUrl);
        username = blankToNull(username);
        password = (password == null || password.isEmpty()) ? null : password;
        driverClassName = blankToNull(driverClassName);
        bootstrapAdmin = blankToNull(bootstrapAdmin);
        publicBaseUrl = stripTrailingSlash(blankToNull(publicBaseUrl));
        sessionSecret = blankToNull(sessionSecret);
        if (sessionTtlSeconds <= 0) {
            sessionTtlSeconds = DEFAULT_SESSION_TTL_SECONDS;
        }
        if (sessionIdleTtlSeconds <= 0) {
            sessionIdleTtlSeconds = DEFAULT_SESSION_IDLE_TTL_SECONDS;
        }
        if (maxPoolSize != null && maxPoolSize <= 0) {
            maxPoolSize = null;
        }
    }

    public static IamStorageConfig defaults() {
        return new IamStorageConfig(
                null, null, null, null, null,
                null, null, null,
                DEFAULT_SESSION_TTL_SECONDS,
                DEFAULT_SESSION_IDLE_TTL_SECONDS,
                true);
    }

    public IamStorageConfig withJdbc(String url, String user, String pass, String driver, Integer poolSize) {
        return new IamStorageConfig(
                url, user, pass, driver, poolSize,
                bootstrapAdmin, publicBaseUrl, sessionSecret,
                sessionTtlSeconds, sessionIdleTtlSeconds, allowPrivateIdpUrls);
    }

    public IamStorageConfig withAllowPrivateIdpUrls(boolean allow) {
        return new IamStorageConfig(
                jdbcUrl, username, password, driverClassName, maxPoolSize,
                bootstrapAdmin, publicBaseUrl, sessionSecret,
                sessionTtlSeconds, sessionIdleTtlSeconds, allow);
    }

    public boolean usesExplicitJdbcUrl() {
        return jdbcUrl != null;
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }

    private static String stripTrailingSlash(String url) {
        if (url == null) {
            return null;
        }
        while (url.endsWith("/") && url.length() > 1) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }
}
