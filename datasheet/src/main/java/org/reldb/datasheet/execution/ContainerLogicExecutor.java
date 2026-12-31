package org.reldb.datasheet.execution;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.iam.IamContext;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.util.UrlPathSupport;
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
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Delegates {@link org.reldb.datasheet.sdk.SitePlugin} and
 * {@link org.reldb.datasheet.sdk.RestEndpointPlugin} execution over HTTP(S)
 * to isolated container/polyglot worker pools ({@code ds-runtime-jvm},
 * {@code ds-runtime-python}, {@code ds-runtime-js}).
 */
@Slf4j
public class ContainerLogicExecutor implements LogicExecutor, Closeable {

    private final String defaultRuntime;
    private final WorkerPoolRegistry workerPool;
    private final GitArtifactService artifactService;
    private final HttpClient httpClient;
    @lombok.Setter
    private volatile String siteApiBaseUrl;
    @lombok.Setter
    private volatile String workerSecret;
    @lombok.Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;
    @lombok.Setter
    private volatile LocalWorkerManager localWorkerManager;
    @lombok.Setter
    private volatile String javaDebugWorkerBaseUrl;
    @lombok.Setter
    private volatile java.util.function.Predicate<String> debugTimeoutExtendedPredicate;

    public ContainerLogicExecutor(String workerBaseUrl) {
        this("jvm-container", createSinglePool(workerBaseUrl), null);
    }

