package org.reldb.datasheet.code;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.util.FileTreeSupport;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lazily spawns loopback-only local Python ({@code worker.py}) and Node.js ({@code worker.js})
 * polyglot workers when no external worker pool is configured, so users can write and run Python
 * and JavaScript plugins inside {@code code/} with zero manual setup.
 */
@Slf4j
public class LocalWorkerManager implements AutoCloseable {

    private static final Pattern LISTENING_PORT_PATTERN = Pattern.compile("(?:listening|started) on [^:\\s]+:(\\d+)");
    private static final Pattern JDWP_PORT_PATTERN = Pattern.compile("Listening for transport dt_socket at address:\\s*(\\d+)");
    private static final String BUNDLE_PREFIX = "META-INF/datasheet-sdk-bundle/workers/";
    private static final String JVM_WORKER_BUNDLE_RESOURCE = "META-INF/datasheet-sdk-bundle/workers/jvm/datasheet-worker-all.jar";

    public record LocalJavaDebugWorker(String baseUrl, int jdwpPort, Process process) {
    }

    private final Path siteDataDir;
    private final String siteId;
    private final WorkerPoolRegistry workerPool;
    @Getter
    private final String workerSecret;
    private final boolean strictContainerMode;
    private final boolean enabled;
    @Setter
    private volatile String siteApiBaseUrl;

    private final Map<String, Process> processes = new ConcurrentHashMap<>();
    private final Map<String, String> registeredWorkerIds = new ConcurrentHashMap<>();
    private final Map<String, Object> launchLocks = new ConcurrentHashMap<>();
    private final Object javaDebugLock = new Object();
    private volatile LocalJavaDebugWorker javaDebugWorker;

