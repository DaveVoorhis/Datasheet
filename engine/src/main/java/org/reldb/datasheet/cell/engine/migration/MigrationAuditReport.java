package org.reldb.datasheet.cell.engine.migration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Audit report analyzing a datasource's Liquibase changelog prior to deployment,
 * flagging destructive drop+re-add reversion pairs and redundant no-op pairs.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record MigrationAuditReport(
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("totalChanges") int totalChanges,
        @JsonProperty("activeChanges") int activeChanges,
        @JsonProperty("destructiveReversionRisks") int destructiveReversionRisks,
        @JsonProperty("noopPairs") int noopPairs,
        @JsonProperty("safeToDeploy") boolean safeToDeploy,
        @JsonProperty("issues") List<AuditIssue> issues,
        @JsonProperty("recommendedAction") String recommendedAction) {

    @JsonCreator
    public MigrationAuditReport {
        issues = issues == null ? List.of() : List.copyOf(issues);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AuditIssue(
            @JsonProperty("severity") String severity,
            @JsonProperty("issueCode") String issueCode,
            @JsonProperty("originalChangeId") String originalChangeId,
            @JsonProperty("revertingChangeId") String revertingChangeId,
            @JsonProperty("operationSummary") String operationSummary,
            @JsonProperty("tableName") String tableName,
            @JsonProperty("columnName") String columnName,
            @JsonProperty("message") String message,
            @JsonProperty("canPrune") boolean canPrune) {
        @JsonCreator
        public AuditIssue {
        }
    }
}
