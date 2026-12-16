package org.reldb.datasheet.cell.engine.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.iam.IamContext;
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

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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

/**
 * Delegates {@link org.reldb.datasheet.cell.sdk.CellPlugin} and
 * {@link org.reldb.datasheet.cell.sdk.RestEndpointPlugin} execution over HTTP(S)
 * to isolated container/polyglot worker pools ({@code ds-runtime-jvm},
 * {@code ds-runtime-python}, {@code ds-runtime-js}).
 */
@Slf4j
public class ContainerLogicExecutor implements LogicExecutor {

    private final String defaultRuntime;
    private final WorkerPoolRegistry workerPool;
    private final GitArtifactService artifactService;
    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    @lombok.Setter
    private volatile String cellApiBaseUrl;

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
        this.mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    private static WorkerPoolRegistry createSinglePool(String workerBaseUrl) {
        WorkerPoolRegistry reg = new WorkerPoolRegistry();
        reg.registerCsv("jvm-container", workerBaseUrl);
        return reg;
    }

    @Override
    public ActionResponse execute(String pluginName, TriggerEvent event, CellContext context) {
        return invokeTrigger(defaultRuntime, pluginName, null, null, event);
    }

    @Override
    public ActionResponse executeHook(PluginHook hook, TriggerEvent event, CellContext context) {
        String runtime = resolveEffectiveRuntime(hook.runtime());
        return invokeTrigger(runtime, hook.pluginName(), hook.gitRepo(), hook.gitCommitHash(), event);
    }

    @Override
    public EndpointResponse executeEndpoint(String pluginName, EndpointRequest request, CellContext context) {
        return invokeEndpoint(defaultRuntime, pluginName, null, null, request);
    }

    @Override
    public EndpointResponse executeEndpoint(
            EndpointDefinition definition,
            EndpointRequest request,
            CellContext context) {
        String runtime = resolveEffectiveRuntime(definition.runtime());
        return invokeEndpoint(
                runtime,
                definition.pluginName(),
                definition.gitRepo(),
                definition.gitCommitHash(),
                request);
    }

    @Override
    public DatasourceResponse executeDatasource(
            String pluginName,
            DatasourceRequest request,
            CellContext context) {
        return invokeDatasource(defaultRuntime, pluginName, null, null, request);
    }

