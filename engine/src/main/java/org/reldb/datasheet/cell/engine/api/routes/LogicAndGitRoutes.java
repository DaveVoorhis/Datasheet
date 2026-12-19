package org.reldb.datasheet.cell.engine.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.execution.CompositeLogicExecutor;
import org.reldb.datasheet.cell.engine.execution.GitArtifactService;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.execution.WorkerPoolRegistry;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.TriggerEvent;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.api.RouterSupport;

/**
 * Route module for LogicAndGit.
 */
@RequiredArgsConstructor
public class LogicAndGitRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/logic/plugins").blockingHandler(s.blocking(this::handleListPlugins), false);
        router.get("/api/v1/logic/hooks").blockingHandler(s.blocking(this::handleListHooks), false);
        router.post("/api/v1/logic/hooks").blockingHandler(s.blocking(this::handleRegisterHook), false);
        router.delete("/api/v1/logic/hooks/:hookId").blockingHandler(s.blocking(this::handleDeleteHook), false);
        router.post("/api/v1/logic/invoke/:plugin").blockingHandler(s.blocking(this::handleInvokePlugin), false);
        router.get("/api/v1/logic/artifacts").blockingHandler(s.blocking(this::handleListArtifacts), false);
        router.post("/api/v1/logic/artifacts/build").blockingHandler(s.blocking(this::handleBuildArtifact), false);
        router.get("/api/v1/logic/workers").blockingHandler(s.blocking(this::handleListWorkers), false);
        router.post("/api/v1/logic/workers").blockingHandler(s.blocking(this::handleRegisterWorker), false);
        router.delete("/api/v1/logic/workers/:id").blockingHandler(s.blocking(this::handleRemoveWorker), false);
        router.get("/api/v1/logic/repos").blockingHandler(s.blocking(this::handleListRepos), false);
        router.get("/api/v1/logic/repos/:repo/tables").blockingHandler(s.blocking(this::handleListGitTables), false);
        router.get("/api/v1/logic/repos/:repo/tables/:table/schema").blockingHandler(s.blocking(this::handleGitTableSchema), false);
        router.get("/api/v1/logic/repos/:repo/commits").blockingHandler(s.blocking(this::handleListCommits), false);
        router.get("/api/v1/logic/repos/:repo/branches").blockingHandler(s.blocking(this::handleListBranches), false);
        router.get("/api/v1/logic/repos/:repo/files").blockingHandler(s.blocking(this::handleListFiles), false);
        router.put("/api/v1/logic/repos/:repo/files/*").blockingHandler(s.blocking(this::handleUpsertGitFile), false);
    }


    private void handleListPlugins(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "plugins", s.logicExecutor.listAvailablePlugins(),
                "pluginDescriptors", s.logicExecutor.listPluginDescriptors()));
    }

    private void handleListHooks(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("hooks", s.hookRegistry.listAll()));
    }

    private void handleRegisterHook(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            PluginHook hook = JsonSupport.readBody(ctx, PluginHook.class);
            PluginHook saved = s.hookRegistry.register(hook);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteHook(RoutingContext ctx) {
        String hookId = ctx.pathParam("hookId");
        try {
            s.iamService.requireAdmin();
            if (!s.hookRegistry.remove(hookId)) {
                JsonSupport.sendError(ctx, 404, "Hook not found: " + hookId);
                return;
            }
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "hookId", hookId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleInvokePlugin(RoutingContext ctx) {
        String pluginName = ctx.pathParam("plugin");
        try {
            s.iamService.requirePluginPermission(pluginName, "invoke");
            JsonNode rawTree = JsonSupport.readBodyTree(ctx);
            String requestedRuntime = RouterSupport.textOrNull(rawTree, "runtime");
            if (requestedRuntime == null) {
                requestedRuntime = ctx.queryParams().get("runtime");
            }
            String gitRepo = RouterSupport.textOrNull(rawTree, "gitRepo");
            if (gitRepo == null) {
                gitRepo = ctx.queryParams().get("gitRepo");
            }
            String gitCommitHash = RouterSupport.textOrNull(rawTree, "gitCommitHash");
            if (gitCommitHash == null) {
                gitCommitHash = ctx.queryParams().get("gitCommitHash");
            }

            ObjectNode eventNode = rawTree instanceof ObjectNode obj
                    ? obj.deepCopy()
                    : JsonSupport.MAPPER.createObjectNode();
            eventNode.remove("runtime");
            eventNode.remove("gitRepo");
            eventNode.remove("gitCommitHash");
            eventNode.remove("loadWorkers");

            TriggerEvent event = JsonSupport.MAPPER.treeToValue(eventNode, TriggerEvent.class);
            CellContext cellContext = s.mutationService.createContext(event.getDatasourceId(), event.getTransactionId());
            ActionResponse response;
            if (s.logicExecutor instanceof CompositeLogicExecutor composite) {
                response = composite.executeWithRuntime(
                        requestedRuntime, gitRepo, gitCommitHash, pluginName, event, cellContext);
            } else {
                response = s.logicExecutor.execute(pluginName, event, cellContext);
            }
            JsonSupport.sendJson(ctx, 200, response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleListArtifacts(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("artifacts", s.artifactService.listArtifacts()));
    }

    private void handleBuildArtifact(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String gitRepo = body.get("gitRepo") == null ? null : String.valueOf(body.get("gitRepo"));
            String commit = body.get("commitHash") != null
                    ? String.valueOf(body.get("commitHash"))
                    : (body.get("ref") != null ? String.valueOf(body.get("ref")) : "HEAD");
            String runtime = body.get("runtime") == null ? null : String.valueOf(body.get("runtime"));
            boolean loadWorkers = !Boolean.FALSE.equals(body.get("loadWorkers"));

            GitArtifactService.BuiltArtifact artifact = s.artifactService.buildArtifact(gitRepo, commit, runtime);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "BUILT");
            out.put("artifact", artifact);
            if (loadWorkers && s.logicExecutor instanceof CompositeLogicExecutor composite) {
                out.put("loadResult", composite.loadBuiltArtifact(artifact, runtime));
            }
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListWorkers(RoutingContext ctx) {
        String runtime = ctx.queryParams().get("runtime");
        List<WorkerPoolRegistry.WorkerNode> nodes = s.workerPool.listWorkers(runtime);
        List<Map<String, Object>> enriched = nodes.stream().map(n -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", n.id());
            row.put("runtime", n.runtime());
            row.put("baseUrl", n.baseUrl());
            row.put("loadedArtifacts", s.workerPool.loadedArtifactsFor(n.baseUrl()));
            return row;
        }).toList();
        JsonSupport.sendJson(ctx, 200, Map.of("workers", enriched));
    }

    private void handleRegisterWorker(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String id = body.get("id") == null ? null : String.valueOf(body.get("id"));
            String runtime = body.get("runtime") == null ? "jvm-container" : String.valueOf(body.get("runtime"));
            String baseUrl = body.get("baseUrl") == null ? null : String.valueOf(body.get("baseUrl"));
            WorkerPoolRegistry.WorkerNode saved = s.workerPool.register(id, runtime, baseUrl);
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRemoveWorker(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            String idOrUrl = ctx.queryParams().get("baseUrl");
            if (idOrUrl == null || idOrUrl.isBlank()) {
                String rawId = ctx.pathParam("id");
                idOrUrl = rawId == null ? "" : URLDecoder.decode(rawId, StandardCharsets.UTF_8);
            }
            if (!s.workerPool.remove(idOrUrl)) {
                JsonSupport.sendError(ctx, 404, "Worker not found: " + idOrUrl);
                return;
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "removed", "worker", idOrUrl));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListRepos(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "repos", s.gitManager.listRepositories(),
                "virtualTables", GitGridSchemas.virtualTables()));
    }

    private void handleListGitTables(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        if (s.gitManager.listRepositories().stream().noneMatch(r -> r.equalsIgnoreCase(repo))) {
            s.sendMissingOrRenamedError(ctx, "GIT", repo, 404, "Unknown Git repository: " + repo);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of(
                "repo", repo,
                "tables", GitGridSchemas.virtualTables()));
    }

    private void handleGitTableSchema(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String table = ctx.pathParam("table");
        try {
            if (s.gitManager.listRepositories().stream().noneMatch(r -> r.equalsIgnoreCase(repo))) {
                s.sendMissingOrRenamedError(ctx, "GIT", repo, 404, "Unknown Git repository: " + repo);
                return;
            }
            s.iamService.requireTablePermission("git:" + repo, table, "read");
            JsonSupport.sendJson(ctx, 200, s.enrichSchema(GitGridSchemas.schemaFor(repo, table)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "GIT", repo, 404, e.getMessage());
        }
    }

    private void handleListCommits(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        int limit = RouterSupport.parseIntParam(ctx, "limit", 50);
        try {
            s.iamService.requireTablePermission("git:" + repo, "commits", "read");
            JsonSupport.sendJson(ctx, 200, s.gitManager.listCommits(repo, limit));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "GIT", repo, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListBranches(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        try {
            s.iamService.requireTablePermission("git:" + repo, "branches", "read");
            JsonSupport.sendJson(ctx, 200, s.gitManager.listBranches(repo));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "GIT", repo, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListFiles(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String ref = ctx.queryParams().get("ref");
        try {
            s.iamService.requireTablePermission("git:" + repo, "files", "read");
            JsonSupport.sendJson(ctx, 200, s.gitManager.listFiles(repo, ref));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "GIT", repo, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpsertGitFile(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String rawWildcard = ctx.pathParam("*");
        String filePath = URLDecoder.decode(rawWildcard == null ? "" : rawWildcard, StandardCharsets.UTF_8);
        try {
            s.iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String content = body.get("content") == null ? "" : String.valueOf(body.get("content"));
            String message = body.get("message") == null ? null : String.valueOf(body.get("message"));
            String author = body.get("author") == null ? null : String.valueOf(body.get("author"));
            String email = body.get("email") == null ? null : String.valueOf(body.get("email"));

            String commitHash = s.gitManager.upsertFileAndCommit(repo, filePath, content, message, author, email);
            if (s.eventBus != null) {
                s.eventBus.publish("GIT_COMMIT", "git:" + repo, filePath);
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "COMMITTED");
            response.put("repo", repo);
            response.put("path", filePath);
            response.put("commitHash", commitHash);

            // Phase 4: hot-reload hosted REST endpoints when endpoints.json is committed
            if (GitEndpointManifestLoader.isManifestPath(filePath)) {
                int reloaded = s.manifestLoader.reloadRepo(repo);
                response.put("endpointsReloaded", reloaded);
                s.datasheetManager.persistActive();
            }
            JsonSupport.sendJson(ctx, 200, response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "GIT", repo, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }
}
