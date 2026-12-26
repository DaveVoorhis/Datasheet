package org.reldb.datasheet.stream;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.store.DatasheetContext;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Thread-safe publish/subscribe bus distributing {@link GridChangeEvent}s to
 * active SSE and WebSocket clients, scoped by {@code datasheetId}.
 */
@Slf4j
@RequiredArgsConstructor
public class GridEventBus {

    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    private final String siteId;
    private final AtomicLong sequence = new AtomicLong(0);
    private final List<Consumer<GridChangeEvent>> subscribers = new CopyOnWriteArrayList<>();

    public Subscription subscribe(Consumer<GridChangeEvent> listener) {
        subscribers.add(listener);
        return () -> subscribers.remove(listener);
    }

    public void publish(
            String eventType,
            String datasourceId,
            String tableName,
            String rowKey,
            Map<String, Object> row,
            String txId) {
        publishForDatasheet(DatasheetContext.currentId(), eventType, datasourceId, tableName, rowKey, row, txId);
    }

    public void publishForDatasheet(
            String datasheetId,
            String eventType,
            String datasourceId,
            String tableName,
            String rowKey,
            Map<String, Object> row,
            String txId) {
        GridChangeEvent event = new GridChangeEvent(
                sequence.incrementAndGet(),
                siteId,
                (datasheetId == null || datasheetId.isBlank()) ? null : datasheetId.trim(),
                eventType,
                datasourceId,
                tableName,
                rowKey,
                row,
                txId,
                Instant.now());
        for (Consumer<GridChangeEvent> subscriber : subscribers) {
            try {
                subscriber.accept(event);
            } catch (Exception e) {
                log.debug("GridEventBus subscriber delivery error: {}", e.getMessage());
            }
        }
    }

    public void publishForDatasheet(String datasheetId, String eventType, String datasourceId, String tableName) {
        publishForDatasheet(datasheetId, eventType, datasourceId, tableName, null, null, null);
    }

    public void publishSiteEvent(String eventType, String datasourceId, String tableName, String txId) {
        publishForDatasheet(null, eventType, datasourceId, tableName, null, null, txId);
    }

    public void publish(String eventType, String datasourceId, String tableName) {
        publish(eventType, datasourceId, tableName, null, null, null);
    }

    public GridEventBus forDatasheet(String datasheetId) {
        GridEventBus parent = this;
        return new GridEventBus(siteId) {
            @Override
            public Subscription subscribe(Consumer<GridChangeEvent> listener) {
                return parent.subscribe(listener);
            }

            @Override
            public void publishForDatasheet(
                    String explicitDsId,
                    String eventType,
                    String datasourceId,
                    String tableName,
                    String rowKey,
                    Map<String, Object> row,
                    String txId) {
                String targetDs = (explicitDsId != null && !explicitDsId.isBlank()) ? explicitDsId : datasheetId;
                parent.publishForDatasheet(targetDs, eventType, datasourceId, tableName, rowKey, row, txId);
            }

            @Override
            public void publish(
                    String eventType,
                    String datasourceId,
                    String tableName,
                    String rowKey,
                    Map<String, Object> row,
                    String txId) {
                parent.publishForDatasheet(datasheetId, eventType, datasourceId, tableName, rowKey, row, txId);
            }

            @Override
            public int subscriberCount() {
                return parent.subscriberCount();
            }
        };
    }

    public int subscriberCount() {
        return subscribers.size();
    }
}
