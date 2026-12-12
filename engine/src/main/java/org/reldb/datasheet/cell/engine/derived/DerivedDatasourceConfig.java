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
 * Declarative definition of a derived datasource produced from one or more existing datasources.
 *
 * <p>Mounted in the Cell as {@code derived:<id>} and backed either by live on-demand query evaluation
 * or a persisted SQLite materialization that can be refreshed and optionally edited.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record DerivedDatasourceConfig(
        @JsonProperty("id") String id,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("kind") DerivationKind kind,
        @JsonProperty("sourceDatasourceId") String sourceDatasourceId,
        @JsonProperty("inputs") List<DerivedInput> inputs,
        @JsonProperty("sql") String sql,
        @JsonProperty("primaryKeyColumn") String primaryKeyColumn,
        @JsonProperty("materialized") boolean materialized,
        @JsonProperty("editable") boolean editable,
        @JsonProperty("readOnly") boolean readOnly,
        @JsonProperty("description") String description,
        @JsonProperty("definitionMode") DerivedDefinitionMode definitionMode,
        @JsonProperty("graph") DerivedGraphSpec graph,
        @JsonProperty("qbe") DerivedQbeSpec qbe) {

    public enum DerivationKind {
        /** Runs {@code sql} directly against a single queryable {@code sourceDatasourceId}. */
        SQL_QUERY,
        /** Loads 1..N {@code inputs} from any datasources into SQLite and executes {@code sql}. */
        CROSS_SOURCE_SQL
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DerivedInput(
            @JsonProperty("alias") String alias,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("tableName") String tableName,
            @JsonProperty("queryParams") Map<String, String> queryParams) {

        @JsonCreator
        public DerivedInput {
            if (alias == null || alias.isBlank()) {
                throw new IllegalArgumentException("Derived input alias must not be blank");
            }
            if (datasourceId == null || datasourceId.isBlank()) {
                throw new IllegalArgumentException("Derived input datasourceId must not be blank");
            }
            if (tableName == null || tableName.isBlank()) {
                throw new IllegalArgumentException("Derived input tableName must not be blank");
            }
            alias = alias.trim();
            datasourceId = datasourceId.trim();
            tableName = tableName.trim();
            queryParams = (queryParams == null || queryParams.isEmpty())
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(queryParams));
        }
    }

    public DerivedDatasourceConfig(
            String id,
            String tableName,
            DerivationKind kind,
            String sourceDatasourceId,
            List<DerivedInput> inputs,
            String sql,
            String primaryKeyColumn,
            boolean materialized,
            boolean editable,
            boolean readOnly,
            String description) {
        this(id, tableName, kind, sourceDatasourceId, inputs, sql, primaryKeyColumn,
                materialized, editable, readOnly, description, DerivedDefinitionMode.SQL, null, null);
    }

    @JsonCreator
    public DerivedDatasourceConfig {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Derived datasource id must not be blank");
        }
        id = normalizeId(id);
        tableName = (tableName == null || tableName.isBlank()) ? "Data" : tableName.trim();
        kind = kind == null ? DerivationKind.SQL_QUERY : kind;
        sourceDatasourceId = (sourceDatasourceId == null || sourceDatasourceId.isBlank())
                ? null
                : sourceDatasourceId.trim();
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        definitionMode = definitionMode == null
                ? (graph != null ? DerivedDefinitionMode.GRAPH
                : (qbe != null ? DerivedDefinitionMode.QBE : DerivedDefinitionMode.SQL))
                : definitionMode;
        boolean hasVisualDef = (definitionMode == DerivedDefinitionMode.GRAPH && graph != null)
                || (definitionMode == DerivedDefinitionMode.QBE && qbe != null);
        if ((sql == null || sql.isBlank()) && !hasVisualDef) {
            throw new IllegalArgumentException("Derived datasource SQL must not be blank");
        }
        sql = sql == null ? "" : sql.trim();
        primaryKeyColumn = (primaryKeyColumn == null || primaryKeyColumn.isBlank())
                ? null
                : primaryKeyColumn.trim();
        description = (description == null || description.isBlank()) ? null : description.trim();
    }

    public DerivedDatasourceConfig withCompiledSql(
            DerivationKind compiledKind,
            String compiledSourceDsId,
            List<DerivedInput> compiledInputs,
            String compiledSql) {
        return new DerivedDatasourceConfig(
                id, tableName, compiledKind, compiledSourceDsId, compiledInputs, compiledSql,
                primaryKeyColumn, materialized, editable, readOnly, description,
                definitionMode, graph, qbe);
    }

    public String fullDatasourceId() {
        return "derived:" + id;
    }

    public boolean effectiveReadOnly() {
        return readOnly || !materialized || !editable;
    }

    public static String normalizeId(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        return trimmed.toLowerCase().startsWith("derived:")
                ? trimmed.substring("derived:".length())
                : trimmed;
    }
}
