package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unified description of a lookup facility (automatic FK-derived or manually configured) attached to a column.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ColumnLookupMetadata(
        @JsonProperty("id") String id,
        @JsonProperty("columnName") String columnName,
        @JsonProperty("sourceType") String sourceType,
        @JsonProperty("automatic") boolean automatic,
        @JsonProperty("allowCustomValue") boolean allowCustomValue,
        @JsonProperty("foreignKeyName") String foreignKeyName,
        @JsonProperty("targetDatasourceId") String targetDatasourceId,
        @JsonProperty("targetTable") String targetTable,
        @JsonProperty("valueColumn") String valueColumn,
        @JsonProperty("displayColumns") List<String> displayColumns,
        @JsonProperty("columnMappings") Map<String, String> columnMappings,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("staticOptions") List<LookupOption> staticOptions) {

    @JsonCreator
    public ColumnLookupMetadata {
        displayColumns = displayColumns == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(displayColumns));
        columnMappings = columnMappings == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(columnMappings));
        staticOptions = staticOptions == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(staticOptions));
    }
}