    public ContainerLogicExecutor(
            String defaultRuntime,
            WorkerPoolRegistry workerPool,
            GitArtifactService artifactService) {
        this.defaultRuntime = WorkerPoolRegistry.normalizeRuntime(defaultRuntime);
        this.workerPool = workerPool;
        this.artifactService = artifactService;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    private static WorkerPoolRegistry createSinglePool(String workerBaseUrl) {
        WorkerPoolRegistry reg = new WorkerPoolRegistry();
        reg.registerCsv("jvm-container", workerBaseUrl);
        return reg;
    }

    @Override
    public ActionResponse execute(String pluginName, TriggerEvent event, SiteContext context) {
        return invokeTrigger(defaultRuntime, pluginName, null, null, event, isDryRun(context));
    }

    @Override
    public ActionResponse executeHook(PluginHook hook, TriggerEvent event, SiteContext context) {
        String runtime = resolveEffectiveRuntime(hook.runtime());
        return invokeTrigger(runtime, hook.pluginName(), hook.gitRepo(), hook.gitCommitHash(), event, isDryRun(context));
    }

    @Override
    public EndpointResponse executeEndpoint(String pluginName, EndpointRequest request, SiteContext context) {
        return invokeEndpoint(defaultRuntime, pluginName, null, null, request, isDryRun(context));
    }

    @Override
    public EndpointResponse executeEndpoint(
            EndpointDefinition definition,
            EndpointRequest request,
            SiteContext context) {
        String runtime = resolveEffectiveRuntime(definition.runtime());
        return invokeEndpoint(
                runtime,
                definition.pluginName(),
                definition.gitRepo(),
                definition.gitCommitHash(),
                request,
                isDryRun(context));
    }

    @Override
    public DatasourceResponse executeDatasource(
            String pluginName,
            DatasourceRequest request,
            SiteContext context) {
        return invokeDatasource(defaultRuntime, pluginName, null, null, request, isDryRun(context));
    }

    @Override
    public DatasourceResponse executeDatasource(
            ProgrammaticDatasourceConfig config,
            DatasourceRequest request,
            SiteContext context) {
        String runtime = resolveEffectiveRuntime(config.runtime());
        return invokeDatasource(
                runtime,
                config.pluginName(),
                config.gitRepo(),
                config.gitCommitHash(),
                request,
                isDryRun(context));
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
        String effectiveRuntime = resolveEffectiveRuntime(runtime);
        Map<String, String> qp = new LinkedHashMap<>();
        qp.put("datasourceId", datasourceId == null ? "" : datasourceId);
        qp.put("tableName", tableName == null ? "" : tableName);
        qp.put("columnName", columnName == null ? "" : columnName);
        if (params != null) {
            params.forEach((k, v) -> {
                if (v != null) qp.put(k, String.valueOf(v));
            });
        }
        EndpointRequest req = EndpointRequest.builder()
                .method("GET")
                .path("/lookup")
                .datasourceId(datasourceId)
                .queryParams(qp)
                .build();
        EndpointResponse epResp = invokeEndpoint(effectiveRuntime, pluginName, gitRepo, gitCommitHash, req, isDryRun(context));
        if (epResp.getStatusCode() < 400 && epResp.getBody() != null) {
            List<LookupOption> parsed = parseLookupOptionsBody(epResp.getBody());
            if (!parsed.isEmpty()) {
                return parsed;
            }
        }

        // Fallback: invoke trigger with UPDATE/INSERT metadata convention for polyglot handleTrigger scripts
        TriggerEvent event = TriggerEvent.builder()
                .eventType(TriggerEvent.EventType.UPDATE)
                .datasourceId(datasourceId)
                .tableName(tableName)
                .columnName(columnName)
                .row(params == null ? Map.of() : params)
                .newValue("LOOKUP")
                .build();
        ActionResponse ar = invokeTrigger(effectiveRuntime, pluginName, gitRepo, gitCommitHash, event, isDryRun(context));
        if (ar.getMetadata() != null && ar.getMetadata().get("options") != null) {
            return parseLookupOptionsBody(ar.getMetadata().get("options"));
        }
        if (ar.getModifiedValue() != null) {
            return parseLookupOptionsBody(ar.getModifiedValue());
        }
        return List.of();
    }

    private List<LookupOption> parseLookupOptionsBody(Object body) {
        if (body instanceof Map<?, ?> map && map.get("options") != null) {
            body = map.get("options");
        }
        if (!(body instanceof List<?> list)) {
            return List.of();
        }
        java.util.ArrayList<LookupOption> out = new java.util.ArrayList<>();
        for (Object item : list) {
            if (item instanceof LookupOption opt) {
                out.add(opt);
            } else if (item instanceof Map<?, ?> m) {
                Object val = m.containsKey("value") ? m.get("value") : m.get("id");
                Object lbl = m.get("label");
                Map<String, Object> extra = new LinkedHashMap<>();
                if (m.get("values") instanceof Map<?, ?> vm) {
                    vm.forEach((k, v) -> extra.put(String.valueOf(k), v));
                }
                if (val != null) {
                    out.add(new LookupOption(val, lbl != null ? String.valueOf(lbl) : String.valueOf(val), extra));
                }
            } else if (item != null) {
                out.add(new LookupOption(item, String.valueOf(item)));
            }
        }
        return out;
    }

    @Override
    public List<String> listAvailablePlugins() {
        return listPluginsForRuntime(defaultRuntime);
    }

    public List<String> listPluginsForRuntime(String runtime) {
        Set<String> names = new LinkedHashSet<>();
        for (WorkerPoolRegistry.WorkerNode node : workerPool.listWorkers(runtime)) {
            names.addAll(fetchWorkerNames(node.baseUrl(), "plugins"));
        }
        return names.stream().sorted(String::compareToIgnoreCase).toList();
    }

    @Override
    public DatasheetTypeResponse executeType(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            DatasheetTypeRequest request,
            SiteContext context) {
        return postToWorker(
                resolveEffectiveRuntime(runtime), "/type/", pluginName, gitRepo, gitCommitHash,
                request, DatasheetTypeResponse.class, DatasheetTypeResponse::error, false, isDryRun(context));
    }

    @Override
    public List<DatasheetTypeDefinition> listDiscoveredTypeDefinitions() {
        List<DatasheetTypeDefinition> out = new java.util.ArrayList<>();
        for (String rt : List.of("jvm-container", "python", "js")) {
            for (WorkerPoolRegistry.WorkerNode node : workerPool.listWorkers(rt)) {
                for (String pluginName : fetchWorkerNames(node.baseUrl(), "typePlugins")) {
                    DatasheetTypeResponse resp = executeType(
                            pluginName, rt, null, null,
                            DatasheetTypeRequest.builder().operation(DatasheetTypeRequest.Operation.DESCRIBE).build(),
                            null);
                    if (resp != null && resp.isSuccess()) {
                        List<DatasheetTypeDefinition> defs = resp.getDefinitions() != null && !resp.getDefinitions().isEmpty()
                                ? resp.getDefinitions()
                                : (resp.getDefinition() != null ? List.of(resp.getDefinition()) : List.of());
                        for (DatasheetTypeDefinition d : defs) {
                            if (d != null) {
                                out.add(new DatasheetTypeDefinition(
                                        d.name(), d.baseType(), d.description(), d.defaultSqlType(),
                                        d.maxLength(), d.defaultValue(), d.pattern(), d.placeholder(),
                                        d.inputHint(), d.align(), false, true, pluginName, rt,
                                        null, null, d.config(), d.shareable(), d.sourceSiteId(), d.sourceUri()));
                            }
                        }
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    @Override
    public FormEventResponse executeFormEvent(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            FormEventRequest request,
            SiteContext context) {
        return postToWorker(
                resolveEffectiveRuntime(runtime), "/form/", pluginName, gitRepo, gitCommitHash,
                request, FormEventResponse.class, FormEventResponse::error, false, isDryRun(context));
    }

    @Override
    public List<Map<String, Object>> listDiscoveredFormPlugins() {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (String rt : List.of("jvm-container", "python", "js")) {
            for (WorkerPoolRegistry.WorkerNode node : workerPool.listWorkers(rt)) {
                for (String pluginName : fetchWorkerNames(node.baseUrl(), "formPlugins")) {
                    FormEventResponse d = executeFormEvent(pluginName, rt, null, null,
                            FormEventRequest.builder().eventType(FormEventRequest.EventType.DESCRIBE).build(), null);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("pluginName", pluginName);
                    m.put("runtime", rt);
                    m.put("description", d.getDescription() == null ? "" : d.getDescription());
                    m.put("supportedEvents", d.getSupportedEvents() == null ? List.of() : d.getSupportedEvents());
                    m.put("handlers", d.getHandlers() == null ? List.of() : d.getHandlers());
                    out.add(m);
                }
            }
        }
        return List.copyOf(out);
    }

    @Override
    public ReportEventResponse executeReportEvent(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            ReportEventRequest request,
            SiteContext context) {
        return postToWorker(
                resolveEffectiveRuntime(runtime), "/report/", pluginName, gitRepo, gitCommitHash,
                request, ReportEventResponse.class, ReportEventResponse::error, false, isDryRun(context));
    }

    @Override
    public List<Map<String, Object>> listDiscoveredReportPlugins() {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (String rt : List.of("jvm-container", "python", "js")) {
            for (WorkerPoolRegistry.WorkerNode node : workerPool.listWorkers(rt)) {
                for (String pluginName : fetchWorkerNames(node.baseUrl(), "reportPlugins")) {
                    ReportEventResponse d = executeReportEvent(pluginName, rt, null, null,
                            ReportEventRequest.builder().eventType(ReportEventRequest.EventType.DESCRIBE).build(), null);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("pluginName", pluginName);
                    m.put("runtime", rt);
                    m.put("description", d.getDescription() == null ? "" : d.getDescription());
                    m.put("supportedEvents", d.getSupportedEvents() == null ? List.of() : d.getSupportedEvents());
                    m.put("handlers", d.getHandlers() == null ? List.of() : d.getHandlers());
                    out.add(m);
                }
            }
        }
        return List.copyOf(out);
    }

    private List<String> fetchWorkerNames(String workerBaseUrl, String healthField) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(workerBaseUrl + "/health"))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode root = JsonSupport.MAPPER.readTree(response.body());
                Set<String> names = new LinkedHashSet<>();
                if (root.has(healthField) && root.get(healthField).isArray()) {
                    root.get(healthField).forEach(n -> names.add(n.asText()));
                }
                return List.copyOf(names);
            }
        } catch (Exception e) {
            log.debug("Unable to query worker {} at {}: {}", healthField, workerBaseUrl, e.getMessage());
        }
        return List.of();
    }

    public Map<String, Object> pushArtifactToWorkers(
            GitArtifactService.BuiltArtifact artifact,
            String targetRuntime) {
        String normalizedRuntime = WorkerPoolRegistry.normalizeRuntime(targetRuntime);
        List<WorkerPoolRegistry.WorkerNode> nodes = workerPool.listWorkers(normalizedRuntime);
        int pushedCount = 0;
        for (WorkerPoolRegistry.WorkerNode node : nodes) {
            pushArtifactIfNeeded(node.baseUrl(), artifact);
            pushedCount++;
        }
        return Map.of(
                "artifactKey", artifact.artifactKey(),
                "runtime", normalizedRuntime,
                "workersUpdated", pushedCount);
    }

    private static boolean isDryRun(SiteContext context) {
        return context != null && context.isDryRun();
    }

    private ActionResponse invokeTrigger(
            String runtime,
            String pluginName,
            String gitRepo,
            String gitCommitHash,
            TriggerEvent event,
            boolean dryRun) {
        return postToWorker(
                runtime, "/invoke/", pluginName, gitRepo, gitCommitHash,
                event, ActionResponse.class,
                (_, msg) -> ActionResponse.reject(msg), true, dryRun);
    }

    private EndpointResponse invokeEndpoint(
            String runtime,
            String pluginName,
            String gitRepo,
            String gitCommitHash,
            EndpointRequest request,
            boolean dryRun) {
        return postToWorker(
                runtime, "/endpoint/", pluginName, gitRepo, gitCommitHash,
                request, EndpointResponse.class, EndpointResponse::error, false, dryRun);
    }

    private DatasourceResponse invokeDatasource(
            String runtime,
            String pluginName,
            String gitRepo,
            String gitCommitHash,
            DatasourceRequest request,
            boolean dryRun) {
        return postToWorker(
                runtime, "/datasource/", pluginName, gitRepo, gitCommitHash,
                request, DatasourceResponse.class, DatasourceResponse::error, false, dryRun);
    }

    private <T> T postToWorker(
            String runtime,
            String pathPrefix,
            String pluginName,
            String gitRepo,
            String gitCommitHash,
            Object requestPayload,
            Class<T> responseType,
            BiFunction<Integer, String, T> errorFactory,
            boolean rejectOnHttpError,
            boolean dryRun) {
        boolean isJavaDebug = "jvm-debug".equalsIgnoreCase(runtime);
        String workerBaseUrl;
        if (isJavaDebug) {
            workerBaseUrl = this.javaDebugWorkerBaseUrl;
            if (workerBaseUrl == null || workerBaseUrl.isBlank()) {
                return errorFactory.apply(503, "Local Java debug worker is not running");
            }
        } else {
            boolean isLiveWorkspace = !isPinnedCommit(gitCommitHash)
                    && (gitRepo == null || gitRepo.isBlank() || "code".equalsIgnoreCase(gitRepo.trim()));
            if (isLiveWorkspace && !workerPool.hasWorkers(runtime)) {
                LocalWorkerManager lwm = this.localWorkerManager;
                CodeWorkspaceManager cwm = this.codeWorkspaceManager;
                if (lwm != null && cwm != null && cwm.getLiveWorkerBundle(runtime).isPresent()) {
                    lwm.ensureLocalWorker(runtime, cwm.getActiveCodeDir());
                }
            }
            Optional<WorkerPoolRegistry.WorkerNode> nodeOpt = workerPool.nextWorker(runtime);
            if (nodeOpt.isEmpty()) {
                return errorFactory.apply(503, "No worker available for runtime '" + runtime + "'");
            }
            workerBaseUrl = nodeOpt.get().baseUrl();
        }
        String bundleRuntime = isJavaDebug ? "jvm-container" : runtime;
        boolean extendedTimeout = isJavaDebug
                || (debugTimeoutExtendedPredicate != null && debugTimeoutExtendedPredicate.test(runtime));
        Duration requestTimeout = extendedTimeout ? Duration.ofMinutes(30) : Duration.ofSeconds(20);
        try {
            String artifactKey = ensureArtifactPrepared(workerBaseUrl, bundleRuntime, gitRepo, gitCommitHash);
            String payload = JsonSupport.MAPPER.writeValueAsString(requestPayload);
            URI uri = URI.create(workerBaseUrl + pathPrefix + UrlPathSupport.encodePathSegment(pluginName));
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(requestTimeout)
                    .POST(HttpRequest.BodyPublishers.ofString(payload));
            applyHeaders(reqBuilder, artifactKey, dryRun);

            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (rejectOnHttpError && response.statusCode() >= 400) {
                log.warn("Worker ({}) returned HTTP {} for plugin {}: {}",
                        runtime, response.statusCode(), pluginName, response.body());
                return errorFactory.apply(response.statusCode(),
                        "Worker error (" + response.statusCode() + "): " + response.body());
            }
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    return JsonSupport.MAPPER.readValue(response.body(), responseType);
                } catch (Exception ignored) {
                    // Fall through to generic error
                }
            }
            return errorFactory.apply(response.statusCode(), "Worker error: " + response.body());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed communicating with {} worker at {}", runtime, workerBaseUrl, e);
            return errorFactory.apply(502, "Site Worker unreachable (" + runtime + "): " + e.getMessage());
        }
    }

