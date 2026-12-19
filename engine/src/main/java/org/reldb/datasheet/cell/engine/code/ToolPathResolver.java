package org.reldb.datasheet.cell.engine.code;

import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Cross-platform resolver for developer tool executables (Maven, Python, Node.js, IDE CLIs)
 * and subprocess environment variables ({@code PATH}, {@code JAVA_HOME}, {@code MAVEN_HOME},
 * {@code M2_HOME}).
 *
 * <p>GUI-launched macOS apps (and some Linux desktop sessions) start with a minimal {@code PATH}
 * such as {@code /usr/bin:/bin:/usr/sbin:/sbin}. On lookup misses this resolver lazily probes
 * the user's login shell once (cached) and checks well-known platform installation directories.
 */
@Slf4j
public final class ToolPathResolver {

    static final String SHELL_ENV_START = "__DS_ENV_START__";
    static final String SHELL_ENV_END = "__DS_ENV_END__";
    static final String DISABLE_SHELL_PROBE_PROP = "datasheet.disable.shell.path.probe";
    private static final long SHELL_PROBE_TIMEOUT_SECONDS = 3L;
    private static final int MAX_PROBE_OUTPUT_BYTES = 64 * 1024;

    private static final ToolPathResolver DEFAULT = new ToolPathResolver(
            () -> System.getProperty("os.name", ""),
            System::getenv,
            System::getProperty,
            ToolPathResolver::defaultProbeShellEnv,
            Files::isRegularFile,
            Files::isExecutable,
            Files::isDirectory,
            ToolPathResolver::listChildrenSafe);

    private final Supplier<String> osNameSupplier;
    private final Function<String, String> envLookup;
    private final Function<String, String> propLookup;
    private final Supplier<Map<String, String>> shellProbeSupplier;
    private final java.util.function.Predicate<Path> regularFileCheck;
    private final java.util.function.Predicate<Path> executableCheck;
    private final java.util.function.Predicate<Path> directoryCheck;
    private final Function<Path, List<Path>> directoryLister;

    private volatile Map<String, String> cachedShellEnv;

    ToolPathResolver(
            Supplier<String> osNameSupplier,
            Function<String, String> envLookup,
            Function<String, String> propLookup,
            Supplier<Map<String, String>> shellProbeSupplier,
            java.util.function.Predicate<Path> regularFileCheck,
            java.util.function.Predicate<Path> executableCheck,
            java.util.function.Predicate<Path> directoryCheck,
            Function<Path, List<Path>> directoryLister) {
        this.osNameSupplier = osNameSupplier;
        this.envLookup = envLookup;
        this.propLookup = propLookup;
        this.shellProbeSupplier = shellProbeSupplier;
        this.regularFileCheck = regularFileCheck;
        this.executableCheck = executableCheck;
        this.directoryCheck = directoryCheck;
        this.directoryLister = directoryLister;
    }

    public static String findExecutable(String executable) {
        return DEFAULT.resolveExecutable(executable);
    }

    public static String findMavenExecutable() {
        return DEFAULT.resolveMavenExecutable();
    }

    public static String buildEffectivePath(Path... prependDirs) {
        return DEFAULT.resolveEffectivePath(prependDirs);
    }

    public static String resolveJavaHomeForSubprocess() {
        return DEFAULT.resolveJavaHome();
    }

