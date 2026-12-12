package org.reldb.datasheet.cell.engine.migration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

/**
 * Immutable persisted metadata entry for a single Liquibase schema migration changeSet.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record SchemaChangeRecord(
        @JsonProperty("id") String id,
        @JsonProperty("author") String author,
        @JsonProperty("timestamp") String timestamp,
        @JsonProperty("operation") String operation,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("targetTableName") String targetTableName,
        @JsonProperty("columnName") String columnName,
        @JsonProperty("targetColumnName") String targetColumnName,
        @JsonProperty("foreignKeyName") String foreignKeyName,
        @JsonProperty("destructive") boolean destructive,
        @JsonProperty("reverted") boolean reverted,
        @JsonProperty("revertedById") String revertedById,
        @JsonProperty("revertsChangeId") String revertsChangeId,
        @JsonProperty("pruned") boolean pruned,
        @JsonProperty("archiveFile") String archiveFile,
        @JsonProperty("summary") String summary,
        @JsonProperty("details") Map<String, Object> details) {

    @JsonCreator
    public SchemaChangeRecord {
        author = (author == null || author.isBlank()) ? "datasheet" : author;
        details = details == null ? Map.of() : Map.copyOf(details);
    }

    public SchemaChangeRecord markReverted(String revertedById) {
        return new SchemaChangeRecord(
                id, author, timestamp, operation,
                tableName, targetTableName, columnName, targetColumnName, foreignKeyName,
                destructive, true, revertedById, revertsChangeId,
                pruned, archiveFile, summary, details);
    }

    public SchemaChangeRecord markPruned() {
        return new SchemaChangeRecord(
                id, author, timestamp, operation,
                tableName, targetTableName, columnName, targetColumnName, foreignKeyName,
                destructive, reverted, revertedById, revertsChangeId,
                true, archiveFile, summary, details);
    }
}
