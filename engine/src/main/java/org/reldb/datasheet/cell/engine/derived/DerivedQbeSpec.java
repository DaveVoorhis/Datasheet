package org.reldb.datasheet.cell.engine.derived;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Query-by-Example (QBE) definition for a derived datasource.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record DerivedQbeSpec(
        @JsonProperty("tables") List<QbeTable> tables,
        @JsonProperty("computedColumns") List<QbeComputedColumn> computedColumns,
        @JsonProperty("conditionBox") List<String> conditionBox,
        @JsonProperty("distinct") boolean distinct,
        @JsonProperty("limit") Integer limit) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QbeTable(
            @JsonProperty("id") String id,
            @JsonProperty("alias") String alias,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("tableName") String tableName,
            @JsonProperty("columns") List<String> columns,
            @JsonProperty("outerJoin") boolean outerJoin,
            @JsonProperty("rows") List<QbeRow> rows) {

        @JsonCreator
        public QbeTable {
            id = (id == null || id.isBlank()) ? "t1" : id.trim();
            alias = (alias == null || alias.isBlank()) ? "src" : alias.trim();
            datasourceId = datasourceId == null ? "" : datasourceId.trim();
            tableName = tableName == null ? "" : tableName.trim();
            columns = columns == null ? List.of() : List.copyOf(columns);
            rows = rows == null ? List.of() : List.copyOf(rows);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QbeRow(
            @JsonProperty("negated") boolean negated,
            @JsonProperty("cells") Map<String, String> cells) {

        @JsonCreator
        public QbeRow {
            cells = cells == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(cells));
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QbeComputedColumn(
            @JsonProperty("alias") String alias,
            @JsonProperty("expression") String expression,
            @JsonProperty("sort") String sort,
            @JsonProperty("include") Boolean include) {

        @JsonCreator
        public QbeComputedColumn {
            alias = alias == null ? "" : alias.trim();
            expression = expression == null ? "" : expression.trim();
            sort = (sort == null || sort.isBlank()) ? null : sort.trim().toUpperCase();
            include = include == null ? Boolean.TRUE : include;
        }
    }

    @JsonCreator
    public DerivedQbeSpec {
        tables = tables == null ? List.of() : List.copyOf(tables);
        computedColumns = computedColumns == null ? List.of() : List.copyOf(computedColumns);
        conditionBox = conditionBox == null ? List.of() : List.copyOf(conditionBox);
        if (limit != null && limit <= 0) {
            limit = null;
        }
    }
}
