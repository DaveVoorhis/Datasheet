package org.reldb.datasheet.cell.engine.code;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.execution.WorkerPoolRegistry;
import org.reldb.datasheet.cell.engine.util.FileTreeSupport;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lazily spawns loopback-only local Python ({@code worker.py}) and Node.js ({@code worker.js})
 * polyglot workers when no external worker pool is configured, so users can write and run Python
 * and JavaScript plugins inside {@code code/} with zero manual setup.
 */
@Slf4j
public class LocalWorkerManager implements AutoCloseable {

    private static final Pattern LISTENING_PORT_PATTERN = Pattern.compile("listening on [^:\\s]+:(\\d+)");
    private static final String BUNDLE_PREFIX = "META-INF/datasheet-sdk-bundle/workers/";

    private final Path cellDataDir;
    private final String cellId;
    private final WorkerPoolRegistry workerPool;
    @Getter
    private final String workerSecret;
    private final boolean strictContainerMode;
    private final boolean enabled;
    @Setter
    private volatile String cellApiBaseUrl;

    private final Map<String, Process> processes = new ConcurrentHashMap<>();
    private final Map<String, String> registeredWorkerIds = new ConcurrentHashMap<>();
    private final Map<String, Object> launchLocks = new ConcurrentHashMap<>();

    public LocalWorkerManager(
            Path cellDataDir,
            String cellId,
            WorkerPoolRegistry workerPool,
            String configuredSecret,
            boolean strictContainerMode) {
        this.cellDataDir = cellDataDir.toAbsolutePath().normalize();
        this.cellId = cellId;
        this.workerPool = workerPool;
        this.workerSecret = (configuredSecret != null && !configuredSecret.isBlank())
                ? configuredSecret
                : generateSecret();
        this.strictContainerMode = strictContainerMode;
        this.enabled = resolveEnabled();
    }

    public boolean isEnabled() {
        return enabled && !strictContainerMode;
    }