    @Override
    public DatasourceResponse executeDatasource(
            ProgrammaticDatasourceConfig config,
            DatasourceRequest request,
            CellContext context) {
        String runtime = resolveEffectiveRuntime(config.runtime());
        return invokeDatasource(
                runtime,
                config.pluginName(),
                config.gitRepo(),
                config.gitCommitHash(),
                request);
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
        EndpointResponse epResp = invokeEndpoint(effectiveRuntime, pluginName, gitRepo, gitCommitHash, req);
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
        ActionResponse ar = invokeTrigger(effectiveRuntime, pluginName, gitRepo, gitCommitHash, event);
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
            names.addAll(fetchWorkerPlugins(node.baseUrl()));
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
            CellContext context) {
        String effectiveRuntime = resolveEffectiveRuntime(runtime);
        Optional<WorkerPoolRegistry.WorkerNode> nodeOpt = workerPool.nextWorker(effectiveRuntime);
        if (nodeOpt.isEmpty()) {
            return DatasheetTypeResponse.error(503, "No worker available for runtime '" + effectiveRuntime + "'");
        }
        String workerBaseUrl = nodeOpt.get().baseUrl();
        try {
            String artifactKey = ensureArtifactPrepared(workerBaseUrl, effectiveRuntime, gitRepo, gitCommitHash);
            String payload = mapper.writeValueAsString(request);
            URI uri = URI.create(workerBaseUrl + "/type/" + URLEncoder.encode(pluginName, StandardCharsets.UTF_8));
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(payload));
            applyHeaders(reqBuilder, artifactKey);

            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    return mapper.readValue(response.body(), DatasheetTypeResponse.class);
                } catch (Exception ignored) {
                    // Fall through to generic error
                }
            }
            return DatasheetTypeResponse.error(response.statusCode(), "Worker error: " + response.body());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed communicating with {} worker at {}", effectiveRuntime, workerBaseUrl, e);
            return DatasheetTypeResponse.error(502, "Cell Worker unreachable (" + effectiveRuntime + "): " + e.getMessage());
        }
    }

    @Override
    public List<DatasheetTypeDefinition> listDiscoveredTypeDefinitions() {
        List<DatasheetTypeDefinition> out = new java.util.ArrayList<>();
        for (String rt : List.of("jvm-container", "python", "js")) {
            for (WorkerPoolRegistry.WorkerNode node : workerPool.listWorkers(rt)) {
                for (String pluginName : fetchWorkerTypePlugins(node.baseUrl())) {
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
                                        null, null, d.config(), d.shareable(), d.sourceCellId(), d.sourceUri()));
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
            CellContext context) {
        String effectiveRuntime = resolveEffectiveRuntime(runtime);
        Optional<WorkerPoolRegistry.WorkerNode> nodeOpt = workerPool.nextWorker(effectiveRuntime);
        if (nodeOpt.isEmpty()) {
            return FormEventResponse.error(503, "No worker available for runtime '" + effectiveRuntime + "'");
        }
        String workerBaseUrl = nodeOpt.get().baseUrl();
        try {
            String artifactKey = ensureArtifactPrepared(workerBaseUrl, effectiveRuntime, gitRepo, gitCommitHash);
            String payload = mapper.writeValueAsString(request);
            URI uri = URI.create(workerBaseUrl + "/form/" + URLEncoder.encode(pluginName, StandardCharsets.UTF_8));
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(payload));
            applyHeaders(reqBuilder, artifactKey);
            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    return mapper.readValue(response.body(), FormEventResponse.class);
                } catch (Exception ignored) {
                    // fall through
                }
            }
            return FormEventResponse.error(response.statusCode(), "Worker error: " + response.body());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed communicating with {} worker at {}", effectiveRuntime, workerBaseUrl, e);
            return FormEventResponse.error(502, "Cell Worker unreachable (" + effectiveRuntime + "): " + e.getMessage());
        }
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

    private List<String> fetchWorkerNames(String workerBaseUrl, String healthField) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(workerBaseUrl + "/health"))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode root = mapper.readTree(response.body());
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

    private List<String> fetchWorkerTypePlugins(String workerBaseUrl) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(workerBaseUrl + "/health"))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode root = mapper.readTree(response.body());
                Set<String> names = new LinkedHashSet<>();
                if (root.has("typePlugins") && root.get("typePlugins").isArray()) {
                    root.get("typePlugins").forEach(n -> names.add(n.asText()));
                }
                return List.copyOf(names);
            }
        } catch (Exception e) {
            log.debug("Unable to query worker typePlugins at {}: {}", workerBaseUrl, e.getMessage());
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

    private ActionResponse invokeTrigger(
            String runtime,
            String pluginName,
            String gitRepo,
            String gitCommitHash,
            TriggerEvent event) {
        Optional<WorkerPoolRegistry.WorkerNode> nodeOpt = workerPool.nextWorker(runtime);
        if (nodeOpt.isEmpty()) {
            return ActionResponse.reject("No worker available for runtime '" + runtime + "'");
        }
        String workerBaseUrl = nodeOpt.get().baseUrl();
        try {
            String artifactKey = ensureArtifactPrepared(workerBaseUrl, runtime, gitRepo, gitCommitHash);
            String payload = mapper.writeValueAsString(event);
            URI uri = URI.create(workerBaseUrl + "/invoke/" + URLEncoder.encode(pluginName, StandardCharsets.UTF_8));
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(payload));
            applyHeaders(reqBuilder, artifactKey);

            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                log.warn("Worker ({}) returned HTTP {} for plugin {}: {}",
                        runtime, response.statusCode(), pluginName, response.body());
                return ActionResponse.reject("Worker error (" + response.statusCode() + "): " + response.body());
            }
            return mapper.readValue(response.body(), ActionResponse.class);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed communicating with {} worker at {}", runtime, workerBaseUrl, e);
            return ActionResponse.reject("Cell Worker unreachable (" + runtime + "): " + e.getMessage());
        }
    }

    private EndpointResponse invokeEndpoint(
            String runtime,
            String pluginName,
            String gitRepo,
            String gitCommitHash,
            EndpointRequest request) {
        Optional<WorkerPoolRegistry.WorkerNode> nodeOpt = workerPool.nextWorker(runtime);
        if (nodeOpt.isEmpty()) {
            return EndpointResponse.error(503, "No worker available for runtime '" + runtime + "'");
        }
        String workerBaseUrl = nodeOpt.get().baseUrl();
        try {
            String artifactKey = ensureArtifactPrepared(workerBaseUrl, runtime, gitRepo, gitCommitHash);
            String payload = mapper.writeValueAsString(request);
            URI uri = URI.create(workerBaseUrl + "/endpoint/" + URLEncoder.encode(pluginName, StandardCharsets.UTF_8));
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(payload));
            applyHeaders(reqBuilder, artifactKey);

            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    return mapper.readValue(response.body(), EndpointResponse.class);
                } catch (Exception ignored) {
                    // Fall through to generic error
                }
            }
            return EndpointResponse.error(response.statusCode(), "Worker error: " + response.body());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed communicating with {} worker at {}", runtime, workerBaseUrl, e);
            return EndpointResponse.error(502, "Cell Worker unreachable (" + runtime + "): " + e.getMessage());
        }
    }

    private DatasourceResponse invokeDatasource(
            String runtime,
            String pluginName,
            String gitRepo,
            String gitCommitHash,
            DatasourceRequest request) {
        Optional<WorkerPoolRegistry.WorkerNode> nodeOpt = workerPool.nextWorker(runtime);
        if (nodeOpt.isEmpty()) {
            return DatasourceResponse.error(503, "No worker available for runtime '" + runtime + "'");
        }
        String workerBaseUrl = nodeOpt.get().baseUrl();
        try {
            String artifactKey = ensureArtifactPrepared(workerBaseUrl, runtime, gitRepo, gitCommitHash);
            String payload = mapper.writeValueAsString(request);
            URI uri = URI.create(workerBaseUrl + "/datasource/" + URLEncoder.encode(pluginName, StandardCharsets.UTF_8));
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(payload));
            applyHeaders(reqBuilder, artifactKey);

            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    return mapper.readValue(response.body(), DatasourceResponse.class);
                } catch (Exception ignored) {
                    // Fall through to generic error
                }
            }
            return DatasourceResponse.error(response.statusCode(), "Worker error: " + response.body());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Failed communicating with {} worker at {}", runtime, workerBaseUrl, e);
            return DatasourceResponse.error(502, "Cell Worker unreachable (" + runtime + "): " + e.getMessage());
        }
    }

    private String ensureArtifactPrepared(
            String workerBaseUrl,
            String runtime,
            String gitRepo,
            String gitCommitHash) {
        if (artifactService == null || gitRepo == null || gitRepo.isBlank()) {
            return null;
        }
        Optional<GitArtifactService.BuiltArtifact> artifactOpt =
                artifactService.resolveIfPinned(gitRepo, gitCommitHash, runtime);
        if (artifactOpt.isEmpty()) {
            return null;
        }
        GitArtifactService.BuiltArtifact artifact = artifactOpt.get();
        pushArtifactIfNeeded(workerBaseUrl, artifact);
        return artifact.artifactKey();
    }

    private void pushArtifactIfNeeded(String workerBaseUrl, GitArtifactService.BuiltArtifact artifact) {
        if (workerPool.isArtifactPushed(workerBaseUrl, artifact.artifactKey())) {
            return;
        }
        try {
            Map<String, String> filesMap = new LinkedHashMap<>();
            for (Path p : artifact.artifactPaths()) {
                if (Files.isRegularFile(p)) {
                    byte[] bytes = Files.readAllBytes(p);
                    filesMap.put(p.getFileName().toString(), Base64.getEncoder().encodeToString(bytes));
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

            HttpRequest req = HttpRequest.newBuilder(URI.create(workerBaseUrl + "/artifacts/load"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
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

    private List<String> fetchWorkerPlugins(String workerBaseUrl) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(workerBaseUrl + "/health"))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode root = mapper.readTree(response.body());
                Set<String> names = new LinkedHashSet<>();
                if (root.has("plugins") && root.get("plugins").isArray()) {
                    root.get("plugins").forEach(n -> names.add(n.asText()));
                }
                return List.copyOf(names);
            }
        } catch (Exception e) {
            log.warn("Unable to query worker plugins at {}: {}", workerBaseUrl, e.getMessage());
        }
        return List.of();
    }

    private void applyHeaders(HttpRequest.Builder reqBuilder, String artifactKey) {
        if (artifactKey != null && !artifactKey.isBlank()) {
            reqBuilder.header("X-Plugin-Artifact", artifactKey);
        }
        String bearer = IamContext.currentBearerToken();
        if (bearer != null && !bearer.isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + bearer);
            reqBuilder.header("X-Cell-Auth", bearer);
        }
        if (cellApiBaseUrl != null && !cellApiBaseUrl.isBlank()) {
            reqBuilder.header("X-Cell-Api-Url", cellApiBaseUrl);
        }
    }

    private String resolveEffectiveRuntime(String requestedRuntime) {
        if (requestedRuntime == null || requestedRuntime.isBlank()) {
            return defaultRuntime;
        }
        return WorkerPoolRegistry.normalizeRuntime(requestedRuntime);
    }
}

