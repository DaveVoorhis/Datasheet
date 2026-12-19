package org.reldb.datasheet.cell.engine.util;

import org.reldb.datasheet.cell.engine.catalog.PageCursor;
import org.reldb.datasheet.cell.sdk.QueryResult;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Shared in-memory filtering, total-order multi-type sorting, and offset/cursor pagination
 * engine for virtual grid providers and services.
 */
public final class InMemoryGridQueryEngine {

    public static final int DEFAULT_MAX_LIMIT = 1000;

    public record PagedResult<T>(
            QueryResult result,
            List<T> pageItems,
            int totalMatched,
            boolean hasMore) {
    }

    private InMemoryGridQueryEngine() {
    }

    public static PagedResult<Map<String, Object>> queryRows(
            List<String> columns,
            List<Map<String, Object>> rows,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) {
        return query(columns, rows, Function.identity(), limit, offset, rawCursor,
                sortBy, sortDir, filter, filterColumn, includeTotal, DEFAULT_MAX_LIMIT);
    }

    public static <T> PagedResult<T> query(
            List<String> columns,
            List<T> items,
            Function<T, Map<String, Object>> rowExtractor,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) {
        return query(columns, items, rowExtractor, limit, offset, rawCursor,
                sortBy, sortDir, filter, filterColumn, includeTotal, DEFAULT_MAX_LIMIT);
    }

    public static <T> PagedResult<T> query(
            List<String> columns,
            List<T> items,
            Function<T, Map<String, Object>> rowExtractor,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal,
            int maxLimit) {
        int safeLimit = Math.clamp(limit, 1, Math.max(1, maxLimit));
        int safeOffset = Math.max(0, offset);
        if (rawCursor != null && !rawCursor.isBlank()) {
            PageCursor cursor = PageCursor.decode(rawCursor);
            if (cursor != null && cursor.offset() != null) {
                safeOffset = Math.max(0, cursor.offset());
            }
        }

        List<T> working = new ArrayList<>(items == null ? List.of() : items);
        if (filter != null && !filter.isBlank()) {
            String needle = filter.trim().toLowerCase(Locale.ROOT);
            String colFilter = (filterColumn == null || filterColumn.isBlank()) ? null : filterColumn.trim();
            working.removeIf(item -> !matchesFilter(rowExtractor.apply(item), needle, colFilter));
        }

        if (sortBy != null && !sortBy.isBlank()) {
            String[] colTokens = sortBy.split(",");
            String[] dirTokens = sortDir == null ? new String[0] : sortDir.split(",");
            List<String> sortCols = new ArrayList<>();
            List<Boolean> sortDescs = new ArrayList<>();
            for (int i = 0; i < colTokens.length; i++) {
                String col = colTokens[i].trim();
                if (col.isEmpty()) {
                    continue;
                }
                String rawDir = i < dirTokens.length
                        ? dirTokens[i].trim()
                        : (dirTokens.length == 1 ? dirTokens[0].trim() : "ASC");
                sortCols.add(col);
                sortDescs.add("desc".equalsIgnoreCase(rawDir));
            }
            if (!sortCols.isEmpty()) {
                Comparator<T> cmp = (a, b) -> {
                    Map<String, Object> ra = rowExtractor.apply(a);
                    Map<String, Object> rb = rowExtractor.apply(b);
                    for (int i = 0; i < sortCols.size(); i++) {
                        String col = sortCols.get(i);
                        boolean desc = sortDescs.get(i);
                        Object va = findCaseInsensitive(ra, col);
                        Object vb = findCaseInsensitive(rb, col);
                        // Keep nulls at the bottom in both ASC and DESC orders.
                        if (va == null && vb == null) continue;
                        if (va == null) return 1;
                        if (vb == null) return -1;
                        int c = compareCellValues(va, vb);
                        if (c != 0) {
                            return desc ? -c : c;
                        }
                    }
                    return 0;
                };
                working.sort(cmp);
            }
        }

        int total = working.size();
        int from = Math.min(safeOffset, total);
        int to = Math.min(from + safeLimit, total);
        List<T> pageItems = List.copyOf(working.subList(from, to));
        List<Map<String, Object>> pageRows = pageItems.stream().map(rowExtractor).toList();
        boolean hasMore = to < total;
        boolean hasPrev = from > 0;
        String nextCursor = hasMore ? PageCursor.offset(to).encode() : null;
        String prevCursor = hasPrev ? PageCursor.offset(Math.max(0, from - safeLimit)).encode() : null;
        Long totalCount = includeTotal ? (long) total : null;

        QueryResult.PageInfo pageInfo = new QueryResult.PageInfo(
                safeLimit,
                hasMore,
                hasPrev,
                nextCursor,
                prevCursor,
                totalCount,
                false,
                (sortBy == null || sortBy.isBlank()) ? null : sortBy.trim(),
                (sortDir == null || sortDir.isBlank()) ? null : sortDir.trim().toLowerCase(Locale.ROOT),
                (filter == null || filter.isBlank()) ? null : filter.trim());
        QueryResult result = new QueryResult(columns, pageRows, pageInfo);
        return new PagedResult<>(result, pageItems, total, hasMore);
    }

