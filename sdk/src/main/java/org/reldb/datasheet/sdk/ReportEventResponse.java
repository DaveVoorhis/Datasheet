package org.reldb.datasheet.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Response returned by a {@link ReportCodeBehindPlugin#handleReportEvent(ReportEventRequest)} invocation.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ReportEventResponse {

    private final int statusCode;
    private final boolean cancel;
    private final String error;
    private final String message;
    private final String messageLevel;
    private final Map<String, String> setViewParams;
    private final String overrideFilter;
    private final String titleOverride;
    private final String subtitleOverride;
    private final List<Map<String, Object>> rows;
    private final Map<String, String> headerOverrides;
    private final Map<String, String> footerOverrides;
    private final String summaryBarLabelOverride;
    private final Map<String, Map<String, String>> sectionOverrides;
    private final Map<String, Object> extraVariables;
    private final Object output;
    private final String description;
    private final List<String> supportedEvents;
    private final List<String> handlers;

    @Builder(toBuilder = true)
    @JsonCreator
    public ReportEventResponse(
            @JsonProperty("statusCode") int statusCode,
            @JsonProperty("cancel") boolean cancel,
            @JsonProperty("error") String error,
            @JsonProperty("message") String message,
            @JsonProperty("messageLevel") String messageLevel,
            @JsonProperty("setViewParams") Map<String, String> setViewParams,
            @JsonProperty("overrideFilter") String overrideFilter,
            @JsonProperty("titleOverride") String titleOverride,
            @JsonProperty("subtitleOverride") String subtitleOverride,
            @JsonProperty("rows") List<Map<String, Object>> rows,
            @JsonProperty("headerOverrides") Map<String, String> headerOverrides,
            @JsonProperty("footerOverrides") Map<String, String> footerOverrides,
            @JsonProperty("summaryBarLabelOverride") String summaryBarLabelOverride,
            @JsonProperty("sectionOverrides") Map<String, Map<String, String>> sectionOverrides,
            @JsonProperty("extraVariables") Map<String, Object> extraVariables,
            @JsonProperty("output") Object output,
            @JsonProperty("description") String description,
            @JsonProperty("supportedEvents") List<String> supportedEvents,
            @JsonProperty("handlers") List<String> handlers) {
        this.statusCode = statusCode <= 0 ? 200 : statusCode;
        this.cancel = cancel;
        this.error = error;
        this.message = message;
        this.messageLevel = messageLevel;
        this.setViewParams = nullableUnmodifiableStringMap(setViewParams);
        this.overrideFilter = overrideFilter;
        this.titleOverride = titleOverride;
        this.subtitleOverride = subtitleOverride;
        this.rows = nullableUnmodifiableRows(rows);
        this.headerOverrides = nullableUnmodifiableStringMap(headerOverrides);
        this.footerOverrides = nullableUnmodifiableStringMap(footerOverrides);
        this.summaryBarLabelOverride = summaryBarLabelOverride;
        this.sectionOverrides = nullableUnmodifiableSectionMap(sectionOverrides);
        this.extraVariables = nullableUnmodifiableObjectMap(extraVariables);
        this.output = output;
        this.description = description;
        this.supportedEvents = supportedEvents == null ? null : Collections.unmodifiableList(new ArrayList<>(supportedEvents));
        this.handlers = handlers == null ? null : Collections.unmodifiableList(new ArrayList<>(handlers));
    }

    public static ReportEventResponse ok() {
        return ReportEventResponse.builder().statusCode(200).build();
    }

    public static ReportEventResponse message(String msg) {
        return message(msg, "info");
    }

    public static ReportEventResponse message(String msg, String level) {
        return ReportEventResponse.builder()
                .statusCode(200)
                .message(msg)
                .messageLevel(level == null || level.isBlank() ? "info" : level)
                .build();
    }

    public static ReportEventResponse cancel(String reason) {
        return ReportEventResponse.builder()
                .statusCode(200)
                .cancel(true)
                .error(reason)
                .message(reason)
                .messageLevel("error")
                .build();
    }

    public static ReportEventResponse error(int statusCode, String message) {
        String safe = message == null ? "" : message;
        return ReportEventResponse.builder()
                .statusCode(statusCode <= 0 ? 500 : statusCode)
                .cancel(true)
                .error(safe)
                .message(safe)
                .messageLevel("error")
                .build();
    }

    public static ReportEventResponse withRows(List<Map<String, Object>> rows) {
        return ReportEventResponse.builder()
                .statusCode(200)
                .rows(rows == null ? List.of() : rows)
                .build();
    }

    public static ReportEventResponse describe(
            String description,
            List<String> supportedEvents,
            List<String> handlers) {
        return ReportEventResponse.builder()
                .statusCode(200)
                .description(description)
                .supportedEvents(supportedEvents == null ? List.of() : supportedEvents)
                .handlers(handlers == null ? List.of() : handlers)
                .build();
    }

    @JsonIgnore
    public boolean isSuccess() {
        return statusCode >= 200 && statusCode < 300;
    }

    private static Map<String, String> nullableUnmodifiableStringMap(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return null;
        }
        Map<String, String> copy = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null) {
                copy.put(k, v);
            }
        });
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Object> nullableUnmodifiableObjectMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return null;
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static List<Map<String, Object>> nullableUnmodifiableRows(List<Map<String, Object>> source) {
        if (source == null) {
            return null;
        }
        List<Map<String, Object>> copy = new ArrayList<>(source.size());
        for (Map<String, Object> row : source) {
            if (row == null || row.isEmpty()) {
                copy.add(Collections.emptyMap());
            } else {
                copy.add(Collections.unmodifiableMap(new LinkedHashMap<>(row)));
            }
        }
        return Collections.unmodifiableList(copy);
    }

    private static Map<String, Map<String, String>> nullableUnmodifiableSectionMap(
            Map<String, Map<String, String>> source) {
        if (source == null || source.isEmpty()) {
            return null;
        }
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        source.forEach((sectionId, fields) -> {
            if (sectionId != null && fields != null && !fields.isEmpty()) {
                out.put(sectionId, Collections.unmodifiableMap(new LinkedHashMap<>(fields)));
            }
        });
        return out.isEmpty() ? null : Collections.unmodifiableMap(out);
    }
}