    String resolveExecutable(String executable) {
        if (executable == null || executable.isBlank()) {
            return null;
        }
        String name = executable.trim();
        boolean isWin = isWindows();

        // 1. Fast path: current process PATH (zero subprocesses)
        String inProcessPath = searchPathString(envLookup.apply("PATH"), name, isWin);
        if (inProcessPath != null) {
            return inProcessPath;
        }

        // 2. Cached login/interactive shell PATH (non-Windows)
        if (!isWin && isShellProbeEnabled()) {
            Map<String, String> shellEnv = getShellEnv();
            String inShellPath = searchPathString(shellEnv.get("PATH"), name, false);
            if (inShellPath != null) {
                return inShellPath;
            }
        }

        // 3. Well-known platform fallback directories
        for (Path dir : collectFallbackDirs("mvn".equalsIgnoreCase(name), isWin)) {
            String found = findInDirectory(dir, name, isWin);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    String resolveMavenExecutable() {
        boolean isWin = isWindows();

        // 1. Explicit executable overrides
        for (String explicit : List.of(
                safeProp("datasheet.mvn"),
                safeEnv("DATASHEET_MVN"))) {
            if (!explicit.isBlank()) {
                Path p = Path.of(explicit.trim());
                if (isUsableExecutable(p, isWin)) {
                    return p.toAbsolutePath().normalize().toString();
                }
            }
        }

        // 2. Explicit Maven home overrides (process env first)
        for (String home : List.of(
                safeEnv("DATASHEET_MAVEN_HOME"),
                safeEnv("MAVEN_HOME"),
                safeEnv("M2_HOME"))) {
            String found = findMavenInHome(home, isWin);
            if (found != null) {
                return found;
            }
        }

        // 3. Standard PATH / shell PATH / fallback search
        String fromExecSearch = resolveExecutable("mvn");
        if (fromExecSearch != null) {
            return fromExecSearch;
        }

        // 4. Shell-probed Maven home variables (in case set without adding to PATH)
        if (!isWin && isShellProbeEnabled()) {
            Map<String, String> shellEnv = getShellEnv();
            for (String key : List.of("MAVEN_HOME", "M2_HOME")) {
                String found = findMavenInHome(shellEnv.get(key), false);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    String resolveEffectivePath(Path... prependDirs) {
        boolean isWin = isWindows();
        Set<String> entries = new LinkedHashSet<>();

        if (prependDirs != null) {
            for (Path dir : prependDirs) {
                if (dir != null) {
                    String s = dir.toAbsolutePath().normalize().toString();
                    if (!s.isBlank()) {
                        entries.add(s);
                    }
                }
            }
        }

        addPathEntries(entries, envLookup.apply("PATH"));

        if (!isWin && isShellProbeEnabled()) {
            addPathEntries(entries, getShellEnv().get("PATH"));
        }

        return String.join(File.pathSeparator, entries);
    }

    String resolveJavaHome() {
        boolean isWin = isWindows();

        String envJavaHome = safeEnv("JAVA_HOME");
        if (isValidDirectory(envJavaHome)) {
            return Path.of(envJavaHome).toAbsolutePath().normalize().toString();
        }

        if (!isWin && isShellProbeEnabled()) {
            String shellJavaHome = getShellEnv().get("JAVA_HOME");
            if (isValidDirectory(shellJavaHome)) {
                return Path.of(shellJavaHome).toAbsolutePath().normalize().toString();
            }
        }

        String runtimeJavaHome = safeProp("java.home");
        if (isValidDirectory(runtimeJavaHome)) {
            Path homePath = Path.of(runtimeJavaHome).toAbsolutePath().normalize();
            Path javac = homePath.resolve("bin").resolve(isWin ? "javac.exe" : "javac");
            if (isUsableExecutable(javac, isWin)) {
                return homePath.toString();
            }
        }
        return null;
    }

    private Map<String, String> getShellEnv() {
        Map<String, String> existing = this.cachedShellEnv;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            existing = this.cachedShellEnv;
            if (existing != null) {
                return existing;
            }
            Map<String, String> probed = null;
            try {
                probed = shellProbeSupplier.get();
            } catch (Exception e) {
                log.debug("Shell environment probe failed: {}", e.getMessage());
            }
            Map<String, String> normalized = (probed == null || probed.isEmpty())
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(probed));
            this.cachedShellEnv = normalized;
            return normalized;
        }
    }

    private String findMavenInHome(String rawHome, boolean isWin) {
        if (rawHome == null || rawHome.isBlank()) {
            return null;
        }
        Path bin = Path.of(rawHome.trim()).resolve("bin");
        return findInDirectory(bin, "mvn", isWin);
    }

    private String searchPathString(String pathEnv, String executable, boolean isWin) {
        if (pathEnv == null || pathEnv.isBlank()) {
            return null;
        }
        for (String dir : pathEnv.split(File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            String found = findInDirectory(Path.of(dir.trim()), executable, isWin);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private String findInDirectory(Path dir, String executable, boolean isWin) {
        if (dir == null) {
            return null;
        }
        String[] exts = extensionsFor(executable, isWin);
        for (String ext : exts) {
            try {
                Path candidate = dir.resolve(executable + ext);
                if (isUsableExecutable(candidate, isWin)) {
                    return candidate.toAbsolutePath().normalize().toString();
                }
            } catch (Exception ignored) {
                // Skip invalid path entries
            }
        }
        return null;
    }

    private static String[] extensionsFor(String executable, boolean isWin) {
        if (!isWin) {
            return new String[]{""};
        }
        if ("mvn".equalsIgnoreCase(executable)) {
            return new String[]{".cmd", ".bat", ".exe", ""};
        }
        return new String[]{".exe", ".cmd", ".bat", ""};
    }

    private boolean isUsableExecutable(Path candidate, boolean isWin) {
        try {
            return regularFileCheck.test(candidate) && (isWin || executableCheck.test(candidate));
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean isValidDirectory(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return false;
        }
        try {
            return directoryCheck.test(Path.of(rawPath.trim()));
        } catch (Exception ignored) {
            return false;
        }
    }

    private List<Path> collectFallbackDirs(boolean includeMavenExtras, boolean isWin) {
        List<Path> dirs = new ArrayList<>();
        String home = safeProp("user.home");
        String os = safeOs();

        if (isWin) {
            if (includeMavenExtras) {
                String programFiles = safeEnv("ProgramFiles");
                if (!programFiles.isBlank()) {
                    addMatchingChildBins(dirs, Path.of(programFiles, "Apache"), "maven");
                }
            }
            if (!home.isBlank()) {
                dirs.add(Path.of(home, "scoop", "shims"));
            }
            String programData = safeEnv("ProgramData");
            if (!programData.isBlank()) {
                dirs.add(Path.of(programData, "chocolatey", "bin"));
            }
            return dirs;
        }

        if (os.contains("mac") || os.contains("darwin")) {
            dirs.add(Path.of("/opt/homebrew/bin"));
            dirs.add(Path.of("/opt/homebrew/sbin"));
            dirs.add(Path.of("/usr/local/bin"));
            if (!home.isBlank()) {
                dirs.add(Path.of(home, ".local", "bin"));
                dirs.add(Path.of(home, "bin"));
                dirs.add(Path.of(home, "Library", "Application Support", "JetBrains", "Toolbox", "scripts"));
                if (includeMavenExtras) {
                    dirs.add(Path.of(home, ".sdkman", "candidates", "maven", "current", "bin"));
                    addMatchingChildBins(dirs, Path.of(home, "Applications"), "apache-maven");
                }
            }
            if (includeMavenExtras) {
                dirs.add(Path.of("/opt/homebrew/opt/maven/bin"));
                dirs.add(Path.of("/usr/local/opt/maven/bin"));
                addMatchingChildBins(dirs, Path.of("/opt"), "apache-maven");
                addIntelliJBundledMavenBins(dirs, Path.of("/Applications"));
                if (!home.isBlank()) {
                    addIntelliJBundledMavenBins(dirs, Path.of(home, "Applications"));
                }
            }
            return dirs;
        }

        // Linux / Unix
        dirs.add(Path.of("/usr/local/bin"));
        if (!home.isBlank()) {
            dirs.add(Path.of(home, ".local", "bin"));
            dirs.add(Path.of(home, "bin"));
            dirs.add(Path.of(home, ".local", "share", "JetBrains", "Toolbox", "scripts"));
            if (includeMavenExtras) {
                dirs.add(Path.of(home, ".sdkman", "candidates", "maven", "current", "bin"));
                addMatchingChildBins(dirs, Path.of(home, "Applications"), "apache-maven");
            }
        }
        if (includeMavenExtras) {
            dirs.add(Path.of("/opt/maven/bin"));
            addMatchingChildBins(dirs, Path.of("/opt"), "apache-maven");
        }
        return dirs;
    }

    private void addMatchingChildBins(List<Path> out, Path parentDir, String prefixLower) {
        for (Path child : safeListDir(parentDir)) {
            Path fileName = child.getFileName();
            if (fileName != null && fileName.toString().toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                out.add(child.resolve("bin"));
            }
        }
    }

    private void addIntelliJBundledMavenBins(List<Path> out, Path applicationsDir) {
        for (Path child : safeListDir(applicationsDir)) {
            Path fileName = child.getFileName();
            if (fileName == null) {
                continue;
            }
            String name = fileName.toString();
            if (name.startsWith("IntelliJ IDEA") && name.endsWith(".app")) {
                out.add(child.resolve("Contents/plugins/maven/lib/maven3/bin"));
            }
        }
    }

    private List<Path> safeListDir(Path dir) {
        if (dir == null) {
            return List.of();
        }
        try {
            if (!directoryCheck.test(dir)) {
                return List.of();
            }
            List<Path> children = directoryLister.apply(dir);
            return children == null ? List.of() : children;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static List<Path> listChildrenSafe(Path dir) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.sorted().toList();
        } catch (IOException ignored) {
            return List.of();
        }
    }

    private static void addPathEntries(Set<String> out, String pathEnv) {
        if (pathEnv == null || pathEnv.isBlank()) {
            return;
        }
        for (String seg : pathEnv.split(File.pathSeparator)) {
            String trimmed = seg.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
    }

    private boolean isShellProbeEnabled() {
        return !"true".equalsIgnoreCase(safeProp(DISABLE_SHELL_PROBE_PROP));
    }

    private boolean isWindows() {
        return safeOs().contains("win");
    }

    private String safeOs() {
        String raw = osNameSupplier.get();
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private String safeEnv(String key) {
        String raw = envLookup.apply(key);
        return raw == null ? "" : raw.trim();
    }

    private String safeProp(String key) {
        String raw = propLookup.apply(key);
        return raw == null ? "" : raw.trim();
    }

    private static Map<String, String> defaultProbeShellEnv() {
        String shell = resolveLoginShell();
        if (shell == null) {
            return Map.of();
        }
        boolean isFish = Path.of(shell).getFileName().toString().toLowerCase(Locale.ROOT).equals("fish");
        String cmd = isFish
                ? "printf '" + SHELL_ENV_START + "\\nPATH=%s\\nJAVA_HOME=%s\\nMAVEN_HOME=%s\\nM2_HOME=%s\\n"
                        + SHELL_ENV_END + "\\n' (string join ':' $PATH) \"$JAVA_HOME\" \"$MAVEN_HOME\" \"$M2_HOME\""
                : "printf '" + SHELL_ENV_START + "\\nPATH=%s\\nJAVA_HOME=%s\\nMAVEN_HOME=%s\\nM2_HOME=%s\\n"
                        + SHELL_ENV_END + "\\n' \"$PATH\" \"$JAVA_HOME\" \"$MAVEN_HOME\" \"$M2_HOME\"";

        Map<String, String> result = runShellProbe(List.of(shell, "-l", "-i", "-c", cmd));
        if (!result.isEmpty()) {
            return result;
        }
        return runShellProbe(List.of(shell, "-l", "-c", cmd));
    }

    private static String resolveLoginShell() {
        String configured = System.getenv("SHELL");
        if (configured != null && !configured.isBlank()) {
            Path p = Path.of(configured.trim());
            if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                return p.toString();
            }
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<String> candidates = os.contains("mac") || os.contains("darwin")
                ? List.of("/bin/zsh", "/bin/bash", "/bin/sh")
                : List.of("/bin/bash", "/bin/zsh", "/bin/sh");
        for (String c : candidates) {
            Path p = Path.of(c);
            if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                return c;
            }
        }
        return null;
    }

    private static Map<String, String> runShellProbe(List<String> command) {
        try {
            boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            ProcessBuilder pb = new ProcessBuilder(command)
                    .redirectInput(ProcessBuilder.Redirect.from(new File(isWin ? "NUL" : "/dev/null")))
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            Process process = pb.start();
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                InputStream stdout = process.getInputStream();
                Thread drainer = Thread.ofPlatform()
                        .daemon(true)
                        .name("tool-path-shell-probe")
                        .start(() -> {
                            byte[] buf = new byte[1024];
                            try {
                                int n;
                                while ((n = stdout.read(buf)) >= 0) {
                                    int remaining = MAX_PROBE_OUTPUT_BYTES - out.size();
                                    if (remaining > 0) {
                                        out.write(buf, 0, Math.min(n, remaining));
                                    }
                                }
                            } catch (IOException ignored) {
                            }
                        });

                boolean finished = process.waitFor(SHELL_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (!finished) {
                    process.destroyForcibly();
                    log.debug("Shell PATH probe timed out: {}", command);
                    return Map.of();
                }
                drainer.join(500L);
                if (process.exitValue() != 0) {
                    return Map.of();
                }
                return parseShellEnvOutput(out.toString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                return Map.of();
            }
        } catch (Exception e) {
            log.debug("Shell PATH probe failed for {}: {}", command, e.getMessage());
            return Map.of();
        }
    }

    static Map<String, String> parseShellEnvOutput(String output) {
        if (output == null || output.isEmpty()) {
            return Map.of();
        }
        int start = output.indexOf(SHELL_ENV_START);
        if (start < 0) {
            return Map.of();
        }
        int bodyStart = start + SHELL_ENV_START.length();
        int end = output.indexOf(SHELL_ENV_END, bodyStart);
        if (end < 0) {
            return Map.of();
        }
        String block = output.substring(bodyStart, end);
        Map<String, String> parsed = new LinkedHashMap<>();
        for (String line : block.split("\\R")) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String val = line.substring(eq + 1).trim();
            if (!key.isEmpty() && !val.isEmpty()) {
                parsed.put(key, val);
            }
        }
        return parsed;
    }
}
