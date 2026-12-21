package org.reldb.datasheet.form;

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
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;
import org.reldb.datasheet.util.GroupPathSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Coordinates polyglot code-behind execution, plugin inspection, and starter code scaffolding
 * for grid-based Datasheet forms.
 */
@RequiredArgsConstructor
public class FormCodeBehindService {

    private final FormService formService;
    private final LogicExecutor logicExecutor;
    private final GuardedMutationService mutationService;
    private final GitRepositoryManager gitManager;
    private final GitArtifactService artifactService;
    private final IamService iamService;
    @Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;

    public FormEventResponse dispatchEvent(String formId, FormEventRequest rawRequest) {
        FormDefinition form = formService.getForm(formId);
        return dispatchEvent(form, rawRequest);
    }

    public FormEventResponse dispatchEvent(FormDefinition form, FormEventRequest rawRequest) {
        if (form == null) {
            throw new IllegalArgumentException("Form must not be null");
        }
        FormCodeBehindConfig cb = form.codeBehind();
        if (cb == null || !cb.isActive()) {
            return FormEventResponse.ok();
        }
        if (iamService != null) {
            iamService.requirePluginPermission(cb.pluginName(), "invoke");
        }

        String defaultDs = resolveDefaultDatasource(form);
        String defaultTable = resolveDefaultTable(form);

        Map<String, Object> mergedConfig = new LinkedHashMap<>(cb.config());
        if (rawRequest != null && rawRequest.getConfig() != null && !rawRequest.getConfig().isEmpty()) {
            mergedConfig.putAll(rawRequest.getConfig());
        }

        FormEventRequest normalized = FormEventRequest.builder()
                .eventType(rawRequest != null ? rawRequest.getEventType() : FormEventRequest.EventType.CUSTOM)
                .formId(form.id())
                .datasourceId(rawRequest != null && isNonBlank(rawRequest.getDatasourceId())
                        ? rawRequest.getDatasourceId().trim()
                        : defaultDs)
                .tableName(rawRequest != null && isNonBlank(rawRequest.getTableName())
                        ? rawRequest.getTableName().trim()
                        : defaultTable)
                .widgetId(rawRequest != null ? rawRequest.getWidgetId() : null)
                .fieldName(rawRequest != null ? rawRequest.getFieldName() : null)
                .handlerName(rawRequest != null ? rawRequest.getHandlerName() : null)
                .oldValue(rawRequest != null ? rawRequest.getOldValue() : null)
                .newValue(rawRequest != null ? rawRequest.getNewValue() : null)
                .values(rawRequest != null ? rawRequest.getValues() : Map.of())
                .originalValues(rawRequest != null ? rawRequest.getOriginalValues() : Map.of())
                .viewParams(rawRequest != null ? rawRequest.getViewParams() : Map.of())
                .subforms(rawRequest != null ? rawRequest.getSubforms() : Map.of())
                .newRecord(rawRequest != null && rawRequest.isNewRecord())
                .dirty(rawRequest != null && rawRequest.isDirty())
                .recordIndex(rawRequest != null ? rawRequest.getRecordIndex() : 0)
                .recordCount(rawRequest != null ? rawRequest.getRecordCount() : 0)
                .primaryKey(rawRequest != null ? rawRequest.getPrimaryKey() : null)
                .config(mergedConfig)
                .payload(rawRequest != null ? rawRequest.getPayload() : Map.of())
                .transactionId(rawRequest != null ? rawRequest.getTransactionId() : null)
                .build();

        CellContext ctx = mutationService.createContext(normalized.getDatasourceId(), normalized.getTransactionId());
        FormEventResponse response = logicExecutor.executeFormEvent(
                cb.pluginName(), cb.runtime(), cb.gitRepo(), cb.gitCommitHash(), normalized, ctx);
        return response == null ? FormEventResponse.ok() : response;
    }

