package org.reldb.datasheet.execution;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.util.FileTreeSupport;
import org.reldb.datasheet.sdk.SitePlugin;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

/**
 * Compiles {@code .java} plugin sources or extracts pre-built {@code .jar}, {@code .py}, and {@code .js}
 * artifacts from the exact Git commit hash pinned on a {@link PluginHook} or
 * {@link org.reldb.datasheet.endpoint.EndpointDefinition}.
 */
@Slf4j
public class GitArtifactService {

    public record BuiltArtifact(
            String artifactKey,
            String gitRepo,
            String commitHash,
            String runtimeKind,
            String sourceKind,
            @JsonIgnore List<Path> artifactPaths,
            List<String> fileNames,
            List<String> pluginNames,
            Instant builtAt) {
    }

    private final Path artifactsRoot;
    private final String datasheetId;
    private final GitRepositoryManager gitManager;
    private final Map<String, BuiltArtifact> cache = new ConcurrentHashMap<>();
    private final Map<String, Object> buildLocks = new ConcurrentHashMap<>();
    @Setter
    private volatile boolean allowInProcessDiscovery = true;

    public GitArtifactService(Path dataDir, GitRepositoryManager gitManager) {
        this(dataDir, "default", gitManager);
    }

    public GitArtifactService(Path dataDir, String datasheetId, GitRepositoryManager gitManager) {
        this.datasheetId = (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim();
        this.artifactsRoot = dataDir.toAbsolutePath().normalize()
                .resolve("artifacts")
                .resolve(sanitize(this.datasheetId));
        this.gitManager = gitManager;
    }

    public List<BuiltArtifact> listArtifacts() {
        return cache.values().stream()
                .sorted((a, b) -> b.builtAt().compareTo(a.builtAt()))
                .toList();
    }

    public BuiltArtifact buildArtifact(String gitRepo, String refOrCommitHash, String runtime) throws IOException {
        if (gitRepo == null || gitRepo.isBlank()) {
            throw new IllegalArgumentException("gitRepo must not be blank");
        }
        String repo = gitRepo.trim();
        String commitHash = gitManager.resolveCommitHash(repo, refOrCommitHash)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Cannot resolve commit/ref '" + refOrCommitHash + "' in repo '" + repo + "'"));
        String runtimeKind = normalizeRuntimeKind(runtime);
        String cacheKey = datasheetId + ":" + repo + "@" + commitHash + ":" + runtimeKind;

        Object lock = buildLocks.computeIfAbsent(cacheKey, _ -> new Object());
        synchronized (lock) {
            BuiltArtifact existing = cache.get(cacheKey);
            if (existing != null && existing.artifactPaths().stream().allMatch(Files::isRegularFile)) {
                return existing;
            }
            BuiltArtifact built = switch (runtimeKind) {
                case "python" -> extractScriptArtifact(repo, commitHash, "python", ".py");
                case "js" -> extractScriptArtifact(repo, commitHash, "js", ".js", ".cjs");
                default -> buildJvmArtifact(repo, commitHash);
            };
            cache.put(cacheKey, built);
            return built;
        }
    }

    public Optional<BuiltArtifact> resolveIfPinned(String gitRepo, String commitOrRef, String runtime) {
        if (gitRepo == null || gitRepo.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(buildArtifact(gitRepo, commitOrRef, runtime));
        } catch (IllegalArgumentException e) {
            log.debug("No Git artifact resolved for {}@{}: {}", gitRepo, commitOrRef, e.getMessage());
            return Optional.empty();
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Failed preparing Git artifact for " + gitRepo + "@" + commitOrRef + ": " + e.getMessage(), e);
        }
    }

    public static String normalizeRuntimeKind(String runtime) {
        if (runtime == null || runtime.isBlank()) {
            return "jvm";
        }
        String lower = runtime.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("python")) {
            return "python";
        }
        if (lower.equals("js") || lower.contains("javascript") || lower.contains("node") || lower.equals("ds-runtime-js")) {
            return "js";
        }
        return "jvm";
    }

