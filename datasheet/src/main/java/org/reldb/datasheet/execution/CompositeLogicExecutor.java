package org.reldb.datasheet.execution;

import lombok.Getter;
import lombok.Setter;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.sdk.DatasourceRequest;
import org.reldb.datasheet.sdk.DatasourceResponse;
import org.reldb.datasheet.sdk.EndpointRequest;
import org.reldb.datasheet.sdk.EndpointResponse;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.sdk.LookupOption;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;
import org.reldb.datasheet.sdk.TriggerEvent;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Polyglot {@link LogicExecutor} routing hook and endpoint invocations across
 * in-process JVM ({@code jvm-inprocess}), containerized JVM ({@code jvm-container}),
 * Python ({@code python}), and JavaScript/Node.js ({@code js}) worker runtimes.
 */
public class CompositeLogicExecutor implements LogicExecutor, Closeable {

    private final String defaultJvmRuntime;
    private final WorkerPoolRegistry workerPool;
    private final InProcessLogicExecutor inProcessExecutor;
    @Getter
    private final ContainerLogicExecutor containerExecutor;
    private volatile CodeWorkspaceManager codeWorkspaceManager;
    private volatile String javaDebugWorkerUrl;

    @FunctionalInterface
    public interface LastLivePayloadListener {
        void onInvocation(String pluginName, Map<String, Object> payload);
    }

    @Setter
    private volatile LastLivePayloadListener lastLivePayloadListener;

    private void recordPayload(String pluginName, Object requestObj) {
        LastLivePayloadListener listener = this.lastLivePayloadListener;
        if (listener == null || pluginName == null || requestObj == null) {
            return;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = org.reldb.datasheet.api.JsonSupport.MAPPER.convertValue(requestObj, Map.class);
            listener.onInvocation(pluginName, map);
        } catch (Exception ignored) {
        }
    }

    public CompositeLogicExecutor(
            String defaultJvmRuntime,
            WorkerPoolRegistry workerPool,
            GitArtifactService artifactService) {
        this.defaultJvmRuntime = (defaultJvmRuntime == null || defaultJvmRuntime.isBlank())
                ? "jvm-inprocess"
                : defaultJvmRuntime;
        this.workerPool = workerPool;
        if ("jvm-container".equals(this.defaultJvmRuntime) && artifactService != null) {
            artifactService.setAllowInProcessDiscovery(false);
        }
        this.inProcessExecutor = new InProcessLogicExecutor(artifactService);
        this.containerExecutor = new ContainerLogicExecutor(
                "jvm-container", workerPool, artifactService);
    }

    public void setWorkerSecret(String workerSecret) {
        this.containerExecutor.setWorkerSecret(workerSecret);
    }

    public void setSiteApiBaseUrl(String siteApiBaseUrl) {
        this.containerExecutor.setSiteApiBaseUrl(siteApiBaseUrl);
    }

    public void setCodeWorkspaceManager(CodeWorkspaceManager codeWorkspaceManager) {
        this.codeWorkspaceManager = codeWorkspaceManager;
        this.inProcessExecutor.setCodeWorkspaceManager(codeWorkspaceManager);
        this.containerExecutor.setCodeWorkspaceManager(codeWorkspaceManager);
    }

    public void setLocalWorkerManager(LocalWorkerManager localWorkerManager) {
        this.containerExecutor.setLocalWorkerManager(localWorkerManager);
    }

    public void setJavaDebugWorkerUrl(String baseUrl) {
        this.javaDebugWorkerUrl = (baseUrl == null || baseUrl.isBlank()) ? null : baseUrl.trim();
        this.containerExecutor.setJavaDebugWorkerBaseUrl(this.javaDebugWorkerUrl);
    }

    public void setDebugTimeoutExtendedPredicate(java.util.function.Predicate<String> predicate) {
        this.containerExecutor.setDebugTimeoutExtendedPredicate(predicate);
    }

    private boolean shouldRouteToJavaDebugWorker(
            String runtime,
            String pluginName,
            String gitRepo,
            String gitCommitHash) {
        if (this.javaDebugWorkerUrl == null) {
            return false;
        }
        if (!"jvm-inprocess".equals(runtime) || isPinnedArtifact(gitRepo, gitCommitHash)) {
            return false;
        }
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        return cwm != null && cwm.hasLiveJavaPlugin(pluginName);
    }

