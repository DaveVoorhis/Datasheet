package org.reldb.datasheet.catalog;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.catalog.ProcedureExecutionResult.ResultSetPayload;
import org.reldb.datasheet.catalog.StoredProcedureMetadata.ProcedureParameter;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.migrator.DbmsDialect;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.util.SqlReadOnlyGuard;

import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Introspects, previews, executes, and (via {@link LiquibaseMigrationService}) manages
 * physical SQL database views, stored procedures, and user-defined SQL functions.
 */
@RequiredArgsConstructor
public class SqlObjectService {

    private final DatasourceCatalog catalog;
    private final SchemaIntrospector introspector;
    @Setter
    private volatile LiquibaseMigrationService migrationService;

    // ==================== SQL Views ====================

    public List<SqlViewMetadata> listViews(String datasourceId) throws SQLException {
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        Map<String, String> allTypes = introspector.discoverAllTablesWithTypes(datasourceId);
        List<SqlViewMetadata> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : allTypes.entrySet()) {
            if (!"VIEW".equalsIgnoreCase(entry.getValue())) {
                continue;
            }
            String viewName = entry.getKey();
            if (cfg.isTableIncluded(viewName)) {
                out.add(getView(datasourceId, viewName));
            }
        }
        out.sort(Comparator.comparing(SqlViewMetadata::viewName, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    public SqlViewMetadata getView(String datasourceId, String viewName) throws SQLException {
        if (viewName == null || viewName.isBlank()) {
            throw new IllegalArgumentException("viewName must not be blank");
        }
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        Map<String, String> allTypes = introspector.discoverAllTablesWithTypes(datasourceId);
        String resolved = null;
        String resolvedType = null;
        for (Map.Entry<String, String> e : allTypes.entrySet()) {
            if (e.getKey().equalsIgnoreCase(viewName.trim())) {
                resolved = e.getKey();
                resolvedType = e.getValue();
                break;
            }
        }
        if (resolved == null || !"VIEW".equalsIgnoreCase(resolvedType)) {
            throw new IllegalArgumentException(
                    "SQL view '" + viewName + "' not found in datasource '" + datasourceId + "'");
        }
        if (!cfg.isTableIncluded(resolved)) {
            throw new IllegalArgumentException(
                    "SQL view '" + resolved + "' is not included in datasource '" + datasourceId + "'");
        }
        String rawDdl = fetchViewRawDdl(datasourceId, resolved);
        String selectSql = extractSelectFromViewDdl(rawDdl);
        TableMetadata meta = introspector.inspectTable(datasourceId, resolved);
        boolean editable = !cfg.readOnly() && introspector.canModifyDatabaseObjects(datasourceId);
        return new SqlViewMetadata(datasourceId, resolved, rawDdl, selectSql, meta.columns(), editable);
    }

    public QueryResult previewView(String datasourceId, String selectSql, int maxRows) throws SQLException {
        String cleanSql = stripTrailingSemicolons(selectSql);
        SqlReadOnlyGuard.assertReadOnly(cleanSql, "SQL view preview must be a read-only SELECT/WITH query");
        int limit = Math.clamp(maxRows <= 0 ? 100 : maxRows, 1, 1000);
        try (Connection conn = catalog.getConnection(datasourceId);
             Statement st = conn.createStatement()) {
            try {
                st.setMaxRows(limit);
            } catch (SQLException ignored) {
            }
            try (ResultSet rs = st.executeQuery(cleanSql)) {
                return readQueryResult(rs, limit);
            }
        }
    }

    public SqlViewMetadata createView(
            String datasourceId,
            String viewName,
            String selectSql,
            boolean replaceIfExists) throws SQLException {
        requireMigrationService();
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        if (cfg.readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        String cleanName = viewName == null ? "" : viewName.trim();
        String existingViewName = null;
        String existingSelectSql = null;
        if (replaceIfExists) {
            Map<String, String> allTypes = introspector.discoverAllTablesWithTypes(datasourceId);
            for (Map.Entry<String, String> e : allTypes.entrySet()) {
                if (e.getKey().equalsIgnoreCase(cleanName) && "VIEW".equalsIgnoreCase(e.getValue())) {
                    existingViewName = e.getKey();
                    existingSelectSql = extractSelectFromViewDdl(fetchViewRawDdl(datasourceId, existingViewName));
                    break;
                }
            }
        }
        if (existingViewName != null) {
            migrationService.replaceView(datasourceId, existingViewName, selectSql, existingSelectSql);
        } else {
            migrationService.createView(datasourceId, cleanName, selectSql, replaceIfExists);
        }
        if (!cfg.effectiveAutoIncludeTables()) {
            List<String> next = new ArrayList<>(cfg.includedTables());
            if (next.stream().noneMatch(t -> t.equalsIgnoreCase(cleanName))) {
                next.add(cleanName);
                catalog.register(cfg.withTableSelection(false, next));
            }
        }
        return getView(datasourceId, cleanName);
    }

    public SqlViewMetadata updateView(String datasourceId, String viewName, String selectSql) throws SQLException {
        requireMigrationService();
        SqlViewMetadata existing = getView(datasourceId, viewName);
        if (!existing.editable()) {
            throw new SecurityException("SQL view '" + existing.viewName() + "' cannot be edited on datasource '" + datasourceId + "'");
        }
        migrationService.replaceView(datasourceId, existing.viewName(), selectSql, existing.selectSql());
        return getView(datasourceId, existing.viewName());
    }

    public void dropView(String datasourceId, String viewName) throws SQLException {
        requireMigrationService();
        SqlViewMetadata existing = getView(datasourceId, viewName);
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        if (cfg.readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        migrationService.dropView(datasourceId, existing.viewName(), existing.selectSql());
        if (!cfg.effectiveAutoIncludeTables()) {
            List<String> next = cfg.includedTables().stream()
                    .filter(t -> !t.equalsIgnoreCase(existing.viewName()))
                    .toList();
            catalog.register(cfg.withTableSelection(false, next));
        }
    }

    /**
     * Extracts the underlying SELECT/WITH query body from a dialect {@code CREATE VIEW ... AS ...} DDL string.
     * If the driver already returned a bare query (e.g., PostgreSQL {@code pg_get_viewdef}), returns it trimmed.
     */
    public static String extractSelectFromViewDdl(String rawDdl) {
        if (rawDdl == null || rawDdl.isBlank()) {
            return "";
        }
        String stripped = stripTrailingSemicolons(rawDdl);
        // Token-walk leading tokens ignoring comments/whitespace/quotes to locate CREATE ... VIEW ... AS
        int n = stripped.length();
        int i = 0;
        boolean sawCreate = false;
        boolean sawView = false;
        int parenDepth = 0;
        while (i < n) {
            char c = stripped.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '-' && i + 1 < n && stripped.charAt(i + 1) == '-') {
                int nl = stripped.indexOf('\n', i + 2);
                i = nl < 0 ? n : nl + 1;
            } else if (c == '/' && i + 1 < n && stripped.charAt(i + 1) == '*') {
                int end = stripped.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            } else if (c == '"' || c == '`' || c == '[') {
                char close = c == '[' ? ']' : c;
                i++;
                while (i < n) {
                    if (stripped.charAt(i) == close) {
                        if (i + 1 < n && stripped.charAt(i + 1) == close) {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
            } else if (c == '(') {
                parenDepth++;
                i++;
            } else if (c == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
                i++;
            } else if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < n && (Character.isLetterOrDigit(stripped.charAt(i)) || stripped.charAt(i) == '_' || stripped.charAt(i) == '$')) {
                    i++;
                }
                String word = stripped.substring(start, i).toUpperCase(Locale.ROOT);
                if (parenDepth == 0) {
                    if (!sawCreate) {
                        if ("CREATE".equals(word)) {
                            sawCreate = true;
                        } else {
                            // Not a CREATE statement (bare SELECT/WITH query)
                            return stripped;
                        }
                    } else if (!sawView) {
                        if ("VIEW".equals(word)) {
                            sawView = true;
                        }
                    } else if ("AS".equals(word)) {
                        return stripTrailingSemicolons(stripped.substring(i));
                    }
                }
            } else {
                i++;
            }
        }
        return stripped;
    }

    private String fetchViewRawDdl(String datasourceId, String viewName) throws SQLException {
        DbmsDialect dialect = detectDialect(datasourceId);
        try (Connection conn = catalog.getConnection(datasourceId)) {
            return switch (dialect) {
                case SQLITE -> querySingleString(conn,
                        "SELECT sql FROM sqlite_master WHERE type = 'view' AND lower(name) = lower(?)", viewName);
                case H2 -> {
                    String def = querySingleString(conn,
                            "SELECT VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS "
                                    + "WHERE LOWER(TABLE_NAME) = LOWER(?) AND TABLE_SCHEMA = CURRENT_SCHEMA()",
                            viewName);
                    if (def == null || def.isBlank()) {
                        def = querySingleString(conn,
                                "SELECT VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS "
                                        + "WHERE LOWER(TABLE_NAME) = LOWER(?) AND UPPER(TABLE_SCHEMA) <> 'INFORMATION_SCHEMA'",
                                viewName);
                    }
                    yield def;
                }
                case POSTGRESQL -> querySingleString(conn,
                        "SELECT pg_get_viewdef(c.oid, true) FROM pg_class c "
                                + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                                + "WHERE c.relkind IN ('v', 'm') AND lower(c.relname) = lower(?) "
                                + "AND pg_table_is_visible(c.oid)",
                        viewName);
                case MYSQL, MARIADB -> querySingleString(conn,
                        "SELECT VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS "
                                + "WHERE TABLE_SCHEMA = DATABASE() AND LOWER(TABLE_NAME) = LOWER(?)",
                        viewName);
                case SQLSERVER -> {
                    String def = querySingleString(conn, "SELECT OBJECT_DEFINITION(OBJECT_ID(?))", viewName);
                    if (def == null || def.isBlank()) {
                        def = querySingleString(conn,
                                "SELECT VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS WHERE LOWER(TABLE_NAME) = LOWER(?)",
                                viewName);
                    }
                    yield def;
                }
                case ORACLE -> querySingleString(conn,
                        "SELECT TEXT FROM USER_VIEWS WHERE LOWER(VIEW_NAME) = LOWER(?)", viewName);
                case SYBASE -> {
                    StringBuilder sb = new StringBuilder();
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT c.text FROM sysobjects o JOIN syscomments c ON o.id = c.id "
                                    + "WHERE o.type = 'V' AND LOWER(o.name) = LOWER(?) ORDER BY c.colid")) {
                        ps.setString(1, viewName);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                String chunk = rs.getString(1);
                                if (chunk != null) {
                                    sb.append(chunk);
                                }
                            }
                        }
                    } catch (SQLException ignored) {
                    }
                    yield sb.toString();
                }
                case STANDARD -> querySingleString(conn,
                        "SELECT VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS WHERE LOWER(TABLE_NAME) = LOWER(?)",
                        viewName);
            };
        }
    }

