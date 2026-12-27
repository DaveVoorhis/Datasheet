package org.reldb.datasheet.execution;

import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.SitePlugin;
import org.reldb.datasheet.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.sdk.DatasheetTypePlugin;
import org.reldb.datasheet.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.sdk.DatasourcePlugin;
import org.reldb.datasheet.sdk.DatasourceRequest;
import org.reldb.datasheet.sdk.DatasourceResponse;
import org.reldb.datasheet.sdk.EndpointRequest;
import org.reldb.datasheet.sdk.EndpointResponse;
import org.reldb.datasheet.sdk.FormCodeBehindPlugin;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.sdk.LookupOption;
import org.reldb.datasheet.sdk.ReportCodeBehindPlugin;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;
import org.reldb.datasheet.sdk.RestEndpointPlugin;
import org.reldb.datasheet.sdk.SdkVersion;
import org.reldb.datasheet.sdk.SemanticVersion;
import org.reldb.datasheet.sdk.TriggerEvent;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Runs {@link SitePlugin} and {@link RestEndpointPlugin} implementations in-process from the
 * live {@code code/} workspace, programmatic registration, or dynamically compiled/loaded
 * Git commit-pinned artifacts from {@link GitArtifactService}.
 */
@Slf4j
public class InProcessLogicExecutor implements LogicExecutor, Closeable {

    private final GitArtifactService artifactService;
    @Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;
    private final Map<String, SitePlugin> plugins = new ConcurrentHashMap<>();
    private final Map<SitePlugin, ThreadLocalSiteContext> pluginContexts = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<String, Map<String, SitePlugin>> artifactPlugins = new ConcurrentHashMap<>();
    private final Map<String, URLClassLoader> artifactClassLoaders = new ConcurrentHashMap<>();

    public InProcessLogicExecutor() {
        this(null);
    }

    public InProcessLogicExecutor(GitArtifactService artifactService) {
        this.artifactService = artifactService;
    }

    public void register(SitePlugin plugin) {
        registerPlugin(plugin);
    }

    private void registerPlugin(SitePlugin plugin) {
        SemanticVersion requiredSdk = plugin.getRequiredSdkVersion();
        if (requiredSdk != null && !SdkVersion.isCompatibleWith(requiredSdk)) {
            log.warn("SitePlugin '{}' ({}) requires SDK v{}, which may be incompatible with loaded SDK v{}",
                    plugin.getName(), plugin.getClass().getName(), requiredSdk, SdkVersion.versionString());
        }
        plugins.put(plugin.getName(), plugin);
        attachScopedContext(plugin);
        log.info("Registered in-process SitePlugin: {} ({})", plugin.getName(), plugin.getClass().getName());
    }

    private ThreadLocalSiteContext attachScopedContext(SitePlugin plugin) {
        ThreadLocalSiteContext existing = pluginContexts.get(plugin);
        if (existing != null) {
            return existing;
        }
        ThreadLocalSiteContext created = new ThreadLocalSiteContext();
        boolean inserted = false;
        ThreadLocalSiteContext scoped;
        synchronized (pluginContexts) {
            existing = pluginContexts.get(plugin);
            if (existing != null) {
                scoped = existing;
            } else {
                pluginContexts.put(plugin, created);
                scoped = created;
                inserted = true;
            }
        }
        if (inserted) {
            try {
                plugin.onAttach(scoped);
            } catch (Exception e) {
                log.debug("Plugin '{}' onAttach skipped: {}", plugin.getName(), e.getMessage());
            }
        }
        return scoped;
    }

    private <T> T withContext(SitePlugin plugin, SiteContext context, Supplier<T> action) {
        ThreadLocalSiteContext scoped = attachScopedContext(plugin);
        SiteContext prev = scoped.push(context);
        try {
            return action.get();
        } finally {
            scoped.pop(prev);
        }
    }

    @Override
    public ActionResponse execute(String pluginName, TriggerEvent event, SiteContext context) {
        return invokeTriggerPlugin(resolvePlugin(pluginName, null, null, null, null), pluginName, event, context);
    }

    @Override
    public ActionResponse executeHook(PluginHook hook, TriggerEvent event, SiteContext context) {
        SitePlugin plugin = resolvePlugin(
                hook.pluginName(), hook.className(), hook.gitRepo(), hook.gitCommitHash(), hook.runtime());
        return invokeTriggerPlugin(plugin, hook.pluginName(), event, context);
    }