    private static PluginHook copyHookForJavaDebug(PluginHook hook) {
        return new PluginHook(
                hook.hookId(), hook.datasourceId(), hook.tableName(), hook.columnName(),
                hook.pluginName(), hook.className(), hook.gitRepo(), hook.gitCommitHash(), "jvm-debug");
    }

    private static EndpointDefinition copyEndpointForJavaDebug(EndpointDefinition def) {
        return new EndpointDefinition(
                def.endpointId(), def.method(), def.pathTemplate(), def.handlerKind(), def.pluginName(),
                def.datasourceId(), def.tableName(), def.sqlTemplate(), def.defaultParams(),
                def.gitRepo(), def.gitCommitHash(), "jvm-debug", def.description(),
                def.requestSchema(), def.responseSchema(), def.enabled(), def.managedByGit());
    }

    private static ProgrammaticDatasourceConfig copyProgForJavaDebug(ProgrammaticDatasourceConfig cfg) {
        return new ProgrammaticDatasourceConfig(
                cfg.id(), cfg.pluginName(), "jvm-debug", cfg.gitRepo(), cfg.gitCommitHash(),
                cfg.readOnly(), cfg.supportsQuery(), cfg.description(), cfg.config());
    }

    @Override
    public ActionResponse execute(String pluginName, TriggerEvent event, SiteContext context) {
        return executeWithRuntime(null, null, null, pluginName, event, context);
    }

    @Override
    public ActionResponse executeHook(PluginHook hook, TriggerEvent event, SiteContext context) {
        recordPayload(hook.pluginName(), event);
        String runtime = normalizeHookOrBindingRuntime(hook.runtime(), hook.pluginName(), hook.gitRepo(), hook.gitCommitHash());
        if (shouldRouteToJavaDebugWorker(runtime, hook.pluginName(), hook.gitRepo(), hook.gitCommitHash())) {
            return containerExecutor.executeHook(copyHookForJavaDebug(hook), event, context);
        }
        if ("python".equals(runtime) || "js".equals(runtime) || "jvm-container".equals(runtime)) {
            return containerExecutor.executeHook(hook, event, context);
        }
        return inProcessExecutor.executeHook(hook, event, context);
    }

    @Override
    public EndpointResponse executeEndpoint(String pluginName, EndpointRequest request, SiteContext context) {
        if ("jvm-container".equals(defaultJvmRuntime) && workerPool.hasWorkers("jvm-container")) {
            return containerExecutor.executeEndpoint(pluginName, request, context);
        }
        if (shouldRouteToJavaDebugWorker(defaultJvmRuntime, pluginName, null, null)) {
            EndpointDefinition synthetic = new EndpointDefinition(
                    null, request.getMethod(), request.getPath(),
                    EndpointDefinition.HandlerKind.PLUGIN, pluginName,
                    request.getDatasourceId(), null, null, null,
                    null, null, "jvm-debug", null, null, null, true, false);
            return containerExecutor.executeEndpoint(synthetic, request, context);
        }
        EndpointResponse inProc = inProcessExecutor.executeEndpoint(pluginName, request, context);
        if (inProc.getStatusCode() != 404) {
            return inProc;
        }
        for (String rt : List.of("python", "js", "jvm-container")) {
            if (workerPool.hasWorkers(rt) && containerExecutor.listPluginsForRuntime(rt).contains(pluginName)) {
                EndpointDefinition synthetic = new EndpointDefinition(
                        null, request.getMethod(), request.getPath(),
                        EndpointDefinition.HandlerKind.PLUGIN, pluginName,
                        request.getDatasourceId(), null, null, null,
                        null, null, rt, null, null, null, true, false);
                return containerExecutor.executeEndpoint(synthetic, request, context);
            }
        }
        return inProc;
    }

    @Override
    public EndpointResponse executeEndpoint(
            EndpointDefinition definition,
            EndpointRequest request,
            SiteContext context) {
        recordPayload(definition.pluginName(), request);
        String runtime = normalizeHookOrBindingRuntime(
                definition.runtime(), definition.pluginName(), definition.gitRepo(), definition.gitCommitHash());
        if (shouldRouteToJavaDebugWorker(runtime, definition.pluginName(), definition.gitRepo(), definition.gitCommitHash())) {
            return containerExecutor.executeEndpoint(copyEndpointForJavaDebug(definition), request, context);
        }
        if ("python".equals(runtime) || "js".equals(runtime) || "jvm-container".equals(runtime)) {
            return containerExecutor.executeEndpoint(definition, request, context);
        }
        return inProcessExecutor.executeEndpoint(definition, request, context);
    }

