package org.reldb.datasheet.cell.engine.mcp.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.code.CodeWorkspaceManager;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.execution.CompositeLogicExecutor;
import org.reldb.datasheet.cell.engine.execution.GitArtifactService;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.mcp.McpServerContext;
import org.reldb.datasheet.cell.engine.mcp.McpToolModule;
import org.reldb.datasheet.cell.engine.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.cell.engine.tx.DistributedTransaction;
import org.reldb.datasheet.cell.sdk.QueryResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.optText;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.requireText;

/**
 * MCP tools for CellLogic hooks, Git-as-a-Database files, plugin artifact builds, polyglot workers, and 2PC transactions.
 */
@RequiredArgsConstructor
public class LogicGitAndTxTools implements McpToolModule {

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "manage_plugin_hook",
                "Manage CellPlugin Hooks",
                "List available CellPlugins and active table/column hooks, register a new validation/logic hook, or remove an existing hook.",
                schema(Map.of(
                        "action", enumProp("Operation to perform", List.of("list", "register", "delete")),
                        "hookId", prop("string", "Hook ID (required for delete, optional for register)"),
                        "datasourceId", prop("string", "Target datasource ID (required for register)"),
                        "tableName", prop("string", "Target table name (required for register)"),
                        "columnName", prop("string", "Optional column name (omit for row-level hook)"),
                        "pluginName", prop("string", "CellPlugin name (required for register)"),
                        "className", prop("string", "Optional plugin class name"),
                        "gitRepo", prop("string", "Optional Git repo name"),
                        "gitCommitHash", prop("string", "Optional Git commit hash"),
                        "runtime", prop("string", "Optional runtime mode")
                ), List.of("action")),
                writeHints(true),
                this::handleManagePluginHook));

        registrar.accept(new ToolSpec(
                "git_file",
                "Git-as-a-Database File Operations",
                "List, read, or commit files in a Cell Git repository (e.g. 'code' or 'ops-policies'). Committing 'endpoints.json' automatically hot-reloads hosted REST endpoints.",
                schema(Map.of(
                        "action", enumProp("Operation to perform", List.of("list", "read", "commit")),
                        "repo", prop("string", "Git repository name (default: 'code')"),
                        "path", prop("string", "Relative file path in the repo (required for read/commit)"),
                        "content", prop("string", "File contents to write and commit (required for commit)"),
                        "message", prop("string", "Optional commit message"),
                        "author", prop("string", "Optional commit author name"),
                        "email", prop("string", "Optional commit author email"),
                        "ref", prop("string", "Optional branch or commit hash for 'list'")
                ), List.of("action")),
                writeHints(false),
                this::handleGitFile));

        registrar.accept(new ToolSpec(
                "build_git_artifact",
                "Build Git Plugin Artifact",
                "Compile .java sources or extract .jar/.py/.js plugin artifacts from an exact Git commit hash and optionally load them into the target runtime/workers.",
                schema(Map.of(
                        "repo", prop("string", "Git repository name (default: 'code')"),
                        "commitHash", prop("string", "Git commit hash or ref (default: 'HEAD')"),
                        "runtime", prop("string", "Target runtime: jvm-inprocess, jvm-container, python, or js"),
                        "load", prop("boolean", "Immediately load/push the built artifact into the target runtime (default: true)")
                ), List.of()),
                writeHints(false),
                this::handleBuildGitArtifact));

        registrar.accept(new ToolSpec(
                "manage_workers",
                "Manage Polyglot Runtime Workers",
                "List, register, or remove polyglot worker nodes (jvm-container, python, js) in this Cell's worker pool.",
                schema(Map.of(
                        "action", enumProp("Operation to perform (default: list)", List.of("list", "register", "remove")),
                        "id", prop("string", "Worker ID (required for remove; optional for register)"),
                        "runtime", prop("string", "Worker runtime: jvm-container, python, or js"),
                        "baseUrl", prop("string", "Worker HTTP base URL (required for register)")
                ), List.of("action")),
                writeHints(true),
                this::handleManageWorkers));

        registrar.accept(new ToolSpec(
                "manage_transactions",
                "Manage 2PC Distributed Transactions",
                "Begin, enlist participants, prepare, commit, rollback, inspect, list, recover in-doubt transactions, or inspect/compact the persistent 2PC Write-Ahead Recovery Log (WAL).",
                schema(Map.of(
                        "action", enumProp("2PC coordinator operation", List.of(
                                "begin", "enlist", "prepare", "commit", "rollback", "get", "list",
                                "recover", "wal_status", "compact_wal")),
                        "txId", prop("string", "Transaction ID (required for enlist/prepare/commit/rollback/get)"),
                        "participantUri", prop("string", "Participant Cell base URL or local:<dsId> branch (required for enlist)")
                ), List.of("action")),
                writeHints(true),
                this::handleManageTransactions));

        Map<String, Object> codeProps = new LinkedHashMap<>();
        codeProps.put("action", enumProp("Operation to perform", List.of(
                "status", "list_files", "read_file", "write_file", "delete_file",
                "build", "scaffold", "git_status", "git_commit")));
        codeProps.put("path", prop("string", "Relative file path inside code/ (for read_file/write_file/delete_file/scaffold)"));
        codeProps.put("content", prop("string", "File contents (for write_file)"));
        codeProps.put("expectedSha256", prop("string", "Optional SHA-256 guard for write_file"));
        codeProps.put("language", enumProp("Language for build or scaffold", List.of("java", "python", "js", "all")));
        codeProps.put("useMaven", prop("boolean", "Use Maven build when building Java"));
        codeProps.put("kind", enumProp("Component kind for scaffold", List.of("FORM", "HOOK", "ENDPOINT", "DATASOURCE", "TYPE", "LOOKUP")));
        codeProps.put("pluginName", prop("string", "Plugin class name for scaffold"));
        codeProps.put("target", prop("object", "Optional binding target map (formId, datasourceId, tableName, columnName)"));
        codeProps.put("withTest", prop("boolean", "Generate unit test file on scaffold (default: true)"));
        codeProps.put("bind", prop("boolean", "Bind scaffolded component in live mode (default: true)"));
        codeProps.put("message", prop("string", "Commit message for git_commit"));
        registrar.accept(new ToolSpec(
                "manage_code_workspace",
                "Manage Buildable Code Workspace",
                "Inspect, edit, build, scaffold, and commit files inside the datasheet's unified buildable code/ workspace (java/, python/, js/, endpoints.json).",
                schema(codeProps, List.of("action")),
                writeHints(false),
                this::handleManageCodeWorkspace));
    }

    private Map<String, Object> handleManageCodeWorkspace(JsonNode args) throws Exception {
        CodeWorkspaceManager cwm = ctx.getCodeWorkspaceManager();
        if (cwm == null) {
            throw new IllegalStateException("CodeWorkspaceManager is not configured on this Cell");
        }
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        return switch (action) {
            case "status" -> cwm.getWorkspaceSummary(!ctx.isAuthEnabled() || ctx.isAdmin());
            case "list_files" -> Map.of("files", cwm.listFiles());
            case "read_file" -> cwm.readFile(requireText(args, "path"));
            case "write_file" -> {
                ctx.requireAdmin();
                String content = args.has("content") && !args.get("content").isNull() ? args.get("content").asText() : "";
                yield cwm.writeFile(requireText(args, "path"), content, optText(args, "expectedSha256"), true);
            }
            case "delete_file" -> {
                ctx.requireAdmin();
                yield cwm.deleteFile(requireText(args, "path"));
            }
            case "build" -> {
                ctx.requireAdmin();
                yield cwm.build(optText(args, "language"), args.path("useMaven").asBoolean(false));
            }
            case "scaffold" -> {
                ctx.requireAdmin();
                Map<String, Object> target = args.has("target") && args.get("target").isObject()
                        ? JsonSupport.MAPPER.convertValue(args.get("target"), new TypeReference<>() {})
                        : Map.of();
                boolean withTest = !args.has("withTest") || args.path("withTest").asBoolean(true);
                boolean bind = !args.has("bind") || args.path("bind").asBoolean(true);
                Map<String, Object> res = cwm.scaffoldComponent(
                        optText(args, "kind"), optText(args, "language"), optText(args, "pluginName"),
                        target, optText(args, "path"), withTest, bind);
                if (Boolean.TRUE.equals(res.get("bound"))) {
                    ctx.getDatasheetManager().persistActive();
                }
                yield res;
            }
            case "git_status" -> cwm.gitStatus();
            case "git_commit" -> {
                ctx.requireAdmin();
                yield cwm.gitCommit(optText(args, "message"), List.of(), null, null);
            }
            default -> throw new IllegalArgumentException("Unknown manage_code_workspace action: " + action);
        };
    }

    private Map<String, Object> handleManagePluginHook(JsonNode args) {
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        switch (action) {
            case "list" -> {
                return Map.of(
                        "plugins", ctx.getLogicExecutor().listAvailablePlugins(),
                        "hooks", ctx.getHookRegistry().listAll());
            }
            case "register" -> {
                ctx.requireAdmin();
                String dsId = ctx.canonicalizeDatasourceId(requireText(args, "datasourceId"));
                String tableName = requireText(args, "tableName");
                String pluginName = requireText(args, "pluginName");
                PluginHook hook = new PluginHook(
                        optText(args, "hookId"),
                        dsId,
                        tableName,
                        optText(args, "columnName"),
                        pluginName,
                        optText(args, "className"),
                        optText(args, "gitRepo"),
                        optText(args, "gitCommitHash"),
                        optText(args, "runtime"));
                PluginHook saved = ctx.getHookRegistry().register(hook);
                ctx.getDatasheetManager().persistActive();
                return Map.of("status", "registered", "hook", saved);
            }
            case "delete" -> {
                ctx.requireAdmin();
                String hookId = requireText(args, "hookId");
                if (!ctx.getHookRegistry().remove(hookId)) {
                    throw new IllegalArgumentException("Hook not found: " + hookId);
                }
                ctx.getDatasheetManager().persistActive();
                return Map.of("status", "deleted", "hookId", hookId);
            }
            default -> throw new IllegalArgumentException("Unknown manage_plugin_hook action: " + action);
        }
    }

    private Map<String, Object> handleGitFile(JsonNode args) throws Exception {
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        String rawRepo = optText(args, "repo");
        String repo = (rawRepo == null) ? "code" : rawRepo;
        switch (action) {
            case "list" -> {
                ctx.requireTablePermission("git:" + repo, "files", "read");
                QueryResult files = ctx.getGitManager().listFiles(repo, optText(args, "ref"));
                return Map.of("repo", repo, "files", files.getRows());
            }
            case "read" -> {
                ctx.requireTablePermission("git:" + repo, "files", "read");
                String path = requireText(args, "path");
                String content = ctx.getGitManager().readFile(repo, path)
                        .orElseThrow(() -> new IllegalArgumentException("File not found in repo '" + repo + "': " + path));
                return Map.of("repo", repo, "path", path, "content", content);
            }
            case "commit" -> {
                ctx.requireAdmin();
                String path = requireText(args, "path");
                String content = args.has("content") && !args.get("content").isNull()
                        ? args.get("content").asText()
                        : "";
                String commitHash = ctx.getGitManager().upsertFileAndCommit(
                        repo, path, content, optText(args, "message"), optText(args, "author"), optText(args, "email"));
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "COMMITTED");
                out.put("repo", repo);
                out.put("path", path);
                out.put("commitHash", commitHash);
                if ("code".equalsIgnoreCase(repo) && ctx.getCodeWorkspaceManager() != null) {
                    int reloaded = ctx.getCodeWorkspaceManager().syncAfterExternalGitCommit(path);
                    if (GitEndpointManifestLoader.isManifestPath(path)) {
                        out.put("endpointsReloaded", reloaded);
                        ctx.getDatasheetManager().persistActive();
                    }
                } else if (GitEndpointManifestLoader.isManifestPath(path)) {
                    out.put("endpointsReloaded", ctx.getManifestLoader().reloadRepo(repo));
                    ctx.getDatasheetManager().persistActive();
                }
                return out;
            }
            default -> throw new IllegalArgumentException("Unknown git_file action: " + action);
        }
    }

    private Map<String, Object> handleBuildGitArtifact(JsonNode args) throws Exception {
        ctx.requireAdmin();
        var artifactService = ctx.getArtifactService();
        if (artifactService == null) {
            throw new IllegalStateException("GitArtifactService is not configured on this Cell");
        }
        String rawRepo = optText(args, "repo");
        String repo = rawRepo == null ? "code" : rawRepo;
        String commitHash = optText(args, "commitHash");
        String runtime = optText(args, "runtime");
        boolean load = !args.has("load") || args.path("load").asBoolean(true);

        GitArtifactService.BuiltArtifact artifact = artifactService.buildArtifact(repo, commitHash, runtime);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "BUILT");
        out.put("artifact", artifact);
        if (load && ctx.getLogicExecutor() instanceof CompositeLogicExecutor composite) {
            out.put("loaded", composite.loadBuiltArtifact(artifact, runtime));
        }
        return out;
    }

    private Map<String, Object> handleManageWorkers(JsonNode args) {
        var workerPool = ctx.getWorkerPool();
        if (workerPool == null) {
            throw new IllegalStateException("WorkerPoolRegistry is not configured on this Cell");
        }
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        return switch (action) {
            case "list" -> Map.of("workers", workerPool.listAll());
            case "register" -> {
                ctx.requireAdmin();
                String runtime = optText(args, "runtime");
                String baseUrl = requireText(args, "baseUrl");
                String id = optText(args, "id");
                yield Map.of("status", "registered", "worker", workerPool.register(id, runtime, baseUrl));
            }
            case "remove" -> {
                ctx.requireAdmin();
                String id = optText(args, "id");
                String baseUrl = optText(args, "baseUrl");
                String target = id != null ? id : baseUrl;
                if (target == null) {
                    throw new IllegalArgumentException("Provide 'id' or 'baseUrl' to remove worker");
                }
                boolean removed = workerPool.remove(target);
                yield Map.of("status", removed ? "removed" : "not_found", "target", target);
            }
            default -> throw new IllegalArgumentException("Unknown manage_workers action: " + action);
        };
    }

    private Map<String, Object> handleManageTransactions(JsonNode args) {
        var txCoordinator = ctx.getTxCoordinator();
        if (txCoordinator == null) {
            throw new IllegalStateException("TransactionCoordinator is not configured on this Cell");
        }
        if (ctx.isAuthEnabled()) {
            ctx.requireAdmin();
        }
        String action = requireText(args, "action").toLowerCase(Locale.ROOT);
        return switch (action) {
            case "begin" -> Map.of("status", "ACTIVE", "transaction", txCoordinator.begin());
            case "list" -> Map.of("transactions", txCoordinator.listAll());
            case "get" -> Map.of("transaction", txCoordinator.get(requireText(args, "txId")));
            case "enlist" -> {
                DistributedTransaction tx = txCoordinator.enlist(
                        requireText(args, "txId"), requireText(args, "participantUri"));
                yield Map.of("status", "ENLISTED", "transaction", tx);
            }
            case "prepare" -> {
                DistributedTransaction tx = txCoordinator.prepare(requireText(args, "txId"));
                yield Map.of("status", tx.getState().name(), "transaction", tx);
            }
            case "commit" -> {
                DistributedTransaction tx = txCoordinator.commit(requireText(args, "txId"));
                yield Map.of("status", tx.getState().name(), "transaction", tx);
            }
            case "rollback" -> {
                DistributedTransaction tx = txCoordinator.rollback(requireText(args, "txId"));
                yield Map.of("status", tx.getState().name(), "transaction", tx);
            }
            case "recover" -> Map.of("status", "RECOVERED", "report", txCoordinator.recoverInDoubt());
            case "wal_status" -> txCoordinator.getWalStatusResponse();
            case "compact_wal" -> Map.of("status", "COMPACTED", "wal", txCoordinator.compactWal());
            default -> throw new IllegalArgumentException("Unknown manage_transactions action: " + action);
        };
    }
}