    public FormEventResponse describePlugin(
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
        FormEventRequest req = FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.DESCRIBE)
                .build();
        CellContext ctx = mutationService.createContext(null, null);
        FormEventResponse response = logicExecutor.executeFormEvent(
                pluginName.trim(), runtime, gitRepo, gitCommitHash, req, ctx);
        return response == null ? FormEventResponse.ok() : response;
    }

    public List<Map<String, Object>> listAvailableFormPlugins() {
        return logicExecutor.listDiscoveredFormPlugins();
    }

    public Map<String, Object> scaffoldCodeBehind(
            FormDefinition form,
            String language,
            String requestedPluginName,
            String gitRepo,
            String requestedFilePath,
            boolean commitToGit,
            boolean buildArtifact) throws Exception {
        if (form == null) {
            throw new IllegalArgumentException("Form must not be null");
        }
        String lang = normalizeLanguage(language);
        String pluginName = isNonBlank(requestedPluginName)
                ? sanitizeIdent(requestedPluginName.trim())
                : defaultPluginName(form.id());

        boolean useLiveCodeWorkspace = codeWorkspaceManager != null
                && (!isNonBlank(gitRepo) || "code".equalsIgnoreCase(gitRepo.trim()))
                && !commitToGit;
        if (useLiveCodeWorkspace) {
            if (iamService != null) {
                iamService.requireAdmin();
            }
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("formId", form.id());
            if (form.group() != null) {
                target.put("group", form.group());
            }
            Map<String, Object> scaffolded = codeWorkspaceManager.scaffoldComponent(
                    "FORM", lang, pluginName, target, requestedFilePath, true, false);
            scaffolded.put("formId", form.id());
            return scaffolded;
        }

        String subFolder = GroupPathSupport.toFolderSubpath(form.group());
        String dirPrefix = subFolder.isEmpty() ? "" : subFolder + "/";
        String pkgSuffix = GroupPathSupport.toJavaPackageSuffix(form.group());
        String javaPkg = "org.reldb.datasheet.workspace.forms" + (pkgSuffix.isEmpty() ? "" : "." + pkgSuffix);

        String filePath;
        if (isNonBlank(requestedFilePath)) {
            filePath = requestedFilePath.trim();
        } else {
            filePath = switch (lang) {
                case "python" -> "python/forms/" + dirPrefix + toSnakeCase(pluginName) + ".py";
                case "js" -> "js/forms/" + dirPrefix + toKebabCase(pluginName) + ".js";
                default -> "java/src/main/java/" + javaPkg.replace('.', '/') + "/" + pluginName + ".java";
            };
        }

        String code = switch (lang) {
            case "python" -> generatePythonStarter(form, pluginName);
            case "js" -> generateJsStarter(form, pluginName);
            default -> generateJavaStarter(form, pluginName, javaPkg);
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
                    "Scaffold code-behind '" + pluginName + "' for form '" + form.id() + "'",
                    "Datasheet Form Designer",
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
        out.put("formId", form.id());
        if (form.group() != null) {
            out.put("group", form.group());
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

    private static String resolveDefaultDatasource(FormDefinition form) {
        if (isNonBlank(form.datasourceId()) && !"views".equalsIgnoreCase(form.datasourceId())) {
            return form.datasourceId();
        }
        for (FormWriteTarget wt : form.writeTargets()) {
            if (wt.isEnabled() && isNonBlank(wt.datasourceId())) {
                return wt.datasourceId();
            }
        }
        return form.datasourceId();
    }

    private static String resolveDefaultTable(FormDefinition form) {
        if (isNonBlank(form.datasourceId()) && !"views".equalsIgnoreCase(form.datasourceId())) {
            return form.tableName();
        }
        for (FormWriteTarget wt : form.writeTargets()) {
            if (wt.isEnabled() && isNonBlank(wt.tableName())) {
                return wt.tableName();
            }
        }
        return form.tableName();
    }

    private static String normalizeLanguage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "java";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("py")) {
            return "python";
        }
        if (lower.equals("js") || lower.contains("javascript") || lower.contains("node")) {
            return "js";
        }
        return "java";
    }

    private static String defaultPluginName(String formId) {
        StringBuilder sb = new StringBuilder();
        for (String part : formId.split("[^A-Za-z0-9]+")) {
            if (part.isEmpty()) continue;
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        if (sb.isEmpty() || !Character.isJavaIdentifierStart(sb.charAt(0))) {
            sb.insert(0, "Form");
        }
        sb.append("CodeBehindPlugin");
        return sb.toString();
    }

    private static String toSnakeCase(String raw) {
        String replaced = raw.replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .replaceAll("[^A-Za-z0-9]+", "_")
                .replaceAll("^_+|_+$", "")
                .toLowerCase(Locale.ROOT);
        return replaced.isEmpty() ? "form_code_behind" : replaced;
    }

    private static String toKebabCase(String raw) {
        String replaced = raw.replaceAll("([a-z0-9])([A-Z])", "$1-$2")
                .replaceAll("[^A-Za-z0-9]+", "-")
                .replaceAll("^-+|-+$", "")
                .toLowerCase(Locale.ROOT);
        return replaced.isEmpty() ? "form-code-behind" : replaced;
    }

    private static List<String> collectFieldIdentifiers(FormDefinition form) {
        Set<String> seen = new LinkedHashSet<>();
        for (FormCell cell : form.cells()) {
            if (cell.contentKind() == FormCellContentKind.WIDGET && cell.widget() != null
                    && isNonBlank(cell.widget().fieldName())) {
                seen.add(cell.widget().fieldName().trim());
            }
        }
        return new ArrayList<>(seen);
    }

    private static List<String> collectButtonHandlers(FormDefinition form) {
        Set<String> seen = new LinkedHashSet<>();
        for (FormCell cell : form.cells()) {
            if (cell.contentKind() != FormCellContentKind.WIDGET || cell.widget() == null) {
                continue;
            }
            FormWidget w = cell.widget();
            if (w.type() != FormWidgetType.BUTTON) {
                continue;
            }
            Object rawHandler = w.properties().get("handler");
            String base = rawHandler != null && !String.valueOf(rawHandler).isBlank()
                    ? String.valueOf(rawHandler).trim()
                    : (isNonBlank(w.widgetId()) ? w.widgetId().trim() : toCamelIdent(w.label()));
            String clean = sanitizeIdent(base);
            if (!clean.toLowerCase(Locale.ROOT).endsWith("_click")) {
                clean = clean + "_Click";
            }
            seen.add(clean);
        }
        return new ArrayList<>(seen);
    }

    private static String sanitizeIdent(String raw) {
        if (raw == null || raw.isBlank()) {
            return "field";
        }
        String clean = raw.replaceAll("[^A-Za-z0-9_]", "_");
        if (!Character.isJavaIdentifierStart(clean.charAt(0))) {
            clean = "_" + clean;
        }
        return clean;
    }

    private static String toCamelIdent(String raw) {
        if (raw == null || raw.isBlank()) {
            return "btnAction";
        }
        StringBuilder sb = new StringBuilder();
        boolean upperNext = false;
        for (String part : raw.trim().split("[^A-Za-z0-9]+")) {
            if (part.isEmpty()) continue;
            if (!upperNext) {
                sb.append(Character.toLowerCase(part.charAt(0))).append(part.substring(1));
                upperNext = true;
            } else {
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
        }
        return sb.isEmpty() ? "btnAction" : sanitizeIdent(sb.toString());
    }

    private static String generateJavaStarter(FormDefinition form, String pluginName, String javaPkg) {
        List<String> fields = collectFieldIdentifiers(form);
        List<String> buttons = collectButtonHandlers(form);
        StringBuilder sb = new StringBuilder();
        sb.append("package ").append(javaPkg).append(";\n\n");
        sb.append("import org.reldb.datasheet.sdk.CellContext;\n");
        sb.append("import org.reldb.datasheet.sdk.FormCodeBehindPlugin;\n");
        sb.append("import org.reldb.datasheet.sdk.FormEventRequest;\n");
        sb.append("import org.reldb.datasheet.sdk.FormEventResponse;\n\n");
        sb.append("import java.util.LinkedHashMap;\n");
        sb.append("import java.util.Map;\n\n");
        sb.append("public class ").append(pluginName).append(" implements FormCodeBehindPlugin {\n\n");
        sb.append("    private CellContext ctx;\n\n");
        sb.append("    @Override\n");
        sb.append("    public String getName() {\n");
        sb.append("        return \"").append(pluginName).append("\";\n");
        sb.append("    }\n\n");
        sb.append("    @Override\n");
        String safeFormId = escapeStringLiteral(form.id());
        sb.append("    public String getDescription() {\n");
        sb.append("        return \"Code-behind logic for form '").append(safeFormId).append("'.\";\n");
        sb.append("    }\n\n");
        sb.append("    @Override\n");
        sb.append("    public void onAttach(CellContext context) {\n");
        sb.append("        this.ctx = context;\n");
        sb.append("    }\n\n");
        sb.append("    @Override\n");
        sb.append("    public FormEventResponse onOpen(FormEventRequest req) {\n");
        sb.append("        return FormEventResponse.message(\"Loaded ").append(pluginName).append("\");\n");
        sb.append("    }\n\n");
        sb.append("    @Override\n");
        sb.append("    public FormEventResponse onCurrent(FormEventRequest req) {\n");
        sb.append("        return FormEventResponse.ok();\n");
        sb.append("    }\n\n");
        sb.append("    @Override\n");
        sb.append("    public FormEventResponse onBeforeSave(FormEventRequest req) {\n");
        sb.append("        // Validate or transform req.getValues() before saving; return FormEventResponse.cancel(...) to abort.\n");
        sb.append("        return FormEventResponse.ok();\n");
        sb.append("    }\n");
        if (!fields.isEmpty()) {
            String sampleField = sanitizeIdent(fields.getFirst());
            sb.append("\n    public FormEventResponse ").append(sampleField).append("_Change(FormEventRequest req) {\n");
            sb.append("        // Invoked when field '").append(fields.getFirst()).append("' changes.\n");
            sb.append("        return FormEventResponse.ok();\n");
            sb.append("    }\n");
        }
        for (String btnHandler : buttons) {
            sb.append("\n    public FormEventResponse ").append(btnHandler).append("(FormEventRequest req) {\n");
            sb.append("        // Use ctx.executeQuery(...) / ctx.updateRow(...) to read or mutate Cell datasources.\n");
            sb.append("        return FormEventResponse.message(\"Executed ").append(btnHandler).append("\", \"ok\");\n");
            sb.append("    }\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String generatePythonStarter(FormDefinition form, String pluginName) {
        List<String> fields = collectFieldIdentifiers(form);
        List<String> buttons = collectButtonHandlers(form);
        StringBuilder sb = new StringBuilder();
        String safeFormId = escapeStringLiteral(form.id());
        sb.append("\"\"\"Code-behind plugin for form '").append(safeFormId).append("'.\"\"\"\n\n");
        sb.append("from typing import Any, Dict\n\n\n");
        sb.append("class ").append(pluginName).append(":\n");
        sb.append("    DESCRIPTION = \"Code-behind logic for form '").append(safeFormId).append("'.\"\n\n");
        sb.append("    def __init__(self):\n");
        sb.append("        self.ctx = None\n\n");
        sb.append("    def get_name(self) -> str:\n");
        sb.append("        return \"").append(pluginName).append("\"\n\n");
        sb.append("    def on_attach(self, context: Any) -> None:\n");
        sb.append("        self.ctx = context\n\n");
        sb.append("    def on_open(self, request: Dict[str, Any]) -> Dict[str, Any]:\n");
        sb.append("        return {\"message\": \"Loaded ").append(pluginName).append("\", \"messageLevel\": \"info\"}\n\n");
        sb.append("    def on_current(self, request: Dict[str, Any]) -> Dict[str, Any]:\n");
        sb.append("        return {}\n\n");
        sb.append("    def on_before_save(self, request: Dict[str, Any]) -> Dict[str, Any]:\n");
        sb.append("        # Return {\"cancel\": True, \"fieldErrors\": {...}} to veto saving.\n");
        sb.append("        return {}\n");
        if (!fields.isEmpty()) {
            String fn = toSnakeCase(fields.getFirst()) + "_change";
            sb.append("\n    def ").append(fn).append("(self, request: Dict[str, Any]) -> Dict[str, Any]:\n");
            sb.append("        return {}\n");
        }
        for (String btnHandler : buttons) {
            String fn = toSnakeCase(btnHandler);
            sb.append("\n    def ").append(fn).append("(self, request: Dict[str, Any]) -> Dict[str, Any]:\n");
            sb.append("        # Use self.ctx.update_row(...) / self.ctx.execute_query(...) for datasource updates.\n");
            sb.append("        return {\"message\": \"Executed ").append(btnHandler).append("\", \"messageLevel\": \"ok\"}\n");
        }
        return sb.toString();
    }

    private static String generateJsStarter(FormDefinition form, String pluginName) {
        List<String> fields = collectFieldIdentifiers(form);
        List<String> buttons = collectButtonHandlers(form);
        StringBuilder sb = new StringBuilder();
        sb.append("\"use strict\";\n\n");
        sb.append("class ").append(pluginName).append(" {\n");
        sb.append("    getName() {\n");
        sb.append("        return \"").append(pluginName).append("\";\n");
        sb.append("    }\n\n");
        String safeFormId = escapeStringLiteral(form.id());
        sb.append("    getDescription() {\n");
        sb.append("        return \"Code-behind logic for form '").append(safeFormId).append("'.\";\n");
        sb.append("    }\n\n");
        sb.append("    onAttach(context) {\n");
        sb.append("        this.ctx = context;\n");
        sb.append("    }\n\n");
        sb.append("    form_Open(request) {\n");
        sb.append("        return { message: \"Loaded ").append(pluginName).append("\", messageLevel: \"info\" };\n");
        sb.append("    }\n\n");
        sb.append("    form_Current(request) {\n");
        sb.append("        return {};\n");
        sb.append("    }\n\n");
        sb.append("    form_BeforeUpdate(request) {\n");
        sb.append("        // Return { cancel: true, fieldErrors: { ... } } to abort saving.\n");
        sb.append("        return {};\n");
        sb.append("    }\n");
        if (!fields.isEmpty()) {
            String fn = sanitizeIdent(fields.getFirst()) + "_Change";
            sb.append("\n    ").append(fn).append("(request) {\n");
            sb.append("        return {};\n");
            sb.append("    }\n");
        }
        for (String btnHandler : buttons) {
            sb.append("\n    async ").append(btnHandler).append("(request) {\n");
            sb.append("        // Use await this.ctx.updateRow(...) / executeQuery(...) to update datasources.\n");
            sb.append("        return { message: \"Executed ").append(btnHandler).append("\", messageLevel: \"ok\" };\n");
            sb.append("    }\n");
        }
        sb.append("}\n\n");
        sb.append("module.exports = { ").append(pluginName).append(" };\n");
        return sb.toString();
    }

    private static String escapeStringLiteral(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
