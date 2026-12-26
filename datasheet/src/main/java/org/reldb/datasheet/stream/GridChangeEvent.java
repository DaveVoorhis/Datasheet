package org.reldb.datasheet.stream;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.Map;

/**
 * Event emitted over SSE ({@code /datasheets/:dsId/api/v1/stream/events}) and WebSocket
 * ({@code /datasheets/:dsId/api/v1/ws/grid}) whenever grid data, schemas, endpoints, hooks,
 * datasheets, or transactions change.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record GridChangeEvent(
        long seq,
        @JsonProperty("siteId") @JsonAlias("cellId") String siteId,
        String datasheetId,
        String eventType,
        String datasourceId,
        String tableName,
        String rowKey,
        Map<String, Object> row,
        String txId,
        Instant timestamp) {

    public boolean matchesFilter(String dsScope, String dsFilter, String tableFilter) {
        if (dsScope != null && !dsScope.isBlank()
                && datasheetId != null && !datasheetId.isBlank()
                && !datasheetId.equalsIgnoreCase(dsScope.trim())) {
            return false;
        }
        if (dsFilter != null && !dsFilter.isBlank() && !"*".equals(dsFilter.trim())
                && (datasourceId == null || !datasourceId.equalsIgnoreCase(dsFilter.trim()))) {
            return false;
        }
        return tableFilter == null || tableFilter.isBlank() || "*".equals(tableFilter.trim())
                || (tableName != null && tableName.equalsIgnoreCase(tableFilter.trim()));
    }
}
