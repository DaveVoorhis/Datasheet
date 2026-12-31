package org.reldb.datasheet.iam;

import com.zaxxer.hikari.HikariDataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.config.EnvPlaceholderResolver;
import org.reldb.datasheet.migrator.DbmsDialect;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Migrates an IAM database from local SQLite (or any supported source DBMS) to a target
 * DBMS (PostgreSQL, SQL Server, MySQL/MariaDB, Oracle, H2, etc.) using the bundled Liquibase
 * changelog and topological FK-ordered batched row streaming. Also exports/imports portable
 * JSON snapshots for Dev -&gt; Staging -&gt; Prod promotion.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class IamDatabaseMigrator {

    private static final int BATCH_SIZE = 250;

    private static final List<String> CORE_TABLES_FK_ORDER = List.of(
            "iam_meta",
            "iam_identity_providers",
            "iam_users",
            "iam_user_identities",
            "iam_roles",
            "iam_user_roles",
            "iam_permissions",
            "iam_api_tokens"
    );

    public record TargetDbConfig(
            String jdbcUrl,
            String username,
            String password,
            String driverClassName) {
    }

    public record MigrateOptions(
            boolean includeSessions,
            boolean includeAudit,
            boolean replace) {
    }

    public record IamMigrationReport(
            String sourceDialect,
            String targetDialect,
            String targetProduct,
            String targetJdbcUrl,
            Map<String, Long> rowsCopied,
            long totalRowsCopied,
            boolean verified,
            long durationMs) {
    }

    public static Map<String, Object> testTargetConnection(TargetDbConfig target) {
        if (target == null || target.jdbcUrl() == null || target.jdbcUrl().isBlank()) {
            throw new IllegalArgumentException("Target 'jdbcUrl' is required");
        }
        String url = EnvPlaceholderResolver.resolve(target.jdbcUrl());
        String user = target.username() != null ? EnvPlaceholderResolver.resolve(target.username()) : null;
        String pass = target.password() != null ? EnvPlaceholderResolver.resolve(target.password()) : null;
        try (HikariDataSource pool = IamRepository.createPool("iam-test", url, user, pass, target.driverClassName(), 1);
             Connection conn = pool.getConnection()) {
            var meta = conn.getMetaData();
            String prod = meta.getDatabaseProductName();
            String ver = meta.getDatabaseProductVersion();
            DbmsDialect dialect = DbmsDialect.detect(prod, url);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("dialect", dialect.name());
            out.put("databaseProduct", prod);
            out.put("databaseVersion", ver);
            out.put("jdbcUrl", IamRepository.redactJdbcUrl(url));
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("Target IAM database connection failed: " + e.getMessage(), e);
        }
    }

    public static IamMigrationReport migrate(
            IamRepository source,
            TargetDbConfig target,
            MigrateOptions opts) {
        if (target == null || target.jdbcUrl() == null || target.jdbcUrl().isBlank()) {
            throw new IllegalArgumentException("Target 'jdbcUrl' is required");
        }
        MigrateOptions effectiveOpts = opts == null ? new MigrateOptions(false, true, false) : opts;
        String targetUrl = EnvPlaceholderResolver.resolve(target.jdbcUrl());
        String targetUser = target.username() != null ? EnvPlaceholderResolver.resolve(target.username()) : null;
        String targetPass = target.password() != null ? EnvPlaceholderResolver.resolve(target.password()) : null;
        long startMs = System.currentTimeMillis();

        List<String> tablesToCopy = new ArrayList<>(CORE_TABLES_FK_ORDER);
        if (effectiveOpts.includeSessions()) {
            tablesToCopy.add("iam_sessions");
        }
        if (effectiveOpts.includeAudit()) {
            tablesToCopy.add("iam_audit_log");
            tablesToCopy.add("mcp_audit_log");
        }

        try (HikariDataSource tgtPool = IamRepository.createPool(
                "iam-migrate-tgt", targetUrl, targetUser, targetPass, target.driverClassName(), 2)) {
            String tgtProduct;
            DbmsDialect tgtDialect;
            // 1. Create idiomatic target schema via bundled Liquibase changelog (Liquibase closes its JdbcConnection)
            try (Connection migConn = tgtPool.getConnection()) {
                var meta = migConn.getMetaData();
                tgtProduct = meta.getDatabaseProductName();
                tgtDialect = DbmsDialect.detect(tgtProduct, targetUrl);
                IamRepository.runLiquibaseMigrations(migConn);
            }

            try (Connection tgtConn = tgtPool.getConnection();
                 Connection srcConn = source.getDataSource().getConnection()) {
                boolean prevAuto = tgtConn.getAutoCommit();
                tgtConn.setAutoCommit(false);
                Map<String, Long> copiedCounts = new LinkedHashMap<>();
                long totalCopied = 0L;
                try {
                    // 2. Clear Liquibase seed rows (or existing rows if replace=true) in reverse FK order
                    List<String> clearOrder = new ArrayList<>(tablesToCopy);
                    java.util.Collections.reverse(clearOrder);
                    if (effectiveOpts.replace()) {
                        try (Statement st = tgtConn.createStatement()) {
                            for (String tbl : clearOrder) {
                                st.executeUpdate("DELETE FROM " + tbl);
                            }
                        }
                    } else {
                        long nonSeedExisting = 0L;
                        for (String tbl : tablesToCopy) {
                            long c = IamRepository.queryLong(tgtConn, "SELECT COUNT(*) FROM " + tbl);
                            if ("iam_meta".equals(tbl) && c <= 1) continue;
                            if ("iam_roles".equals(tbl) && c <= 1) continue;
                            nonSeedExisting += c;
                        }
                        if (nonSeedExisting > 0) {
                            throw new IllegalStateException(
                                    "Target IAM database already contains data (" + nonSeedExisting
                                            + " rows). Set replace=true to overwrite.");
                        }
                        try (Statement st = tgtConn.createStatement()) {
                            st.executeUpdate("DELETE FROM iam_roles");
                            st.executeUpdate("DELETE FROM iam_meta");
                        }
                    }

                    // 3. Stream rows in topological FK order
                    for (String tbl : tablesToCopy) {
                        long srcCount = IamRepository.queryLong(srcConn, "SELECT COUNT(*) FROM " + tbl);
                        long copied = copyTable(srcConn, tgtConn, tbl);
                        long tgtCount = IamRepository.queryLong(tgtConn, "SELECT COUNT(*) FROM " + tbl);
                        copiedCounts.put(tbl, copied);
                        totalCopied += copied;
                        if (srcCount != tgtCount || copied != srcCount) {
                            throw new IllegalStateException("Row count mismatch migrating table '" + tbl
                                    + "': source=" + srcCount + ", copied=" + copied + ", target=" + tgtCount);
                        }
                    }

                    tgtConn.commit();
                } catch (Exception e) {
                    try {
                        tgtConn.rollback();
                    } catch (SQLException suppressed) {
                        e.addSuppressed(suppressed);
                    }
                    throw e;
                } finally {
                    try {
                        tgtConn.setAutoCommit(prevAuto);
                    } catch (SQLException ignored) {
                    }
                }

                long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
                log.info("Migrated IAM database from {} to {} ({}, {} rows in {} ms)",
                        source.getDialect(), tgtDialect, IamRepository.redactJdbcUrl(targetUrl), totalCopied, durationMs);
                return new IamMigrationReport(
                        source.getDialect().name(),
                        tgtDialect.name(),
                        tgtProduct,
                        IamRepository.redactJdbcUrl(targetUrl),
                        copiedCounts,
                        totalCopied,
                        true,
                        durationMs);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("IAM database migration failed: " + e.getMessage(), e);
        }
    }

    private static long copyTable(Connection srcConn, Connection tgtConn, String tableName) throws SQLException {
        try (Statement srcSt = srcConn.createStatement();
             ResultSet rs = srcSt.executeQuery("SELECT * FROM " + tableName)) {
            ResultSetMetaData md = rs.getMetaData();
            int colCount = md.getColumnCount();
            List<String> cols = new ArrayList<>(colCount);
            List<Integer> types = new ArrayList<>(colCount);
            for (int i = 1; i <= colCount; i++) {
                cols.add(md.getColumnName(i));
                types.add(md.getColumnType(i));
            }
            String placeholders = String.join(",", java.util.Collections.nCopies(colCount, "?"));
            String insertSql = "INSERT INTO " + tableName + " (" + String.join(",", cols) + ") VALUES (" + placeholders + ")";
            long copied = 0L;
            try (PreparedStatement ps = tgtConn.prepareStatement(insertSql)) {
                int batchCount = 0;
                while (rs.next()) {
                    for (int i = 1; i <= colCount; i++) {
                        Object val = rs.getObject(i);
                        int sqlType = types.get(i - 1);
                        if (val == null) {
                            ps.setNull(i, resolveNullSqlType(tableName, cols.get(i - 1), sqlType));
                        } else if (isBooleanColumn(tableName, cols.get(i - 1))) {
                            boolean b = (val instanceof Boolean bv) ? bv
                                    : (val instanceof Number nv ? nv.intValue() != 0 : Boolean.parseBoolean(String.valueOf(val)));
                            ps.setBoolean(i, b);
                        } else if (val instanceof Number n && (sqlType == Types.BIGINT || sqlType == Types.INTEGER)) {
                            ps.setLong(i, n.longValue());
                        } else {
                            ps.setObject(i, val);
                        }
                    }
                    ps.addBatch();
                    batchCount++;
                    copied++;
                    if (batchCount >= BATCH_SIZE) {
                        ps.executeBatch();
                        batchCount = 0;
                    }
                }
                if (batchCount > 0) {
                    ps.executeBatch();
                }
            }
            return copied;
        }
    }

    private static int resolveNullSqlType(String tableName, String colName, int reportedType) {
        if (isBooleanColumn(tableName, colName)) {
            return Types.BOOLEAN;
        }
        String c = colName.toLowerCase(java.util.Locale.ROOT);
        if (c.endsWith("_at") || c.endsWith("_ms") || "event_time".equals(c) || "policy_version".equals(c)) {
            return Types.BIGINT;
        }
        if (reportedType != Types.NULL && reportedType != Types.OTHER) {
            return reportedType;
        }
        return Types.VARCHAR;
    }

    private static boolean isBooleanColumn(String tableName, String colName) {
        String c = colName.toLowerCase(java.util.Locale.ROOT);
        return ("iam_identity_providers".equals(tableName) && ("enabled".equals(c) || "trusted_email_authority".equals(c)))
                || ("iam_user_identities".equals(tableName) && "email_verified".equals(c))
                || ("iam_roles".equals(tableName) && "system_builtin".equals(c));
    }

    public static IamSnapshot exportSnapshot(IamRepository repo, boolean includeSecrets, boolean includeUsers) {
        List<IdentityProviderConfig> providers = repo.listProviders().stream()
                .map(p -> includeSecrets ? p : p.redactedCopy())
                .toList();
        return new IamSnapshot(
                IamSnapshot.CURRENT_SCHEMA_VERSION,
                System.currentTimeMillis(),
                repo.getDialect().name(),
                providers,
                repo.listRoles(),
                repo.listPermissions(),
                includeUsers ? repo.listUsers() : List.of(),
                includeUsers ? repo.listIdentities() : List.of(),
                includeUsers ? repo.listUserRoles() : List.of());
    }

    public static Map<String, Object> importSnapshot(IamRepository repo, IamSnapshot snapshot, boolean replace) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Snapshot payload must not be null");
        }
        repo.applySnapshot(snapshot, replace);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "imported");
        out.put("replace", replace);
        out.put("providers", snapshot.providers() == null ? 0 : snapshot.providers().size());
        out.put("roles", snapshot.roles() == null ? 0 : snapshot.roles().size());
        out.put("permissions", snapshot.permissions() == null ? 0 : snapshot.permissions().size());
        out.put("users", snapshot.users() == null ? 0 : snapshot.users().size());
        return out;
    }
}
