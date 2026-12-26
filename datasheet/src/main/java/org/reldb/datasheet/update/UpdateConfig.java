package org.reldb.datasheet.update;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.util.GroupPathSupport;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative definition of an Update ({@code updates/<id>}, URI {@code ds://<siteId>/updates/<id>})
 * that reads rows from any source datasource (SQL, REST, linked {@code ds://}, Programmatic,
 * File, Git, View, or System) and performs an {@link UpdateOperation#INSERT},
 * {@link UpdateOperation#MERGE}, or {@link UpdateOperation#DELETE} against a specified
 * writeable target datasource.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record UpdateConfig(
        @JsonProperty("id") String id,
        @JsonProperty("operation") UpdateOperation operation,
        @JsonProperty("sourceDatasourceId") String sourceDatasourceId,
        @JsonProperty("sourceTableName") String sourceTableName,
        @JsonProperty("sourceParams") Map<String, String> sourceParams,
        @JsonProperty("targetDatasourceId") String targetDatasourceId,
        @JsonProperty("targetTableName") String targetTableName,
        @JsonProperty("columnMappings") Map<String, String> columnMappings,
        @JsonProperty("keyColumns") List<String> keyColumns,
        @JsonProperty("continueOnError") boolean continueOnError,
        @JsonProperty("description") String description,
        @JsonProperty("group") String group) {

    public static final String DATASOURCE_ID = "updates";

    public enum UpdateOperation {
        INSERT,
        MERGE,
        DELETE
    }

    @JsonCreator
    public UpdateConfig {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Update name must not be blank");
        }
        if (operation == null) {
            throw new IllegalArgumentException("Update operation must be INSERT, MERGE, or DELETE");
        }
        if (sourceDatasourceId == null || sourceDatasourceId.isBlank()) {
            throw new IllegalArgumentException("Update sourceDatasourceId must not be blank");
        }
        if (sourceTableName == null || sourceTableName.isBlank()) {
            throw new IllegalArgumentException("Update sourceTableName must not be blank");
        }
        if (targetDatasourceId == null || targetDatasourceId.isBlank()) {
            throw new IllegalArgumentException("Update targetDatasourceId must not be blank");
        }
        if (targetTableName == null || targetTableName.isBlank()) {
            throw new IllegalArgumentException("Update targetTableName must not be blank");
        }
        id = normalizeId(id);
        sourceDatasourceId = sourceDatasourceId.trim();
        sourceTableName = sourceTableName.trim();
        sourceParams = normalizeStringMap(sourceParams);
        targetDatasourceId = targetDatasourceId.trim();
        targetTableName = targetTableName.trim();
        columnMappings = normalizeStringMap(columnMappings);
        if (keyColumns == null || keyColumns.isEmpty()) {
            keyColumns = List.of();
        } else {
            keyColumns = keyColumns.stream()
                    .filter(c -> c != null && !c.isBlank())
                    .map(String::trim)
                    .toList();
        }
        description = (description == null || description.isBlank()) ? null : description.trim();
        group = GroupPathSupport.normalizeGroup(group);
    }

    public UpdateConfig(
            String id,
            UpdateOperation operation,
            String sourceDatasourceId,
            String sourceTableName,
            Map<String, String> sourceParams,
            String targetDatasourceId,
            String targetTableName,
            Map<String, String> columnMappings,
            List<String> keyColumns,
            boolean continueOnError,
            String description) {
        this(id, operation, sourceDatasourceId, sourceTableName, sourceParams,
                targetDatasourceId, targetTableName, columnMappings, keyColumns, continueOnError, description, null);
    }

    private static Map<String, String> normalizeStringMap(Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> cleaned = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String k = entry.getKey() == null ? "" : entry.getKey().trim();
            String v = entry.getValue() == null ? "" : entry.getValue().trim();
            if (!k.isEmpty() && !v.isEmpty()) {
                cleaned.put(k, v);
            }
        }
        return cleaned.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(cleaned);
    }

    public UpdateConfig withSource(String canonicalSourceDs, String canonicalSourceTable) {
        return new UpdateConfig(
                id, operation, canonicalSourceDs, canonicalSourceTable, sourceParams,
                targetDatasourceId, targetTableName, columnMappings, keyColumns, continueOnError, description, group);
    }

    public UpdateConfig withTarget(String canonicalTargetDs, String canonicalTargetTable) {
        return new UpdateConfig(
                id, operation, sourceDatasourceId, sourceTableName, sourceParams,
                canonicalTargetDs, canonicalTargetTable, columnMappings, keyColumns, continueOnError, description, group);
    }

    public UpdateConfig withId(String newId) {
        return new UpdateConfig(
                newId, operation, sourceDatasourceId, sourceTableName, sourceParams,
                targetDatasourceId, targetTableName, columnMappings, keyColumns, continueOnError, description, group);
    }

    public static String normalizeId(String id) {
        return id == null ? "" : id.trim();
    }
}