    private static boolean isPinnedCommit(String gitCommitHash) {
        return gitCommitHash != null
                && !gitCommitHash.isBlank()
                && !"live".equalsIgnoreCase(gitCommitHash.trim());
    }

    private String ensureArtifactPrepared(
            String workerBaseUrl,
            String runtime,
            String gitRepo,
            String gitCommitHash) {
        boolean hasPinnedCommit = isPinnedCommit(gitCommitHash);
        boolean isLiveWorkspace = !hasPinnedCommit
                && (gitRepo == null || gitRepo.isBlank() || "code".equalsIgnoreCase(gitRepo.trim()));
        if (isLiveWorkspace) {
            CodeWorkspaceManager cwm = this.codeWorkspaceManager;
            if (cwm != null) {
                Optional<CodeWorkspaceManager.LiveWorkerBundle> liveOpt = cwm.getLiveWorkerBundle(runtime);
                if (liveOpt.isPresent()) {
                    CodeWorkspaceManager.LiveWorkerBundle live = liveOpt.get();
                    pushRawFilesIfNeeded(workerBaseUrl, live.artifactKey(), live.runtimeKind(), live.filesBase64());
                    return live.artifactKey();
                }
            }
            return null;
        }
        String effectiveRepo = (gitRepo == null || gitRepo.isBlank())
                ? (hasPinnedCommit ? "code" : null)
                : gitRepo.trim();
        if (artifactService == null || effectiveRepo == null) {
            return null;
        }
        Optional<GitArtifactService.BuiltArtifact> artifactOpt =
                artifactService.resolveIfPinned(effectiveRepo, hasPinnedCommit ? gitCommitHash : null, runtime);
        if (artifactOpt.isEmpty()) {
            return null;
        }
        GitArtifactService.BuiltArtifact artifact = artifactOpt.get();
        pushArtifactIfNeeded(workerBaseUrl, artifact);
        return artifact.artifactKey();
    }

