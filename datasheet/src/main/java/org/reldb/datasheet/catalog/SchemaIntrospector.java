package org.reldb.datasheet.catalog;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.PluginMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reflects physical JDBC database schemas via {@link DatabaseMetaData} and merges them
 * with active {@link HookRegistry} bindings to produce unified {@link TableMetadata} objects.
 */
@RequiredArgsConstructor
public class SchemaIntrospector {

    private final DatasourceCatalog catalog;
    private final HookRegistry hookRegistry;

    public List<String> discoverAllTables(String datasourceId) throws SQLException {
        return new ArrayList<>(discoverAllTablesWithTypes(datasourceId).keySet());
    }

    public Map<String, String> discoverAllTablesWithTypes(String datasourceId) throws SQLException {
        Map<String, String> tables = new LinkedHashMap<>();
        try (Connection conn = catalog.getConnection(datasourceId)) {
            DatabaseMetaData meta = conn.getMetaData();
            String catalogName = conn.getCatalog();
            try (ResultSet rs = meta.getTables(catalogName, null, "%", new String[]{"TABLE", "VIEW"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    String schema = rs.getString("TABLE_SCHEM");
                    String type = rs.getString("TABLE_TYPE");
                    if (DatasourceCatalog.isUserSchema(schema) && DatasourceCatalog.isUserTable(name)) {
                        tables.put(name, normalizeTableType(type));
                    }
                }
            }
            if (tables.isEmpty() && catalogName != null) {
                try (ResultSet rs = meta.getTables(null, null, "%", new String[]{"TABLE", "VIEW"})) {
                    while (rs.next()) {
                        String name = rs.getString("TABLE_NAME");
                        String schema = rs.getString("TABLE_SCHEM");
                        String type = rs.getString("TABLE_TYPE");
                        if (DatasourceCatalog.isUserSchema(schema) && DatasourceCatalog.isUserTable(name)) {
                            tables.put(name, normalizeTableType(type));
                        }
                    }
                }
            }
        }
        return tables;
    }

    public boolean canModifyDatabaseObjects(String datasourceId) {
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        if (cfg.readOnly()) {
            return false;
        }
        try (Connection conn = catalog.getConnection(datasourceId)) {
            return !conn.isReadOnly();
        } catch (SQLException ignored) {
            return false;
        }
    }

    private static String normalizeTableType(String rawType) {
        if (rawType == null || rawType.isBlank()) {
            return "TABLE";
        }
        String upper = rawType.trim().toUpperCase(Locale.ROOT);
        if (upper.contains("VIEW")) {
            return "VIEW";
        }
        return "TABLE";
    }

    public List<String> listTables(String datasourceId) throws SQLException {
        List<String> allTables = discoverAllTables(datasourceId);
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        if (cfg.effectiveAutoIncludeTables()) {
            return allTables;
        }
        if (cfg.includedTables().isEmpty()) {
            return List.of();
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (String inc : cfg.includedTables()) {
            allowed.add(inc.toLowerCase(Locale.ROOT));
        }
        return allTables.stream()
                .filter(t -> allowed.contains(t.toLowerCase(Locale.ROOT)))
                .toList();
    }

    public TableMetadata inspectTable(String datasourceId, String tableName) throws SQLException {
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        boolean readOnly = cfg.readOnly();
        try (Connection conn = catalog.getConnection(datasourceId)) {
            DatabaseMetaData meta = conn.getMetaData();
            String escapedTable = escapeLikePattern(meta, tableName);

            String tableType = "TABLE";
            String resolvedTableName = null;
            try (ResultSet rs = meta.getTables(null, null, escapedTable, new String[]{"TABLE", "VIEW"})) {
                while (rs.next()) {
                    String candidate = rs.getString("TABLE_NAME");
                    if (candidate != null && candidate.equalsIgnoreCase(tableName)) {
                        resolvedTableName = candidate;
                        String type = rs.getString("TABLE_TYPE");
                        if (type != null) {
                            tableType = type;
                        }
                        break;
                    }
                }
            }
            if (resolvedTableName == null) {
                throw new IllegalArgumentException(
                        "Table '" + tableName + "' not found in datasource '" + datasourceId + "'");
            }
            if (!cfg.isTableIncluded(resolvedTableName)) {
                throw new IllegalArgumentException(
                        "Table '" + resolvedTableName + "' is not included in datasource '" + datasourceId + "'");
            }

            List<Map.Entry<Integer, String>> pkRows = new ArrayList<>();
            try (ResultSet pkRs = meta.getPrimaryKeys(null, null, resolvedTableName)) {
                while (pkRs.next()) {
                    String col = pkRs.getString("COLUMN_NAME");
                    int keySeq = pkRs.getInt("KEY_SEQ");
                    if (col != null) {
                        pkRows.add(Map.entry(keySeq, col));
                    }
                }
            }
            pkRows.sort(Comparator.comparingInt(Map.Entry::getKey));
            Set<String> primaryKeys = new LinkedHashSet<>();
            for (Map.Entry<Integer, String> pkRow : pkRows) {
                primaryKeys.add(pkRow.getValue());
            }

            List<ColumnMetadata> columns = new ArrayList<>();
            String escapedResolved = escapeLikePattern(meta, resolvedTableName);
            try (ResultSet colRs = meta.getColumns(null, null, escapedResolved, "%")) {
                while (colRs.next()) {
                    String rsTable = colRs.getString("TABLE_NAME");
                    if (rsTable != null && !rsTable.equalsIgnoreCase(resolvedTableName)) {
                        continue;
                    }
                    String colName = colRs.getString("COLUMN_NAME");
                    int sqlType = colRs.getInt("DATA_TYPE");
                    String nativeType = colRs.getString("TYPE_NAME");
                    boolean nullable = colRs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                    int size = colRs.getInt("COLUMN_SIZE");
                    String defaultVal = colRs.getString("COLUMN_DEF");
                    String isAutoIncStr = safeGetIsAutoIncrement(colRs);
                    boolean isPk = primaryKeys.stream().anyMatch(pk -> pk.equalsIgnoreCase(colName));
                    DatasheetType mappedType = mapType(sqlType, nativeType);
                    boolean autoGenerated = "YES".equalsIgnoreCase(isAutoIncStr)
                            || (isPk && primaryKeys.size() == 1 && mappedType == DatasheetType.UUID
                                && isUuidGeneratorDefault(defaultVal));
                    boolean editable = !readOnly && !"VIEW".equalsIgnoreCase(tableType) && !isPk;

                    columns.add(new ColumnMetadata(
                            colName,
                            nativeType,
                            mappedType,
                            nullable,
                            isPk,
                            editable,
                            size > 0 ? size : null,
                            defaultVal,
                            null,
                            autoGenerated));
                }
            }

            List<ForeignKeyMetadata> foreignKeys = introspectForeignKeys(conn, meta, resolvedTableName);

            List<PluginMetadata> plugins = hookRegistry.findForTable(datasourceId, resolvedTableName).stream()
                    .map(h -> new PluginMetadata(
                            h.pluginName(),
                            h.className(),
                            h.gitRepo(),
                            h.gitCommitHash(),
                            h.runtime(),
                            h.columnName()))
                    .toList();

            boolean canAddColumns = canAlterTable(conn, meta, resolvedTableName, tableType, readOnly);

            return new TableMetadata(
                    datasourceId,
                    resolvedTableName,
                    tableType,
                    List.copyOf(primaryKeys),
                    columns,
                    plugins,
                    canAddColumns,
                    foreignKeys,
                    List.of());
        }
    }

    private List<ForeignKeyMetadata> introspectForeignKeys(
            Connection conn,
            DatabaseMetaData meta,
            String resolvedTableName) throws SQLException {
        List<ImportedFkRow> rows = readImportedKeyRows(meta, conn.getCatalog(), resolvedTableName);
        if (rows.isEmpty() && conn.getCatalog() != null) {
            rows = readImportedKeyRows(meta, null, resolvedTableName);
        }
        if (rows.isEmpty()) {
            return List.of();
        }

        // Group rows into composite or single FKs.
        // SQLite may leave FK_NAME null/blank or repeat generic prefixes, while KEY_SEQ restarts at 1 per constraint.
        Map<String, FkAccumulator> grouped = new LinkedHashMap<>();
        FkAccumulator currentUnnamed = null;
        int anonCounter = 0;

        for (ImportedFkRow row : rows) {
            String rawName = (row.fkName() == null || row.fkName().isBlank()) ? null : row.fkName().trim();
            if (rawName != null) {
                FkAccumulator acc = grouped.get(rawName);
                if (acc != null && row.keySeq() > acc.lastKeySeq && row.pkTable().equalsIgnoreCase(acc.pkTable)) {
                    acc.add(row);
                    continue;
                }
                String uniqueKey = acc == null ? rawName : rawName + "#" + (++anonCounter);
                FkAccumulator created = new FkAccumulator(rawName, row.pkTable(), row.onDelete(), row.onUpdate());
                created.add(row);
                grouped.put(uniqueKey, created);
                currentUnnamed = created;
            } else {
                boolean continuesCurrent = currentUnnamed != null
                        && currentUnnamed.explicitName == null
                        && row.keySeq() > currentUnnamed.lastKeySeq
                        && row.pkTable().equalsIgnoreCase(currentUnnamed.pkTable);
                if (continuesCurrent) {
                    currentUnnamed.add(row);
                } else {
                    String synthKey = "__anon_" + (++anonCounter);
                    FkAccumulator created = new FkAccumulator(null, row.pkTable(), row.onDelete(), row.onUpdate());
                    created.add(row);
                    grouped.put(synthKey, created);
                    currentUnnamed = created;
                }
            }
        }

        List<ForeignKeyMetadata> out = new ArrayList<>();
        Set<String> usedNames = new LinkedHashSet<>();
        for (FkAccumulator acc : grouped.values()) {
            String name = acc.explicitName;
            if (name == null || name.isBlank()) {
                name = "fk_" + resolvedTableName + "_" + String.join("_", acc.fkCols);
            }
            String candidate = name;
            int suffix = 2;
            while (!usedNames.add(candidate.toLowerCase(Locale.ROOT))) {
                candidate = name + "_" + (suffix++);
            }
            out.add(new ForeignKeyMetadata(
                    candidate,
                    acc.fkCols,
                    acc.pkTable,
                    acc.pkCols,
                    acc.onDelete,
                    acc.onUpdate));
        }
        return out;
    }

    private static List<ImportedFkRow> readImportedKeyRows(
            DatabaseMetaData meta,
            String catalogName,
            String resolvedTableName) {
        List<ImportedFkRow> rows = new ArrayList<>();
        try (ResultSet fkRs = meta.getImportedKeys(catalogName, null, resolvedTableName)) {
            while (fkRs.next()) {
                String pkTable = fkRs.getString("PKTABLE_NAME");
                String pkCol = fkRs.getString("PKCOLUMN_NAME");
                String fkCol = fkRs.getString("FKCOLUMN_NAME");
                if (pkTable == null || pkCol == null || fkCol == null) {
                    continue;
                }
                int keySeq = fkRs.getInt("KEY_SEQ");
                short updateRule = fkRs.getShort("UPDATE_RULE");
                short deleteRule = fkRs.getShort("DELETE_RULE");
                String fkName = fkRs.getString("FK_NAME");
                rows.add(new ImportedFkRow(
                        fkName,
                        fkCol,
                        pkTable,
                        pkCol,
                        keySeq,
                        mapReferentialRule(deleteRule),
                        mapReferentialRule(updateRule)));
            }
        } catch (SQLException ignored) {
            // Driver may not support imported keys on views or custom catalog
        }
        return rows;
    }

    private static String mapReferentialRule(short rule) {
        return switch (rule) {
            case DatabaseMetaData.importedKeyCascade -> "CASCADE";
            case DatabaseMetaData.importedKeySetNull -> "SET NULL";
            case DatabaseMetaData.importedKeyRestrict -> "RESTRICT";
            case DatabaseMetaData.importedKeySetDefault -> "SET DEFAULT";
            default -> "NO ACTION";
        };
    }

    private record ImportedFkRow(
            String fkName,
            String fkCol,
            String pkTable,
            String pkCol,
            int keySeq,
            String onDelete,
            String onUpdate) {
    }

    private static final class FkAccumulator {
        final String explicitName;
        final String pkTable;
        final String onDelete;
        final String onUpdate;
        final List<String> fkCols = new ArrayList<>();
        final List<String> pkCols = new ArrayList<>();
        int lastKeySeq = 0;

        FkAccumulator(String explicitName, String pkTable, String onDelete, String onUpdate) {
            this.explicitName = explicitName;
            this.pkTable = pkTable;
            this.onDelete = onDelete;
            this.onUpdate = onUpdate;
        }

        void add(ImportedFkRow row) {
            fkCols.add(row.fkCol());
            pkCols.add(row.pkCol());
            lastKeySeq = row.keySeq();
        }
    }

    /**
     * Determines whether the current JDBC connection can run {@code ALTER TABLE ... ADD COLUMN}
     * against the specified table.
     */
    static boolean canAlterTable(
            Connection conn,
            DatabaseMetaData meta,
            String resolvedTableName,
            String tableType,
            boolean readOnly) {
        if (readOnly || "VIEW".equalsIgnoreCase(tableType)) {
            return false;
        }
        try {
            if (conn.isReadOnly()) {
                return false;
            }
            String product = meta.getDatabaseProductName();
            String lowerProduct = product == null ? "" : product.toLowerCase(Locale.ROOT);

            // PostgreSQL grants ALTER TABLE to the table owner (or role members) and superusers.
            if (lowerProduct.contains("postgresql")) {
                Boolean pgCanAlter = checkPostgresAlterPrivilege(conn, resolvedTableName);
                if (pgCanAlter != null) {
                    return pgCanAlter;
                }
            }

            // Standard JDBC privilege introspection (MySQL/MariaDB, Oracle, SQL Server, H2, etc.).
            // Embedded engines like SQLite have no GRANT table and return 0 rows, so only enforce
            // explicit privilege rows when the driver reports them.
            String currentUser = meta.getUserName();
            boolean sawAnyPrivilegeRow = false;
            try (ResultSet privRs = meta.getTablePrivileges(null, null, resolvedTableName)) {
                while (privRs.next()) {
                    sawAnyPrivilegeRow = true;
                    String grantee = privRs.getString("GRANTEE");
                    String privilege = privRs.getString("PRIVILEGE");
                    if (isAlterPrivilege(privilege) && granteeMatchesUser(grantee, currentUser)) {
                        return true;
                    }
                }
            } catch (SQLException ignored) {
                // Some JDBC drivers do not implement getTablePrivileges; fall back to readOnly check.
                return true;
            }
            return !sawAnyPrivilegeRow;
        } catch (SQLException ignored) {
            return false;
        }
    }

    private static Boolean checkPostgresAlterPrivilege(Connection conn, String tableName) {
        String sql = """
                SELECT pg_has_role(current_user, c.relowner, 'MEMBER')
                    OR COALESCE((SELECT rolsuper FROM pg_roles WHERE rolname = current_user), false)
                FROM pg_class c
                WHERE c.relname = ? AND pg_table_is_visible(c.oid)
                """;
        try (var ps = conn.prepareStatement(sql)) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getBoolean(1);
                }
            }
        } catch (SQLException ignored) {
            // Fall through to standard JDBC privilege introspection
        }
        return null;
    }

    static boolean isAlterPrivilege(String privilege) {
        if (privilege == null) {
            return false;
        }
        String upper = privilege.trim().toUpperCase(Locale.ROOT);
        return "ALTER".equals(upper)
                || "ALL".equals(upper)
                || "ALL PRIVILEGES".equals(upper)
                || "CONTROL".equals(upper)
                || "OWNERSHIP".equals(upper);
    }

    static boolean granteeMatchesUser(String grantee, String currentUser) {
        if (grantee == null || grantee.isBlank()) {
            return true;
        }
        String cleanGrantee = grantee.trim().replace("'", "").replace("\"", "");
        if ("PUBLIC".equalsIgnoreCase(cleanGrantee) || "*".equals(cleanGrantee)) {
            return true;
        }
        if (currentUser == null || currentUser.isBlank()) {
            return true;
        }
        String cleanUser = currentUser.trim().replace("'", "").replace("\"", "");
        if (cleanGrantee.equalsIgnoreCase(cleanUser)) {
            return true;
        }
        // Handle MySQL/MariaDB user@host format (e.g. 'alice'@'%' vs alice@localhost)
        String granteeBase = cleanGrantee.contains("@")
                ? cleanGrantee.substring(0, cleanGrantee.indexOf('@'))
                : cleanGrantee;
        String userBase = cleanUser.contains("@")
                ? cleanUser.substring(0, cleanUser.indexOf('@'))
                : cleanUser;
        return granteeBase.equalsIgnoreCase(userBase);
    }

    private static String safeGetIsAutoIncrement(ResultSet rs) {
        try {
            return rs.getString("IS_AUTOINCREMENT");
        } catch (SQLException ignored) {
            return null;
        }
    }

    private static boolean isUuidGeneratorDefault(String defaultVal) {
        if (defaultVal == null || defaultVal.isBlank()) {
            return false;
        }
        String lower = defaultVal.toLowerCase(Locale.ROOT);
        return lower.contains("gen_random_uuid")
                || lower.contains("uuid_generate_v")
                || lower.contains("random_uuid")
                || lower.contains("randomblob")
                || lower.contains("newid(")
                || lower.contains("newsequentialid(")
                || lower.contains("sys_guid(")
                || lower.contains("uuid(");
    }

    private static String escapeLikePattern(DatabaseMetaData meta, String raw) {
        if (raw == null) {
            return null;
        }
        String esc;
        try {
            esc = meta.getSearchStringEscape();
        } catch (SQLException e) {
            esc = null;
        }
        if (esc == null || esc.isEmpty()) {
            return raw;
        }
        return raw.replace(esc, esc + esc)
                .replace("%", esc + "%")
                .replace("_", esc + "_");
    }

    public static DatasheetType mapType(int jdbcType, String nativeType) {
        if (nativeType != null) {
            String upper = nativeType.toUpperCase(Locale.ROOT);
            if (upper.contains("UUID") || upper.contains("UNIQUEIDENTIFIER")) return DatasheetType.UUID;
            if (upper.contains("JSON")) return DatasheetType.JSON;
            if (upper.contains("INTERVAL") || upper.contains("ENUM")) return DatasheetType.STRING;
            if (upper.contains("POINT") || upper.contains("GEOMETRY") || upper.contains("GEOGRAPHY")) return DatasheetType.STRING;
            if (upper.contains("BOOL")) return DatasheetType.BOOLEAN;
            if (upper.contains("INT")) return DatasheetType.INTEGER;
            if (upper.contains("REAL") || upper.contains("DOUBLE") || upper.contains("FLOAT")
                    || upper.contains("DEC") || upper.contains("NUM")) {
                return DatasheetType.DECIMAL;
            }
            if (upper.contains("BLOB") || upper.contains("BYTEA") || upper.contains("BINARY")
                    || upper.contains("IMAGE") || upper.equals("RAW")
                    || upper.startsWith("RAW(") || upper.equals("LONG RAW")) {
                return DatasheetType.BINARY;
            }
            if (upper.contains("TEXT") || upper.contains("CLOB")
                    || upper.contains("CHARACTER LARGE OBJECT")
                    || upper.contains("LONGVARCHAR") || upper.contains("LONGNVARCHAR")) {
                return DatasheetType.TEXT;
            }
            if (upper.contains("TIMESTAMP") || upper.contains("DATETIME")) return DatasheetType.TIMESTAMP;
            if (upper.contains("DATE")) return DatasheetType.DATE;
            if (upper.contains("CHAR") || upper.equals("STRING")) {
                return DatasheetType.STRING;
            }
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
