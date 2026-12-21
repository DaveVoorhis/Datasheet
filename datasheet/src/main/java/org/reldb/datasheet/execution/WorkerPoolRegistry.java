package org.reldb.datasheet.execution;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages pools of container/polyglot worker endpoints grouped by runtime
 * ({@code jvm-container}, {@code python}, {@code js}), supporting round-robin dispatch
 * and tracking which Git artifacts have been loaded onto each worker.
 */
@Slf4j
@NoArgsConstructor
public class WorkerPoolRegistry {

    public record WorkerNode(
            @JsonProperty("id") String id,
            @JsonProperty("runtime") String runtime,
            @JsonProperty("baseUrl") String baseUrl) {

        @JsonCreator
        public WorkerNode {
            runtime = normalizeRuntime(runtime);
            baseUrl = normalizeBaseUrl(baseUrl);
            id = (id == null || id.isBlank())
                    ? "wrk-" + UUID.randomUUID().toString().substring(0, 8)
                    : id.trim();
        }
    }

    private final Map<String, CopyOnWriteArrayList<WorkerNode>> pools = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> roundRobin = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> pushedArtifacts = new ConcurrentHashMap<>();

    public WorkerPoolRegistry(String jvmWorkerUrls, String pythonWorkerUrls, String jsWorkerUrls) {
        registerCsv("jvm-container", jvmWorkerUrls);
        registerCsv("python", pythonWorkerUrls);
        registerCsv("js", jsWorkerUrls);
    }

    public final void registerCsv(String runtime, String commaSeparatedUrls) {
        if (commaSeparatedUrls == null || commaSeparatedUrls.isBlank()) {
            return;
        }
        for (String raw : commaSeparatedUrls.split(",")) {
            String trimmed = raw.trim();
            if (!trimmed.isEmpty()) {
                register(null, runtime, trimmed);
            }
        }
    }

    public final WorkerNode register(String id, String runtime, String baseUrl) {
        WorkerNode node = new WorkerNode(id, runtime, baseUrl);
        CopyOnWriteArrayList<WorkerNode> list =
                pools.computeIfAbsent(node.runtime(), _ -> new CopyOnWriteArrayList<>());
        list.removeIf(existing -> existing.id().equals(node.id()) || existing.baseUrl().equals(node.baseUrl()));
        list.add(node);
        log.info("Registered {} worker '{}' -> {}", node.runtime(), node.id(), node.baseUrl());
        return node;
    }

    public boolean remove(String idOrUrl) {
        if (idOrUrl == null || idOrUrl.isBlank()) {
            return false;
        }
        String needle = idOrUrl.trim();
        boolean removed = false;
        for (CopyOnWriteArrayList<WorkerNode> list : pools.values()) {
            for (WorkerNode node : list) {
                if (node.id().equals(needle) || node.baseUrl().equals(normalizeBaseUrlOrRaw(needle))) {
                    list.remove(node);
                    pushedArtifacts.remove(node.baseUrl());
                    removed = true;
                }
            }
        }
        return removed;
    }

    public boolean hasWorkers(String runtime) {
        List<WorkerNode> list = pools.get(normalizeRuntime(runtime));
        return list != null && !list.isEmpty();
    }

    public List<WorkerNode> listWorkers(String runtime) {
        if (runtime == null || runtime.isBlank()) {
            return listAll();
        }
        List<WorkerNode> list = pools.get(normalizeRuntime(runtime));
        return list == null ? List.of() : List.copyOf(list);
    }

    public List<WorkerNode> listAll() {
        List<WorkerNode> out = new ArrayList<>();
        pools.values().forEach(out::addAll);
        out.sort((a, b) -> {
            int cmp = a.runtime().compareToIgnoreCase(b.runtime());
            return cmp != 0 ? cmp : a.id().compareToIgnoreCase(b.id());
        });
        return out;
    }

    public Optional<WorkerNode> nextWorker(String runtime) {
        String norm = normalizeRuntime(runtime);
        CopyOnWriteArrayList<WorkerNode> list = pools.get(norm);
        if (list == null) {
            return Optional.empty();
        }
        WorkerNode[] snapshot = list.toArray(WorkerNode[]::new);
        if (snapshot.length == 0) {
            return Optional.empty();
        }
        int idx = Math.floorMod(
                roundRobin.computeIfAbsent(norm, _ -> new AtomicInteger()).getAndIncrement(),
                snapshot.length);
        return Optional.of(snapshot[idx]);
    }

    public boolean isArtifactPushed(String workerBaseUrl, String artifactKey) {
        Set<String> set = pushedArtifacts.get(normalizeBaseUrl(workerBaseUrl));
        return set != null && set.contains(artifactKey);
    }

    public void markArtifactPushed(String workerBaseUrl, String artifactKey) {
        pushedArtifacts
                .computeIfAbsent(normalizeBaseUrl(workerBaseUrl), _ -> ConcurrentHashMap.newKeySet())
                .add(artifactKey);
    }

    public void clearPushedArtifacts(String workerBaseUrl) {
        if (workerBaseUrl != null && !workerBaseUrl.isBlank()) {
            pushedArtifacts.remove(normalizeBaseUrl(workerBaseUrl));
        }
    }

    public Set<String> loadedArtifactsFor(String workerBaseUrl) {
        Set<String> set = pushedArtifacts.get(normalizeBaseUrl(workerBaseUrl));
        return set == null ? Set.of() : Set.copyOf(set);
    }

    public static String normalizeRuntime(String runtime) {
        if (runtime == null || runtime.isBlank()) {
            return "jvm-container";
        }
        String lower = runtime.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("python")) {
            return "python";
        }
        if (lower.equals("js") || lower.contains("javascript") || lower.contains("node") || lower.equals("ds-runtime-js")) {
            return "js";
        }
        return "jvm-container";
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Worker baseUrl must not be blank");
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String normalizeBaseUrlOrRaw(String raw) {
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
