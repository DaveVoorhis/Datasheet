package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * Append-only security &amp; authorization audit log event.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamAuditEvent(
        String id,
        long eventTime,
        String actorUserId,
        String actorSubject,
        String eventType,
        String resourceType,
        String resourceId,
        String action,
        String outcome,
        Map<String, Object> details,
        String ipAddress) {
}
