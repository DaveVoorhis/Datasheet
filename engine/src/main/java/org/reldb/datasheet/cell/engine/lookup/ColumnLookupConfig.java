package org.reldb.datasheet.cell.engine.lookup;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.cell.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.cell.sdk.LookupOption;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Persisted manual lookup configuration for a column on a Datasheet table/resource.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ColumnLookupConfig(
        @JsonProperty("id") String id,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("columnName") String columnName,
        @JsonProperty("sourceType") String sourceType,
        @JsonProperty("allowCustomValue") boolean allowCustomValue,
        @JsonProperty("targetDatasourceId") String targetDatasourceId,
        @JsonProperty("targetTable") String targetTable,
        @JsonProperty("valueColumn") String valueColumn,
        @JsonProperty("displayColumns") List<String> displayColumns,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("staticOptions") List<LookupOption> staticOptions) {

    private static final Set<String> VALID_TYPES = Set.of("STATIC", "TABLE", "CODE");

    @JsonCreator
    public ColumnLookupConfig {
        if (datasourceId == null || datasourceId.isBlank()) {
            throw new IllegalArgumentException("datasourceId must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("tableName must not be blank");
        }
        if (columnName == null || columnName.isBlank()) {
            throw new IllegalArgumentException("columnName must not be blank");
        }
        datasourceId = datasourceId.trim();
        tableName = tableName.trim();
        columnName = columnName.trim();
        sourceType = (sourceType == null || sourceType.isBlank())
                ? "STATIC"
                : sourceType.trim().toUpperCase(Locale.ROOT);
        if (!VALID_TYPES.contains(sourceType)) {
            throw new IllegalArgumentException("Invalid lookup sourceType '" + sourceType + "'. Expected: STATIC, TABLE, CODE");
        }
        id = (id == null || id.isBlank())
                ? "lkp:" + datasourceId + ":" + tableName + ":" + columnName
                : id.trim();
        displayColumns = displayColumns == null ? List.of() : displayColumns.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .toList();
        staticOptions = staticOptions == null ? List.of() : List.copyOf(staticOptions);
    }

    public ColumnLookupConfig withRefs(
            String nextDatasourceId,
            String nextTableName,
            String nextColumnName,
            String nextTargetDatasourceId,
            String nextTargetTable,
            String nextValueColumn,
            List<String> nextDisplayColumns,
            String nextGitRepo) {
        return new ColumnLookupConfig(
                null,
                nextDatasourceId,
                nextTableName,
                nextColumnName,
                sourceType,
                allowCustomValue,
                nextTargetDatasourceId,
                nextTargetTable,
                nextValueColumn,
                nextDisplayColumns,
                pluginName,
                runtime,
                nextGitRepo,
                gitCommitHash,
                staticOptions);
    }

    public ColumnLookupMetadata toMetadata() {
        return new ColumnLookupMetadata(
                id,
                columnName,
                sourceType,
                false,
                allowCustomValue,
                null,
                targetDatasourceId,
                targetTable,
                valueColumn,
                displayColumns,
                Map.of(),
                pluginName,
                runtime,
                gitRepo,
                gitCommitHash,
                staticOptions);
    }
}
