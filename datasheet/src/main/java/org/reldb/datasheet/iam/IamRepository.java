package org.reldb.datasheet.iam;

import com.fasterxml.jackson.core.type.TypeReference;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.EnvPlaceholderResolver;
import org.reldb.datasheet.mcp.McpAuditRecord;
import org.reldb.datasheet.migrator.DbmsDialect;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Portable JDBC repository backing Datasheet's IAM subsystem.
 *
 * <p>Defaults to embedded SQLite ({@code <dataDir>/iam.db}) with WAL mode and supports
 * PostgreSQL, SQL Server, MySQL/MariaDB, Oracle, H2, and cloud-managed DBMSs via a
 * bundled Liquibase changelog and strict ANSI SQL.</p>
 */
@Slf4j
public final class IamRepository implements AutoCloseable {

    public static final String CHANGELOG_PATH = "iam/db.changelog-master.xml";
    public static final String SITE_ADMIN_ROLE_ID = "role_cell_admin";
    public static final String SITE_ADMIN_ROLE_NAME = "site-admin";
    public static final String LEGACY_ADMIN_ROLE_NAME = "cell-admin";
    private static final long SESSION_TOUCH_INTERVAL_MS = 60_000L;
    private static final int AUDIT_QUEUE_CAPACITY = 2_048;
    public static final int MAX_MCP_AUDIT_ROWS = 10_000;
    private static final int MCP_AUDIT_PRUNE_INTERVAL = 100;

    @Getter
    private final HikariDataSource dataSource;
    @Getter
    private final String jdbcUrl;
    @Getter
    private final DbmsDialect dialect;
    @Getter
    private final String databaseProduct;
    @Getter
    private final String databaseVersion;
    private final Path dataDir;
    private final BlockingQueue<IamAuditEvent> auditQueue = new ArrayBlockingQueue<>(AUDIT_QUEUE_CAPACITY);
    private final ScheduledExecutorService maintenanceExecutor;
    private final Object sqliteWriteLock = new Object();
    private final AtomicLong mcpAuditInsertsSincePrune = new AtomicLong(0);

