package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Getter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Request payload dispatched to a {@link FormCodeBehindPlugin} for form lifecycle,
 * field, button, or custom events.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class FormEventRequest {

    public enum EventType {
        DESCRIBE,
        FORM_OPEN,
        FORM_LOAD,
        RECORD_CURRENT,
        RECORD_NEW,
        FIELD_CHANGE,
        FIELD_BLUR,
        WIDGET_CLICK,
        BEFORE_SAVE,
        AFTER_SAVE,
        BEFORE_DELETE,
        AFTER_DELETE,
        PARAMS_CHANGED,
        CUSTOM
    }

    private final EventType eventType;
    private final String formId;
    private final String datasourceId;
    private final String tableName;
    private final String widgetId;
    private final String fieldName;
    private final String handlerName;
    private final Object oldValue;
    private final Object newValue;
    private final Map<String, Object> values;
    private final Map<String, Object> originalValues;
    private final Map<String, Object> viewParams;
    private final Map<String, List<Map<String, Object>>> subforms;
    @JsonProperty("isNewRecord")
    private final boolean newRecord;
    @JsonProperty("isDirty")
    private final boolean dirty;
    private final int recordIndex;
    private final int recordCount;
    private final String primaryKey;
    private final Map<String, Object> config;
    private final Map<String, Object> payload;
    private final String transactionId;

    @Builder(toBuilder = true)
    @JsonCreator
    public FormEventRequest(
            @JsonProperty("eventType") EventType eventType,
            @JsonProperty("formId") String formId,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("tableName") String tableName,
            @JsonProperty("widgetId") String widgetId,
            @JsonProperty("fieldName") String fieldName,
            @JsonProperty("handlerName") String handlerName,
            @JsonProperty("oldValue") Object oldValue,
            @JsonProperty("newValue") Object newValue,
            @JsonProperty("values") Map<String, Object> values,
            @JsonProperty("originalValues") Map<String, Object> originalValues,
            @JsonProperty("viewParams") Map<String, Object> viewParams,
            @JsonProperty("subforms") Map<String, List<Map<String, Object>>> subforms,
            @JsonProperty("isNewRecord") Boolean isNewRecord,
            @JsonProperty("isDirty") Boolean isDirty,
            @JsonProperty("recordIndex") Integer recordIndex,
            @JsonProperty("recordCount") Integer recordCount,
            @JsonProperty("primaryKey") String primaryKey,
            @JsonProperty("config") Map<String, Object> config,
            @JsonProperty("payload") Map<String, Object> payload,
            @JsonProperty("transactionId") String transactionId) {
        this.eventType = eventType == null ? EventType.CUSTOM : eventType;
        this.formId = formId;
        this.datasourceId = datasourceId;
        this.tableName = tableName;
        this.widgetId = widgetId;
        this.fieldName = fieldName;
        this.handlerName = handlerName;
        this.oldValue = oldValue;
        this.newValue = newValue;
        this.values = unmodifiableCopy(values);
        this.originalValues = unmodifiableCopy(originalValues);
        this.viewParams = unmodifiableCopy(viewParams);
        this.subforms = copySubforms(subforms);
        this.newRecord = Boolean.TRUE.equals(isNewRecord);
        this.dirty = Boolean.TRUE.equals(isDirty);
        this.recordIndex = recordIndex == null ? 0 : recordIndex;
        this.recordCount = recordCount == null ? 0 : recordCount;
        this.primaryKey = primaryKey;
        this.config = unmodifiableCopy(config);
        this.payload = unmodifiableCopy(payload);
        this.transactionId = transactionId;
    }

    @JsonIgnore
    public Object getValue(String field) {
        if (field == null) {
            return null;
        }
        if (values.containsKey(field)) {
            return values.get(field);
        }
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(field)) {
                return entry.getValue();
            }
        }
        return null;
    }

    @JsonIgnore
    public String getStringValue(String field) {
        Object val = getValue(field);
        return val == null ? null : String.valueOf(val);
    }

    @JsonIgnore
    public Double getDoubleValue(String field) {
        Object val = getValue(field);
        if (val == null) {
            return null;
        }
        if (val instanceof Number n) {
            return n.doubleValue();
        }
        String str = String.valueOf(val).trim();
        if (str.isEmpty()) {
            return null;
        }
        try {
            return Double.parseDouble(str);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @JsonIgnore
    public Integer getIntValue(String field) {
        Object val = getValue(field);
        if (val == null) {
            return null;
        }
        if (val instanceof Number n) {
            return n.intValue();
        }
        String str = String.valueOf(val).trim();
        if (str.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(str);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @JsonIgnore
    public Boolean getBooleanValue(String field) {
        Object val = getValue(field);
        if (val == null) {
            return null;
        }
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof Number n) {
            return n.intValue() != 0;
        }
        String lower = String.valueOf(val).trim().toLowerCase();
        if ("true".equals(lower) || "1".equals(lower) || "yes".equals(lower)) {
            return Boolean.TRUE;
        }
        if ("false".equals(lower) || "0".equals(lower) || "no".equals(lower)) {
            return Boolean.FALSE;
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

    private static Map<String, Object> unmodifiableCopy(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static Map<String, List<Map<String, Object>>> copySubforms(Map<String, List<Map<String, Object>>> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<Map<String, Object>>> entry : source.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            List<Map<String, Object>> rows = entry.getValue();
            if (rows == null || rows.isEmpty()) {
                out.put(entry.getKey(), List.of());
            } else {
                List<Map<String, Object>> copiedRows = rows.stream()
                        .map(r -> r == null ? Collections.<String, Object>emptyMap()
                                : Collections.unmodifiableMap(new LinkedHashMap<>(r)))
                        .toList();
                out.put(entry.getKey(), copiedRows);
            }
        }
        return Collections.unmodifiableMap(out);
    }
}
