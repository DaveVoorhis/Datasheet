package org.reldb.datasheet.catalog;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.tx.TxBranchManager;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.util.SqlReadOnlyGuard;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Statement;
import java.sql.Struct;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Generic, DBMS-agnostic CRUD and parameterized query service over JDBC.
 */
@RequiredArgsConstructor
public class JdbcDataService {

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
                && meta.primaryKeyColumns().size() == 1
                && sortTerms.size() == 1
                && boundedOffset == 0
                && (cursor == null || PageCursor.MODE_KEYSET.equals(cursor.mode()));

        if (useKeyset) {
            SortTerm single = sortTerms.getFirst();
            return executeKeysetPage(
                    datasourceId, meta, boundedLimit, cursor,
                    single.col(), single.col().name(), single.dir(), pkMeta,
                    filterClause.toString(), filterParams,
                    totalCount, totalEstimated, trimmedFilter, mysql);
        }

        int effectiveOffset = (cursor != null && PageCursor.MODE_OFFSET.equals(cursor.mode()) && cursor.offset() != null)
                ? cursor.offset()
                : boundedOffset;
        return executeOffsetPage(
                datasourceId, meta, boundedLimit, effectiveOffset,
                sortTerms, meta.primaryKeyColumns().size() == 1 ? pkCol : null,
                filterClause.toString(), filterParams,
                totalCount, totalEstimated, trimmedFilter, mysql);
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
            String trimmedFilter,
            boolean mysql) throws SQLException {
        String pkCol = pkMeta.name();
        boolean sameAsPk = sortCol.equalsIgnoreCase(pkCol);
        boolean asc = "ASC".equals(sortDir);
        boolean movingPrev = cursor != null && PageCursor.DIR_PREV.equalsIgnoreCase(cursor.dir());

        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(quoteId(meta.tableName(), mysql));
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
            String qPk = quoteId(pkCol, mysql);

            if (sameAsPk) {
                predicates.add(qPk + " " + op + " ?");
                params.add(pkAnchor);
            } else {
                String qSort = quoteId(sortCol, mysql);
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
            sql.append(" ORDER BY ").append(quoteId(pkCol, mysql)).append(' ').append(orderDir);
        } else {
            sql.append(" ORDER BY CASE WHEN ").append(quoteId(sortCol, mysql)).append(" IS NULL THEN 1 ELSE 0 END ")
                    .append(nullRankDir)
                    .append(", ").append(quoteId(sortCol, mysql)).append(' ').append(orderDir)
                    .append(", ").append(quoteId(pkCol, mysql)).append(' ').append(orderDir);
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
            String trimmedFilter,
            boolean mysql) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(quoteId(meta.tableName(), mysql));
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
                String qCol = quoteId(colName, mysql);
                orderParts.add("CASE WHEN " + qCol + " IS NULL THEN 1 ELSE 0 END ASC, " + qCol + " " + term.dir());
            }
            if (pkCol != null && !hasPk) {
                orderParts.add(quoteId(pkCol, mysql) + " " + sortTerms.getFirst().dir());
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
        String escaped = filter.toLowerCase(Locale.ROOT)
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        String likePattern = "%" + escaped + "%";
        if (filterColumn != null && !filterColumn.isBlank()) {
            ColumnMetadata col = meta.findColumn(filterColumn)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown filter column: " + filterColumn));
            clauseOut.append("LOWER(CAST(").append(quoteId(col.name(), mysql)).append(" AS ").append(castType).append(")) LIKE ? ESCAPE '!'");
            paramsOut.add(likePattern);
            return;
        }
        List<String> parts = new ArrayList<>();
        for (ColumnMetadata col : meta.columns()) {
            if (col.datasheetType() == DatasheetType.BINARY) {
                continue;
            }
            parts.add("LOWER(CAST(" + quoteId(col.name(), mysql) + " AS " + castType + ")) LIKE ? ESCAPE '!'");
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
            boolean mysql = resolveProductName(datasourceId).contains("mysql")
                    || resolveProductName(datasourceId).contains("mariadb");
            StringBuilder sql = new StringBuilder("SELECT COUNT(*) AS cnt FROM ").append(quoteId(tableName, mysql));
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
        String product = catalog.getDatabaseProduct(datasourceId);
        return product == null ? "" : product.toLowerCase(Locale.ROOT);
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

        String sql = "SELECT * FROM " + quoteId(meta.tableName(), isMysql(datasourceId))
                + " WHERE " + quoteId(pkCol, isMysql(datasourceId)) + " = ?";
        QueryResult result = executeQueryWithTx(datasourceId, sql, txId, typedPk);
        return result.firstRow();
    }

    public Optional<Map<String, Object>> findByPrimaryKeyMap(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            String txId) throws SQLException {
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        boolean mysql = isMysql(datasourceId);
        List<String> whereParts = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        buildPrimaryKeyWhereClause(meta, pkValues, mysql, whereParts, params);
        String sql = "SELECT * FROM " + quoteId(meta.tableName(), mysql)
                + " WHERE " + String.join(" AND ", whereParts);
        QueryResult result = executeQueryWithTx(datasourceId, sql, txId, params.toArray());
        return result.firstRow();
    }

    public int updateRowByPrimaryKeyMap(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            Map<String, Object> updates,
            String txId) throws SQLException {
        return updateRowByPrimaryKeyMapIfMatches(datasourceId, tableName, pkValues, updates, null, txId);
    }

    public int updateRowByPrimaryKeyMapIfMatches(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            Map<String, Object> updates,
            Map<String, Object> expectedSnapshot,
            String txId) throws SQLException {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        if (updates == null || updates.isEmpty()) {
            return 0;
        }
        boolean mysql = isMysql(datasourceId);
        List<String> assignments = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        for (Map.Entry<String, Object> entry : updates.entrySet()) {
            ColumnMetadata col = meta.findColumn(entry.getKey())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + entry.getKey()));
            assignments.add(quoteId(col.name(), mysql) + " = ?");
            params.add(coerceValue(col, entry.getValue()));
        }
        List<String> whereParts = new ArrayList<>();
        buildPrimaryKeyWhereClause(meta, pkValues, mysql, whereParts, params);
        if (expectedSnapshot != null && !expectedSnapshot.isEmpty()) {
            Set<String> pkColsLower = new HashSet<>();
            for (String pkCol : meta.primaryKeyColumns()) {
                pkColsLower.add(pkCol.toLowerCase(Locale.ROOT));
            }
            appendSnapshotWherePredicates(meta, pkColsLower, expectedSnapshot, mysql, whereParts, params);
        }

        String sql = "UPDATE " + quoteId(meta.tableName(), mysql)
                + " SET " + String.join(", ", assignments)
                + " WHERE " + String.join(" AND ", whereParts);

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

    public int deleteRowByPrimaryKeyMap(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            String txId) throws SQLException {
        return deleteRowByPrimaryKeyMapIfMatches(datasourceId, tableName, pkValues, null, txId);
    }

    public int deleteRowByPrimaryKeyMapIfMatches(
            String datasourceId,
            String tableName,
            Map<String, Object> pkValues,
            Map<String, Object> expectedSnapshot,
            String txId) throws SQLException {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        boolean mysql = isMysql(datasourceId);
        List<String> whereParts = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        buildPrimaryKeyWhereClause(meta, pkValues, mysql, whereParts, params);
        if (expectedSnapshot != null && !expectedSnapshot.isEmpty()) {
            Set<String> pkColsLower = new HashSet<>();
            for (String pkCol : meta.primaryKeyColumns()) {
                pkColsLower.add(pkCol.toLowerCase(Locale.ROOT));
            }
            appendSnapshotWherePredicates(meta, pkColsLower, expectedSnapshot, mysql, whereParts, params);
        }

        String sql = "DELETE FROM " + quoteId(meta.tableName(), mysql)
                + " WHERE " + String.join(" AND ", whereParts);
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

    private static void buildPrimaryKeyWhereClause(
            TableMetadata meta,
            Map<String, Object> pkValues,
            boolean mysql,
            List<String> whereParts,
            List<Object> params) {
        if (meta.primaryKeyColumns().isEmpty()) {
            throw new IllegalArgumentException(
                    "Table '" + meta.tableName() + "' has no primary key; row-level addressing requires a primary key");
        }
        if (pkValues == null || pkValues.isEmpty()) {
            throw new IllegalArgumentException("Primary key values must not be empty for table '" + meta.tableName() + "'");
        }
        for (String pkCol : meta.primaryKeyColumns()) {
            Object rawVal = null;
            boolean found = false;
            for (Map.Entry<String, Object> entry : pkValues.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(pkCol)) {
                    rawVal = entry.getValue();
                    found = true;
                    break;
                }
            }
            if (!found || rawVal == null) {
                throw new IllegalArgumentException(
                        "Missing primary key value for column '" + pkCol + "' in table '" + meta.tableName() + "'");
            }
            whereParts.add(quoteId(pkCol, mysql) + " = ?");
            params.add(coerceValue(meta.findColumn(pkCol).orElse(null), rawVal));
        }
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

        boolean mysql = isMysql(datasourceId);
        List<String> colNames = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        for (Map.Entry<String, Object> entry : effectiveValues.entrySet()) {
            ColumnMetadata col = meta.findColumn(entry.getKey())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + entry.getKey()));
            colNames.add(quoteId(col.name(), mysql));
            params.add(coerceValue(col, entry.getValue()));
        }

        String placeholders = String.join(", ", colNames.stream().map(_ -> "?").toList());
        String sql = "INSERT INTO " + quoteId(meta.tableName(), mysql)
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
        return updateRowIfMatches(datasourceId, tableName, primaryKeyValue, updates, null, txId);
    }

    public int updateRowIfMatches(
            String datasourceId,
            String tableName,
            String primaryKeyValue,
            Map<String, Object> updates,
            Map<String, Object> expectedSnapshot,
            String txId) throws SQLException {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        String pkCol = requireSinglePrimaryKey(meta);
        if (updates == null || updates.isEmpty()) {
            return 0;
        }

        boolean mysql = isMysql(datasourceId);
        List<String> assignments = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        for (Map.Entry<String, Object> entry : updates.entrySet()) {
            ColumnMetadata col = meta.findColumn(entry.getKey())
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + entry.getKey()));
            assignments.add(quoteId(col.name(), mysql) + " = ?");
            params.add(coerceValue(col, entry.getValue()));
        }
        List<String> whereParts = new ArrayList<>();
        whereParts.add(quoteId(pkCol, mysql) + " = ?");
        params.add(coerceValue(meta.findColumn(pkCol).orElse(null), primaryKeyValue));
        if (expectedSnapshot != null && !expectedSnapshot.isEmpty()) {
            appendSnapshotWherePredicates(
                    meta, Set.of(pkCol.toLowerCase(Locale.ROOT)), expectedSnapshot, mysql, whereParts, params);
        }

        String sql = "UPDATE " + quoteId(meta.tableName(), mysql)
                + " SET " + String.join(", ", assignments)
                + " WHERE " + String.join(" AND ", whereParts);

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
        return deleteRowIfMatches(datasourceId, tableName, primaryKeyValue, null, txId);
    }

    public int deleteRowIfMatches(
            String datasourceId,
            String tableName,
            String primaryKeyValue,
            Map<String, Object> expectedSnapshot,
            String txId) throws SQLException {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
        TableMetadata meta = introspector.inspectTable(datasourceId, tableName);
        String pkCol = requireSinglePrimaryKey(meta);
        Object typedPk = coerceValue(meta.findColumn(pkCol).orElse(null), primaryKeyValue);

        boolean mysql = isMysql(datasourceId);
        List<String> whereParts = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        whereParts.add(quoteId(pkCol, mysql) + " = ?");
        params.add(typedPk);
        if (expectedSnapshot != null && !expectedSnapshot.isEmpty()) {
            appendSnapshotWherePredicates(
                    meta, Set.of(pkCol.toLowerCase(Locale.ROOT)), expectedSnapshot, mysql, whereParts, params);
        }

        String sql = "DELETE FROM " + quoteId(meta.tableName(), mysql)
                + " WHERE " + String.join(" AND ", whereParts);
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

    private static void appendSnapshotWherePredicates(
            TableMetadata meta,
            Set<String> skipColsLower,
            Map<String, Object> expectedSnapshot,
            boolean mysql,
            List<String> whereParts,
            List<Object> params) {
        for (Map.Entry<String, Object> entry : expectedSnapshot.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            ColumnMetadata col = meta.findColumn(key).orElse(null);
            if (col == null) {
                continue;
            }
            if (skipColsLower != null && skipColsLower.contains(col.name().toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (col.datasheetType() == DatasheetType.JSON) {
                continue;
            }
            Object val = entry.getValue();
            if (val == null) {
                whereParts.add(quoteId(col.name(), mysql) + " IS NULL");
                continue;
            }
            boolean skip = switch (val) {
                case byte[] _, Blob _, Clob _, Array _, Struct _ -> true;
                case Double d when d.isNaN() || d.isInfinite() -> true;
                case Float f when f.isNaN() || f.isInfinite() -> true;
                case String s when s.length() > 4096 -> true;
                default -> false;
            };
            if (skip) {
                continue;
            }
            whereParts.add(quoteId(col.name(), mysql) + " = ?");
            params.add(val);
        }
    }

    public QueryResult executeQuery(String datasourceId, String sql, Object... params) throws SQLException {
        return executeQueryWithTx(datasourceId, sql, null, params);
    }

    public QueryResult executeQueryWithTx(String datasourceId, String sql, String txId, Object... params) throws SQLException {
        boolean readOnly = catalog.getConfig(datasourceId).readOnly();
        if (readOnly) {
            SqlReadOnlyGuard.assertReadOnly(sql, "Datasource '" + datasourceId + "' is read-only");
        }
        boolean inTx = isTransactional(txId);
        Connection conn = acquireConnection(datasourceId, txId, false);
        String product = readOnly ? resolveProductName(datasourceId) : "";
        boolean sqlite = readOnly && product.contains("sqlite");
        boolean previousReadOnly = false;
        boolean changedReadOnly = false;
        try {
            if (readOnly) {
                if (sqlite) {
                    try (Statement st = conn.createStatement()) {
                        st.execute("PRAGMA query_only = ON");
                    }
                    changedReadOnly = true;
                } else {
                    try {
                        previousReadOnly = conn.isReadOnly();
                        if (!previousReadOnly) {
                            conn.setReadOnly(true);
                            changedReadOnly = true;
                        }
                    } catch (SQLException ignored) {
                        // Driver does not support setReadOnly after open
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                if (params != null) {
                    for (int i = 0; i < params.length; i++) {
                        ps.setObject(i + 1, params[i]);
                    }
                }
                try (ResultSet rs = ps.executeQuery()) {
                    return toQueryResult(rs);
                }
            }
        } finally {
            if (changedReadOnly) {
                if (sqlite) {
                    try (Statement st = conn.createStatement()) {
                        st.execute("PRAGMA query_only = OFF");
                    } catch (SQLException ignored) {
                    }
                } else {
                    try {
                        conn.setReadOnly(previousReadOnly);
                    } catch (SQLException ignored) {
                    }
                }
            }
            if (!inTx) {
                conn.close();
            }
        }
    }

    public void executeUpdate(String datasourceId, String sql, Object... params) throws SQLException {
        executeUpdateWithTx(datasourceId, sql, null, params);
    }

    public int executeUpdateWithTx(String datasourceId, String sql, String txId, Object... params) throws SQLException {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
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

        String product = resolveProductName(datasourceId);
        boolean sqlite = product.contains("sqlite");
        boolean postgres = product.contains("postgresql");
        boolean mysql = product.contains("mysql") || product.contains("mariadb");
        boolean h2 = product.contains("h2");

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
            StringBuilder def = new StringBuilder(quoteId(col.name().trim(), mysql)).append(' ');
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
                        ? typeService.resolveSqlColumnType(col.customType(), resolvedBase, sqlite, postgres, h2)
                        : mapSqlType(resolvedBase, sqlite, postgres, h2);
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
            String pkList = String.join(", ", pkCols.stream().map(c -> quoteId(c.trim(), mysql)).toList());
            colDefs.add("PRIMARY KEY (" + pkList + ")");
        }

        for (CreateTableRequest.ColumnSpec col : request.columns()) {
            CreateTableRequest.ColumnReferenceSpec ref = col.references();
            if (ref != null && ref.table() != null && !ref.table().isBlank()
                    && ref.column() != null && !ref.column().isBlank()) {
                StringBuilder fk = new StringBuilder();
                if (ref.name() != null && !ref.name().isBlank()) {
                    fk.append("CONSTRAINT ").append(quoteId(ref.name().trim(), mysql)).append(' ');
                }
                fk.append("FOREIGN KEY (").append(quoteId(col.name().trim(), mysql)).append(") REFERENCES ")
                        .append(quoteId(ref.table().trim(), mysql))
                        .append(" (").append(quoteId(ref.column().trim(), mysql)).append(')');
                appendReferentialAction(fk, "ON DELETE", ref.onDelete());
                appendReferentialAction(fk, "ON UPDATE", ref.onUpdate());
                colDefs.add(fk.toString());
            }
        }
        for (ForeignKeySpec fkSpec : request.foreignKeys()) {
            if (fkSpec == null || fkSpec.columns().isEmpty() || fkSpec.referencedColumns().isEmpty()
                    || fkSpec.referencedTable() == null || fkSpec.referencedTable().isBlank()) {
                continue;
            }
            StringBuilder fk = new StringBuilder();
            if (fkSpec.name() != null && !fkSpec.name().isBlank()) {
                fk.append("CONSTRAINT ").append(quoteId(fkSpec.name().trim(), mysql)).append(' ');
            }
            fk.append("FOREIGN KEY (")
                    .append(String.join(", ", fkSpec.columns().stream().map(c -> quoteId(c.trim(), mysql)).toList()))
                    .append(") REFERENCES ").append(quoteId(fkSpec.referencedTable().trim(), mysql))
                    .append(" (")
                    .append(String.join(", ", fkSpec.referencedColumns().stream().map(c -> quoteId(c.trim(), mysql)).toList()))
                    .append(')');
            appendReferentialAction(fk, "ON DELETE", fkSpec.onDelete());
            appendReferentialAction(fk, "ON UPDATE", fkSpec.onUpdate());
            colDefs.add(fk.toString());
        }

        String ddl = "CREATE TABLE " + quoteId(tableName, mysql) + " (\n    "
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

        String product = resolveProductName(datasourceId);
        boolean sqlite = product.contains("sqlite");
        boolean postgres = product.contains("postgresql");
        boolean mysql = product.contains("mysql") || product.contains("mariadb");
        boolean h2 = product.contains("h2");

        DatasheetType resolvedBase = (request.customType() != null && !request.customType().isBlank() && typeService != null)
                ? typeService.resolveBaseType(request.customType())
                : request.datasheetType();
        String sqlType = typeService != null
                ? typeService.resolveSqlColumnType(request.customType(), resolvedBase, sqlite, postgres, h2)
                : mapSqlType(resolvedBase, sqlite, postgres, h2);

        StringBuilder ddl = new StringBuilder("ALTER TABLE ")
                .append(quoteId(schema.tableName(), mysql))
                .append(" ADD COLUMN ")
                .append(quoteId(colName, mysql))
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
        boolean mysql = isMysql(datasourceId);
        String ddl = "ALTER TABLE " + quoteId(schema.tableName(), mysql) + " RENAME TO " + quoteId(target, mysql);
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
        executeUpdate(datasourceId, "DROP TABLE " + quoteId(schema.tableName(), isMysql(datasourceId)));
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
        boolean mysql = isMysql(datasourceId);
        String ddl = "ALTER TABLE " + quoteId(schema.tableName(), mysql)
                + " RENAME COLUMN " + quoteId(existing.name(), mysql) + " TO " + quoteId(target, mysql);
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
        boolean mysql = isMysql(datasourceId);
        String ddl = "ALTER TABLE " + quoteId(schema.tableName(), mysql) + " DROP COLUMN " + quoteId(existing.name(), mysql);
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

    private static String mapSqlType(DatasheetType type, boolean sqlite, boolean postgres, boolean h2) {
        return DatasheetTypeService.mapBaseSqlType(type, sqlite, postgres, h2);
    }

    private static void appendReferentialAction(StringBuilder fk, String clause, String rawAction) {
        if (rawAction == null || rawAction.isBlank()) {
            return;
        }
        String norm = rawAction.trim().toUpperCase(Locale.ROOT).replace('_', ' ');
        switch (norm) {
            case "CASCADE", "SET NULL", "SET DEFAULT", "RESTRICT", "NO ACTION" ->
                    fk.append(' ').append(clause).append(' ').append(norm);
            default -> throw new IllegalArgumentException("Unsupported foreign key action: " + rawAction);
        }
    }

    private boolean isMysql(String datasourceId) throws SQLException {
        String p = resolveProductName(datasourceId);
        return p.contains("mysql") || p.contains("mariadb");
    }

    private static String formatDefaultLiteral(DatasheetType type, String raw, boolean sqlite) {
        if (type == DatasheetType.INTEGER || type == DatasheetType.DECIMAL) {
            try {
                BigDecimal bd = new BigDecimal(raw);
                if (type == DatasheetType.INTEGER) {
                    return bd.toBigIntegerExact().toString();
                }
                return bd.toPlainString();
            } catch (NumberFormatException | ArithmeticException ignored) {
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

    public static Object materializeJdbcValue(Object raw) throws SQLException {
        return switch (raw) {
            case null -> null;
            case Clob clob -> {
                try {
                    long len = clob.length();
                    yield len <= 0 ? "" : clob.getSubString(1, (int) Math.min(len, Integer.MAX_VALUE));
                } finally {
                    try {
                        clob.free();
                    } catch (SQLException | AbstractMethodError | UnsupportedOperationException ignored) {
                    }
                }
            }
            case Blob blob -> {
                try {
                    long len = blob.length();
                    yield len <= 0 ? new byte[0] : blob.getBytes(1, (int) Math.min(len, Integer.MAX_VALUE));
                } finally {
                    try {
                        blob.free();
                    } catch (SQLException | AbstractMethodError | UnsupportedOperationException ignored) {
                    }
                }
            }
            case SQLXML xml -> {
                try {
                    yield xml.getString();
                } finally {
                    try {
                        xml.free();
                    } catch (SQLException | AbstractMethodError | UnsupportedOperationException ignored) {
                    }
                }
            }
            case Array array -> {
                try {
                    yield array.getArray();
                } finally {
                    try {
                        array.free();
                    } catch (SQLException | AbstractMethodError | UnsupportedOperationException ignored) {
                    }
                }
            }
            default -> raw;
        };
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
                row.put(columns.get(i - 1), materializeJdbcValue(rs.getObject(i)));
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
        if (meta.primaryKeyColumns().size() != 1) {
            throw new IllegalArgumentException(
                    "Table '" + meta.tableName() + "' has a composite primary key " + meta.primaryKeyColumns()
                            + "; single-column row addressing is not supported");
        }
        return meta.primaryKeyColumns().getFirst();
    }

    private static Object coerceValue(ColumnMetadata col, Object value) {
        if (value == null || col == null) {
            return value;
        }
        if (value instanceof String s) {
            String trimmed = s.trim();
            DatasheetType dt = col.datasheetType();
            if (dt == DatasheetType.INTEGER) {
                try {
                    return Long.parseLong(trimmed);
                } catch (NumberFormatException ignored) {
                    return value;
                }
            }
            if (dt == DatasheetType.DECIMAL) {
                try {
                    return new BigDecimal(trimmed);
                } catch (NumberFormatException ignored) {
                    return value;
                }
            }
            if (dt == DatasheetType.BOOLEAN) {
                if ("true".equalsIgnoreCase(trimmed) || "1".equals(trimmed)) return Boolean.TRUE;
                if ("false".equalsIgnoreCase(trimmed) || "0".equals(trimmed)) return Boolean.FALSE;
                return value;
            }
            if (dt == DatasheetType.DATE) {
                try {
                    String datePart = trimmed.length() >= 10 ? trimmed.substring(0, 10) : trimmed;
                    return Date.valueOf(LocalDate.parse(datePart));
                } catch (Exception ignored) {
                    return value;
                }
            }
            if (dt == DatasheetType.TIMESTAMP) {
                try {
                    if (trimmed.endsWith("Z") || trimmed.matches(".*[+-]\\d{2}:\\d{2}$")) {
                        return Timestamp.from(OffsetDateTime.parse(trimmed).toInstant());
                    }
                    String iso = trimmed.replace(' ', 'T');
                    return Timestamp.valueOf(LocalDateTime.parse(iso));
                } catch (Exception ignored) {
                    try {
                        return Timestamp.from(Instant.parse(trimmed));
                    } catch (Exception ignored2) {
                        return value;
                    }
                }
            }
            if (dt == DatasheetType.UUID) {
                UUID parsed = DatasheetTypeService.parseUuidOrNull(trimmed);
                return parsed != null ? parsed : value;
            }
        }
        return value;
    }

    static String quoteId(String identifier, boolean mysql) {
        if (identifier == null || identifier.isBlank() || identifier.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid SQL identifier: " + identifier);
        }
        if (mysql) {
            return "`" + identifier.replace("`", "``") + "`";
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