    @Override
    public DatasourceResponse executeDatasource(
            String pluginName,
            DatasourceRequest request,
            SiteContext context) {
        if ("jvm-container".equals(defaultJvmRuntime) && workerPool.hasWorkers("jvm-container")) {
            return containerExecutor.executeDatasource(pluginName, request, context);
        }
        if (shouldRouteToJavaDebugWorker(defaultJvmRuntime, pluginName, null, null)) {
            ProgrammaticDatasourceConfig synthetic = new ProgrammaticDatasourceConfig(
                    "_synthetic", pluginName, "jvm-debug", null, null, false, null, null, request.getConfig());
            return containerExecutor.executeDatasource(synthetic, request, context);
        }
        DatasourceResponse inProc = inProcessExecutor.executeDatasource(pluginName, request, context);
        if (inProc.getStatusCode() != 404) {
            return inProc;
        }
        for (String rt : List.of("python", "js", "jvm-container")) {
            if (workerPool.hasWorkers(rt) && containerExecutor.listPluginsForRuntime(rt).contains(pluginName)) {
                ProgrammaticDatasourceConfig synthetic = new ProgrammaticDatasourceConfig(
                        "_synthetic", pluginName, rt, null, null, false, null, null, request.getConfig());
                return containerExecutor.executeDatasource(synthetic, request, context);
            }
        }
        return inProc;
    }

    @Override
    public DatasourceResponse executeDatasource(
            ProgrammaticDatasourceConfig config,
            DatasourceRequest request,
            SiteContext context) {
        String runtime = normalizeHookOrBindingRuntime(
                config.runtime(), config.pluginName(), config.gitRepo(), config.gitCommitHash());
        if (shouldRouteToJavaDebugWorker(runtime, config.pluginName(), config.gitRepo(), config.gitCommitHash())) {
            return containerExecutor.executeDatasource(copyProgForJavaDebug(config), request, context);
        }
        if ("python".equals(runtime) || "js".equals(runtime) || "jvm-container".equals(runtime)) {
            return containerExecutor.executeDatasource(config, request, context);
        }
        if (isPinnedArtifact(config.gitRepo(), config.gitCommitHash())) {
            return inProcessExecutor.executeDatasource(config, request, context);
        }
        DatasourceResponse inProc = inProcessExecutor.executeDatasource(config, request, context);
        if (inProc.getStatusCode() != 404 || (config.runtime() != null && !config.runtime().isBlank()
                && !"jvm-inprocess".equalsIgnoreCase(config.runtime()))) {
            return inProc;
        }
        for (String rt : List.of("python", "js", "jvm-container")) {
            if (workerPool.hasWorkers(rt) && containerExecutor.listPluginsForRuntime(rt).contains(config.pluginName())) {
                ProgrammaticDatasourceConfig routed = new ProgrammaticDatasourceConfig(
                        config.id(), config.pluginName(), rt, config.gitRepo(), config.gitCommitHash(),
                        config.readOnly(), config.supportsQuery(), config.description(), config.config());
                return containerExecutor.executeDatasource(routed, request, context);
            }
        }
        return inProc;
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
        String norm = normalizeHookOrBindingRuntime(runtime, pluginName, gitRepo, gitCommitHash);
        if (shouldRouteToJavaDebugWorker(norm, pluginName, gitRepo, gitCommitHash)) {
            return containerExecutor.executeLookup(
                    pluginName, "jvm-debug", gitRepo, gitCommitHash, datasourceId, tableName, columnName, params, context);
        }
        if ("python".equals(norm) || "js".equals(norm) || "jvm-container".equals(norm)) {
            return containerExecutor.executeLookup(
                    pluginName, norm, gitRepo, gitCommitHash, datasourceId, tableName, columnName, params, context);
        }
        if (isPinnedArtifact(gitRepo, gitCommitHash)) {
            return inProcessExecutor.executeLookup(
                    pluginName, norm, gitRepo, gitCommitHash, datasourceId, tableName, columnName, params, context);
        }
        try {
            return inProcessExecutor.executeLookup(
                    pluginName, norm, gitRepo, gitCommitHash, datasourceId, tableName, columnName, params, context);
        } catch (IllegalArgumentException notFoundInProc) {
            for (String rt : List.of("python", "js", "jvm-container")) {
                if (workerPool.hasWorkers(rt) && containerExecutor.listPluginsForRuntime(rt).contains(pluginName)) {
                    return containerExecutor.executeLookup(
                            pluginName, rt, null, null, datasourceId, tableName, columnName, params, context);
                }
            }
            throw notFoundInProc;
        }
    }

