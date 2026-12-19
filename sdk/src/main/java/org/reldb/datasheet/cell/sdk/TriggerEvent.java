package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Describes a data or grid event dispatched to a {@link CellPlugin}.
 */
@Getter
@EqualsAndHashCode
@ToString
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class TriggerEvent {

    public enum EventType {
        INSERT,
        UPDATE,
        DELETE,
        COMPUTE,
        CUSTOM
    }

    private final EventType eventType;
    private final String datasourceId;
    private final String tableName;
    private final String rowKey;
    private final String columnName;
    private final CellValue oldValue;
    private final CellValue newValue;
    private final Map<String, Object> row;
    private final String transactionId;

    @JsonCreator
    public TriggerEvent(
            @JsonProperty("eventType") EventType eventType,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("tableName") String tableName,
            @JsonProperty("rowKey") String rowKey,
            @JsonProperty("columnName") String columnName,
            @JsonProperty("oldValue") CellValue oldValue,
            @JsonProperty("newValue") CellValue newValue,
            @JsonProperty("row") Map<String, Object> row,
            @JsonProperty("transactionId") String transactionId) {
        this.eventType = eventType;
        this.datasourceId = datasourceId;
        this.tableName = tableName;
        this.rowKey = rowKey;
        this.columnName = columnName;
        this.oldValue = oldValue == null ? CellValue.empty() : oldValue;
        this.newValue = newValue == null ? CellValue.empty() : newValue;
        this.row = row == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(row));
        this.transactionId = transactionId;
    }

    public static TriggerEventBuilder builder() {
        return new TriggerEventBuilder();
    }

    public static final class TriggerEventBuilder {
        private EventType eventType = EventType.UPDATE;
        private String datasourceId;
        private String tableName;
        private String rowKey;
        private String columnName;
        private CellValue oldValue = CellValue.empty();
        private CellValue newValue = CellValue.empty();
        private Map<String, Object> row = Collections.emptyMap();
        private String transactionId;

        private TriggerEventBuilder() {
        }

        public TriggerEventBuilder eventType(EventType eventType) {
            this.eventType = eventType;
            return this;
        }

        public TriggerEventBuilder datasourceId(String datasourceId) {
            this.datasourceId = datasourceId;
            return this;
        }

        public TriggerEventBuilder tableName(String tableName) {
            this.tableName = tableName;
            return this;
        }

        public TriggerEventBuilder rowKey(String rowKey) {
            this.rowKey = rowKey;
            return this;
        }

        public TriggerEventBuilder columnName(String columnName) {
            this.columnName = columnName;
            return this;
        }

        public TriggerEventBuilder oldValue(Object value) {
            this.oldValue = value instanceof CellValue cv ? cv : CellValue.of(value);
            return this;
        }

        public TriggerEventBuilder newValue(Object value) {
            this.newValue = value instanceof CellValue cv ? cv : CellValue.of(value);
            return this;
        }

        public TriggerEventBuilder row(Map<String, Object> row) {
            this.row = row == null ? Collections.emptyMap() : row;
            return this;
        }

        public TriggerEventBuilder transactionId(String transactionId) {
            this.transactionId = transactionId;
            return this;
        }

        public TriggerEvent build() {
            return new TriggerEvent(
                    eventType, datasourceId, tableName, rowKey, columnName,
                    oldValue, newValue, row, transactionId);
        }
    }
}
