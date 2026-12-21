package org.reldb.datasheet.code;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Recursive NIO {@link WatchService} for a datasheet's {@code code/} directory with debouncing,
 * self-write suppression, and directory exclusions ({@code .git}, {@code .sdk}, {@code .built},
 * {@code target}, {@code build}, {@code node_modules}, {@code __pycache__}, etc.).
 */
@Slf4j
public class CodeWorkspaceWatcher implements AutoCloseable {

    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", ".sdk", ".built", "target", "build", "node_modules", "__pycache__",
            ".venv", "venv", ".idea", ".eclipse", ".settings", ".vscode");
    private static final long DEBOUNCE_MS = 250L;
    private static final long SELF_WRITE_SUPPRESS_MS = 1200L;

    private final Path rootDir;
    private final Consumer<Set<String>> onChanged;
    private record FileFingerprint(long mtimeMillis, long size, int contentHash) {}

    private final Map<WatchKey, Path> watchKeys = new ConcurrentHashMap<>();
    private final Map<String, Long> selfWriteTimestamps = new ConcurrentHashMap<>();
    private final Map<String, FileFingerprint> selfWriteFingerprints = new ConcurrentHashMap<>();
    private final Map<String, Long> lastSeenMtimes = new ConcurrentHashMap<>();
    private final Set<String> pendingPaths = ConcurrentHashMap.newKeySet();

    private final WatchService watchService;
    private final Thread watcherThread;
    private final ScheduledExecutorService debouncer;
    private final ScheduledFuture<?> pollTask;
    private volatile ScheduledFuture<?> pendingFlush;
    private volatile boolean closed;

    public CodeWorkspaceWatcher(Path rootDir, Consumer<Set<String>> onChanged) throws IOException {
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.onChanged = onChanged;
        this.watchService = FileSystems.getDefault().newWatchService();
        this.debouncer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "code-workspace-debounce");
            t.setDaemon(true);
            return t;
        });
        registerRecursive(this.rootDir);
        snapshotFileMtimes(this.lastSeenMtimes);
        this.watcherThread = Thread.ofPlatform()
                .daemon(true)
                .name("code-workspace-watcher")
                .start(this::runLoop);
        // On macOS, JDK WatchService uses a slow polling backend; add a lightweight mtime sweep for <1s reloads.
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin")) {
            this.pollTask = this.debouncer.scheduleWithFixedDelay(this::pollMtimes, 600L, 600L, TimeUnit.MILLISECONDS);
        } else {
            this.pollTask = null;
        }
    }

    private void pollMtimes() {
        if (closed) {
            return;
        }
        Map<String, Long> current = new java.util.LinkedHashMap<>();
        snapshotFileMtimes(current);
        boolean changed = false;
        for (Map.Entry<String, Long> entry : current.entrySet()) {
            String rel = entry.getKey();
            Long prev = lastSeenMtimes.get(rel);
            if (prev == null || !prev.equals(entry.getValue())) {
                if (!isSuppressed(rel) && !isUnchangedSelfWrite(rel, rootDir.resolve(rel))) {
                    pendingPaths.add(rel);
                    changed = true;
                }
            }
        }
        for (String oldRel : lastSeenMtimes.keySet()) {
            if (!current.containsKey(oldRel) && !isSuppressed(oldRel)) {
                pendingPaths.add(oldRel);
                changed = true;
            }
        }
        lastSeenMtimes.clear();
        lastSeenMtimes.putAll(current);
        if (changed) {
            scheduleFlush();
        }
    }

    private void snapshotFileMtimes(Map<String, Long> out) {
        if (!Files.isDirectory(rootDir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        snapshotDirMtimes(rootDir, out);
    }

    private void snapshotDirMtimes(Path dir, Map<String, Long> out) {
        if (Files.isSymbolicLink(dir)) {
            return;
        }
        if (!dir.equals(rootDir) && IGNORED_DIRS.contains(dir.getFileName().toString())) {
            return;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path entry : ds) {
                if (Files.isSymbolicLink(entry)) {
                    continue;
                }
                if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    snapshotDirMtimes(entry, out);
                } else if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    String rel = rootDir.relativize(entry).toString().replace('\\', '/');
                    if (!shouldIgnoreRelativePath(rel)) {
                        out.put(rel, Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis());
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    public void suppressPath(String relativePath) {
        String norm = normalizeRel(relativePath);
        if (norm.isEmpty()) {
            return;
        }
        selfWriteTimestamps.put(norm, System.currentTimeMillis());
    }

    public void recordSelfWrite(String relativePath) {
        String norm = normalizeRel(relativePath);
        if (norm.isEmpty()) {
            return;
        }
        selfWriteTimestamps.put(norm, System.currentTimeMillis());
        pendingPaths.remove(norm);
        Path full = rootDir.resolve(norm).normalize();
        FileFingerprint fp = computeFingerprint(full);
        if (fp != null) {
            selfWriteFingerprints.put(norm, fp);
            lastSeenMtimes.put(norm, fp.mtimeMillis());
        } else {
            selfWriteFingerprints.remove(norm);
            lastSeenMtimes.remove(norm);
        }
    }

    private static String normalizeRel(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return "";
        }
        String norm = relativePath.replace('\\', '/').trim();
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        return norm;
    }

    private static FileFingerprint computeFingerprint(Path file) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            long mtimeMillis = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis();
            long size = Files.size(file);
            int contentHash = (size <= 2_000_000L) ? java.util.Arrays.hashCode(Files.readAllBytes(file)) : 0;
            return new FileFingerprint(mtimeMillis, size, contentHash);
        } catch (IOException e) {
            return null;
        }
    }

    private boolean isUnchangedSelfWrite(String rel, Path full) {
        FileFingerprint recorded = selfWriteFingerprints.get(rel);
        if (recorded == null) {
            return false;
        }
        FileFingerprint current = computeFingerprint(full);
        if (current != null && current.equals(recorded)) {
            return true;
        }
        selfWriteFingerprints.remove(rel);
        return false;
    }

    private void runLoop() {
        while (!closed) {
            WatchKey key;
            try {
                key = watchService.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ClosedWatchServiceException e) {
                break;
            }
            Path dir = watchKeys.get(key);
            if (dir == null) {
                key.reset();
                continue;
            }
            for (WatchEvent<?> event : key.pollEvents()) {
                WatchEvent.Kind<?> kind = event.kind();
                if (kind == StandardWatchEventKinds.OVERFLOW) {
                    continue;
                }
                Object ctx = event.context();
                if (!(ctx instanceof Path name)) {
                    continue;
                }
                Path full = dir.resolve(name).normalize();
                if (!full.startsWith(rootDir)) {
                    continue;
                }
                String rel = rootDir.relativize(full).toString().replace('\\', '/');
                if (shouldIgnoreRelativePath(rel)) {
                    continue;
                }
                if (Files.isDirectory(full, LinkOption.NOFOLLOW_LINKS)) {
                    if (kind == StandardWatchEventKinds.ENTRY_CREATE) {
                        try {
                            registerRecursive(full);
                        } catch (IOException ignored) {
                        }
                    }
                    if (kind != StandardWatchEventKinds.ENTRY_DELETE) {
                        continue;
                    }
                }
                if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
                    selfWriteFingerprints.remove(rel);
                    if (isSuppressed(rel)) {
                        continue;
                    }
                } else if (isSuppressed(rel) || isUnchangedSelfWrite(rel, full)) {
                    continue;
                }
                pendingPaths.add(rel);
                scheduleFlush();
            }
            boolean valid = key.reset();
            if (!valid) {
                watchKeys.remove(key);
                if (watchKeys.isEmpty()) {
                    break;
                }
            }
        }
    }

    private boolean isSuppressed(String rel) {
        Long ts = selfWriteTimestamps.get(rel);
        if (ts == null) {
            return false;
        }
        if (System.currentTimeMillis() - ts <= SELF_WRITE_SUPPRESS_MS) {
            return true;
        }
        selfWriteTimestamps.remove(rel);
        return false;
    }

    private synchronized void scheduleFlush() {
        if (closed) {
            return;
        }
        if (pendingFlush != null) {
            pendingFlush.cancel(false);
        }
        pendingFlush = debouncer.schedule(this::flush, DEBOUNCE_MS, TimeUnit.MILLISECONDS);
    }

    private void flush() {
        if (closed || pendingPaths.isEmpty()) {
            return;
        }
        Set<String> batch = new LinkedHashSet<>(pendingPaths);
        pendingPaths.removeAll(batch);
        if (!batch.isEmpty()) {
            try {
                onChanged.accept(batch);
            } catch (Exception e) {
                log.warn("Error handling code workspace file changes {}: {}", batch, e.getMessage());
            }
        }
    }

    private void registerRecursive(Path dir) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(dir)) {
            return;
        }
        if (!dir.equals(rootDir) && IGNORED_DIRS.contains(dir.getFileName().toString())) {
            return;
        }
        WatchKey key = dir.register(
                watchService,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY,
                StandardWatchEventKinds.ENTRY_DELETE);
        watchKeys.put(key, dir);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path entry : ds) {
                if (!Files.isSymbolicLink(entry) && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    registerRecursive(entry);
                }
            }
        }
    }

    public static boolean shouldIgnoreRelativePath(String relPath) {
        if (relPath == null || relPath.isBlank()) {
            return true;
        }
        String norm = relPath.replace('\\', '/').trim();
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        if (norm.endsWith("/WorkspaceSchema.java") || "WorkspaceSchema.java".equals(norm)
                || norm.endsWith(".DS_Store") || norm.endsWith(".tmp") || norm.endsWith("~")
                || norm.endsWith(".swp") || norm.endsWith(".swx")) {
            return true;
        }
        for (String seg : norm.split("/")) {
            if (IGNORED_DIRS.contains(seg)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void close() {
        closed = true;
        if (pollTask != null) {
            pollTask.cancel(false);
        }
        if (pendingFlush != null) {
            pendingFlush.cancel(false);
        }
        debouncer.shutdownNow();
        try {
            watchService.close();
        } catch (IOException ignored) {
        }
        watcherThread.interrupt();
        watchKeys.clear();
        pendingPaths.clear();
        selfWriteTimestamps.clear();
    }
}
