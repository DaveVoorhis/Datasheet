package org.reldb.datasheet.cell.engine.execution;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Binds a table (and optionally a specific column) to a versioned {@code CellPlugin}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PluginHook(
        @JsonProperty("hookId") String hookId,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("columnName") String columnName,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("className") String className,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("runtime") String runtime) {

    @JsonCreator
    public PluginHook {
        if (datasourceId == null || datasourceId.isBlank()) {
            throw new IllegalArgumentException("PluginHook datasourceId must not be blank");
        }
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("PluginHook tableName must not be blank");
        }
    }

    public boolean matches(String dsId, String table, String column) {
        if (!datasourceId.equalsIgnoreCase(dsId)
                || !tableName.equalsIgnoreCase(table)) {
            return false;
        }
        return columnName == null || columnName.isBlank()
                || columnName.equalsIgnoreCase(column);
    }
}