    public ActionResponse executeWithRuntime(
            String requestedRuntime,
            String gitRepo,
            String gitCommitHash,
            String pluginName,
            TriggerEvent event,
            SiteContext context) {
        String runtime = normalizeHookOrBindingRuntime(requestedRuntime, pluginName, gitRepo, gitCommitHash);
        if (shouldRouteToJavaDebugWorker(runtime, pluginName, gitRepo, gitCommitHash)) {
            return containerExecutor.executeHook(
                    createSyntheticHook(event, pluginName, gitRepo, gitCommitHash, "jvm-debug"), event, context);
        }
        if ("python".equals(runtime) || "js".equals(runtime) || "jvm-container".equals(runtime)) {
            return containerExecutor.executeHook(
                    createSyntheticHook(event, pluginName, gitRepo, gitCommitHash, runtime), event, context);
        }
        if (isPinnedArtifact(gitRepo, gitCommitHash)) {
            return inProcessExecutor.executeHook(
                    createSyntheticHook(event, pluginName, gitRepo, gitCommitHash, runtime), event, context);
        }
        ActionResponse res = inProcessExecutor.execute(pluginName, event, context);
        if (res.isRejected() && res.getReason() != null && res.getReason().startsWith("SitePlugin not found:")) {
            for (String rt : List.of("python", "js", "jvm-container")) {
                if (workerPool.hasWorkers(rt) && containerExecutor.listPluginsForRuntime(rt).contains(pluginName)) {
                    return containerExecutor.executeHook(
                            createSyntheticHook(event, pluginName, null, null, rt), event, context);
                }
            }
        }
        return res;
    }

    private static PluginHook createSyntheticHook(
            TriggerEvent event,
            String pluginName,
            String gitRepo,
            String gitCommitHash,
            String runtime) {
        String dsId = (event.getDatasourceId() == null || event.getDatasourceId().isBlank())
                ? "_debug"
                : event.getDatasourceId();
        String tbl = (event.getTableName() == null || event.getTableName().isBlank())
                ? "_debug"
                : event.getTableName();
        return new PluginHook(
                null, dsId, tbl, event.getColumnName(),
                pluginName, null, gitRepo, gitCommitHash, runtime);
    }

    public Map<String, Object> loadBuiltArtifact(GitArtifactService.BuiltArtifact artifact, String targetRuntime) {
        String effectiveRuntime = (targetRuntime != null && !targetRuntime.isBlank())
                ? targetRuntime
                : artifact.runtimeKind();
        String norm = normalizeTargetRuntime(effectiveRuntime);
        if ("jvm-inprocess".equals(norm)) {
            inProcessExecutor.ensureLoadedArtifact(artifact);
            return Map.of(
                    "artifactKey", artifact.artifactKey(),
                    "runtime", "jvm-inprocess",
                    "plugins", artifact.pluginNames());
        }
        return containerExecutor.pushArtifactToWorkers(artifact, norm);
    }