    @Override
    public EndpointResponse executeEndpoint(String pluginName, EndpointRequest request, SiteContext context) {
        return invokeEndpointPlugin(resolvePlugin(pluginName, null, null, null, null), pluginName, request, context);
    }

    @Override
    public EndpointResponse executeEndpoint(
            EndpointDefinition definition,
            EndpointRequest request,
            SiteContext context) {
        SitePlugin plugin = resolvePlugin(
                definition.pluginName(), null, definition.gitRepo(), definition.gitCommitHash(), definition.runtime());
        return invokeEndpointPlugin(plugin, definition.pluginName(), request, context);
    }

    @Override
    public DatasourceResponse executeDatasource(
            String pluginName,
            DatasourceRequest request,
            SiteContext context) {
        return invokeDatasourcePlugin(resolvePlugin(pluginName, null, null, null, null), pluginName, request, context);
    }

    @Override
    public DatasourceResponse executeDatasource(
            ProgrammaticDatasourceConfig config,
            DatasourceRequest request,
            SiteContext context) {
        SitePlugin plugin = resolvePlugin(
                config.pluginName(), null, config.gitRepo(), config.gitCommitHash(), config.runtime());
        return invokeDatasourcePlugin(plugin, config.pluginName(), request, context);
    }

    @Override
    public List<LookupOption> executeLookup(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            String datasourceId,
            String tableName,
            String columnName,
            Map<String, Object> params,
            SiteContext context) {
        SitePlugin plugin = resolvePlugin(pluginName, null, gitRepo, gitCommitHash, runtime);
        if (plugin == null) {
            throw new IllegalArgumentException("SitePlugin not found for lookup: " + pluginName);
        }
        List<LookupOption> options = withContext(plugin, context, () ->
                plugin.provideLookupOptions(
                        datasourceId, tableName, columnName, params == null ? Map.of() : params));
        return options == null ? List.of() : options;
    }

    @Override
    public DatasheetTypeResponse executeType(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            DatasheetTypeRequest request,
            SiteContext context) {
        SitePlugin plugin = resolvePlugin(pluginName, null, gitRepo, gitCommitHash, runtime);
        if (plugin == null) {
            return DatasheetTypeResponse.error(404, "SitePlugin not found: " + pluginName);
        }
        if (!(plugin instanceof DatasheetTypePlugin typePlugin)) {
            return DatasheetTypeResponse.error(400, "Plugin does not implement DatasheetTypePlugin: " + pluginName);
        }
        DatasheetTypeResponse response = withContext(typePlugin, context, () -> typePlugin.handleType(request));
        return response == null ? DatasheetTypeResponse.error(500, "DatasheetTypePlugin returned null response") : response;
    }

    @Override
    public FormEventResponse executeFormEvent(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            FormEventRequest request,
            SiteContext context) {
        SitePlugin plugin = resolvePlugin(pluginName, null, gitRepo, gitCommitHash, runtime);
        if (plugin == null) {
            return FormEventResponse.error(404, "SitePlugin not found: " + pluginName);
        }
        if (!(plugin instanceof FormCodeBehindPlugin formPlugin)) {
            return FormEventResponse.error(400, "Plugin does not implement FormCodeBehindPlugin: " + pluginName);
        }
        FormEventResponse response = withContext(formPlugin, context, () -> formPlugin.handleFormEvent(request));
        return response == null ? FormEventResponse.ok() : response;
    }