    // ==================== Stored Procedures & Functions ====================

    public boolean supportsStoredProcedures(String datasourceId) {
        return detectDialect(datasourceId) != DbmsDialect.SQLITE;
    }

    public String starterTemplate(String datasourceId, String name, String routineType) {
        DbmsDialect dialect = detectDialect(datasourceId);
        String cleanName = (name == null || name.isBlank()) ? "sample_routine" : name.trim();
        String normType = normalizeRoutineType(routineType);
        return switch (dialect) {
            case SQLITE -> throw new UnsupportedOperationException(
                    "SQLite does not support stored procedures or user-defined SQL functions");
            case H2 -> "CREATE ALIAS " + dialect.quoteIdentifier(cleanName) + " AS $$\n"
                    + "import java.sql.*;\n"
                    + "@CODE\n"
                    + "String " + sanitizeJavaIdentifier(cleanName) + "(String input) {\n"
                    + "    return \"Hello, \" + input;\n"
                    + "}\n"
                    + "$$";
            case POSTGRESQL -> "FUNCTION".equals(normType)
                    ? "CREATE OR REPLACE FUNCTION " + dialect.quoteIdentifier(cleanName) + "(p_input TEXT)\n"
                    + "RETURNS TEXT\nLANGUAGE plpgsql AS $$\nBEGIN\n    RETURN 'Hello, ' || COALESCE(p_input, '');\nEND;\n$$"
                    : "CREATE OR REPLACE PROCEDURE " + dialect.quoteIdentifier(cleanName) + "(p_input TEXT)\n"
                    + "LANGUAGE plpgsql AS $$\nBEGIN\n    RAISE NOTICE 'Input: %', p_input;\nEND;\n$$";
            case MYSQL, MARIADB -> "FUNCTION".equals(normType)
                    ? "CREATE FUNCTION " + dialect.quoteIdentifier(cleanName) + "(p_input VARCHAR(255))\n"
                    + "RETURNS VARCHAR(255) DETERMINISTIC\nBEGIN\n    RETURN CONCAT('Hello, ', p_input);\nEND"
                    : "CREATE PROCEDURE " + dialect.quoteIdentifier(cleanName) + "(IN p_input VARCHAR(255))\n"
                    + "BEGIN\n    SELECT CONCAT('Hello, ', p_input) AS greeting;\nEND";
            case SQLSERVER -> "FUNCTION".equals(normType)
                    ? "CREATE OR ALTER FUNCTION " + dialect.quoteIdentifier(cleanName) + "(@input NVARCHAR(255))\n"
                    + "RETURNS NVARCHAR(255)\nAS\nBEGIN\n    RETURN N'Hello, ' + COALESCE(@input, N'');\nEND"
                    : "CREATE OR ALTER PROCEDURE " + dialect.quoteIdentifier(cleanName) + " @input NVARCHAR(255)\n"
                    + "AS\nBEGIN\n    SELECT N'Hello, ' + COALESCE(@input, N'') AS greeting;\nEND";
            case ORACLE -> "FUNCTION".equals(normType)
                    ? "CREATE OR REPLACE FUNCTION " + dialect.quoteIdentifier(cleanName) + "(p_input VARCHAR2)\n"
                    + "RETURN VARCHAR2 IS\nBEGIN\n    RETURN 'Hello, ' || p_input;\nEND;"
                    : "CREATE OR REPLACE PROCEDURE " + dialect.quoteIdentifier(cleanName) + "(p_input VARCHAR2) IS\n"
                    + "BEGIN\n    NULL;\nEND;";
            case SYBASE -> "CREATE PROCEDURE " + dialect.quoteIdentifier(cleanName) + " @input VARCHAR(255)\n"
                    + "AS\nBEGIN\n    SELECT 'Hello, ' + @input AS greeting\nEND";
            case STANDARD -> "CREATE " + normType + " " + dialect.quoteIdentifier(cleanName) + "()\n"
                    + "BEGIN\n    SELECT 1;\nEND";
        };
    }

