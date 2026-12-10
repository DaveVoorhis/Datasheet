package org.reldb.datasheet.cell.engine.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.iam.IamContext;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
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

