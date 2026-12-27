package org.reldb.datasheet.code;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.revwalk.RevCommit;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.execution.GitArtifactService;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.form.FormCell;
import org.reldb.datasheet.form.FormCellContentKind;
import org.reldb.datasheet.form.FormCodeBehindConfig;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.form.FormWidget;
import org.reldb.datasheet.form.FormWidgetType;
import org.reldb.datasheet.report.ReportCodeBehindConfig;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.util.FileTreeSupport;
import org.reldb.datasheet.util.GroupPathSupport;
import org.reldb.datasheet.sdk.SitePlugin;
import org.reldb.datasheet.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.sdk.DatasheetTypePlugin;
import org.reldb.datasheet.sdk.DatasourcePlugin;
import org.reldb.datasheet.sdk.FormCodeBehindPlugin;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.sdk.ReportCodeBehindPlugin;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;
import org.reldb.datasheet.sdk.RestEndpointPlugin;
import org.reldb.datasheet.sdk.SdkVersion;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * Manages the single canonical, IDE-buildable {@code code/} workspace directory for the active datasheet:
 * one standard project per language ({@code java/}, {@code python/}, {@code js/}), offline-provisioned
 * SDKs ({@code .sdk/}), {@code LIVE} hot-reload via {@link CodeWorkspaceWatcher}, two-gear Java compilation
 * (fast SDK-only {@code javac} + Maven/IDE {@code target/deps}), syntax-checked Python/JS indexing,
 * {@code code/endpoints.json} hot-reload, conflict-safe file CRUD, scaffolding, and deliberate Git commits.
 */
@Slf4j
public class CodeWorkspaceManager implements AutoCloseable {

    public static final String CODE_ENDPOINT_SOURCE_KEY = "code";
    private static final Set<String> EXCLUDED_TREE_DIRS = Set.of(
            ".git", ".sdk", ".built", "target", "build", "node_modules", "__pycache__",
            ".venv", "venv", ".idea", ".eclipse", ".settings");
    private static final Set<String> PROTECTED_TOP_DIRS = Set.of(".git", ".sdk", ".built");
    private static final long MAX_EDIT_FILE_BYTES = 4L * 1024L * 1024L;
    private static final Pattern PY_SYNTAX_LINE = Pattern.compile("line\\s+(\\d+)");
    private static final Pattern JS_SYNTAX_LINE = Pattern.compile(":(\\d+)\\s*\\n");
    private static final Pattern PY_CLASS_DEF = Pattern.compile("^class\\s+([A-Za-z_][A-Za-z0-9_]*)\\b", Pattern.MULTILINE);
    private static final Pattern PY_GET_NAME = Pattern.compile("def\\s+get_name\\s*\\([^)]*\\)[^:]*:\\s*\\n\\s+return\\s+[\"']([^\"']+)[\"']");
    private static final Pattern PY_METHOD_DEF = Pattern.compile("^\\s+def\\s+([A-Za-z][A-Za-z0-9_]*)\\s*\\(", Pattern.MULTILINE);
    private static final Pattern JS_CLASS_DEF = Pattern.compile("\\bclass\\s+([A-Za-z_][A-Za-z0-9_]*)\\b");
    private static final Pattern JS_GET_NAME = Pattern.compile("getName\\s*\\(\\s*\\)\\s*\\{\\s*return\\s+[\"'`]([^\"'`]+)[\"'`]");
    private static final Pattern JS_METHOD_DEF = Pattern.compile("^\\s+(?:async\\s+)?([A-Za-z][A-Za-z0-9_]*)\\s*\\([^)]*\\)\\s*\\{", Pattern.MULTILINE);

    private final SdkBundleMaterializer sdkMaterializer = new SdkBundleMaterializer();
    @Getter
    private final LocalIdeLauncher ideLauncher;
    private final boolean strictContainerMode;
    private final String defaultRuntime;

    @Setter
    private volatile GridEventBus eventBus;
    @Setter
    private volatile EndpointRegistry endpointRegistry;
    @Setter
    private volatile HookRegistry hookRegistry;
    @Setter
    private volatile FormService formService;
    @Setter
    private volatile ReportService reportService;
    @Setter
    private volatile Runnable onWorkspaceChanged;
    @Setter
    private volatile java.util.function.Consumer<String> onCodeReloadedListener;
    @Setter
    private volatile Runnable onWorkspaceSwitchedListener;

    private final Object lifecycleLock = new Object();
    private volatile String activeDatasheetId = "default";
    @Getter
    private volatile Path activeCodeDir;
    private volatile String activeCustomCodeDir;
    private volatile CodeWorkspaceWatcher watcher;

    // Live Java state (atomic swap with last-known-good retention on build errors)
    private volatile URLClassLoader liveJavaClassLoader;
    private volatile Path liveJavaJarPath;
    private final Map<String, SitePlugin> liveJavaPlugins = new ConcurrentHashMap<>();
    private final Map<String, CodeComponentDescriptor> liveJavaComponents = new ConcurrentHashMap<>();
    private final Map<String, CodeComponentDescriptor> fallbackJavaComponents = new ConcurrentHashMap<>();

    // Live Python / JS indexed state
    private final Map<String, CodeComponentDescriptor> livePythonComponents = new ConcurrentHashMap<>();
    private final Map<String, CodeComponentDescriptor> liveJsComponents = new ConcurrentHashMap<>();
    private final Map<String, String> livePythonFiles = new ConcurrentHashMap<>();
    private final Map<String, String> liveJsFiles = new ConcurrentHashMap<>();

    private final Map<String, CodeProjectStatus> projectStatuses = new ConcurrentHashMap<>();
    private final AtomicLong javaRev = new AtomicLong(0);
    private final AtomicLong pythonRev = new AtomicLong(0);
    private final AtomicLong jsRev = new AtomicLong(0);
    private volatile List<CodeDiagnostic> endpointsDiagnostics = List.of();
    private volatile boolean endpointsHealthy = true;

    public CodeWorkspaceManager(String defaultRuntime, boolean strictContainerMode) {
        this(defaultRuntime, strictContainerMode, new LocalIdeLauncher());
    }

    public CodeWorkspaceManager(String defaultRuntime, boolean strictContainerMode, LocalIdeLauncher ideLauncher) {
        this.defaultRuntime = (defaultRuntime == null || defaultRuntime.isBlank()) ? "jvm-inprocess" : defaultRuntime;
        this.strictContainerMode = strictContainerMode;
        this.ideLauncher = ideLauncher != null ? ideLauncher : new LocalIdeLauncher();
    }

