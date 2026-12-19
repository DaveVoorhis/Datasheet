package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Serializable, location-transparent tabular result set returned by {@link CellContext#executeQuery}
 * and paginated grid row endpoints.
 */
@Getter
@EqualsAndHashCode
@ToString
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class QueryResult {

    private final List<String> columns;
    private final List<Map<String, Object>> rows;
    private final PageInfo pageInfo;

    public QueryResult(List<String> columns, List<Map<String, Object>> rows) {
        this(columns, rows, null);
    }

    @JsonCreator
    public QueryResult(
            @JsonProperty("columns") List<String> columns,
            @JsonProperty("rows") List<Map<String, Object>> rows,
            @JsonProperty("pageInfo") PageInfo pageInfo) {
        this.columns = columns == null ? List.of() : List.copyOf(columns);
        this.rows = rows == null ? List.of() : rows.stream()
                .map(r -> r == null ? Collections.<String, Object>emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(r)))
                .toList();
        this.pageInfo = pageInfo;
    }

    public static QueryResult empty() {
        return new QueryResult(List.of(), List.of());
    }

    public int rowCount() {
        return rows.size();
    }

    @JsonIgnore
    public boolean isEmpty() {
        return rows.isEmpty();
    }

    public Optional<Map<String, Object>> firstRow() {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public CellValue getValue(int rowIndex, String columnName) {
        if (columnName == null) {
            return CellValue.empty();
        }
        Map<String, Object> row = rows.get(rowIndex);
        if (row.containsKey(columnName)) {
            return CellValue.of(row.get(columnName));
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(columnName)) {
                return CellValue.of(entry.getValue());
            }
        }
        return CellValue.empty();
    }

    /**
     * Cursor-based pagination, sorting, and filtering metadata attached to paginated grid responses.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PageInfo(
            @JsonProperty("limit") int limit,
            @JsonProperty("hasMore") boolean hasMore,
            @JsonProperty("hasPrev") boolean hasPrev,
            @JsonProperty("nextCursor") String nextCursor,
            @JsonProperty("prevCursor") String prevCursor,
            @JsonProperty("totalCount") Long totalCount,
            @JsonProperty("totalCountEstimated") boolean totalCountEstimated,
            @JsonProperty("sortBy") String sortBy,
            @JsonProperty("sortDir") String sortDir,
            @JsonProperty("filter") String filter) {
    }
}
