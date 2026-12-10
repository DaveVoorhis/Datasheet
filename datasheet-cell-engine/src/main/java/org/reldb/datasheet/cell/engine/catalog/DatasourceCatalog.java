package org.reldb.datasheet.cell.engine.catalog;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.config.EnvPlaceholderResolver;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages the Cell's registry of JDBC/ODBC-backed {@link HikariDataSource} connection pools.
 */
@Slf4j
public class DatasourceCatalog implements AutoCloseable {

    private record Entry(DatasourceConfig config, HikariDataSource pool, String databaseProduct) {
        Connection openConnection() throws SQLException {
            return pool.getConnection();
        }
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public void register(DatasourceConfig config) {
        Objects.requireNonNull(config, "config must not be null");
        if (config.id() == null || config.id().isBlank()) {
            throw new IllegalArgumentException("Datasource id must not be blank");
        }
        HikariDataSource pool = createPool(config, "ds-pool-" + config.id());
        String product;
        try (Connection conn = pool.getConnection()) {
            product = conn.getMetaData().getDatabaseProductName();
        } catch (SQLException e) {
            pool.close();
            throw new IllegalStateException("Failed to verify JDBC connection for datasource " + config.id(), e);
        }

        Entry previous = entries.put(config.id(), new Entry(config, pool, product));
        if (previous != null) {
            previous.pool().close();
        }
        log.info("Registered datasource '{}' ({})", config.id(), product);
    }

    public Map<String, Object> testConnection(DatasourceConfig config) {
        Objects.requireNonNull(config, "config must not be null");
        String poolName = "ds-test-" + (config.id() == null || config.id().isBlank() ? "probe" : config.id());
        try (HikariDataSource pool = createPool(config, poolName);
             Connection conn = pool.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            String product = meta.getDatabaseProductName();
            String version = meta.getDatabaseProductVersion();
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = meta.getTables(conn.getCatalog(), null, "%", new String[]{"TABLE", "VIEW"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (name != null && !name.startsWith("sqlite_")) {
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

    private static HikariDataSource createPool(DatasourceConfig config, String poolName) {
        if (config.jdbcUrl() == null || config.jdbcUrl().isBlank()) {
            throw new IllegalArgumentException("Datasource jdbcUrl must not be blank");
        }
        String resolvedUrl = EnvPlaceholderResolver.resolve(config.jdbcUrl());
        String resolvedUser = EnvPlaceholderResolver.resolve(config.username());
        String resolvedPassword = EnvPlaceholderResolver.resolve(config.password());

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
        hikari.setMaximumPoolSize(config.maxPoolSize() != null && config.maxPoolSize() > 0
                ? config.maxPoolSize()
                : (isSqlite ? 1 : 10));
        if (config.readOnly()) {
            if (isSqlite) {
                hikari.setConnectionInitSql("PRAGMA query_only = ON");
            } else {
                hikari.setReadOnly(true);
            }
        }
        return new HikariDataSource(hikari);
    }

    public boolean unregister(String datasourceId) {
        Entry removed = entries.remove(datasourceId);
        if (removed != null) {
            removed.pool().close();
            log.info("Unregistered datasource '{}'", datasourceId);
            return true;
        }
        return false;
    }

    public Connection getConnection(String datasourceId) throws SQLException {
        return requireEntry(datasourceId).openConnection();
    }

    public DatasourceConfig getConfig(String datasourceId) {
        return requireEntry(datasourceId).config();
    }

    public boolean exists(String datasourceId) {
        return entries.containsKey(datasourceId);
    }

    public List<DatasourceConfig> listConfigs() {
        return entries.values().stream()
                .map(Entry::config)
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
    }

    public List<DatasourceConfig.Summary> listSummaries() {
        return entries.values().stream()
                .map(e -> new DatasourceConfig.Summary(e.config().id(), e.config().readOnly(), e.databaseProduct()))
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
