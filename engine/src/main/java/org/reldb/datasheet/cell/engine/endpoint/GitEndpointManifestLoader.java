package org.reldb.datasheet.cell.engine.endpoint;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.code.CodeWorkspaceManager;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;

import java.util.List;
import java.util.Optional;

/**
 * Loads and hot-reloads hosted {@link EndpointDefinition}s from version-controlled
 * {@code endpoints.json} manifests stored inside Cell Git repositories.
 */
@Slf4j
@RequiredArgsConstructor
public class GitEndpointManifestLoader {

    public static final String DEFAULT_MANIFEST_PATH = "endpoints.json";

    private final GitRepositoryManager gitManager;
    private final EndpointRegistry endpointRegistry;
    private final String defaultRuntime;
    @Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;

    public static boolean isManifestPath(String path) {
        if (path == null) {
            return false;
        }
        String normalized = path.trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return DEFAULT_MANIFEST_PATH.equalsIgnoreCase(normalized)
                || normalized.toLowerCase(java.util.Locale.ROOT).endsWith("/" + DEFAULT_MANIFEST_PATH);
    }

    public void loadAllRepos() {
        for (String repo : gitManager.listRepositories()) {
            if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(repo) && codeWorkspaceManager != null) {
                continue;
            }
            reloadRepo(repo);
        }
    }

    public int reloadRepo(String repoName) {
        if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(repoName) && codeWorkspaceManager != null) {
            return codeWorkspaceManager.reloadEndpointsManifest();
        }
        try {
            Optional<String> contentOpt = gitManager.readFile(repoName, DEFAULT_MANIFEST_PATH);
            if (contentOpt.isEmpty()) {
                endpointRegistry.replaceGitManagedForRepo(repoName, null, List.of(), defaultRuntime);
                return 0;
            }
            String commitHash = gitManager.getHeadCommitHash(repoName).orElse(null);
            List<EndpointDefinition> parsed = parseManifest(contentOpt.get());
            endpointRegistry.replaceGitManagedForRepo(repoName, commitHash, parsed, defaultRuntime);
            log.info("Loaded {} hosted endpoint(s) from git:{}/{} @ {}",
                    parsed.size(), repoName, DEFAULT_MANIFEST_PATH,
                    commitHash == null ? "HEAD" : commitHash.substring(0, Math.min(8, commitHash.length())));
            return parsed.size();
        } catch (Exception e) {
            log.warn("Failed loading {} from repo '{}': {}", DEFAULT_MANIFEST_PATH, repoName, e.getMessage());
            throw new IllegalArgumentException("Invalid endpoints.json manifest in repo '" + repoName + "': " + e.getMessage(), e);
        }
    }

    public static List<EndpointDefinition> parseManifest(String json) throws Exception {
        JsonNode root = JsonSupport.MAPPER.readTree(json);
        if (root == null || root.isNull()) {
            return List.of();
        }
        if (root.isArray()) {
            return JsonSupport.MAPPER.convertValue(root, new TypeReference<>() {});
        }
        if (root.isObject() && root.has("endpoints") && root.get("endpoints").isArray()) {
            return JsonSupport.MAPPER.convertValue(root.get("endpoints"), new TypeReference<>() {});
        }
        throw new IllegalArgumentException("Manifest must be a JSON array or an object with an 'endpoints' array");
    }
}
