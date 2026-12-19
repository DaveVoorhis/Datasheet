package org.reldb.datasheet.cell.engine;

import io.vertx.core.Vertx;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Tracks active Web UI frontend tabs/sessions connected to a Cell Engine instance.
 *
 * <p>When a shutdown listener is registered (default non-{@code --daemon} launch mode),
 * closing the last active frontend session triggers an orderly backend shutdown after a
 * brief reload grace window so browser page refreshes do not terminate the backend.
 */
@Slf4j
public final class FrontendSessionTracker implements AutoCloseable {

    public static final Duration DEFAULT_RELOAD_GRACE_PERIOD = Duration.ofSeconds(3);
    public static final Duration DEFAULT_SOCKET_LOSS_TIMEOUT = Duration.ofSeconds(8);
    public static final Duration DEFAULT_HEARTBEAT_TIMEOUT = Duration.ofSeconds(90);

    private static final Duration CLOSED_CLIENT_TOMBSTONE_TTL = Duration.ofSeconds(60);
    private static final int MAX_CLIENT_ID_LENGTH = 128;
    private static final int MAX_TOMBSTONES = 1024;
    private static final int MAX_ACTIVE_CLIENTS = 512;

    private static final class ClientState {
        Instant lastSeenAt;
        int activeSockets;
        Instant socketClosedAt;

        ClientState(Instant now) {
            this.lastSeenAt = now;
        }
    }

    private final Vertx vertx;
    private final Duration reloadGracePeriod;
    private final Duration pageLoadGracePeriod;
    private final Duration socketLossTimeout;
    private final Duration heartbeatTimeout;
    private final Supplier<Instant> clock;

    private final Object lock = new Object();
    private final Map<String, ClientState> activeClients = new LinkedHashMap<>();
    private final Map<String, Instant> recentlyClosedClients = new LinkedHashMap<>();

    @Setter
    private volatile Runnable onAllFrontendsClosed;
    @Setter
    private volatile Runnable onFirstFrontendActivity;
    private final AtomicBoolean firstActivityFired = new AtomicBoolean(false);
    private boolean hasSeenFrontend;
    private Instant pageLoadGraceUntil = Instant.EPOCH;
    private Instant emptySince;
    private long reaperTimerId = -1L;
    private boolean shutdownTriggered;
    private boolean closed;

    public FrontendSessionTracker(Vertx vertx) {
        this(
                vertx,
                DEFAULT_RELOAD_GRACE_PERIOD,
                DEFAULT_SOCKET_LOSS_TIMEOUT,
                DEFAULT_HEARTBEAT_TIMEOUT,
                Instant::now);
    }