    public List<StoredProcedureMetadata> listProcedures(String datasourceId) throws SQLException {
        DbmsDialect dialect = detectDialect(datasourceId);
        if (dialect == DbmsDialect.SQLITE) {
            return List.of();
        }
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        boolean editable = !cfg.readOnly() && introspector.canModifyDatabaseObjects(datasourceId);
        try (Connection conn = catalog.getConnection(datasourceId)) {
            List<StoredProcedureMetadata> list = switch (dialect) {
                case H2 -> listH2Procedures(conn, datasourceId, editable);
                case POSTGRESQL -> listPostgresProcedures(conn, datasourceId, editable);
                case MYSQL, MARIADB -> listMysqlProcedures(conn, datasourceId, editable);
                case SQLSERVER -> listSqlServerProcedures(conn, datasourceId, editable);
                case ORACLE -> listOracleProcedures(conn, datasourceId, editable);
                case SYBASE -> listSybaseProcedures(conn, datasourceId, editable);
                default -> listJdbcFallbackProcedures(conn, datasourceId, editable);
            };
            List<StoredProcedureMetadata> sorted = new ArrayList<>(list);
            sorted.sort(Comparator.comparing(StoredProcedureMetadata::name, String.CASE_INSENSITIVE_ORDER));
            return sorted;
        }
    }

