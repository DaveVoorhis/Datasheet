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
 * Request payload dispatched to a {@link ReportCodeBehindPlugin} for report lifecycle
 * events ({@code BEFORE_EXECUTE}, {@code TRANSFORM_ROWS}, {@code AFTER_EVALUATE}, {@code CUSTOM},
 * and {@code DESCRIBE}).
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ReportEventRequest {

    public enum EventType {
        DESCRIBE,
        BEFORE_EXECUTE,
        TRANSFORM_ROWS,
        AFTER_EVALUATE,
        CUSTOM
    }

    private final EventType eventType;
    private final String reportId;
    private final String reportTitle;
    private final String reportGroup;
    private final String datasourceId;
    private final String tableName;
    private final String outputFormat;
    private final Map<String, String> viewParams;
    private final String runtimeFilter;
    private final List<Map<String, Object>> rows;
    private final Map<String, Object> summary;
    private final Map<String, Object> config;
    private final Map<String, Object> payload;
    private final String transactionId;

    @Builder(toBuilder = true)
    @JsonCreator
    public ReportEventRequest(
            @JsonProperty("eventType") EventType eventType,
            @JsonProperty("reportId") String reportId,
            @JsonProperty("reportTitle") String reportTitle,
            @JsonProperty("reportGroup") String reportGroup,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("tableName") String tableName,
            @JsonProperty("outputFormat") String outputFormat,
            @JsonProperty("viewParams") Map<String, String> viewParams,
            @JsonProperty("runtimeFilter") String runtimeFilter,
            @JsonProperty("rows") List<Map<String, Object>> rows,
            @JsonProperty("summary") Map<String, Object> summary,
            @JsonProperty("config") Map<String, Object> config,
            @JsonProperty("payload") Map<String, Object> payload,
            @JsonProperty("transactionId") String transactionId) {
        this.eventType = eventType == null ? EventType.CUSTOM : eventType;
        this.reportId = reportId;
        this.reportTitle = reportTitle;
        this.reportGroup = reportGroup;
        this.datasourceId = datasourceId;
        this.tableName = tableName;
        this.outputFormat = outputFormat;
        this.viewParams = unmodifiableStringMap(viewParams);
        this.runtimeFilter = runtimeFilter;
        this.rows = unmodifiableRows(rows);
        this.summary = unmodifiableObjectMap(summary);
        this.config = unmodifiableObjectMap(config);
        this.payload = unmodifiableObjectMap(payload);
        this.transactionId = transactionId;
    }

    @JsonIgnore
    public String getParam(String key) {
        if (key == null) {
            return null;
        }
        if (viewParams.containsKey(key)) {
            return viewParams.get(key);
        }
        for (Map.Entry<String, String> entry : viewParams.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    @JsonIgnore
    public String configString(String key, String defaultVal) {
        if (key == null) {
            return defaultVal;
        }
        Object v = config.get(key);
        return v == null ? defaultVal : String.valueOf(v);
    }

    private static Map<String, String> unmodifiableStringMap(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> copy = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null) {
                copy.put(k, v);
            }
        });
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Object> unmodifiableObjectMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static List<Map<String, Object>> unmodifiableRows(List<Map<String, Object>> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyList();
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
}
