package org.reldb.datasheet.pending;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persisted staged changeset awaiting human review/approval in the Operator Workbench or API.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record PendingChange(
        String changeId,
        String datasheetId,
        Status status,
        String createdAt,
        String expiresAt,
        String proposedBy,
        String clientName,
        String transport,
        String targetUri,
        String summary,
        String hookStatus,
        String hookMessage,
        List<ProposedOperation> operations,
        String reviewedBy,
        String reviewedAt,
        String reviewReason,
        Map<String, Object> commitResult) {

    public enum Status {
        PENDING,
        APPROVED,
        REJECTED,
        EXPIRED,
        CONFLICT
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProposedOperation(
            String operationType,
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> values,
            Map<String, Object> updates,
            Map<String, Object> beforeRow,
            Map<String, Object> afterRow,
            String expectedEtag,
            String methodOverride,
            String updateId,
            Map<String, Object> updateParams,
            String previewDigest,
            Map<String, Object> previewSummary) {

        public ProposedOperation(
                String operationType,
                String datasourceId,
                String tableName,
                String primaryKey,
                Map<String, Object> values,
                Map<String, Object> updates,
                Map<String, Object> beforeRow,
                Map<String, Object> afterRow,
                String expectedEtag,
                String methodOverride,
                String updateId,
                Map<String, Object> updateParams) {
            this(operationType, datasourceId, tableName, primaryKey, values, updates,
                    beforeRow, afterRow, expectedEtag, methodOverride, updateId, updateParams,
                    null, null);
        }
    }

    public PendingChange {
        operations = operations == null ? List.of() : List.copyOf(operations);
        status = status == null ? Status.PENDING : status;
    }

    public PendingChange withStatus(
            Status newStatus,
            String reviewedBy,
            String reviewedAt,
            String reviewReason,
            Map<String, Object> commitResult) {
        return new PendingChange(
                changeId, datasheetId, newStatus, createdAt, expiresAt,
                proposedBy, clientName, transport, targetUri, summary,
                hookStatus, hookMessage, operations,
                reviewedBy, reviewedAt, reviewReason, commitResult);
    }

    public Map<String, Object> toGridRow() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("change_id", changeId);
        row.put("status", status.name());
        row.put("created_at", createdAt);
        row.put("expires_at", expiresAt);
        row.put("proposed_by", proposedBy);
        row.put("client_name", clientName);
        row.put("transport", transport);
        row.put("target_uri", targetUri);
        row.put("operation_count", operations.size());
        row.put("summary", summary);
        row.put("hook_status", hookStatus);
        row.put("hook_message", hookMessage);
        row.put("reviewed_by", reviewedBy);
        row.put("reviewed_at", reviewedAt);
        row.put("review_reason", reviewReason);
        return row;
    }
}
