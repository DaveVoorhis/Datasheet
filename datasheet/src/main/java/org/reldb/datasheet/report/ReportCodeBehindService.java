package org.reldb.datasheet.report;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.execution.CompositeLogicExecutor;
import org.reldb.datasheet.execution.GitArtifactService;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.LogicExecutor;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.sdk.CellContext;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;
import org.reldb.datasheet.util.GroupPathSupport;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Coordinates polyglot code-behind execution, plugin inspection, and starter code scaffolding
 * for Datasheet summary reports.
 */
@RequiredArgsConstructor
public class ReportCodeBehindService {

    private final ReportService reportService;
    private final LogicExecutor logicExecutor;
    private final GuardedMutationService mutationService;
    private final GitRepositoryManager gitManager;
    private final GitArtifactService artifactService;
    private final IamService iamService;
    @Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;

    public ReportEventResponse dispatchEvent(String reportId, ReportEventRequest rawRequest) {
        ReportDefinition report = reportService.getReport(reportId);
        return dispatchEvent(report, rawRequest);
    }

    public ReportEventResponse dispatchEvent(ReportDefinition report, ReportEventRequest rawRequest) {
        if (report == null) {
            throw new IllegalArgumentException("Report must not be null");
        }
        ReportCodeBehindConfig cb = report.codeBehind();
        if (cb == null || !cb.isActive()) {
            return ReportEventResponse.ok();
        }
        ReportEventRequest.EventType evType =
                rawRequest != null
                        ? rawRequest.getEventType()
                        : ReportEventRequest.EventType.CUSTOM;
        if (evType != ReportEventRequest.EventType.DESCRIBE
                && evType != ReportEventRequest.EventType.CUSTOM
                && !cb.isEventSubscribed(evType.name())) {
            return ReportEventResponse.ok();
        }
        if (iamService != null) {
            iamService.requirePluginPermission(cb.pluginName(), "invoke");
        }

        Map<String, Object> mergedConfig = new LinkedHashMap<>(cb.config());
        if (rawRequest != null && rawRequest.getConfig() != null && !rawRequest.getConfig().isEmpty()) {
            mergedConfig.putAll(rawRequest.getConfig());
        }

        ReportEventRequest normalized = ReportEventRequest.builder()
                .eventType(evType)
                .reportId(report.id())
                .reportTitle(rawRequest != null && isNonBlank(rawRequest.getReportTitle())
                        ? rawRequest.getReportTitle()
                        : report.title())
                .reportGroup(report.group())
                .datasourceId(rawRequest != null && isNonBlank(rawRequest.getDatasourceId())
                        ? rawRequest.getDatasourceId().trim()
                        : report.datasourceId())
                .tableName(rawRequest != null && isNonBlank(rawRequest.getTableName())
                        ? rawRequest.getTableName().trim()
                        : report.tableName())
                .outputFormat(rawRequest != null ? rawRequest.getOutputFormat() : null)
                .viewParams(rawRequest != null ? rawRequest.getViewParams() : Map.of())
                .runtimeFilter(rawRequest != null ? rawRequest.getRuntimeFilter() : null)
                .rows(rawRequest != null ? rawRequest.getRows() : List.of())
                .summary(rawRequest != null ? rawRequest.getSummary() : Map.of())
                .config(mergedConfig)
                .payload(rawRequest != null ? rawRequest.getPayload() : Map.of())
                .transactionId(rawRequest != null ? rawRequest.getTransactionId() : null)
                .build();

        CellContext ctx = mutationService.createContext(normalized.getDatasourceId(), normalized.getTransactionId());
        ReportEventResponse response = logicExecutor.executeReportEvent(
                cb.pluginName(), cb.runtime(), cb.gitRepo(), cb.gitCommitHash(), normalized, ctx);
        return response == null ? ReportEventResponse.ok() : response;
    }

    public ReportEventResponse describePlugin(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash) {
        if (pluginName == null || pluginName.isBlank()) {
            throw new IllegalArgumentException("pluginName must not be blank");
        }
        if (iamService != null) {
            iamService.requirePluginPermission(pluginName.trim(), "invoke");
        }
        ReportEventRequest req = ReportEventRequest.builder()
                .eventType(ReportEventRequest.EventType.DESCRIBE)
                .build();
        CellContext ctx = mutationService.createContext(null, null);
        ReportEventResponse response = logicExecutor.executeReportEvent(
                pluginName.trim(), runtime, gitRepo, gitCommitHash, req, ctx);
        return response == null ? ReportEventResponse.ok() : response;
    }

