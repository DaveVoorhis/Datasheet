package org.reldb.datasheet.cell.engine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Thread-safe startup progress tracker shared by the native JVM splash overlay
 * ({@link DesktopSplashController}) and the early HTTP startup host ({@link EarlyStartupHttpHost}).
 */
public final class StartupProgress {

    public enum Phase {
        BOOTING(5),
        SEEDING(20),
        LOADING_WORKSPACE(45),
        DEPLOYING_APP(70),
        STARTING_HTTP(85),
        OPENING_BROWSER(95),
        READY(100),
        FAILED(100);

        private final int defaultPercent;

        Phase(int defaultPercent) {
            this.defaultPercent = defaultPercent;
        }

        public int defaultPercent() {
            return defaultPercent;
        }
    }

    public record Snapshot(
            Phase phase,
            String message,
            int progressPercent,
            long startedAtEpochMs,
            long elapsedMs,
            boolean firstLaunch,
            String errorMessage,
            boolean ready,
            boolean failed) {
    }

    private final long startedAtEpochMs;
    private final boolean firstLaunch;
    private final CopyOnWriteArrayList<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();

    private Phase phase;
    private String message;
    private volatile int progressPercent;
    private String errorMessage;

    public StartupProgress(boolean firstLaunch, String initialMessage) {
        this.startedAtEpochMs = System.currentTimeMillis();
        this.firstLaunch = firstLaunch;
        this.phase = Phase.BOOTING;
        this.message = (initialMessage == null || initialMessage.isBlank())
                ? "Starting…"
                : initialMessage.trim();
        this.progressPercent = Phase.BOOTING.defaultPercent();
    }

    public void update(Phase nextPhase, String nextMessage) {
        update(nextPhase, nextMessage, nextPhase != null ? nextPhase.defaultPercent() : progressPercent);
    }

    public void update(Phase nextPhase, String nextMessage, int nextPercent) {
        Snapshot snap;
        synchronized (this) {
            if (phase == Phase.READY || phase == Phase.FAILED) {
                return;
            }
            if (nextPhase != null) {
                this.phase = nextPhase;
            }
            if (nextMessage != null && !nextMessage.isBlank()) {
                this.message = nextMessage.trim();
            }
            this.progressPercent = Math.clamp(nextPercent, 0, 100);
            snap = buildSnapshotLocked();
        }
        notifyListeners(snap);
    }

    public void markReady() {
        Snapshot snap;
        synchronized (this) {
            if (phase == Phase.READY) {
                return;
            }
            this.phase = Phase.READY;
            this.message = "Ready";
            this.progressPercent = 100;
            this.errorMessage = null;
            snap = buildSnapshotLocked();
        }
        notifyListeners(snap);
    }

    public void markFailed(String error) {
        Snapshot snap;
        synchronized (this) {
            this.phase = Phase.FAILED;
            this.errorMessage = (error == null || error.isBlank()) ? "Unexpected startup error" : error.trim();
            this.message = "Startup failed";
            this.progressPercent = 100;
            snap = buildSnapshotLocked();
        }
        notifyListeners(snap);
    }

    public Snapshot snapshot() {
        synchronized (this) {
            return buildSnapshotLocked();
        }
    }

    public void addListener(Consumer<Snapshot> listener) {
        if (listener == null) {
            return;
        }
        listeners.add(listener);
    }

    public void removeListener(Consumer<Snapshot> listener) {
        if (listener == null) {
            return;
        }
        listeners.remove(listener);
    }

    private Snapshot buildSnapshotLocked() {
        long elapsed = Math.max(0L, System.currentTimeMillis() - startedAtEpochMs);
        return new Snapshot(
                phase,
                message,
                progressPercent,
                startedAtEpochMs,
                elapsed,
                firstLaunch,
                errorMessage,
                phase == Phase.READY,
                phase == Phase.FAILED);
    }

    private void notifyListeners(Snapshot snap) {
        for (Consumer<Snapshot> listener : listeners) {
            try {
                listener.accept(snap);
            } catch (Throwable ignored) {
                // Keep other listeners and startup unaffected
            }
        }
    }

    /**
     * Returns {@code true} when {@code dataDir} has not yet been initialized with any datasheets.
     */
    public static boolean detectFirstLaunch(Path dataDir) {
        if (dataDir == null || !Files.exists(dataDir)) {
            return true;
        }
        if (Files.isRegularFile(dataDir.resolve("manifest.json"))) {
            return false;
        }
        Path datasheetsRoot = dataDir.resolve("datasheets");
        if (!Files.isDirectory(datasheetsRoot)) {
            return true;
        }
        try (Stream<Path> stream = Files.list(datasheetsRoot)) {
            List<Path> dirs = stream.filter(Files::isDirectory).toList();
            for (Path dir : dirs) {
                if (Files.isRegularFile(dir.resolve("manifest.json"))) {
                    return false;
                }
            }
            return true;
        } catch (Exception ignored) {
            return true;
        }
    }
}
