package org.reldb.datasheet.catalog;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.config.EnvPlaceholderResolver;

import javax.sql.XAConnection;
import javax.sql.XADataSource;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Manages the Cell's registry of JDBC/ODBC-backed {@link HikariDataSource} connection pools
 * and optional {@link XADataSource} connectors for 2PC transactions.
 */
@Slf4j
public class DatasourceCatalog implements AutoCloseable {

    private record Entry(
            DatasourceConfig config,
            HikariDataSource pool,
            String databaseProduct,
            XADataSource xaDataSource) {
        Connection openConnection() throws SQLException {
            return pool.getConnection();
        }
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final List<Consumer<String>> invalidationListeners = new CopyOnWriteArrayList<>();
    private volatile Path sqliteBaseDir;

    public void addInvalidationListener(Consumer<String> listener) {
        if (listener != null) {
            invalidationListeners.add(listener);
        }
    }

    private void notifyInvalidated(String datasourceId) {
        for (Consumer<String> listener : invalidationListeners) {
            try {
                listener.accept(datasourceId);
            } catch (Exception e) {
                log.debug("Invalidation listener error for '{}': {}", datasourceId, e.getMessage());
            }
        }
    }

    public void setSqliteBaseDir(Path sqliteBaseDir) {
        this.sqliteBaseDir = sqliteBaseDir == null ? null : sqliteBaseDir.toAbsolutePath().normalize();
    }

    public void register(DatasourceConfig config) {
        Objects.requireNonNull(config, "config must not be null");
        if (config.id() == null || config.id().isBlank()) {
            throw new IllegalArgumentException("Datasource id must not be blank");
        }
        String trimmedId = config.id().trim();
        validateSqlDatasourceId(trimmedId);
        DatasourceConfig normalized = trimmedId.equals(config.id())
                ? config
                : new DatasourceConfig(
                        trimmedId, config.jdbcUrl(), config.username(), config.password(),
                        config.driverClassName(), config.readOnly(), config.maxPoolSize(),
                        config.xaDataSourceClassName(), config.xaProperties(),
                        config.autoIncludeTables(), config.includedTables());
        HikariDataSource pool = createPool(normalized, "ds-pool-" + trimmedId, false);
        String product;
        XADataSource xaDataSource;
        try (Connection conn = pool.getConnection()) {
            product = conn.getMetaData().getDatabaseProductName();
            xaDataSource = buildXaDataSource(normalized);
        } catch (RuntimeException e) {
            pool.close();
            throw e;
        } catch (SQLException e) {
            pool.close();
            throw new IllegalStateException("Failed to verify JDBC connection for datasource " + trimmedId, e);
        }

        Entry previous = entries.put(trimmedId, new Entry(normalized, pool, product, xaDataSource));
        if (previous != null) {
            previous.pool().close();
            notifyInvalidated(trimmedId);
        }
        log.info("Registered datasource '{}' ({}, xa={})", trimmedId, product, xaDataSource != null);
    }

    public Map<String, Object> testConnection(DatasourceConfig config) {
        Objects.requireNonNull(config, "config must not be null");
        String poolName = "ds-test-" + (config.id() == null || config.id().isBlank() ? "probe" : config.id());
        try (HikariDataSource pool = createPool(config, poolName, true);
             Connection conn = pool.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            String product = meta.getDatabaseProductName();
            String version = meta.getDatabaseProductVersion();
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = meta.getTables(conn.getCatalog(), null, "%", new String[]{"TABLE", "VIEW"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    String schema = rs.getString("TABLE_SCHEM");
                    if (isUserSchema(schema) && isUserTable(name)) {
                        tables.add(name);
                    }
                }
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("databaseProduct", product);
            result.put("databaseVersion", version);
            result.put("tableCount", tables.size());
            result.put("tables", tables);
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Connection test failed: " + e.getMessage(), e);
        }
    }

    public void checkpointSqliteIfOpen(String datasourceId) {
        Entry entry = entries.get(datasourceId);
        if (entry == null) {
            return;
        }
        String url = EnvPlaceholderResolver.resolveForDatasource(datasourceId, entry.config().jdbcUrl());
        if (url == null || !url.startsWith("jdbc:sqlite:") || isMemorySqliteUrl(url)) {
            return;
        }
        try (Connection conn = entry.openConnection();
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (SQLException e) {
            log.debug("SQLite WAL checkpoint skipped for '{}': {}", datasourceId, e.getMessage());
        }
    }

    public void checkpointH2IfOpen(String datasourceId) {
        Entry entry = entries.get(datasourceId);
        if (entry == null) {
            return;
        }
        String url = EnvPlaceholderResolver.resolveForDatasource(datasourceId, entry.config().jdbcUrl());
        if (!isH2FileUrl(url)) {
            return;
        }
        try (Connection conn = entry.openConnection();
             Statement st = conn.createStatement()) {
            st.execute("CHECKPOINT SYNC");
        } catch (SQLException e) {
            log.debug("H2 checkpoint skipped for '{}': {}", datasourceId, e.getMessage());
        }
    }

    public void backupH2IfOpen(String datasourceId, Path destMvDbFile) throws IOException {
        Entry entry = entries.get(datasourceId);
        if (entry == null) {
            throw new IllegalArgumentException("H2 datasource is not open: " + datasourceId);
        }
        String url = EnvPlaceholderResolver.resolveForDatasource(datasourceId, entry.config().jdbcUrl());
        if (!isH2FileUrl(url)) {
            throw new IllegalArgumentException("Datasource is not a file-backed H2 database: " + datasourceId);
        }
        if (destMvDbFile.getParent() != null) {
            Files.createDirectories(destMvDbFile.getParent());
        }
        Path tempZip = Files.createTempFile("ds-h2-backup-", ".zip");
        try {
            try (Connection conn = entry.openConnection();
                 Statement st = conn.createStatement()) {
                String escaped = tempZip.toAbsolutePath().normalize().toString().replace("'", "''");
                st.execute("BACKUP TO '" + escaped + "'");
            }
            try (ZipFile zf = new ZipFile(tempZip.toFile())) {
                ZipEntry mvEntry = zf.stream()
                        .filter(e -> !e.isDirectory() && e.getName().toLowerCase(Locale.ROOT).endsWith(".mv.db"))
                        .findFirst()
                        .orElseThrow(() -> new IOException("H2 BACKUP TO archive contained no .mv.db entry for '" + datasourceId + "'"));
                try (InputStream in = zf.getInputStream(mvEntry)) {
                    Files.copy(in, destMvDbFile, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (SQLException e) {
            checkpointH2IfOpen(datasourceId);
            Optional<Path> srcOpt = resolveH2FilePath(url, this.sqliteBaseDir);
            if (srcOpt.isPresent() && Files.isRegularFile(srcOpt.get())) {
                log.debug("H2 BACKUP TO failed for '{}' ({}); using checkpoint+copy fallback", datasourceId, e.getMessage());
                Files.copy(srcOpt.get(), destMvDbFile, StandardCopyOption.REPLACE_EXISTING);
                return;
            }
            throw new IOException("Failed backing up H2 datasource '" + datasourceId + "': " + e.getMessage(), e);
        } finally {
            try {
                Files.deleteIfExists(tempZip);
            } catch (IOException ignored) {
            }
        }
    }

    public static boolean isUserSchema(String schemaName) {
        if (schemaName == null || schemaName.isBlank()) {
            return true;
        }
        String lower = schemaName.trim().toLowerCase(Locale.ROOT);
        return !"information_schema".equals(lower)
                && !"pg_catalog".equals(lower)
                && !"pg_toast".equals(lower)
                && !"performance_schema".equals(lower)
                && !"mysql".equals(lower)
                && !"sys".equals(lower)
                && !"system".equals(lower)
                && !"ctxsys".equals(lower)
                && !"mdsys".equals(lower)
                && !"ordsys".equals(lower)
                && !"orddata".equals(lower)
                && !"xdb".equals(lower)
                && !"outln".equals(lower)
                && !"wmsys".equals(lower)
                && !"dbsnmp".equals(lower)
                && !"appqossys".equals(lower)
                && !"lbacsys".equals(lower)
                && !"dvsys".equals(lower)
                && !"audsys".equals(lower)
                && !"ojvmsys".equals(lower)
                && !"gsmadmin_internal".equals(lower);
    }

    public static boolean isUserTable(String tableName) {
        if (tableName == null) {
            return false;
        }
        String lower = tableName.toLowerCase(Locale.ROOT);
        return !lower.startsWith("sqlite_")
                && !"databasechangelog".equals(lower)
                && !"databasechangeloglock".equals(lower);
    }

    public static Optional<Path> resolveSqliteFilePath(String jdbcUrl, Path baseDir) {
        if (jdbcUrl == null) {
            return Optional.empty();
        }
        String resolvedUrl = EnvPlaceholderResolver.resolve(jdbcUrl).trim();
        if (!resolvedUrl.startsWith("jdbc:sqlite:") || isMemorySqliteUrl(resolvedUrl)) {
            return Optional.empty();
        }
        String rawSuffix = resolvedUrl.substring("jdbc:sqlite:".length()).trim();
        if (rawSuffix.isEmpty() || rawSuffix.startsWith("file:")) {
            return Optional.empty();
        }
        int queryIdx = rawSuffix.indexOf('?');
        String rawPath = queryIdx >= 0 ? rawSuffix.substring(0, queryIdx) : rawSuffix;
        if (rawPath.isBlank()) {
            return Optional.empty();
        }
        Path candidate = Path.of(rawPath);
        if (candidate.isAbsolute()) {
            return Optional.of(candidate.normalize());
        }
        if (baseDir == null) {
            return Optional.of(candidate.toAbsolutePath().normalize());
        }
        return Optional.of(baseDir.toAbsolutePath().normalize().resolve(candidate).normalize());
    }

    public static String relativizeSqliteJdbcUrl(String jdbcUrl, Path baseDir) {
        if (jdbcUrl == null || baseDir == null) {
            return jdbcUrl;
        }
        String trimmed = jdbcUrl.trim();
        if (!trimmed.startsWith("jdbc:sqlite:") || trimmed.contains("${") || isMemorySqliteUrl(trimmed)) {
            return jdbcUrl;
        }
        String rawSuffix = trimmed.substring("jdbc:sqlite:".length()).trim();
        if (rawSuffix.isEmpty() || rawSuffix.startsWith("file:")) {
            return jdbcUrl;
        }
        int queryIdx = rawSuffix.indexOf('?');
        String rawPath = queryIdx >= 0 ? rawSuffix.substring(0, queryIdx) : rawSuffix;
        String queryPart = queryIdx >= 0 ? rawSuffix.substring(queryIdx) : "";
        Path normalizedBase = baseDir.toAbsolutePath().normalize();
        Path resolved = Path.of(rawPath).isAbsolute()
                ? Path.of(rawPath).normalize()
                : normalizedBase.resolve(rawPath).normalize();
        if (!resolved.startsWith(normalizedBase)) {
            return jdbcUrl;
        }
        String rel = normalizedBase.relativize(resolved).toString().replace('\\', '/');
        return "jdbc:sqlite:" + rel + queryPart;
    }

    private String resolveSqliteJdbcUrl(String resolvedUrl) {
        if (resolvedUrl == null || !resolvedUrl.startsWith("jdbc:sqlite:") || isMemorySqliteUrl(resolvedUrl)) {
            return resolvedUrl;
        }
        String rawSuffix = resolvedUrl.substring("jdbc:sqlite:".length()).trim();
        if (rawSuffix.isEmpty() || rawSuffix.startsWith("file:")) {
            return resolvedUrl;
        }
        int queryIdx = rawSuffix.indexOf('?');
        String rawPath = queryIdx >= 0 ? rawSuffix.substring(0, queryIdx) : rawSuffix;
        String queryPart = queryIdx >= 0 ? rawSuffix.substring(queryIdx) : "";
        if (rawPath.isBlank()) {
            return resolvedUrl;
        }
        Path candidate = Path.of(rawPath);
        Path base = this.sqliteBaseDir;
        if (!candidate.isAbsolute() && base != null) {
            Path target = base.resolve(candidate).normalize();
            try {
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
            } catch (Exception e) {
                log.warn("Could not create parent directory for SQLite database {}: {}", target, e.getMessage());
            }
            return "jdbc:sqlite:" + target.toAbsolutePath() + queryPart;
        }
        return resolvedUrl;
    }

    private static boolean isMemorySqliteUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains(":memory:") || lower.contains("mode=memory");
    }

    public static boolean isH2FileUrl(String url) {
        if (url == null) {
            return false;
        }
        String trimmed = url.trim();
        return trimmed.length() > "jdbc:h2:file:".length()
                && trimmed.substring(0, "jdbc:h2:file:".length()).equalsIgnoreCase("jdbc:h2:file:");
    }

    public static Optional<Path> resolveH2FilePath(String jdbcUrl, Path baseDir) {
        if (jdbcUrl == null) {
            return Optional.empty();
        }
        String resolvedUrl = EnvPlaceholderResolver.resolve(jdbcUrl).trim();
        if (!isH2FileUrl(resolvedUrl)) {
            return Optional.empty();
        }
        String rawSuffix = resolvedUrl.substring("jdbc:h2:file:".length()).trim();
        int semiIdx = rawSuffix.indexOf(';');
        String rawPath = (semiIdx >= 0 ? rawSuffix.substring(0, semiIdx) : rawSuffix).trim();
        if (rawPath.isEmpty()) {
            return Optional.empty();
        }
        Path candidate;
        if (rawPath.startsWith("~/") || rawPath.startsWith("~\\")) {
            String home = System.getProperty("user.home", ".");
            candidate = Path.of(home, rawPath.substring(2)).normalize();
        } else {
            Path p = Path.of(rawPath);
            if (p.isAbsolute()) {
                candidate = p.normalize();
            } else if (baseDir != null && !rawPath.startsWith("./") && !rawPath.startsWith(".\\")) {
                candidate = baseDir.toAbsolutePath().normalize().resolve(p).normalize();
            } else {
                candidate = p.toAbsolutePath().normalize();
            }
        }
        String fileName = candidate.getFileName() == null ? "" : candidate.getFileName().toString();
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".mv.db")) {
            candidate = candidate.resolveSibling(fileName + ".mv.db");
        }
        return Optional.of(candidate.toAbsolutePath().normalize());
    }

    private String resolveH2JdbcUrl(String resolvedUrl) {
        if (!isH2FileUrl(resolvedUrl)) {
            return resolvedUrl;
        }
        String rawSuffix = resolvedUrl.substring("jdbc:h2:file:".length()).trim();
        int semiIdx = rawSuffix.indexOf(';');
        String rawPath = (semiIdx >= 0 ? rawSuffix.substring(0, semiIdx) : rawSuffix).trim();
        String paramsPart = semiIdx >= 0 ? rawSuffix.substring(semiIdx) : "";
        if (rawPath.isEmpty() || rawPath.startsWith("~")) {
            return resolvedUrl;
        }
        Path candidate = Path.of(rawPath);
        Path base = this.sqliteBaseDir;
        if (!candidate.isAbsolute() && !rawPath.startsWith("./") && !rawPath.startsWith(".\\") && base != null) {
            Path target = base.resolve(candidate).normalize();
            try {
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
            } catch (Exception e) {
                log.warn("Could not create parent directory for H2 database {}: {}", target, e.getMessage());
            }
            return "jdbc:h2:file:" + target.toAbsolutePath() + paramsPart;
        }
        return resolvedUrl;
    }

    private String resolveEmbeddedJdbcUrl(String datasourceId, String rawUrl) {
        String envResolved = EnvPlaceholderResolver.resolveForDatasource(datasourceId, rawUrl);
        return resolveH2JdbcUrl(resolveSqliteJdbcUrl(envResolved));
    }

    private HikariDataSource createPool(DatasourceConfig config, String poolName, boolean probeOnly) {
        if (config.jdbcUrl() == null || config.jdbcUrl().isBlank()) {
            throw new IllegalArgumentException("Datasource jdbcUrl must not be blank");
        }
        String resolvedUrl = resolveEmbeddedJdbcUrl(config.id(), config.jdbcUrl());
        String resolvedUser = EnvPlaceholderResolver.resolveForDatasource(config.id(), config.username());
        String resolvedPassword = EnvPlaceholderResolver.resolveForDatasource(config.id(), config.password());

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName(poolName);
        hikari.setJdbcUrl(resolvedUrl);
        if (resolvedUser != null && !resolvedUser.isBlank()) {
            hikari.setUsername(resolvedUser);
        }
        if (resolvedPassword != null) {
            hikari.setPassword(resolvedPassword);
        }
        if (config.driverClassName() != null && !config.driverClassName().isBlank()) {
            hikari.setDriverClassName(config.driverClassName());
        }
        boolean isSqlite = resolvedUrl.startsWith("jdbc:sqlite:");
        boolean isMemory = isSqlite && isMemorySqliteUrl(resolvedUrl);
        if (probeOnly || isMemory) {
            hikari.setMaximumPoolSize(1);
        } else {
            hikari.setMaximumPoolSize(config.maxPoolSize() != null && config.maxPoolSize() > 0
                    ? config.maxPoolSize()
                    : (isSqlite ? 4 : 10));
        }
        if (isSqlite) {
            hikari.addDataSourceProperty("foreign_keys", "true");
            hikari.addDataSourceProperty("busy_timeout", "5000");
            if (!isMemory && !config.readOnly()) {
                hikari.addDataSourceProperty("journal_mode", "WAL");
            }
            hikari.setConnectionInitSql(config.readOnly() ? "PRAGMA query_only = ON" : "PRAGMA foreign_keys = ON");
        } else if (config.readOnly()) {
            hikari.setReadOnly(true);
        }
        return new HikariDataSource(hikari);
    }

    private static void validateSqlDatasourceId(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        if ("views".equals(lower)
                || "cell:system".equals(lower)
                || "forms".equals(lower)
                || "applications".equals(lower)
                || "reports".equals(lower)
                || lower.startsWith("rest:")
                || lower.startsWith("ds:")
                || lower.startsWith("git:")
                || lower.startsWith("file:")
                || lower.startsWith("prog:")
                || lower.startsWith("form:")
                || lower.startsWith("app:")
                || lower.startsWith("report:")) {
            throw new IllegalArgumentException("Reserved or prefixed SQL datasource id: " + id);
        }
    }

    private XADataSource buildXaDataSource(DatasourceConfig config) {
        if (config.xaDataSourceClassName() == null || config.xaDataSourceClassName().isBlank()) {
            return null;
        }
        try {
            Class<?> cls = Class.forName(config.xaDataSourceClassName().trim());
            Object instance = cls.getDeclaredConstructor().newInstance();
            if (!(instance instanceof XADataSource xa)) {
                throw new IllegalArgumentException(
                        config.xaDataSourceClassName() + " does not implement javax.sql.XADataSource");
            }
            Map<String, Object> props = new LinkedHashMap<>();
            if (config.jdbcUrl() != null) {
                props.put("url", resolveSqliteJdbcUrl(EnvPlaceholderResolver.resolveForDatasource(config.id(), config.jdbcUrl())));
            }
            if (config.username() != null) {
                props.put("user", EnvPlaceholderResolver.resolveForDatasource(config.id(), config.username()));
            }
            if (config.password() != null) {
                props.put("password", EnvPlaceholderResolver.resolveForDatasource(config.id(), config.password()));
            }
            if (config.xaProperties() != null) {
                props.putAll(config.xaProperties());
            }
            for (Map.Entry<String, Object> entry : props.entrySet()) {
                applyXaProperty(xa, config.id(), entry.getKey(), entry.getValue());
            }
            return xa;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed configuring XADataSource '"
                    + config.xaDataSourceClassName() + "': " + e.getMessage(), e);
        }
    }

    private static void applyXaProperty(XADataSource xa, String datasourceId, String propName, Object val) {
        if (propName == null || propName.isBlank() || val == null) {
            return;
        }
        String setterName = "set" + Character.toUpperCase(propName.charAt(0)) + propName.substring(1);
        for (Method m : xa.getClass().getMethods()) {
            if (!m.getName().equalsIgnoreCase(setterName) || m.getParameterCount() != 1) {
                continue;
            }
            Class<?> paramType = m.getParameterTypes()[0];
            try {
                if (paramType == String.class) {
                    m.invoke(xa, EnvPlaceholderResolver.resolveForDatasource(datasourceId, String.valueOf(val)));
                    return;
                }
                if (paramType == int.class || paramType == Integer.class) {
                    m.invoke(xa, Integer.parseInt(String.valueOf(val)));
                    return;
                }
                if (paramType == boolean.class || paramType == Boolean.class) {
                    m.invoke(xa, Boolean.parseBoolean(String.valueOf(val).toLowerCase(Locale.ROOT)));
                    return;
                }
            } catch (Exception e) {
                log.debug("Could not set XA property {} on {}: {}", propName, xa.getClass().getName(), e.getMessage());
            }
        }
    }

    public boolean unregister(String datasourceId) {
        Entry removed = entries.remove(datasourceId);
        if (removed != null) {
            removed.pool().close();
            notifyInvalidated(datasourceId);
            log.info("Unregistered datasource '{}'", datasourceId);
            return true;
        }
        return false;
    }

    public Connection getConnection(String datasourceId) throws SQLException {
        return requireEntry(datasourceId).openConnection();
    }

    /**
     * Opens a dedicated (non-pooled) JDBC connection for long-lived interactive SQL sessions
     * so session transactions and open handles do not exhaust the query HikariCP pool.
     * Falls back to the pooled connection for in-memory SQLite URLs.
     */
    public Connection openDirectConnection(String datasourceId) throws SQLException {
        Entry entry = requireEntry(datasourceId);
        DatasourceConfig config = entry.config();
        String resolvedUrl = resolveEmbeddedJdbcUrl(config.id(), config.jdbcUrl());
        boolean isSqlite = resolvedUrl.startsWith("jdbc:sqlite:");
        if (isSqlite && isMemorySqliteUrl(resolvedUrl)) {
            return entry.openConnection();
        }
        if (config.driverClassName() != null && !config.driverClassName().isBlank()) {
            try {
                Class.forName(config.driverClassName().trim());
            } catch (ClassNotFoundException e) {
                throw new SQLException("JDBC driver class not found: " + config.driverClassName(), e);
            }
        }
        String resolvedUser = EnvPlaceholderResolver.resolveForDatasource(config.id(), config.username());
        String resolvedPassword = EnvPlaceholderResolver.resolveForDatasource(config.id(), config.password());
        Properties props = new Properties();
        if (resolvedUser != null && !resolvedUser.isBlank()) {
            props.setProperty("user", resolvedUser);
        }
        if (resolvedPassword != null) {
            props.setProperty("password", resolvedPassword);
        }
        if (isSqlite) {
            props.setProperty("foreign_keys", "true");
            props.setProperty("busy_timeout", "5000");
            if (!config.readOnly()) {
                props.setProperty("journal_mode", "WAL");
            }
        }
        Connection conn = DriverManager.getConnection(resolvedUrl, props);
        try {
            if (isSqlite) {
                try (Statement st = conn.createStatement()) {
                    st.execute(config.readOnly() ? "PRAGMA query_only = ON" : "PRAGMA foreign_keys = ON");
                }
            } else if (config.readOnly()) {
                conn.setReadOnly(true);
            }
            return conn;
        } catch (SQLException e) {
            try {
                conn.close();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    public String getDatabaseProduct(String datasourceId) {
        return requireEntry(datasourceId).databaseProduct();
    }

    public Optional<XAConnection> openXAConnection(String datasourceId) throws SQLException {
        Entry entry = requireEntry(datasourceId);
        if (entry.xaDataSource() == null) {
            return Optional.empty();
        }
        return Optional.of(entry.xaDataSource().getXAConnection());
    }

    public DatasourceConfig getConfig(String datasourceId) {
        return requireEntry(datasourceId).config();
    }

    public boolean exists(String datasourceId) {
        return entries.containsKey(datasourceId);
    }

    public boolean existsIgnoreCase(String datasourceId) {
        if (datasourceId == null) {
            return false;
        }
        return entries.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(datasourceId.trim()));
    }

    public synchronized DatasourceConfig rename(String oldId, String newId) {
        if (oldId == null || oldId.isBlank()) {
            throw new IllegalArgumentException("Source datasource id must not be blank");
        }
        if (newId == null || newId.isBlank()) {
            throw new IllegalArgumentException("New datasource id must not be blank");
        }
        String cleanOld = oldId.trim();
        String cleanNew = newId.trim();
        validateSqlDatasourceId(cleanNew);
        Entry existing = entries.get(cleanOld);
        if (existing == null) {
            throw new IllegalArgumentException("Unknown datasource: " + cleanOld);
        }
        if (cleanOld.equals(cleanNew)) {
            return existing.config();
        }
        if (!cleanOld.equalsIgnoreCase(cleanNew) && existsIgnoreCase(cleanNew)) {
            throw new IllegalArgumentException("SQL datasource already exists: " + cleanNew);
        }
        DatasourceConfig oldCfg = existing.config();
        String resolvedUrl = EnvPlaceholderResolver.resolveForDatasource(cleanOld, oldCfg.jdbcUrl());
        if (resolvedUrl != null && resolvedUrl.startsWith("jdbc:sqlite:") && isMemorySqliteUrl(resolvedUrl)) {
            throw new IllegalArgumentException("In-memory SQLite datasources cannot be renamed without losing data: " + cleanOld);
        }
        DatasourceConfig updated = new DatasourceConfig(
                cleanNew,
                oldCfg.jdbcUrl(),
                oldCfg.username(),
                oldCfg.password(),
                oldCfg.driverClassName(),
                oldCfg.readOnly(),
                oldCfg.maxPoolSize(),
                oldCfg.xaDataSourceClassName(),
                oldCfg.xaProperties(),
                oldCfg.autoIncludeTables(),
                oldCfg.includedTables());
        register(updated);
        unregister(cleanOld);
        return updated;
    }

    public List<DatasourceConfig> listConfigs() {
        return entries.values().stream()
                .map(Entry::config)
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
    }

    public List<DatasourceConfig.Summary> listSummaries() {
        return entries.values().stream()
                .map(e -> new DatasourceConfig.Summary(
                        e.config().id(),
                        e.config().readOnly(),
                        e.databaseProduct(),
                        e.config().effectiveAutoIncludeTables(),
                        e.config().includedTables()))
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
    }

    public void clear() {
        close();
    }

    private Entry requireEntry(String datasourceId) {
        Entry entry = entries.get(datasourceId);
        if (entry == null) {
            throw new IllegalArgumentException("Unknown datasource: " + datasourceId);
        }
        return entry;
    }

    @Override
    public void close() {
        List<String> keys = List.copyOf(entries.keySet());
        for (String key : keys) {
            notifyInvalidated(key);
        }
        for (Entry entry : entries.values()) {
            try {
                entry.pool().close();
            } catch (Exception e) {
                log.warn("Error closing datasource pool {}", entry.config().id(), e);
            }
        }
        entries.clear();
    }
}