    public List<Map<String, Object>> listAvailableReportPlugins() {
        return logicExecutor.listDiscoveredReportPlugins();
    }

    public Map<String, Object> scaffoldCodeBehind(
            ReportDefinition report,
            String language,
            String requestedPluginName,
            String gitRepo,
            String requestedFilePath,
            boolean commitToGit,
            boolean buildArtifact) throws Exception {
        if (report == null) {
            throw new IllegalArgumentException("Report must not be null");
        }
        String lang = normalizeLanguage(language);
        String pluginName = isNonBlank(requestedPluginName)
                ? sanitizeIdent(requestedPluginName.trim())
                : defaultPluginName(report.id());

        boolean useLiveCodeWorkspace = codeWorkspaceManager != null
                && (!isNonBlank(gitRepo) || "code".equalsIgnoreCase(gitRepo.trim()))
                && !commitToGit;
        if (useLiveCodeWorkspace) {
            if (iamService != null) {
                iamService.requireAdmin();
            }
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("reportId", report.id());
            if (report.group() != null) {
                target.put("group", report.group());
            }
            Map<String, Object> scaffolded = codeWorkspaceManager.scaffoldComponent(
                    "REPORT", lang, pluginName, target, requestedFilePath, true, false);
            scaffolded.put("reportId", report.id());
            return scaffolded;
        }

        String subFolder = GroupPathSupport.toFolderSubpath(report.group());
        String dirPrefix = subFolder.isEmpty() ? "" : subFolder + "/";
        String pkgSuffix = GroupPathSupport.toJavaPackageSuffix(report.group());
        String javaPkg = "org.reldb.datasheet.workspace.reports" + (pkgSuffix.isEmpty() ? "" : "." + pkgSuffix);

        String filePath;
        if (isNonBlank(requestedFilePath)) {
            filePath = requestedFilePath.trim();
        } else {
            filePath = switch (lang) {
                case "python" -> "python/reports/" + dirPrefix + toSnakeCase(pluginName) + ".py";
                case "js" -> "js/reports/" + dirPrefix + toKebabCase(pluginName) + ".js";
                default -> "java/src/main/java/" + javaPkg.replace('.', '/') + "/" + pluginName + ".java";
            };
        }

        String code = switch (lang) {
            case "python" -> generatePythonStarter(report, pluginName);
            case "js" -> generateJsStarter(report, pluginName);
            default -> generateJavaStarter(report, pluginName, javaPkg);
        };

        String runtime = switch (lang) {
            case "python" -> "python";
            case "js" -> "js";
            default -> "jvm-inprocess";
        };

        String commitHash = null;
        Map<String, Object> artifactInfo = null;
        if (commitToGit) {
            if (iamService != null) {
                iamService.requireAdmin();
            }
            String repo = isNonBlank(gitRepo) ? gitRepo.trim() : CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY;
            commitHash = gitManager.upsertFileAndCommit(
                    repo,
                    filePath,
                    code,
                    "Scaffold code-behind '" + pluginName + "' for report '" + report.id() + "'",
                    "Datasheet Report Designer",
                    "designer@datasheet.local");
            if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(repo) && codeWorkspaceManager != null) {
                codeWorkspaceManager.syncAfterExternalGitCommit(filePath);
            }
            if (buildArtifact && artifactService != null) {
                GitArtifactService.BuiltArtifact built = artifactService.buildArtifact(repo, commitHash, runtime);
                if (logicExecutor instanceof CompositeLogicExecutor composite) {
                    composite.loadBuiltArtifact(built, runtime);
                }
                Map<String, Object> art = new LinkedHashMap<>();
                art.put("artifactKey", built.artifactKey());
                art.put("runtimeKind", built.runtimeKind());
                art.put("pluginNames", built.pluginNames());
                art.put("commitHash", built.commitHash());
                artifactInfo = art;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reportId", report.id());
        if (report.group() != null) {
            out.put("group", report.group());
        }
        out.put("pluginName", pluginName);
        out.put("language", lang);
        out.put("runtime", runtime);
        out.put("filePath", filePath);
        out.put("code", code);
        if (isNonBlank(gitRepo)) {
            out.put("gitRepo", gitRepo.trim());
        }
        if (commitHash != null) {
            out.put("gitCommitHash", commitHash);
        }
        if (artifactInfo != null) {
            out.put("artifact", artifactInfo);
        }
        return out;
    }

    private static String generateJavaStarter(ReportDefinition report, String pluginName, String pkg) {
        return """
                package %s;

                import org.reldb.datasheet.sdk.CellContext;
                import org.reldb.datasheet.sdk.ReportCodeBehindPlugin;
                import org.reldb.datasheet.sdk.ReportEventRequest;
                import org.reldb.datasheet.sdk.ReportEventResponse;

                public class %s implements ReportCodeBehindPlugin {

                    private volatile CellContext ctx;

                    @Override
                    public String getName() { return "%s"; }

                    @Override
                    public String getDescription() { return "Report code-behind for %s."; }

                    @Override
                    public void onAttach(CellContext context) { this.ctx = context; }

                    @Override
                    public ReportEventResponse onBeforeExecute(ReportEventRequest req) {
                        return ReportEventResponse.ok();
                    }

                    @Override
                    public ReportEventResponse onTransformRows(ReportEventRequest req) {
                        return ReportEventResponse.ok();
                    }

                    @Override
                    public ReportEventResponse onAfterEvaluate(ReportEventRequest req) {
                        return ReportEventResponse.ok();
                    }
                }
                """.formatted(pkg, pluginName, pluginName, report.id());
    }

    private static String generatePythonStarter(ReportDefinition report, String pluginName) {
        return """
                \"""Code-behind plugin for report '%s'.\"""

                from typing import Any, Dict


                class %s:
                    REPORT_PLUGIN = True
                    DESCRIPTION = "Python report code-behind plugin for %s."

                    def __init__(self) -> None:
                        self.ctx = None

                    def get_name(self) -> str:
                        return "%s"

                    def on_attach(self, context: Any) -> None:
                        self.ctx = context

                    def on_before_execute(self, request: Dict[str, Any]) -> Dict[str, Any]:
                        return {}

                    def on_transform_rows(self, request: Dict[str, Any]) -> Dict[str, Any]:
                        return {}

                    def on_after_evaluate(self, request: Dict[str, Any]) -> Dict[str, Any]:
                        return {}
                """.formatted(report.id(), pluginName, report.id(), pluginName);
    }

    private static String generateJsStarter(ReportDefinition report, String pluginName) {
        return """
                "use strict";

                class %s {
                    constructor() {
                        this.REPORT_PLUGIN = true;
                        this.ctx = null;
                    }

                    getName() {
                        return "%s";
                    }

                    getDescription() {
                        return "JavaScript report code-behind for %s.";
                    }

                    onAttach(context) {
                        this.ctx = context;
                    }

                    onBeforeExecute(request) {
                        return {};
                    }

                    onTransformRows(request) {
                        return {};
                    }

                    onAfterEvaluate(request) {
                        return {};
                    }
                }

                module.exports = { %s };
                """.formatted(pluginName, pluginName, report.id(), pluginName);
    }

    private static String normalizeLanguage(String raw) {
        if (raw == null || raw.isBlank()) return "java";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("py")) return "python";
        if (lower.equals("js") || lower.contains("javascript") || lower.contains("node")) return "js";
        return "java";
    }

