package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Describes a data or grid event dispatched to a {@link CellPlugin}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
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

    public static Builder builder() {
        return new Builder();
    }

    public EventType getEventType() {
        return eventType;
    }

    public String getDatasourceId() {
        return datasourceId;
    }

    public String getTableName() {
        return tableName;
    }

    public String getRowKey() {
        return rowKey;
    }

    public String getColumnName() {
        return columnName;
    }

    public CellValue getOldValue() {
        return oldValue;
    }

    public CellValue getNewValue() {
        return newValue;
    }

    public Map<String, Object> getRow() {
        return row;
    }

    public String getTransactionId() {
        return transactionId;
    }

    public static final class Builder {
        private EventType eventType = EventType.UPDATE;
        private String datasourceId;
        private String tableName;
        private String rowKey;
        private String columnName;
        private CellValue oldValue = CellValue.empty();
        private CellValue newValue = CellValue.empty();
        private Map<String, Object> row = Collections.emptyMap();
        private String transactionId;

        public Builder eventType(EventType eventType) {
            this.eventType = eventType;
            return this;
        }

        public Builder datasourceId(String datasourceId) {
            this.datasourceId = datasourceId;
            return this;
        }

        public Builder tableName(String tableName) {
            this.tableName = tableName;
            return this;
        }

        public Builder rowKey(String rowKey) {
            this.rowKey = rowKey;
            return this;
        }

        public Builder columnName(String columnName) {
            this.columnName = columnName;
            return this;
        }

        public Builder oldValue(Object value) {
            this.oldValue = CellValue.of(value);
            return this;
        }

        public Builder newValue(Object value) {
            this.newValue = CellValue.of(value);
            return this;
        }

        public Builder row(Map<String, Object> row) {
            this.row = row;
            return this;
        }

        public Builder transactionId(String transactionId) {
            this.transactionId = transactionId;
            return this;
        }

        public TriggerEvent build() {
            return new TriggerEvent(
                    eventType, datasourceId, tableName, rowKey,
                    columnName, oldValue, newValue, row, transactionId);
        }
    }
}
