package org.reldb.datasheet.cell.engine.catalog;

import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Generic, DBMS-agnostic CRUD and parameterized query service over JDBC.
 */
public class JdbcDataService {

    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$-]*");

    private final DatasourceCatalog catalog;
    private final SchemaIntrospector introspector;

    public JdbcDataService(DatasourceCatalog catalog, SchemaIntrospector introspector) {
        this.catalog = catalog;
        this.introspector = introspector;
    }

    public QueryResult listRows(
            String datasourceId,
            String tableName,
            int limit,
            int offset,
            String sortBy,
            String sortDir) throws SQLException {
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(quoteId(meta.tableName()));

        if (sortBy != null && !sortBy.isBlank()) {
            ColumnMetadata col = meta.findColumn(sortBy)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown sort column: " + sortBy));
            String direction = "DESC".equalsIgnoreCase(sortDir) ? "DESC" : "ASC";
            sql.append(" ORDER BY ").append(quoteId(col.name())).append(' ').append(direction);
        }

        int boundedLimit = Math.max(1, Math.min(limit, 1000));
        int boundedOffset = Math.max(0, offset);
        sql.append(" LIMIT ? OFFSET ?");

        return executeQuery(datasourceId, sql.toString(), boundedLimit, boundedOffset);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(
            String datasourceId,
            String tableName,
            String primaryKeyValue) throws SQLException {
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        String pkCol = requireSinglePrimaryKey(meta);
        Object typedPk = coerceValue(meta.findColumn(pkCol).orElse(null), primaryKeyValue);

        String sql = "SELECT * FROM " + quoteId(meta.tableName())
                + " WHERE " + quoteId(pkCol) + " = ?";
        QueryResult result = executeQuery(datasourceId, sql, typedPk);
        return result.firstRow();
    }

    public Map<String, Object> insertRow(
            String datasourceId,
            String tableName,
            Map<String, Object> values) throws SQLException {
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("Insert payload must contain at least one column");
        }

        List<String> colNames = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            ColumnMetadata col = meta.findColumn(entry.getKey())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + entry.getKey()));
            colNames.add(quoteId(col.name()));
            params.add(coerceValue(col, entry.getValue()));
        }

        String placeholders = String.join(", ", colNames.stream().map(c -> "?").toList());
        String sql = "INSERT INTO " + quoteId(meta.tableName())
                + " (" + String.join(", ", colNames) + ") VALUES (" + placeholders + ")";

        try (Connection conn = catalog.getConnection(datasourceId);
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bindParameters(ps, params);
            ps.executeUpdate();
            Map<String, Object> inserted = new LinkedHashMap<>(values);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next() && meta.primaryKeyColumns().size() == 1) {
                    String pkCol = meta.primaryKeyColumns().get(0);
                    if (!inserted.containsKey(pkCol)) {
                        inserted.put(pkCol, keys.getObject(1));
                    }
                }
            } catch (SQLException ignored) {
                // Some JDBC drivers do not support getGeneratedKeys on non-auto-increment PKs
            }
            return inserted;
        }
    }

    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKeyValue,
            Map<String, Object> updates) throws SQLException {
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        String pkCol = requireSinglePrimaryKey(meta);
        if (updates == null || updates.isEmpty()) {
            return 0;
        }

        List<String> assignments = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        for (Map.Entry<String, Object> entry : updates.entrySet()) {
            ColumnMetadata col = meta.findColumn(entry.getKey())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + entry.getKey()));
            assignments.add(quoteId(col.name()) + " = ?");
            params.add(coerceValue(col, entry.getValue()));
        }
        params.add(coerceValue(meta.findColumn(pkCol).orElse(null), primaryKeyValue));

        String sql = "UPDATE " + quoteId(meta.tableName())
                + " SET " + String.join(", ", assignments)
                + " WHERE " + quoteId(pkCol) + " = ?";

        try (Connection conn = catalog.getConnection(datasourceId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParameters(ps, params);
            return ps.executeUpdate();
        }
    }

    public int deleteRow(
            String datasourceId,
            String tableName,
            String primaryKeyValue) throws SQLException {
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        String pkCol = requireSinglePrimaryKey(meta);
        Object typedPk = coerceValue(meta.findColumn(pkCol).orElse(null), primaryKeyValue);

        String sql = "DELETE FROM " + quoteId(meta.tableName())
                + " WHERE " + quoteId(pkCol) + " = ?";
        try (Connection conn = catalog.getConnection(datasourceId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, typedPk);
            return ps.executeUpdate();
        }
    }

    public QueryResult executeQuery(String datasourceId, String sql, Object... params) throws SQLException {
        try (Connection conn = catalog.getConnection(datasourceId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (params != null) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
            }
            try (ResultSet rs = ps.executeQuery()) {
                return toQueryResult(rs);
            }
        }
    }

    public int executeUpdate(String datasourceId, String sql, Object... params) throws SQLException {
        try (Connection conn = catalog.getConnection(datasourceId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (params != null) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
            }
            return ps.executeUpdate();
        }
    }

    private static QueryResult toQueryResult(ResultSet rs) throws SQLException {
        ResultSetMetaData rsMeta = rs.getMetaData();
        int colCount = rsMeta.getColumnCount();
        List<String> columns = new ArrayList<>(colCount);
        for (int i = 1; i <= colCount; i++) {
            columns.add(rsMeta.getColumnLabel(i));
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>(colCount);
            for (int i = 1; i <= colCount; i++) {
                row.put(columns.get(i - 1), rs.getObject(i));
            }
            rows.add(row);
        }
        return new QueryResult(columns, rows);
    }

    private static void bindParameters(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    private static String requireSinglePrimaryKey(TableMetadata meta) {
        if (meta.primaryKeyColumns().isEmpty()) {
            throw new IllegalArgumentException(
                    "Table '" + meta.tableName() + "' has no primary key; row-level addressing requires a primary key");
        }
        return meta.primaryKeyColumns().get(0);
    }

    private static Object coerceValue(ColumnMetadata col, Object value) {
        if (value == null || col == null) {
            return value;
        }
        if (value instanceof String s) {
            if (col.datasheetType() == DatasheetType.INTEGER) {
                try {
                    return Long.parseLong(s.trim());
                } catch (NumberFormatException ignored) {
                    return value;
                }
            }
            if (col.datasheetType() == DatasheetType.DECIMAL) {
                try {
                    return Double.parseDouble(s.trim());
                } catch (NumberFormatException ignored) {
                    return value;
                }
            }
        }
        return value;
    }

    static String quoteId(String identifier) {
        if (identifier == null || !SAFE_IDENTIFIER.matcher(identifier).matches()) {
            throw new IllegalArgumentException("Invalid SQL identifier: " + identifier);
        }
        return "\"" + identifier + "\"";
    }
}