    /**
     * Ensures a worker exists for {@code runtime} ({@code python} or {@code js}).
     */
    public void ensureLocalWorker(String runtime, Path activeCodeDir) {
        String norm = normalizeScriptRuntime(runtime);
        if (norm == null) {
            return;
        }
        if (workerPool.hasWorkers(norm)) {
            Process managed = processes.get(norm);
            if (managed == null || managed.isAlive()) {
                return;
            }
            // Managed worker died; clean up and restart below
            String oldId = registeredWorkerIds.remove(norm);
            if (oldId != null) {
                workerPool.remove(oldId);
            }
            processes.remove(norm);
        }
        if (!isEnabled()) {
            return;
        }
        Object lock = launchLocks.computeIfAbsent(norm, k -> new Object());
        synchronized (lock) {
            if (workerPool.hasWorkers(norm)) {
                return;
            }
            String exe = "python".equals(norm) ? findPythonExecutable() : findNodeExecutable();
            if (exe == null) {
                log.debug("Cannot auto-start local {} worker: runtime executable not found on PATH", norm);
                return;
            }
            try {
                Path workerDir = extractWorkerScripts(norm);
                Path pluginsDir = workerDir.resolve("plugins");
                Files.createDirectories(pluginsDir);

                Path scriptPath = "python".equals(norm)
                        ? workerDir.resolve("worker.py")
                        : workerDir.resolve("worker.js");
                List<String> cmd = "python".equals(norm)
                        ? List.of(exe, "-u", scriptPath.toString())
                        : List.of(exe, scriptPath.toString());

                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(workerDir.toFile());
                pb.redirectErrorStream(true);
                Map<String, String> env = pb.environment();
                env.put("DATASHEET_WORKER_HOST", "127.0.0.1");
                env.put("DATASHEET_WORKER_PORT", "0");
                env.put("DATASHEET_CELL_ID", cellId == null ? "local-cell" : cellId);
                if (cellApiBaseUrl != null && !cellApiBaseUrl.isBlank()) {
                    env.put("DATASHEET_CELL_API_URL", cellApiBaseUrl);
                }
                env.put("DATASHEET_WORKER_SECRET", workerSecret);
                env.put("DATASHEET_PLUGIN_DIR", pluginsDir.toString());
                env.put("DATASHEET_BUILTIN_PLUGIN_DIR", "");
                if (activeCodeDir != null) {
                    Path sdkRoot = activeCodeDir.toAbsolutePath().normalize().resolve(".sdk");
                    if ("python".equals(norm)) {
                        Path pySdk = sdkRoot.resolve("python");
                        env.put("DATASHEET_SDK_PYTHON_DIR", pySdk.toString());
                        env.put("PYTHONPATH", pySdk.toString());
                    } else {
                        Path jsSdk = sdkRoot.resolve("js");
                        env.put("DATASHEET_SDK_JS_DIR", jsSdk.toString());
                        env.put("NODE_PATH", jsSdk.toString());
                    }
                }

                Process process = pb.start();
                CompletableFuture<Integer> portFuture = new CompletableFuture<>();
                Thread reader = Thread.ofPlatform()
                        .daemon(true)
                        .name("local-worker-" + norm + "-io")
                        .start(() -> {
                            try (BufferedReader br = new BufferedReader(
                                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                                String line;
                                while ((line = br.readLine()) != null) {
                                    if (!portFuture.isDone()) {
                                        Matcher m = LISTENING_PORT_PATTERN.matcher(line);
                                        if (m.find()) {
                                            portFuture.complete(Integer.parseInt(m.group(1)));
                                        }
                                    }
                                    log.debug("[local-{}-worker] {}", norm, line);
                                }
                            } catch (IOException ignored) {
                            } finally {
                                if (!portFuture.isDone()) {
                                    portFuture.completeExceptionally(
                                            new IOException("Local " + norm + " worker exited before reporting port"));
                                }
                            }
                        });
                reader.setUncaughtExceptionHandler((t, ex) -> {
                    if (!portFuture.isDone()) {
                        portFuture.completeExceptionally(ex);
                    }
                });

                int port = portFuture.get(8, TimeUnit.SECONDS);
                String workerId = "local-" + norm;
                String baseUrl = "http://127.0.0.1:" + port;
                workerPool.register(workerId, norm, baseUrl);
                processes.put(norm, process);
                registeredWorkerIds.put(norm, workerId);
                log.info("Started managed local {} worker '{}' at {}", norm, workerId, baseUrl);
            } catch (Exception e) {
                log.warn("Failed starting managed local {} worker: {}", norm, e.getMessage());
            }
        }
    }

    private Path extractWorkerScripts(String runtime) throws IOException {
        Path workerDir = cellDataDir.resolve("workers").resolve(runtime);
        Files.createDirectories(workerDir);
        if ("python".equals(runtime)) {
            String workerPy = SdkBundleMaterializer.loadBundledOrRepoFile(
                    BUNDLE_PREFIX + "python/worker.py", "worker-python/worker.py");
            String ctxPy = SdkBundleMaterializer.loadBundledOrRepoFile(
                    BUNDLE_PREFIX + "python/cell_context.py", "worker-python/cell_context.py");
            writeIfChanged(workerDir.resolve("worker.py"), workerPy);
            writeIfChanged(workerDir.resolve("cell_context.py"), ctxPy);
        } else {
            String workerJs = SdkBundleMaterializer.loadBundledOrRepoFile(
                    BUNDLE_PREFIX + "js/worker.js", "worker-js/worker.js");
            String ctxJs = SdkBundleMaterializer.loadBundledOrRepoFile(
                    BUNDLE_PREFIX + "js/cell-context.js", "worker-js/cell-context.js");
            writeIfChanged(workerDir.resolve("worker.js"), workerJs);
            writeIfChanged(workerDir.resolve("cell-context.js"), ctxJs);
        }
        return workerDir;
    }

    private static void writeIfChanged(Path dest, String content) throws IOException {
        if (Files.isRegularFile(dest) && Files.readString(dest, StandardCharsets.UTF_8).equals(content)) {
            return;
        }
        FileTreeSupport.writeStringAtomically(dest, content);
    }

    public static String findPythonExecutable() {
        for (String candidate : List.of("python3", "python")) {
            String found = findOnPath(candidate);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    public static String findNodeExecutable() {
        return findOnPath("node");
    }

    private static String findOnPath(String executable) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return null;
        }
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        String[] exts = isWin ? new String[]{".exe", ".cmd", ".bat", ""} : new String[]{""};
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            for (String ext : exts) {
                Path candidate = Path.of(dir.trim()).resolve(executable + ext);
                if (Files.isRegularFile(candidate) && (isWin || Files.isExecutable(candidate))) {
                    return candidate.toAbsolutePath().normalize().toString();
                }
            }
        }
        return null;
    }

    private static String normalizeScriptRuntime(String runtime) {
        if (runtime == null || runtime.isBlank()) {
            return null;
        }
        String lower = runtime.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("python")) {
            return "python";
        }
        if (lower.equals("js") || lower.contains("javascript") || lower.contains("node") || lower.equals("ds-runtime-js")) {
            return "js";
        }
        return null;
    }

    private static boolean resolveEnabled() {
        String env = System.getenv("DATASHEET_LOCAL_WORKERS");
        if (env != null && !env.isBlank()) {
            return Boolean.parseBoolean(env.trim());
        }
        String prop = System.getProperty("datasheet.local.workers");
        if (prop != null && !prop.isBlank()) {
            return Boolean.parseBoolean(prop.trim());
        }
        return true;
    }

    private static String generateSecret() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Override
    public void close() {
        for (Map.Entry<String, String> entry : registeredWorkerIds.entrySet()) {
            workerPool.remove(entry.getValue());
        }
        registeredWorkerIds.clear();
        for (Map.Entry<String, Process> entry : processes.entrySet()) {
            Process p = entry.getValue();
            if (p != null && p.isAlive()) {
                p.destroy();
                try {
                    if (!p.waitFor(3, TimeUnit.SECONDS)) {
                        p.destroyForcibly();
                        p.waitFor(2, TimeUnit.SECONDS);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    p.destroyForcibly();
                }
            }
        }
        processes.clear();
    }
}
