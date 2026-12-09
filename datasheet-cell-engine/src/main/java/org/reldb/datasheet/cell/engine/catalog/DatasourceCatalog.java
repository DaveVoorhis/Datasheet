package org.reldb.datasheet.cell.engine.catalog;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages the Cell's registry of JDBC/ODBC-backed {@link HikariDataSource} connection pools.
 */
public class DatasourceCatalog implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DatasourceCatalog.class);

    private record Entry(DatasourceConfig config, HikariDataSource pool, String databaseProduct) {
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public void register(DatasourceConfig config) {
        Objects.requireNonNull(config, "config must not be null");
        if (config.id() == null || config.id().isBlank()) {
            throw new IllegalArgumentException("Datasource id must not be blank");
        }
        if (config.jdbcUrl() == null || config.jdbcUrl().isBlank()) {
            throw new IllegalArgumentException("Datasource jdbcUrl must not be blank");
        }

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("ds-pool-" + config.id());
        hikari.setJdbcUrl(config.jdbcUrl());
        if (config.username() != null && !config.username().isBlank()) {
            hikari.setUsername(config.username());
        }
        if (config.password() != null) {
            hikari.setPassword(config.password());
        }
        if (config.driverClassName() != null && !config.driverClassName().isBlank()) {
            hikari.setDriverClassName(config.driverClassName());
        }
        hikari.setMaximumPoolSize(config.maxPoolSize() != null && config.maxPoolSize() > 0
                ? config.maxPoolSize()
                : (config.jdbcUrl().startsWith("jdbc:sqlite:") ? 1 : 10));
        hikari.setReadOnly(config.readOnly());

        HikariDataSource pool = new HikariDataSource(hikari);
        String product = "Unknown";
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
        Entry entry = requireEntry(datasourceId);
        return entry.pool().getConnection();
    }

    public DatasourceConfig getConfig(String datasourceId) {
        return requireEntry(datasourceId).config();
    }

    public boolean exists(String datasourceId) {
        return entries.containsKey(datasourceId);
    }

    public List<DatasourceConfig.Summary> listSummaries() {
        return entries.values().stream()
                .map(e -> new DatasourceConfig.Summary(e.config().id(), e.config().readOnly(), e.databaseProduct()))
                .sorted((a, b) -> a.id().compareToIgnoreCase(b.id()))
                .toList();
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