    private synchronized BuiltArtifact buildJvmArtifact(String repo, String commitHash) throws IOException {
        String artifactKey = sanitize(datasheetId) + ":" + repo + "@" + commitHash;
        Path commitDir = artifactsRoot.resolve(sanitize(repo)).resolve(commitHash).resolve("jvm");
        Files.createDirectories(commitDir);

        Map<String, byte[]> entries = gitManager.listFileEntries(repo, commitHash);

        // 1. Pull pre-built .jar artifacts if present in the commit
        List<Path> prebuiltJars = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            if (isIncludedJavaArtifactPath(entry.getKey())
                    && entry.getKey().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                Path jarDest = safeResolveSubpath(commitDir.resolve("prebuilt"), entry.getKey());
                Files.createDirectories(jarDest.getParent());
                Files.write(jarDest, entry.getValue());
                prebuiltJars.add(jarDest);
            }
        }
        if (!prebuiltJars.isEmpty()) {
            List<String> pluginNames = allowInProcessDiscovery ? inspectJarPlugins(prebuiltJars) : inspectJarServicesStatic(prebuiltJars);
            log.info("Loaded {} prebuilt JAR(s) for {} -> plugins={}", prebuiltJars.size(), artifactKey, pluginNames);
            return new BuiltArtifact(
                    artifactKey,
                    repo,
                    commitHash,
                    "jvm",
                    "git-prebuilt-jar",
                    List.copyOf(prebuiltJars),
                    prebuiltJars.stream().map(p -> p.getFileName().toString()).toList(),
                    pluginNames,
                    Instant.now());
        }

