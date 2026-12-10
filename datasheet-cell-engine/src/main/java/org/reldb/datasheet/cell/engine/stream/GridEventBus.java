package org.reldb.datasheet.cell.engine.stream;

import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Thread-safe publish/subscribe bus distributing {@link GridChangeEvent}s to
 * active SSE and WebSocket clients.
 */
@Slf4j
public class GridEventBus {

    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    private final String cellId;
    private final AtomicLong sequence = new AtomicLong(0);
    private final List<Consumer<GridChangeEvent>> subscribers = new CopyOnWriteArrayList<>();

    public GridEventBus(String cellId) {
        this.cellId = cellId;
    }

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
        GridChangeEvent event = new GridChangeEvent(
                sequence.incrementAndGet(),
                cellId,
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

    public void publish(String eventType, String datasourceId, String tableName) {
        publish(eventType, datasourceId, tableName, null, null, null);
    }

    public int subscriberCount() {
        return subscribers.size();
    }
}
