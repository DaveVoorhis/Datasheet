package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.Map;

/**
 * Outcome returned by a {@link CellPlugin#handleTrigger(TriggerEvent)} invocation.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ActionResponse {

    public enum Status {
        APPROVED,
        REJECTED,
        MODIFIED
    }

    private final Status status;
    private final String reason;
    private final Object modifiedValue;
    private final Map<String, Object> metadata;

    @JsonCreator
    public ActionResponse(
            @JsonProperty("status") Status status,
            @JsonProperty("reason") String reason,
            @JsonProperty("modifiedValue") Object modifiedValue,
            @JsonProperty("metadata") Map<String, Object> metadata) {
        this.status = status;
        this.reason = reason;
        this.modifiedValue = modifiedValue;
        this.metadata = metadata == null ? Collections.emptyMap() : Map.copyOf(metadata);
    }

    public static ActionResponse approve() {
        return new ActionResponse(Status.APPROVED, null, null, Collections.emptyMap());
    }

    public static ActionResponse reject(String reason) {
        return new ActionResponse(Status.REJECTED, reason, null, Collections.emptyMap());
    }

    public static ActionResponse modify(Object modifiedValue) {
        return new ActionResponse(Status.MODIFIED, null, modifiedValue, Collections.emptyMap());
    }

    public static ActionResponse modify(Object modifiedValue, String reason) {
        return new ActionResponse(Status.MODIFIED, reason, modifiedValue, Collections.emptyMap());
    }

    public Status getStatus() {
        return status;
    }

    @JsonIgnore
    public boolean isApproved() {
        return status == Status.APPROVED || status == Status.MODIFIED;
    }

    @JsonIgnore
    public boolean isRejected() {
        return status == Status.REJECTED;
    }

    @JsonIgnore
    public boolean isModified() {
        return status == Status.MODIFIED;
    }

    public String getReason() {
        return reason;
    }

    public Object getModifiedValue() {
        return modifiedValue;
    }

    public Map<String, Object> getMetadata() {
        return metadata;
    }
}