    public LocalWorkerManager(
            Path siteDataDir,
            String siteId,
            WorkerPoolRegistry workerPool,
            String configuredSecret,
            boolean strictContainerMode) {
        this.siteDataDir = siteDataDir.toAbsolutePath().normalize();
        this.siteId = siteId;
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

    public String getManagedWorkerBaseUrl(String runtime) {
        String norm = normalizeScriptRuntime(runtime);
        if (norm == null) {
            return null;
        }
        String workerId = registeredWorkerIds.get(norm);
        if (workerId == null) {
            return null;
        }
        Process p = processes.get(norm);
        if (p == null || !p.isAlive()) {
            return null;
        }
        for (WorkerPoolRegistry.WorkerNode node : workerPool.listWorkers(norm)) {
            if (workerId.equals(node.id())) {
                return node.baseUrl();
            }
        }
        return null;
    }

    public LocalJavaDebugWorker startLocalJavaDebugWorker(Consumer<String> outputConsumer) throws IOException {
        synchronized (javaDebugLock) {
            if (strictContainerMode) {
                throw new SecurityException("Local Java debug worker is disabled in container runtime mode");
            }
            LocalJavaDebugWorker existing = this.javaDebugWorker;
            if (existing != null && existing.process().isAlive()) {
                return existing;
            }
            stopLocalJavaDebugWorker();

            String javaExe = findJavaExecutable();
            if (javaExe == null) {
                throw new IOException("Java executable not found to launch local debug worker");
            }
            Path workerDir = siteDataDir.resolve("workers").resolve("jvm-debug");
            Path pluginsDir = workerDir.resolve("plugins");
            Files.createDirectories(pluginsDir);

            List<String> cmd = new ArrayList<>();
            cmd.add(javaExe);
            cmd.add("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0");
            cmd.add("-Dio.netty.noUnsafe=true");

            Path workerJar = locateOrExtractJvmWorkerJar(workerDir);
            if (workerJar != null) {
                cmd.add("-jar");
                cmd.add(workerJar.toString());
            } else {
                String cp = buildDevJvmWorkerClasspath();
                if (cp == null || cp.isBlank()) {
                    throw new IOException("Could not locate datasheet-worker JAR or compiled worker classes");
                }
                cmd.add("-cp");
                cmd.add(cp);
                cmd.add("org.reldb.datasheet.worker.SiteWorkerMain");
            }

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(workerDir.toFile());
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.put("DATASHEET_WORKER_HOST", "127.0.0.1");
            env.put("DATASHEET_WORKER_PORT", "0");
            env.put("DATASHEET_WORKER_PLATFORM_THREADS", "true");
            env.put("DATASHEET_SITE_ID", siteId == null ? "local-site" : siteId);
            if (siteApiBaseUrl != null && !siteApiBaseUrl.isBlank()) {
                env.put("DATASHEET_SITE_API_URL", siteApiBaseUrl);
            }
            env.put("DATASHEET_WORKER_SECRET", workerSecret);
            env.put("DATASHEET_PLUGIN_DIR", pluginsDir.toString());
            env.put("DATASHEET_LOG_LEVEL", "INFO");

            Process process = pb.start();
            CompletableFuture<Integer> httpPortFuture = new CompletableFuture<>();
            CompletableFuture<Integer> jdwpPortFuture = new CompletableFuture<>();
            Thread.ofPlatform()
                    .daemon(true)
                    .name("local-java-debug-worker-io")
                    .start(() -> {
                        try (BufferedReader br = new BufferedReader(
                                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = br.readLine()) != null) {
                                if (!jdwpPortFuture.isDone()) {
                                    Matcher jm = JDWP_PORT_PATTERN.matcher(line);
                                    if (jm.find()) {
                                        jdwpPortFuture.complete(Integer.parseInt(jm.group(1)));
                                    }
                                }
                                if (!httpPortFuture.isDone()) {
                                    Matcher hm = LISTENING_PORT_PATTERN.matcher(line);
                                    if (hm.find()) {
                                        httpPortFuture.complete(Integer.parseInt(hm.group(1)));
                                    }
                                }
                                if (outputConsumer != null) {
                                    try {
                                        outputConsumer.accept(line);
                                    } catch (Exception ignored) {
                                    }
                                }
                                log.debug("[local-jvm-debug-worker] {}", line);
                            }
                        } catch (IOException ignored) {
                        } finally {
                            if (!httpPortFuture.isDone()) {
                                httpPortFuture.completeExceptionally(
                                        new IOException("Local Java debug worker exited before reporting HTTP port"));
                            }
                            if (!jdwpPortFuture.isDone()) {
                                jdwpPortFuture.completeExceptionally(
                                        new IOException("Local Java debug worker exited before reporting JDWP port"));
                            }
                        }
                    });

            try {
                int jdwpPort = jdwpPortFuture.get(15, TimeUnit.SECONDS);
                int httpPort = httpPortFuture.get(15, TimeUnit.SECONDS);
                String baseUrl = "http://127.0.0.1:" + httpPort;
                LocalJavaDebugWorker started = new LocalJavaDebugWorker(baseUrl, jdwpPort, process);
                this.javaDebugWorker = started;
                log.info("Started local Java debug worker at {} (JDWP 127.0.0.1:{})", baseUrl, jdwpPort);
                return started;
            } catch (Exception e) {
                destroyProcess(process);
                throw new IOException("Failed starting local Java debug worker: " + e.getMessage(), e);
            }
        }
    }

    public void stopLocalJavaDebugWorker() {
        synchronized (javaDebugLock) {
            LocalJavaDebugWorker w = this.javaDebugWorker;
            this.javaDebugWorker = null;
            if (w != null) {
                workerPool.clearPushedArtifacts(w.baseUrl());
                destroyProcess(w.process());
                log.info("Stopped local Java debug worker at {}", w.baseUrl());
            }
        }
    }

    private Path locateOrExtractJvmWorkerJar(Path workerDir) throws IOException {
        try (InputStream in = LocalWorkerManager.class.getClassLoader().getResourceAsStream(JVM_WORKER_BUNDLE_RESOURCE)) {
            if (in != null) {
                Path target = workerDir.resolve("datasheet-worker-all.jar");
                FileTreeSupport.writeBytesAtomically(target, in.readAllBytes());
                return target;
            }
        }
        Path cwd = Path.of("").toAbsolutePath().normalize();
        for (Path base : List.of(cwd, cwd.getParent() != null ? cwd.getParent() : cwd)) {
            Path targetDir = base.resolve("worker/target");
            if (Files.isDirectory(targetDir)) {
                try (var stream = Files.list(targetDir)) {
                    Path found = stream
                            .filter(Files::isRegularFile)
                            .filter(p -> {
                                String n = p.getFileName().toString();
                                return n.startsWith("datasheet-worker-") && n.endsWith("-all.jar");
                            })
                            .findFirst()
                            .orElse(null);
                    if (found != null) {
                        return found;
                    }
                }
            }
        }
        return null;
    }