    /**
     * Activates (or re-activates) the code workspace for a datasheet, provisioning layout + {@code .sdk/},
     * loading or building projects, reloading {@code code/endpoints.json}, and starting file watching.
     */
    public void activateWorkspace(String datasheetId, Path codeDir, String customCodeDirSpec) {
        Runnable switched = this.onWorkspaceSwitchedListener;
        if (switched != null) {
            try {
                switched.run();
            } catch (Exception e) {
                log.debug("Workspace switch listener failed: {}", e.getMessage());
            }
        }
        synchronized (lifecycleLock) {
            closeWatcher();
            releaseLiveJavaLoader();
            liveJavaPlugins.clear();
            liveJavaComponents.clear();
            fallbackJavaComponents.clear();
            livePythonComponents.clear();
            liveJsComponents.clear();
            livePythonFiles.clear();
            liveJsFiles.clear();
            projectStatuses.clear();
            endpointsDiagnostics = List.of();
            endpointsHealthy = true;

            this.activeDatasheetId = (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId;
            this.activeCodeDir = codeDir.toAbsolutePath().normalize();
            this.activeCustomCodeDir = (customCodeDirSpec == null || customCodeDirSpec.isBlank()) ? null : customCodeDirSpec.trim();

            try {
                ensureWorkspaceScaffold(this.activeCodeDir);
                buildJavaInternal(false, true);
                buildPythonInternal();
                buildJsInternal();
                reloadEndpointsManifestInternal();
                startWatcher();
            } catch (Exception e) {
                log.warn("Failed initializing code workspace at {}: {}", this.activeCodeDir, e.getMessage());
            }
        }
    }

    /**
     * Creates missing standard language project folders, build manifests, IDE metadata, {@code .sdk/},
     * and initializes {@code code/.git} without overwriting existing user files.
     */
    public void ensureWorkspaceScaffold(Path codeDir) throws IOException {
        Path root = codeDir.toAbsolutePath().normalize();
        Files.createDirectories(root);

        // 1. Offline SDK bundle (.sdk/)
        sdkMaterializer.materialize(root);

        String sdkVersion = SdkVersion.versionString();

        // 2. Java Maven project
        Path javaDir = root.resolve("java");
        for (String kindDir : List.of("forms", "reports", "hooks", "endpoints", "datasources", "types", "lookups", "generated")) {
            Files.createDirectories(javaDir.resolve("src/main/java/org/reldb/datasheet/workspace/" + kindDir));
        }
        Files.createDirectories(javaDir.resolve("src/main/resources"));
        Files.createDirectories(javaDir.resolve("src/test/java/org/reldb/datasheet/workspace"));
        writeIfMissing(javaDir.resolve("pom.xml"), renderJavaPom(sdkVersion));

        // 3. Python project
        Path pyDir = root.resolve("python");
        for (String kindDir : List.of("forms", "reports", "hooks", "endpoints", "datasources", "types", "lookups", "tests")) {
            Files.createDirectories(pyDir.resolve(kindDir));
        }
        writeIfMissing(pyDir.resolve("pyproject.toml"), renderPythonPyproject(activeDatasheetId));
        writeIfMissing(pyDir.resolve("pyrightconfig.json"), renderPyrightConfig());

        // 4. JavaScript / Node.js project
        Path jsDir = root.resolve("js");
        for (String kindDir : List.of("forms", "reports", "hooks", "endpoints", "datasources", "types", "lookups", "tests")) {
            Files.createDirectories(jsDir.resolve(kindDir));
        }
        writeIfMissing(jsDir.resolve("package.json"), renderJsPackageJson(activeDatasheetId));
        writeIfMissing(jsDir.resolve("jsconfig.json"), renderJsConfig());

        // 5. Root workspace metadata, VS Code multi-root workspace, debug attach config, endpoints.json
        writeIfMissing(root.resolve("datasheet.code-workspace"), renderVsCodeWorkspace());
        Path vscodeDir = root.resolve(".vscode");
        Files.createDirectories(vscodeDir);
        writeIfMissing(vscodeDir.resolve("launch.json"), renderVsCodeLaunchJson());
        writeIfMissing(root.resolve(".gitignore"), renderGitignore());
        writeIfMissing(root.resolve("README.md"), renderWorkspaceReadme(activeDatasheetId));
        writeIfMissing(root.resolve("endpoints.json"), "{\n  \"endpoints\": []\n}\n");

        // 6. Initialize Git repository in code/.git (deliberate commits, never forced per save)
        if (!Files.exists(root.resolve(".git"))) {
            try (Git git = Git.init().setDirectory(root.toFile()).setInitialBranch("main").call()) {
                log.info("Initialized Git repository for code workspace at {}", git.getRepository().getWorkTree());
            } catch (Exception e) {
                log.warn("Could not initialize Git repo in {}: {}", root, e.getMessage());
            }
        }
    }

    /**
     * Updates auto-generated workspace schema/form autocomplete stubs without causing watcher loops.
     */
    public void refreshSchemaStubs(Map<String, List<String>> datasourceTables, Map<String, List<String>> formFields) {
        Path root = activeCodeDir;
        if (root == null || !Files.isDirectory(root)) {
            return;
        }
        sdkMaterializer.writeWorkspaceSchemaStubs(root, datasourceTables, formFields);
    }

    /**
     * Writes seed files if missing and commits them cleanly once into {@code code/.git} when the repo has no HEAD.
     */
    public void seedFilesIfMissingAndCommitInitial(Map<String, String> files, String commitMessage) {
        Path root = activeCodeDir;
        if (root == null || files == null || files.isEmpty()) {
            return;
        }
        boolean wroteAny = false;
        synchronized (lifecycleLock) {
            try {
                for (Map.Entry<String, String> entry : files.entrySet()) {
                    String normKey = normalizeRel(entry.getKey());
                    Path dest = resolveSafeUserPath(root, normKey);
                    boolean shouldWrite = !Files.exists(dest);
                    if (!shouldWrite && "endpoints.json".equalsIgnoreCase(normKey)) {
                        try {
                            List<EndpointDefinition> existingEps = GitEndpointManifestLoader.parseManifest(
                                    Files.readString(dest, StandardCharsets.UTF_8));
                            shouldWrite = existingEps.isEmpty();
                        } catch (Exception ignored) {
                            // Leave unparseable endpoints.json untouched so user edits are never overwritten
                        }
                    }
                    if (shouldWrite) {
                        if (watcher != null) {
                            watcher.suppressPath(normKey);
                        }
                        FileTreeSupport.writeStringAtomically(dest, entry.getValue());
                        if (watcher != null) {
                            watcher.recordSelfWrite(normKey);
                        }
                        wroteAny = true;
                    }
                }
                if (wroteAny) {
                    buildAll(false);
                    try (Git git = Git.open(root.toFile())) {
                        if (git.getRepository().resolve(Constants.HEAD) == null) {
                            git.add().addFilepattern(".").call();
                            git.commit()
                                    .setMessage(commitMessage == null || commitMessage.isBlank()
                                            ? "Initial code workspace setup"
                                            : commitMessage)
                                    .setAuthor("Datasheet System", "system@datasheet.local")
                                    .setCommitter("Datasheet System", "system@datasheet.local")
                                    .call();
                        }
                    } catch (Exception e) {
                        log.debug("Skipped initial commit in {}: {}", root, e.getMessage());
                    }
                }
            } catch (Exception e) {
                log.warn("Failed seeding files in code workspace {}: {}", root, e.getMessage());
            }
        }
    }

    // -------------------------------------------------------------------------
    // Building & Hot Reload
    // -------------------------------------------------------------------------

    public Map<String, Object> build(String language, boolean useMaven) {
        String lang = (language == null || language.isBlank()) ? "all" : language.trim().toLowerCase(Locale.ROOT);
        synchronized (lifecycleLock) {
            switch (lang) {
                case "java", "jvm" -> buildJavaInternal(useMaven, false);
                case "python", "py" -> buildPythonInternal();
                case "js", "javascript", "node" -> buildJsInternal();
                case "endpoints" -> reloadEndpointsManifestInternal();
                case "all" -> buildAll(useMaven);
                default -> throw new IllegalArgumentException("Unsupported build language: " + language);
            }
        }
        return getWorkspaceSummary(true);
    }

    private void buildAll(boolean useMaven) {
        buildJavaInternal(useMaven, false);
        buildPythonInternal();
        buildJsInternal();
        reloadEndpointsManifestInternal();
    }

    /**
     * Ensures {@code .built/java-workspace.jar} is built and up-to-date before packaging an app bundle.
     */
    public void ensurePrebuiltJavaArtifact() {
        synchronized (lifecycleLock) {
            if (activeCodeDir == null) {
                return;
            }
            buildJavaInternal(false, true);
        }
    }

    private void buildJavaInternal(boolean useMaven, boolean allowReusePrebuilt) {
        Path root = activeCodeDir;
        if (root == null) {
            return;
        }
        Path javaDir = root.resolve("java");
        Path srcRoot = javaDir.resolve("src/main/java");
        Path builtDir = root.resolve(".built");
        List<Path> sources = collectFilesWithExtensions(srcRoot, Set.of(".java"));
        List<Path> userSources = sources.stream()
                .filter(p -> !p.getFileName().toString().equals("WorkspaceSchema.java"))
                .toList();

        if (userSources.isEmpty()) {
            releaseLiveJavaLoader();
            liveJavaPlugins.clear();
            liveJavaComponents.clear();
            fallbackJavaComponents.clear();
            projectStatuses.put("java", new CodeProjectStatus(
                    "java", "java", "javac", "IDLE", javaRev.incrementAndGet(),
                    Instant.now().toString(), List.of(), List.of(), null));
            return;
        }

        // Fast startup path: reuse .built/java-workspace.jar only when newer than all inputs (incl. .sdk/)
        // and it contains valid SitePlugin service entries (not legacy CellPlugin entries).
        if (allowReusePrebuilt && !useMaven && !strictContainerMode) {
            Optional<Path> existingJar = findLatestBuiltJavaJar(builtDir);
            List<Path> prebuiltInputs = new ArrayList<>(sources);
            prebuiltInputs.addAll(sdkMaterializer.getJavacClasspathJars(root));
            prebuiltInputs.addAll(collectExtraJavaDependencyJars(javaDir));
            Path javaPom = javaDir.resolve("pom.xml");
            if (Files.isRegularFile(javaPom)) {
                prebuiltInputs.add(javaPom);
            }
            Path sdkMarker = root.resolve(".sdk/version.txt");
            if (Files.isRegularFile(sdkMarker)) {
                prebuiltInputs.add(sdkMarker);
            }
            if (existingJar.isPresent()
                    && isJarNewerThanInputs(existingJar.get(), prebuiltInputs)
                    && !hasLegacyPluginServiceEntry(existingJar.get())) {
                try {
                    if (readWorkspaceServiceClasses(existingJar.get()).isEmpty()) {
                        throw new IOException("Prebuilt JAR contains no SitePlugin service entries: "
                                + existingJar.get().getFileName());
                    }
                    long rev = javaRev.incrementAndGet();
                    Path activeJarCopy = builtDir.resolve("java-workspace-r" + rev + ".jar");
                    Files.copy(existingJar.get(), activeJarCopy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    List<Path> extraDepJars = collectExtraJavaDependencyJars(javaDir);
                    Map<String, SitePlugin> loaded = loadJavaJarIntoScope(activeJarCopy, extraDepJars);
                    cleanupOldRevisionJars(builtDir, activeJarCopy);
                    rebuildJavaComponentDescriptors(root, userSources, loaded, Map.of());
                    projectStatuses.put("java", new CodeProjectStatus(
                            "java", "java", "prebuilt", "OK", rev,
                            Instant.now().toString(),
                            loaded.keySet().stream().sorted(String::compareToIgnoreCase).toList(),
                            List.of(),
                            root.relativize(existingJar.get()).toString().replace('\\', '/')));
                    publishEvent("CODE_RELOADED", "java");
                    notifyCodeReloaded("java");
                    return;
                } catch (Exception e) {
                    log.debug("Prebuilt jar reuse failed; recompiling: {}", e.getMessage());
                }
            }
        }

        List<CodeDiagnostic> diagnostics = new ArrayList<>();
        Path classesDir = builtDir.resolve("java-classes");
        String buildTool = useMaven ? "maven" : "javac";
        try {
            Files.createDirectories(builtDir);
            FileTreeSupport.deleteDirectoryQuietly(classesDir);
            Files.createDirectories(classesDir);

            List<Path> classpathJars = new ArrayList<>(sdkMaterializer.getJavacClasspathJars(root));
            classpathJars.addAll(collectExtraJavaDependencyJars(javaDir));

            if (useMaven) {
                runMavenBuild(root, javaDir, classesDir, diagnostics);
                if (!diagnostics.isEmpty()) {
                    recordJavaError(root, userSources, buildTool, diagnostics);
                    return;
                }
                // Re-scan target/deps after Maven resolved dependencies
                classpathJars = new ArrayList<>(sdkMaterializer.getJavacClasspathJars(root));
                classpathJars.addAll(collectExtraJavaDependencyJars(javaDir));
            } else {
                compileWithSystemJavac(root, sources, classesDir, classpathJars, diagnostics);
                if (!diagnostics.isEmpty()) {
                    recordJavaError(root, userSources, buildTool, diagnostics);
                    return;
                }
            }

            // Discover SitePlugin implementations & generate META-INF/services
            List<String> serviceClasses = new ArrayList<>();
            Map<String, String> pluginNameToClass = new LinkedHashMap<>();
            if (strictContainerMode) {
                discoverJavaPluginsStatic(root, userSources, classesDir, serviceClasses, pluginNameToClass);
            } else {
                discoverJavaPluginsReflective(classesDir, classpathJars, serviceClasses, pluginNameToClass);
            }

            if (!serviceClasses.isEmpty()) {
                Path servicesFile = classesDir.resolve("META-INF/services/" + SitePlugin.class.getName());
                Files.createDirectories(servicesFile.getParent());
                Files.writeString(servicesFile, String.join("\n", serviceClasses) + "\n", StandardCharsets.UTF_8);
            }

            long rev = javaRev.incrementAndGet();
            Path jarOut = builtDir.resolve("java-workspace.jar");
            Path tempJar = builtDir.resolve(".java-workspace-r" + rev + ".tmp.jar");
            packageJar(classesDir, tempJar);

            // Load from a revision-isolated copy so Windows never locks java-workspace.jar on reload
            Path activeJarCopy = builtDir.resolve("java-workspace-r" + rev + ".jar");
            Files.copy(tempJar, activeJarCopy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            FileTreeSupport.moveAtomically(tempJar, jarOut);

            List<Path> extraDeps = collectExtraJavaDependencyJars(javaDir);
            Map<String, SitePlugin> loaded = strictContainerMode
                    ? Map.of()
                    : loadJavaJarIntoScope(activeJarCopy, extraDeps);
            cleanupOldRevisionJars(builtDir, activeJarCopy);

            // Build component index from live instances (or static metadata in container mode)
            rebuildJavaComponentDescriptors(root, userSources, loaded, pluginNameToClass);

            List<String> pluginNames = strictContainerMode
                    ? pluginNameToClass.keySet().stream().sorted(String::compareToIgnoreCase).toList()
                    : loaded.keySet().stream().sorted(String::compareToIgnoreCase).toList();
            projectStatuses.put("java", new CodeProjectStatus(
                    "java", "java", buildTool, "OK", rev,
                    Instant.now().toString(), pluginNames, List.of(),
                    root.relativize(jarOut).toString().replace('\\', '/')));
            publishEvent("CODE_RELOADED", "java");
            notifyCodeReloaded("java");
            log.info("Built live Java workspace ({}) -> {} plugin(s): {}", buildTool, pluginNames.size(), pluginNames);
        } catch (Exception e) {
            diagnostics.add(new CodeDiagnostic("java", "java/pom.xml", 1, 1, "error",
                    e.getMessage() == null ? e.toString() : e.getMessage()));
            recordJavaError(root, userSources, buildTool, diagnostics);
        }
    }

    private void recordJavaError(
            Path codeRoot,
            List<Path> userSources,
            String buildTool,
            List<CodeDiagnostic> diagnostics) {
        indexJavaSourceComponentsFallback(codeRoot, userSources);
        CodeProjectStatus prev = projectStatuses.get("java");
        long rev = prev != null ? prev.revision() : javaRev.get();
        List<String> activePlugins = liveJavaPlugins.keySet().stream().sorted(String::compareToIgnoreCase).toList();
        projectStatuses.put("java", new CodeProjectStatus(
                "java", "java", buildTool, "ERROR", rev,
                Instant.now().toString(), activePlugins, diagnostics,
                prev != null ? prev.builtArtifactPath() : null));
        publishEvent("CODE_BUILD_ERROR", "java");
        log.warn("Live Java workspace build failed with {} diagnostic(s) (keeping last-known-good {} plugin(s))",
                diagnostics.size(), activePlugins.size());
    }

    private void indexJavaSourceComponentsFallback(Path codeRoot, List<Path> userSources) {
        fallbackJavaComponents.clear();
        Set<String> alreadyIndexedPaths = new LinkedHashSet<>();
        for (CodeComponentDescriptor desc : liveJavaComponents.values()) {
            if (desc.relativePath() != null) {
                alreadyIndexedPaths.add(desc.relativePath().replace('\\', '/').toLowerCase(Locale.ROOT));
            }
        }
        Pattern pkgPat = Pattern.compile("\\bpackage\\s+([A-Za-z0-9_.]+)\\s*;");
        Pattern pubClsPat = Pattern.compile("\\bpublic\\s+class\\s+([A-Za-z_][A-Za-z0-9_]*)\\b");
        Pattern anyClsPat = Pattern.compile("\\bclass\\s+([A-Za-z_][A-Za-z0-9_]*)\\b");
        Pattern getNamePat = Pattern.compile("\\bgetName\\s*\\(\\s*\\)\\s*\\{\\s*return\\s+\"([^\"]+)\"\\s*;");
        String runtime = strictContainerMode ? "jvm-container" : "jvm-inprocess";
        for (Path srcFile : userSources) {
            String relPath = codeRoot.relativize(srcFile).toString().replace('\\', '/');
            String normLower = relPath.toLowerCase(Locale.ROOT);
            if (alreadyIndexedPaths.contains(normLower)) {
                continue;
            }
            try {
                String rawSrc = Files.readString(srcFile, StandardCharsets.UTF_8);
                String stripped = stripJavaComments(rawSrc);
                boolean inComponentFolder = normLower.contains("/hooks/")
                        || normLower.contains("/forms/")
                        || normLower.contains("/reports/")
                        || normLower.contains("/endpoints/")
                        || normLower.contains("/datasources/")
                        || normLower.contains("/types/")
                        || normLower.contains("/lookups/");
                boolean mentionsPlugin = stripped.contains("SitePlugin")
                        || stripped.contains("CellPlugin")
                        || stripped.contains("FormCodeBehindPlugin")
                        || stripped.contains("ReportCodeBehindPlugin")
                        || stripped.contains("RestEndpointPlugin")
                        || stripped.contains("DatasourcePlugin")
                        || stripped.contains("DatasheetTypePlugin");
                if (!inComponentFolder && !mentionsPlugin) {
                    continue;
                }
                Matcher pkgMatcher = pkgPat.matcher(stripped);
                String pkgName = pkgMatcher.find() ? pkgMatcher.group(1) : null;
                String fileName = srcFile.getFileName().toString();
                String stem = fileName.endsWith(".java") && fileName.length() > ".java".length()
                        ? fileName.substring(0, fileName.length() - ".java".length())
                        : fileName;
                Matcher pubClsMatcher = pubClsPat.matcher(stripped);
                Matcher anyClsMatcher = anyClsPat.matcher(stripped);
                String simpleName = pubClsMatcher.find()
                        ? pubClsMatcher.group(1)
                        : (anyClsMatcher.find() ? anyClsMatcher.group(1) : stem);
                String fqcn = pkgName != null ? pkgName + "." + simpleName : simpleName;
                Matcher nameMatcher = getNamePat.matcher(stripped);
                String pluginName = (nameMatcher.find() && !nameMatcher.group(1).isBlank())
                        ? nameMatcher.group(1)
                        : simpleName;
                String kind;
                if (stripped.contains("FormCodeBehindPlugin")) {
                    kind = "FORM";
                } else if (stripped.contains("ReportCodeBehindPlugin")) {
                    kind = "REPORT";
                } else if (stripped.contains("RestEndpointPlugin")) {
                    kind = "ENDPOINT";
                } else if (stripped.contains("DatasourcePlugin")) {
                    kind = "DATASOURCE";
                } else if (stripped.contains("DatasheetTypePlugin")) {
                    kind = "TYPE";
                } else {
                    kind = inferKindFromPath(relPath);
                }
                if (!liveJavaComponents.containsKey(pluginName)) {
                    fallbackJavaComponents.putIfAbsent(pluginName, new CodeComponentDescriptor(
                            pluginName, kind, "java", runtime, relPath, fqcn, "", List.of(), List.of(), true));
                }
            } catch (IOException ignored) {
            }
        }
    }

    private void compileWithSystemJavac(
            Path codeRoot,
            List<Path> sources,
            Path classesDir,
            List<Path> classpathJars,
            List<CodeDiagnostic> diagnosticsOut) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("System JavaCompiler unavailable (JDK required for live Java compilation)");
        }
        String cp = classpathJars.stream()
                .map(Path::toString)
                .distinct()
                .reduce((a, b) -> a + File.pathSeparator + b)
                .orElse("");

        DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
        try (StandardJavaFileManager fm = compiler.getStandardFileManager(collector, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromPaths(sources);
            List<String> opts = new ArrayList<>();
            opts.add("-d");
            opts.add(classesDir.toString());
            if (!cp.isBlank()) {
                opts.add("-classpath");
                opts.add(cp);
            }
            opts.add("-g");
            opts.add("-proc:none");
            opts.add("-Xlint:-options");
            Boolean ok = compiler.getTask(null, fm, collector, opts, null, units).call();
            if (!Boolean.TRUE.equals(ok)) {
                for (Diagnostic<? extends JavaFileObject> d : collector.getDiagnostics()) {
                    if (d.getKind() == Diagnostic.Kind.ERROR || d.getKind() == Diagnostic.Kind.WARNING) {
                        String relFile = "java";
                        if (d.getSource() != null) {
                            try {
                                Path p = Path.of(d.getSource().toUri()).toAbsolutePath().normalize();
                                relFile = p.startsWith(codeRoot)
                                        ? codeRoot.relativize(p).toString().replace('\\', '/')
                                        : d.getSource().getName();
                            } catch (Exception ignored) {
                                relFile = d.getSource().getName();
                            }
                        }
                        diagnosticsOut.add(new CodeDiagnostic(
                                "java",
                                relFile,
                                Math.max(1, (int) d.getLineNumber()),
                                Math.max(1, (int) d.getColumnNumber()),
                                d.getKind() == Diagnostic.Kind.ERROR ? "error" : "warning",
                                d.getMessage(Locale.ROOT)));
                    }
                }
                boolean hasError = diagnosticsOut.stream().anyMatch(cd -> "error".equals(cd.severity()));
                if (!hasError) {
                    diagnosticsOut.add(new CodeDiagnostic("java", "java", 1, 1, "error", "Java compilation failed"));
                }
            }
        }
    }

    private void runMavenBuild(
            Path codeRoot,
            Path javaDir,
            Path classesDir,
            List<CodeDiagnostic> diagnosticsOut) throws Exception {
        String mvnExe = findMavenExecutable();
        if (mvnExe == null) {
            throw new IllegalStateException(
                    "Maven ('mvn') executable not found on PATH or standard install locations (set MAVEN_HOME or DATASHEET_MVN)");
        }
        ProcessBuilder pb = new ProcessBuilder(
                mvnExe, "-B", "-q", "compile",
                "dependency:copy-dependencies",
                "-DincludeScope=runtime",
                "-DoutputDirectory=target/deps");
        pb.directory(javaDir.toFile());
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        Path mvnBinDir = Path.of(mvnExe).toAbsolutePath().normalize().getParent();
        String effectivePath = ToolPathResolver.buildEffectivePath(mvnBinDir);
        if (!effectivePath.isBlank()) {
            env.put("PATH", effectivePath);
        }
        String existingJavaHome = env.get("JAVA_HOME");
        if (existingJavaHome == null || existingJavaHome.isBlank()) {
            String resolvedJavaHome = ToolPathResolver.resolveJavaHomeForSubprocess();
            if (resolvedJavaHome != null) {
                env.put("JAVA_HOME", resolvedJavaHome);
            }
        }
        Process p = pb.start();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            in.transferTo(buf);
        }
        boolean finished = p.waitFor(120, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            throw new IllegalStateException("Maven build timed out after 120s");
        }
        String output = buf.toString(StandardCharsets.UTF_8);
        if (p.exitValue() != 0) {
            Pattern linePat = Pattern.compile("([^\\s:\\[\\]]+\\.java):\\[(\\d+),(\\d+)]\\s*(.+)");
            Matcher m = linePat.matcher(output);
            while (m.find()) {
                String rawPath = m.group(1);
                String rel = rawPath;
                try {
                    Path rp = Path.of(rawPath).toAbsolutePath().normalize();
                    if (rp.startsWith(codeRoot)) {
                        rel = codeRoot.relativize(rp).toString().replace('\\', '/');
                    }
                } catch (Exception ignored) {
                }
                diagnosticsOut.add(new CodeDiagnostic(
                        "java", rel,
                        Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3)),
                        "error", m.group(4).trim()));
            }
            if (diagnosticsOut.isEmpty()) {
                diagnosticsOut.add(new CodeDiagnostic("java", "java/pom.xml", 1, 1, "error",
                        output.isBlank() ? "Maven build failed (exit " + p.exitValue() + ")" : output.trim()));
            }
            return;
        }
        Path mavenClasses = javaDir.resolve("target/classes");
        if (Files.isDirectory(mavenClasses)) {
            FileTreeSupport.copyDirectoryRecursively(mavenClasses, classesDir);
        }
    }

    private void discoverJavaPluginsReflective(
            Path classesDir,
            List<Path> classpathJars,
            List<String> serviceClassesOut,
            Map<String, String> pluginNameToClassOut) throws IOException {
        List<URL> urls = new ArrayList<>();
        urls.add(classesDir.toUri().toURL());
        for (Path jar : classpathJars) {
            urls.add(jar.toUri().toURL());
        }
        try (URLClassLoader loader = new WorkspacePluginClassLoader(urls.toArray(URL[]::new), SitePlugin.class.getClassLoader());
             Stream<Path> walk = Files.walk(classesDir)) {
            List<Path> classFiles = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".class"))
                    .sorted()
                    .toList();
            for (Path classFile : classFiles) {
                String rel = classesDir.relativize(classFile).toString();
                String fqcn = rel.substring(0, rel.length() - ".class".length())
                        .replace(File.separatorChar, '.')
                        .replace('/', '.');
                if (fqcn.contains("$")) {
                    continue;
                }
                try {
                    Class<?> cls = Class.forName(fqcn, true, loader);
                    if (SitePlugin.class.isAssignableFrom(cls)
                            && !cls.isInterface()
                            && !Modifier.isAbstract(cls.getModifiers())) {
                        SitePlugin instance = (SitePlugin) cls.getDeclaredConstructor().newInstance();
                        serviceClassesOut.add(fqcn);
                        pluginNameToClassOut.put(instance.getName(), fqcn);
                    }
                } catch (Throwable t) {
                    log.debug("Skipping compiled workspace class {}: {}", fqcn, t.getMessage());
                }
            }
        }
    }

    private void discoverJavaPluginsStatic(
            Path codeRoot,
            List<Path> javaSources,
            Path classesDir,
            List<String> serviceClassesOut,
            Map<String, String> pluginNameToClassOut) {
        Pattern pkgPat = Pattern.compile("\\bpackage\\s+([A-Za-z0-9_.]+)\\s*;");
        Pattern clsPat = Pattern.compile("\\bpublic\\s+class\\s+([A-Za-z_][A-Za-z0-9_]*)\\b");
        for (Path srcFile : javaSources) {
            try {
                String src = Files.readString(srcFile, StandardCharsets.UTF_8);
                if (!src.contains("SitePlugin") && !src.contains("FormCodeBehindPlugin")
                        && !src.contains("ReportCodeBehindPlugin")
                        && !src.contains("RestEndpointPlugin") && !src.contains("DatasourcePlugin")
                        && !src.contains("DatasheetTypePlugin")) {
                    continue;
                }
                Matcher cls = clsPat.matcher(src);
                if (cls.find()) {
                    String simple = cls.group(1);
                    Matcher pkg = pkgPat.matcher(src);
                    String fqcn = pkg.find() ? pkg.group(1) + "." + simple : simple;
                    if (Files.isRegularFile(classesDir.resolve(fqcn.replace('.', '/') + ".class"))) {
                        serviceClassesOut.add(fqcn);
                        pluginNameToClassOut.put(simple, fqcn);
                    }
                }
            } catch (IOException ignored) {
                log.debug("Unable to scan Java source {}", codeRoot.relativize(srcFile));
            }
        }
    }

    private Map<String, SitePlugin> loadJavaJarIntoScope(Path jarPath, List<Path> extraDepJars) throws IOException {
        List<URL> urls = new ArrayList<>();
        urls.add(jarPath.toUri().toURL());
        for (Path dep : extraDepJars) {
            urls.add(dep.toUri().toURL());
        }
        List<String> serviceClasses = readWorkspaceServiceClasses(jarPath);
        URLClassLoader nextLoader = new WorkspacePluginClassLoader(urls.toArray(URL[]::new), SitePlugin.class.getClassLoader());
        Map<String, SitePlugin> nextPlugins = new ConcurrentHashMap<>();
        try {
            for (String fqcn : serviceClasses) {
                Class<?> cls = Class.forName(fqcn, true, nextLoader);
                if (SitePlugin.class.isAssignableFrom(cls)
                        && !cls.isInterface()
                        && !Modifier.isAbstract(cls.getModifiers())) {
                    SitePlugin plugin = (SitePlugin) cls.getDeclaredConstructor().newInstance();
                    nextPlugins.put(plugin.getName(), plugin);
                }
            }
        } catch (Throwable t) {
            try {
                nextLoader.close();
            } catch (IOException ignored) {
            }
            throw new IOException("Failed loading workspace JAR " + jarPath.getFileName() + ": " + t.getMessage(), t);
        }

        if (!serviceClasses.isEmpty() && nextPlugins.isEmpty()) {
            try {
                nextLoader.close();
            } catch (IOException ignored) {
            }
            throw new IOException("Workspace JAR loaded 0 SitePlugin implementations from "
                    + serviceClasses.size() + " service entries: " + jarPath.getFileName());
        }

        // Swap cleanly & release old loader
        liveJavaPlugins.clear();
        liveJavaPlugins.putAll(nextPlugins);
        URLClassLoader prev = this.liveJavaClassLoader;
        this.liveJavaClassLoader = nextLoader;
        this.liveJavaJarPath = jarPath;
        if (prev != null) {
            try {
                prev.close();
            } catch (IOException ignored) {
            }
        }
        return nextPlugins;
    }

    private static List<String> readWorkspaceServiceClasses(Path jarPath) throws IOException {
        String entryName = "META-INF/services/" + SitePlugin.class.getName();
        List<String> classes = new ArrayList<>();
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            JarEntry entry = jf.getJarEntry(entryName);
            if (entry == null) {
                return classes;
            }
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(jf.getInputStream(entry), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    int commentIdx = line.indexOf('#');
                    String cleaned = (commentIdx >= 0 ? line.substring(0, commentIdx) : line).trim();
                    if (!cleaned.isEmpty()) {
                        classes.add(cleaned);
                    }
                }
            }
        }
        return classes;
    }

    /**
     * Child-first classloader for {@code code/java} workspace plugins so workspace classes take
     * precedence over identically named classes on the engine classpath while sharing SDK and
     * common runtime APIs parent-first.
     */
    private static final class WorkspacePluginClassLoader extends URLClassLoader {
        private static final List<String> PARENT_FIRST_PREFIXES = List.of(
                "java.",
                "javax.",
                "jdk.",
                "sun.",
                "org.reldb.datasheet.sdk.",
                "org.slf4j.",
                "com.fasterxml.jackson.");

        WorkspacePluginClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
                if (shouldLoadParentFirst(name)) {
                    return super.loadClass(name, resolve);
                }
                try {
                    Class<?> childClass = findClass(name);
                    if (resolve) {
                        resolveClass(childClass);
                    }
                    return childClass;
                } catch (ClassNotFoundException ignored) {
                    return super.loadClass(name, resolve);
                }
            }
        }

        private static boolean shouldLoadParentFirst(String name) {
            for (String prefix : PARENT_FIRST_PREFIXES) {
                if (name.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
    }

    private void rebuildJavaComponentDescriptors(
            Path codeRoot,
            List<Path> userSources,
            Map<String, SitePlugin> loaded,
            Map<String, String> pluginNameToClass) {
        Map<String, String> classToRelPath = new LinkedHashMap<>();
        Pattern pkgPat = Pattern.compile("\\bpackage\\s+([A-Za-z0-9_.]+)\\s*;");
        Pattern clsPat = Pattern.compile("\\bclass\\s+([A-Za-z_][A-Za-z0-9_]*)\\b");
        for (Path srcFile : userSources) {
            try {
                String rawSrc = Files.readString(srcFile, StandardCharsets.UTF_8);
                String stripped = stripJavaComments(rawSrc);
                String relPath = codeRoot.relativize(srcFile).toString().replace('\\', '/');
                Matcher pkg = pkgPat.matcher(stripped);
                String pkgName = pkg.find() ? pkg.group(1) : null;

                Matcher cls = clsPat.matcher(stripped);
                while (cls.find()) {
                    String fqcn = pkgName != null ? pkgName + "." + cls.group(1) : cls.group(1);
                    classToRelPath.putIfAbsent(fqcn, relPath);
                }

                String fileName = srcFile.getFileName().toString();
                if (fileName.endsWith(".java") && fileName.length() > ".java".length()) {
                    String stem = fileName.substring(0, fileName.length() - ".java".length());
                    String fallbackFqcn = pkgName != null ? pkgName + "." + stem : stem;
                    classToRelPath.putIfAbsent(fallbackFqcn, relPath);
                }
            } catch (IOException ignored) {
            }
        }

        liveJavaComponents.clear();
        fallbackJavaComponents.clear();
        if (!loaded.isEmpty()) {
            for (SitePlugin p : loaded.values()) {
                String fqcn = p.getClass().getName();
                String relPath = classToRelPath.get(fqcn);
                String kind = inferComponentKind(p, relPath);
                String desc = "";
                List<String> handlers = List.of();
                List<String> events = List.of();
                if (p instanceof FormCodeBehindPlugin fp) {
                    try {
                        desc = fp.getDescription() == null ? "" : fp.getDescription();
                        FormEventResponse d = fp.handleFormEvent(
                                FormEventRequest.builder().eventType(FormEventRequest.EventType.DESCRIBE).build());
                        if (d != null) {
                            if (d.getDescription() != null && !d.getDescription().isBlank()) {
                                desc = d.getDescription();
                            }
                            handlers = d.getHandlers() == null ? List.of() : d.getHandlers();
                            events = d.getSupportedEvents() == null ? List.of() : d.getSupportedEvents();
                        }
                    } catch (Exception ignored) {
                    }
                } else if (p instanceof ReportCodeBehindPlugin rp) {
                    try {
                        desc = rp.getDescription() == null ? "" : rp.getDescription();
                        ReportEventResponse d = rp.handleReportEvent(
                                ReportEventRequest.builder().eventType(ReportEventRequest.EventType.DESCRIBE).build());
                        if (d != null) {
                            if (d.getDescription() != null && !d.getDescription().isBlank()) {
                                desc = d.getDescription();
                            }
                            handlers = d.getHandlers() == null ? List.of() : d.getHandlers();
                            events = d.getSupportedEvents() == null ? List.of() : d.getSupportedEvents();
                        }
                    } catch (Exception ignored) {
                    }
                }
                liveJavaComponents.put(p.getName(), new CodeComponentDescriptor(
                        p.getName(), kind, "java",
                        strictContainerMode ? "jvm-container" : "jvm-inprocess",
                        relPath, fqcn, desc, handlers, events, true));
            }
        } else {
            for (Map.Entry<String, String> entry : pluginNameToClass.entrySet()) {
                String relPath = classToRelPath.get(entry.getValue());
                liveJavaComponents.put(entry.getKey(), new CodeComponentDescriptor(
                        entry.getKey(), inferKindFromPath(relPath), "java",
                        strictContainerMode ? "jvm-container" : "jvm-inprocess",
                        relPath, entry.getValue(), "", List.of(), List.of(), true));
            }
        }
    }

    private void buildPythonInternal() {
        Path root = activeCodeDir;
        if (root == null) {
            return;
        }
        Path pyDir = root.resolve("python");
        List<Path> files = collectScriptFiles(pyDir, Set.of(".py"));
        if (files.isEmpty()) {
            livePythonFiles.clear();
            livePythonComponents.clear();
            projectStatuses.put("python", new CodeProjectStatus(
                    "python", "python", "python3", "IDLE", pythonRev.incrementAndGet(),
                    Instant.now().toString(), List.of(), List.of(), null));
            return;
        }

        List<CodeDiagnostic> diags = new ArrayList<>();
        String pyExe = LocalWorkerManager.findPythonExecutable();
        Map<String, String> nextFiles = new LinkedHashMap<>();
        Map<String, CodeComponentDescriptor> nextComps = new LinkedHashMap<>();

        for (Path file : files) {
            String relFromCode = root.relativize(file).toString().replace('\\', '/');
            String relFromPy = pyDir.relativize(file).toString().replace('\\', '/');
            try {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                nextFiles.put(relFromPy, content);
                if (pyExe != null) {
                    runPythonSyntaxCheck(pyExe, file, relFromCode, diags);
                }
                if (!isPythonTestFile(relFromPy)) {
                    indexPythonComponents(content, relFromCode, nextComps);
                }
            } catch (IOException e) {
                diags.add(new CodeDiagnostic("python", relFromCode, 1, 1, "error", e.getMessage()));
            }
        }

        long rev = pythonRev.incrementAndGet();
        boolean hasErrors = diags.stream().anyMatch(d -> "error".equals(d.severity()));
        if (!hasErrors) {
            livePythonFiles.clear();
            livePythonFiles.putAll(nextFiles);
            livePythonComponents.clear();
            livePythonComponents.putAll(nextComps);
        }
        List<String> pluginNames = livePythonComponents.keySet().stream().sorted(String::compareToIgnoreCase).toList();
        projectStatuses.put("python", new CodeProjectStatus(
                "python", "python", pyExe != null ? "python3" : "index-only",
                hasErrors ? "ERROR" : "OK", rev,
                Instant.now().toString(), pluginNames, diags, null));
        publishEvent(hasErrors ? "CODE_BUILD_ERROR" : "CODE_RELOADED", "python");
        if (!hasErrors) {
            notifyCodeReloaded("python");
        }
    }

    private void buildJsInternal() {
        Path root = activeCodeDir;
        if (root == null) {
            return;
        }
        Path jsDir = root.resolve("js");
        List<Path> files = collectScriptFiles(jsDir, Set.of(".js", ".cjs"));
        if (files.isEmpty()) {
            liveJsFiles.clear();
            liveJsComponents.clear();
            projectStatuses.put("js", new CodeProjectStatus(
                    "js", "js", "node", "IDLE", jsRev.incrementAndGet(),
                    Instant.now().toString(), List.of(), List.of(), null));
            return;
        }

        List<CodeDiagnostic> diags = new ArrayList<>();
        String nodeExe = LocalWorkerManager.findNodeExecutable();
        Map<String, String> nextFiles = new LinkedHashMap<>();
        Map<String, CodeComponentDescriptor> nextComps = new LinkedHashMap<>();

        for (Path file : files) {
            String relFromCode = root.relativize(file).toString().replace('\\', '/');
            String relFromJs = jsDir.relativize(file).toString().replace('\\', '/');
            try {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                nextFiles.put(relFromJs, content);
                if (nodeExe != null) {
                    runNodeSyntaxCheck(nodeExe, file, relFromCode, diags);
                }
                if (!isJsTestFile(relFromJs)) {
                    indexJsComponents(content, relFromCode, nextComps);
                }
            } catch (IOException e) {
                diags.add(new CodeDiagnostic("js", relFromCode, 1, 1, "error", e.getMessage()));
            }
        }

        long rev = jsRev.incrementAndGet();
        boolean hasErrors = diags.stream().anyMatch(d -> "error".equals(d.severity()));
        if (!hasErrors) {
            liveJsFiles.clear();
            liveJsFiles.putAll(nextFiles);
            liveJsComponents.clear();
            liveJsComponents.putAll(nextComps);
        }
        List<String> pluginNames = liveJsComponents.keySet().stream().sorted(String::compareToIgnoreCase).toList();
        projectStatuses.put("js", new CodeProjectStatus(
                "js", "js", nodeExe != null ? "node" : "index-only",
                hasErrors ? "ERROR" : "OK", rev,
                Instant.now().toString(), pluginNames, diags, null));
        publishEvent(hasErrors ? "CODE_BUILD_ERROR" : "CODE_RELOADED", "js");
        if (!hasErrors) {
            notifyCodeReloaded("js");
        }
    }

    private void notifyCodeReloaded(String language) {
        var listener = this.onCodeReloadedListener;
        if (listener != null) {
            try {
                listener.accept(language);
            } catch (Exception e) {
                log.debug("Code reload listener error for {}: {}", language, e.getMessage());
            }
        }
    }

    public boolean hasLiveJavaPlugin(String pluginName) {
        if (pluginName == null || pluginName.isBlank()) {
            return false;
        }
        return liveJavaComponents.containsKey(pluginName) || liveJavaPlugins.containsKey(pluginName);
    }

    public Optional<CodeComponentDescriptor> findComponentByPlugin(String pluginName) {
        if (pluginName == null || pluginName.isBlank()) {
            return Optional.empty();
        }
        for (CodeComponentDescriptor c : listComponents()) {
            if (pluginName.equals(c.pluginName()) || pluginName.equalsIgnoreCase(c.pluginName())) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }

    public Optional<CodeComponentDescriptor> findComponentByPath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return Optional.empty();
        }
        String norm = relativePath.replace('\\', '/').trim();
        for (CodeComponentDescriptor c : listComponents()) {
            if (c.relativePath() != null && c.relativePath().replace('\\', '/').equalsIgnoreCase(norm)) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }

    public List<String> listJavaSourcePackagePrefixes() {
        Path root = activeCodeDir;
        if (root == null) {
            return List.of("org.reldb.datasheet.workspace");
        }
        Set<String> prefixes = new LinkedHashSet<>();
        prefixes.add("org.reldb.datasheet.workspace");
        Path srcRoot = root.resolve("java/src/main/java");
        Pattern pkgPat = Pattern.compile("\\bpackage\\s+([A-Za-z0-9_.]+)\\s*;");
        for (Path src : collectFilesWithExtensions(srcRoot, Set.of(".java"))) {
            try {
                String stripped = stripJavaComments(Files.readString(src, StandardCharsets.UTF_8));
                Matcher m = pkgPat.matcher(stripped);
                if (m.find()) {
                    String pkg = m.group(1);
                    if (!pkg.startsWith("org.reldb.datasheet.workspace")) {
                        prefixes.add(pkg);
                    }
                }
            } catch (IOException ignored) {
            }
        }
        return List.copyOf(prefixes);
    }

    public int syncAfterExternalGitCommit(String relativePath) {
        String norm = normalizeRel(relativePath);
        synchronized (lifecycleLock) {
            if (watcher != null) {
                watcher.suppressPath(norm);
            }
            if (GitEndpointManifestLoader.isManifestPath(norm)) {
                return reloadEndpointsManifest();
            }
            triggerBuildForPaths(Set.of(norm));
            if (watcher != null) {
                watcher.recordSelfWrite(norm);
            }
        }
        publishEvent("CODE_FILE_CHANGED", norm);
        return 0;
    }

    public int reloadEndpointsManifest() {
        return reloadEndpointsManifest(true);
    }

    private void reloadEndpointsManifestInternal() {
        reloadEndpointsManifest(false);
    }

    private int reloadEndpointsManifest(boolean throwOnError) {
        Path root = activeCodeDir;
        EndpointRegistry reg = this.endpointRegistry;
        if (root == null || reg == null) {
            return 0;
        }
        Path epFile = root.resolve("endpoints.json");
        if (!Files.isRegularFile(epFile)) {
            reg.replaceGitManagedForRepo(CODE_ENDPOINT_SOURCE_KEY, null, List.of(), defaultRuntime);
            endpointsDiagnostics = List.of();
            endpointsHealthy = true;
            return 0;
        }
        try {
            String json = Files.readString(epFile, StandardCharsets.UTF_8);
            List<EndpointDefinition> parsed = GitEndpointManifestLoader.parseManifest(json);
            reg.replaceGitManagedForRepo(CODE_ENDPOINT_SOURCE_KEY, "live", parsed, defaultRuntime);
            endpointsDiagnostics = List.of();
            endpointsHealthy = true;
            if (eventBus != null) {
                eventBus.publish("ENDPOINTS_UPDATED", CODE_ENDPOINT_SOURCE_KEY, "endpoints.json");
            }
            return parsed.size();
        } catch (Exception e) {
            endpointsHealthy = false;
            endpointsDiagnostics = List.of(new CodeDiagnostic(
                    "endpoints", "endpoints.json", 1, 1, "error", e.getMessage()));
            publishEvent("CODE_BUILD_ERROR", "endpoints.json");
            if (throwOnError) {
                throw new IllegalArgumentException("Invalid endpoints.json manifest in code workspace: " + e.getMessage(), e);
            }
            return 0;
        }
    }

    private void runPythonSyntaxCheck(String pyExe, Path file, String relFile, List<CodeDiagnostic> diags) {
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    pyExe, "-c", "import ast, sys; ast.parse(open(sys.argv[1], 'rb').read(), sys.argv[1])",
                    file.toString());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                in.transferTo(out);
            }
            if (p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() != 0) {
                String msg = out.toString(StandardCharsets.UTF_8).trim();
                int line = 1;
                Matcher m = PY_SYNTAX_LINE.matcher(msg);
                while (m.find()) {
                    line = Integer.parseInt(m.group(1));
                }
                String[] lines = msg.split("\\R");
                String concise = lines.length > 0 ? lines[lines.length - 1] : msg;
                diags.add(new CodeDiagnostic("python", relFile, Math.max(1, line), 1, "error", concise));
            }
        } catch (Exception e) {
            log.debug("Python syntax check skipped for {}: {}", relFile, e.getMessage());
        }
    }

    private void runNodeSyntaxCheck(String nodeExe, Path file, String relFile, List<CodeDiagnostic> diags) {
        try {
            ProcessBuilder pb = new ProcessBuilder(nodeExe, "--check", file.toString());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                in.transferTo(out);
            }
            if (p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() != 0) {
                String msg = out.toString(StandardCharsets.UTF_8).trim();
                int line = 1;
                Matcher m = JS_SYNTAX_LINE.matcher(msg);
                if (m.find()) {
                    line = Integer.parseInt(m.group(1));
                }
                String[] lines = msg.split("\\R");
                String concise = lines.length > 1 ? lines[lines.length - 1] : msg;
                for (String ln : lines) {
                    if (ln.contains("SyntaxError:") || ln.contains("Error:")) {
                        concise = ln.trim();
                        break;
                    }
                }
                diags.add(new CodeDiagnostic("js", relFile, Math.max(1, line), 1, "error", concise));
            }
        } catch (Exception e) {
            log.debug("Node syntax check skipped for {}: {}", relFile, e.getMessage());
        }
    }

    private void indexPythonComponents(String content, String relPath, Map<String, CodeComponentDescriptor> out) {
        String kind = inferKindFromPath(relPath);
        Matcher clsMatcher = PY_CLASS_DEF.matcher(content);
        List<String> methods = new ArrayList<>();
        Matcher methodMatcher = PY_METHOD_DEF.matcher(content);
        while (methodMatcher.find()) {
            String mn = methodMatcher.group(1);
            if (!mn.startsWith("_")) {
                methods.add(mn);
            }
        }
        Matcher nameMatcher = PY_GET_NAME.matcher(content);
        String explicitName = nameMatcher.find() ? nameMatcher.group(1) : null;
        if (clsMatcher.find()) {
            String clsName = clsMatcher.group(1);
            String pluginName = explicitName != null ? explicitName : clsName;
            out.put(pluginName, new CodeComponentDescriptor(
                    pluginName, kind, "python", "python", relPath, clsName,
                    "", methods, List.of(), true));
        }
    }

    private void indexJsComponents(String content, String relPath, Map<String, CodeComponentDescriptor> out) {
        String kind = inferKindFromPath(relPath);
        Matcher clsMatcher = JS_CLASS_DEF.matcher(content);
        List<String> methods = new ArrayList<>();
        Matcher methodMatcher = JS_METHOD_DEF.matcher(content);
        while (methodMatcher.find()) {
            String mn = methodMatcher.group(1);
            if (!mn.startsWith("_") && !"constructor".equals(mn)) {
                methods.add(mn);
            }
        }
        Matcher nameMatcher = JS_GET_NAME.matcher(content);
        String explicitName = nameMatcher.find() ? nameMatcher.group(1) : null;
        if (clsMatcher.find()) {
            String clsName = clsMatcher.group(1);
            String pluginName = explicitName != null ? explicitName : clsName;
            out.put(pluginName, new CodeComponentDescriptor(
                    pluginName, kind, "js", "js", relPath, clsName,
                    "", methods, List.of(), true));
        }
    }

    // -------------------------------------------------------------------------
    // Live Runtime Lookup & Worker Artifact Payloads
    // -------------------------------------------------------------------------

    public SitePlugin resolveJavaPlugin(String pluginName, String className) {
        if (pluginName != null) {
            SitePlugin direct = liveJavaPlugins.get(pluginName);
            if (direct != null) {
                return direct;
            }
        }
        if (className != null && !className.isBlank()) {
            for (SitePlugin candidate : liveJavaPlugins.values()) {
                if (candidate.getClass().getName().equals(className)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    public Optional<String> resolveRuntimeForPlugin(String pluginName) {
        if (pluginName == null || pluginName.isBlank()) {
            return Optional.empty();
        }
        if (liveJavaComponents.containsKey(pluginName)) {
            return Optional.of(strictContainerMode ? "jvm-container" : "jvm-inprocess");
        }
        if (livePythonComponents.containsKey(pluginName)) {
            return Optional.of("python");
        }
        if (liveJsComponents.containsKey(pluginName)) {
            return Optional.of("js");
        }
        return Optional.empty();
    }

    public List<CodeComponentDescriptor> listLoadedComponents() {
        List<CodeComponentDescriptor> raw = new ArrayList<>(liveJavaComponents.values());
        raw.addAll(livePythonComponents.values());
        raw.addAll(liveJsComponents.values());
        return enrichAndSortComponents(raw);
    }

    public List<CodeComponentDescriptor> listComponents() {
        List<CodeComponentDescriptor> raw = new ArrayList<>(liveJavaComponents.values());
        for (Map.Entry<String, CodeComponentDescriptor> entry : fallbackJavaComponents.entrySet()) {
            if (!liveJavaComponents.containsKey(entry.getKey())) {
                raw.add(entry.getValue());
            }
        }
        raw.addAll(livePythonComponents.values());
        raw.addAll(liveJsComponents.values());
        return enrichAndSortComponents(raw);
    }

    private List<CodeComponentDescriptor> enrichAndSortComponents(List<CodeComponentDescriptor> raw) {
        List<CodeComponentDescriptor> enriched = new ArrayList<>(raw.size());
        for (CodeComponentDescriptor c : raw) {
            String resolvedGroup = resolveComponentGroup(c);
            enriched.add(resolvedGroup == null ? c : c.withGroup(resolvedGroup));
        }
        enriched.sort(Comparator.comparing(CodeComponentDescriptor::pluginName, String.CASE_INSENSITIVE_ORDER));
        return enriched;
    }

    private String resolveComponentGroup(CodeComponentDescriptor c) {
        if (c == null) {
            return null;
        }
        String kind = c.kind() == null ? "" : c.kind().toUpperCase(Locale.ROOT);
        if ("FORM".equals(kind) && formService != null) {
            for (FormDefinition fm : formService.listForms()) {
                FormCodeBehindConfig cb = fm.codeBehind();
                if (cb == null) continue;
                boolean matchPlugin = cb.pluginName() != null && cb.pluginName().equalsIgnoreCase(c.pluginName());
                boolean matchPath = cb.sourcePath() != null && c.relativePath() != null
                        && cb.sourcePath().replace('\\', '/').equals(c.relativePath().replace('\\', '/'));
                if ((matchPlugin || matchPath) && fm.group() != null) {
                    return fm.group();
                }
            }
        }
        if ("REPORT".equals(kind) && reportService != null) {
            for (ReportDefinition rpt : reportService.listReports()) {
                ReportCodeBehindConfig cb = rpt.codeBehind();
                if (cb == null) continue;
                boolean matchPlugin = cb.pluginName() != null && cb.pluginName().equalsIgnoreCase(c.pluginName());
                boolean matchPath = cb.sourcePath() != null && c.relativePath() != null
                        && cb.sourcePath().replace('\\', '/').equals(c.relativePath().replace('\\', '/'));
                if ((matchPlugin || matchPath) && rpt.group() != null) {
                    return rpt.group();
                }
            }
        }
        if ("FORM".equals(kind) || "REPORT".equals(kind)) {
            return GroupPathSupport.extractGroupSubpathFromCodePath(c.relativePath());
        }
        return c.group();
    }

    public List<Map<String, Object>> listDiscoveredFormPlugins() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CodeComponentDescriptor d : listComponents()) {
            if ("FORM".equalsIgnoreCase(d.kind())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pluginName", d.pluginName());
                m.put("runtime", d.runtime());
                m.put("language", d.language());
                m.put("sourcePath", d.relativePath());
                if (d.group() != null) m.put("group", d.group());
                m.put("liveWorkspace", true);
                m.put("description", d.description() == null ? "" : d.description());
                m.put("supportedEvents", d.supportedEvents());
                m.put("handlers", d.handlers());
                out.add(m);
            }
        }
        return out;
    }

    public List<Map<String, Object>> listDiscoveredReportPlugins() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CodeComponentDescriptor d : listComponents()) {
            if ("REPORT".equalsIgnoreCase(d.kind())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pluginName", d.pluginName());
                m.put("runtime", d.runtime());
                m.put("language", d.language());
                m.put("sourcePath", d.relativePath());
                if (d.group() != null) m.put("group", d.group());
                m.put("liveWorkspace", true);
                m.put("description", d.description() == null ? "" : d.description());
                m.put("supportedEvents", d.supportedEvents());
                m.put("handlers", d.handlers());
                out.add(m);
            }
        }
        return out;
    }

    public List<DatasheetTypeDefinition> listDiscoveredTypeDefinitions() {
        List<DatasheetTypeDefinition> out = new ArrayList<>();
        for (SitePlugin p : liveJavaPlugins.values()) {
            if (p instanceof DatasheetTypePlugin tp) {
                try {
                    List<DatasheetTypeDefinition> defs = tp.getTypeDefinitions();
                    if (defs != null) {
                        for (DatasheetTypeDefinition d : defs) {
                            if (d != null) {
                                out.add(new DatasheetTypeDefinition(
                                        d.name(), d.baseType(), d.description(), d.defaultSqlType(),
                                        d.maxLength(), d.defaultValue(), d.pattern(), d.placeholder(),
                                        d.inputHint(), d.align(), false, true, tp.getName(),
                                        "jvm-inprocess", null, null, d.config(), d.shareable(),
                                        d.sourceSiteId(), d.sourceUri()));
                            }
                        }
                    }
                } catch (Exception e) {
                    log.debug("Failed reading types from live plugin '{}': {}", tp.getName(), e.getMessage());
                }
            }
        }
        return out;
    }

    /**
     * Returns the live worker artifact key + relative-path UTF-8/base64 file map for {@code python}, {@code js},
     * or {@code jvm-container}, or empty if no live workspace code exists for that runtime.
     */
    public record LiveWorkerBundle(String artifactKey, String runtimeKind, Map<String, String> filesBase64) {
    }

    public Optional<LiveWorkerBundle> getLiveWorkerBundle(String runtime) {
        String norm = GitArtifactService.normalizeRuntimeKind(runtime);
        if ("python".equals(norm)) {
            if (livePythonFiles.isEmpty()) {
                return Optional.empty();
            }
            Map<String, String> encoded = new LinkedHashMap<>();
            livePythonFiles.forEach((rel, content) -> encoded.put(rel,
                    java.util.Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8))));
            return Optional.of(new LiveWorkerBundle(
                    "workspace:" + activeDatasheetId + ":python:r" + pythonRev.get(), "python", encoded));
        }
        if ("js".equals(norm)) {
            if (liveJsFiles.isEmpty()) {
                return Optional.empty();
            }
            Map<String, String> encoded = new LinkedHashMap<>();
            liveJsFiles.forEach((rel, content) -> encoded.put(rel,
                    java.util.Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8))));
            return Optional.of(new LiveWorkerBundle(
                    "workspace:" + activeDatasheetId + ":js:r" + jsRev.get(), "js", encoded));
        }
        Path jar = this.liveJavaJarPath;
        if (jar != null && Files.isRegularFile(jar)) {
            try {
                Map<String, String> jars = new LinkedHashMap<>();
                String b64 = java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(jar));
                jars.put(jar.getFileName().toString(), b64);
                Path root = activeCodeDir;
                if (root != null) {
                    for (Path dep : collectExtraJavaDependencyJars(root.resolve("java"))) {
                        if (Files.isRegularFile(dep)) {
                            jars.putIfAbsent(dep.getFileName().toString(),
                                    java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(dep)));
                        }
                    }
                }
                return Optional.of(new LiveWorkerBundle(
                        "workspace:" + activeDatasheetId + ":jvm:r" + javaRev.get(),
                        "jvm",
                        jars));
            } catch (IOException ignored) {
            }
        }
        return Optional.empty();
    }

    // -------------------------------------------------------------------------
    // Summary, File CRUD, Git & Scaffolding
    // -------------------------------------------------------------------------

    public Map<String, Object> getWorkspaceSummary(boolean includePaths) {
        List<CodeProjectStatus> projects = new ArrayList<>();
        for (String lang : List.of("java", "python", "js")) {
            CodeProjectStatus st = projectStatuses.get(lang);
            if (st != null) {
                projects.add(st);
            }
        }
        List<CodeDiagnostic> allDiags = new ArrayList<>();
        for (CodeProjectStatus st : projects) {
            allDiags.addAll(st.diagnostics());
        }
        allDiags.addAll(endpointsDiagnostics);
        long errorCount = allDiags.stream().filter(d -> "error".equals(d.severity())).count();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasheetId", activeDatasheetId);
        out.put("status", errorCount > 0 ? "ERROR" : "OK");
        out.put("errorCount", errorCount);
        out.put("projects", projects);
        out.put("diagnostics", allDiags);
        List<CodeComponentDescriptor> comps = listComponents();
        out.put("components", comps);
        out.put("componentCount", comps.size());
        out.put("endpointsHealthy", endpointsHealthy);
        out.put("detectedIdes", ideLauncher.detectAvailableIdes());
        out.put("sdkVersion", SdkVersion.versionString());
        if (includePaths && activeCodeDir != null) {
            out.put("codeDir", activeCodeDir.toString());
            if (activeCustomCodeDir != null) {
                out.put("customCodeDir", activeCustomCodeDir);
            }
        }
        return out;
    }

    public List<Map<String, Object>> listFiles() throws IOException {
        Path root = requireActiveCodeDir();
        List<Path> collected = new ArrayList<>();
        collectWorkspaceFiles(root, root, collected);
        collected.sort(Comparator.naturalOrder());
        List<Map<String, Object>> files = new ArrayList<>(collected.size());
        for (Path p : collected) {
            try {
                String rel = root.relativize(p).toString().replace('\\', '/');
                long size = Files.size(p);
                long mtime = Files.getLastModifiedTime(p).toMillis();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("path", rel);
                row.put("language", detectLanguageFromPath(rel));
                row.put("sizeBytes", size);
                row.put("mtimeMs", mtime);
                row.put("generated", rel.endsWith("/WorkspaceSchema.java"));
                files.add(row);
            } catch (NoSuchFileException ignored) {
                // Skip transiently deleted files during concurrent edits or builds
            }
        }
        return files;
    }

    private static void collectWorkspaceFiles(Path root, Path dir, List<Path> out) {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path entry : stream) {
                if (Files.isSymbolicLink(entry) || isExcludedTreePath(root, entry)) {
                    continue;
                }
                if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    collectWorkspaceFiles(root, entry, out);
                } else if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    out.add(entry);
                }
            }
        } catch (IOException ignored) {
            // Skip transiently deleted or inaccessible directories during concurrent edits or builds
        }
    }

    public Map<String, Object> searchFiles(
            String query,
            boolean caseSensitive,
            boolean regex,
            String languageFilter,
            int maxMatches) throws IOException {
        String q = query == null ? "" : query;
        String langFilter = (languageFilter == null || languageFilter.isBlank())
                ? "all"
                : languageFilter.trim().toLowerCase(Locale.ROOT);
        int limit = Math.min(500, maxMatches <= 0 ? 200 : maxMatches);
        int perFileLimit = 50;

        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("query", q);
        empty.put("caseSensitive", caseSensitive);
        empty.put("regex", regex);
        empty.put("lang", langFilter);
        empty.put("totalMatches", 0);
        empty.put("fileCount", 0);
        empty.put("truncated", false);
        empty.put("matches", List.of());
        if (q.isEmpty()) {
            return empty;
        }

        int flags = caseSensitive ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        Pattern pattern;
        try {
            pattern = Pattern.compile(regex ? q : Pattern.quote(q), flags);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("Invalid regular expression: " + e.getDescription());
        }

        Path root = requireActiveCodeDir();
        List<Map<String, Object>> matches = new ArrayList<>();
        Set<String> matchedFiles = new LinkedHashSet<>();
        boolean truncated = false;

        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> sorted = walk
                    .filter(p -> !p.equals(root))
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(Files::isRegularFile)
                    .filter(p -> !isExcludedTreePath(root, p))
                    .sorted()
                    .toList();

            outer:
            for (Path p : sorted) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (!matchesLanguageFilter(rel, langFilter)) {
                    continue;
                }
                if (Files.size(p) > MAX_EDIT_FILE_BYTES) {
                    continue;
                }
                byte[] bytes = Files.readAllBytes(p);
                if (containsNulByte(bytes)) {
                    continue;
                }
                String content;
                try {
                    content = StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
                } catch (CharacterCodingException ignored) {
                    continue;
                }

                String lang = detectLanguageFromPath(rel);
                String[] lines = content.split("\\R", -1);
                int fileHits = 0;

                for (int i = 0; i < lines.length; i++) {
                    String lineText = lines[i];
                    Matcher m = pattern.matcher(lineText);
                    int searchFrom = 0;
                    while (searchFrom <= lineText.length() && m.find(searchFrom)) {
                        int start = m.start();
                        int end = m.end();
                        if (matches.size() >= limit) {
                            truncated = true;
                            break outer;
                        }
                        if (fileHits >= perFileLimit) {
                            truncated = true;
                            break;
                        }

                        int rawLen = lineText.length();
                        int sliceStart = 0;
                        int sliceEnd = rawLen;
                        if (rawLen > 140) {
                            sliceStart = Math.max(0, start - 36);
                            int desiredEnd = Math.max(end + 64, sliceStart + 140);
                            sliceEnd = Math.min(rawLen, desiredEnd);
                            if (sliceEnd - sliceStart < 140 && sliceStart > 0) {
                                sliceStart = Math.max(0, sliceEnd - 140);
                            }
                        }
                        String snippet = lineText.substring(sliceStart, sliceEnd);
                        int relStart = start - sliceStart;
                        int relEnd = Math.clamp(end - sliceStart, relStart, snippet.length());
                        if (sliceStart == 0) {
                            int trimmedLead = 0;
                            while (trimmedLead < relStart && trimmedLead < snippet.length()
                                    && Character.isWhitespace(snippet.charAt(trimmedLead))) {
                                trimmedLead++;
                            }
                            if (trimmedLead > 0) {
                                snippet = snippet.substring(trimmedLead);
                                relStart -= trimmedLead;
                                relEnd -= trimmedLead;
                            }
                        }
                        String prefix = sliceStart > 0 ? "…" : "";
                        String suffix = sliceEnd < rawLen ? "…" : "";
                        String preview = prefix + snippet + suffix;
                        int previewMatchStart = relStart + prefix.length();
                        int previewMatchEnd = relEnd + prefix.length();

                        Map<String, Object> hit = new LinkedHashMap<>();
                        hit.put("path", rel);
                        hit.put("language", lang);
                        hit.put("line", i + 1);
                        hit.put("column", start + 1);
                        hit.put("matchLength", Math.max(1, end - start));
                        hit.put("preview", preview);
                        hit.put("previewMatchStart", previewMatchStart);
                        hit.put("previewMatchEnd", previewMatchEnd);
                        matches.add(hit);
                        matchedFiles.add(rel);
                        fileHits++;

                        if (end == start) {
                            searchFrom = end + 1;
                        } else {
                            searchFrom = end;
                        }
                    }
                    if (fileHits >= perFileLimit) {
                        break;
                    }
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", q);
        out.put("caseSensitive", caseSensitive);
        out.put("regex", regex);
        out.put("lang", langFilter);
        out.put("totalMatches", matches.size());
        out.put("fileCount", matchedFiles.size());
        out.put("truncated", truncated);
        out.put("matches", matches);
        return out;
    }

    private static boolean matchesLanguageFilter(String relPath, String langFilter) {
        if (langFilter == null || langFilter.isBlank() || "all".equals(langFilter)) {
            return true;
        }
        String lower = relPath.toLowerCase(Locale.ROOT);
        return switch (langFilter) {
            case "java", "jvm" -> lower.startsWith("java/") || lower.endsWith(".java");
            case "python", "py" -> lower.startsWith("python/") || lower.endsWith(".py");
            case "js", "javascript", "node" -> lower.startsWith("js/")
                    || lower.endsWith(".js") || lower.endsWith(".cjs") || lower.endsWith(".mjs");
            default -> true;
        };
    }

    private static boolean containsNulByte(byte[] bytes) {
        for (byte b : bytes) {
            if (b == 0) {
                return true;
            }
        }
        return false;
    }

    public Map<String, Object> readFile(String relativePath) throws IOException {
        Path root = requireActiveCodeDir();
        Path target = resolveSafeUserPath(root, relativePath);
        if (!Files.isRegularFile(target)) {
            throw new IllegalArgumentException("Code file not found: " + relativePath);
        }
        long size = Files.size(target);
        if (size > MAX_EDIT_FILE_BYTES) {
            throw new IllegalArgumentException("File too large for editor (" + size + " bytes): " + relativePath);
        }
        String normRel = root.relativize(target).toString().replace('\\', '/');
        String content = Files.readString(target, StandardCharsets.UTF_8);
        String sha = sha256Hex(content);
        List<CodeDiagnostic> fileDiags = collectDiagnosticsForFile(normRel);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", normRel);
        out.put("content", content);
        out.put("sha256", sha);
        out.put("language", detectLanguageFromPath(normRel));
        out.put("sizeBytes", size);
        out.put("mtimeMs", Files.getLastModifiedTime(target).toMillis());
        out.put("diagnostics", fileDiags);
        out.put("readOnly", normRel.endsWith("/WorkspaceSchema.java"));
        return out;
    }

    public Map<String, Object> writeFile(
            String relativePath,
            String content,
            String expectedSha256,
            boolean autoBuild) throws IOException {
        return writeFileWithPrecondition(relativePath, content, expectedSha256, null, autoBuild);
    }

    public Map<String, Object> writeFileWithPrecondition(
            String relativePath,
            String content,
            String expectedSha256,
            java.util.Collection<String> ifMatchHeaders,
            boolean autoBuild) throws IOException {
        Path root = requireActiveCodeDir();
        String normRel = normalizeRel(relativePath);
        Path target = resolveSafeUserPath(root, normRel);
        String nextContent = content == null ? "" : content;

        synchronized (lifecycleLock) {
            if (HttpEtagSupport.hasIfMatch(ifMatchHeaders)) {
                if (!Files.isRegularFile(target)) {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("conflict", true);
                    details.put("path", normRel);
                    details.put("diskSha256", null);
                    details.put("diskContent", null);
                    throw new PreconditionFailedException(
                            412,
                            null,
                            "Precondition failed (If-Match): file does not exist: " + normRel,
                            details);
                }
                String diskContent = Files.readString(target, StandardCharsets.UTF_8);
                String diskSha = sha256Hex(diskContent);
                String diskEtag = HttpEtagSupport.strongEtagForSha256(diskSha);
                if (!HttpEtagSupport.matchesIfMatch(ifMatchHeaders, diskEtag)) {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("conflict", true);
                    details.put("path", normRel);
                    details.put("diskSha256", diskSha);
                    details.put("diskContent", diskContent);
                    throw new PreconditionFailedException(
                            412,
                            diskEtag,
                            "Precondition failed (If-Match mismatch) for code file: " + normRel,
                            details);
                }
            } else if (Files.isRegularFile(target) && expectedSha256 != null && !expectedSha256.isBlank()) {
                String diskContent = Files.readString(target, StandardCharsets.UTF_8);
                String diskSha = sha256Hex(diskContent);
                if (!diskSha.equalsIgnoreCase(expectedSha256.trim())) {
                    throw new CodeConflictException(normRel, diskSha, diskContent);
                }
            }
            if (watcher != null) {
                watcher.suppressPath(normRel);
            }
            FileTreeSupport.writeStringAtomically(target, nextContent);
            if (watcher != null) {
                watcher.recordSelfWrite(normRel);
            }
            if (autoBuild) {
                triggerBuildForPaths(Set.of(normRel));
            }
        }
        publishEvent("CODE_FILE_CHANGED", normRel);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", normRel);
        out.put("sha256", sha256Hex(nextContent));
        out.put("language", detectLanguageFromPath(normRel));
        out.put("workspace", getWorkspaceSummary(false));
        return out;
    }

    public Map<String, Object> deleteFile(String relativePath) throws IOException {
        return deleteFileWithPrecondition(relativePath, null);
    }

    public Map<String, Object> deleteFileWithPrecondition(
            String relativePath,
            java.util.Collection<String> ifMatchHeaders) throws IOException {
        Path root = requireActiveCodeDir();
        String normRel = normalizeRel(relativePath);
        Path target = resolveSafeUserPath(root, normRel);
        synchronized (lifecycleLock) {
            if (HttpEtagSupport.hasIfMatch(ifMatchHeaders)) {
                if (!Files.isRegularFile(target)) {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("conflict", true);
                    details.put("path", normRel);
                    details.put("diskSha256", null);
                    details.put("diskContent", null);
                    throw new PreconditionFailedException(
                            412,
                            null,
                            "Precondition failed (If-Match): file does not exist: " + normRel,
                            details);
                }
                String diskContent = Files.readString(target, StandardCharsets.UTF_8);
                String diskSha = sha256Hex(diskContent);
                String diskEtag = HttpEtagSupport.strongEtagForSha256(diskSha);
                if (!HttpEtagSupport.matchesIfMatch(ifMatchHeaders, diskEtag)) {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("conflict", true);
                    details.put("path", normRel);
                    details.put("diskSha256", diskSha);
                    details.put("diskContent", diskContent);
                    throw new PreconditionFailedException(
                            412,
                            diskEtag,
                            "Precondition failed (If-Match mismatch) for code file: " + normRel,
                            details);
                }
            }
            if (!Files.isRegularFile(target)) {
                throw new IllegalArgumentException("Code file not found: " + normRel);
            }
            if (watcher != null) {
                watcher.suppressPath(normRel);
            }
            Files.deleteIfExists(target);
            triggerBuildForPaths(Set.of(normRel));
        }
        publishEvent("CODE_FILE_CHANGED", normRel);
        return Map.of("status", "deleted", "path", normRel, "workspace", getWorkspaceSummary(false));
    }

    public Map<String, Object> scaffoldComponent(
            String kind,
            String language,
            String requestedPluginName,
            Map<String, Object> target,
            String requestedFilePath,
            boolean withTest,
            boolean bind) throws IOException {
        Path root = requireActiveCodeDir();
        String normKind = (kind == null || kind.isBlank()) ? "HOOK" : kind.trim().toUpperCase(Locale.ROOT);
        String lang = normalizeScaffoldLanguage(language);
        Map<String, Object> safeTarget = target == null ? Map.of() : target;

        String rawName = (requestedPluginName != null && !requestedPluginName.isBlank())
                ? requestedPluginName.trim()
                : defaultPluginName(normKind, safeTarget);
        String pluginName = sanitizeJavaIdent(rawName);
        String kindFolder = folderForKind(normKind);

        String resolvedGroup = resolveScaffoldGroup(normKind, safeTarget);
        boolean packagedKind = "FORM".equals(normKind) || "REPORT".equals(normKind);
        String subFolder = packagedKind ? GroupPathSupport.toFolderSubpath(resolvedGroup) : "";
        String subPkg = packagedKind ? GroupPathSupport.toJavaPackageSuffix(resolvedGroup) : "";
        String dirPrefix = subFolder.isEmpty() ? "" : subFolder + "/";
        String pkgSuffix = subPkg.isEmpty() ? "" : "." + subPkg;

        String filePath;
        if (requestedFilePath != null && !requestedFilePath.isBlank()) {
            filePath = normalizeRel(requestedFilePath);
        } else {
            filePath = switch (lang) {
                case "python" -> "python/" + kindFolder + "/" + dirPrefix + toSnakeCase(pluginName) + ".py";
                case "js" -> "js/" + kindFolder + "/" + dirPrefix + toKebabCase(pluginName) + ".js";
                default -> "java/src/main/java/org/reldb/datasheet/workspace/" + kindFolder + "/" + dirPrefix + pluginName + ".java";
            };
        }

        String code = generateScaffoldCode(normKind, lang, pluginName, safeTarget, pkgSuffix);
        String testPath = null;
        String testCode = null;
        if (withTest) {
            testPath = switch (lang) {
                case "python" -> "python/tests/test_" + toSnakeCase(pluginName) + ".py";
                case "js" -> "js/tests/" + toKebabCase(pluginName) + ".test.js";
                default -> "java/src/test/java/org/reldb/datasheet/workspace/" + kindFolder + "/" + dirPrefix + pluginName + "Test.java";
            };
            testCode = generateScaffoldTest(normKind, lang, pluginName, dirPrefix, pkgSuffix);
        }

        synchronized (lifecycleLock) {
            Path dest = resolveSafeUserPath(root, filePath);
            if (watcher != null) {
                watcher.suppressPath(filePath);
            }
            FileTreeSupport.writeStringAtomically(dest, code);
            if (testPath != null) {
                Path testDest = resolveSafeUserPath(root, testPath);
                if (!Files.exists(testDest)) {
                    if (watcher != null) {
                        watcher.suppressPath(testPath);
                    }
                    FileTreeSupport.writeStringAtomically(testDest, testCode);
                }
            }
            triggerBuildForPaths(Set.of(filePath));
        }

        String runtime = switch (lang) {
            case "python" -> "python";
            case "js" -> "js";
            default -> strictContainerMode ? "jvm-container" : "jvm-inprocess";
        };

        boolean bound = false;
        if (bind) {
            bound = bindScaffoldedComponent(normKind, pluginName, runtime, filePath, safeTarget);
        }

        CodeProjectStatus st = projectStatuses.get("java".equals(lang) ? "java" : lang);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", normKind);
        out.put("language", lang);
        out.put("runtime", runtime);
        out.put("pluginName", pluginName);
        out.put("filePath", filePath);
        out.put("code", code);
        if (testPath != null) {
            out.put("testPath", testPath);
        }
        out.put("workspaceLive", true);
        out.put("bound", bound);
        out.put("buildStatus", st != null ? st.status() : "OK");
        out.put("diagnostics", st != null ? st.diagnostics() : List.of());
        if (safeTarget.get("formId") != null) {
            out.put("formId", String.valueOf(safeTarget.get("formId")));
        }
        if (safeTarget.get("reportId") != null) {
            out.put("reportId", String.valueOf(safeTarget.get("reportId")));
        }
        if (resolvedGroup != null) {
            out.put("group", resolvedGroup);
        }
        publishEvent("CODE_FILE_CHANGED", filePath);
        return out;
    }

    private String resolveScaffoldGroup(String normKind, Map<String, Object> target) {
        Object rawGroup = target.get("group");
        if (rawGroup != null && !String.valueOf(rawGroup).isBlank()) {
            return GroupPathSupport.normalizeGroup(String.valueOf(rawGroup));
        }
        if ("FORM".equals(normKind) && formService != null && target.get("formId") != null) {
            return formService.findForm(String.valueOf(target.get("formId")).trim())
                    .map(FormDefinition::group)
                    .orElse(null);
        }
        if ("REPORT".equals(normKind) && reportService != null && target.get("reportId") != null) {
            return reportService.findReport(String.valueOf(target.get("reportId")).trim())
                    .map(ReportDefinition::group)
                    .orElse(null);
        }
        return null;
    }

    /**
     * Automatically moves and repackages a live {@code code/} Form or Report code-behind file
     * (and its matching test file, plus imports across workspace source/test files) when its group changes.
     */
    public Optional<String> repackageComponentForGroup(
            String kind,
            String pluginName,
            String currentSourcePath,
            String targetGroup) {
        Path root = activeCodeDir;
        if (root == null || pluginName == null || pluginName.isBlank()) {
            return Optional.empty();
        }
        String normKind = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        if (!"FORM".equals(normKind) && !"REPORT".equals(normKind)) {
            return Optional.empty();
        }
        String kindFolder = folderForKind(normKind);
        String javaRootPrefix = "java/src/main/java/org/reldb/datasheet/workspace/" + kindFolder + "/";
        String javaTestPrefix = "java/src/test/java/org/reldb/datasheet/workspace/" + kindFolder + "/";
        String pyRootPrefix = "python/" + kindFolder + "/";
        String jsRootPrefix = "js/" + kindFolder + "/";
        String baseJavaPkg = "org.reldb.datasheet.workspace." + kindFolder;

        String subFolder = GroupPathSupport.toFolderSubpath(targetGroup);
        String dirPrefix = subFolder.isEmpty() ? "" : subFolder + "/";
        String pkgSuffix = GroupPathSupport.toJavaPackageSuffix(targetGroup);
        String newJavaPkg = baseJavaPkg + (pkgSuffix.isEmpty() ? "" : "." + pkgSuffix);

        String targetRelPath;
        synchronized (lifecycleLock) {
            String oldRelPath = locateRepackageSourcePath(
                    root, pluginName.trim(), currentSourcePath, javaRootPrefix, pyRootPrefix, jsRootPrefix);
            if (oldRelPath == null) {
                return Optional.empty();
            }
            String langPrefix;
            String lang;
            if (oldRelPath.startsWith(javaRootPrefix)) {
                langPrefix = javaRootPrefix;
                lang = "java";
            } else if (oldRelPath.startsWith(pyRootPrefix)) {
                langPrefix = pyRootPrefix;
                lang = "python";
            } else if (oldRelPath.startsWith(jsRootPrefix)) {
                langPrefix = jsRootPrefix;
                lang = "js";
            } else {
                return Optional.empty();
            }

            Path oldPath = resolveSafeUserPath(root, oldRelPath);
            String fileName = oldPath.getFileName().toString();
            targetRelPath = langPrefix + dirPrefix + fileName;
            if (targetRelPath.equals(oldRelPath)) {
                return Optional.of(targetRelPath);
            }
            Path newPath = resolveSafeUserPath(root, targetRelPath);
            if (Files.exists(newPath)) {
                throw new IllegalStateException("Cannot repackage '" + pluginName + "' to '"
                        + targetRelPath + "': target file already exists");
            }

            Set<String> suppressed = new LinkedHashSet<>();
            suppressed.add(oldRelPath);
            suppressed.add(targetRelPath);

            try {
                String content = Files.readString(oldPath, StandardCharsets.UTF_8);
                if ("java".equals(lang)) {
                    String oldRemainder = oldRelPath.substring(javaRootPrefix.length());
                    int lastSlash = oldRemainder.lastIndexOf('/');
                    String oldDirRel = lastSlash > 0 ? oldRemainder.substring(0, lastSlash) : "";
                    String oldPkg = baseJavaPkg + (oldDirRel.isEmpty() ? "" : "." + oldDirRel.replace('/', '.'));
                    String stem = fileName.endsWith(".java")
                            ? fileName.substring(0, fileName.length() - ".java".length())
                            : fileName;
                    String rewritten = rewriteJavaPackage(content, newJavaPkg);
                    suppressAndWrite(suppressed, newPath, targetRelPath, rewritten);
                    suppressAndDelete(suppressed, oldPath, oldRelPath);
                    pruneEmptyParentsUpTo(oldPath.getParent(), resolveSafeUserPath(root, stripTrailingSlash(javaRootPrefix)));

                    // Move matching unit test if present
                    String oldTestRel = javaTestPrefix + (oldDirRel.isEmpty() ? "" : oldDirRel + "/") + stem + "Test.java";
                    Path oldTestPath = resolveSafeUserPath(root, oldTestRel);
                    if (Files.isRegularFile(oldTestPath)) {
                        String newTestRel = javaTestPrefix + dirPrefix + stem + "Test.java";
                        Path newTestPath = resolveSafeUserPath(root, newTestRel);
                        if (!newTestRel.equals(oldTestRel) && !Files.exists(newTestPath)) {
                            String testSrc = Files.readString(oldTestPath, StandardCharsets.UTF_8);
                            testSrc = rewriteJavaPackage(testSrc, newJavaPkg);
                            testSrc = rewriteJavaImports(testSrc, oldPkg, newPkgName(newJavaPkg), stem);
                            suppressAndWrite(suppressed, newTestPath, newTestRel, testSrc);
                            suppressAndDelete(suppressed, oldTestPath, oldTestRel);
                            pruneEmptyParentsUpTo(oldTestPath.getParent(), resolveSafeUserPath(root, stripTrailingSlash(javaTestPrefix)));
                        }
                    }

                    // Rewrite exact imports in other Java source/test files
                    rewriteImportsInJavaTree(root, root.resolve("java/src/main/java"), oldPkg, newJavaPkg, stem, suppressed);
                    rewriteImportsInJavaTree(root, root.resolve("java/src/test/java"), oldPkg, newJavaPkg, stem, suppressed);
                } else if ("python".equals(lang)) {
                    String oldMod = oldRelPath.substring("python/".length());
                    if (oldMod.endsWith(".py")) oldMod = oldMod.substring(0, oldMod.length() - 3);
                    oldMod = oldMod.replace('/', '.');
                    String newMod = targetRelPath.substring("python/".length());
                    if (newMod.endsWith(".py")) newMod = newMod.substring(0, newMod.length() - 3);
                    newMod = newMod.replace('/', '.');

                    suppressAndWrite(suppressed, newPath, targetRelPath, content);
                    suppressAndDelete(suppressed, oldPath, oldRelPath);
                    pruneEmptyParentsUpTo(oldPath.getParent(), resolveSafeUserPath(root, stripTrailingSlash(pyRootPrefix)));
                    rewritePythonImportsInTree(root, root.resolve("python"), oldMod, newMod, suppressed);
                } else {
                    String oldFromJs = oldRelPath.substring("js/".length());
                    String newFromJs = targetRelPath.substring("js/".length());
                    suppressAndWrite(suppressed, newPath, targetRelPath, content);
                    suppressAndDelete(suppressed, oldPath, oldRelPath);
                    pruneEmptyParentsUpTo(oldPath.getParent(), resolveSafeUserPath(root, stripTrailingSlash(jsRootPrefix)));
                    rewriteJsRequiresInTests(root, root.resolve("js/tests"), oldFromJs, newFromJs, suppressed);
                }

                triggerBuildForPaths(Set.of(targetRelPath));
            } catch (IOException e) {
                throw new IllegalStateException("Failed repackaging '" + pluginName + "' from '"
                        + oldRelPath + "' to '" + targetRelPath + "': " + e.getMessage(), e);
            }
        }

        publishEvent("CODE_FILE_CHANGED", targetRelPath);
        log.info("Repackaged {} plugin '{}' for group '{}' -> {}", normKind, pluginName, targetGroup, targetRelPath);
        return Optional.of(targetRelPath);
    }

    private String locateRepackageSourcePath(
            Path root,
            String pluginName,
            String currentSourcePath,
            String javaRootPrefix,
            String pyRootPrefix,
            String jsRootPrefix) {
        if (currentSourcePath != null && !currentSourcePath.isBlank()) {
            String norm = normalizeRel(currentSourcePath);
            if (isUnderAnyPrefix(norm, javaRootPrefix, pyRootPrefix, jsRootPrefix)) {
                Path candidate = resolveSafeUserPath(root, norm);
                if (Files.isRegularFile(candidate)) {
                    return norm;
                }
            }
        }
        for (Map<String, CodeComponentDescriptor> map : List.of(liveJavaComponents, livePythonComponents, liveJsComponents)) {
            for (CodeComponentDescriptor desc : map.values()) {
                if (pluginName.equalsIgnoreCase(desc.pluginName()) && desc.relativePath() != null) {
                    String norm = normalizeRel(desc.relativePath());
                    if (isUnderAnyPrefix(norm, javaRootPrefix, pyRootPrefix, jsRootPrefix)) {
                        Path candidate = resolveSafeUserPath(root, norm);
                        if (Files.isRegularFile(candidate)) {
                            return norm;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static boolean isUnderAnyPrefix(String rel, String p1, String p2, String p3) {
        return rel.startsWith(p1) || rel.startsWith(p2) || rel.startsWith(p3);
    }

    private void suppressAndWrite(Set<String> suppressed, Path dest, String relPath, String content) throws IOException {
        if (watcher != null && suppressed.add(relPath)) {
            watcher.suppressPath(relPath);
        } else if (watcher != null) {
            watcher.suppressPath(relPath);
        }
        FileTreeSupport.writeStringAtomically(dest, content);
        if (watcher != null) {
            watcher.recordSelfWrite(relPath);
        }
    }

    private void suppressAndDelete(Set<String> suppressed, Path target, String relPath) throws IOException {
        if (watcher != null) {
            suppressed.add(relPath);
            watcher.suppressPath(relPath);
        }
        Files.deleteIfExists(target);
    }

    private static String newPkgName(String pkg) {
        return pkg;
    }

    private static String rewriteJavaPackage(String src, String newPackage) {
        Pattern pat = Pattern.compile("(?m)^(\\s*package\\s+)([A-Za-z0-9_.]+)(\\s*;)");
        Matcher m = pat.matcher(src);
        if (m.find()) {
            return m.replaceFirst(Matcher.quoteReplacement(m.group(1) + newPackage + m.group(3)));
        }
        return "package " + newPackage + ";\n\n" + src;
    }

    private static String rewriteJavaImports(String src, String oldPkg, String newPkg, String classStem) {
        String oldFqcn = oldPkg + "." + classStem;
        String newFqcn = newPkg + "." + classStem;
        String out = src.replaceAll(
                "(?m)^(\\s*import\\s+)" + Pattern.quote(oldFqcn) + "(\\s*;)",
                "$1" + Matcher.quoteReplacement(newFqcn) + "$2");
        out = out.replaceAll(
                "(?m)^(\\s*import\\s+static\\s+)" + Pattern.quote(oldFqcn) + "\\.",
                "$1" + Matcher.quoteReplacement(newFqcn) + ".");
        return out;
    }

    private void rewriteImportsInJavaTree(
            Path codeRoot,
            Path dir,
            String oldPkg,
            String newPkg,
            String classStem,
            Set<String> suppressed) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .toList();
            for (Path file : files) {
                String orig = Files.readString(file, StandardCharsets.UTF_8);
                String updated = rewriteJavaImports(orig, oldPkg, newPkg, classStem);
                if (!updated.equals(orig)) {
                    String rel = normalizeRel(codeRoot.relativize(file).toString());
                    suppressAndWrite(suppressed, file, rel, updated);
                }
            }
        }
    }

    private void rewritePythonImportsInTree(
            Path codeRoot,
            Path pyDir,
            String oldMod,
            String newMod,
            Set<String> suppressed) throws IOException {
        if (!Files.isDirectory(pyDir)) {
            return;
        }
        Pattern fromPat = Pattern.compile("(?m)^(\\s*from\\s+)" + Pattern.quote(oldMod) + "(\\s+import\\b)");
        Pattern impPat = Pattern.compile("(?m)^(\\s*import\\s+)" + Pattern.quote(oldMod) + "(\\b)");
        try (Stream<Path> walk = Files.walk(pyDir)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".py"))
                    .toList();
            for (Path file : files) {
                String orig = Files.readString(file, StandardCharsets.UTF_8);
                String updated = fromPat.matcher(orig).replaceAll("$1" + Matcher.quoteReplacement(newMod) + "$2");
                updated = impPat.matcher(updated).replaceAll("$1" + Matcher.quoteReplacement(newMod) + "$2");
                if (!updated.equals(orig)) {
                    String rel = normalizeRel(codeRoot.relativize(file).toString());
                    suppressAndWrite(suppressed, file, rel, updated);
                }
            }
        }
    }

    private void rewriteJsRequiresInTests(
            Path codeRoot,
            Path testsDir,
            String oldFromJs,
            String newFromJs,
            Set<String> suppressed) throws IOException {
        if (!Files.isDirectory(testsDir)) {
            return;
        }
        String oldNoExt = oldFromJs.endsWith(".js") ? oldFromJs.substring(0, oldFromJs.length() - 3) : oldFromJs;
        String newNoExt = newFromJs.endsWith(".js") ? newFromJs.substring(0, newFromJs.length() - 3) : newFromJs;
        String oldWithExt = "../" + oldFromJs;
        String newWithExt = "../" + newFromJs;
        String oldNoExtRel = "../" + oldNoExt;
        String newNoExtRel = "../" + newNoExt;

        try (Stream<Path> walk = Files.walk(testsDir)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".js") || p.toString().endsWith(".cjs"))
                    .toList();
            for (Path file : files) {
                String orig = Files.readString(file, StandardCharsets.UTF_8);
                String updated = orig
                        .replace("\"" + oldWithExt + "\"", "\"" + newWithExt + "\"")
                        .replace("'" + oldWithExt + "'", "'" + newWithExt + "'")
                        .replace("\"" + oldNoExtRel + "\"", "\"" + newNoExtRel + "\"")
                        .replace("'" + oldNoExtRel + "'", "'" + newNoExtRel + "'");
                if (!updated.equals(orig)) {
                    String rel = normalizeRel(codeRoot.relativize(file).toString());
                    suppressAndWrite(suppressed, file, rel, updated);
                }
            }
        }
    }

    private static String stripTrailingSlash(String path) {
        if (path == null) return "";
        String p = path;
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private static void pruneEmptyParentsUpTo(Path startDir, Path stopRoot) {
        if (startDir == null || stopRoot == null) {
            return;
        }
        Path normStop = stopRoot.toAbsolutePath().normalize();
        Path cur = startDir.toAbsolutePath().normalize();
        while (cur != null && cur.startsWith(normStop) && !cur.equals(normStop)) {
            try (Stream<Path> entries = Files.list(cur)) {
                if (entries.findAny().isPresent()) {
                    break;
                }
            } catch (IOException ignored) {
                break;
            }
            try {
                Files.deleteIfExists(cur);
            } catch (IOException ignored) {
                break;
            }
            cur = cur.getParent();
        }
    }

    private boolean bindScaffoldedComponent(
            String kind,
            String pluginName,
            String runtime,
            String filePath,
            Map<String, Object> target) {
        if ("FORM".equals(kind) && formService != null && target.get("formId") != null) {
            String formId = String.valueOf(target.get("formId")).trim();
            Optional<FormDefinition> formOpt = formService.findForm(formId);
            if (formOpt.isPresent()) {
                FormDefinition existing = formOpt.get();
                FormCodeBehindConfig cb = new FormCodeBehindConfig(
                        true, pluginName, runtime, null, null, filePath,
                        existing.codeBehind() != null ? existing.codeBehind().subscribedEvents() : List.of(),
                        existing.codeBehind() != null ? existing.codeBehind().fieldChangeFields() : List.of(),
                        existing.codeBehind() != null ? existing.codeBehind().config() : Map.of());
                formService.saveForm(existing.withCodeBehind(cb));
                notifyWorkspaceChanged();
                return true;
            }
        }
        if ("REPORT".equals(kind) && reportService != null && target.get("reportId") != null) {
            String reportId = String.valueOf(target.get("reportId")).trim();
            Optional<ReportDefinition> reportOpt = reportService.findReport(reportId);
            if (reportOpt.isPresent()) {
                ReportDefinition existing = reportOpt.get();
                ReportCodeBehindConfig cb = new ReportCodeBehindConfig(
                        true, pluginName, runtime, null, null, filePath,
                        existing.codeBehind() != null ? existing.codeBehind().subscribedEvents() : List.of(),
                        existing.codeBehind() != null ? existing.codeBehind().config() : Map.of());
                reportService.saveReport(existing.withCodeBehind(cb));
                notifyWorkspaceChanged();
                return true;
            }
        }
        if ("HOOK".equals(kind) && hookRegistry != null
                && target.get("datasourceId") != null && target.get("tableName") != null) {
            String dsId = String.valueOf(target.get("datasourceId")).trim();
            String table = String.valueOf(target.get("tableName")).trim();
            String col = target.get("columnName") == null ? null : String.valueOf(target.get("columnName")).trim();
            if (col != null && col.isBlank()) col = null;
            String hookId = "hook-" + toKebabCase(pluginName);
            String fqcn = "java".equals(normalizeScaffoldLanguage(runtime))
                    ? "org.reldb.datasheet.workspace.hooks." + pluginName
                    : null;
            hookRegistry.register(new PluginHook(hookId, dsId, table, col, pluginName, fqcn, null, null, runtime));
            notifyWorkspaceChanged();
            return true;
        }
        return false;
    }

    public Map<String, Object> gitStatus() {
        Path root = requireActiveCodeDir();
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> modified = new ArrayList<>();
        List<String> added = new ArrayList<>();
        List<String> untracked = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<Map<String, Object>> commits = new ArrayList<>();
        String headHash = null;

        try (Git git = Git.open(root.toFile())) {
            Status status = git.status().call();
            modified.addAll(status.getModified());
            modified.addAll(status.getChanged());
            added.addAll(status.getAdded());
            untracked.addAll(status.getUntracked());
            removed.addAll(status.getRemoved());
            removed.addAll(status.getMissing());

            var head = git.getRepository().resolve(Constants.HEAD);
            if (head != null) {
                headHash = head.getName();
                for (RevCommit c : git.log().setMaxCount(20).call()) {
                    commits.add(Map.of(
                            "commitHash", c.getName(),
                            "shortHash", c.getName().substring(0, Math.min(8, c.getName().length())),
                            "author", c.getAuthorIdent().getName(),
                            "timestamp", Instant.ofEpochSecond(c.getCommitTime()).toString(),
                            "message", c.getShortMessage()));
                }
            }
        } catch (Exception e) {
            out.put("error", e.getMessage());
        }
        out.put("headCommitHash", headHash);
        out.put("modified", modified.stream().distinct().sorted().toList());
        out.put("added", added.stream().distinct().sorted().toList());
        out.put("untracked", untracked.stream().distinct().sorted().toList());
        out.put("removed", removed.stream().distinct().sorted().toList());
        out.put("changedCount", modified.size() + added.size() + untracked.size() + removed.size());
        out.put("commits", commits);
        return out;
    }

    public Map<String, Object> gitCommit(String message, List<String> paths, String author, String email)
            throws Exception {
        Path root = requireActiveCodeDir();
        String msg = (message == null || message.isBlank()) ? "Update workspace code" : message.trim();
        String authorName = (author == null || author.isBlank()) ? "Datasheet User" : author.trim();
        String authorEmail = (email == null || email.isBlank()) ? "user@datasheet.local" : email.trim();

        synchronized (lifecycleLock) {
            try (Git git = Git.open(root.toFile())) {
                var add = git.add();
                if (paths != null && !paths.isEmpty()) {
                    for (String p : paths) {
                        add.addFilepattern(normalizeRel(p));
                    }
                    add.call();
                } else {
                    add.addFilepattern(".").call();
                }
                RevCommit commit = git.commit()
                        .setMessage(msg)
                        .setAuthor(authorName, authorEmail)
                        .setCommitter(authorName, authorEmail)
                        .call();
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("commitHash", commit.getName());
                res.put("shortHash", commit.getName().substring(0, Math.min(8, commit.getName().length())));
                res.put("message", msg);
                publishEvent("GIT_COMMIT", "code");
                return res;
            }
        }
    }

    public Optional<String> commitSnapshotIfDirty(String message) {
        try {
            Map<String, Object> st = gitStatus();
            int changed = st.get("changedCount") instanceof Number n ? n.intValue() : 0;
            if (changed > 0) {
                Map<String, Object> c = gitCommit(message, null, "Datasheet Release", "release@datasheet.local");
                return Optional.ofNullable((String) c.get("commitHash"));
            }
            return Optional.ofNullable((String) st.get("headCommitHash"));
        } catch (Exception e) {
            log.debug("Could not snapshot code/ git commit: {}", e.getMessage());
            return Optional.empty();
        }
    }

    // -------------------------------------------------------------------------
    // Watcher & Internal Helpers
    // -------------------------------------------------------------------------

    private void startWatcher() {
        try {
            this.watcher = new CodeWorkspaceWatcher(activeCodeDir, this::handleWatchedChanges);
        } catch (Exception e) {
            log.warn("Could not start file watcher for code workspace {}: {}", activeCodeDir, e.getMessage());
        }
    }

    private void handleWatchedChanges(Set<String> changedPaths) {
        if (changedPaths == null || changedPaths.isEmpty()) {
            return;
        }
        synchronized (lifecycleLock) {
            triggerBuildForPaths(changedPaths);
        }
        for (String p : changedPaths) {
            publishEvent("CODE_FILE_CHANGED", p);
        }
    }

    private void triggerBuildForPaths(Set<String> changedPaths) {
        boolean buildJava = false;
        boolean buildPython = false;
        boolean buildJs = false;
        boolean reloadEndpoints = false;
        for (String raw : changedPaths) {
            String rel = raw.replace('\\', '/').toLowerCase(Locale.ROOT);
            if ("endpoints.json".equals(rel)) {
                reloadEndpoints = true;
            } else if (rel.startsWith("java/") || rel.endsWith(".java")) {
                buildJava = true;
            } else if (rel.startsWith("python/") || rel.endsWith(".py")) {
                buildPython = true;
            } else if (rel.startsWith("js/") || rel.endsWith(".js") || rel.endsWith(".cjs")) {
                buildJs = true;
            }
        }
        if (buildJava) buildJavaInternal(false, false);
        if (buildPython) buildPythonInternal();
        if (buildJs) buildJsInternal();
        if (reloadEndpoints) reloadEndpointsManifestInternal();
    }

    private void closeWatcher() {
        CodeWorkspaceWatcher w = this.watcher;
        this.watcher = null;
        if (w != null) {
            w.close();
        }
    }

    private void releaseLiveJavaLoader() {
        URLClassLoader cl = this.liveJavaClassLoader;
        this.liveJavaClassLoader = null;
        this.liveJavaJarPath = null;
        if (cl != null) {
            try {
                cl.close();
            } catch (IOException ignored) {
            }
        }
    }

    private Path requireActiveCodeDir() {
        Path dir = this.activeCodeDir;
        if (dir == null) {
            throw new IllegalStateException("Code workspace is not initialized");
        }
        return dir;
    }

    private void publishEvent(String eventType, String target) {
        GridEventBus bus = this.eventBus;
        if (bus != null) {
            bus.publish(eventType, "code", target);
        }
    }

    private void notifyWorkspaceChanged() {
        Runnable cb = this.onWorkspaceChanged;
        if (cb != null) {
            try {
                cb.run();
            } catch (Exception ignored) {
            }
        }
    }

    private List<CodeDiagnostic> collectDiagnosticsForFile(String normRel) {
        List<CodeDiagnostic> out = new ArrayList<>();
        for (CodeProjectStatus st : projectStatuses.values()) {
            for (CodeDiagnostic d : st.diagnostics()) {
                if (normRel.equals(d.file())) {
                    out.add(d);
                }
            }
        }
        for (CodeDiagnostic d : endpointsDiagnostics) {
            if (normRel.equals(d.file())) {
                out.add(d);
            }
        }
        return out;
    }

    public static Path resolveSafeUserPath(Path root, String relativePath) {
        String norm = normalizeRel(relativePath);
        String firstSeg = norm.contains("/") ? norm.substring(0, norm.indexOf('/')) : norm;
        if (PROTECTED_TOP_DIRS.contains(firstSeg)) {
            throw new SecurityException("Access to internal directory '" + firstSeg + "' is blocked");
        }
        Path absRoot = root.toAbsolutePath().normalize();
        Path resolved = absRoot.resolve(norm).normalize();
        if (!resolved.startsWith(absRoot)) {
            throw new SecurityException("Path escapes code workspace: " + relativePath);
        }
        Path cursor = absRoot;
        for (String seg : norm.split("/")) {
            cursor = cursor.resolve(seg);
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(cursor)) {
                throw new SecurityException("Symlink traversal blocked inside code workspace: " + relativePath);
            }
        }
        return resolved;
    }

    private static String normalizeRel(String raw) {
        if (raw == null || raw.isBlank() || raw.indexOf('\0') >= 0 || raw.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("Invalid relative code path: " + raw);
        }
        String trimmed = raw.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isBlank()) {
            throw new IllegalArgumentException("Code file path must not be blank");
        }
        for (String seg : trimmed.split("/", -1)) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                throw new IllegalArgumentException("Invalid path segment in code path: " + raw);
            }
        }
        return trimmed;
    }

    public static boolean isExcludedTreePath(Path root, Path path) {
        Path rel = root.relativize(path);
        for (int i = 0; i < rel.getNameCount(); i++) {
            String seg = rel.getName(i).toString();
            if (EXCLUDED_TREE_DIRS.contains(seg) || ".DS_Store".equals(seg)) {
                return true;
            }
        }
        return false;
    }

    private static List<Path> collectFilesWithExtensions(Path root, Set<String> exts) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        for (String ext : exts) {
                            if (name.endsWith(ext)) return true;
                        }
                        return false;
                    })
                    .sorted()
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static List<Path> collectScriptFiles(Path root, Set<String> exts) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(Files::isRegularFile)
                    .filter(p -> !isExcludedTreePath(root, p))
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        for (String ext : exts) {
                            if (name.endsWith(ext)) return true;
                        }
                        return false;
                    })
                    .sorted()
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static List<Path> collectExtraJavaDependencyJars(Path javaDir) {
        List<Path> jars = new ArrayList<>();
        for (Path dir : List.of(javaDir.resolve("lib"), javaDir.resolve("target/deps"))) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> stream = Files.list(dir)) {
                stream.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                        .sorted()
                        .forEach(jars::add);
            } catch (IOException ignored) {
            }
        }
        return jars;
    }

    private static Optional<Path> findLatestBuiltJavaJar(Path builtDir) {
        Path canonical = builtDir.resolve("java-workspace.jar");
        return Files.isRegularFile(canonical) ? Optional.of(canonical) : Optional.empty();
    }

    private static boolean isJarNewerThanInputs(Path jar, List<Path> inputs) {
        try {
            long jarTime = Files.getLastModifiedTime(jar).toMillis();
            for (Path input : inputs) {
                if (!Files.isRegularFile(input)) {
                    continue;
                }
                if (Files.getLastModifiedTime(input).toMillis() > jarTime) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean hasLegacyPluginServiceEntry(Path jarPath) {
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            return jf.getJarEntry("META-INF/services/org.reldb.datasheet.sdk.CellPlugin") != null;
        } catch (IOException e) {
            return true;
        }
    }

    private static void cleanupOldRevisionJars(Path builtDir, Path keepJar) {
        try (Stream<Path> stream = Files.list(builtDir)) {
            for (Path p : stream.filter(Files::isRegularFile).toList()) {
                String name = p.getFileName().toString();
                if (name.startsWith("java-workspace-r") && name.endsWith(".jar") && !p.equals(keepJar)) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void packageJar(Path classesDir, Path jarOut) throws IOException {
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarOut));
             Stream<Path> walk = Files.walk(classesDir)) {
            List<Path> files = walk.filter(Files::isRegularFile).sorted().toList();
            for (Path file : files) {
                String entryName = classesDir.relativize(file).toString().replace('\\', '/');
                jos.putNextEntry(new JarEntry(entryName));
                jos.write(Files.readAllBytes(file));
                jos.closeEntry();
            }
        }
    }

    private static void writeIfMissing(Path path, String content) throws IOException {
        if (!Files.exists(path)) {
            FileTreeSupport.writeStringAtomically(path, content);
        }
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String stripJavaComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int n = src.length();
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            char next = (i + 1 < n) ? src.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                out.append("  ");
                i += 2;
                while (i < n && src.charAt(i) != '\n' && src.charAt(i) != '\r') {
                    out.append(' ');
                    i++;
                }
                continue;
            }
            if (c == '/' && next == '*') {
                out.append("  ");
                i += 2;
                while (i < n) {
                    char bc = src.charAt(i);
                    char bn = (i + 1 < n) ? src.charAt(i + 1) : '\0';
                    if (bc == '*' && bn == '/') {
                        out.append("  ");
                        i += 2;
                        break;
                    }
                    out.append((bc == '\n' || bc == '\r') ? bc : ' ');
                    i++;
                }
                continue;
            }
            if (c == '"' && next == '"' && i + 2 < n && src.charAt(i + 2) == '"') {
                out.append("\"\"\"");
                i += 3;
                while (i < n) {
                    char tc = src.charAt(i);
                    if (tc == '\\' && i + 1 < n) {
                        out.append(tc).append(src.charAt(i + 1));
                        i += 2;
                        continue;
                    }
                    if (tc == '"' && i + 2 < n && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
                        out.append("\"\"\"");
                        i += 3;
                        break;
                    }
                    out.append(tc);
                    i++;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                out.append(c);
                i++;
                while (i < n) {
                    char sc = src.charAt(i);
                    out.append(sc);
                    i++;
                    if (sc == '\\' && i < n) {
                        out.append(src.charAt(i));
                        i++;
                        continue;
                    }
                    if (sc == c) {
                        break;
                    }
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static String findMavenExecutable() {
        return ToolPathResolver.findMavenExecutable();
    }

    private static String detectLanguageFromPath(String relPath) {
        String lower = relPath.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".java")) return "java";
        if (lower.endsWith(".py")) return "python";
        if (lower.endsWith(".js") || lower.endsWith(".cjs") || lower.endsWith(".mjs")) return "javascript";
        if (lower.endsWith(".ts") || lower.endsWith(".d.ts")) return "typescript";
        if (lower.endsWith(".json") || lower.endsWith(".code-workspace")) return "json";
        if (lower.endsWith(".xml") || lower.endsWith(".pom")) return "xml";
        if (lower.endsWith(".sql")) return "sql";
        if (lower.endsWith(".md")) return "markdown";
        if (lower.endsWith(".toml")) return "toml";
        return "text";
    }

    private static String inferComponentKind(SitePlugin plugin, String relPath) {
        if (plugin instanceof FormCodeBehindPlugin) return "FORM";
        if (plugin instanceof ReportCodeBehindPlugin) return "REPORT";
        if (plugin instanceof RestEndpointPlugin) return "ENDPOINT";
        if (plugin instanceof DatasourcePlugin) return "DATASOURCE";
        if (plugin instanceof DatasheetTypePlugin) return "TYPE";
        return inferKindFromPath(relPath);
    }

    private static String inferKindFromPath(String relPath) {
        if (relPath == null) return "PLUGIN";
        String lower = relPath.toLowerCase(Locale.ROOT);
        if (lower.contains("/forms/")) return "FORM";
        if (lower.contains("/reports/")) return "REPORT";
        if (lower.contains("/hooks/")) return "HOOK";
        if (lower.contains("/endpoints/")) return "ENDPOINT";
        if (lower.contains("/datasources/")) return "DATASOURCE";
        if (lower.contains("/types/")) return "TYPE";
        if (lower.contains("/lookups/")) return "LOOKUP";
        return "HOOK";
    }

    private static String folderForKind(String kind) {
        return switch (kind) {
            case "FORM" -> "forms";
            case "REPORT" -> "reports";
            case "ENDPOINT" -> "endpoints";
            case "DATASOURCE" -> "datasources";
            case "TYPE" -> "types";
            case "LOOKUP" -> "lookups";
            default -> "hooks";
        };
    }

    private static String defaultPluginName(String kind, Map<String, Object> target) {
        String base = switch (kind) {
            case "FORM" -> String.valueOf(target.getOrDefault("formId", "MyForm"));
            case "REPORT" -> target.getOrDefault("reportId", "MyReport") + "Report";
            case "HOOK" -> target.getOrDefault("tableName", "Table") + "Hook";
            case "ENDPOINT" -> "CustomEndpoint";
            case "DATASOURCE" -> "CustomDatasource";
            case "TYPE" -> target.getOrDefault("typeName", "Custom") + "Type";
            case "LOOKUP" -> "CustomLookup";
            default -> "CustomPlugin";
        };
        StringBuilder sb = new StringBuilder();
        for (String part : base.split("[^A-Za-z0-9]+")) {
            if (part.isEmpty()) continue;
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        if (sb.isEmpty() || !Character.isJavaIdentifierStart(sb.charAt(0))) {
            sb.insert(0, "Plugin");
        }
        if (!sb.toString().endsWith("Plugin")) {
            sb.append("Plugin");
        }
        return sb.toString();
    }

    private static String normalizeScaffoldLanguage(String raw) {
        if (raw == null || raw.isBlank()) return "java";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("py")) return "python";
        if (lower.equals("js") || lower.contains("javascript") || lower.contains("node")) return "js";
        return "java";
    }

    private static boolean isPythonTestFile(String relFromPy) {
        String lower = relFromPy.toLowerCase(Locale.ROOT);
        String name = Path.of(relFromPy).getFileName().toString().toLowerCase(Locale.ROOT);
        return lower.startsWith("tests/") || name.startsWith("test_") || name.endsWith("_test.py") || name.startsWith("_");
    }

    private static boolean isJsTestFile(String relFromJs) {
        String lower = relFromJs.toLowerCase(Locale.ROOT);
        String name = Path.of(relFromJs).getFileName().toString().toLowerCase(Locale.ROOT);
        return lower.startsWith("tests/") || name.endsWith(".test.js") || name.endsWith(".spec.js") || name.startsWith("_");
    }

    private static String sanitizeJavaIdent(String raw) {
        String clean = raw.replaceAll("[^A-Za-z0-9_]", "_");
        if (clean.isEmpty() || !Character.isJavaIdentifierStart(clean.charAt(0))) {
            clean = "_" + clean;
        }
        return clean;
    }

    private static String toSnakeCase(String raw) {
        String s = raw.replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .replaceAll("[^A-Za-z0-9]+", "_")
                .replaceAll("^_+|_+$", "")
                .toLowerCase(Locale.ROOT);
        return s.isEmpty() ? "plugin" : s;
    }

    private static String toKebabCase(String raw) {
        String s = raw.replaceAll("([a-z0-9])([A-Z])", "$1-$2")
                .replaceAll("[^A-Za-z0-9]+", "-")
                .replaceAll("^-+|-+$", "")
                .toLowerCase(Locale.ROOT);
        return s.isEmpty() ? "plugin" : s;
    }

    private String generateScaffoldCode(String kind, String lang, String pluginName, Map<String, Object> target, String pkgSuffix) {
        String formId = target.get("formId") == null ? null : String.valueOf(target.get("formId"));
        FormDefinition form = (formId != null && formService != null) ? formService.findForm(formId).orElse(null) : null;
        String reportId = target.get("reportId") == null ? null : String.valueOf(target.get("reportId"));
        ReportDefinition report = (reportId != null && reportService != null) ? reportService.findReport(reportId).orElse(null) : null;
        return switch (lang) {
            case "python" -> generatePythonScaffold(kind, pluginName, form, report);
            case "js" -> generateJsScaffold(kind, pluginName, form, report);
            default -> generateJavaScaffold(kind, pluginName, form, report, pkgSuffix);
        };
    }

    private static String generateJavaScaffold(String kind, String pluginName, FormDefinition form, ReportDefinition report, String pkgSuffix) {
        String pkg = "org.reldb.datasheet.workspace." + folderForKind(kind) + (pkgSuffix == null ? "" : pkgSuffix);
        return switch (kind) {
            case "REPORT" -> """
                    package %s;

                    import org.reldb.datasheet.sdk.SiteContext;
                    import org.reldb.datasheet.sdk.ReportCodeBehindPlugin;
                    import org.reldb.datasheet.sdk.ReportEventRequest;
                    import org.reldb.datasheet.sdk.ReportEventResponse;

                    public class %s implements ReportCodeBehindPlugin {

                        private volatile SiteContext ctx;

                        @Override
                        public String getName() { return "%s"; }

                        @Override
                        public String getDescription() { return "Report code-behind for %s."; }

                        @Override
                        public void onAttach(SiteContext context) { this.ctx = context; }

                        @Override
                        public ReportEventResponse onBeforeExecute(ReportEventRequest req) {
                            return ReportEventResponse.ok();
                        }

                        @Override
                        public ReportEventResponse onTransformRows(ReportEventRequest req) {
                            return ReportEventResponse.ok();
                        }

                        @Override
                        public ReportEventResponse onAfterEvaluate(ReportEventRequest req) {
                            return ReportEventResponse.ok();
                        }
                    }
                    """.formatted(pkg, pluginName, pluginName, report != null ? report.id() : pluginName);
            case "FORM" -> {
                List<String> fields = collectFormFields(form);
                List<String> buttons = collectFormButtonHandlers(form);
                StringBuilder sb = new StringBuilder();
                sb.append("package ").append(pkg).append(";\n\n")
                        .append("import org.reldb.datasheet.sdk.SiteContext;\n")
                        .append("import org.reldb.datasheet.sdk.FormCodeBehindPlugin;\n")
                        .append("import org.reldb.datasheet.sdk.FormEventRequest;\n")
                        .append("import org.reldb.datasheet.sdk.FormEventResponse;\n\n")
                        .append("public class ").append(pluginName).append(" implements FormCodeBehindPlugin {\n\n")
                        .append("    private volatile SiteContext ctx;\n\n")
                        .append("    @Override\n    public String getName() { return \"").append(pluginName).append("\"; }\n\n")
                        .append("    @Override\n    public String getDescription() { return \"Form code-behind for ")
                        .append(form != null ? form.id() : pluginName).append(".\"; }\n\n")
                        .append("    @Override\n    public void onAttach(SiteContext context) { this.ctx = context; }\n\n")
                        .append("    @Override\n    public FormEventResponse onOpen(FormEventRequest req) {\n")
                        .append("        return FormEventResponse.message(\"Loaded ").append(pluginName).append("\");\n    }\n\n")
                        .append("    @Override\n    public FormEventResponse onCurrent(FormEventRequest req) {\n")
                        .append("        return FormEventResponse.ok();\n    }\n\n")
                        .append("    @Override\n    public FormEventResponse onBeforeSave(FormEventRequest req) {\n")
                        .append("        return FormEventResponse.ok();\n    }\n");
                if (!fields.isEmpty()) {
                    String f = sanitizeJavaIdent(fields.getFirst());
                    sb.append("\n    public FormEventResponse ").append(f).append("_Change(FormEventRequest req) {\n")
                            .append("        return FormEventResponse.ok();\n    }\n");
                }
                for (String btn : buttons) {
                    sb.append("\n    public FormEventResponse ").append(btn).append("(FormEventRequest req) {\n")
                            .append("        return FormEventResponse.message(\"Executed ").append(btn).append("\", \"ok\");\n    }\n");
                }
                sb.append("}\n");
                yield sb.toString();
            }
            case "ENDPOINT" -> """
                    package %s;

                    import org.reldb.datasheet.sdk.ActionResponse;
                    import org.reldb.datasheet.sdk.SiteContext;
                    import org.reldb.datasheet.sdk.EndpointRequest;
                    import org.reldb.datasheet.sdk.EndpointResponse;
                    import org.reldb.datasheet.sdk.RestEndpointPlugin;
                    import org.reldb.datasheet.sdk.TriggerEvent;

                    import java.util.Map;

                    public class %s implements RestEndpointPlugin {

                        private volatile SiteContext ctx;

                        @Override
                        public String getName() {
                            return "%s";
                        }

                        @Override
                        public void onAttach(SiteContext context) {
                            this.ctx = context;
                        }

                        @Override
                        public ActionResponse handleTrigger(TriggerEvent event) {
                            return ActionResponse.approve();
                        }

                        @Override
                        public EndpointResponse handleRequest(EndpointRequest request) {
                            return EndpointResponse.ok(Map.of("plugin", getName(), "path", request.getPath()));
                        }
                    }
                    """.formatted(pkg, pluginName, pluginName);
            case "DATASOURCE" -> """
                    package %s;

                    import org.reldb.datasheet.sdk.ActionResponse;
                    import org.reldb.datasheet.sdk.SiteContext;
                    import org.reldb.datasheet.sdk.ColumnMetadata;
                    import org.reldb.datasheet.sdk.DatasourcePlugin;
                    import org.reldb.datasheet.sdk.DatasourceRequest;
                    import org.reldb.datasheet.sdk.DatasourceResponse;
                    import org.reldb.datasheet.sdk.DatasheetType;
                    import org.reldb.datasheet.sdk.QueryResult;
                    import org.reldb.datasheet.sdk.TableMetadata;
                    import org.reldb.datasheet.sdk.TriggerEvent;

                    import java.util.List;
                    import java.util.Map;

                    public class %s implements DatasourcePlugin {

                        @Override
                        public String getName() {
                            return "%s";
                        }

                        @Override
                        public void onAttach(SiteContext context) {
                        }

                        @Override
                        public ActionResponse handleTrigger(TriggerEvent event) {
                            return ActionResponse.approve();
                        }

                        @Override
                        public DatasourceResponse handleDatasource(DatasourceRequest req) {
                            return switch (req.getOperation()) {
                                case LIST_TABLES -> DatasourceResponse.tables(List.of("Items"), true, false);
                                case INSPECT_TABLE -> DatasourceResponse.schema(new TableMetadata(
                                        req.getDatasourceId() == null ? "prog" : req.getDatasourceId(),
                                        "Items", "TABLE", List.of("id"), List.of(
                                                new ColumnMetadata("id", "INTEGER", DatasheetType.INTEGER, false, true, false, null, null),
                                                new ColumnMetadata("name", "STRING", DatasheetType.STRING, false, false, false, 128, null)),
                                        List.of()));
                                case LIST_ROWS -> DatasourceResponse.rows(new QueryResult(
                                        List.of("id", "name"),
                                        List.of(Map.of("id", 1, "name", "Sample Row"))));
                                default -> DatasourceResponse.error(501, "Operation not implemented: " + req.getOperation());
                            };
                        }
                    }
                    """.formatted(pkg, pluginName, pluginName);
            case "TYPE" -> """
                    package %s;

                    import org.reldb.datasheet.sdk.ActionResponse;
                    import org.reldb.datasheet.sdk.SiteContext;
                    import org.reldb.datasheet.sdk.DatasheetType;
                    import org.reldb.datasheet.sdk.DatasheetTypeDefinition;
                    import org.reldb.datasheet.sdk.DatasheetTypePlugin;
                    import org.reldb.datasheet.sdk.DatasheetTypeRequest;
                    import org.reldb.datasheet.sdk.DatasheetTypeResponse;
                    import org.reldb.datasheet.sdk.TriggerEvent;

                    import java.util.List;
                    import java.util.Map;

                    public class %s implements DatasheetTypePlugin {

                        @Override
                        public String getName() {
                            return "%s";
                        }

                        @Override
                        public void onAttach(SiteContext context) {
                        }

                        @Override
                        public ActionResponse handleTrigger(TriggerEvent event) {
                            return ActionResponse.approve();
                        }

                        @Override
                        public List<DatasheetTypeDefinition> getTypeDefinitions() {
                            return List.of(new DatasheetTypeDefinition(
                                    "%s", DatasheetType.STRING, "Custom workspace type", "VARCHAR(128)",
                                    128, null, null, null, "text", "left",
                                    false, true, getName(), "jvm-inprocess", null, null,
                                    Map.of(), false, null, null));
                        }

                        @Override
                        public DatasheetTypeResponse handleType(DatasheetTypeRequest request) {
                            return switch (request.getOperation()) {
                                case DESCRIBE -> DatasheetTypeResponse.describeAll(getTypeDefinitions());
                                case FORMAT -> DatasheetTypeResponse.formatted(request.getValue() == null ? "" : String.valueOf(request.getValue()));
                                default -> DatasheetTypeResponse.valid(request.getValue());
                            };
                        }
                    }
                    """.formatted(pkg, pluginName, pluginName, pluginName.replace("Plugin", "").toUpperCase(Locale.ROOT));
            default -> """
                    package %s;

                    import org.reldb.datasheet.sdk.ActionResponse;
                    import org.reldb.datasheet.sdk.SiteContext;
                    import org.reldb.datasheet.sdk.SitePlugin;
                    import org.reldb.datasheet.sdk.TriggerEvent;

                    public class %s implements SitePlugin {

                        private volatile SiteContext ctx;

                        @Override
                        public String getName() {
                            return "%s";
                        }

                        @Override
                        public void onAttach(SiteContext context) {
                            this.ctx = context;
                        }

                        @Override
                        public ActionResponse handleTrigger(TriggerEvent event) {
                            return ActionResponse.approve();
                        }
                    }
                    """.formatted(pkg, pluginName, pluginName);
        };
    }

    private static String generatePythonScaffold(String kind, String pluginName, FormDefinition form, ReportDefinition report) {
        if ("REPORT".equals(kind)) {
            String rid = report != null ? report.id() : pluginName;
            return """
                    \"""Code-behind plugin for report '%s'.\"""

                    from typing import Any, Dict


                    class %s:
                        REPORT_PLUGIN = True
                        DESCRIPTION = "Python report code-behind plugin for %s."

                        def __init__(self) -> None:
                            self.ctx = None

                        def get_name(self) -> str:
                            return "%s"

                        def on_attach(self, context: Any) -> None:
                            self.ctx = context

                        def on_before_execute(self, request: Dict[str, Any]) -> Dict[str, Any]:
                            return {}

                        def on_transform_rows(self, request: Dict[str, Any]) -> Dict[str, Any]:
                            return {}

                        def on_after_evaluate(self, request: Dict[str, Any]) -> Dict[str, Any]:
                            return {}
                    """.formatted(rid, pluginName, rid, pluginName);
        }
        if ("FORM".equals(kind)) {
            return """
                    \"""Code-behind plugin for form '%s'.\"""

                    from typing import Any, Dict


                    class %s:
                        DESCRIPTION = "Python form code-behind plugin."

                        def __init__(self) -> None:
                            self.ctx = None

                        def get_name(self) -> str:
                            return "%s"

                        def on_attach(self, context: Any) -> None:
                            self.ctx = context

                        def on_open(self, request: Dict[str, Any]) -> Dict[str, Any]:
                            return {"message": "Loaded %s", "messageLevel": "info"}

                        def on_current(self, request: Dict[str, Any]) -> Dict[str, Any]:
                            return {}

                        def on_before_save(self, request: Dict[str, Any]) -> Dict[str, Any]:
                            return {}
                    """.formatted(form != null ? form.id() : pluginName, pluginName, pluginName, pluginName);
        }
        if ("ENDPOINT".equals(kind)) {
            return """
                    \"""Hosted REST endpoint plugin.\"""

                    from typing import Any, Dict


                    class %s:
                        def get_name(self) -> str:
                            return "%s"

                        def handle_request(self, request: Dict[str, Any]) -> Dict[str, Any]:
                            return {"statusCode": 200, "body": {"plugin": "%s", "path": request.get("path")}}
                    """.formatted(pluginName, pluginName, pluginName);
        }
        return """
                \"""Datasheet validation hook plugin.\"""

                from typing import Any, Dict


                class %s:
                    def get_name(self) -> str:
                        return "%s"

                    def handle_trigger(self, event: Dict[str, Any]) -> Dict[str, Any]:
                        return {"status": "APPROVED"}
                """.formatted(pluginName, pluginName);
    }

    private static String generateJsScaffold(String kind, String pluginName, FormDefinition form, ReportDefinition report) {
        if ("REPORT".equals(kind)) {
            String rid = report != null ? report.id() : pluginName;
            return """
                    "use strict";

                    class %s {
                        constructor() {
                            this.REPORT_PLUGIN = true;
                            this.ctx = null;
                        }

                        getName() {
                            return "%s";
                        }

                        getDescription() {
                            return "JavaScript report code-behind for %s.";
                        }

                        onAttach(context) {
                            this.ctx = context;
                        }

                        onBeforeExecute(request) {
                            return {};
                        }

                        onTransformRows(request) {
                            return {};
                        }

                        onAfterEvaluate(request) {
                            return {};
                        }
                    }

                    module.exports = { %s };
                    """.formatted(pluginName, pluginName, rid, pluginName);
        }
        if ("FORM".equals(kind)) {
            return """
                    "use strict";

                    class %s {
                        getName() {
                            return "%s";
                        }

                        getDescription() {
                            return "JavaScript form code-behind for %s.";
                        }

                        onAttach(context) {
                            this.ctx = context;
                        }

                        form_Open(request) {
                            return { message: "Loaded %s", messageLevel: "info" };
                        }

                        form_Current(request) {
                            return {};
                        }

                        form_BeforeUpdate(request) {
                            return {};
                        }
                    }

                    module.exports = { %s };
                    """.formatted(pluginName, pluginName, form != null ? form.id() : pluginName, pluginName, pluginName);
        }
        if ("ENDPOINT".equals(kind)) {
            return """
                    "use strict";

                    class %s {
                        getName() {
                            return "%s";
                        }

                        handleRequest(request) {
                            return { statusCode: 200, body: { plugin: "%s", path: request.path } };
                        }
                    }

                    module.exports = { %s };
                    """.formatted(pluginName, pluginName, pluginName, pluginName);
        }
        return """
                "use strict";

                class %s {
                    getName() {
                        return "%s";
                    }

                    handleTrigger(event) {
                        return { status: "APPROVED" };
                    }
                }

                module.exports = { %s };
                """.formatted(pluginName, pluginName, pluginName);
    }

    private static String generateScaffoldTest(String kind, String lang, String pluginName, String dirPrefix, String pkgSuffix) {
        if ("python".equals(lang)) {
            String mod = folderForKind(kind) + (pkgSuffix == null ? "" : pkgSuffix) + "." + toSnakeCase(pluginName);
            return """
                    import unittest
                    from %s import %s


                    class Test%s(unittest.TestCase):
                        def test_name(self):
                            plugin = %s()
                            self.assertEqual("%s", plugin.get_name())


                    if __name__ == "__main__":
                        unittest.main()
                    """.formatted(mod, pluginName, pluginName, pluginName, pluginName);
        }
        if ("js".equals(lang)) {
            String rel = "../" + folderForKind(kind) + "/" + (dirPrefix == null ? "" : dirPrefix) + toKebabCase(pluginName) + ".js";
            return """
                    "use strict";
                    const test = require("node:test");
                    const assert = require("node:assert/strict");
                    const { %s } = require("%s");

                    test("%s getName", () => {
                        const plugin = new %s();
                        assert.equal(plugin.getName(), "%s");
                    });
                    """.formatted(pluginName, rel, pluginName, pluginName, pluginName);
        }
        String pkg = "org.reldb.datasheet.workspace." + folderForKind(kind) + (pkgSuffix == null ? "" : pkgSuffix);
        return """
                package %s;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.assertEquals;

                class %sTest {
                    @Test
                    void reportsExpectedPluginName() {
                        %s plugin = new %s();
                        assertEquals("%s", plugin.getName());
                    }
                }
                """.formatted(pkg, pluginName, pluginName, pluginName, pluginName);
    }

    private static List<String> collectFormFields(FormDefinition form) {
        if (form == null) return List.of();
        Set<String> fields = new LinkedHashSet<>();
        for (FormCell cell : form.cells()) {
            if (cell.contentKind() == FormCellContentKind.WIDGET && cell.widget() != null
                    && cell.widget().fieldName() != null && !cell.widget().fieldName().isBlank()) {
                fields.add(cell.widget().fieldName().trim());
            }
        }
        return new ArrayList<>(fields);
    }

    private static List<String> collectFormButtonHandlers(FormDefinition form) {
        if (form == null) return List.of();
        Set<String> out = new LinkedHashSet<>();
        for (FormCell cell : form.cells()) {
            if (cell.contentKind() != FormCellContentKind.WIDGET || cell.widget() == null) continue;
            FormWidget w = cell.widget();
            if (w.type() != FormWidgetType.BUTTON) continue;
            Object raw = w.properties().get("handlerName");
            if (raw == null) raw = w.properties().get("handler");
            String base = raw != null && !String.valueOf(raw).isBlank()
                    ? String.valueOf(raw).trim()
                    : (w.widgetId() != null && !w.widgetId().isBlank() ? w.widgetId() : "btnAction");
            String clean = sanitizeJavaIdent(base);
            if (!clean.toLowerCase(Locale.ROOT).endsWith("_click")) {
                clean = clean + "_Click";
            }
            out.add(clean);
        }
        return new ArrayList<>(out);
    }

    // -------------------------------------------------------------------------
    // Project Manifest Templates
    // -------------------------------------------------------------------------

    private static String renderJavaPom(String sdkVersion) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
                    <modelVersion>4.0.0</modelVersion>

                    <groupId>org.reldb.datasheet.workspace</groupId>
                    <artifactId>datasheet-java-code</artifactId>
                    <version>1.0.0-SNAPSHOT</version>
                    <packaging>jar</packaging>

                    <name>Datasheet Java Code Project</name>

                    <properties>
                        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                        <maven.compiler.release>25</maven.compiler.release>
                        <junit.version>5.11.4</junit.version>
                    </properties>

                    <repositories>
                        <repository>
                            <id>datasheet-local-sdk</id>
                            <url>file://${project.basedir}/../.sdk/maven-repo</url>
                            <releases><enabled>true</enabled></releases>
                            <snapshots><enabled>true</enabled><updatePolicy>never</updatePolicy></snapshots>
                        </repository>
                    </repositories>

                    <dependencies>
                        <dependency>
                            <groupId>org.reldb.datasheet</groupId>
                            <artifactId>datasheet-sdk</artifactId>
                            <version>%s</version>
                        </dependency>
                        <dependency>
                            <groupId>org.junit.jupiter</groupId>
                            <artifactId>junit-jupiter</artifactId>
                            <version>${junit.version}</version>
                            <scope>test</scope>
                        </dependency>
                    </dependencies>

                    <build>
                        <plugins>
                            <plugin>
                                <groupId>org.apache.maven.plugins</groupId>
                                <artifactId>maven-compiler-plugin</artifactId>
                                <version>3.14.1</version>
                            </plugin>
                            <plugin>
                                <groupId>org.apache.maven.plugins</groupId>
                                <artifactId>maven-surefire-plugin</artifactId>
                                <version>3.5.6</version>
                            </plugin>
                        </plugins>
                    </build>
                </project>
                """.formatted(sdkVersion);
    }

    private static String renderPythonPyproject(String dsId) {
        return """
                [project]
                name = "datasheet-%s-python"
                version = "0.1.0"
                description = "Datasheet Python plugins for workspace '%s'"
                requires-python = ">=3.9"

                [tool.pytest.ini_options]
                pythonpath = [".", "../.sdk/python"]
                testpaths = ["tests"]
                """.formatted(dsId.replaceAll("[^A-Za-z0-9_-]", "-"), dsId);
    }

    private static String renderPyrightConfig() {
        return """
                {
                  "extraPaths": [".", "../.sdk/python"],
                  "exclude": ["tests", "**/__pycache__"]
                }
                """;
    }

    private static String renderJsPackageJson(String dsId) {
        return """
                {
                  "name": "datasheet-%s-js",
                  "private": true,
                  "version": "0.1.0",
                  "description": "Datasheet Node.js plugins for workspace '%s'",
                  "scripts": {
                    "test": "node --test"
                  },
                  "dependencies": {
                    "datasheet-sdk": "file:../.sdk/js/datasheet-sdk"
                  }
                }
                """.formatted(dsId.replaceAll("[^A-Za-z0-9_-]", "-"), dsId);
    }

    private static String renderJsConfig() {
        return """
                {
                  "compilerOptions": {
                    "checkJs": false,
                    "module": "CommonJS",
                    "target": "ES2022",
                    "baseUrl": ".",
                    "paths": {
                      "datasheet-sdk": ["../.sdk/js/datasheet-sdk/index.d.ts"]
                    }
                  },
                  "exclude": ["node_modules"]
                }
                """;
    }

    private static String renderVsCodeWorkspace() {
        return """
                {
                  "folders": [
                    { "name": "Workspace Root", "path": "." },
                    { "name": "Java (Maven)", "path": "java" },
                    { "name": "Python", "path": "python" },
                    { "name": "JavaScript (Node.js)", "path": "js" }
                  ],
                  "settings": {
                    "python.analysis.extraPaths": ["${workspaceFolder:Python}", "${workspaceFolder:Workspace Root}/.sdk/python"],
                    "files.exclude": {
                      "**/.built": true,
                      "**/__pycache__": true
                    }
                  }
                }
                """;
    }

    private static String renderVsCodeLaunchJson() {
        return """
                {
                  "version": "0.2.0",
                  "configurations": [
                    {
                      "type": "java",
                      "name": "Attach to Datasheet Engine (JDWP 5005)",
                      "request": "attach",
                      "hostName": "127.0.0.1",
                      "port": 5005
                    }
                  ]
                }
                """;
    }

    private static String renderGitignore() {
        return """
                .sdk/
                .built/
                target/
                build/
                node_modules/
                __pycache__/
                *.pyc
                .venv/
                .idea/
                *.iml
                .classpath
                .project
                .settings/
                .DS_Store
                """;
    }

    private static String renderWorkspaceReadme(String dsId) {
        return """
                # Datasheet Code Workspace (`%s`)

                This directory contains one standard, buildable project per language for all forms, hooks,
                hosted REST endpoints, programmatic datasources, custom types, and dynamic lookups.

                Saving any file automatically hot-reloads the running Datasheet in **LIVE** mode (no Git commit required).

                ## Projects
                - **`java/`** — Standard Maven project (`pom.xml` resolves `datasheet-sdk` offline from `../.sdk/maven-repo`).
                  - Open `java/pom.xml` in **IntelliJ IDEA**, *Import → Existing Maven Projects* in **Eclipse**, or open `datasheet.code-workspace` in **VS Code**.
                  - Run unit tests: `cd java && mvn test`
                - **`python/`** — Standard Python project (`pyproject.toml`, `pyrightconfig.json` linked to `../.sdk/python`).
                  - Run unit tests: `cd python && python3 -m unittest discover -s tests`
                - **`js/`** — Standard Node.js project (`package.json`, `jsconfig.json` linked to `../.sdk/js/datasheet-sdk`).
                  - Run unit tests: `cd js && npm test`
                - **`endpoints.json`** — Declarative hosted REST routes (hot-reloaded on save).

                ## Debugging Java Plugins
                Start the Datasheet Engine with:
                ```
                java -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:5005 -jar datasheet-all.jar
                ```
                Then attach your IDE's remote debugger to `127.0.0.1:5005` (pre-configured in `.vscode/launch.json`).
                """.formatted(dsId);
    }

    @Override
    public void close() {
        synchronized (lifecycleLock) {
            closeWatcher();
            releaseLiveJavaLoader();
            liveJavaPlugins.clear();
            liveJavaComponents.clear();
            fallbackJavaComponents.clear();
            livePythonComponents.clear();
            liveJsComponents.clear();
            livePythonFiles.clear();
            liveJsFiles.clear();
        }
    }
}
