package org.reldb.datasheet.mcp;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent audit record for an MCP {@code tools/call} invocation or failed {@code resources/read}.
 */
public record McpAuditRecord(
        String eventId,
        long eventTimeMs,
        String timestampUtc,
        String transport,
        String siteId,
        String datasheetId,
        String principal,
        String clientName,
        String toolName,
        String targetUri,
        String argumentsRedacted,
        String hookStatus,
        String hookMessage,
        String outcome,
        long durationMs) {

    public static final String HOOK_NONE = "NONE";
    public static final String HOOK_APPROVED = "APPROVED";
    public static final String HOOK_REJECTED = "REJECTED";

    public static final String OUTCOME_OK = "OK";
    public static final String OUTCOME_DENIED = "DENIED";
    public static final String OUTCOME_ERROR = "ERROR";

    public Map<String, Object> toRowMap() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("event_id", eventId);
        row.put("timestamp_utc", timestampUtc);
        row.put("transport", transport);
        row.put("site_id", siteId);
        row.put("datasheet_id", datasheetId);
        row.put("principal", principal);
        row.put("client_name", clientName);
        row.put("tool_name", toolName);
        row.put("target_uri", targetUri);
        row.put("arguments_redacted", argumentsRedacted);
        row.put("hook_status", hookStatus);
        row.put("hook_message", hookMessage);
        row.put("outcome", outcome);
        row.put("duration_ms", durationMs);
        return row;
    }
}