    public IamRepository(Path dataDir, IamStorageConfig storageConfig) {
        this.dataDir = dataDir.toAbsolutePath().normalize();
        IamStorageConfig cfg = storageConfig == null ? IamStorageConfig.defaults() : storageConfig;
        String rawUrl = cfg.usesExplicitJdbcUrl()
                ? EnvPlaceholderResolver.resolve(cfg.jdbcUrl())
                : buildDefaultSqliteUrl(this.dataDir);
        this.jdbcUrl = rawUrl;
        String user = cfg.username() != null ? EnvPlaceholderResolver.resolve(cfg.username()) : null;
        String pass = cfg.password() != null ? EnvPlaceholderResolver.resolve(cfg.password()) : null;
        String driver = cfg.driverClassName();

        this.dataSource = createPool("iam-pool", rawUrl, user, pass, driver, cfg.maxPoolSize());
        try (Connection conn = dataSource.getConnection()) {
            var meta = conn.getMetaData();
            this.databaseProduct = meta.getDatabaseProductName();
            this.databaseVersion = meta.getDatabaseProductVersion();
            this.dialect = DbmsDialect.detect(this.databaseProduct, rawUrl);
            runLiquibaseMigrations(conn);
        } catch (Exception e) {
            dataSource.close();
            throw new IllegalStateException("Failed initializing IAM database (" + redactJdbcUrl(rawUrl) + "): " + e.getMessage(), e);
        }

        ensureSeedRows();
        importLegacyPoliciesIfEmpty();

        this.maintenanceExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "iam-maintenance");
            t.setDaemon(true);
            return t;
        });
        this.maintenanceExecutor.scheduleWithFixedDelay(this::flushAuditQueueInternal, 2, 2, TimeUnit.SECONDS);
        this.maintenanceExecutor.scheduleWithFixedDelay(this::pruneExpiredSessionsQuietly, 300, 300, TimeUnit.SECONDS);
        this.maintenanceExecutor.scheduleWithFixedDelay(this::pruneMcpAuditQuietly, 300, 300, TimeUnit.SECONDS);
        log.info("Initialized IAM database ({} {}, dialect={}, url={})",
                databaseProduct, databaseVersion, dialect, redactJdbcUrl(rawUrl));
    }

    public static HikariDataSource createPool(
            String poolName,
            String jdbcUrl,
            String username,
            String password,
            String driverClassName,
            Integer maxPoolSize) {
        boolean isSqlite = jdbcUrl != null && jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:sqlite:");
        HikariConfig hc = new HikariConfig();
        hc.setPoolName(poolName);
        hc.setJdbcUrl(jdbcUrl);
        if (username != null && !username.isBlank()) {
            hc.setUsername(username);
        }
        if (password != null) {
            hc.setPassword(password);
        }
        if (driverClassName != null && !driverClassName.isBlank()) {
            hc.setDriverClassName(driverClassName);
        }
        int poolSize = maxPoolSize != null && maxPoolSize > 0
                ? maxPoolSize
                : (isSqlite ? IamStorageConfig.DEFAULT_SQLITE_POOL_SIZE : IamStorageConfig.DEFAULT_SERVER_POOL_SIZE);
        hc.setMaximumPoolSize(poolSize);
        hc.setMinimumIdle(isSqlite ? 1 : Math.min(2, poolSize));
        hc.setConnectionTimeout(10_000L);
        if (isSqlite) {
            hc.addDataSourceProperty("foreign_keys", "true");
            hc.addDataSourceProperty("busy_timeout", "10000");
            if (!jdbcUrl.toLowerCase(Locale.ROOT).contains(":memory:")) {
                hc.addDataSourceProperty("journal_mode", "WAL");
            }
            hc.setConnectionInitSql("PRAGMA foreign_keys = ON");
        }
        return new HikariDataSource(hc);
    }

    public static void runLiquibaseMigrations(Connection conn) throws Exception {
        Database database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(conn));
        ClassLoaderResourceAccessor accessor = new ClassLoaderResourceAccessor(IamRepository.class.getClassLoader());
        try (Liquibase liquibase = new Liquibase(CHANGELOG_PATH, accessor, database)) {
            liquibase.update(new Contexts(), new LabelExpression());
        }
    }

    private static String buildDefaultSqliteUrl(Path dataDir) {
        try {
            Files.createDirectories(dataDir);
        } catch (Exception e) {
            throw new IllegalStateException("Failed creating IAM data directory: " + dataDir, e);
        }
        return "jdbc:sqlite:" + dataDir.resolve("iam.db").toAbsolutePath().normalize();
    }

    private void ensureSeedRows() {
        long now = System.currentTimeMillis();
        runWrite(conn -> {
            if (queryLong(conn, "SELECT COUNT(*) FROM iam_meta WHERE id = 'default'") == 0L) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO iam_meta (id, policy_version, updated_at) VALUES ('default', 1, ?)")) {
                    ps.setLong(1, now);
                    ps.executeUpdate();
                }
            }
            if (queryLong(conn, "SELECT COUNT(*) FROM iam_roles WHERE id = ? OR LOWER(name) IN (?, ?)",
                    SITE_ADMIN_ROLE_ID, SITE_ADMIN_ROLE_NAME, LEGACY_ADMIN_ROLE_NAME) == 0L) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO iam_roles (id, name, description, system_builtin, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)")) {
                    ps.setString(1, SITE_ADMIN_ROLE_ID);
                    ps.setString(2, SITE_ADMIN_ROLE_NAME);
                    ps.setString(3, "Built-in super-administrator role with full Site privileges");
                    ps.setBoolean(4, true);
                    ps.setLong(5, now);
                    ps.setLong(6, now);
                    ps.executeUpdate();
                }
            }
            return null;
        });
    }

    private void importLegacyPoliciesIfEmpty() {
        Path legacyFile = dataDir.resolve("iam-policies.json");
        if (!Files.isRegularFile(legacyFile)) {
            return;
        }
        long existingCount = runRead(conn -> queryLong(conn, "SELECT COUNT(*) FROM iam_permissions"));
        if (existingCount > 0) {
            return;
        }
        try {
            List<IamPolicyRule> rules = JsonSupport.MAPPER.readValue(legacyFile.toFile(), new TypeReference<>() {});
            if (rules == null || rules.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            runWrite(conn -> {
                for (IamPolicyRule rule : rules) {
                    IamPermission perm = fromLegacyRule(rule, now);
                    insertPermissionRow(conn, perm);
                }
                bumpPolicyVersion(conn, now);
                return null;
            });
            log.info("Imported {} legacy IAM policy rule(s) from {} into IAM database", rules.size(), legacyFile);
        } catch (Exception e) {
            log.warn("Failed importing legacy IAM policies from {}: {}", legacyFile, e.getMessage());
        }
    }

    public static IamPermission fromLegacyRule(IamPolicyRule rule, long now) {
        String id = (rule.id() == null || rule.id().isBlank())
                ? "pol-" + UUID.randomUUID().toString().substring(0, 8)
                : rule.id().trim();
        String rawPrincipal = rule.principal() == null ? "*" : rule.principal().trim();
        IamPermission.PrincipalType pType;
        String pId;
        if (rawPrincipal.startsWith("role:")) {
            pType = IamPermission.PrincipalType.ROLE;
            pId = rawPrincipal.substring("role:".length()).trim();
        } else if (rawPrincipal.startsWith("user:") || rawPrincipal.startsWith("sub:")) {
            pType = IamPermission.PrincipalType.USER;
            pId = rawPrincipal.substring(rawPrincipal.indexOf(':') + 1).trim();
        } else {
            pType = IamPermission.PrincipalType.LEGACY_PATTERN;
            pId = rawPrincipal;
        }
        IamResourceType rType = IamResourceType.fromLegacyTarget(rule.targetType());
        IamPermission.Effect effect = rule.effect() == IamPolicyRule.Effect.DENY
                ? IamPermission.Effect.DENY
                : IamPermission.Effect.ALLOW;
        return new IamPermission(
                id, pType, pId, "*", rType, rule.targetPattern(), rule.actions(),
                effect, rule.description(), "system-legacy", now, null);
    }

    // ==================== Policy Version & Storage Status ====================

    public long readPolicyVersion() {
        return runRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT policy_version FROM iam_meta WHERE id = 'default'");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 1L;
            }
        });
    }

    static void bumpPolicyVersion(Connection conn, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE iam_meta SET policy_version = policy_version + 1, updated_at = ? WHERE id = 'default'")) {
            ps.setLong(1, now);
            int updated = ps.executeUpdate();
            if (updated == 0) {
                try (PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO iam_meta (id, policy_version, updated_at) VALUES ('default', 2, ?)")) {
                    ins.setLong(1, now);
                    ins.executeUpdate();
                }
            }
        }
    }

    public Map<String, Object> getStorageStatus() {
        return runRead(conn -> {
            Map<String, Object> counts = new LinkedHashMap<>();
            for (String table : List.of(
                    "iam_identity_providers", "iam_users", "iam_user_identities",
                    "iam_roles", "iam_user_roles", "iam_permissions",
                    "iam_sessions", "iam_api_tokens", "iam_audit_log")) {
                counts.put(table, queryLong(conn, "SELECT COUNT(*) FROM " + table));
            }
            long version = queryLong(conn, "SELECT policy_version FROM iam_meta WHERE id = 'default'");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("dialect", dialect.name());
            out.put("databaseProduct", databaseProduct);
            out.put("databaseVersion", databaseVersion);
            out.put("jdbcUrl", redactJdbcUrl(jdbcUrl));
            out.put("embeddedSqlite", dialect == DbmsDialect.SQLITE);
            out.put("poolMaxSize", dataSource.getMaximumPoolSize());
            out.put("policyVersion", version);
            out.put("tableCounts", counts);
            return out;
        });
    }

    public static String redactJdbcUrl(String url) {
        if (url == null) {
            return null;
        }
        return url.replaceAll("(?i)(password=)[^;&]+", "$1***");
    }

    // ==================== Identity Providers ====================

    public List<IdentityProviderConfig> listProviders() {
        return runRead(conn -> {
            List<IdentityProviderConfig> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM iam_identity_providers ORDER BY id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readProvider(rs));
                }
            }
            return out;
        });
    }

    public Optional<IdentityProviderConfig> findProvider(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String norm = IdentityProviderConfig.normalizeId(id);
        return runRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM iam_identity_providers WHERE id = ?")) {
                ps.setString(1, norm);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readProvider(rs)) : Optional.empty();
                }
            }
        });
    }

    public IdentityProviderConfig upsertProvider(IdentityProviderConfig cfg) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            Optional<IdentityProviderConfig> existing = findProviderInConn(conn, cfg.id());
            long createdAt = existing.map(IdentityProviderConfig::createdAt).orElse(now);
            String effectiveSecret = cfg.clientSecret();
            if ("***".equals(effectiveSecret)) {
                effectiveSecret = existing.map(IdentityProviderConfig::clientSecret).orElse(null);
            }
            IdentityProviderConfig saved = new IdentityProviderConfig(
                    cfg.id(), cfg.providerType(), cfg.displayName(), cfg.enabled(),
                    cfg.issuerUrl(), cfg.authorizationUrl(), cfg.tokenUrl(), cfg.userinfoUrl(),
                    cfg.jwksUri(), cfg.endSessionUrl(), cfg.clientId(), effectiveSecret,
                    cfg.scopes(), cfg.subjectClaim(), cfg.emailClaim(), cfg.nameClaim(),
                    cfg.rolesClaim(), cfg.allowedDomains(), cfg.provisioningMode(),
                    cfg.trustedEmailAuthority(), cfg.defaultRoles(), cfg.claimRoleMappings(),
                    cfg.extraConfig(), createdAt, now);
            if (existing.isPresent()) {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE iam_identity_providers SET
                            provider_type = ?, display_name = ?, enabled = ?,
                            issuer_url = ?, authorization_url = ?, token_url = ?,
                            userinfo_url = ?, jwks_uri = ?, end_session_url = ?,
                            client_id = ?, client_secret = ?, scopes = ?,
                            subject_claim = ?, email_claim = ?, name_claim = ?, roles_claim = ?,
                            allowed_domains = ?, provisioning_mode = ?, trusted_email_authority = ?,
                            default_roles_json = ?, claim_role_mappings_json = ?, extra_config_json = ?,
                            updated_at = ?
                        WHERE id = ?
                        """)) {
                    bindProviderUpdate(ps, saved);
                    ps.setLong(23, saved.updatedAt());
                    ps.setString(24, saved.id());
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO iam_identity_providers (
                            provider_type, display_name, enabled,
                            issuer_url, authorization_url, token_url,
                            userinfo_url, jwks_uri, end_session_url,
                            client_id, client_secret, scopes,
                            subject_claim, email_claim, name_claim, roles_claim,
                            allowed_domains, provisioning_mode, trusted_email_authority,
                            default_roles_json, claim_role_mappings_json, extra_config_json,
                            id, created_at, updated_at
                        ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """)) {
                    bindProviderUpdate(ps, saved);
                    ps.setString(23, saved.id());
                    ps.setLong(24, saved.createdAt());
                    ps.setLong(25, saved.updatedAt());
                    ps.executeUpdate();
                }
            }
            bumpPolicyVersion(conn, now);
            return saved;
        });
    }

    public boolean deleteProvider(String id) {
        String norm = IdentityProviderConfig.normalizeId(id);
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM iam_identity_providers WHERE id = ?")) {
                ps.setString(1, norm);
                boolean deleted = ps.executeUpdate() > 0;
                if (deleted) {
                    bumpPolicyVersion(conn, now);
                }
                return deleted;
            }
        });
    }

    private Optional<IdentityProviderConfig> findProviderInConn(Connection conn, String id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_identity_providers WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readProvider(rs)) : Optional.empty();
            }
        }
    }

    private void bindProviderUpdate(PreparedStatement ps, IdentityProviderConfig p) throws SQLException {
        ps.setString(1, p.providerType().name());
        ps.setString(2, p.displayName());
        ps.setBoolean(3, p.enabled());
        setNullableString(ps, 4, p.issuerUrl());
        setNullableString(ps, 5, p.authorizationUrl());
        setNullableString(ps, 6, p.tokenUrl());
        setNullableString(ps, 7, p.userinfoUrl());
        setNullableString(ps, 8, p.jwksUri());
        setNullableString(ps, 9, p.endSessionUrl());
        setNullableString(ps, 10, p.clientId());
        setNullableString(ps, 11, p.clientSecret());
        setNullableString(ps, 12, p.scopes());
        setNullableString(ps, 13, p.subjectClaim());
        setNullableString(ps, 14, p.emailClaim());
        setNullableString(ps, 15, p.nameClaim());
        setNullableString(ps, 16, p.rolesClaim());
        setNullableString(ps, 17, p.allowedDomains().isEmpty() ? null : String.join(",", p.allowedDomains()));
        ps.setString(18, p.provisioningMode().name());
        ps.setBoolean(19, p.trustedEmailAuthority());
        setNullableString(ps, 20, writeJson(p.defaultRoles()));
        setNullableString(ps, 21, writeJson(p.claimRoleMappings()));
        setNullableString(ps, 22, writeJson(p.extraConfig()));
    }

    private IdentityProviderConfig readProvider(ResultSet rs) throws SQLException {
        String domainsRaw = rs.getString("allowed_domains");
        List<String> domains = (domainsRaw == null || domainsRaw.isBlank())
                ? List.of()
                : Arrays.stream(domainsRaw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        return new IdentityProviderConfig(
                rs.getString("id"),
                IdentityProviderConfig.ProviderType.valueOf(rs.getString("provider_type")),
                rs.getString("display_name"),
                rs.getBoolean("enabled"),
                rs.getString("issuer_url"),
                rs.getString("authorization_url"),
                rs.getString("token_url"),
                rs.getString("userinfo_url"),
                rs.getString("jwks_uri"),
                rs.getString("end_session_url"),
                rs.getString("client_id"),
                rs.getString("client_secret"),
                rs.getString("scopes"),
                rs.getString("subject_claim"),
                rs.getString("email_claim"),
                rs.getString("name_claim"),
                rs.getString("roles_claim"),
                domains,
                IdentityProviderConfig.ProvisioningMode.valueOf(rs.getString("provisioning_mode")),
                rs.getBoolean("trusted_email_authority"),
                readJsonList(rs.getString("default_roles_json")),
                readJsonRoleMappings(rs.getString("claim_role_mappings_json")),
                readJsonMap(rs.getString("extra_config_json")),
                rs.getLong("created_at"),
                rs.getLong("updated_at"));
    }

    // ==================== Users & Identities ====================

    public List<IamUser> listUsers() {
        return runRead(conn -> {
            List<IamUser> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_users ORDER BY created_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readUser(rs));
                }
            }
            return out;
        });
    }

    public Optional<IamUser> findUserById(String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        return runRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_users WHERE id = ?")) {
                ps.setString(1, userId.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readUser(rs)) : Optional.empty();
                }
            }
        });
    }

    public Optional<IamUser> findUserByEmail(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        String lower = email.trim().toLowerCase(Locale.ROOT);
        return runRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_users WHERE LOWER(email) = ?")) {
                ps.setString(1, lower);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readUser(rs)) : Optional.empty();
                }
            }
        });
    }

    public IamUser createUser(String id, String username, String displayName, String email, IamUser.Status status) {
        long now = System.currentTimeMillis();
        String effId = (id == null || id.isBlank()) ? "usr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16) : id.trim();
        String normEmail = (email == null || email.isBlank()) ? null : email.trim().toLowerCase(Locale.ROOT);
        IamUser.Status effStatus = status == null ? IamUser.Status.ACTIVE : status;
        IamUser user = new IamUser(effId, blankToNull(username), blankToNull(displayName), normEmail, effStatus, now, now, null);
        return runWrite(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO iam_users (id, username, display_name, email, status, created_at, updated_at, last_login_at) VALUES (?,?,?,?,?,?,?,?)")) {
                ps.setString(1, user.id());
                setNullableString(ps, 2, user.username());
                setNullableString(ps, 3, user.displayName());
                setNullableString(ps, 4, user.email());
                ps.setString(5, user.status().name());
                ps.setLong(6, now);
                ps.setLong(7, now);
                ps.setNull(8, Types.BIGINT);
                ps.executeUpdate();
            }
            bumpPolicyVersion(conn, now);
            return user;
        });
    }

    public Optional<IamUser> updateUser(String userId, String username, String displayName, String email, IamUser.Status status) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            IamUser existing = findUserByIdInConn(conn, userId).orElse(null);
            if (existing == null) {
                return Optional.empty();
            }
            IamUser.Status nextStatus = status == null ? existing.status() : status;
            if (existing.status() == IamUser.Status.ACTIVE && nextStatus != IamUser.Status.ACTIVE
                    && isUserAdminInConn(conn, userId) && countActiveAdminsInConn(conn) <= 1) {
                throw new IllegalStateException("Cannot deactivate or suspend the last active site-admin user");
            }
            IamUser updated = new IamUser(
                    existing.id(),
                    username != null ? blankToNull(username) : existing.username(),
                    displayName != null ? blankToNull(displayName) : existing.displayName(),
                    email != null ? (email.isBlank() ? null : email.trim().toLowerCase(Locale.ROOT)) : existing.email(),
                    nextStatus,
                    existing.createdAt(),
                    now,
                    existing.lastLoginAt());
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE iam_users SET username = ?, display_name = ?, email = ?, status = ?, updated_at = ? WHERE id = ?")) {
                setNullableString(ps, 1, updated.username());
                setNullableString(ps, 2, updated.displayName());
                setNullableString(ps, 3, updated.email());
                ps.setString(4, updated.status().name());
                ps.setLong(5, now);
                ps.setString(6, updated.id());
                ps.executeUpdate();
            }
            if (nextStatus != IamUser.Status.ACTIVE) {
                revokeAllSessionsInConn(conn, updated.id(), now);
            }
            bumpPolicyVersion(conn, now);
            return Optional.of(updated);
        });
    }

    public void updateUserLastLogin(String userId, String providerId, String externalSubject, long now) {
        runWrite(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("UPDATE iam_users SET last_login_at = ? WHERE id = ?")) {
                ps.setLong(1, now);
                ps.setString(2, userId);
                ps.executeUpdate();
            }
            if (providerId != null && externalSubject != null) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE iam_user_identities SET last_login_at = ? WHERE provider_id = ? AND external_subject = ?")) {
                    ps.setLong(1, now);
                    ps.setString(2, providerId);
                    ps.setString(3, externalSubject);
                    ps.executeUpdate();
                }
            }
            return null;
        });
    }

    public boolean deleteUser(String userId) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            if (isUserAdminInConn(conn, userId) && countActiveAdminsInConn(conn) <= 1) {
                throw new IllegalStateException("Cannot delete the last active site-admin user");
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM iam_users WHERE id = ?")) {
                ps.setString(1, userId);
                boolean deleted = ps.executeUpdate() > 0;
                if (deleted) {
                    bumpPolicyVersion(conn, now);
                }
                return deleted;
            }
        });
    }

    public Optional<IamUserIdentity> findIdentity(String providerId, String externalSubject) {
        if (providerId == null || externalSubject == null) {
            return Optional.empty();
        }
        return runRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM iam_user_identities WHERE provider_id = ? AND external_subject = ?")) {
                ps.setString(1, providerId);
                ps.setString(2, externalSubject);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readIdentity(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<IamUserIdentity> listIdentities() {
        return runRead(conn -> {
            List<IamUserIdentity> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_user_identities ORDER BY created_at");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readIdentity(rs));
                }
            }
            return out;
        });
    }

    public void linkIdentity(IamUserIdentity identity) {
        long now = System.currentTimeMillis();
        runWrite(conn -> {
            long existingCount = queryLong(conn,
                    "SELECT COUNT(*) FROM iam_user_identities WHERE provider_id = ? AND external_subject = ?",
                    identity.providerId(), identity.externalSubject());
            if (existingCount > 0) {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE iam_user_identities SET
                            user_id = ?, email = ?, email_verified = ?, profile_json = ?, last_login_at = ?
                        WHERE provider_id = ? AND external_subject = ?
                        """)) {
                    ps.setString(1, identity.userId());
                    setNullableString(ps, 2, identity.email());
                    ps.setBoolean(3, identity.emailVerified());
                    setNullableString(ps, 4, writeJson(identity.profile()));
                    setNullableLong(ps, 5, identity.lastLoginAt());
                    ps.setString(6, identity.providerId());
                    ps.setString(7, identity.externalSubject());
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO iam_user_identities (
                            provider_id, external_subject, user_id, email, email_verified, profile_json, created_at, last_login_at
                        ) VALUES (?,?,?,?,?,?,?,?)
                        """)) {
                    ps.setString(1, identity.providerId());
                    ps.setString(2, identity.externalSubject());
                    ps.setString(3, identity.userId());
                    setNullableString(ps, 4, identity.email());
                    ps.setBoolean(5, identity.emailVerified());
                    setNullableString(ps, 6, writeJson(identity.profile()));
                    ps.setLong(7, identity.createdAt() > 0 ? identity.createdAt() : now);
                    setNullableLong(ps, 8, identity.lastLoginAt());
                    ps.executeUpdate();
                }
            }
            return null;
        });
    }

    private Optional<IamUser> findUserByIdInConn(Connection conn, String userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_users WHERE id = ?")) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readUser(rs)) : Optional.empty();
            }
        }
    }

    private static IamUser readUser(ResultSet rs) throws SQLException {
        long lastLogin = rs.getLong("last_login_at");
        Long lastLoginObj = rs.wasNull() ? null : lastLogin;
        return new IamUser(
                rs.getString("id"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("email"),
                IamUser.Status.valueOf(rs.getString("status")),
                rs.getLong("created_at"),
                rs.getLong("updated_at"),
                lastLoginObj);
    }

    private IamUserIdentity readIdentity(ResultSet rs) throws SQLException {
        long lastLogin = rs.getLong("last_login_at");
        Long lastLoginObj = rs.wasNull() ? null : lastLogin;
        return new IamUserIdentity(
                rs.getString("provider_id"),
                rs.getString("external_subject"),
                rs.getString("user_id"),
                rs.getString("email"),
                rs.getBoolean("email_verified"),
                readJsonMap(rs.getString("profile_json")),
                rs.getLong("created_at"),
                lastLoginObj);
    }

    // ==================== Roles & User-Role Assignments ====================

    public List<IamRole> listRoles() {
        return runRead(conn -> {
            List<IamRole> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_roles ORDER BY name");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readRole(rs));
                }
            }
            return out;
        });
    }

    public Optional<IamRole> findRoleById(String roleId) {
        if (roleId == null || roleId.isBlank()) {
            return Optional.empty();
        }
        return runRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_roles WHERE id = ?")) {
                ps.setString(1, roleId.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readRole(rs)) : Optional.empty();
                }
            }
        });
    }

    public Optional<IamRole> findRoleByName(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return runRead(conn -> findRoleByNameInConn(conn, name.trim()));
    }

    public IamRole createRole(String id, String name, String description, boolean systemBuiltin) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Role name must not be blank");
        }
        long now = System.currentTimeMillis();
        String effId = (id == null || id.isBlank()) ? "role_" + slugify(name) : id.trim();
        IamRole role = new IamRole(effId, name.trim(), blankToNull(description), systemBuiltin, now, now);
        return runWrite(conn -> {
            if (findRoleByNameInConn(conn, role.name()).isPresent()) {
                throw new IllegalArgumentException("Role already exists: " + role.name());
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO iam_roles (id, name, description, system_builtin, created_at, updated_at) VALUES (?,?,?,?,?,?)")) {
                ps.setString(1, role.id());
                ps.setString(2, role.name());
                setNullableString(ps, 3, role.description());
                ps.setBoolean(4, role.systemBuiltin());
                ps.setLong(5, now);
                ps.setLong(6, now);
                ps.executeUpdate();
            }
            bumpPolicyVersion(conn, now);
            return role;
        });
    }

    public IamRole ensureRole(String name, String description) {
        return findRoleByName(name).orElseGet(() -> createRole(null, name, description, false));
    }

    public Optional<IamRole> updateRole(String roleId, String name, String description) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            IamRole existing;
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_roles WHERE id = ?")) {
                ps.setString(1, roleId);
                try (ResultSet rs = ps.executeQuery()) {
                    existing = rs.next() ? readRole(rs) : null;
                }
            }
            if (existing == null) {
                return Optional.empty();
            }
            String nextName = (existing.systemBuiltin() || name == null || name.isBlank()) ? existing.name() : name.trim();
            String nextDesc = description != null ? blankToNull(description) : existing.description();
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE iam_roles SET name = ?, description = ?, updated_at = ? WHERE id = ?")) {
                ps.setString(1, nextName);
                setNullableString(ps, 2, nextDesc);
                ps.setLong(3, now);
                ps.setString(4, roleId);
                ps.executeUpdate();
            }
            bumpPolicyVersion(conn, now);
            return Optional.of(new IamRole(existing.id(), nextName, nextDesc, existing.systemBuiltin(), existing.createdAt(), now));
        });
    }

    public boolean deleteRole(String roleId) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            IamRole existing;
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_roles WHERE id = ?")) {
                ps.setString(1, roleId);
                try (ResultSet rs = ps.executeQuery()) {
                    existing = rs.next() ? readRole(rs) : null;
                }
            }
            if (existing == null) {
                return false;
            }
            if (existing.systemBuiltin()) {
                throw new IllegalStateException("Cannot delete built-in role: " + existing.name());
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM iam_permissions WHERE principal_type = 'ROLE' AND (LOWER(principal_id) = LOWER(?) OR LOWER(principal_id) = LOWER(?))")) {
                ps.setString(1, existing.id());
                ps.setString(2, existing.name());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM iam_roles WHERE id = ?")) {
                ps.setString(1, roleId);
                boolean deleted = ps.executeUpdate() > 0;
                if (deleted) {
                    bumpPolicyVersion(conn, now);
                }
                return deleted;
            }
        });
    }

    public List<IamUserRole> listUserRoles() {
        return runRead(conn -> {
            List<IamUserRole> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT ur.user_id, ur.role_id, r.name AS role_name, ur.source, ur.granted_by, ur.granted_at, ur.expires_at
                    FROM iam_user_roles ur
                    JOIN iam_roles r ON r.id = ur.role_id
                    ORDER BY ur.user_id, r.name
                    """);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readUserRole(rs));
                }
            }
            return out;
        });
    }

    public List<IamUserRole> listRolesForUser(String userId) {
        return runRead(conn -> listRolesForUserInConn(conn, userId));
    }

    private List<IamUserRole> listRolesForUserInConn(Connection conn, String userId) throws SQLException {
        List<IamUserRole> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT ur.user_id, ur.role_id, r.name AS role_name, ur.source, ur.granted_by, ur.granted_at, ur.expires_at
                FROM iam_user_roles ur
                JOIN iam_roles r ON r.id = ur.role_id
                WHERE ur.user_id = ?
                ORDER BY r.name
                """)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readUserRole(rs));
                }
            }
        }
        return out;
    }

    public void assignUserRole(String userId, String roleIdOrName, String source, String grantedBy, Long expiresAt) {
        long now = System.currentTimeMillis();
        String effSource = (source == null || source.isBlank()) ? IamUserRole.SOURCE_LOCAL : source.trim();
        runWrite(conn -> {
            IamRole role = findRoleByIdOrNameInConn(conn, roleIdOrName)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown role: " + roleIdOrName));
            long exists = queryLong(conn,
                    "SELECT COUNT(*) FROM iam_user_roles WHERE user_id = ? AND role_id = ? AND source = ?",
                    userId, role.id(), effSource);
            if (exists > 0) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE iam_user_roles SET granted_by = ?, granted_at = ?, expires_at = ? WHERE user_id = ? AND role_id = ? AND source = ?")) {
                    setNullableString(ps, 1, grantedBy);
                    ps.setLong(2, now);
                    setNullableLong(ps, 3, expiresAt);
                    ps.setString(4, userId);
                    ps.setString(5, role.id());
                    ps.setString(6, effSource);
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO iam_user_roles (user_id, role_id, source, granted_by, granted_at, expires_at) VALUES (?,?,?,?,?,?)")) {
                    ps.setString(1, userId);
                    ps.setString(2, role.id());
                    ps.setString(3, effSource);
                    setNullableString(ps, 4, grantedBy);
                    ps.setLong(5, now);
                    setNullableLong(ps, 6, expiresAt);
                    ps.executeUpdate();
                }
            }
            bumpPolicyVersion(conn, now);
            return null;
        });
    }

    public boolean removeUserRole(String userId, String roleIdOrName, String sourceFilter) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            IamRole role = findRoleByIdOrNameInConn(conn, roleIdOrName).orElse(null);
            if (role == null) {
                return false;
            }
            if (SITE_ADMIN_ROLE_ID.equals(role.id()) && countActiveAdminsInConn(conn) <= 1
                    && isUserAdminInConn(conn, userId)) {
                throw new IllegalStateException("Cannot revoke site-admin from the last active administrator");
            }
            int removed;
            if (sourceFilter != null && !sourceFilter.isBlank()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM iam_user_roles WHERE user_id = ? AND role_id = ? AND source = ?")) {
                    ps.setString(1, userId);
                    ps.setString(2, role.id());
                    ps.setString(3, sourceFilter.trim());
                    removed = ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM iam_user_roles WHERE user_id = ? AND role_id = ?")) {
                    ps.setString(1, userId);
                    ps.setString(2, role.id());
                    removed = ps.executeUpdate();
                }
            }
            if (removed > 0) {
                bumpPolicyVersion(conn, now);
            }
            return removed > 0;
        });
    }

    public void replaceIdpSyncedRoles(String userId, String providerId, Set<String> roleNames) {
        long now = System.currentTimeMillis();
        String source = IamUserRole.idpSyncSource(providerId);
        runWrite(conn -> {
            try (PreparedStatement del = conn.prepareStatement(
                    "DELETE FROM iam_user_roles WHERE user_id = ? AND source = ?")) {
                del.setString(1, userId);
                del.setString(2, source);
                del.executeUpdate();
            }
            if (roleNames != null) {
                for (String rawName : roleNames) {
                    if (rawName == null || rawName.isBlank()) {
                        continue;
                    }
                    String roleName = rawName.trim();
                    IamRole role = findRoleByNameInConn(conn, roleName).orElse(null);
                    if (role == null) {
                        String newId = "role_" + slugify(roleName);
                        try (PreparedStatement ins = conn.prepareStatement(
                                "INSERT INTO iam_roles (id, name, description, system_builtin, created_at, updated_at) VALUES (?,?,?,?,?,?)")) {
                            ins.setString(1, newId);
                            ins.setString(2, roleName);
                            ins.setString(3, "Synced from identity provider " + providerId);
                            ins.setBoolean(4, false);
                            ins.setLong(5, now);
                            ins.setLong(6, now);
                            ins.executeUpdate();
                        }
                        role = new IamRole(newId, roleName, null, false, now, now);
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO iam_user_roles (user_id, role_id, source, granted_by, granted_at, expires_at) VALUES (?,?,?,?,?,NULL)")) {
                        ps.setString(1, userId);
                        ps.setString(2, role.id());
                        ps.setString(3, source);
                        ps.setString(4, "idp:" + providerId);
                        ps.setLong(5, now);
                        ps.executeUpdate();
                    }
                }
            }
            bumpPolicyVersion(conn, now);
            return null;
        });
    }

    public long countActiveAdmins() {
        return runRead(this::countActiveAdminsInConn);
    }

    private long countActiveAdminsInConn(Connection conn) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT COUNT(DISTINCT u.id)
                FROM iam_users u
                JOIN iam_user_roles ur ON ur.user_id = u.id
                JOIN iam_roles r ON r.id = ur.role_id
                WHERE u.status = 'ACTIVE'
                  AND (LOWER(r.name) = 'site-admin' OR LOWER(r.name) = 'cell-admin' OR LOWER(r.name) = 'admin')
                  AND (ur.expires_at IS NULL OR ur.expires_at <= 0 OR ur.expires_at > ?)
                """)) {
            ps.setLong(1, now);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private boolean isUserAdminInConn(Connection conn, String userId) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT COUNT(*)
                FROM iam_user_roles ur
                JOIN iam_roles r ON r.id = ur.role_id
                WHERE ur.user_id = ?
                  AND (LOWER(r.name) = 'site-admin' OR LOWER(r.name) = 'cell-admin' OR LOWER(r.name) = 'admin')
                  AND (ur.expires_at IS NULL OR ur.expires_at <= 0 OR ur.expires_at > ?)
                """)) {
            ps.setString(1, userId);
            ps.setLong(2, now);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0;
            }
        }
    }

    private Optional<IamRole> findRoleByNameInConn(Connection conn, String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_roles WHERE LOWER(name) = LOWER(?)")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(readRole(rs));
                }
            }
        }
        if (name != null && LEGACY_ADMIN_ROLE_NAME.equalsIgnoreCase(name.trim())) {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_roles WHERE id = ? OR LOWER(name) = ?")) {
                ps.setString(1, SITE_ADMIN_ROLE_ID);
                ps.setString(2, SITE_ADMIN_ROLE_NAME);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return Optional.of(readRole(rs));
                    }
                }
            }
        }
        return Optional.empty();
    }

    private Optional<IamRole> findRoleByIdOrNameInConn(Connection conn, String idOrName) throws SQLException {
        String trimmed = idOrName.trim();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM iam_roles WHERE id = ? OR LOWER(name) = LOWER(?)")) {
            ps.setString(1, trimmed);
            ps.setString(2, trimmed);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(readRole(rs));
                }
            }
        }
        if (LEGACY_ADMIN_ROLE_NAME.equalsIgnoreCase(trimmed)) {
            return findRoleByNameInConn(conn, SITE_ADMIN_ROLE_NAME);
        }
        return Optional.empty();
    }

    private static IamRole readRole(ResultSet rs) throws SQLException {
        return new IamRole(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getBoolean("system_builtin"),
                rs.getLong("created_at"),
                rs.getLong("updated_at"));
    }

    private static IamUserRole readUserRole(ResultSet rs) throws SQLException {
        long exp = rs.getLong("expires_at");
        Long expObj = rs.wasNull() ? null : exp;
        return new IamUserRole(
                rs.getString("user_id"),
                rs.getString("role_id"),
                rs.getString("role_name"),
                rs.getString("source"),
                rs.getString("granted_by"),
                rs.getLong("granted_at"),
                expObj);
    }

    // ==================== Permissions ====================

    public List<IamPermission> listPermissions() {
        return runRead(conn -> {
            List<IamPermission> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_permissions ORDER BY id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readPermission(rs));
                }
            }
            return out;
        });
    }

    public IamPermission upsertPermission(IamPermission incoming) {
        long now = System.currentTimeMillis();
        String id = (incoming.id() == null || incoming.id().isBlank())
                ? "perm-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                : incoming.id().trim();
        IamPermission perm = new IamPermission(
                id, incoming.principalType(), incoming.principalId(), incoming.datasheetId(),
                incoming.resourceType(), incoming.resourceId(), incoming.actions(),
                incoming.effect(), incoming.description(), incoming.grantedBy(),
                incoming.grantedAt() > 0 ? incoming.grantedAt() : now, incoming.expiresAt());
        return runWrite(conn -> {
            try (PreparedStatement del = conn.prepareStatement("DELETE FROM iam_permissions WHERE id = ?")) {
                del.setString(1, perm.id());
                del.executeUpdate();
            }
            insertPermissionRow(conn, perm);
            bumpPolicyVersion(conn, now);
            return perm;
        });
    }

    private static void insertPermissionRow(Connection conn, IamPermission p) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO iam_permissions (
                    id, principal_type, principal_id, datasheet_id, resource_type, resource_id,
                    actions, effect, description, granted_by, granted_at, expires_at
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """)) {
            ps.setString(1, p.id());
            ps.setString(2, p.principalType().name());
            ps.setString(3, p.principalId());
            ps.setString(4, p.datasheetId());
            ps.setString(5, p.resourceType().name());
            ps.setString(6, p.resourceId());
            ps.setString(7, String.join(",", p.actions()));
            ps.setString(8, p.effect().name());
            setNullableString(ps, 9, p.description());
            setNullableString(ps, 10, p.grantedBy());
            ps.setLong(11, p.grantedAt());
            setNullableLong(ps, 12, p.expiresAt());
            ps.executeUpdate();
        }
    }

    public boolean deletePermission(String id) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM iam_permissions WHERE id = ?")) {
                ps.setString(1, id);
                boolean deleted = ps.executeUpdate() > 0;
                if (deleted) {
                    bumpPolicyVersion(conn, now);
                }
                return deleted;
            }
        });
    }

    public int renameResourcePermissions(String datasheetId, IamResourceType type, String oldId, String newId) {
        if (oldId == null || newId == null || oldId.equalsIgnoreCase(newId)) {
            return 0;
        }
        long now = System.currentTimeMillis();
        String dsScope = (datasheetId == null || datasheetId.isBlank()) ? "*" : datasheetId.trim();
        return runWrite(conn -> {
            int updated = 0;
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE iam_permissions
                    SET resource_id = ?
                    WHERE resource_type = ? AND LOWER(resource_id) = LOWER(?)
                      AND (datasheet_id = '*' OR LOWER(datasheet_id) = LOWER(?))
                    """)) {
                ps.setString(1, newId);
                ps.setString(2, type.name());
                ps.setString(3, oldId);
                ps.setString(4, dsScope);
                updated += ps.executeUpdate();
            }
            if (type == IamResourceType.DATASOURCE) {
                List<IamPermission> tablePerms = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT * FROM iam_permissions
                        WHERE resource_type = 'TABLE'
                          AND (datasheet_id = '*' OR LOWER(datasheet_id) = LOWER(?))
                        """)) {
                    ps.setString(1, dsScope);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            tablePerms.add(readPermission(rs));
                        }
                    }
                }
                String prefixLower = oldId.toLowerCase(Locale.ROOT) + ":";
                for (IamPermission tp : tablePerms) {
                    if (tp.resourceId().toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                        String renamed = newId + tp.resourceId().substring(oldId.length());
                        try (PreparedStatement ups = conn.prepareStatement(
                                "UPDATE iam_permissions SET resource_id = ? WHERE id = ?")) {
                            ups.setString(1, renamed);
                            ups.setString(2, tp.id());
                            updated += ups.executeUpdate();
                        }
                    }
                }
            }
            if (updated > 0) {
                bumpPolicyVersion(conn, now);
            }
            return updated;
        });
    }

    public int deleteResourcePermissions(String datasheetId, IamResourceType type, String resourceId) {
        if (resourceId == null || resourceId.isBlank()) {
            return 0;
        }
        long now = System.currentTimeMillis();
        String dsScope = (datasheetId == null || datasheetId.isBlank()) ? "*" : datasheetId.trim();
        return runWrite(conn -> {
            int removed = 0;
            try (PreparedStatement ps = conn.prepareStatement("""
                    DELETE FROM iam_permissions
                    WHERE resource_type = ? AND LOWER(resource_id) = LOWER(?)
                      AND (datasheet_id = '*' OR LOWER(datasheet_id) = LOWER(?))
                    """)) {
                ps.setString(1, type.name());
                ps.setString(2, resourceId);
                ps.setString(3, dsScope);
                removed += ps.executeUpdate();
            }
            if (type == IamResourceType.DATASOURCE) {
                String prefixLower = resourceId.toLowerCase(Locale.ROOT) + ":";
                List<String> tablePermIds = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT id, resource_id FROM iam_permissions
                        WHERE resource_type = 'TABLE'
                          AND (datasheet_id = '*' OR LOWER(datasheet_id) = LOWER(?))
                        """)) {
                    ps.setString(1, dsScope);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String rId = rs.getString("resource_id");
                            if (rId != null && rId.toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                                tablePermIds.add(rs.getString("id"));
                            }
                        }
                    }
                }
                for (String permId : tablePermIds) {
                    try (PreparedStatement del = conn.prepareStatement("DELETE FROM iam_permissions WHERE id = ?")) {
                        del.setString(1, permId);
                        removed += del.executeUpdate();
                    }
                }
            }
            if (removed > 0) {
                bumpPolicyVersion(conn, now);
            }
            return removed;
        });
    }

    private static IamPermission readPermission(ResultSet rs) throws SQLException {
        String rawActions = rs.getString("actions");
        Set<String> actions = new LinkedHashSet<>();
        if (rawActions != null && !rawActions.isBlank()) {
            for (String a : rawActions.split(",")) {
                if (!a.isBlank()) {
                    actions.add(a.trim());
                }
            }
        }
        long exp = rs.getLong("expires_at");
        Long expObj = rs.wasNull() ? null : exp;
        return new IamPermission(
                rs.getString("id"),
                IamPermission.PrincipalType.valueOf(rs.getString("principal_type")),
                rs.getString("principal_id"),
                rs.getString("datasheet_id"),
                IamResourceType.valueOf(rs.getString("resource_type")),
                rs.getString("resource_id"),
                actions,
                IamPermission.Effect.valueOf(rs.getString("effect")),
                rs.getString("description"),
                rs.getString("granted_by"),
                rs.getLong("granted_at"),
                expObj);
    }

    // ==================== Sessions ====================

    public void createSession(IamSession session) {
        runWrite(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO iam_sessions (
                        session_id_hash, user_id, provider_id, id_token_hint,
                        created_at, last_seen_at, expires_at, idle_expires_at,
                        revoked_at, ip_address, user_agent
                    ) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                    """)) {
                ps.setString(1, session.sessionIdHash());
                ps.setString(2, session.userId());
                setNullableString(ps, 3, session.providerId());
                setNullableString(ps, 4, session.idTokenHint());
                ps.setLong(5, session.createdAt());
                ps.setLong(6, session.lastSeenAt());
                ps.setLong(7, session.expiresAt());
                ps.setLong(8, session.idleExpiresAt());
                setNullableLong(ps, 9, session.revokedAt());
                setNullableString(ps, 10, truncate(session.ipAddress(), 128));
                setNullableString(ps, 11, truncate(session.userAgent(), 512));
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<IamSession> findSession(String sessionIdHash) {
        if (sessionIdHash == null || sessionIdHash.isBlank()) {
            return Optional.empty();
        }
        return runRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_sessions WHERE session_id_hash = ?")) {
                ps.setString(1, sessionIdHash);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readSession(rs)) : Optional.empty();
                }
            }
        });
    }

    public void touchSessionIfStale(String sessionIdHash, long lastSeenAt, long now, long idleTtlSeconds) {
        if (now - lastSeenAt < SESSION_TOUCH_INTERVAL_MS) {
            return;
        }
        long newIdle = now + (idleTtlSeconds * 1000L);
        try {
            runWrite(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE iam_sessions SET last_seen_at = ?, idle_expires_at = ? WHERE session_id_hash = ? AND revoked_at IS NULL")) {
                    ps.setLong(1, now);
                    ps.setLong(2, newIdle);
                    ps.setString(3, sessionIdHash);
                    ps.executeUpdate();
                }
                return null;
            });
        } catch (Exception e) {
            log.debug("Failed touching IAM session: {}", e.getMessage());
        }
    }

    public boolean revokeSession(String sessionIdHash) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE iam_sessions SET revoked_at = ? WHERE session_id_hash = ? AND revoked_at IS NULL")) {
                ps.setLong(1, now);
                ps.setString(2, sessionIdHash);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public int revokeAllSessionsForUser(String userId) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> revokeAllSessionsInConn(conn, userId, now));
    }

    private int revokeAllSessionsInConn(Connection conn, String userId, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE iam_sessions SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL")) {
            ps.setLong(1, now);
            ps.setString(2, userId);
            return ps.executeUpdate();
        }
    }

    private void pruneExpiredSessionsQuietly() {
        long cutoff = System.currentTimeMillis();
        try {
            runWrite(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM iam_sessions WHERE expires_at < ? OR (revoked_at IS NOT NULL AND revoked_at < ?)")) {
                    ps.setLong(1, cutoff);
                    ps.setLong(2, cutoff - 86_400_000L);
                    ps.executeUpdate();
                }
                return null;
            });
        } catch (Exception e) {
            log.debug("Session pruning skipped: {}", e.getMessage());
        }
    }

    private static IamSession readSession(ResultSet rs) throws SQLException {
        long rev = rs.getLong("revoked_at");
        Long revObj = rs.wasNull() ? null : rev;
        return new IamSession(
                rs.getString("session_id_hash"),
                rs.getString("user_id"),
                rs.getString("provider_id"),
                rs.getString("id_token_hint"),
                rs.getLong("created_at"),
                rs.getLong("last_seen_at"),
                rs.getLong("expires_at"),
                rs.getLong("idle_expires_at"),
                revObj,
                rs.getString("ip_address"),
                rs.getString("user_agent"));
    }

    // ==================== API Tokens ====================

    public IamApiToken createApiToken(IamApiToken token) {
        return runWrite(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO iam_api_tokens (
                        id, user_id, name, token_prefix, token_hash,
                        scoped_roles_json, created_at, last_used_at, expires_at, revoked_at
                    ) VALUES (?,?,?,?,?,?,?,?,?,?)
                    """)) {
                ps.setString(1, token.id());
                ps.setString(2, token.userId());
                ps.setString(3, token.name());
                ps.setString(4, token.tokenPrefix());
                ps.setString(5, token.tokenHash());
                setNullableString(ps, 6, writeJson(token.scopedRoles()));
                ps.setLong(7, token.createdAt());
                setNullableLong(ps, 8, token.lastUsedAt());
                setNullableLong(ps, 9, token.expiresAt());
                setNullableLong(ps, 10, token.revokedAt());
                ps.executeUpdate();
            }
            return token;
        });
    }

    public Optional<IamApiToken> findApiTokenByHash(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return Optional.empty();
        }
        return runRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM iam_api_tokens WHERE token_hash = ?")) {
                ps.setString(1, tokenHash);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readApiToken(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<IamApiToken> listApiTokensForUser(String userId) {
        return runRead(conn -> {
            List<IamApiToken> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM iam_api_tokens WHERE user_id = ? ORDER BY created_at DESC")) {
                ps.setString(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(readApiToken(rs));
                    }
                }
            }
            return out;
        });
    }

    public List<IamApiToken> listAllApiTokens() {
        return runRead(conn -> {
            List<IamApiToken> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM iam_api_tokens ORDER BY created_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readApiToken(rs));
                }
            }
            return out;
        });
    }

    public void touchApiTokenIfStale(String tokenId, Long lastUsedAt, long now) {
        if (lastUsedAt != null && now - lastUsedAt < SESSION_TOUCH_INTERVAL_MS) {
            return;
        }
        try {
            runWrite(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE iam_api_tokens SET last_used_at = ? WHERE id = ?")) {
                    ps.setLong(1, now);
                    ps.setString(2, tokenId);
                    ps.executeUpdate();
                }
                return null;
            });
        } catch (Exception ignored) {
        }
    }

    public boolean revokeApiToken(String tokenId, String requiredOwnerUserId) {
        long now = System.currentTimeMillis();
        return runWrite(conn -> {
            String sql = requiredOwnerUserId == null
                    ? "UPDATE iam_api_tokens SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL"
                    : "UPDATE iam_api_tokens SET revoked_at = ? WHERE id = ? AND user_id = ? AND revoked_at IS NULL";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, now);
                ps.setString(2, tokenId);
                if (requiredOwnerUserId != null) {
                    ps.setString(3, requiredOwnerUserId);
                }
                return ps.executeUpdate() > 0;
            }
        });
    }

    private IamApiToken readApiToken(ResultSet rs) throws SQLException {
        long lastUsed = rs.getLong("last_used_at");
        Long lastUsedObj = rs.wasNull() ? null : lastUsed;
        long exp = rs.getLong("expires_at");
        Long expObj = rs.wasNull() ? null : exp;
        long rev = rs.getLong("revoked_at");
        Long revObj = rs.wasNull() ? null : rev;
        return new IamApiToken(
                rs.getString("id"),
                rs.getString("user_id"),
                rs.getString("name"),
                rs.getString("token_prefix"),
                rs.getString("token_hash"),
                readJsonList(rs.getString("scoped_roles_json")),
                rs.getLong("created_at"),
                lastUsedObj,
                expObj,
                revObj);
    }

    // ==================== Audit Log ====================

    public void recordAuditSync(IamAuditEvent event) {
        try {
            runWrite(conn -> {
                insertAuditRow(conn, event);
                return null;
            });
        } catch (Exception e) {
            log.warn("Failed recording IAM audit event {}: {}", event.eventType(), e.getMessage());
        }
    }

    public void recordAuditAsync(IamAuditEvent event) {
        if (!auditQueue.offer(event)) {
            log.debug("IAM audit queue full; dropping event {}", event.eventType());
        }
    }

    public void flushAuditQueue() {
        flushAuditQueueInternal();
    }

    private void flushAuditQueueInternal() {
        List<IamAuditEvent> batch = new ArrayList<>();
        auditQueue.drainTo(batch, 250);
        if (batch.isEmpty()) {
            return;
        }
        try {
            runWrite(conn -> {
                for (IamAuditEvent ev : batch) {
                    insertAuditRow(conn, ev);
                }
                return null;
            });
        } catch (Exception e) {
            log.debug("Failed flushing IAM audit batch ({}): {}", batch.size(), e.getMessage());
        }
    }

    private void insertAuditRow(Connection conn, IamAuditEvent ev) throws SQLException {
        String id = (ev.id() == null || ev.id().isBlank())
                ? "aud-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                : ev.id();
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO iam_audit_log (
                    id, event_time, actor_user_id, actor_subject, event_type,
                    resource_type, resource_id, action, outcome, details_json, ip_address
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """)) {
            ps.setString(1, id);
            ps.setLong(2, ev.eventTime() > 0 ? ev.eventTime() : System.currentTimeMillis());
            setNullableString(ps, 3, ev.actorUserId());
            setNullableString(ps, 4, truncate(ev.actorSubject(), 255));
            ps.setString(5, truncate(ev.eventType(), 64));
            setNullableString(ps, 6, ev.resourceType());
            setNullableString(ps, 7, truncate(ev.resourceId(), 255));
            setNullableString(ps, 8, truncate(ev.action(), 64));
            ps.setString(9, truncate(ev.outcome() == null ? "OK" : ev.outcome(), 32));
            setNullableString(ps, 10, writeJson(ev.details()));
            setNullableString(ps, 11, truncate(ev.ipAddress(), 128));
            ps.executeUpdate();
        }
    }

    public List<IamAuditEvent> listAuditEvents(String eventTypeFilter, int limit, int offset) {
        int clampedLimit = Math.clamp(limit, 1, 500);
        int clampedOffset = Math.max(0, offset);
        String pagination = (dialect == DbmsDialect.SQLSERVER || dialect == DbmsDialect.ORACLE)
                ? " OFFSET ? ROWS FETCH NEXT ? ROWS ONLY"
                : " LIMIT ? OFFSET ?";
        String where = (eventTypeFilter != null && !eventTypeFilter.isBlank())
                ? " WHERE event_type = ?"
                : "";
        String sql = "SELECT * FROM iam_audit_log" + where + " ORDER BY event_time DESC" + pagination;
        return runRead(conn -> {
            List<IamAuditEvent> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                int idx = 1;
                if (!where.isEmpty()) {
                    ps.setString(idx++, eventTypeFilter.trim());
                }
                if (dialect == DbmsDialect.SQLSERVER || dialect == DbmsDialect.ORACLE) {
                    ps.setInt(idx++, clampedOffset);
                    ps.setInt(idx, clampedLimit);
                } else {
                    ps.setInt(idx++, clampedLimit);
                    ps.setInt(idx, clampedOffset);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new IamAuditEvent(
                                rs.getString("id"),
                                rs.getLong("event_time"),
                                rs.getString("actor_user_id"),
                                rs.getString("actor_subject"),
                                rs.getString("event_type"),
                                rs.getString("resource_type"),
                                rs.getString("resource_id"),
                                rs.getString("action"),
                                rs.getString("outcome"),
                                readJsonMap(rs.getString("details_json")),
                                rs.getString("ip_address")));
                    }
                }
            }
            return out;
        });
    }

    // ==================== MCP Audit Log (Immediate Sync) ====================

    public void recordMcpAuditSync(McpAuditRecord rec) {
        if (rec == null) {
            return;
        }
        String id = (rec.eventId() == null || rec.eventId().isBlank())
                ? "mcpa_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                : rec.eventId();
        long eventTimeMs = rec.eventTimeMs() > 0 ? rec.eventTimeMs() : System.currentTimeMillis();
        String timestampUtc = (rec.timestampUtc() == null || rec.timestampUtc().isBlank())
                ? java.time.Instant.ofEpochMilli(eventTimeMs).toString()
                : rec.timestampUtc();
        runWrite(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO mcp_audit_log ("
                            + "event_id, event_time_ms, timestamp_utc, transport, site_id, datasheet_id, "
                            + "principal, client_name, tool_name, target_uri, arguments_redacted, "
                            + "hook_status, hook_message, outcome, duration_ms"
                            + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, truncate(id, 64));
                ps.setLong(2, eventTimeMs);
                ps.setString(3, truncate(timestampUtc, 64));
                ps.setString(4, truncate(rec.transport() == null ? "HTTP" : rec.transport(), 16));
                setNullableString(ps, 5, truncate(rec.siteId(), 128));
                setNullableString(ps, 6, truncate(rec.datasheetId(), 128));
                setNullableString(ps, 7, truncate(rec.principal(), 255));
                setNullableString(ps, 8, truncate(rec.clientName(), 255));
                ps.setString(9, truncate(rec.toolName() == null ? "unknown" : rec.toolName(), 128));
                setNullableString(ps, 10, truncate(rec.targetUri(), 1024));
                setNullableString(ps, 11, rec.argumentsRedacted());
                ps.setString(12, truncate(rec.hookStatus() == null ? McpAuditRecord.HOOK_NONE : rec.hookStatus(), 32));
                setNullableString(ps, 13, truncate(rec.hookMessage(), 2048));
                ps.setString(14, truncate(rec.outcome() == null ? McpAuditRecord.OUTCOME_OK : rec.outcome(), 32));
                ps.setLong(15, Math.max(0L, rec.durationMs()));
                ps.executeUpdate();
            }
            if (mcpAuditInsertsSincePrune.incrementAndGet() % MCP_AUDIT_PRUNE_INTERVAL == 0) {
                pruneMcpAuditIfNeeded(conn);
            }
            return null;
        });
    }

    private void pruneMcpAuditQuietly() {
        try {
            runWrite(conn -> {
                pruneMcpAuditIfNeeded(conn);
                return null;
            });
        } catch (Exception e) {
            log.debug("Periodic MCP audit pruning failed: {}", e.getMessage());
        }
    }

    private void pruneMcpAuditIfNeeded(Connection conn) throws SQLException {
        long count = queryLong(conn, "SELECT COUNT(*) FROM mcp_audit_log");
        if (count <= MAX_MCP_AUDIT_ROWS) {
            return;
        }
        int excess = (int) Math.min(count - MAX_MCP_AUDIT_ROWS, 1000L);
        String sql = (dialect == DbmsDialect.SQLSERVER || dialect == DbmsDialect.ORACLE)
                ? "SELECT event_id FROM mcp_audit_log ORDER BY event_time_ms ASC, event_id ASC OFFSET 0 ROWS FETCH NEXT ? ROWS ONLY"
                : "SELECT event_id FROM mcp_audit_log ORDER BY event_time_ms ASC, event_id ASC LIMIT ?";
        List<String> idsToDelete = new ArrayList<>(excess);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, excess);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    idsToDelete.add(rs.getString(1));
                }
            }
        }
        if (idsToDelete.isEmpty()) {
            return;
        }
        try (PreparedStatement del = conn.prepareStatement("DELETE FROM mcp_audit_log WHERE event_id = ?")) {
            for (String evId : idsToDelete) {
                del.setString(1, evId);
                del.addBatch();
            }
            del.executeBatch();
        }
    }

    public List<McpAuditRecord> listMcpAuditRecords(int limit) {
        int clampedLimit = Math.clamp(limit, 1, MAX_MCP_AUDIT_ROWS);
        String sql = (dialect == DbmsDialect.SQLSERVER || dialect == DbmsDialect.ORACLE)
                ? "SELECT * FROM mcp_audit_log ORDER BY event_time_ms DESC, event_id DESC OFFSET 0 ROWS FETCH NEXT ? ROWS ONLY"
                : "SELECT * FROM mcp_audit_log ORDER BY event_time_ms DESC, event_id DESC LIMIT ?";
        return runRead(conn -> {
            List<McpAuditRecord> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clampedLimit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(readMcpAuditRow(rs));
                    }
                }
            }
            return out;
        });
    }

    public List<McpAuditRecord> listMcpAuditRecordsForDatasheet(String datasheetId, int limit) {
        if (datasheetId == null || datasheetId.isBlank()) {
            return List.of();
        }
        String dsFilter = datasheetId.trim();
        int clampedLimit = Math.clamp(limit, 1, MAX_MCP_AUDIT_ROWS);
        String sql = (dialect == DbmsDialect.SQLSERVER || dialect == DbmsDialect.ORACLE)
                ? "SELECT * FROM mcp_audit_log WHERE LOWER(datasheet_id) = LOWER(?) ORDER BY event_time_ms DESC, event_id DESC OFFSET 0 ROWS FETCH NEXT ? ROWS ONLY"
                : "SELECT * FROM mcp_audit_log WHERE LOWER(datasheet_id) = LOWER(?) ORDER BY event_time_ms DESC, event_id DESC LIMIT ?";
        return runRead(conn -> {
            List<McpAuditRecord> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, dsFilter);
                ps.setInt(2, clampedLimit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(readMcpAuditRow(rs));
                    }
                }
            }
            return out;
        });
    }

    private static McpAuditRecord readMcpAuditRow(ResultSet rs) throws SQLException {
        return new McpAuditRecord(
                rs.getString("event_id"),
                rs.getLong("event_time_ms"),
                rs.getString("timestamp_utc"),
                rs.getString("transport"),
                rs.getString("site_id"),
                rs.getString("datasheet_id"),
                rs.getString("principal"),
                rs.getString("client_name"),
                rs.getString("tool_name"),
                rs.getString("target_uri"),
                rs.getString("arguments_redacted"),
                rs.getString("hook_status"),
                rs.getString("hook_message"),
                rs.getString("outcome"),
                rs.getLong("duration_ms"));
    }

    // ==================== Snapshot Import Support ====================

    public void applySnapshot(IamSnapshot snapshot, boolean replace) {
        long now = System.currentTimeMillis();
        runWrite(conn -> {
            if (replace) {
                for (String tbl : List.of(
                        "iam_sessions", "iam_api_tokens", "iam_user_roles",
                        "iam_user_identities", "iam_permissions", "iam_users",
                        "iam_identity_providers")) {
                    try (Statement st = conn.createStatement()) {
                        st.executeUpdate("DELETE FROM " + tbl);
                    }
                }
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("DELETE FROM iam_roles WHERE system_builtin = " + (dialect == DbmsDialect.SQLITE ? "0" : "FALSE"));
                }
            }
            if (snapshot.providers() != null) {
                for (IdentityProviderConfig p : snapshot.providers()) {
                    upsertProviderInConn(conn, p, now);
                }
            }
            if (snapshot.roles() != null) {
                for (IamRole r : snapshot.roles()) {
                    if (findRoleByNameInConn(conn, r.name()).isEmpty()) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT INTO iam_roles (id, name, description, system_builtin, created_at, updated_at) VALUES (?,?,?,?,?,?)")) {
                            ps.setString(1, r.id() == null || r.id().isBlank() ? "role_" + slugify(r.name()) : r.id());
                            ps.setString(2, r.name());
                            setNullableString(ps, 3, r.description());
                            ps.setBoolean(4, r.systemBuiltin());
                            ps.setLong(5, r.createdAt() > 0 ? r.createdAt() : now);
                            ps.setLong(6, now);
                            ps.executeUpdate();
                        }
                    }
                }
            }
            if (snapshot.users() != null) {
                for (IamUser u : snapshot.users()) {
                    if (findUserByIdInConn(conn, u.id()).isEmpty()) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT INTO iam_users (id, username, display_name, email, status, created_at, updated_at, last_login_at) VALUES (?,?,?,?,?,?,?,?)")) {
                            ps.setString(1, u.id());
                            setNullableString(ps, 2, u.username());
                            setNullableString(ps, 3, u.displayName());
                            setNullableString(ps, 4, u.email());
                            ps.setString(5, u.status().name());
                            ps.setLong(6, u.createdAt() > 0 ? u.createdAt() : now);
                            ps.setLong(7, now);
                            setNullableLong(ps, 8, u.lastLoginAt());
                            ps.executeUpdate();
                        }
                    }
                }
            }
            if (snapshot.identities() != null) {
                for (IamUserIdentity ident : snapshot.identities()) {
                    if (queryLong(conn, "SELECT COUNT(*) FROM iam_user_identities WHERE provider_id = ? AND external_subject = ?",
                            ident.providerId(), ident.externalSubject()) == 0) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT INTO iam_user_identities (provider_id, external_subject, user_id, email, email_verified, profile_json, created_at, last_login_at) VALUES (?,?,?,?,?,?,?,?)")) {
                            ps.setString(1, ident.providerId());
                            ps.setString(2, ident.externalSubject());
                            ps.setString(3, ident.userId());
                            setNullableString(ps, 4, ident.email());
                            ps.setBoolean(5, ident.emailVerified());
                            setNullableString(ps, 6, writeJson(ident.profile()));
                            ps.setLong(7, ident.createdAt() > 0 ? ident.createdAt() : now);
                            setNullableLong(ps, 8, ident.lastLoginAt());
                            ps.executeUpdate();
                        }
                    }
                }
            }
            if (snapshot.userRoles() != null) {
                for (IamUserRole ur : snapshot.userRoles()) {
                    IamRole role = findRoleByIdOrNameInConn(conn, ur.roleId() != null ? ur.roleId() : ur.roleName()).orElse(null);
                    if (role == null) {
                        continue;
                    }
                    String src = ur.source() == null ? IamUserRole.SOURCE_LOCAL : ur.source();
                    if (queryLong(conn, "SELECT COUNT(*) FROM iam_user_roles WHERE user_id = ? AND role_id = ? AND source = ?",
                            ur.userId(), role.id(), src) == 0) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT INTO iam_user_roles (user_id, role_id, source, granted_by, granted_at, expires_at) VALUES (?,?,?,?,?,?)")) {
                            ps.setString(1, ur.userId());
                            ps.setString(2, role.id());
                            ps.setString(3, src);
                            setNullableString(ps, 4, ur.grantedBy());
                            ps.setLong(5, ur.grantedAt() > 0 ? ur.grantedAt() : now);
                            setNullableLong(ps, 6, ur.expiresAt());
                            ps.executeUpdate();
                        }
                    }
                }
            }
            if (snapshot.permissions() != null) {
                for (IamPermission p : snapshot.permissions()) {
                    try (PreparedStatement del = conn.prepareStatement("DELETE FROM iam_permissions WHERE id = ?")) {
                        del.setString(1, p.id());
                        del.executeUpdate();
                    }
                    insertPermissionRow(conn, p);
                }
            }
            bumpPolicyVersion(conn, now);
            return null;
        });
    }

    private void upsertProviderInConn(Connection conn, IdentityProviderConfig p, long now) throws SQLException {
        Optional<IdentityProviderConfig> existing = findProviderInConn(conn, p.id());
        String effectiveSecret = "***".equals(p.clientSecret())
                ? existing.map(IdentityProviderConfig::clientSecret).orElse(null)
                : p.clientSecret();
        IdentityProviderConfig saved = new IdentityProviderConfig(
                p.id(), p.providerType(), p.displayName(), p.enabled(),
                p.issuerUrl(), p.authorizationUrl(), p.tokenUrl(), p.userinfoUrl(),
                p.jwksUri(), p.endSessionUrl(), p.clientId(), effectiveSecret,
                p.scopes(), p.subjectClaim(), p.emailClaim(), p.nameClaim(), p.rolesClaim(),
                p.allowedDomains(), p.provisioningMode(), p.trustedEmailAuthority(),
                p.defaultRoles(), p.claimRoleMappings(), p.extraConfig(),
                existing.map(IdentityProviderConfig::createdAt).orElse(now), now);
        if (existing.isPresent()) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE iam_identity_providers SET
                        provider_type = ?, display_name = ?, enabled = ?,
                        issuer_url = ?, authorization_url = ?, token_url = ?,
                        userinfo_url = ?, jwks_uri = ?, end_session_url = ?,
                        client_id = ?, client_secret = ?, scopes = ?,
                        subject_claim = ?, email_claim = ?, name_claim = ?, roles_claim = ?,
                        allowed_domains = ?, provisioning_mode = ?, trusted_email_authority = ?,
                        default_roles_json = ?, claim_role_mappings_json = ?, extra_config_json = ?,
                        updated_at = ?
                    WHERE id = ?
                    """)) {
                bindProviderUpdate(ps, saved);
                ps.setLong(23, now);
                ps.setString(24, saved.id());
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO iam_identity_providers (
                        provider_type, display_name, enabled,
                        issuer_url, authorization_url, token_url,
                        userinfo_url, jwks_uri, end_session_url,
                        client_id, client_secret, scopes,
                        subject_claim, email_claim, name_claim, roles_claim,
                        allowed_domains, provisioning_mode, trusted_email_authority,
                        default_roles_json, claim_role_mappings_json, extra_config_json,
                        id, created_at, updated_at
                    ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """)) {
                bindProviderUpdate(ps, saved);
                ps.setString(23, saved.id());
                ps.setLong(24, saved.createdAt());
                ps.setLong(25, now);
                ps.executeUpdate();
            }
        }
    }

    // ==================== Internal JDBC Helpers ====================

    @FunctionalInterface
    interface SqlFunction<T> {
        T apply(Connection conn) throws SQLException;
    }

    <T> T runRead(SqlFunction<T> fn) {
        try (Connection conn = dataSource.getConnection()) {
            return fn.apply(conn);
        } catch (SQLException e) {
            throw new IllegalStateException("IAM database read failed: " + e.getMessage(), e);
        }
    }

    <T> T runWrite(SqlFunction<T> fn) {
        if (dialect == DbmsDialect.SQLITE) {
            synchronized (sqliteWriteLock) {
                return executeTx(fn);
            }
        }
        return executeTx(fn);
    }

    private <T> T executeTx(SqlFunction<T> fn) {
        try (Connection conn = dataSource.getConnection()) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T result = fn.apply(conn);
                conn.commit();
                return result;
            } catch (RuntimeException | SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException suppressed) {
                    e.addSuppressed(suppressed);
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("IAM database write failed: " + e.getMessage(), e);
        }
    }

    static long queryLong(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static void setNullableString(PreparedStatement ps, int index, String val) throws SQLException {
        if (val == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, val);
        }
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long val) throws SQLException {
        if (val == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, val);
        }
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return JsonSupport.MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> readJsonList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return JsonSupport.MAPPER.readValue(raw, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private Map<String, List<String>> readJsonRoleMappings(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            return JsonSupport.MAPPER.readValue(raw, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private Map<String, Object> readJsonMap(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            return JsonSupport.MAPPER.readValue(raw, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }

    private static String truncate(String val, int maxLen) {
        if (val == null) {
            return null;
        }
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }

    private static String slugify(String name) {
        String s = name == null ? "role" : name.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        return s.isEmpty() ? UUID.randomUUID().toString().substring(0, 8) : s;
    }

    @Override
    public void close() {
        maintenanceExecutor.shutdownNow();
        flushAuditQueue();
        try {
            if (!maintenanceExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                log.debug("IAM maintenance executor did not terminate within timeout");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        dataSource.close();
    }
}