    @Override
    public List<String> listAvailablePlugins() {
        Set<String> all = new LinkedHashSet<>();
        if ("jvm-container".equals(defaultJvmRuntime) && workerPool.hasWorkers("jvm-container")) {
            all.addAll(containerExecutor.listPluginsForRuntime("jvm-container"));
        } else {
            all.addAll(inProcessExecutor.listAvailablePlugins());
            if (workerPool.hasWorkers("jvm-container")) {
                all.addAll(containerExecutor.listPluginsForRuntime("jvm-container"));
            }
        }
        for (String rt : List.of("python", "js")) {
            if (workerPool.hasWorkers(rt)) {
                all.addAll(containerExecutor.listPluginsForRuntime(rt));
            }
        }
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            for (var comp : cwm.listLoadedComponents()) {
                all.add(comp.pluginName());
            }
        }
        return all.stream().sorted(String::compareToIgnoreCase).toList();
    }

    @Override
    public List<Map<String, Object>> listPluginDescriptors() {
        Map<String, String> byName = new LinkedHashMap<>();
        if ("jvm-container".equals(defaultJvmRuntime) && workerPool.hasWorkers("jvm-container")) {
            for (String p : containerExecutor.listPluginsForRuntime("jvm-container")) {
                byName.put(p, "jvm-container");
            }
        } else {
            for (String p : inProcessExecutor.listAvailablePlugins()) {
                byName.put(p, "jvm-inprocess");
            }
            if (workerPool.hasWorkers("jvm-container")) {
                for (String p : containerExecutor.listPluginsForRuntime("jvm-container")) {
                    byName.putIfAbsent(p, "jvm-container");
                }
            }
        }
        for (String rt : List.of("python", "js")) {
            if (workerPool.hasWorkers(rt)) {
                for (String p : containerExecutor.listPluginsForRuntime(rt)) {
                    byName.put(p, rt);
                }
            }
        }
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            for (var comp : cwm.listLoadedComponents()) {
                byName.put(comp.pluginName(), comp.runtime());
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        byName.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(String::compareToIgnoreCase))
                .forEach(e -> out.add(Map.of("pluginName", e.getKey(), "runtime", e.getValue())));
        return out;
    }

    @Override
    public DatasheetTypeResponse executeType(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            DatasheetTypeRequest request,
            SiteContext context) {
        String norm = normalizeHookOrBindingRuntime(runtime, pluginName, gitRepo, gitCommitHash);
        if (request.getOperation() != DatasheetTypeRequest.Operation.DESCRIBE
                && shouldRouteToJavaDebugWorker(norm, pluginName, gitRepo, gitCommitHash)) {
            return containerExecutor.executeType(pluginName, "jvm-debug", gitRepo, gitCommitHash, request, context);
        }
        if ("python".equals(norm) || "js".equals(norm) || "jvm-container".equals(norm)) {
            return containerExecutor.executeType(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        if (isPinnedArtifact(gitRepo, gitCommitHash)) {
            return inProcessExecutor.executeType(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        DatasheetTypeResponse inProc = inProcessExecutor.executeType(pluginName, norm, gitRepo, gitCommitHash, request, context);
        if (inProc.getStatusCode() != 404) {
            return inProc;
        }
        for (String rt : List.of("python", "js", "jvm-container")) {
            if (workerPool.hasWorkers(rt) && containerExecutor.listPluginsForRuntime(rt).contains(pluginName)) {
                return containerExecutor.executeType(pluginName, rt, null, null, request, context);
            }
        }
        return inProc;
    }

    @Override
    public FormEventResponse executeFormEvent(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            FormEventRequest request,
            SiteContext context) {
        if (request.getEventType() != FormEventRequest.EventType.DESCRIBE) {
            recordPayload(pluginName, request);
        }
        String norm = normalizeHookOrBindingRuntime(runtime, pluginName, gitRepo, gitCommitHash);
        if (request.getEventType() != FormEventRequest.EventType.DESCRIBE
                && shouldRouteToJavaDebugWorker(norm, pluginName, gitRepo, gitCommitHash)) {
            return containerExecutor.executeFormEvent(pluginName, "jvm-debug", gitRepo, gitCommitHash, request, context);
        }
        if ("python".equals(norm) || "js".equals(norm) || "jvm-container".equals(norm)) {
            return containerExecutor.executeFormEvent(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        if (isPinnedArtifact(gitRepo, gitCommitHash)) {
            return inProcessExecutor.executeFormEvent(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        FormEventResponse inProc = inProcessExecutor.executeFormEvent(pluginName, norm, gitRepo, gitCommitHash, request, context);
        if (inProc.getStatusCode() != 404) {
            return inProc;
        }
        for (String rt : List.of("python", "js", "jvm-container")) {
            if (workerPool.hasWorkers(rt) && containerExecutor.listPluginsForRuntime(rt).contains(pluginName)) {
                return containerExecutor.executeFormEvent(pluginName, rt, null, null, request, context);
            }
        }
        return inProc;
    }

    @Override
    public List<Map<String, Object>> listDiscoveredFormPlugins() {
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            for (Map<String, Object> m : cwm.listDiscoveredFormPlugins()) {
                byName.put(String.valueOf(m.get("pluginName")), m);
            }
        }
        for (Map<String, Object> m : inProcessExecutor.listDiscoveredFormPlugins()) {
            byName.putIfAbsent(String.valueOf(m.get("pluginName")), m);
        }
        for (Map<String, Object> m : containerExecutor.listDiscoveredFormPlugins()) {
            byName.putIfAbsent(String.valueOf(m.get("pluginName")), m);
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
        if (request.getEventType() != ReportEventRequest.EventType.DESCRIBE) {
            recordPayload(pluginName, request);
        }
        String norm = normalizeHookOrBindingRuntime(runtime, pluginName, gitRepo, gitCommitHash);
        if (request.getEventType() != ReportEventRequest.EventType.DESCRIBE
                && shouldRouteToJavaDebugWorker(norm, pluginName, gitRepo, gitCommitHash)) {
            return containerExecutor.executeReportEvent(pluginName, "jvm-debug", gitRepo, gitCommitHash, request, context);
        }
        if ("python".equals(norm) || "js".equals(norm) || "jvm-container".equals(norm)) {
            return containerExecutor.executeReportEvent(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        if (isPinnedArtifact(gitRepo, gitCommitHash)) {
            return inProcessExecutor.executeReportEvent(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        ReportEventResponse inProc = inProcessExecutor.executeReportEvent(pluginName, norm, gitRepo, gitCommitHash, request, context);
        if (inProc.getStatusCode() != 404) {
            return inProc;
        }
        for (String rt : List.of("python", "js", "jvm-container")) {
            if (workerPool.hasWorkers(rt) && containerExecutor.listPluginsForRuntime(rt).contains(pluginName)) {
                return containerExecutor.executeReportEvent(pluginName, rt, null, null, request, context);
            }
        }
        return inProc;
    }

    @Override
    public List<Map<String, Object>> listDiscoveredReportPlugins() {
        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            for (Map<String, Object> m : cwm.listDiscoveredReportPlugins()) {
                byKey.put(m.get("pluginName") + "@" + m.get("runtime"), m);
            }
        }
        for (Map<String, Object> m : inProcessExecutor.listDiscoveredReportPlugins()) {
            byKey.putIfAbsent(m.get("pluginName") + "@" + m.get("runtime"), m);
        }
        for (Map<String, Object> m : containerExecutor.listDiscoveredReportPlugins()) {
            byKey.putIfAbsent(m.get("pluginName") + "@" + m.get("runtime"), m);
        }
        return List.copyOf(byKey.values());
    }

    @Override
    public List<DatasheetTypeDefinition> listDiscoveredTypeDefinitions() {
        Map<String, DatasheetTypeDefinition> byName = new LinkedHashMap<>();
        if (!("jvm-container".equals(defaultJvmRuntime) && workerPool.hasWorkers("jvm-container"))) {
            for (DatasheetTypeDefinition def : inProcessExecutor.listDiscoveredTypeDefinitions()) {
                byName.put(def.name(), def);
            }
        }
        for (DatasheetTypeDefinition def : containerExecutor.listDiscoveredTypeDefinitions()) {
            byName.putIfAbsent(def.name(), def);
        }
        return List.copyOf(byName.values());
    }

    private static boolean isPinnedCommit(String gitCommitHash) {
        return gitCommitHash != null
                && !gitCommitHash.isBlank()
                && !"live".equalsIgnoreCase(gitCommitHash.trim());
    }

    private static boolean isPinnedArtifact(String gitRepo, String gitCommitHash) {
        return isPinnedCommit(gitCommitHash)
                || (gitRepo != null && !gitRepo.isBlank() && !"code".equalsIgnoreCase(gitRepo.trim()));
    }

    private String normalizeHookOrBindingRuntime(String requested, String pluginName, String gitRepo, String gitCommitHash) {
        if ((requested == null || requested.isBlank())
                && !isPinnedCommit(gitCommitHash)
                && (gitRepo == null || gitRepo.isBlank() || "code".equalsIgnoreCase(gitRepo.trim()))) {
            CodeWorkspaceManager cwm = this.codeWorkspaceManager;
            if (cwm != null) {
                var liveRt = cwm.resolveRuntimeForPlugin(pluginName);
                if (liveRt.isPresent()) {
                    return liveRt.get();
                }
            }
        }
        return normalizeTargetRuntime(requested);
    }

    private String normalizeTargetRuntime(String requested) {
        if (requested == null || requested.isBlank()) {
            return defaultJvmRuntime;
        }
        String lower = requested.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("python")) {
            return "python";
        }
        if (lower.equals("js") || lower.contains("javascript") || lower.contains("node") || lower.equals("ds-runtime-js")) {
            return "js";
        }
        if (lower.contains("container")) {
            return "jvm-container";
        }
        if (lower.contains("inprocess")) {
            if ("jvm-container".equals(defaultJvmRuntime)) {
                throw new SecurityException("In-process JVM plugin execution is disabled in container runtime mode");
            }
            return "jvm-inprocess";
        }
        return defaultJvmRuntime;
    }

    @Override
    public void close() {
        inProcessExecutor.close();
        containerExecutor.close();
    }
}