    public JsonNode pushLiveWorkspaceBundleToWorker(String workerBaseUrl, String runtime) {
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm == null || workerBaseUrl == null || workerBaseUrl.isBlank()) {
            return null;
        }
        String normRt = "jvm-debug".equalsIgnoreCase(runtime) || "java".equalsIgnoreCase(runtime)
                ? "jvm-container"
                : runtime;
        Optional<CodeWorkspaceManager.LiveWorkerBundle> liveOpt = cwm.getLiveWorkerBundle(normRt);
        if (liveOpt.isEmpty()) {
            return null;
        }
        CodeWorkspaceManager.LiveWorkerBundle live = liveOpt.get();
        return pushRawFiles(workerBaseUrl, live.artifactKey(), live.runtimeKind(), live.filesBase64(), false);
    }

    private void pushRawFilesIfNeeded(
            String workerBaseUrl,
            String artifactKey,
            String runtimeKind,
            Map<String, String> filesBase64) {
        pushRawFiles(workerBaseUrl, artifactKey, runtimeKind, filesBase64, true);
    }

    private JsonNode pushRawFiles(
            String workerBaseUrl,
            String artifactKey,
            String runtimeKind,
            Map<String, String> filesBase64,
            boolean skipIfPushed) {
        if (filesBase64 == null || filesBase64.isEmpty()) {
            return null;
        }
        if (skipIfPushed && workerPool.isArtifactPushed(workerBaseUrl, artifactKey)) {
            return null;
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("artifactKey", artifactKey);
            body.put("repo", "code");
            body.put("commitHash", "live");
            body.put("runtime", runtimeKind);
            body.put("files", filesBase64);

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(workerBaseUrl + "/artifacts/load"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
            if (workerSecret != null && !workerSecret.isBlank()) {
                reqBuilder.header("X-Worker-Secret", workerSecret);
            }
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 300) {
                workerPool.markArtifactPushed(workerBaseUrl, artifactKey);
                log.info("Pushed live workspace artifact {} to worker {}", artifactKey, workerBaseUrl);
                if (resp.body() != null && !resp.body().isBlank()) {
                    try {
                        return JsonSupport.MAPPER.readTree(resp.body());
                    } catch (Exception ignored) {
                    }
                }
            } else {
                log.warn("Worker {} rejected live workspace artifact {} (HTTP {}): {}",
                        workerBaseUrl, artifactKey, resp.statusCode(), resp.body());
            }
        } catch (Exception e) {
            log.warn("Failed pushing live workspace artifact {} to worker {}: {}",
                    artifactKey, workerBaseUrl, e.getMessage());
        }
        return null;
    }

    private void pushArtifactIfNeeded(String workerBaseUrl, GitArtifactService.BuiltArtifact artifact) {
        if (workerPool.isArtifactPushed(workerBaseUrl, artifact.artifactKey())) {
            return;
        }
        try {
            Map<String, String> filesMap = new LinkedHashMap<>();
            List<Path> paths = artifact.artifactPaths();
            List<String> relNames = artifact.fileNames();
            for (int i = 0; i < paths.size(); i++) {
                Path p = paths.get(i);
                if (Files.isRegularFile(p)) {
                    byte[] bytes = Files.readAllBytes(p);
                    String key = (relNames != null && i < relNames.size() && relNames.get(i) != null && !relNames.get(i).isBlank())
                            ? relNames.get(i).replace('\\', '/')
                            : p.getFileName().toString();
                    filesMap.put(key, Base64.getEncoder().encodeToString(bytes));
                }
            }
            if (filesMap.isEmpty()) {
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("artifactKey", artifact.artifactKey());
            body.put("repo", artifact.gitRepo());
            body.put("commitHash", artifact.commitHash());
            body.put("runtime", artifact.runtimeKind());
            body.put("files", filesMap);

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(workerBaseUrl + "/artifacts/load"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
            if (workerSecret != null && !workerSecret.isBlank()) {
                reqBuilder.header("X-Worker-Secret", workerSecret);
            }
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 300) {
                workerPool.markArtifactPushed(workerBaseUrl, artifact.artifactKey());
                log.info("Pushed artifact {} to worker {}", artifact.artifactKey(), workerBaseUrl);
            } else {
                log.warn("Worker {} rejected artifact {} (HTTP {}): {}",
                        workerBaseUrl, artifact.artifactKey(), resp.statusCode(), resp.body());
            }
        } catch (Exception e) {
            log.warn("Failed pushing artifact {} to worker {}: {}",
                    artifact.artifactKey(), workerBaseUrl, e.getMessage());
        }
    }

    private void applyHeaders(HttpRequest.Builder reqBuilder, String artifactKey, boolean dryRun) {
        if (artifactKey != null && !artifactKey.isBlank()) {
            reqBuilder.header("X-Plugin-Artifact", artifactKey);
        }
        if (workerSecret != null && !workerSecret.isBlank()) {
            reqBuilder.header("X-Worker-Secret", workerSecret);
        }
        String bearer = IamContext.currentBearerToken();
        if (bearer != null && !bearer.isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + bearer);
            reqBuilder.header("X-Site-Auth", bearer);
        }
        if (siteApiBaseUrl != null && !siteApiBaseUrl.isBlank()) {
            reqBuilder.header("X-Site-Api-Url", siteApiBaseUrl);
        }
        if (dryRun) {
            reqBuilder.header("X-Datasheet-Dry-Run", "true");
        }
    }

    private String resolveEffectiveRuntime(String requestedRuntime) {
        if ("jvm-debug".equalsIgnoreCase(requestedRuntime)) {
            return "jvm-debug";
        }
        if (requestedRuntime == null || requestedRuntime.isBlank()) {
            return defaultRuntime;
        }
        return WorkerPoolRegistry.normalizeRuntime(requestedRuntime);
    }

    @Override
    public void close() {
        httpClient.close();
    }
}