        // 2. Otherwise dynamically compile .java sources from this exact Git commit
        Map<String, byte[]> javaSources = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            if (isIncludedJavaArtifactPath(entry.getKey()) && entry.getKey().endsWith(".java")) {
                javaSources.put(entry.getKey(), entry.getValue());
            }
        }
        if (javaSources.isEmpty()) {
            throw new IllegalArgumentException(
                    "No .java sources or .jar artifacts found in " + repo + "@" + commitHash);
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("System JavaCompiler unavailable (JDK required for Git .java compilation)");
        }

        Path srcDir = commitDir.resolve("src");
        Path classesDir = commitDir.resolve("classes");
        FileTreeSupport.deleteDirectoryQuietly(srcDir);
        FileTreeSupport.deleteDirectoryQuietly(classesDir);
        Files.createDirectories(srcDir);
        Files.createDirectories(classesDir);

        List<Path> sourceFiles = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : javaSources.entrySet()) {
            Path dest = srcDir.resolve(entry.getKey()).normalize();
            if (!dest.startsWith(srcDir)) {
                throw new IllegalArgumentException("Invalid source path in Git commit: " + entry.getKey());
            }
            if (dest.getParent() != null) {
                Files.createDirectories(dest.getParent());
            }
            Files.write(dest, entry.getValue());
            sourceFiles.add(dest);
        }

        String classpath = buildCompilerClasspath();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> compilationUnits =
                    fileManager.getJavaFileObjectsFromPaths(sourceFiles);
            List<String> options = new ArrayList<>();
            options.add("-d");
            options.add(classesDir.toString());
            if (!classpath.isBlank()) {
                options.add("-classpath");
                options.add(classpath);
            }
            options.add("-proc:none");

            JavaCompiler.CompilationTask task = compiler.getTask(
                    null, fileManager, diagnostics, options, null, compilationUnits);
            Boolean ok = task.call();
            if (!Boolean.TRUE.equals(ok)) {
                StringBuilder errors = new StringBuilder();
                for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                    if (d.getKind() == Diagnostic.Kind.ERROR) {
                        errors.append(d.getMessage(Locale.ROOT)).append(" (")
                                .append(d.getSource() != null ? d.getSource().getName() : "unknown")
                                .append(":").append(d.getLineNumber()).append(")\n");
                    }
                }
                throw new IllegalStateException("Java compilation failed for " + artifactKey + ": " + errors);
            }
        }

        // Discover compiled SitePlugin classes & generate META-INF/services registration
        List<String> serviceClasses = new ArrayList<>();
        List<String> pluginNames = new ArrayList<>();
        if (allowInProcessDiscovery) {
            discoverCompiledPlugins(classesDir, serviceClasses, pluginNames);
        } else {
            // Container mode: avoid executing untrusted static initializers/constructors inside engine JVM.
            discoverCompiledPluginsStatic(classesDir, javaSources, serviceClasses, pluginNames);
        }

        if (!serviceClasses.isEmpty()) {
            Path servicesFile = classesDir.resolve("META-INF/services/" + SitePlugin.class.getName());
            Files.createDirectories(servicesFile.getParent());
            Files.writeString(servicesFile, String.join("\n", serviceClasses) + "\n", StandardCharsets.UTF_8);
        }

        String shortHash = commitHash.substring(0, Math.min(8, commitHash.length()));
        Path jarPath = commitDir.resolve(sanitize(repo) + "-" + shortHash + ".jar");
        packageJar(classesDir, jarPath);

        log.info("Compiled Git artifact {} -> {} (plugins={})", artifactKey, jarPath.getFileName(), pluginNames);
        return new BuiltArtifact(
                artifactKey,
                repo,
                commitHash,
                "jvm",
                "git-compiled",
                List.of(jarPath),
                List.of(jarPath.getFileName().toString()),
                pluginNames,
                Instant.now());
    }

    private synchronized BuiltArtifact extractScriptArtifact(
            String repo,
            String commitHash,
            String runtimeKind,
            String... extensions) throws IOException {
        String artifactKey = sanitize(datasheetId) + ":" + repo + "@" + commitHash;
        Path targetDir = artifactsRoot.resolve(sanitize(repo)).resolve(commitHash).resolve(runtimeKind);
        Files.createDirectories(targetDir);

        Map<String, byte[]> entries = gitManager.listFileEntries(repo, commitHash);
        List<Path> scriptFiles = new ArrayList<>();
        List<String> fileNames = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            if (isExcludedScriptArtifactPath(entry.getKey())) {
                continue;
            }
            String lower = entry.getKey().toLowerCase(Locale.ROOT);
            boolean match = false;
            for (String ext : extensions) {
                if (lower.endsWith(ext)) {
                    match = true;
                    break;
                }
            }
            if (match) {
                Path dest = safeResolveSubpath(targetDir, entry.getKey());
                Files.createDirectories(dest.getParent());
                Files.write(dest, entry.getValue());
                scriptFiles.add(dest);
                fileNames.add(entry.getKey());
            }
        }
        if (scriptFiles.isEmpty()) {
            throw new IllegalArgumentException(
                    "No " + String.join("/", extensions) + " plugin files found in " + artifactKey);
        }

        return new BuiltArtifact(
                artifactKey,
                repo,
                commitHash,
                runtimeKind,
                "git-script",
                List.copyOf(scriptFiles),
                List.copyOf(fileNames),
                fileNames,
                Instant.now());
    }

    private static boolean isIncludedJavaArtifactPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return false;
        }
        String norm = rawPath.replace('\\', '/').toLowerCase(Locale.ROOT);
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        return !(norm.startsWith(".sdk/") || norm.contains("/.sdk/")
                || norm.startsWith(".built/") || norm.contains("/.built/")
                || norm.startsWith("target/") || norm.contains("/target/")
                || norm.startsWith("build/") || norm.contains("/build/")
                || norm.startsWith("java/src/test/") || norm.contains("/src/test/")
                || norm.startsWith("src/test/"));
    }

    private static boolean isExcludedScriptArtifactPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return true;
        }
        String norm = rawPath.replace('\\', '/').toLowerCase(Locale.ROOT);
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        if (norm.startsWith(".sdk/") || norm.contains("/.sdk/")
                || norm.startsWith(".built/") || norm.contains("/.built/")
                || norm.startsWith("target/") || norm.contains("/target/")
                || norm.startsWith("build/") || norm.contains("/build/")
                || norm.startsWith("node_modules/") || norm.contains("/node_modules/")
                || norm.startsWith("python/tests/") || norm.startsWith("js/tests/")
                || norm.contains("/tests/") || norm.contains("/test/")
                || norm.startsWith("tests/") || norm.startsWith("test/")) {
            return true;
        }
        int slash = norm.lastIndexOf('/');
        String fileName = slash >= 0 ? norm.substring(slash + 1) : norm;
        return "site_context.py".equals(fileName)
                || "site-context.js".equals(fileName)
                || "cell_context.py".equals(fileName)
                || "cell-context.js".equals(fileName)
                || (fileName.startsWith("test_") && fileName.endsWith(".py"))
                || fileName.endsWith("_test.py")
                || fileName.endsWith(".test.js")
                || fileName.endsWith(".spec.js");
    }

    private static Path safeResolveSubpath(Path root, String relativeKey) {
        Path normRoot = root.toAbsolutePath().normalize();
        Path resolved = normRoot.resolve(relativeKey).normalize();
        if (!resolved.startsWith(normRoot)) {
            throw new IllegalArgumentException("Invalid artifact path in Git commit: " + relativeKey);
        }
        return resolved;
    }

    private static List<String> inspectJarServicesStatic(List<Path> jarPaths) {
        Set<String> names = new LinkedHashSet<>();
        String serviceEntry = "META-INF/services/" + SitePlugin.class.getName();
        for (Path jarPath : jarPaths) {
            try (java.util.jar.JarFile jf = new java.util.jar.JarFile(jarPath.toFile())) {
                JarEntry je = jf.getJarEntry(serviceEntry);
                if (je != null) {
                    String content = new String(jf.getInputStream(je).readAllBytes(), StandardCharsets.UTF_8);
                    for (String line : content.split("\\R")) {
                        String trimmed = line.split("#", 2)[0].trim();
                        if (!trimmed.isEmpty()) {
                            names.add(trimmed);
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("Could not read services metadata from JAR {}: {}", jarPath.getFileName(), e.getMessage());
            }
        }
        return List.copyOf(names);
    }

    private static void discoverCompiledPluginsStatic(
            Path classesDir,
            Map<String, byte[]> javaSources,
            List<String> serviceClassesOut,
            List<String> pluginNamesOut) {
        for (Map.Entry<String, byte[]> entry : javaSources.entrySet()) {
            String src = new String(entry.getValue(), StandardCharsets.UTF_8);
            if (!src.contains("SitePlugin") && !src.contains("RestEndpointPlugin")
                    && !src.contains("DatasourcePlugin") && !src.contains("DatasheetTypePlugin")
                    && !src.contains("FormCodeBehindPlugin") && !src.contains("ReportCodeBehindPlugin")) {
                continue;
            }
            java.util.regex.Matcher pkg = java.util.regex.Pattern.compile("\\bpackage\\s+([A-Za-z0-9_.]+)\\s*;").matcher(src);
            java.util.regex.Matcher cls = java.util.regex.Pattern.compile("\\bclass\\s+([A-Za-z_][A-Za-z0-9_]*)\\b").matcher(src);
            if (cls.find()) {
                String simple = cls.group(1);
                String fqcn = pkg.find() ? pkg.group(1) + "." + simple : simple;
                if (Files.isRegularFile(classesDir.resolve(fqcn.replace('.', '/') + ".class"))) {
                    serviceClassesOut.add(fqcn);
                    pluginNamesOut.add(simple);
                }
            }
        }
    }

    private static void discoverCompiledPlugins(
            Path classesDir,
            List<String> serviceClassesOut,
            List<String> pluginNamesOut) throws IOException {
        URL[] urls = {classesDir.toUri().toURL()};
        try (URLClassLoader loader = new URLClassLoader(urls, SitePlugin.class.getClassLoader())) {
            try (Stream<Path> walk = Files.walk(classesDir)) {
                List<Path> classFiles = walk
                        .filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".class"))
                        .sorted()
                        .toList();
                for (Path classFile : classFiles) {
                    String rel = classesDir.relativize(classFile).toString();
                    String className = rel.substring(0, rel.length() - ".class".length())
                            .replace(File.separatorChar, '.')
                            .replace('/', '.');
                    if (className.contains("$")) {
                        continue;
                    }
                    try {
                        Class<?> cls = Class.forName(className, true, loader);
                        if (SitePlugin.class.isAssignableFrom(cls)
                                && !cls.isInterface()
                                && !Modifier.isAbstract(cls.getModifiers())) {
                            SitePlugin instance = (SitePlugin) cls.getDeclaredConstructor().newInstance();
                            serviceClassesOut.add(className);
                            pluginNamesOut.add(instance.getName());
                        }
                    } catch (Throwable t) {
                        log.debug("Skipping compiled class {}: {}", className, t.getMessage());
                    }
                }
            }
        }
    }

    private static List<String> inspectJarPlugins(List<Path> jarPaths) {
        List<String> names = new ArrayList<>();
        try {
            URL[] urls = new URL[jarPaths.size()];
            for (int i = 0; i < jarPaths.size(); i++) {
                urls[i] = jarPaths.get(i).toUri().toURL();
            }
            try (URLClassLoader loader = new URLClassLoader(urls, SitePlugin.class.getClassLoader())) {
                ServiceLoader<SitePlugin> sl = ServiceLoader.load(SitePlugin.class, loader);
                for (SitePlugin plugin : sl) {
                    names.add(plugin.getName());
                }
            }
        } catch (Exception e) {
            log.warn("Could not inspect JAR plugins: {}", e.getMessage());
        }
        return names;
    }

    private static void packageJar(Path classesDir, Path jarOut) throws IOException {
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarOut));
             Stream<Path> walk = Files.walk(classesDir)) {
            List<Path> files = walk.filter(Files::isRegularFile).sorted().toList();
            for (Path file : files) {
                String entryName = classesDir.relativize(file).toString().replace('\\', '/');
                JarEntry entry = new JarEntry(entryName);
                jos.putNextEntry(entry);
                jos.write(Files.readAllBytes(file));
                jos.closeEntry();
            }
        }
    }

    private static String buildCompilerClasspath() {
        Set<String> entries = new LinkedHashSet<>();
        String sysCp = System.getProperty("java.class.path");
        if (sysCp != null && !sysCp.isBlank()) {
            for (String item : sysCp.split(File.pathSeparator)) {
                if (!item.isBlank()) {
                    entries.add(item);
                }
            }
        }
        for (Class<?> anchor : List.of(SitePlugin.class, com.fasterxml.jackson.databind.JsonNode.class)) {
            try {
                var source = anchor.getProtectionDomain().getCodeSource();
                if (source != null && source.getLocation() != null) {
                    entries.add(Path.of(source.getLocation().toURI()).toString());
                }
            } catch (Exception ignored) {
            }
        }
        return String.join(File.pathSeparator, entries);
    }

    private static String sanitize(String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}
