package org.reldb.datasheet.cell.engine.execution;

import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.cell.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.cell.sdk.DatasourceRequest;
import org.reldb.datasheet.cell.sdk.DatasourceResponse;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.FormEventRequest;
import org.reldb.datasheet.cell.sdk.FormEventResponse;
import org.reldb.datasheet.cell.sdk.LookupOption;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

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
    private final ContainerLogicExecutor containerExecutor;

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

    public void setCellApiBaseUrl(String cellApiBaseUrl) {
        this.containerExecutor.setCellApiBaseUrl(cellApiBaseUrl);
    }

    @Override
    public ActionResponse execute(String pluginName, TriggerEvent event, CellContext context) {
        return executeWithRuntime(null, null, null, pluginName, event, context);
    }

    @Override
    public ActionResponse executeHook(PluginHook hook, TriggerEvent event, CellContext context) {
        String runtime = normalizeTargetRuntime(hook.runtime());
        if ("python".equals(runtime) || "js".equals(runtime) || "jvm-container".equals(runtime)) {
            return containerExecutor.executeHook(hook, event, context);
        }
        return inProcessExecutor.executeHook(hook, event, context);
    }

    @Override
    public EndpointResponse executeEndpoint(String pluginName, EndpointRequest request, CellContext context) {
        if ("jvm-container".equals(defaultJvmRuntime) && workerPool.hasWorkers("jvm-container")) {
            return containerExecutor.executeEndpoint(pluginName, request, context);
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
            CellContext context) {
        String runtime = normalizeTargetRuntime(definition.runtime());
        if ("python".equals(runtime) || "js".equals(runtime) || "jvm-container".equals(runtime)) {
            return containerExecutor.executeEndpoint(definition, request, context);
        }
        return inProcessExecutor.executeEndpoint(definition, request, context);
    }

    @Override
    public DatasourceResponse executeDatasource(
            String pluginName,
            DatasourceRequest request,
            CellContext context) {
        if ("jvm-container".equals(defaultJvmRuntime) && workerPool.hasWorkers("jvm-container")) {
            return containerExecutor.executeDatasource(pluginName, request, context);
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
            CellContext context) {
        String runtime = normalizeTargetRuntime(config.runtime());
        if ("python".equals(runtime) || "js".equals(runtime) || "jvm-container".equals(runtime)) {
            return containerExecutor.executeDatasource(config, request, context);
        }
        if (config.gitRepo() != null && !config.gitRepo().isBlank()) {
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
            CellContext context) {
        String norm = normalizeTargetRuntime(runtime);
        if ("python".equals(norm) || "js".equals(norm) || "jvm-container".equals(norm)) {
            return containerExecutor.executeLookup(
                    pluginName, norm, gitRepo, gitCommitHash, datasourceId, tableName, columnName, params, context);
        }
        if (gitRepo != null && !gitRepo.isBlank()) {
            return inProcessExecutor.executeLookup(
                    pluginName, norm, gitRepo, gitCommitHash, datasourceId, tableName, columnName, params, context);
        }
        try {
            return inProcessExecutor.executeLookup(
                    pluginName, norm, null, null, datasourceId, tableName, columnName, params, context);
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
            CellContext context) {
        String runtime = normalizeTargetRuntime(requestedRuntime);
        if ("python".equals(runtime) || "js".equals(runtime) || "jvm-container".equals(runtime)) {
            return containerExecutor.executeHook(
                    createSyntheticHook(event, pluginName, gitRepo, gitCommitHash, runtime), event, context);
        }
        if (gitRepo != null && !gitRepo.isBlank()) {
            return inProcessExecutor.executeHook(
                    createSyntheticHook(event, pluginName, gitRepo, gitCommitHash, runtime), event, context);
        }
        ActionResponse res = inProcessExecutor.execute(pluginName, event, context);
        if (res.isRejected() && res.getReason() != null && res.getReason().startsWith("CellPlugin not found:")) {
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
        return new PluginHook(
                null, event.getDatasourceId(), event.getTableName(), event.getColumnName(),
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
            CellContext context) {
        String norm = normalizeTargetRuntime(runtime);
        if ("python".equals(norm) || "js".equals(norm) || "jvm-container".equals(norm)) {
            return containerExecutor.executeType(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        if (gitRepo != null && !gitRepo.isBlank()) {
            return inProcessExecutor.executeType(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        DatasheetTypeResponse inProc = inProcessExecutor.executeType(pluginName, norm, null, null, request, context);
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
            CellContext context) {
        String norm = normalizeTargetRuntime(runtime);
        if ("python".equals(norm) || "js".equals(norm) || "jvm-container".equals(norm)) {
            return containerExecutor.executeFormEvent(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        if (gitRepo != null && !gitRepo.isBlank()) {
            return inProcessExecutor.executeFormEvent(pluginName, norm, gitRepo, gitCommitHash, request, context);
        }
        FormEventResponse inProc = inProcessExecutor.executeFormEvent(pluginName, norm, null, null, request, context);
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
        for (Map<String, Object> m : inProcessExecutor.listDiscoveredFormPlugins()) {
            byName.put(String.valueOf(m.get("pluginName")), m);
        }
        for (Map<String, Object> m : containerExecutor.listDiscoveredFormPlugins()) {
            byName.putIfAbsent(String.valueOf(m.get("pluginName")), m);
        }
        return List.copyOf(byName.values());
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
