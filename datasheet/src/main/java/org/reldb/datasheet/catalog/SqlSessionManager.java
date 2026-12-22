package org.reldb.datasheet.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamContext;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.util.SqlReadOnlyGuard;
import org.reldb.datasheet.sdk.DatasheetType;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manages stateful interactive JDBC SQL sessions against registered SQL datasources,
 * supporting ad-hoc rowset-producing queries (SELECT, WITH, VALUES, EXPLAIN, PRAGMA, etc.)
 * as well as DML/DDL statements, multi-statement scripts, and session transactions.
 */
@Slf4j
public final class SqlSessionManager implements AutoCloseable {

    public static final int DEFAULT_MAX_ROWS = 1000;
    public static final int MAX_ROWS_CAP = 10000;
    private static final Duration DEFAULT_IDLE_TTL = Duration.ofMinutes(30);

    private static final Set<String> SCHEMA_CHANGE_KEYWORDS = Set.of(
            "CREATE", "ALTER", "DROP", "ATTACH", "DETACH", "RENAME");
    private static final Set<String> DATA_CHANGE_KEYWORDS = Set.of(
            "INSERT", "UPDATE", "DELETE", "REPLACE", "MERGE", "UPSERT", "TRUNCATE");
    private static final Pattern IDENTIFIER_TOKEN = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)");

    private final DatasourceCatalog catalog;
    private final Duration idleTtl;
    private final Map<String, SessionHandle> sessions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService reaper;

    @Setter
    private volatile IamService iamService;
    @Setter
    private volatile GridEventBus eventBus;

    public SqlSessionManager(DatasourceCatalog catalog) {
        this(catalog, DEFAULT_IDLE_TTL);
    }

    public SqlSessionManager(DatasourceCatalog catalog, Duration idleTtl) {
        this.catalog = Objects.requireNonNull(catalog, "catalog must not be null");
        this.idleTtl = idleTtl == null || idleTtl.isNegative() ? DEFAULT_IDLE_TTL : idleTtl;
        this.catalog.addInvalidationListener(this::closeForDatasource);
        this.reaper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sql-session-reaper");
            t.setDaemon(true);
            return t;
        });
        long periodSeconds = Math.clamp(this.idleTtl.toSeconds() / 2L, 5L, 60L);
        this.reaper.scheduleWithFixedDelay(this::evictExpired, periodSeconds, periodSeconds, TimeUnit.SECONDS);
    }

    /** Public metadata summary for an active interactive SQL session. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SessionInfo(
            @JsonProperty("sessionId") String sessionId,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("databaseProduct") String databaseProduct,
            @JsonProperty("readOnly") boolean readOnly,
            @JsonProperty("autoCommit") boolean autoCommit,
            @JsonProperty("inTransaction") boolean inTransaction,
            @JsonProperty("createdAt") String createdAt,
            @JsonProperty("lastUsedAt") String lastUsedAt) {
    }

    /** Result of executing a single SQL statement inside a session. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StatementResult(
            @JsonProperty("index") int index,
            @JsonProperty("sql") String sql,
            @JsonProperty("kind") String kind,
            @JsonProperty("columns") List<String> columns,
            @JsonProperty("columnTypes") List<String> columnTypes,
            @JsonProperty("rows") List<Map<String, Object>> rows,
            @JsonProperty("rowCount") Integer rowCount,
            @JsonProperty("truncated") Boolean truncated,
            @JsonProperty("updateCount") Integer updateCount,
            @JsonProperty("message") String message,
            @JsonProperty("durationMs") long durationMs) {
    }

    /** Aggregate result of an interactive SQL execution request. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ExecutionResponse(
            @JsonProperty("sessionId") String sessionId,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("readOnly") boolean readOnly,
            @JsonProperty("inTransaction") boolean inTransaction,
            @JsonProperty("schemaChanged") boolean schemaChanged,
            @JsonProperty("dataChanged") boolean dataChanged,
            @JsonProperty("executedCount") int executedCount,
            @JsonProperty("totalDurationMs") long totalDurationMs,
            @JsonProperty("results") List<StatementResult> results,
            @JsonProperty("lastResultSet") StatementResult lastResultSet) {
    }

    private static final class SessionHandle {
        final String sessionId;
        final String datasourceId;
        final String databaseProduct;
        final boolean readOnly;
        final String ownerSubject;
        final Connection connection;
        final Instant createdAt;
        volatile Instant lastUsedAt;
        boolean inSqlTransaction;
        boolean closed;

        SessionHandle(
                String sessionId,
                String datasourceId,
                String databaseProduct,
                boolean readOnly,
                String ownerSubject,
                Connection connection) {
            this.sessionId = sessionId;
            this.datasourceId = datasourceId;
            this.databaseProduct = databaseProduct;
            this.readOnly = readOnly;
            this.ownerSubject = ownerSubject;
            this.connection = connection;
            this.createdAt = Instant.now();
            this.lastUsedAt = this.createdAt;
        }

        boolean isInTransaction() {
            if (inSqlTransaction) {
                return true;
            }
            try {
                return !connection.isClosed() && !connection.getAutoCommit();
            } catch (SQLException e) {
                return false;
            }
        }

        boolean getAutoCommitSafe() {
            try {
                return connection.getAutoCommit();
            } catch (SQLException e) {
                return true;
            }
        }

        synchronized SessionInfo toInfo() {
            return new SessionInfo(
                    sessionId,
                    datasourceId,
                    databaseProduct,
                    readOnly,
                    getAutoCommitSafe(),
                    isInTransaction(),
                    createdAt.toString(),
                    lastUsedAt.toString());
        }

        synchronized void closeQuietly() {
            closed = true;
            try {
                if (!connection.isClosed()) {
                    if (!connection.getAutoCommit()) {
                        try {
                            connection.rollback();
                        } catch (SQLException ignored) {
                        }
                    } else if (inSqlTransaction) {
                        try (Statement st = connection.createStatement()) {
                            st.execute("ROLLBACK");
                        } catch (SQLException ignored) {
                        }
                    }
                    connection.close();
                }
            } catch (Exception e) {
                log.debug("Error closing SQL session '{}': {}", sessionId, e.getMessage());
            }
        }
    }

    public SessionInfo createSession(String datasourceId) throws SQLException {
        evictExpired();
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        String product = catalog.getDatabaseProduct(datasourceId);
        Connection conn = catalog.openDirectConnection(datasourceId);
        try {
            if (cfg.readOnly()) {
                if (product != null && product.toLowerCase(Locale.ROOT).contains("sqlite")) {
                    try (Statement st = conn.createStatement()) {
                        st.execute("PRAGMA query_only = ON");
                    }
                } else {
                    try {
                        conn.setReadOnly(true);
                    } catch (SQLException ignored) {
                        // Driver may not support setReadOnly
                    }
                }
            }
            String ownerSubject = resolveCurrentSubject();
            String sessionId = "sql-" + UUID.randomUUID();
            SessionHandle handle = new SessionHandle(sessionId, cfg.id(), product, cfg.readOnly(), ownerSubject, conn);
            sessions.put(sessionId, handle);
            log.debug("Opened SQL session '{}' on datasource '{}' (readOnly={})", sessionId, cfg.id(), cfg.readOnly());
            return handle.toInfo();
        } catch (RuntimeException | SQLException e) {
            try {
                conn.close();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    public List<SessionInfo> listSessions(String datasourceId) {
        evictExpired();
        IamService iam = this.iamService;
        IamPrincipal active = IamContext.currentPrincipal();
        boolean restrictToOwner = iam != null && iam.isAuthEnabled() && active != null && !iam.isAdmin(active);
        String caller = restrictToOwner ? active.subject() : null;
        return sessions.values().stream()
                .filter(s -> !s.closed)
                .filter(s -> datasourceId == null || s.datasourceId.equals(datasourceId))
                .filter(s -> !restrictToOwner || (caller != null && caller.equals(s.ownerSubject)))
                .sorted(Comparator.comparing(s -> s.createdAt))
                .map(SessionHandle::toInfo)
                .toList();
    }

    public ExecutionResponse execute(String datasourceId, String sessionId, String sql, Integer maxRows)
            throws SQLException {
        evictExpired();
        SessionHandle session = requireSession(datasourceId, sessionId);
        List<String> statements = splitSqlStatements(sql);
        if (statements.isEmpty()) {
            throw new IllegalArgumentException("SQL query must not be blank");
        }
        int effectiveMaxRows = maxRows == null
                ? DEFAULT_MAX_ROWS
                : Math.clamp(maxRows, 1, MAX_ROWS_CAP);

        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        boolean anyMutating = statements.stream().anyMatch(s -> !isReadOnlyStatement(s));
        if (anyMutating && cfg.readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        IamService iam = this.iamService;
        if (iam != null && iam.isAuthEnabled()) {
            for (String stmtSql : statements) {
                if (isReadOnlyStatement(stmtSql)) {
                    iam.requireTablePermission(datasourceId, "*", "read");
                    continue;
                }
                String kw = leadingKeyword(stmtSql);
                switch (kw) {
                    case "ATTACH", "DETACH" -> iam.requireAdmin();
                    case "DROP" -> iam.requireDatasourcePermission(datasourceId, IamAction.DELETE);
                    case "CREATE", "ALTER", "RENAME" -> iam.requireDatasourcePermission(datasourceId, IamAction.ALTER);
                    case "DELETE", "TRUNCATE" -> iam.requireTablePermission(datasourceId, "*", "delete");
                    case "INSERT", "UPDATE", "REPLACE", "MERGE", "UPSERT" -> iam.requireTablePermission(datasourceId, "*", "write");
                    default -> iam.requireDatasourcePermission(datasourceId, IamAction.ALTER);
                }
            }
        }

        synchronized (session) {
            if (session.closed || session.connection.isClosed()) {
                throw new IllegalArgumentException("SQL session is closed: " + sessionId);
            }
            long totalStart = System.nanoTime();
            List<StatementResult> results = new ArrayList<>(statements.size());
            StatementResult lastResultSet = null;
            boolean schemaChanged = false;
            boolean dataChanged = false;

            for (int i = 0; i < statements.size(); i++) {
                String stmtSql = statements.get(i);
                String keyword = leadingKeyword(stmtSql);
                if (SCHEMA_CHANGE_KEYWORDS.contains(keyword)) {
                    schemaChanged = true;
                } else if (DATA_CHANGE_KEYWORDS.contains(keyword)) {
                    dataChanged = true;
                }
                StatementResult res = executeSingleStatement(session, i, stmtSql, keyword, effectiveMaxRows);
                results.add(res);
                if ("RESULT_SET".equals(res.kind())) {
                    lastResultSet = res;
                }
            }

            session.lastUsedAt = Instant.now();
            long totalDurationMs = Math.max(0L, (System.nanoTime() - totalStart) / 1_000_000L);
            GridEventBus bus = this.eventBus;
            if ((dataChanged || schemaChanged) && bus != null) {
                bus.publish("ROW_UPDATED", datasourceId, "*");
            }
            return new ExecutionResponse(
                    session.sessionId,
                    session.datasourceId,
                    session.readOnly,
                    session.isInTransaction(),
                    schemaChanged,
                    dataChanged,
                    results.size(),
                    totalDurationMs,
                    Collections.unmodifiableList(results),
                    lastResultSet);
        }
    }

    public SessionInfo commitSession(String datasourceId, String sessionId) throws SQLException {
        return finishTransaction(datasourceId, sessionId, true);
    }

    public SessionInfo rollbackSession(String datasourceId, String sessionId) throws SQLException {
        return finishTransaction(datasourceId, sessionId, false);
    }

    public boolean closeSession(String datasourceId, String sessionId) {
        SessionHandle session = sessions.get(sessionId);
        if (session == null || (datasourceId != null && !session.datasourceId.equals(datasourceId))) {
            return false;
        }
        assertOwnerOrAdmin(session);
        sessions.remove(sessionId, session);
        session.closeQuietly();
        return true;
    }

    public void closeForDatasource(String datasourceId) {
        if (datasourceId == null) {
            return;
        }
        for (Map.Entry<String, SessionHandle> entry : sessions.entrySet()) {
            if (datasourceId.equals(entry.getValue().datasourceId)
                    && sessions.remove(entry.getKey(), entry.getValue())) {
                entry.getValue().closeQuietly();
            }
        }
    }

    public void closeAll() {
        for (Map.Entry<String, SessionHandle> entry : sessions.entrySet()) {
            if (sessions.remove(entry.getKey(), entry.getValue())) {
                entry.getValue().closeQuietly();
            }
        }
    }

    @Override
    public void close() {
        reaper.shutdownNow();
        closeAll();
    }

    private SessionInfo finishTransaction(String datasourceId, String sessionId, boolean commit) throws SQLException {
        SessionHandle session = requireSession(datasourceId, sessionId);
        synchronized (session) {
            if (session.closed || session.connection.isClosed()) {
                throw new IllegalArgumentException("SQL session is closed: " + sessionId);
            }
            if (!session.connection.getAutoCommit()) {
                if (commit) {
                    session.connection.commit();
                } else {
                    session.connection.rollback();
                }
            } else if (session.inSqlTransaction) {
                try (Statement st = session.connection.createStatement()) {
                    st.execute(commit ? "COMMIT" : "ROLLBACK");
                }
            }
            session.inSqlTransaction = false;
            session.lastUsedAt = Instant.now();
            GridEventBus bus = this.eventBus;
            if (commit && bus != null) {
                bus.publish("ROW_UPDATED", datasourceId, "*");
            }
            return session.toInfo();
        }
    }

    private StatementResult executeSingleStatement(
            SessionHandle session,
            int index,
            String stmtSql,
            String keyword,
            int maxRows) throws SQLException {
        long start = System.nanoTime();
        try (Statement st = session.connection.createStatement()) {
            st.setMaxRows(maxRows + 1);
            st.setQueryTimeout(60);
            boolean hasResultSet = st.execute(stmtSql);
            long durationMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
            if (hasResultSet) {
                try (ResultSet rs = st.getResultSet()) {
                    if (rs != null) {
                        return readResultSet(index, stmtSql, rs, maxRows, durationMs);
                    }
                }
            }
            int updateCount = Math.max(0, st.getUpdateCount());
            updateTransactionTracking(session, stmtSql, keyword);
            String msg = formatUpdateMessage(keyword, updateCount);
            return new StatementResult(
                    index, stmtSql, "UPDATE",
                    null, null, null, null, null,
                    updateCount, msg, durationMs);
        }
    }

    private static StatementResult readResultSet(
            int index,
            String stmtSql,
            ResultSet rs,
            int maxRows,
            long durationMs) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int colCount = meta.getColumnCount();
        List<String> columns = new ArrayList<>(colCount);
        List<String> columnTypes = new ArrayList<>(colCount);
        Map<String, Integer> seenCounts = new HashMap<>();

        for (int i = 1; i <= colCount; i++) {
            String rawLabel = meta.getColumnLabel(i);
            String base = (rawLabel == null || rawLabel.isBlank()) ? "col_" + i : rawLabel;
            int count = seenCounts.getOrDefault(base, 0) + 1;
            seenCounts.put(base, count);
            columns.add(count == 1 ? base : base + "_" + count);

            DatasheetType dt = SchemaIntrospector.mapType(meta.getColumnType(i), meta.getColumnTypeName(i));
            columnTypes.add(dt.name());
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        boolean truncated = false;
        while (rs.next()) {
            if (rows.size() >= maxRows) {
                truncated = true;
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>(colCount);
            for (int i = 1; i <= colCount; i++) {
                row.put(columns.get(i - 1), normalizeCellValue(rs.getObject(i)));
            }
            rows.add(Collections.unmodifiableMap(row));
        }
        String msg = rows.size() + " row(s)" + (truncated ? " (truncated at " + maxRows + ")" : "");
        return new StatementResult(
                index, stmtSql, "RESULT_SET",
                Collections.unmodifiableList(columns),
                Collections.unmodifiableList(columnTypes),
                Collections.unmodifiableList(rows),
                rows.size(),
                truncated,
                null,
                msg,
                durationMs);
    }

    private static Object normalizeCellValue(Object val) {
        if (val == null || val instanceof Number || val instanceof Boolean || val instanceof String) {
            return val;
        }
        if (val instanceof byte[] bytes) {
            return "0x" + Base64.getEncoder().encodeToString(bytes);
        }
        return String.valueOf(val);
    }

    private static String formatUpdateMessage(String keyword, int updateCount) {
        if ("BEGIN".equals(keyword) || "START".equals(keyword)) {
            return "Transaction started";
        }
        if ("COMMIT".equals(keyword) || "END".equals(keyword)) {
            return "Transaction committed";
        }
        if ("ROLLBACK".equals(keyword)) {
            return "Transaction rolled back";
        }
        if (SCHEMA_CHANGE_KEYWORDS.contains(keyword)) {
            return keyword + " completed";
        }
        return updateCount + " row(s) affected";
    }

    private static void updateTransactionTracking(SessionHandle session, String stmtSql, String keyword) {
        if ("BEGIN".equals(keyword) || "START".equals(keyword)) {
            session.inSqlTransaction = true;
        } else if ("COMMIT".equals(keyword) || "END".equals(keyword)) {
            session.inSqlTransaction = false;
        } else if ("ROLLBACK".equals(keyword)) {
            String upper = stripLeadingComments(stmtSql).toUpperCase(Locale.ROOT);
            if (!upper.matches("^ROLLBACK\\s+(WORK\\s+|TRANSACTION\\s+)?TO\\b.*")) {
                session.inSqlTransaction = false;
            }
        }
    }

    private SessionHandle requireSession(String datasourceId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("SQL sessionId must not be blank");
        }
        SessionHandle session = sessions.get(sessionId);
        if (session == null || session.closed) {
            throw new IllegalArgumentException("Unknown or closed SQL session: " + sessionId);
        }
        if (!Objects.equals(session.datasourceId, datasourceId)) {
            throw new IllegalArgumentException(
                    "SQL session '" + sessionId + "' does not belong to datasource '" + datasourceId + "'");
        }
        assertOwnerOrAdmin(session);
        return session;
    }

    private String resolveCurrentSubject() {
        IamPrincipal principal = IamContext.currentPrincipal();
        return principal == null ? null : principal.subject();
    }

    private void assertOwnerOrAdmin(SessionHandle session) {
        IamService iam = this.iamService;
        if (iam == null || !iam.isAuthEnabled()) {
            return;
        }
        IamPrincipal principal = iam.currentPrincipalOrDefault();
        if (iam.isAdmin(principal)) {
            return;
        }
        if (session.ownerSubject == null || !session.ownerSubject.equals(principal.subject())) {
            throw new SecurityException("SQL session '" + session.sessionId + "' belongs to another user");
        }
    }

    private void evictExpired() {
        Instant cutoff = Instant.now().minus(idleTtl);
        for (Map.Entry<String, SessionHandle> entry : sessions.entrySet()) {
            SessionHandle session = entry.getValue();
            if (session.lastUsedAt.isBefore(cutoff) && sessions.remove(entry.getKey(), session)) {
                log.debug("Evicting idle SQL session '{}' on '{}'", session.sessionId, session.datasourceId);
                session.closeQuietly();
            }
        }
    }

    /**
     * Splits a SQL script into individual non-empty statements while respecting string literals,
     * quoted identifiers, comments, and PostgreSQL dollar-quoted blocks.
     */
    public static List<String> splitSqlStatements(String sql) {
        if (sql == null || sql.isBlank()) {
            return List.of();
        }
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int len = sql.length();
        char quote = 0;
        String dollarTag = null;
        boolean lineComment = false;
        boolean blockComment = false;

        for (int i = 0; i < len; i++) {
            char c = sql.charAt(i);
            char next = i + 1 < len ? sql.charAt(i + 1) : '\0';

            if (lineComment) {
                current.append(c);
                if (c == '\n') {
                    lineComment = false;
                }
                continue;
            }
            if (blockComment) {
                current.append(c);
                if (c == '*' && next == '/') {
                    current.append(next);
                    i++;
                    blockComment = false;
                }
                continue;
            }
            if (dollarTag != null) {
                if (sql.startsWith(dollarTag, i)) {
                    current.append(dollarTag);
                    i += dollarTag.length() - 1;
                    dollarTag = null;
                } else {
                    current.append(c);
                }
                continue;
            }
            if (quote != 0) {
                current.append(c);
                if (c == quote) {
                    if (next == quote) {
                        current.append(next);
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }

            if (c == '-' && next == '-') {
                current.append(c).append(next);
                i++;
                lineComment = true;
            } else if (c == '/' && next == '*') {
                current.append(c).append(next);
                i++;
                blockComment = true;
            } else if (c == '\'' || c == '"' || c == '`') {
                quote = c;
                current.append(c);
            } else if (c == '$') {
                String tag = matchDollarTag(sql, i);
                if (tag != null) {
                    dollarTag = tag;
                    current.append(tag);
                    i += tag.length() - 1;
                } else {
                    current.append(c);
                }
            } else if (c == ';') {
                addIfNonEmptyStatement(statements, current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        addIfNonEmptyStatement(statements, current.toString());
        return statements;
    }

    private static void addIfNonEmptyStatement(List<String> out, String raw) {
        String trimmed = raw.trim();
        if (!stripLeadingComments(trimmed).isEmpty()) {
            out.add(trimmed);
        }
    }

    private static String matchDollarTag(String sql, int start) {
        int end = start + 1;
        while (end < sql.length()) {
            char ch = sql.charAt(end);
            if (ch == '$') {
                return sql.substring(start, end + 1);
            }
            if (!Character.isLetterOrDigit(ch) && ch != '_') {
                return null;
            }
            end++;
        }
        return null;
    }

    static boolean isReadOnlyStatement(String sql) {
        String stripped = stripLeadingCommentsAndParens(sql);
        String keyword = keywordOfStripped(stripped);
        if ("PRAGMA".equals(keyword)) {
            // Read-only pragmas do not assign '=' and do not invoke mutating pragmas
            if (containsTopLevelEquals(stripped)) {
                return false;
            }
            String upper = stripped.toUpperCase(Locale.ROOT);
            return !upper.contains("WAL_CHECKPOINT") && !upper.contains("OPTIMIZE");
        }
        return SqlReadOnlyGuard.isReadOnly(sql);
    }

    private static boolean containsTopLevelEquals(String sql) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            } else if (c == '=' && depth == 0) {
                return true;
            }
        }
        return false;
    }

    private static String leadingKeyword(String sql) {
        return keywordOfStripped(stripLeadingCommentsAndParens(sql));
    }

    private static String keywordOfStripped(String stripped) {
        Matcher m = IDENTIFIER_TOKEN.matcher(stripped);
        return m.find() ? m.group(1).toUpperCase(Locale.ROOT) : "";
    }

    private static String stripLeadingCommentsAndParens(String sql) {
        String stripped = stripLeadingComments(sql);
        while (stripped.startsWith("(")) {
            stripped = stripLeadingComments(stripped.substring(1));
        }
        return stripped;
    }

    private static String stripLeadingComments(String sql) {
        int i = 0;
        int len = sql.length();
        while (i < len) {
            while (i < len && Character.isWhitespace(sql.charAt(i))) {
                i++;
            }
            if (i + 1 < len && sql.charAt(i) == '-' && sql.charAt(i + 1) == '-') {
                int nl = sql.indexOf('\n', i + 2);
                i = nl < 0 ? len : nl + 1;
                continue;
            }
            if (i + 1 < len && sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? len : end + 2;
                continue;
            }
            break;
        }
        return sql.substring(i).trim();
    }
}