    @Override
    public List<Map<String, Object>> listDiscoveredFormPlugins() {
        java.util.LinkedHashMap<String, Map<String, Object>> byName = new java.util.LinkedHashMap<>();
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            for (Map<String, Object> m : cwm.listDiscoveredFormPlugins()) {
                if ("java".equalsIgnoreCase(String.valueOf(m.get("language")))) {
                    byName.put(String.valueOf(m.get("pluginName")), m);
                }
            }
        }
        for (SitePlugin plugin : plugins.values()) {
            if (plugin instanceof FormCodeBehindPlugin fp && !byName.containsKey(fp.getName())) {
                try {
                    FormEventResponse d = fp.handleFormEvent(
                            FormEventRequest.builder().eventType(FormEventRequest.EventType.DESCRIBE).build());
                    if (d == null) {
                        continue;
                    }
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("pluginName", fp.getName());
                    m.put("runtime", "jvm-inprocess");
                    m.put("description", d.getDescription() == null ? "" : d.getDescription());
                    m.put("supportedEvents", d.getSupportedEvents() == null ? List.of() : d.getSupportedEvents());
                    m.put("handlers", d.getHandlers() == null ? List.of() : d.getHandlers());
                    byName.put(fp.getName(), m);
                } catch (Exception e) {
                    log.warn("Failed describing form plugin '{}': {}", fp.getName(), e.getMessage());
                }
            }
        }
        return List.copyOf(byName.values());
    }

    @Override
    public ReportEventResponse executeReportEvent(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            ReportEventRequest request,
            SiteContext context) {
        SitePlugin plugin = resolvePlugin(pluginName, null, gitRepo, gitCommitHash, runtime);
        if (plugin == null) {
            return ReportEventResponse.error(404, "SitePlugin not found: " + pluginName);
        }
        if (!(plugin instanceof ReportCodeBehindPlugin reportPlugin)) {
            return ReportEventResponse.error(400, "Plugin does not implement ReportCodeBehindPlugin: " + pluginName);
        }
        ReportEventResponse response = withContext(reportPlugin, context, () -> reportPlugin.handleReportEvent(request));
        return response == null ? ReportEventResponse.ok() : response;
    }

    @Override
    public List<Map<String, Object>> listDiscoveredReportPlugins() {
        java.util.LinkedHashMap<String, Map<String, Object>> byName = new java.util.LinkedHashMap<>();
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            for (Map<String, Object> m : cwm.listDiscoveredReportPlugins()) {
                if ("java".equalsIgnoreCase(String.valueOf(m.get("language")))) {
                    byName.put(String.valueOf(m.get("pluginName")), m);
                }
            }
        }
        for (SitePlugin plugin : plugins.values()) {
            if (plugin instanceof ReportCodeBehindPlugin rp && !byName.containsKey(rp.getName())) {
                try {
                    ReportEventResponse d = rp.handleReportEvent(
                            ReportEventRequest.builder().eventType(ReportEventRequest.EventType.DESCRIBE).build());
                    if (d == null) {
                        continue;
                    }
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("pluginName", rp.getName());
                    m.put("runtime", "jvm-inprocess");
                    m.put("description", d.getDescription() == null ? "" : d.getDescription());
                    m.put("supportedEvents", d.getSupportedEvents() == null ? List.of() : d.getSupportedEvents());
                    m.put("handlers", d.getHandlers() == null ? List.of() : d.getHandlers());
                    byName.put(rp.getName(), m);
                } catch (Exception e) {
                    log.warn("Failed describing report plugin '{}': {}", rp.getName(), e.getMessage());
                }
            }
        }
        return List.copyOf(byName.values());
    }

    @Override
    public List<DatasheetTypeDefinition> listDiscoveredTypeDefinitions() {
        java.util.LinkedHashMap<String, DatasheetTypeDefinition> byName = new java.util.LinkedHashMap<>();
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            for (DatasheetTypeDefinition d : cwm.listDiscoveredTypeDefinitions()) {
                byName.put(d.name(), d);
            }
        }
        for (SitePlugin plugin : plugins.values()) {
            if (plugin instanceof DatasheetTypePlugin tp) {
                try {
                    List<DatasheetTypeDefinition> typeDefs = tp.getTypeDefinitions();
                    if (typeDefs == null) {
                        continue;
                    }
                    for (DatasheetTypeDefinition d : typeDefs) {
                        if (d != null) {
                            byName.putIfAbsent(d.name(), new DatasheetTypeDefinition(
                                    d.name(), d.baseType(), d.description(), d.defaultSqlType(),
                                    d.maxLength(), d.defaultValue(), d.pattern(), d.placeholder(),
                                    d.inputHint(), d.align(), false, true, tp.getName(),
                                    "jvm-inprocess", null, null, d.config(), d.shareable(),
                                    d.sourceSiteId(), d.sourceUri()));
                        }
                    }
                } catch (Exception e) {
                    log.warn("Failed discovering types from plugin '{}': {}", tp.getName(), e.getMessage());
                }
            }
        }
        return List.copyOf(byName.values());
    }

    @Override
    public List<String> listAvailablePlugins() {
        Set<String> names = new LinkedHashSet<>(plugins.keySet());
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            for (var comp : cwm.listLoadedComponents()) {
                if ("java".equalsIgnoreCase(comp.language())) {
                    names.add(comp.pluginName());
                }
            }
        }
        if (artifactService != null) {
            for (GitArtifactService.BuiltArtifact artifact : artifactService.listArtifacts()) {
                if ("jvm".equals(artifact.runtimeKind())) {
                    names.addAll(artifact.pluginNames());
                }
            }
        }
        artifactPlugins.values().forEach(map -> names.addAll(map.keySet()));
        return names.stream().sorted(String::compareToIgnoreCase).toList();
    }

    public Map<String, SitePlugin> ensureLoadedArtifact(GitArtifactService.BuiltArtifact artifact) {
        if (artifact == null || !"jvm".equals(artifact.runtimeKind())) {
            return Map.of();
        }
        return artifactPlugins.computeIfAbsent(artifact.artifactKey(), _ -> loadArtifactJars(artifact));
    }

    private static boolean isPinnedCommit(String gitCommitHash) {
        return gitCommitHash != null
                && !gitCommitHash.isBlank()
                && !"live".equalsIgnoreCase(gitCommitHash.trim());
    }

    private SitePlugin resolvePlugin(
            String pluginName,
            String className,
            String gitRepo,
            String gitCommitHash,
            String runtime) {
        boolean hasPinnedCommit = isPinnedCommit(gitCommitHash);
        boolean hasNonCodeGitRepo = gitRepo != null && !gitRepo.isBlank()
                && !"code".equalsIgnoreCase(gitRepo.trim());

        if (artifactService != null && (hasPinnedCommit || hasNonCodeGitRepo)) {
            String effectiveRepo = (gitRepo == null || gitRepo.isBlank()) ? "code" : gitRepo.trim();
            Optional<GitArtifactService.BuiltArtifact> builtOpt =
                    artifactService.resolveIfPinned(effectiveRepo, hasPinnedCommit ? gitCommitHash : null, runtime);
            if (builtOpt.isPresent()) {
                GitArtifactService.BuiltArtifact built = builtOpt.get();
                Map<String, SitePlugin> scoped = ensureLoadedArtifact(built);
                SitePlugin found = findInScope(scoped, pluginName, className);
                if (found != null) {
                    return found;
                }
            }
        }
        if (!hasPinnedCommit) {
            CodeWorkspaceManager cwm = this.codeWorkspaceManager;
            if (cwm != null) {
                SitePlugin live = cwm.resolveJavaPlugin(pluginName, className);
                if (live != null) {
                    return live;
                }
            }
        }
        SitePlugin direct = plugins.get(pluginName);
        if (direct != null) {
            return direct;
        }
        for (Map<String, SitePlugin> scoped : artifactPlugins.values()) {
            SitePlugin found = findInScope(scoped, pluginName, className);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static SitePlugin findInScope(Map<String, SitePlugin> scope, String pluginName, String className) {
        if (scope == null || scope.isEmpty()) {
            return null;
        }
        if (pluginName != null && scope.containsKey(pluginName)) {
            return scope.get(pluginName);
        }
        if (className != null && !className.isBlank()) {
            for (SitePlugin candidate : scope.values()) {
                if (candidate.getClass().getName().equals(className)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static final class ArtifactPluginClassLoader extends URLClassLoader {
        private static final List<String> PARENT_FIRST_PREFIXES = List.of(
                "java.",
                "javax.",
                "jdk.",
                "sun.",
                "org.reldb.datasheet.sdk.",
                "org.slf4j.",
                "com.fasterxml.jackson.");

        ArtifactPluginClassLoader(URL[] urls, ClassLoader parent) {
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

    private static List<String> readServiceClassesFromJar(Path jarPath) throws IOException {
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

    private Map<String, SitePlugin> loadArtifactJars(GitArtifactService.BuiltArtifact artifact) {
        Map<String, SitePlugin> loaded = new ConcurrentHashMap<>();
        URLClassLoader cl = null;
        try {
            List<Path> paths = artifact.artifactPaths();
            URL[] urls = new URL[paths.size()];
            Set<String> serviceClasses = new LinkedHashSet<>();
            for (int i = 0; i < paths.size(); i++) {
                urls[i] = paths.get(i).toUri().toURL();
                serviceClasses.addAll(readServiceClassesFromJar(paths.get(i)));
            }
            cl = new ArtifactPluginClassLoader(urls, SitePlugin.class.getClassLoader());
            for (String fqcn : serviceClasses) {
                Class<?> cls = Class.forName(fqcn, true, cl);
                if (SitePlugin.class.isAssignableFrom(cls)
                        && !cls.isInterface()
                        && !Modifier.isAbstract(cls.getModifiers())) {
                    SitePlugin p = (SitePlugin) cls.getDeclaredConstructor().newInstance();
                    loaded.put(p.getName(), p);
                    attachScopedContext(p);
                    log.info("Loaded in-process Git plugin '{}' from {}", p.getName(), artifact.artifactKey());
                }
            }
            URLClassLoader previous = artifactClassLoaders.put(artifact.artifactKey(), cl);
            if (previous != null) {
                try {
                    previous.close();
                } catch (IOException ignored) {
                }
            }
        } catch (Throwable e) {
            if (cl != null) {
                try {
                    cl.close();
                } catch (IOException ignored) {
                }
            }
            throw new IllegalStateException(
                    "Failed loading Git artifact '" + artifact.artifactKey() + "': " + e.getMessage(), e);
        }
        return loaded;
    }

    private ActionResponse invokeTriggerPlugin(
            SitePlugin plugin,
            String pluginName,
            TriggerEvent event,
            SiteContext context) {
        if (plugin == null) {
            return ActionResponse.reject("SitePlugin not found: " + pluginName);
        }
        ActionResponse resp = withContext(plugin, context, () -> plugin.handleTrigger(event));
        return resp == null ? ActionResponse.approve() : resp;
    }

    private EndpointResponse invokeEndpointPlugin(
            SitePlugin plugin,
            String pluginName,
            EndpointRequest request,
            SiteContext context) {
        if (plugin == null) {
            return EndpointResponse.error(404, "SitePlugin not found: " + pluginName);
        }
        if (!(plugin instanceof RestEndpointPlugin restPlugin)) {
            return EndpointResponse.error(400, "Plugin does not implement RestEndpointPlugin: " + pluginName);
        }
        EndpointResponse resp = withContext(restPlugin, context, () -> restPlugin.handleRequest(request));
        return resp == null ? EndpointResponse.error(500, "RestEndpointPlugin returned null response: " + pluginName) : resp;
    }

    private DatasourceResponse invokeDatasourcePlugin(
            SitePlugin plugin,
            String pluginName,
            DatasourceRequest request,
            SiteContext context) {
        if (plugin == null) {
            return DatasourceResponse.error(404, "SitePlugin not found: " + pluginName);
        }
        if (!(plugin instanceof DatasourcePlugin dsPlugin)) {
            return DatasourceResponse.error(400, "Plugin does not implement DatasourcePlugin: " + pluginName);
        }
        DatasourceResponse response = withContext(dsPlugin, context, () -> dsPlugin.handleDatasource(request));
        if (response == null) {
            return DatasourceResponse.error(500, "DatasourcePlugin returned null response: " + pluginName);
        }
        if (request.getOperation() == DatasourceRequest.Operation.LIST_TABLES
                && (response.getReadOnly() == null || response.getSupportsQuery() == null)) {
            return new DatasourceResponse(
                    response.getStatusCode(),
                    response.getError(),
                    response.getReadOnly() != null ? response.getReadOnly() : dsPlugin.isReadOnly(),
                    response.getSupportsQuery() != null ? response.getSupportsQuery() : dsPlugin.supportsQuery(),
                    response.getTables(),
                    response.getTableMetadata(),
                    response.getQueryResult(),
                    response.getRow(),
                    response.getAffected());
        }
        return response;
    }

    @Override
    public void close() {
        for (URLClassLoader cl : artifactClassLoaders.values()) {
            try {
                cl.close();
            } catch (IOException ignored) {
            }
        }
        artifactClassLoaders.clear();
        artifactPlugins.clear();
        pluginContexts.clear();
    }
}