    private static String defaultPluginName(String reportId) {
        StringBuilder sb = new StringBuilder();
        for (String part : reportId.split("[^A-Za-z0-9]+")) {
            if (part.isEmpty()) continue;
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        if (sb.isEmpty() || !Character.isJavaIdentifierStart(sb.charAt(0))) {
            sb.insert(0, "Report");
        }
        if (!sb.toString().endsWith("Plugin")) {
            sb.append("ReportCodeBehindPlugin");
        }
        return sb.toString();
    }

    private static String sanitizeIdent(String raw) {
        String clean = raw.replaceAll("[^A-Za-z0-9_]", "_");
        if (clean.isEmpty() || !Character.isJavaIdentifierStart(clean.charAt(0))) {
            clean = "_" + clean;
        }
        return clean;
    }

    private static String toSnakeCase(String raw) {
        String s = raw.replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .replaceAll("[^A-Za-z0-9]+", "_")
                .replaceAll("^_+|_+$", "")
                .toLowerCase(Locale.ROOT);
        return s.isEmpty() ? "report_code_behind" : s;
    }

    private static String toKebabCase(String raw) {
        String s = raw.replaceAll("([a-z0-9])([A-Z])", "$1-$2")
                .replaceAll("[^A-Za-z0-9]+", "-")
                .replaceAll("^-+|-+$", "")
                .toLowerCase(Locale.ROOT);
        return s.isEmpty() ? "report-code-behind" : s;
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
