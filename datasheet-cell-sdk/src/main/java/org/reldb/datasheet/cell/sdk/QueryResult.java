package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Serializable, location-transparent tabular result set returned by {@link CellContext#executeQuery}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class QueryResult {

    private final List<String> columns;
    private final List<Map<String, Object>> rows;

    @JsonCreator
    public QueryResult(
            @JsonProperty("columns") List<String> columns,
            @JsonProperty("rows") List<Map<String, Object>> rows) {
        this.columns = columns == null ? List.of() : List.copyOf(columns);
        this.rows = rows == null ? List.of() : rows.stream()
                .map(r -> Collections.unmodifiableMap(new LinkedHashMap<>(r)))
                .toList();
    }

    public static QueryResult empty() {
        return new QueryResult(List.of(), List.of());
    }

    public List<String> getColumns() {
        return columns;
    }

    public List<Map<String, Object>> getRows() {
        return rows;
    }

    public int rowCount() {
        return rows.size();
    }

    @JsonIgnore
    public boolean isEmpty() {
        return rows.isEmpty();
    }

    public Optional<Map<String, Object>> firstRow() {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public CellValue getValue(int rowIndex, String columnName) {
        Map<String, Object> row = rows.get(rowIndex);
        if (row.containsKey(columnName)) {
            return CellValue.of(row.get(columnName));
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(columnName)) {
                return CellValue.of(entry.getValue());
            }
        }
        return CellValue.empty();
    }
}
