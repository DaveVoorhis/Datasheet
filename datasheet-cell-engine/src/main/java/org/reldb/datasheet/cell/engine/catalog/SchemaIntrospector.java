package org.reldb.datasheet.cell.engine.catalog;

import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.PluginMetadata;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Reflects physical JDBC database schemas via {@link DatabaseMetaData} and merges them
 * with active {@link HookRegistry} bindings to produce unified {@link TableMetadata} objects.
 */
public class SchemaIntrospector {

    private final DatasourceCatalog catalog;
    private final HookRegistry hookRegistry;

    public SchemaIntrospector(DatasourceCatalog catalog, HookRegistry hookRegistry) {
        this.catalog = catalog;
        this.hookRegistry = hookRegistry;
    }

    public List<String> listTables(String datasourceId) throws SQLException {
        List<String> tables = new ArrayList<>();
        try (Connection conn = catalog.getConnection(datasourceId)) {
            DatabaseMetaData meta = conn.getMetaData();
            try (ResultSet rs = meta.getTables(null, null, "%", new String[]{"TABLE", "VIEW"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (name != null && !name.startsWith("sqlite_")) {
                        tables.add(name);
                    }
                }
            }
        }
        return tables;
    }

    public TableMetadata inspectTable(String datasourceId, String tableName) throws SQLException {
        boolean readOnly = catalog.getConfig(datasourceId).readOnly();
        try (Connection conn = catalog.getConnection(datasourceId)) {
            DatabaseMetaData meta = conn.getMetaData();

            String tableType = "TABLE";
            String resolvedTableName = tableName;
            try (ResultSet rs = meta.getTables(null, null, tableName, new String[]{"TABLE", "VIEW"})) {
                if (rs.next()) {
                    resolvedTableName = rs.getString("TABLE_NAME");
                    String type = rs.getString("TABLE_TYPE");
                    if (type != null) {
                        tableType = type;
                    }
                } else {
                    throw new IllegalArgumentException(
                            "Table '" + tableName + "' not found in datasource '" + datasourceId + "'");
                }
            }

            Set<String> primaryKeys = new LinkedHashSet<>();
            try (ResultSet pkRs = meta.getPrimaryKeys(null, null, resolvedTableName)) {
                while (pkRs.next()) {
                    String col = pkRs.getString("COLUMN_NAME");
                    if (col != null) {
                        primaryKeys.add(col);
                    }
                }
            }

            List<ColumnMetadata> columns = new ArrayList<>();
            try (ResultSet colRs = meta.getColumns(null, null, resolvedTableName, "%")) {
                while (colRs.next()) {
                    String colName = colRs.getString("COLUMN_NAME");
                    int sqlType = colRs.getInt("DATA_TYPE");
                    String nativeType = colRs.getString("TYPE_NAME");
                    boolean nullable = colRs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                    int size = colRs.getInt("COLUMN_SIZE");
                    String defaultVal = colRs.getString("COLUMN_DEF");
                    boolean isPk = primaryKeys.stream().anyMatch(pk -> pk.equalsIgnoreCase(colName));
                    boolean editable = !readOnly && !"VIEW".equalsIgnoreCase(tableType) && !isPk;

                    columns.add(new ColumnMetadata(
                            colName,
                            nativeType,
                            mapType(sqlType, nativeType),
                            nullable,
                            isPk,
                            editable,
                            size > 0 ? size : null,
                            defaultVal));
                }
            }

            List<PluginMetadata> plugins = hookRegistry.findForTable(datasourceId, resolvedTableName).stream()
                    .map(h -> new PluginMetadata(
                            h.pluginName(),
                            h.className(),
                            h.gitRepo(),
                            h.gitCommitHash(),
                            h.runtime(),
                            h.columnName()))
                    .toList();

            return new TableMetadata(
                    datasourceId,
                    resolvedTableName,
                    tableType,
                    List.copyOf(primaryKeys),
                    columns,
                    plugins);
        }
    }

    public static DatasheetType mapType(int jdbcType, String nativeType) {
        if (nativeType != null) {
            String upper = nativeType.toUpperCase();
            if (upper.contains("JSON")) return DatasheetType.JSON;
            if (upper.contains("BOOL")) return DatasheetType.BOOLEAN;
            if (upper.contains("INT")) return DatasheetType.INTEGER;
            if (upper.contains("REAL") || upper.contains("DOUBLE") || upper.contains("FLOAT")
                    || upper.contains("DEC") || upper.contains("NUM")) {
                return DatasheetType.DECIMAL;
            }
            if (upper.contains("TEXT") || upper.contains("CLOB")) return DatasheetType.TEXT;
            if (upper.contains("TIMESTAMP") || upper.contains("DATETIME")) return DatasheetType.TIMESTAMP;
            if (upper.contains("DATE")) return DatasheetType.DATE;
        }
        return switch (jdbcType) {
            case Types.CHAR, Types.VARCHAR, Types.NVARCHAR, Types.NCHAR -> DatasheetType.STRING;
            case Types.LONGVARCHAR, Types.CLOB, Types.NCLOB, Types.LONGNVARCHAR -> DatasheetType.TEXT;
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> DatasheetType.INTEGER;
            case Types.FLOAT, Types.REAL, Types.DOUBLE, Types.NUMERIC, Types.DECIMAL -> DatasheetType.DECIMAL;
            case Types.BIT, Types.BOOLEAN -> DatasheetType.BOOLEAN;
            case Types.DATE -> DatasheetType.DATE;
            case Types.TIME, Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> DatasheetType.TIMESTAMP;
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> DatasheetType.BINARY;
            default -> DatasheetType.UNKNOWN;
        };
    }
}