    FrontendSessionTracker(
            Vertx vertx,
            Duration reloadGracePeriod,
            Duration socketLossTimeout,
            Duration heartbeatTimeout,
            Supplier<Instant> clock) {
        this.vertx = Objects.requireNonNull(vertx, "vertx");
        this.reloadGracePeriod = requirePositive(reloadGracePeriod, "reloadGracePeriod");
        this.pageLoadGracePeriod = this.reloadGracePeriod.multipliedBy(2);
        this.socketLossTimeout = requirePositive(socketLossTimeout, "socketLossTimeout");
        this.heartbeatTimeout = requirePositive(heartbeatTimeout, "heartbeatTimeout");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    private static Duration requirePositive(Duration d, String name) {
        Objects.requireNonNull(d, name);
        if (d.isZero() || d.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return d;
    }

    public void start() {
        synchronized (lock) {
            if (closed || reaperTimerId != -1L) {
                return;
            }
            long checkIntervalMs = Math.clamp(reloadGracePeriod.toMillis() / 3, 50L, 1000L);
            reaperTimerId = vertx.setPeriodic(checkIntervalMs, id -> evaluateTimeouts());
        }
    }

    /**
     * Notes that an HTML page shell ({@code /} or {@code /index.html}) was requested.
     * Does not itself register a frontend session, so non-browser HTTP checks do not trigger
     * auto-shutdown, while genuine browser refreshes receive extra grace time to re-register.
     */
    public void notePageLoad() {
        fireFirstActivityOnce();
        synchronized (lock) {
            if (closed || shutdownTriggered) {
                return;
            }
            Instant candidate = clock.get().plus(pageLoadGracePeriod);
            if (candidate.isAfter(pageLoadGraceUntil)) {
                pageLoadGraceUntil = candidate;
            }
        }
    }

    public void clientOpened(String rawClientId) {
        String clientId = normalizeClientId(rawClientId);
        if (clientId == null) {
            return;
        }
        fireFirstActivityOnce();
        synchronized (lock) {
            if (closed || shutdownTriggered) {
                return;
            }
            Instant now = clock.get();
            recentlyClosedClients.remove(clientId);
            hasSeenFrontend = true;
            emptySince = null;
            ClientState state = getOrCreateClientLocked(clientId, now);
            state.lastSeenAt = now;
            state.socketClosedAt = null;
        }
    }

    public void clientHeartbeat(String rawClientId) {
        String clientId = normalizeClientId(rawClientId);
        if (clientId == null) {
            return;
        }
        synchronized (lock) {
            if (closed || shutdownTriggered) {
                return;
            }
            Instant now = clock.get();
            if (isRecentlyClosed(clientId, now)) {
                return;
            }
            hasSeenFrontend = true;
            emptySince = null;
            ClientState state = getOrCreateClientLocked(clientId, now);
            state.lastSeenAt = now;
            state.socketClosedAt = null;
        }
    }

    public void socketConnected(String rawClientId) {
        String clientId = normalizeClientId(rawClientId);
        if (clientId == null) {
            return;
        }
        synchronized (lock) {
            if (closed || shutdownTriggered) {
                return;
            }
            Instant now = clock.get();
            if (isRecentlyClosed(clientId, now)) {
                return;
            }
            hasSeenFrontend = true;
            emptySince = null;
            ClientState state = getOrCreateClientLocked(clientId, now);
            state.activeSockets++;
            state.lastSeenAt = now;
            state.socketClosedAt = null;
        }
    }

    private ClientState getOrCreateClientLocked(String clientId, Instant now) {
        ClientState existing = activeClients.get(clientId);
        if (existing != null) {
            return existing;
        }
        if (activeClients.size() >= MAX_ACTIVE_CLIENTS) {
            String oldestKey = null;
            Instant oldestSeen = null;
            for (Map.Entry<String, ClientState> entry : activeClients.entrySet()) {
                if (oldestSeen == null || entry.getValue().lastSeenAt.isBefore(oldestSeen)) {
                    oldestSeen = entry.getValue().lastSeenAt;
                    oldestKey = entry.getKey();
                }
            }
            if (oldestKey != null) {
                activeClients.remove(oldestKey);
            }
        }
        ClientState created = new ClientState(now);
        activeClients.put(clientId, created);
        return created;
    }

    public void socketDisconnected(String rawClientId) {
        String clientId = normalizeClientId(rawClientId);
        if (clientId == null) {
            return;
        }
        synchronized (lock) {
            if (closed || shutdownTriggered) {
                return;
            }
            ClientState state = activeClients.get(clientId);
            if (state == null) {
                return;
            }
            if (state.activeSockets > 0) {
                state.activeSockets--;
            }
            if (state.activeSockets == 0) {
                state.socketClosedAt = clock.get();
            }
        }
    }

    public void clientClosed(String rawClientId) {
        String clientId = normalizeClientId(rawClientId);
        if (clientId == null) {
            return;
        }
        synchronized (lock) {
            if (closed || shutdownTriggered) {
                return;
            }
            Instant now = clock.get();
            pruneRecentlyClosed(now);
            recordTombstone(clientId, now.plus(CLOSED_CLIENT_TOMBSTONE_TTL));
            ClientState removed = activeClients.remove(clientId);
            if (removed != null && hasSeenFrontend && activeClients.isEmpty() && emptySince == null) {
                emptySince = now;
            }
        }
    }

    public void evaluateTimeouts() {
        Runnable callbackToRun = null;
        synchronized (lock) {
            if (closed || shutdownTriggered) {
                return;
            }
            Instant now = clock.get();
            pruneRecentlyClosed(now);

            boolean removedAny = false;
            Iterator<Map.Entry<String, ClientState>> it = activeClients.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, ClientState> entry = it.next();
                ClientState state = entry.getValue();
                if (state.activeSockets > 0) {
                    continue;
                }
                if (state.socketClosedAt != null) {
                    if (!now.isBefore(state.socketClosedAt.plus(socketLossTimeout))) {
                        log.debug("Frontend session '{}' timed out after socket disconnect", entry.getKey());
                        it.remove();
                        removedAny = true;
                    }
                } else if (!now.isBefore(state.lastSeenAt.plus(heartbeatTimeout))) {
                    log.debug("Frontend session '{}' timed out after missing heartbeats", entry.getKey());
                    it.remove();
                    removedAny = true;
                }
            }

            if (removedAny && hasSeenFrontend && activeClients.isEmpty() && emptySince == null) {
                emptySince = now;
            }

            if (hasSeenFrontend && activeClients.isEmpty() && emptySince != null) {
                Instant shutdownAt = emptySince.plus(reloadGracePeriod);
                if (pageLoadGraceUntil.isAfter(shutdownAt)) {
                    shutdownAt = pageLoadGraceUntil;
                }
                if (!now.isBefore(shutdownAt)) {
                    Runnable listener = onAllFrontendsClosed;
                    if (listener != null) {
                        shutdownTriggered = true;
                        callbackToRun = listener;
                    }
                }
            }
        }
        if (callbackToRun != null) {
            callbackToRun.run();
        }
    }

    int activeClientCount() {
        synchronized (lock) {
            return activeClients.size();
        }
    }

    boolean hasSeenFrontend() {
        synchronized (lock) {
            return hasSeenFrontend;
        }
    }

    boolean isShutdownTriggered() {
        synchronized (lock) {
            return shutdownTriggered;
        }
    }

    private boolean isRecentlyClosed(String clientId, Instant now) {
        Instant expiresAt = recentlyClosedClients.get(clientId);
        if (expiresAt == null) {
            return false;
        }
        if (now.isAfter(expiresAt)) {
            recentlyClosedClients.remove(clientId);
            return false;
        }
        return true;
    }

    private void recordTombstone(String clientId, Instant expiresAt) {
        recentlyClosedClients.remove(clientId);
        recentlyClosedClients.put(clientId, expiresAt);
        while (recentlyClosedClients.size() > MAX_TOMBSTONES) {
            Iterator<String> it = recentlyClosedClients.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    private void pruneRecentlyClosed(Instant now) {
        recentlyClosedClients.entrySet().removeIf(entry -> now.isAfter(entry.getValue()));
    }

    private void fireFirstActivityOnce() {
        Runnable cb = onFirstFrontendActivity;
        if (cb != null && firstActivityFired.compareAndSet(false, true)) {
            try {
                cb.run();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String normalizeClientId(String rawClientId) {
        if (rawClientId == null) {
            return null;
        }
        String trimmed = rawClientId.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_CLIENT_ID_LENGTH) {
            return null;
        }
        return trimmed;
    }

    @Override
    public void close() {
        long timerId;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            timerId = reaperTimerId;
            reaperTimerId = -1L;
        }
        if (timerId != -1L) {
            try {
                vertx.cancelTimer(timerId);
            } catch (Throwable ignored) {
            }
        }
    }
}