    public StoredProcedureMetadata getProcedure(String datasourceId, String name) throws SQLException {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Procedure name must not be blank");
        }
        if (!supportsStoredProcedures(datasourceId)) {
            throw new UnsupportedOperationException(
                    "SQLite does not support stored procedures or user-defined SQL functions");
        }
        String target = name.trim();
        for (StoredProcedureMetadata p : listProcedures(datasourceId)) {
            if (p.name().equalsIgnoreCase(target)) {
                return p;
            }
        }
        throw new IllegalArgumentException(
                "Stored procedure/function '" + target + "' not found in datasource '" + datasourceId + "'");
    }

    public StoredProcedureMetadata createProcedure(
            String datasourceId,
            String name,
            String routineType,
            String definitionSql,
            boolean replaceIfExists) throws SQLException {
        requireMigrationService();
        if (!supportsStoredProcedures(datasourceId)) {
            throw new UnsupportedOperationException(
                    "SQLite does not support stored procedures or user-defined SQL functions");
        }
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        if (cfg.readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        String cleanName = name == null ? "" : name.trim();
        String normType = normalizeRoutineType(routineType);
        StoredProcedureMetadata existing = findProcedureOrNull(datasourceId, cleanName);
        if (existing != null && !replaceIfExists) {
            throw new IllegalArgumentException(
                    "Stored procedure/function '" + existing.name() + "' already exists in datasource '" + datasourceId + "'");
        }
        String targetName = existing != null ? existing.name() : cleanName;
        String prevDef = existing != null ? existing.definitionSql() : null;
        migrationService.createProcedure(
                datasourceId, targetName, normType, definitionSql, replaceIfExists, prevDef);
        return getProcedure(datasourceId, targetName);
    }

    public StoredProcedureMetadata updateProcedure(
            String datasourceId,
            String name,
            String routineType,
            String definitionSql) throws SQLException {
        requireMigrationService();
        StoredProcedureMetadata existing = getProcedure(datasourceId, name);
        if (!existing.editable()) {
            throw new SecurityException("Stored procedure/function '" + existing.name()
                    + "' cannot be edited on datasource '" + datasourceId + "'");
        }
        String normType = (routineType == null || routineType.isBlank())
                ? existing.routineType()
                : normalizeRoutineType(routineType);
        migrationService.createProcedure(
                datasourceId, existing.name(), normType, definitionSql, true, existing.definitionSql());
        return getProcedure(datasourceId, existing.name());
    }

    public void dropProcedure(String datasourceId, String name) throws SQLException {
        requireMigrationService();
        StoredProcedureMetadata existing = getProcedure(datasourceId, name);
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        if (cfg.readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        migrationService.dropProcedure(datasourceId, existing.name(), existing.routineType(), existing.definitionSql());
    }

    public ProcedureExecutionResult executeProcedure(
            String datasourceId,
            String name,
            Map<String, Object> namedParams,
            List<Object> positionalParams,
            int maxRows) throws SQLException {
        long startNs = System.nanoTime();
        StoredProcedureMetadata meta = getProcedure(datasourceId, name);
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        if (cfg.readOnly() && "PROCEDURE".equalsIgnoreCase(meta.routineType())) {
            throw new SecurityException(
                    "Datasource '" + datasourceId + "' is read-only; cannot execute stored procedure '" + meta.name() + "'");
        }
        DbmsDialect dialect = detectDialect(datasourceId);
        int limit = Math.clamp(maxRows <= 0 ? 500 : maxRows, 1, 5000);
        List<ProcedureParameter> params = meta.parameters().stream()
                .filter(p -> !"RETURN".equalsIgnoreCase(p.mode()))
                .sorted(Comparator.comparingInt(ProcedureParameter::position))
                .toList();

        boolean usePositional = (positionalParams != null && !positionalParams.isEmpty());
        try (Connection conn = catalog.getConnection(datasourceId)) {
            if (dialect == DbmsDialect.H2) {
                return executeH2Routine(conn, datasourceId, meta, params, namedParams, positionalParams, usePositional, limit, startNs);
            }
            if (dialect == DbmsDialect.POSTGRESQL && "FUNCTION".equalsIgnoreCase(meta.routineType())) {
                return executePostgresFunction(conn, datasourceId, meta, params, namedParams, positionalParams, usePositional, limit, startNs);
            }
            return executeCallableRoutine(conn, dialect, datasourceId, meta, params, namedParams, positionalParams, usePositional, limit, startNs);
        }
    }

    private ProcedureExecutionResult executeH2Routine(
            Connection conn,
            String datasourceId,
            StoredProcedureMetadata meta,
            List<ProcedureParameter> params,
            Map<String, Object> namedParams,
            List<Object> positionalParams,
            boolean usePositional,
            int maxRows,
            long startNs) throws SQLException {
        int argCount = usePositional ? positionalParams.size() : params.size();
        String placeholders = String.join(", ", java.util.Collections.nCopies(argCount, "?"));
        String callSql = "CALL " + DbmsDialect.H2.quoteIdentifier(meta.name()) + "(" + placeholders + ")";
        try (PreparedStatement ps = conn.prepareStatement(callSql)) {
            try {
                ps.setMaxRows(maxRows);
            } catch (SQLException ignored) {
            }
            for (int i = 0; i < argCount; i++) {
                ProcedureParameter p = i < params.size() ? params.get(i) : null;
                Object raw = usePositional
                        ? positionalParams.get(i)
                        : lookupNamedParam(namedParams, p, i);
                bindCoercedParam(ps, i + 1, p != null ? p.datasheetType() : DatasheetType.UNKNOWN, raw, DbmsDialect.H2);
            }
            boolean hasRs = ps.execute();
            List<ResultSetPayload> resultSets = new ArrayList<>();
            List<Integer> updateCounts = new ArrayList<>();
            Object returnValue = null;
            boolean hasReturnValue = false;
            boolean isScalar = isScalarReturnType(meta.returnType());
            boolean isVoid = isVoidReturnType(meta.returnType());
            if (hasRs) {
                try (ResultSet rs = ps.getResultSet()) {
                    ResultSetPayload payload = readResultSetPayload(rs, maxRows);
                    if (isScalar && payload.columns().size() == 1 && payload.rows().size() == 1) {
                        String colName = payload.columns().getFirst().name();
                        returnValue = payload.rows().getFirst().get(colName);
                        hasReturnValue = true;
                    } else if (!isVoid) {
                        resultSets.add(payload);
                    }
                }
            } else {
                int uc = ps.getUpdateCount();
                if (uc >= 0) {
                    updateCounts.add(uc);
                }
            }
            long ms = (System.nanoTime() - startNs) / 1_000_000L;
            return new ProcedureExecutionResult(
                    datasourceId, meta.name(), meta.routineType(), returnValue, Map.of(), resultSets, updateCounts, ms, hasReturnValue);
        }
    }

    private ProcedureExecutionResult executePostgresFunction(
            Connection conn,
            String datasourceId,
            StoredProcedureMetadata meta,
            List<ProcedureParameter> params,
            Map<String, Object> namedParams,
            List<Object> positionalParams,
            boolean usePositional,
            int maxRows,
            long startNs) throws SQLException {
        int argCount = usePositional ? positionalParams.size() : params.size();
        String placeholders = String.join(", ", java.util.Collections.nCopies(argCount, "?"));
        String sql = "SELECT * FROM " + DbmsDialect.POSTGRESQL.quoteIdentifier(meta.name()) + "(" + placeholders + ")";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            try {
                ps.setMaxRows(maxRows);
            } catch (SQLException ignored) {
            }
            for (int i = 0; i < argCount; i++) {
                ProcedureParameter p = i < params.size() ? params.get(i) : null;
                Object raw = usePositional
                        ? positionalParams.get(i)
                        : lookupNamedParam(namedParams, p, i);
                bindCoercedParam(ps, i + 1, p != null ? p.datasheetType() : DatasheetType.UNKNOWN, raw, DbmsDialect.POSTGRESQL);
            }
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetPayload payload = readResultSetPayload(rs, maxRows);
                boolean isScalar = isScalarReturnType(meta.returnType());
                boolean isVoid = isVoidReturnType(meta.returnType());
                long ms = (System.nanoTime() - startNs) / 1_000_000L;
                if (isScalar && payload.columns().size() == 1 && payload.rows().size() == 1) {
                    Object returnValue = payload.rows().getFirst().get(payload.columns().getFirst().name());
                    return new ProcedureExecutionResult(
                            datasourceId, meta.name(), meta.routineType(), returnValue, Map.of(), List.of(), List.of(), ms, true);
                }
                if (isVoid) {
                    return new ProcedureExecutionResult(
                            datasourceId, meta.name(), meta.routineType(), null, Map.of(), List.of(), List.of(), ms, false);
                }
                return new ProcedureExecutionResult(
                        datasourceId, meta.name(), meta.routineType(), null, Map.of(), List.of(payload), List.of(), ms, false);
            }
        }
    }

    private ProcedureExecutionResult executeCallableRoutine(
            Connection conn,
            DbmsDialect dialect,
            String datasourceId,
            StoredProcedureMetadata meta,
            List<ProcedureParameter> params,
            Map<String, Object> namedParams,
            List<Object> positionalParams,
            boolean usePositional,
            int maxRows,
            long startNs) throws SQLException {
        boolean isFunction = "FUNCTION".equalsIgnoreCase(meta.routineType())
                && isScalarReturnType(meta.returnType());
        int argCount = usePositional ? positionalParams.size() : params.size();
        String placeholders = String.join(", ", java.util.Collections.nCopies(argCount, "?"));
        String callSql = (isFunction ? "{? = call " : "{call ")
                + dialect.quoteIdentifier(meta.name()) + "(" + placeholders + ")}";

        try (CallableStatement cs = conn.prepareCall(callSql)) {
            try {
                cs.setMaxRows(maxRows);
            } catch (SQLException ignored) {
            }
            int offset = isFunction ? 1 : 0;
            if (isFunction) {
                cs.registerOutParameter(1, Types.OTHER);
            }
            Map<Integer, ProcedureParameter> outIndices = new LinkedHashMap<>();
            for (int i = 0; i < argCount; i++) {
                ProcedureParameter p = i < params.size() ? params.get(i) : null;
                String mode = p == null || p.mode() == null ? "IN" : p.mode().toUpperCase(Locale.ROOT);
                int idx = i + 1 + offset;
                if ("OUT".equals(mode) || "INOUT".equals(mode)) {
                    cs.registerOutParameter(idx, jdbcTypeFor(p.datasheetType()));
                    outIndices.put(idx, p);
                }
                if (!"OUT".equals(mode)) {
                    Object raw = usePositional
                            ? positionalParams.get(i)
                            : lookupNamedParam(namedParams, p, i);
                    bindCoercedParam(cs, idx, p != null ? p.datasheetType() : DatasheetType.UNKNOWN, raw, dialect);
                }
            }

            boolean hasRs = cs.execute();
            List<ResultSetPayload> resultSets = new ArrayList<>();
            List<Integer> updateCounts = new ArrayList<>();
            while (true) {
                if (hasRs) {
                    try (ResultSet rs = cs.getResultSet()) {
                        if (rs != null) {
                            resultSets.add(readResultSetPayload(rs, maxRows));
                        }
                    }
                } else {
                    int uc = cs.getUpdateCount();
                    if (uc == -1) {
                        break;
                    }
                    updateCounts.add(uc);
                }
                hasRs = cs.getMoreResults();
            }

            Object returnValue = isFunction ? normalizeValue(cs.getObject(1)) : null;
            Map<String, Object> outParams = new LinkedHashMap<>();
            for (Map.Entry<Integer, ProcedureParameter> e : outIndices.entrySet()) {
                outParams.put(e.getValue().name(), normalizeValue(cs.getObject(e.getKey())));
            }
            long ms = (System.nanoTime() - startNs) / 1_000_000L;
            return new ProcedureExecutionResult(
                    datasourceId, meta.name(), meta.routineType(), returnValue, outParams, resultSets, updateCounts, ms, isFunction);
        }
    }

    // ==================== Dialect Routine Introspection ====================

    private List<StoredProcedureMetadata> listH2Procedures(
            Connection conn, String datasourceId, boolean editable) {
        Map<String, List<ProcedureParameter>> paramsBySpecific = new LinkedHashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT SPECIFIC_NAME, ORDINAL_POSITION, PARAMETER_MODE, PARAMETER_NAME, DATA_TYPE "
                             + "FROM INFORMATION_SCHEMA.PARAMETERS "
                             + "WHERE UPPER(SPECIFIC_SCHEMA) <> 'INFORMATION_SCHEMA' "
                             + "ORDER BY SPECIFIC_NAME, ORDINAL_POSITION")) {
            while (rs.next()) {
                String spec = rs.getString("SPECIFIC_NAME");
                if (spec == null) continue;
                int pos = rs.getInt("ORDINAL_POSITION");
                String mode = rs.getString("PARAMETER_MODE");
                String pName = rs.getString("PARAMETER_NAME");
                String dataType = rs.getString("DATA_TYPE");
                paramsBySpecific.computeIfAbsent(spec.toUpperCase(Locale.ROOT), _ -> new ArrayList<>())
                        .add(new ProcedureParameter(
                                pos,
                                (pName == null || pName.isBlank()) ? "arg" + pos : pName,
                                (mode == null || mode.isBlank()) ? "IN" : mode.toUpperCase(Locale.ROOT),
                                dataType,
                                SchemaIntrospector.mapType(Types.OTHER, dataType)));
            }
        } catch (SQLException ignored) {
        }

        List<StoredProcedureMetadata> out = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT ROUTINE_SCHEMA, ROUTINE_NAME, SPECIFIC_NAME, ROUTINE_TYPE, DATA_TYPE, "
                             + "ROUTINE_BODY, ROUTINE_DEFINITION, EXTERNAL_NAME "
                             + "FROM INFORMATION_SCHEMA.ROUTINES "
                             + "WHERE UPPER(ROUTINE_SCHEMA) <> 'INFORMATION_SCHEMA'")) {
            while (rs.next()) {
                String schema = rs.getString("ROUTINE_SCHEMA");
                String name = rs.getString("ROUTINE_NAME");
                String specName = rs.getString("SPECIFIC_NAME");
                String rType = rs.getString("ROUTINE_TYPE");
                String retType = rs.getString("DATA_TYPE");
                String body = rs.getString("ROUTINE_BODY");
                String def = rs.getString("ROUTINE_DEFINITION");
                String ext = rs.getString("EXTERNAL_NAME");
                String defSql = buildH2AliasDefinition(name, def, ext);
                List<ProcedureParameter> params = specName == null
                        ? List.of()
                        : paramsBySpecific.getOrDefault(specName.toUpperCase(Locale.ROOT), List.of());
                List<String> codeParamNames = parseH2CodeParameterNames(def);
                if (!codeParamNames.isEmpty()) {
                    long nonReturnCount = params.stream()
                            .filter(p -> !"RETURN".equalsIgnoreCase(p.mode()))
                            .count();
                    if (codeParamNames.size() == nonReturnCount) {
                        List<ProcedureParameter> renamed = new ArrayList<>(params.size());
                        int nameIdx = 0;
                        for (ProcedureParameter p : params) {
                            if ("RETURN".equalsIgnoreCase(p.mode())) {
                                renamed.add(p);
                            } else {
                                renamed.add(new ProcedureParameter(
                                        p.position(), codeParamNames.get(nameIdx++), p.mode(), p.nativeType(), p.datasheetType()));
                            }
                        }
                        params = renamed;
                    }
                }
                String routineType = (rType == null || rType.isBlank()) ? "FUNCTION" : rType.toUpperCase(Locale.ROOT);
                if (!isScalarReturnType(retType)) {
                    routineType = "PROCEDURE";
                }
                out.add(new StoredProcedureMetadata(
                        datasourceId, name, schema,
                        routineType,
                        body != null && !body.isBlank() ? body : "JAVA",
                        retType,
                        defSql,
                        params,
                        editable));
            }
        } catch (SQLException ignored) {
            return listJdbcFallbackProcedures(conn, datasourceId, editable);
        }
        return out;
    }

    private static String buildH2AliasDefinition(String name, String routineDef, String externalName) {
        String quoted = DbmsDialect.H2.quoteIdentifier(name);
        if (routineDef != null && !routineDef.isBlank()) {
            String trimmed = routineDef.trim();
            if (trimmed.toUpperCase(Locale.ROOT).startsWith("CREATE ")) {
                return trimmed;
            }
            return "CREATE ALIAS " + quoted + " AS $$\n" + trimmed + "\n$$";
        }
        if (externalName != null && !externalName.isBlank()) {
            String ext = externalName.trim().replace("\"", "");
            return "CREATE ALIAS " + quoted + " FOR \"" + ext + "\"";
        }
        return "CREATE ALIAS " + quoted + " AS $$ /* definition unavailable */ $$";
    }

    private List<StoredProcedureMetadata> listPostgresProcedures(
            Connection conn, String datasourceId, boolean editable) {
        List<StoredProcedureMetadata> out = new ArrayList<>();
        String sql = """
                SELECT n.nspname AS schema_name,
                       p.proname AS proc_name,
                       CASE p.prokind WHEN 'p' THEN 'PROCEDURE' ELSE 'FUNCTION' END AS routine_type,
                       l.lanname AS language,
                       pg_get_function_result(p.oid) AS return_type,
                       pg_get_functiondef(p.oid) AS def_sql,
                       pg_get_function_identity_arguments(p.oid) AS identity_args
                FROM pg_proc p
                JOIN pg_namespace n ON n.oid = p.pronamespace
                JOIN pg_language l ON l.oid = p.prolang
                WHERE n.nspname NOT IN ('pg_catalog', 'information_schema')
                  AND p.prokind IN ('f', 'p')
                ORDER BY n.nspname, p.proname
                """;
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String name = rs.getString("proc_name");
                String args = rs.getString("identity_args");
                out.add(new StoredProcedureMetadata(
                        datasourceId,
                        name,
                        rs.getString("schema_name"),
                        rs.getString("routine_type"),
                        rs.getString("language"),
                        rs.getString("return_type"),
                        rs.getString("def_sql"),
                        parseIdentityArgs(args),
                        editable));
            }
        } catch (SQLException ignored) {
            return listJdbcFallbackProcedures(conn, datasourceId, editable);
        }
        return out;
    }

    private List<StoredProcedureMetadata> listMysqlProcedures(
            Connection conn, String datasourceId, boolean editable) {
        Map<String, List<ProcedureParameter>> paramsByName = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT SPECIFIC_NAME, ORDINAL_POSITION, PARAMETER_MODE, PARAMETER_NAME, DATA_TYPE "
                        + "FROM INFORMATION_SCHEMA.PARAMETERS WHERE SPECIFIC_SCHEMA = DATABASE() "
                        + "ORDER BY SPECIFIC_NAME, ORDINAL_POSITION");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                int pos = rs.getInt("ORDINAL_POSITION");
                if (pos == 0) continue; // RETURN parameter
                String spec = rs.getString("SPECIFIC_NAME");
                String dataType = rs.getString("DATA_TYPE");
                paramsByName.computeIfAbsent(spec.toLowerCase(Locale.ROOT), _ -> new ArrayList<>())
                        .add(new ProcedureParameter(
                                pos,
                                Objects.requireNonNullElse(rs.getString("PARAMETER_NAME"), "arg" + pos),
                                Objects.requireNonNullElse(rs.getString("PARAMETER_MODE"), "IN"),
                                dataType,
                                SchemaIntrospector.mapType(Types.OTHER, dataType)));
            }
        } catch (SQLException ignored) {
        }

        List<StoredProcedureMetadata> out = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT ROUTINE_SCHEMA, ROUTINE_NAME, ROUTINE_TYPE, DTD_IDENTIFIER, ROUTINE_DEFINITION "
                             + "FROM INFORMATION_SCHEMA.ROUTINES WHERE ROUTINE_SCHEMA = DATABASE()")) {
            while (rs.next()) {
                String name = rs.getString("ROUTINE_NAME");
                String rType = rs.getString("ROUTINE_TYPE");
                String def = rs.getString("ROUTINE_DEFINITION");
                String showDef = fetchMysqlShowCreate(conn, rType, name);
                out.add(new StoredProcedureMetadata(
                        datasourceId, name, rs.getString("ROUTINE_SCHEMA"), rType, "SQL",
                        rs.getString("DTD_IDENTIFIER"),
                        showDef != null && !showDef.isBlank() ? showDef : def,
                        paramsByName.getOrDefault(name.toLowerCase(Locale.ROOT), List.of()),
                        editable));
            }
        } catch (SQLException ignored) {
            return listJdbcFallbackProcedures(conn, datasourceId, editable);
        }
        return out;
    }

    private static String fetchMysqlShowCreate(Connection conn, String rType, String name) {
        String kind = "FUNCTION".equalsIgnoreCase(rType) ? "FUNCTION" : "PROCEDURE";
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SHOW CREATE " + kind + " " + DbmsDialect.MYSQL.quoteIdentifier(name))) {
            if (rs.next()) {
                return rs.getString(3);
            }
        } catch (SQLException ignored) {
        }
        return null;
    }

    private List<StoredProcedureMetadata> listSqlServerProcedures(
            Connection conn, String datasourceId, boolean editable) {
        List<StoredProcedureMetadata> out = new ArrayList<>();
        String sql = """
                SELECT s.name AS schema_name, o.name AS proc_name,
                       CASE o.type WHEN 'P' THEN 'PROCEDURE' ELSE 'FUNCTION' END AS routine_type,
                       OBJECT_DEFINITION(o.object_id) AS def_sql
                FROM sys.objects o
                JOIN sys.schemas s ON s.schema_id = o.schema_id
                WHERE o.type IN ('P', 'FN', 'IF', 'TF') AND o.is_ms_shipped = 0
                ORDER BY s.name, o.name
                """;
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.add(new StoredProcedureMetadata(
                        datasourceId,
                        rs.getString("proc_name"),
                        rs.getString("schema_name"),
                        rs.getString("routine_type"),
                        "TSQL",
                        null,
                        rs.getString("def_sql"),
                        List.of(),
                        editable));
            }
        } catch (SQLException ignored) {
            return listJdbcFallbackProcedures(conn, datasourceId, editable);
        }
        return out;
    }

    private List<StoredProcedureMetadata> listOracleProcedures(
            Connection conn, String datasourceId, boolean editable) {
        Map<String, List<ProcedureParameter>> params = new LinkedHashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT OBJECT_NAME, POSITION, ARGUMENT_NAME, IN_OUT, DATA_TYPE "
                             + "FROM USER_ARGUMENTS WHERE POSITION > 0 ORDER BY OBJECT_NAME, POSITION")) {
            while (rs.next()) {
                String obj = rs.getString("OBJECT_NAME");
                int pos = rs.getInt("POSITION");
                String dt = rs.getString("DATA_TYPE");
                params.computeIfAbsent(obj.toUpperCase(Locale.ROOT), _ -> new ArrayList<>())
                        .add(new ProcedureParameter(
                                pos,
                                Objects.requireNonNullElse(rs.getString("ARGUMENT_NAME"), "arg" + pos),
                                Objects.requireNonNullElse(rs.getString("IN_OUT"), "IN").replace("/", ""),
                                dt,
                                SchemaIntrospector.mapType(Types.OTHER, dt)));
            }
        } catch (SQLException ignored) {
        }

        List<StoredProcedureMetadata> out = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT OBJECT_NAME, OBJECT_TYPE FROM USER_OBJECTS WHERE OBJECT_TYPE IN ('PROCEDURE', 'FUNCTION')")) {
            while (rs.next()) {
                String name = rs.getString("OBJECT_NAME");
                String type = rs.getString("OBJECT_TYPE");
                StringBuilder src = new StringBuilder();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT TEXT FROM USER_SOURCE WHERE NAME = ? AND TYPE = ? ORDER BY LINE")) {
                    ps.setString(1, name);
                    ps.setString(2, type);
                    try (ResultSet srs = ps.executeQuery()) {
                        while (srs.next()) {
                            src.append(srs.getString(1));
                        }
                    }
                } catch (SQLException ignored) {
                }
                String def = !src.isEmpty() ? "CREATE OR REPLACE " + src : "";
                out.add(new StoredProcedureMetadata(
                        datasourceId, name, null, type, "PLSQL", null, def,
                        params.getOrDefault(name.toUpperCase(Locale.ROOT), List.of()), editable));
            }
        } catch (SQLException ignored) {
            return listJdbcFallbackProcedures(conn, datasourceId, editable);
        }
        return out;
    }

    private List<StoredProcedureMetadata> listSybaseProcedures(
            Connection conn, String datasourceId, boolean editable) {
        List<StoredProcedureMetadata> out = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT name FROM sysobjects WHERE type = 'P' ORDER BY name")) {
            while (rs.next()) {
                String name = rs.getString(1);
                StringBuilder src = new StringBuilder();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT c.text FROM sysobjects o JOIN syscomments c ON o.id = c.id "
                                + "WHERE o.type = 'P' AND o.name = ? ORDER BY c.colid")) {
                    ps.setString(1, name);
                    try (ResultSet srs = ps.executeQuery()) {
                        while (srs.next()) {
                            src.append(srs.getString(1));
                        }
                    }
                } catch (SQLException ignored) {
                }
                out.add(new StoredProcedureMetadata(
                        datasourceId, name, null, "PROCEDURE", "TSQL", null, src.toString(), List.of(), editable));
            }
        } catch (SQLException ignored) {
            return listJdbcFallbackProcedures(conn, datasourceId, editable);
        }
        return out;
    }

    private List<StoredProcedureMetadata> listJdbcFallbackProcedures(
            Connection conn, String datasourceId, boolean editable) {
        List<StoredProcedureMetadata> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            DatabaseMetaData meta = conn.getMetaData();
            try (ResultSet rs = meta.getProcedures(conn.getCatalog(), null, "%")) {
                while (rs.next()) {
                    String schema = rs.getString("PROCEDURE_SCHEM");
                    if (!DatasourceCatalog.isUserSchema(schema)) continue;
                    String name = rs.getString("PROCEDURE_NAME");
                    if (name == null || !seen.add(name.toLowerCase(Locale.ROOT))) continue;
                    short pType = rs.getShort("PROCEDURE_TYPE");
                    String rType = pType == DatabaseMetaData.procedureReturnsResult ? "FUNCTION" : "PROCEDURE";
                    out.add(new StoredProcedureMetadata(
                            datasourceId, name, schema, rType, "SQL", null, "", List.of(), editable));
                }
            }
        } catch (SQLException ignored) {
        }
        return out;
    }

    // ==================== Helpers ====================

    private StoredProcedureMetadata findProcedureOrNull(String datasourceId, String name) throws SQLException {
        for (StoredProcedureMetadata p : listProcedures(datasourceId)) {
            if (p.name().equalsIgnoreCase(name)) {
                return p;
            }
        }
        return null;
    }

    private DbmsDialect detectDialect(String datasourceId) {
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        String prod = catalog.getDatabaseProduct(datasourceId);
        return DbmsDialect.detect(prod, cfg.jdbcUrl());
    }

    private void requireMigrationService() {
        if (migrationService == null) {
            throw new IllegalStateException("LiquibaseMigrationService is not configured on SqlObjectService");
        }
    }

    private static String querySingleString(Connection conn, String sql, String param) {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString(1);
                }
            }
        } catch (SQLException ignored) {
        }
        return null;
    }

    private static QueryResult readQueryResult(ResultSet rs, int maxRows) throws SQLException {
        ResultSetPayload payload = readResultSetPayload(rs, maxRows);
        List<String> colNames = payload.columns().stream().map(ColumnMetadata::name).toList();
        return new QueryResult(colNames, payload.rows());
    }

    private static ResultSetPayload readResultSetPayload(ResultSet rs, int maxRows) throws SQLException {
        ResultSetMetaData rsmd = rs.getMetaData();
        int colCount = rsmd.getColumnCount();
        List<ColumnMetadata> cols = new ArrayList<>(colCount);
        for (int c = 1; c <= colCount; c++) {
            String label = rsmd.getColumnLabel(c);
            if (label == null || label.isBlank()) {
                label = rsmd.getColumnName(c);
            }
            String nativeType = rsmd.getColumnTypeName(c);
            int jdbcType = rsmd.getColumnType(c);
            cols.add(new ColumnMetadata(
                    label,
                    nativeType,
                    SchemaIntrospector.mapType(jdbcType, nativeType),
                    rsmd.isNullable(c) != ResultSetMetaData.columnNoNulls,
                    false,
                    false,
                    null,
                    null,
                    null,
                    false));
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        boolean truncated = false;
        while (rs.next()) {
            if (rows.size() >= maxRows) {
                truncated = true;
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (int c = 1; c <= colCount; c++) {
                row.put(cols.get(c - 1).name(), normalizeValue(rs.getObject(c)));
            }
            rows.add(row);
        }
        return new ResultSetPayload(cols, rows, truncated);
    }

    private static Object normalizeValue(Object raw) throws SQLException {
        return switch (raw) {
            case null -> null;
            case Blob b -> b.getBytes(1, (int) Math.min(b.length(), Integer.MAX_VALUE));
            case Clob c -> c.getSubString(1, (int) Math.min(c.length(), Integer.MAX_VALUE));
            case Timestamp ts -> ts.toInstant().toString();
            case Date d -> d.toLocalDate().toString();
            default -> raw;
        };
    }

    private static Object lookupNamedParam(Map<String, Object> namedParams, ProcedureParameter p, int index) {
        if (namedParams == null || namedParams.isEmpty()) {
            return null;
        }
        if (p != null && p.name() != null) {
            if (namedParams.containsKey(p.name())) {
                return namedParams.get(p.name());
            }
            for (Map.Entry<String, Object> e : namedParams.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(p.name())) {
                    return e.getValue();
                }
            }
        }
        String pFallbackKey = "P" + (index + 1);
        String argFallbackKey = "arg" + (index + 1);
        for (Map.Entry<String, Object> e : namedParams.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(pFallbackKey)) {
                return e.getValue();
            }
        }
        for (Map.Entry<String, Object> e : namedParams.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(argFallbackKey)) {
                return e.getValue();
            }
        }
        return null;
    }

    static boolean isScalarReturnType(String returnType) {
        if (returnType == null || returnType.isBlank()) {
            return false;
        }
        String upper = returnType.trim().toUpperCase(Locale.ROOT);
        return !(upper.equals("VOID")
                || upper.equals("RECORD")
                || upper.equals("TRIGGER")
                || upper.equals("EVENT_TRIGGER")
                || upper.equals("TABLE")
                || upper.contains("RESULT_SET")
                || upper.startsWith("TABLE(")
                || upper.startsWith("TABLE ")
                || upper.startsWith("SETOF "));
    }

    static boolean isVoidReturnType(String returnType) {
        return returnType != null && "VOID".equalsIgnoreCase(returnType.trim());
    }

    static List<String> parseH2CodeParameterNames(String routineDef) {
        if (routineDef == null || routineDef.isBlank()) {
            return List.of();
        }
        int codeIdx = findCodeMarker(routineDef);
        if (codeIdx < 0) {
            return List.of();
        }
        int n = routineDef.length();
        int openParen = -1;
        for (int i = codeIdx; i < n; i++) {
            int next = skipCommentOrLiteral(routineDef, i);
            if (next != i) {
                i = next - 1;
                continue;
            }
            if (routineDef.charAt(i) == '(') {
                openParen = i;
                break;
            }
        }
        if (openParen < 0) {
            return List.of();
        }
        int closeParen = -1;
        int parenDepth = 0;
        for (int i = openParen; i < n; i++) {
            int next = skipCommentOrLiteral(routineDef, i);
            if (next != i) {
                i = next - 1;
                continue;
            }
            char c = routineDef.charAt(i);
            if (c == '(') {
                parenDepth++;
            } else if (c == ')') {
                parenDepth--;
                if (parenDepth == 0) {
                    closeParen = i;
                    break;
                }
            }
        }
        if (closeParen < 0) {
            return List.of();
        }
        String inside = routineDef.substring(openParen + 1, closeParen);
        List<String> segments = splitTopLevelParams(inside);
        List<String> names = new ArrayList<>(segments.size());
        for (int i = 0; i < segments.size(); i++) {
            String cleaned = stripComments(segments.get(i)).trim();
            if (cleaned.isEmpty()) {
                continue;
            }
            while (cleaned.endsWith("]")) {
                int openBracket = cleaned.lastIndexOf('[');
                if (openBracket < 0) {
                    return List.of();
                }
                cleaned = cleaned.substring(0, openBracket).trim();
            }
            int end = cleaned.length();
            int start = end;
            while (start > 0 && isJavaIdentPart(cleaned.charAt(start - 1))) {
                start--;
            }
            if (start == end || !Character.isJavaIdentifierStart(cleaned.charAt(start))) {
                return List.of();
            }
            String paramName = cleaned.substring(start, end);
            String typePart = cleaned.substring(0, start).trim();
            typePart = stripLeadingAnnotationsAndModifiers(typePart);
            if (typePart.endsWith("...")) {
                typePart = typePart.substring(0, typePart.length() - 3).trim();
            }
            if (i == 0 && ("Connection".equals(typePart) || "java.sql.Connection".equals(typePart))) {
                continue;
            }
            names.add(paramName);
        }
        return names;
    }

    private static int findCodeMarker(String text) {
        String upper = text.toUpperCase(Locale.ROOT);
        int from = 0;
        while (true) {
            int idx = upper.indexOf("@CODE", from);
            if (idx < 0) {
                return -1;
            }
            int after = idx + 5;
            if (after >= text.length() || !isJavaIdentPart(text.charAt(after))) {
                return after;
            }
            from = after;
        }
    }

    private static int skipCommentOrLiteral(String s, int i) {
        int n = s.length();
        char c = s.charAt(i);
        if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
            int nl = s.indexOf('\n', i + 2);
            return nl < 0 ? n : nl + 1;
        }
        if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
            int end = s.indexOf("*/", i + 2);
            return end < 0 ? n : end + 2;
        }
        if (c == '"' || c == '\'') {
            int j = i + 1;
            while (j < n) {
                char ch = s.charAt(j);
                if (ch == '\\') {
                    j += 2;
                } else if (ch == c) {
                    return j + 1;
                } else {
                    j++;
                }
            }
            return n;
        }
        return i;
    }

    private static List<String> splitTopLevelParams(String inside) {
        List<String> parts = new ArrayList<>();
        int angleDepth = 0;
        int parenDepth = 0;
        int start = 0;
        int n = inside.length();
        for (int i = 0; i < n; i++) {
            int next = skipCommentOrLiteral(inside, i);
            if (next != i) {
                i = next - 1;
                continue;
            }
            char c = inside.charAt(i);
            if (c == '<') {
                angleDepth++;
            } else if (c == '>' && angleDepth > 0) {
                angleDepth--;
            } else if (c == '(') {
                parenDepth++;
            } else if (c == ')' && parenDepth > 0) {
                parenDepth--;
            } else if (c == ',' && angleDepth == 0 && parenDepth == 0) {
                parts.add(inside.substring(start, i));
                start = i + 1;
            }
        }
        String tail = inside.substring(start);
        if (!tail.isBlank()) {
            parts.add(tail);
        }
        return parts;
    }

    private static String stripComments(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                int nl = s.indexOf('\n', i + 2);
                out.append(' ');
                i = nl < 0 ? n : nl;
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                out.append(' ');
                i = end < 0 ? n : end + 1;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String stripLeadingAnnotationsAndModifiers(String typePart) {
        String cur = typePart.trim();
        int n;
        while (true) {
            n = cur.length();
            if (cur.startsWith("@")) {
                int i = 1;
                while (i < n && (isJavaIdentPart(cur.charAt(i)) || cur.charAt(i) == '.')) {
                    i++;
                }
                while (i < n && Character.isWhitespace(cur.charAt(i))) {
                    i++;
                }
                if (i < n && cur.charAt(i) == '(') {
                    int depth = 0;
                    while (i < n) {
                        int next = skipCommentOrLiteral(cur, i);
                        if (next != i) {
                            i = next;
                            continue;
                        }
                        char ch = cur.charAt(i);
                        if (ch == '(') {
                            depth++;
                        } else if (ch == ')') {
                            depth--;
                            i++;
                            if (depth == 0) {
                                break;
                            }
                            continue;
                        }
                        i++;
                    }
                }
                cur = cur.substring(i).trim();
                continue;
            }
            if (cur.startsWith("final") && cur.length() > 5 && Character.isWhitespace(cur.charAt(5))) {
                cur = cur.substring(5).trim();
                continue;
            }
            break;
        }
        return cur;
    }

    private static boolean isJavaIdentPart(char c) {
        return Character.isJavaIdentifierPart(c);
    }

    private static void bindCoercedParam(
            PreparedStatement ps,
            int index,
            DatasheetType dt,
            Object raw,
            DbmsDialect dialect) throws SQLException {
        if (raw == null) {
            ps.setNull(index, jdbcTypeFor(dt));
            return;
        }
        DatasheetType type = dt == null ? DatasheetType.UNKNOWN : dt;
        switch (type) {
            case INTEGER -> {
                if (raw instanceof Number n) ps.setLong(index, n.longValue());
                else ps.setLong(index, new BigDecimal(String.valueOf(raw).trim()).longValue());
            }
            case DECIMAL -> {
                if (raw instanceof BigDecimal bd) ps.setBigDecimal(index, bd);
                else if (raw instanceof Number n) ps.setBigDecimal(index, new BigDecimal(n.toString()));
                else ps.setBigDecimal(index, new BigDecimal(String.valueOf(raw).trim()));
            }
            case BOOLEAN -> {
                boolean b = raw instanceof Boolean bv ? bv
                        : raw instanceof Number n ? n.doubleValue() != 0.0
                        : "true".equalsIgnoreCase(String.valueOf(raw).trim()) || "1".equals(String.valueOf(raw).trim());
                ps.setBoolean(index, b);
            }
            case DATE -> {
                LocalDate ld = raw instanceof LocalDate d ? d : LocalDate.parse(String.valueOf(raw).trim().substring(0, 10));
                ps.setDate(index, Date.valueOf(ld));
            }
            case TIMESTAMP -> {
                String s = String.valueOf(raw).trim();
                Timestamp ts;
                if (raw instanceof Timestamp t) ts = t;
                else if (s.endsWith("Z") || s.matches(".*[+-]\\d{2}:\\d{2}$")) ts = Timestamp.from(OffsetDateTime.parse(s).toInstant());
                else {
                    try {
                        ts = Timestamp.from(Instant.parse(s));
                    } catch (Exception ignored) {
                        ts = Timestamp.valueOf(LocalDateTime.parse(s.replace(' ', 'T')));
                    }
                }
                ps.setTimestamp(index, ts);
            }
            case UUID -> {
                UUID u = raw instanceof UUID uuid ? uuid : DatasheetTypeService.parseUuidOrNull(String.valueOf(raw).trim());
                if (u != null && dialect != DbmsDialect.MYSQL && dialect != DbmsDialect.MARIADB && dialect != DbmsDialect.ORACLE) {
                    ps.setObject(index, u);
                } else {
                    ps.setString(index, String.valueOf(raw).trim());
                }
            }
            case STRING, TEXT, JSON -> ps.setString(index, String.valueOf(raw));
            default -> ps.setObject(index, raw);
        }
    }

    private static int jdbcTypeFor(DatasheetType dt) {
        if (dt == null) return Types.VARCHAR;
        return switch (dt) {
            case INTEGER -> Types.BIGINT;
            case DECIMAL -> Types.DECIMAL;
            case BOOLEAN -> Types.BOOLEAN;
            case DATE -> Types.DATE;
            case TIMESTAMP -> Types.TIMESTAMP;
            case BINARY -> Types.BLOB;
            case UUID -> Types.OTHER;
            default -> Types.VARCHAR;
        };
    }

    private static List<ProcedureParameter> parseIdentityArgs(String args) {
        if (args == null || args.isBlank()) {
            return List.of();
        }
        String[] parts = args.split(",");
        List<ProcedureParameter> out = new ArrayList<>(parts.length);
        int pos = 1;
        for (String raw : parts) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            String mode = "IN";
            String upper = t.toUpperCase(Locale.ROOT);
            if (upper.startsWith("INOUT ")) {
                mode = "INOUT";
                t = t.substring(6).trim();
            } else if (upper.startsWith("OUT ")) {
                mode = "OUT";
                t = t.substring(4).trim();
            } else if (upper.startsWith("IN ")) {
                mode = "IN";
                t = t.substring(3).trim();
            }
            int sp = t.indexOf(' ');
            String name = sp > 0 ? t.substring(0, sp).replace("\"", "") : "arg" + pos;
            String type = sp > 0 ? t.substring(sp + 1).trim() : t;
            out.add(new ProcedureParameter(pos++, name, mode, type, SchemaIntrospector.mapType(Types.OTHER, type)));
        }
        return out;
    }

    private static String normalizeRoutineType(String raw) {
        if (raw == null || raw.isBlank()) return "PROCEDURE";
        return "FUNCTION".equalsIgnoreCase(raw.trim()) ? "FUNCTION" : "PROCEDURE";
    }

    private static String sanitizeJavaIdentifier(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9_]", "_");
        if (cleaned.isEmpty() || Character.isDigit(cleaned.charAt(0))) {
            return "fn_" + cleaned;
        }
        return cleaned;
    }

    private static String stripTrailingSemicolons(String sql) {
        if (sql == null) return "";
        String trimmed = sql.trim();
        while (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        return trimmed;
    }
}
