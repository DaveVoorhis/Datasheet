package org.reldb.datasheet.cell.engine.catalog;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.cell.engine.migration.LiquibaseMigrationService;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import org.reldb.datasheet.cell.engine.tx.TxBranchManager;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Generic, DBMS-agnostic CRUD and parameterized query service over JDBC.
 */
@RequiredArgsConstructor
public class JdbcDataService {

    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$-]*");

    private final DatasourceCatalog catalog;
    private final SchemaIntrospector introspector;
    @Setter
    private volatile TxBranchManager txBranchManager;
    @Setter
    private volatile TransactionCoordinator transactionCoordinator;
    @Setter
    private volatile LiquibaseMigrationService migrationService;
    @Setter
    private volatile DatasheetTypeService typeService;

    public QueryResult listRows(
            String datasourceId,
            String tableName,
            int limit,
            int offset,
            String sortBy,
            String sortDir) throws SQLException {
        return listRows(datasourceId, tableName, limit, offset, null, sortBy, sortDir, null, null, true);
    }

    public QueryResult listRows(
            String datasourceId,
            String tableName,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws SQLException {
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        int boundedLimit = Math.clamp(limit, 1, 1000);
        int boundedOffset = Math.max(0, offset);
        PageCursor cursor = PageCursor.decode(rawCursor);

        String pkCol = meta.primaryKeyColumns().isEmpty() ? null : meta.primaryKeyColumns().getFirst();
        ColumnMetadata pkMeta = pkCol == null ? null : meta.findColumn(pkCol).orElse(null);

        List<SortTerm> sortTerms = parseSortTerms(meta, pkMeta, sortBy, sortDir);

        String product = resolveProductName(datasourceId);
        boolean mysql = product.contains("mysql") || product.contains("mariadb");
        boolean postgres = product.contains("postgresql");

        // Build optional filter WHERE clause
        String trimmedFilter = (filter == null || filter.isBlank()) ? null : filter.trim();
        StringBuilder filterClause = new StringBuilder();
        List<Object> filterParams = new ArrayList<>();
        if (trimmedFilter != null) {
            buildFilterClause(meta, trimmedFilter, filterColumn, mysql, filterClause, filterParams);
        }

        // Determine total count (exact or catalog estimate for very large PostgreSQL tables)
        Long totalCount = null;
        boolean totalEstimated = false;
        if (includeTotal) {
            CountResult countResult = countRows(datasourceId, meta.tableName(), filterClause.toString(), filterParams, postgres);
            totalCount = countResult.count();
            totalEstimated = countResult.estimated();
        }

        boolean useKeyset = pkMeta != null
                && sortTerms.size() == 1
                && boundedOffset == 0
                && (cursor == null || PageCursor.MODE_KEYSET.equals(cursor.mode()));

        if (useKeyset) {
            SortTerm single = sortTerms.getFirst();
            return executeKeysetPage(
                    datasourceId, meta, boundedLimit, cursor,
                    single.col(), single.col().name(), single.dir(), pkMeta,
                    filterClause.toString(), filterParams,
                    totalCount, totalEstimated, trimmedFilter);
        }

        int effectiveOffset = (cursor != null && PageCursor.MODE_OFFSET.equals(cursor.mode()) && cursor.offset() != null)
                ? cursor.offset()
                : boundedOffset;
        return executeOffsetPage(
                datasourceId, meta, boundedLimit, effectiveOffset,
                sortTerms, pkCol,
                filterClause.toString(), filterParams,
                totalCount, totalEstimated, trimmedFilter);
    }

    private record SortTerm(ColumnMetadata col, String dir) {}

    private static List<SortTerm> parseSortTerms(
            TableMetadata meta,
            ColumnMetadata pkMeta,
            String sortBy,
            String sortDir) {
        List<SortTerm> terms = new ArrayList<>();
        if (sortBy != null && !sortBy.isBlank()) {
            String[] colTokens = sortBy.split(",");
            String[] dirTokens = sortDir == null ? new String[0] : sortDir.split(",");
            for (int i = 0; i < colTokens.length; i++) {
                String colToken = colTokens[i].trim();
                if (colToken.isEmpty()) {
                    continue;
                }
                ColumnMetadata colMeta = meta.findColumn(colToken)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown sort column: " + colToken));
                String rawDir = i < dirTokens.length
                        ? dirTokens[i].trim()
                        : (dirTokens.length == 1 ? dirTokens[0].trim() : "ASC");
                String dir = "DESC".equalsIgnoreCase(rawDir) ? "DESC" : "ASC";
                terms.add(new SortTerm(colMeta, dir));
            }
        }
        if (terms.isEmpty() && pkMeta != null) {
            String dir = "DESC".equalsIgnoreCase(sortDir) ? "DESC" : "ASC";
            terms.add(new SortTerm(pkMeta, dir));
        }
        return terms;
    }

    private QueryResult executeKeysetPage(
            String datasourceId,
            TableMetadata meta,
            int limit,
            PageCursor cursor,
            ColumnMetadata sortMeta,
            String sortCol,
            String sortDir,
            ColumnMetadata pkMeta,
            String filterClause,
            List<Object> filterParams,
            Long totalCount,
            boolean totalEstimated,
            String trimmedFilter) throws SQLException {
        String pkCol = pkMeta.name();
        boolean sameAsPk = sortCol.equalsIgnoreCase(pkCol);
        boolean asc = "ASC".equals(sortDir);
        boolean movingPrev = cursor != null && PageCursor.DIR_PREV.equalsIgnoreCase(cursor.dir());

        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(quoteId(meta.tableName()));
        List<String> predicates = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (!filterClause.isEmpty()) {
            predicates.add("(" + filterClause + ")");
            params.addAll(filterParams);
        }

        if (cursor != null) {
            Object pkAnchor = coerceValue(pkMeta, cursor.pkValue());
            Object sortAnchor = sameAsPk ? pkAnchor : coerceValue(sortMeta, cursor.sortValue());
            boolean useGt = movingPrev != asc;
            String op = useGt ? ">" : "<";
            String qPk = quoteId(pkCol);

            if (sameAsPk) {
                predicates.add(qPk + " " + op + " ?");
                params.add(pkAnchor);
            } else {
                String qSort = quoteId(sortCol);
                if (!movingPrev) {
                    if (sortAnchor != null) {
                        predicates.add("((" + qSort + " " + op + " ?) OR (" + qSort + " = ? AND " + qPk + " " + op + " ?) OR (" + qSort + " IS NULL))");
                        params.add(sortAnchor);
                        params.add(sortAnchor);
                        params.add(pkAnchor);
                    } else {
                        predicates.add("(" + qSort + " IS NULL AND " + qPk + " " + op + " ?)");
                        params.add(pkAnchor);
                    }
                } else {
                    if (sortAnchor != null) {
                        predicates.add("((" + qSort + " " + op + " ?) OR (" + qSort + " = ? AND " + qPk + " " + op + " ?))");
                        params.add(sortAnchor);
                        params.add(sortAnchor);
                        params.add(pkAnchor);
                    } else {
                        predicates.add("((" + qSort + " IS NOT NULL) OR (" + qSort + " IS NULL AND " + qPk + " " + op + " ?))");
                        params.add(pkAnchor);
                    }
                }
            }
        }

        if (!predicates.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", predicates));
        }

        String orderDir = movingPrev ? (asc ? "DESC" : "ASC") : sortDir;
        String nullRankDir = movingPrev ? "DESC" : "ASC";
        if (sameAsPk) {
            sql.append(" ORDER BY ").append(quoteId(pkCol)).append(' ').append(orderDir);
        } else {
            sql.append(" ORDER BY CASE WHEN ").append(quoteId(sortCol)).append(" IS NULL THEN 1 ELSE 0 END ")
                    .append(nullRankDir)
                    .append(", ").append(quoteId(sortCol)).append(' ').append(orderDir)
                    .append(", ").append(quoteId(pkCol)).append(' ').append(orderDir);
        }
        sql.append(" LIMIT ?");
        params.add(limit + 1);

        QueryResult fetched = executeQuery(datasourceId, sql.toString(), params.toArray());
        List<Map<String, Object>> mutableRows = new ArrayList<>(fetched.getRows());
        boolean fetchedExtra = mutableRows.size() > limit;
        if (fetchedExtra) {
            mutableRows = new ArrayList<>(mutableRows.subList(0, limit));
        }
        if (movingPrev) {
            Collections.reverse(mutableRows);
        }

        boolean hasMore = movingPrev ? !mutableRows.isEmpty() : fetchedExtra;
        boolean hasPrev = cursor != null && (movingPrev ? fetchedExtra : !mutableRows.isEmpty());

        String nextCursor = null;
        if (hasMore && !mutableRows.isEmpty()) {
            Map<String, Object> last = mutableRows.getLast();
            nextCursor = PageCursor.keyset(PageCursor.DIR_NEXT, last.get(sortCol), last.get(pkCol)).encode();
        }
        String prevCursor = null;
        if (hasPrev && !mutableRows.isEmpty()) {
            Map<String, Object> first = mutableRows.getFirst();
            prevCursor = PageCursor.keyset(PageCursor.DIR_PREV, first.get(sortCol), first.get(pkCol)).encode();
        }

        QueryResult.PageInfo pageInfo = new QueryResult.PageInfo(
                limit, hasMore, hasPrev, nextCursor, prevCursor,
                totalCount, totalEstimated, sortCol, sortDir, trimmedFilter);
        return new QueryResult(fetched.getColumns(), mutableRows, pageInfo);
    }

    private QueryResult executeOffsetPage(
            String datasourceId,
            TableMetadata meta,
            int limit,
            int offset,
            List<SortTerm> sortTerms,
            String pkCol,
            String filterClause,
            List<Object> filterParams,
            Long totalCount,
            boolean totalEstimated,
            String trimmedFilter) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(quoteId(meta.tableName()));
        List<Object> params = new ArrayList<>();
        if (!filterClause.isEmpty()) {
            sql.append(" WHERE ").append(filterClause);
            params.addAll(filterParams);
        }
        if (sortTerms != null && !sortTerms.isEmpty()) {
            List<String> orderParts = new ArrayList<>();
            boolean hasPk = false;
            for (SortTerm term : sortTerms) {
                String colName = term.col().name();
                if (colName.equalsIgnoreCase(pkCol)) {
                    hasPk = true;
                }
                String qCol = quoteId(colName);
                orderParts.add("CASE WHEN " + qCol + " IS NULL THEN 1 ELSE 0 END ASC, " + qCol + " " + term.dir());
            }
            if (pkCol != null && !hasPk) {
                orderParts.add(quoteId(pkCol) + " " + sortTerms.getFirst().dir());
            }
            sql.append(" ORDER BY ").append(String.join(", ", orderParts));
        }
        sql.append(" LIMIT ? OFFSET ?");
        params.add(limit + 1);
        params.add(offset);

        QueryResult fetched = executeQuery(datasourceId, sql.toString(), params.toArray());
        List<Map<String, Object>> rows = fetched.getRows();
        boolean hasMore = rows.size() > limit;
        if (hasMore) {
            rows = rows.subList(0, limit);
        }
        boolean hasPrev = offset > 0;
        String nextCursor = hasMore ? PageCursor.offset(offset + limit).encode() : null;
        String prevCursor = hasPrev ? PageCursor.offset(Math.max(0, offset - limit)).encode() : null;

        String sortByStr = (sortTerms == null || sortTerms.isEmpty())
                ? null
                : String.join(",", sortTerms.stream().map(t -> t.col().name()).toList());
        String sortDirStr = (sortTerms == null || sortTerms.isEmpty())
                ? "ASC"
                : String.join(",", sortTerms.stream().map(SortTerm::dir).toList());

        QueryResult.PageInfo pageInfo = new QueryResult.PageInfo(
                limit, hasMore, hasPrev, nextCursor, prevCursor,
                totalCount, totalEstimated, sortByStr, sortDirStr, trimmedFilter);
        return new QueryResult(fetched.getColumns(), rows, pageInfo);
    }

    private void buildFilterClause(
            TableMetadata meta,
            String filter,
            String filterColumn,
            boolean mysql,
            StringBuilder clauseOut,
            List<Object> paramsOut) {
        String castType = mysql ? "CHAR" : "TEXT";
        String likePattern = "%" + filter.toLowerCase() + "%";
        if (filterColumn != null && !filterColumn.isBlank()) {
            ColumnMetadata col = meta.findColumn(filterColumn)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown filter column: " + filterColumn));
            clauseOut.append("LOWER(CAST(").append(quoteId(col.name())).append(" AS ").append(castType).append(")) LIKE ?");
            paramsOut.add(likePattern);
            return;
        }
        List<String> parts = new ArrayList<>();
        for (ColumnMetadata col : meta.columns()) {
            if (col.datasheetType() == DatasheetType.BINARY) {
                continue;
            }
            parts.add("LOWER(CAST(" + quoteId(col.name()) + " AS " + castType + ")) LIKE ?");
            paramsOut.add(likePattern);
        }
        if (!parts.isEmpty()) {
            clauseOut.append(String.join(" OR ", parts));
        }
    }

    private record CountResult(Long count, boolean estimated) {}

    private CountResult countRows(
            String datasourceId,
            String tableName,
            String filterClause,
            List<Object> filterParams,
            boolean postgres) {
        if (postgres && filterClause.isEmpty()) {
            try {
                QueryResult est = executeQuery(
                        datasourceId,
                        "SELECT reltuples::bigint AS est FROM pg_class WHERE relname = ? AND pg_table_is_visible(oid)",
                        tableName);
                if (!est.isEmpty()) {
                    Object raw = est.getRows().getFirst().get("est");
                    if (raw instanceof Number n && n.longValue() > 50_000L) {
                        return new CountResult(n.longValue(), true);
                    }
                }
            } catch (SQLException ignored) {
                // Fall back to exact COUNT(*)
            }
        }
        try {
            StringBuilder sql = new StringBuilder("SELECT COUNT(*) AS cnt FROM ").append(quoteId(tableName));
            if (!filterClause.isEmpty()) {
                sql.append(" WHERE ").append(filterClause);
            }
            QueryResult res = executeQuery(datasourceId, sql.toString(), filterParams.toArray());
            if (!res.isEmpty()) {
                Object raw = res.getRows().getFirst().values().iterator().next();
                if (raw instanceof Number n) {
                    return new CountResult(n.longValue(), false);
                }
            }
        } catch (SQLException ignored) {
            // Count is best-effort metadata; never fail a row read if COUNT(*) is restricted
        }
        return new CountResult(null, false);
    }

    private String resolveProductName(String datasourceId) throws SQLException {
        try (Connection conn = catalog.getConnection(datasourceId)) {
            String product = conn.getMetaData().getDatabaseProductName();
            return product == null ? "" : product.toLowerCase();
        }
    }

    public Optional<Map<String, Object>> findByPrimaryKey(
            String datasourceId,
            String tableName,
            String primaryKeyValue) throws SQLException {
        return findByPrimaryKey(datasourceId, tableName, primaryKeyValue, null);
    }

    public Optional<Map<String, Object>> findByPrimaryKey(
            String datasourceId,
            String tableName,
            String primaryKeyValue,
            String txId) throws SQLException {
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        String pkCol = requireSinglePrimaryKey(meta);
        Object typedPk = coerceValue(meta.findColumn(pkCol).orElse(null), primaryKeyValue);

        String sql = "SELECT * FROM " + quoteId(meta.tableName())
                + " WHERE " + quoteId(pkCol) + " = ?";
        QueryResult result = executeQueryWithTx(datasourceId, sql, txId, typedPk);
        return result.firstRow();
    }

    public Map<String, Object> insertRow(
            String datasourceId,
            String tableName,
            Map<String, Object> values) throws SQLException {
        return insertRow(datasourceId, tableName, values, null);
    }

    public Map<String, Object> insertRow(
            String datasourceId,
            String tableName,
            Map<String, Object> values,
            String txId) throws SQLException {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        TableMetadata rawMeta = introspector.inspectTable(datasourceId, tableName);
        TableMetadata meta = typeService != null ? typeService.enrichSchema(rawMeta) : rawMeta;
        Map<String, Object> effectiveValues = values == null ? new LinkedHashMap<>() : new LinkedHashMap<>(values);
        for (ColumnMetadata col : meta.columns()) {
            if (col.primaryKey() && col.datasheetType() == DatasheetType.UUID && col.autoGenerated()) {
                String existingKey = null;
                for (String k : effectiveValues.keySet()) {
                    if (k.equalsIgnoreCase(col.name())) {
                        existingKey = k;
                        break;
                    }
                }
                Object existingVal = existingKey == null ? null : effectiveValues.get(existingKey);
                if (existingVal == null || (existingVal instanceof String s && s.isBlank())) {
                    if (existingKey != null && !existingKey.equals(col.name())) {
                        effectiveValues.remove(existingKey);
                    }
                    effectiveValues.put(col.name(), UUID.randomUUID().toString());
                }
            }
        }
        if (effectiveValues.isEmpty()) {
            throw new IllegalArgumentException("Insert payload must contain at least one column");
        }

        List<String> colNames = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        for (Map.Entry<String, Object> entry : effectiveValues.entrySet()) {
            ColumnMetadata col = meta.findColumn(entry.getKey())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + entry.getKey()));
            colNames.add(quoteId(col.name()));
            params.add(coerceValue(col, entry.getValue()));
        }

        String placeholders = String.join(", ", colNames.stream().map(c -> "?").toList());
        String sql = "INSERT INTO " + quoteId(meta.tableName())
                + " (" + String.join(", ", colNames) + ") VALUES (" + placeholders + ")";

        boolean inTx = isTransactional(txId);
        Connection conn = acquireConnection(datasourceId, txId, true);
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bindParameters(ps, params);
            ps.executeUpdate();
            Map<String, Object> inserted = new LinkedHashMap<>(effectiveValues);
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next() && meta.primaryKeyColumns().size() == 1) {
                    String pkCol = meta.primaryKeyColumns().getFirst();
                    if (!inserted.containsKey(pkCol)) {
                        inserted.put(pkCol, keys.getObject(1));
                    }
                }
            } catch (SQLException ignored) {
                // Some JDBC drivers do not support getGeneratedKeys on non-auto-increment PKs
            }
            return inserted;
        } finally {
            if (!inTx) {
                conn.close();
            }
        }
    }

    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKeyValue,
            Map<String, Object> updates) throws SQLException {
        return updateRow(datasourceId, tableName, primaryKeyValue, updates, null);
    }

    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKeyValue,
            Map<String, Object> updates,
            String txId) throws SQLException {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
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

        boolean inTx = isTransactional(txId);
        Connection conn = acquireConnection(datasourceId, txId, true);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParameters(ps, params);
            return ps.executeUpdate();
        } finally {
            if (!inTx) {
                conn.close();
            }
        }
    }

    public int deleteRow(
            String datasourceId,
            String tableName,
            String primaryKeyValue) throws SQLException {
        return deleteRow(datasourceId, tableName, primaryKeyValue, null);
    }

    public int deleteRow(
            String datasourceId,
            String tableName,
            String primaryKeyValue,
            String txId) throws SQLException {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        String pkCol = requireSinglePrimaryKey(meta);
        Object typedPk = coerceValue(meta.findColumn(pkCol).orElse(null), primaryKeyValue);

        String sql = "DELETE FROM " + quoteId(meta.tableName())
                + " WHERE " + quoteId(pkCol) + " = ?";
        boolean inTx = isTransactional(txId);
        Connection conn = acquireConnection(datasourceId, txId, true);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, typedPk);
            return ps.executeUpdate();
        } finally {
            if (!inTx) {
                conn.close();
            }
        }
    }

    public QueryResult executeQuery(String datasourceId, String sql, Object... params) throws SQLException {
        return executeQueryWithTx(datasourceId, sql, null, params);
    }

    public QueryResult executeQueryWithTx(String datasourceId, String sql, String txId, Object... params) throws SQLException {
        boolean inTx = isTransactional(txId);
        Connection conn = acquireConnection(datasourceId, txId, false);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (params != null) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
            }
            try (ResultSet rs = ps.executeQuery()) {
                return toQueryResult(rs);
            }
        } finally {
            if (!inTx) {
                conn.close();
            }
        }
    }

    public int executeUpdate(String datasourceId, String sql, Object... params) throws SQLException {
        return executeUpdateWithTx(datasourceId, sql, null, params);
    }

    public int executeUpdateWithTx(String datasourceId, String sql, String txId, Object... params) throws SQLException {
        boolean inTx = isTransactional(txId);
        Connection conn = acquireConnection(datasourceId, txId, true);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (params != null) {
                for (int i = 0; i < params.length; i++) {
                    ps.setObject(i + 1, params[i]);
                }
            }
            return ps.executeUpdate();
        } finally {
            if (!inTx) {
                conn.close();
            }
        }
    }

    private boolean isTransactional(String txId) {
        return txId != null && !txId.isBlank() && txBranchManager != null;
    }

    private Connection acquireConnection(String datasourceId, String txId, boolean forWrite) throws SQLException {
        if (isTransactional(txId)) {
            Connection conn = txBranchManager.getOrEnlist(txId, datasourceId, forWrite);
            if (transactionCoordinator != null) {
                transactionCoordinator.enlistIfManaged(txId, "local:" + datasourceId);
            }
            return conn;
        }
        return catalog.getConnection(datasourceId);
    }

    public TableMetadata createTable(String datasourceId, CreateTableRequest request) throws SQLException {
        if (migrationService != null) {
            return migrationService.createTable(datasourceId, request);
        }
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new IllegalArgumentException("Datasource '" + datasourceId + "' is read-only");
        }
        if (request == null || request.tableName() == null || request.tableName().isBlank()) {
            throw new IllegalArgumentException("tableName must not be blank");
        }
        if (request.columns().isEmpty()) {
            throw new IllegalArgumentException("At least one column is required");
        }
        String tableName = request.tableName().trim();
        for (String existing : introspector.listTables(datasourceId)) {
            if (existing.equalsIgnoreCase(tableName)) {
                throw new IllegalArgumentException("Table already exists: " + tableName);
            }
        }

        String product;
        try (Connection conn = catalog.getConnection(datasourceId)) {
            product = conn.getMetaData().getDatabaseProductName();
        }
        boolean sqlite = product != null && product.toLowerCase().contains("sqlite");
        boolean postgres = product != null && product.toLowerCase().contains("postgresql");
        boolean mysql = product != null && (product.toLowerCase().contains("mysql") || product.toLowerCase().contains("mariadb"));

        List<String> pkCols = request.columns().stream()
                .filter(CreateTableRequest.ColumnSpec::primaryKey)
                .map(CreateTableRequest.ColumnSpec::name)
                .toList();

        List<String> colDefs = new ArrayList<>();
        boolean inlinePkUsed = false;
        for (CreateTableRequest.ColumnSpec col : request.columns()) {
            if (col == null || col.name() == null || col.name().isBlank()) {
                throw new IllegalArgumentException("Column name must not be blank");
            }
            DatasheetType resolvedBase = (col.customType() != null && !col.customType().isBlank() && typeService != null)
                    ? typeService.resolveBaseType(col.customType())
                    : col.datasheetType();
            StringBuilder def = new StringBuilder(quoteId(col.name().trim())).append(' ');
            if (col.primaryKey() && col.autoIncrement() && pkCols.size() == 1 && resolvedBase == DatasheetType.INTEGER) {
                if (sqlite) {
                    def.append("INTEGER PRIMARY KEY AUTOINCREMENT");
                    inlinePkUsed = true;
                } else if (postgres) {
                    def.append("BIGSERIAL PRIMARY KEY");
                    inlinePkUsed = true;
                } else if (mysql) {
                    def.append("BIGINT AUTO_INCREMENT PRIMARY KEY");
                    inlinePkUsed = true;
                } else {
                    def.append("BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY");
                    inlinePkUsed = true;
                }
            } else {
                String sqlType = typeService != null
                        ? typeService.resolveSqlColumnType(col.customType(), resolvedBase, sqlite, postgres)
                        : mapSqlType(resolvedBase, sqlite, postgres);
                def.append(sqlType);
                if (!Boolean.TRUE.equals(col.nullable())) {
                    def.append(" NOT NULL");
                }
                if (col.defaultValue() != null && !col.defaultValue().isBlank()) {
                    def.append(" DEFAULT ").append(formatDefaultLiteral(resolvedBase, col.defaultValue().trim(), sqlite));
                }
            }
            colDefs.add(def.toString());
        }

        if (!inlinePkUsed && !pkCols.isEmpty()) {
            String pkList = String.join(", ", pkCols.stream().map(c -> quoteId(c.trim())).toList());
            colDefs.add("PRIMARY KEY (" + pkList + ")");
        }

        String ddl = "CREATE TABLE " + quoteId(tableName) + " (\n    "
                + String.join(",\n    ", colDefs) + "\n)";
        executeUpdate(datasourceId, ddl);
        if (typeService != null) {
            for (CreateTableRequest.ColumnSpec col : request.columns()) {
                if (col.customType() != null && !col.customType().isBlank()) {
                    typeService.assignColumnType(datasourceId, tableName, col.name().trim(), col.customType());
                }
                DatasheetType resolvedBase = (col.customType() != null && !col.customType().isBlank())
                        ? typeService.resolveBaseType(col.customType())
                        : col.datasheetType();
                if (col.primaryKey() && col.autoIncrement() && resolvedBase == DatasheetType.UUID) {
                    typeService.setColumnAutoGenerated(datasourceId, tableName, col.name().trim(), true);
                }
            }
        }
        return introspector.inspectTable(datasourceId, tableName);
    }

    /**
     * Adds a new column to an existing modifiable SQL table via implicit Liquibase migration
     * and returns the freshly introspected {@link TableMetadata}.
     */
    public TableMetadata addColumn(String datasourceId, String tableName, AddColumnRequest request) throws SQLException {
        if (migrationService != null) {
            return migrationService.addColumn(datasourceId, tableName, request);
        }
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        if (request == null || request.name() == null || request.name().isBlank()) {
            throw new IllegalArgumentException("Column name must not be blank");
        }
        TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
        if (!schema.canAddColumns()) {
            throw new SecurityException(
                    "Table '" + schema.tableName() + "' does not allow ALTER TABLE ADD COLUMN");
        }

        String colName = request.name().trim();
        if (schema.findColumn(colName).isPresent()) {
            throw new IllegalArgumentException("Column already exists: " + colName);
        }

        boolean nullable = Boolean.TRUE.equals(request.nullable());
        String defaultVal = request.defaultValue() == null ? null : request.defaultValue().trim();
        if (!nullable && (defaultVal == null || defaultVal.isEmpty())) {
            throw new IllegalArgumentException(
                    "A default value is required when adding a NOT NULL column to an existing table");
        }

        String product;
        try (Connection conn = catalog.getConnection(datasourceId)) {
            product = conn.getMetaData().getDatabaseProductName();
        }
        boolean sqlite = product != null && product.toLowerCase().contains("sqlite");
        boolean postgres = product != null && product.toLowerCase().contains("postgresql");

        DatasheetType resolvedBase = (request.customType() != null && !request.customType().isBlank() && typeService != null)
                ? typeService.resolveBaseType(request.customType())
                : request.datasheetType();
        String sqlType = typeService != null
                ? typeService.resolveSqlColumnType(request.customType(), resolvedBase, sqlite, postgres)
                : mapSqlType(resolvedBase, sqlite, postgres);

        StringBuilder ddl = new StringBuilder("ALTER TABLE ")
                .append(quoteId(schema.tableName()))
                .append(" ADD COLUMN ")
                .append(quoteId(colName))
                .append(' ')
                .append(sqlType);
        if (!nullable) {
            ddl.append(" NOT NULL");
        }
        if (defaultVal != null && !defaultVal.isEmpty()) {
            ddl.append(" DEFAULT ").append(formatDefaultLiteral(resolvedBase, defaultVal, sqlite));
        }

        executeUpdate(datasourceId, ddl.toString());
        if (typeService != null && request.customType() != null && !request.customType().isBlank()) {
            typeService.assignColumnType(datasourceId, schema.tableName(), colName, request.customType());
        }
        return introspector.inspectTable(datasourceId, schema.tableName());
    }

    /**
     * Renames an existing modifiable SQL table via implicit Liquibase migration and returns the updated {@link TableMetadata}.
     */
    public TableMetadata renameTable(String datasourceId, String tableName, String newTableName) throws SQLException {
        if (migrationService != null) {
            return migrationService.renameTable(datasourceId, tableName, newTableName);
        }
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        if (newTableName == null || newTableName.isBlank()) {
            throw new IllegalArgumentException("newTableName must not be blank");
        }
        TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
        if (!schema.canAddColumns()) {
            throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
        }
        String target = newTableName.trim();
        for (String existing : introspector.listTables(datasourceId)) {
            if (existing.equalsIgnoreCase(target)) {
                throw new IllegalArgumentException("Target table already exists: " + target);
            }
        }
        String ddl = "ALTER TABLE " + quoteId(schema.tableName()) + " RENAME TO " + quoteId(target);
        executeUpdate(datasourceId, ddl);
        return introspector.inspectTable(datasourceId, target);
    }

    /**
     * Drops an existing modifiable SQL table via implicit Liquibase migration (with pre-drop archival).
     */
    public void dropTable(String datasourceId, String tableName) throws SQLException {
        if (migrationService != null) {
            migrationService.dropTable(datasourceId, tableName);
            return;
        }
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
        if (!schema.canAddColumns()) {
            throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
        }
        executeUpdate(datasourceId, "DROP TABLE " + quoteId(schema.tableName()));
    }

    /**
     * Renames a column on an existing modifiable SQL table via implicit Liquibase migration.
     */
    public TableMetadata renameColumn(String datasourceId, String tableName, String columnName, String newColumnName)
            throws SQLException {
        if (migrationService != null) {
            return migrationService.renameColumn(datasourceId, tableName, columnName, newColumnName);
        }
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        if (newColumnName == null || newColumnName.isBlank()) {
            throw new IllegalArgumentException("newColumnName must not be blank");
        }
        TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
        if (!schema.canAddColumns()) {
            throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
        }
        ColumnMetadata existing = schema.findColumn(columnName)
                .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + columnName));
        String target = newColumnName.trim();
        if (schema.findColumn(target).isPresent()) {
            throw new IllegalArgumentException("Column already exists: " + target);
        }
        String ddl = "ALTER TABLE " + quoteId(schema.tableName())
                + " RENAME COLUMN " + quoteId(existing.name()) + " TO " + quoteId(target);
        executeUpdate(datasourceId, ddl);
        return introspector.inspectTable(datasourceId, schema.tableName());
    }

    /**
     * Drops a non-primary-key column from an existing modifiable SQL table via implicit Liquibase migration.
     */
    public TableMetadata dropColumn(String datasourceId, String tableName, String columnName) throws SQLException {
        if (migrationService != null) {
            return migrationService.dropColumn(datasourceId, tableName, columnName);
        }
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
        if (!schema.canAddColumns()) {
            throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
        }
        ColumnMetadata existing = schema.findColumn(columnName)
                .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + columnName));
        if (existing.primaryKey()) {
            throw new IllegalArgumentException("Cannot drop primary key column: " + existing.name());
        }
        if (schema.columns().size() <= 1) {
            throw new IllegalArgumentException("Cannot drop the last remaining column of table: " + schema.tableName());
        }
        String ddl = "ALTER TABLE " + quoteId(schema.tableName()) + " DROP COLUMN " + quoteId(existing.name());
        executeUpdate(datasourceId, ddl);
        return introspector.inspectTable(datasourceId, schema.tableName());
    }

    /**
     * Adds a single-column or composite foreign key constraint via implicit Liquibase migration.
     */
    public TableMetadata addForeignKey(String datasourceId, String tableName, ForeignKeySpec spec) throws SQLException {
        if (migrationService == null) {
            throw new IllegalStateException("LiquibaseMigrationService is required for addForeignKey");
        }
        return migrationService.addForeignKey(datasourceId, tableName, spec);
    }

    /**
     * Drops an existing foreign key constraint via implicit Liquibase migration.
     */
    public TableMetadata dropForeignKey(String datasourceId, String tableName, String fkName) throws SQLException {
        if (migrationService == null) {
            throw new IllegalStateException("LiquibaseMigrationService is required for dropForeignKey");
        }
        return migrationService.dropForeignKey(datasourceId, tableName, fkName);
    }

    private static String mapSqlType(DatasheetType type, boolean sqlite, boolean postgres) {
        return DatasheetTypeService.mapBaseSqlType(type, sqlite, postgres);
    }

    private static String formatDefaultLiteral(DatasheetType type, String raw, boolean sqlite) {
        if (type == DatasheetType.INTEGER || type == DatasheetType.DECIMAL) {
            try {
                Double.parseDouble(raw);
                return raw;
            } catch (NumberFormatException ignored) {
                throw new IllegalArgumentException("Invalid numeric default value: " + raw);
            }
        }
        if (type == DatasheetType.BOOLEAN) {
            if ("true".equalsIgnoreCase(raw) || "1".equals(raw)) {
                return sqlite ? "1" : "TRUE";
            }
            if ("false".equalsIgnoreCase(raw) || "0".equals(raw)) {
                return sqlite ? "0" : "FALSE";
            }
            throw new IllegalArgumentException("Invalid boolean default value: " + raw);
        }
        if (type == DatasheetType.UUID) {
            UUID parsed = DatasheetTypeService.parseUuidOrNull(raw);
            if (parsed == null) {
                throw new IllegalArgumentException("Invalid UUID default value: " + raw);
            }
            return "'" + parsed + "'";
        }
        return "'" + raw.replace("'", "''") + "'";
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
        return meta.primaryKeyColumns().getFirst();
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
            if (col.datasheetType() == DatasheetType.UUID) {
                UUID parsed = DatasheetTypeService.parseUuidOrNull(s);
                return parsed != null ? parsed : value;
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