    public static boolean matchesFilter(Map<String, Object> row, String filter, String filterColumn) {
        if (row == null) {
            return false;
        }
        String needle = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            return true;
        }
        if (filterColumn != null && !filterColumn.isBlank()) {
            Object val = findCaseInsensitive(row, filterColumn.trim());
            return val != null && String.valueOf(val).toLowerCase(Locale.ROOT).contains(needle);
        }
        for (Object val : row.values()) {
            if (val != null && String.valueOf(val).toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    public static Object findCaseInsensitive(Map<String, Object> row, String key) {
        if (row == null || key == null) {
            return null;
        }
        if (row.containsKey(key)) {
            return row.get(key);
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * Strict total-order comparator for heterogeneous cell values.
     * Rank classes prevent TimSort transitivity violations:
     * {@code Boolean (0) < Finite Number / numeric string (1) < Other String (2) < null (3)}.
     */
    public static int compareCellValues(Object a, Object b) {
        if (a == b) return 0;
        if (a == null) return 1;
        if (b == null) return -1;

        int rankA = typeRank(a);
        int rankB = typeRank(b);
        if (rankA != rankB) {
            return Integer.compare(rankA, rankB);
        }
        return switch (rankA) {
            case 0 -> Boolean.compare((Boolean) a, (Boolean) b);
            case 1 -> {
                BigDecimal da = tryFiniteBigDecimal(a);
                BigDecimal db = tryFiniteBigDecimal(b);
                yield (da != null && db != null) ? da.compareTo(db) : String.valueOf(a).compareToIgnoreCase(String.valueOf(b));
            }
            default -> String.valueOf(a).toLowerCase(Locale.ROOT)
                    .compareTo(String.valueOf(b).toLowerCase(Locale.ROOT));
        };
    }

    private static int typeRank(Object val) {
        if (val instanceof Boolean) {
            return 0;
        }
        if (tryFiniteBigDecimal(val) != null) {
            return 1;
        }
        return 2;
    }

    public static BigDecimal tryFiniteBigDecimal(Object val) {
        return switch (val) {
            case null -> null;
            case BigDecimal bd -> bd;
            case BigInteger bi -> new BigDecimal(bi);
            case Byte b -> BigDecimal.valueOf(b.longValue());
            case Short s -> BigDecimal.valueOf(s.longValue());
            case Integer i -> BigDecimal.valueOf(i.longValue());
            case Long l -> BigDecimal.valueOf(l);
            case Float f -> Float.isFinite(f) ? new BigDecimal(Float.toString(f)) : null;
            case Double d -> Double.isFinite(d) ? BigDecimal.valueOf(d) : null;
            case Number n -> {
                double d = n.doubleValue();
                yield Double.isFinite(d) ? new BigDecimal(n.toString()) : null;
            }
            case String s -> {
                String t = s.trim();
                if (t.isEmpty()) yield null;
                try {
                    yield new BigDecimal(t);
                } catch (NumberFormatException ignored) {
                    yield null;
                }
            }
            default -> null;
        };
    }
}