    private String buildDevJvmWorkerClasspath() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path workerClasses = null;
        Path sdkClasses = null;
        for (Path base : List.of(cwd, cwd.getParent() != null ? cwd.getParent() : cwd)) {
            Path wc = base.resolve("worker/target/classes").normalize();
            if (workerClasses == null && Files.isDirectory(wc)) {
                workerClasses = wc;
            }
            Path sc = base.resolve("sdk/target/classes").normalize();
            if (sdkClasses == null && Files.isDirectory(sc)) {
                sdkClasses = sc;
            }
        }
        if (workerClasses == null) {
            return null;
        }
        StringBuilder cp = new StringBuilder();
        cp.append(workerClasses);
        if (sdkClasses != null) {
            cp.append(File.pathSeparator).append(sdkClasses);
        }
        String currentCp = System.getProperty("java.class.path");
        if (currentCp != null && !currentCp.isBlank()) {
            cp.append(File.pathSeparator).append(currentCp);
        }
        return cp.toString();
    }

    private static String findJavaExecutable() {
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        String javaHome = System.getProperty("java.home");
        if (javaHome != null && !javaHome.isBlank()) {
            Path candidate = Path.of(javaHome, "bin", isWin ? "java.exe" : "java");
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize().toString();
            }
        }
        return findOnPath("java");
    }

    private static void destroyProcess(Process p) {
        if (p == null || !p.isAlive()) {
            return;
        }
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
        Object lock = launchLocks.computeIfAbsent(norm, _ -> new Object());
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
                String effectivePath = ToolPathResolver.buildEffectivePath(Path.of(exe).toAbsolutePath().normalize().getParent());
                if (!effectivePath.isBlank()) {
                    env.put("PATH", effectivePath);
                }
                env.put("DATASHEET_WORKER_HOST", "127.0.0.1");
                env.put("DATASHEET_WORKER_PORT", "0");
                env.put("DATASHEET_SITE_ID", siteId == null ? "local-site" : siteId);
                if (siteApiBaseUrl != null && !siteApiBaseUrl.isBlank()) {
                    env.put("DATASHEET_SITE_API_URL", siteApiBaseUrl);
                }
                env.put("DATASHEET_WORKER_SECRET", workerSecret);
                env.put("DATASHEET_WORKER_DEBUG_ALLOWED", "true");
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
                reader.setUncaughtExceptionHandler((_, ex) -> {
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
        Path workerDir = siteDataDir.resolve("workers").resolve(runtime);
        Files.createDirectories(workerDir);
        if ("python".equals(runtime)) {
            String workerPy = SdkBundleMaterializer.loadBundledOrRepoFile(
                    BUNDLE_PREFIX + "python/worker.py", "worker-python/worker.py");
            String ctxPy = SdkBundleMaterializer.loadBundledOrRepoFile(
                    BUNDLE_PREFIX + "python/site_context.py", "worker-python/site_context.py");
            writeIfChanged(workerDir.resolve("worker.py"), workerPy);
            writeIfChanged(workerDir.resolve("site_context.py"), ctxPy);
        } else {
            String workerJs = SdkBundleMaterializer.loadBundledOrRepoFile(
                    BUNDLE_PREFIX + "js/worker.js", "worker-js/worker.js");
            String ctxJs = SdkBundleMaterializer.loadBundledOrRepoFile(
                    BUNDLE_PREFIX + "js/site-context.js", "worker-js/site-context.js");
            writeIfChanged(workerDir.resolve("worker.js"), workerJs);
            writeIfChanged(workerDir.resolve("site-context.js"), ctxJs);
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
        return ToolPathResolver.findExecutable(executable);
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
        stopLocalJavaDebugWorker();
        for (Map.Entry<String, String> entry : registeredWorkerIds.entrySet()) {
            workerPool.remove(entry.getValue());
        }
        registeredWorkerIds.clear();
        for (Map.Entry<String, Process> entry : processes.entrySet()) {
            destroyProcess(entry.getValue());
        }
        processes.clear();
    }
}
