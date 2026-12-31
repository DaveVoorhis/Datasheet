package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.mcp.tools.ApplicationAndReportTools;
import org.reldb.datasheet.mcp.tools.DataCrudAndQueryTools;
import org.reldb.datasheet.mcp.tools.DatasheetAndSiteTools;
import org.reldb.datasheet.mcp.tools.DatasourceAdminTools;
import org.reldb.datasheet.mcp.tools.DerivedViewTools;
import org.reldb.datasheet.mcp.tools.FormTools;
import org.reldb.datasheet.mcp.tools.LogicGitAndTxTools;
import org.reldb.datasheet.mcp.tools.ResourceAndEndpointTools;
import org.reldb.datasheet.mcp.tools.SchemaAndMigrationTools;
import org.reldb.datasheet.mcp.tools.UpdateTools;
import org.reldb.datasheet.store.DatasheetContext;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.store.DatasourceRenameRecord;
import org.reldb.datasheet.store.DatasourceRenamedException;
import org.reldb.datasheet.tx.TransactionCoordinator;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.reldb.datasheet.mcp.McpArgs.optText;

/**
 * Thin facade registering all modular MCP tool groups ({@link McpToolModule}) and dispatching calls
 * with structured error handling and datasource-rename advice.
 */
public class McpToolRegistry {

    @FunctionalInterface
    public interface ToolHandler {
        Map<String, Object> execute(JsonNode args) throws Exception;
    }

    public record ToolSpec(
            String name,
            String title,
            String description,
            Map<String, Object> inputSchema,
            Map<String, Object> annotations,
            ToolHandler handler) {

        public Map<String, Object> toProtocolMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("title", title);
            map.put("description", description);
            map.put("inputSchema", inputSchema);
            if (annotations != null && !annotations.isEmpty()) {
                map.put("annotations", annotations);
            }
            return map;
        }
    }

    private static final Map<String, String> TOOL_ALIASES = Map.of(
            "get_cell_info", "get_site_info"
    );

    private final Map<String, ToolSpec> tools = new LinkedHashMap<>();

    public McpToolRegistry(
            SiteConfig config,
            DatasheetManager datasheetManager,
            DatasheetBackupService datasheetBackupService,
            IamService iamService,
            WorkerPoolRegistry workerPool,
            TransactionCoordinator txCoordinator) {
        McpServerContext context = new McpServerContext(
                config, datasheetManager, datasheetBackupService, iamService, workerPool, txCoordinator);

        List<McpToolModule> modules = List.of(
                new DatasheetAndSiteTools(context),
                new DatasourceAdminTools(context),
                new DerivedViewTools(context),
                new UpdateTools(context),
                new SchemaAndMigrationTools(context),
                new DataCrudAndQueryTools(context),
                new ResourceAndEndpointTools(context),
                new LogicGitAndTxTools(context),
                new FormTools(context),
                new ApplicationAndReportTools(context)
        );
        for (McpToolModule module : modules) {
            module.register(spec -> tools.put(spec.name(), spec));
        }
    }

    public static String canonicalizeToolName(String name) {
        if (name == null) {
            return null;
        }
        return TOOL_ALIASES.getOrDefault(name, name);
    }

    public String canonicalToolName(String name) {
        return canonicalizeToolName(name);
    }

    public Set<String> registeredToolNames() {
        return Collections.unmodifiableSet(tools.keySet());
    }

    public List<Map<String, Object>> listToolDescriptors() {
        return tools.values().stream().map(ToolSpec::toProtocolMap).toList();
    }

    public List<Map<String, Object>> listToolDescriptors(
            McpAccessPolicy accessPolicy,
            McpAccessPolicy.ResolvedPolicy resolved) {
        if (accessPolicy == null || resolved == null) {
            return listToolDescriptors();
        }
        return tools.values().stream()
                .filter(spec -> accessPolicy.isToolVisible(spec.name(), resolved))
                .map(spec -> accessPolicy.projectToolDescriptor(spec, resolved))
                .toList();
    }

    public boolean hasTool(String name) {
        if (name == null) {
            return false;
        }
        return tools.containsKey(canonicalizeToolName(name));
    }

    public Map<String, Object> callTool(String name, JsonNode arguments) {
        String canonical = name == null ? null : TOOL_ALIASES.getOrDefault(name, name);
        ToolSpec spec = canonical == null ? null : tools.get(canonical);
        if (spec == null) {
            throw new IllegalArgumentException("Unknown tool: " + name);
        }
        JsonNode safeArgs = (arguments == null || arguments.isNull())
                ? JsonSupport.MAPPER.createObjectNode()
                : arguments;
        try {
            Map<String, Object> data = spec.handler().execute(safeArgs);
            return successResult(data);
        } catch (SecurityException e) {
            throw e;
        } catch (DatasourceRenamedException e) {
            return renameErrorResult(e.getMessage(), e.getRenameRecord());
        } catch (McpServerContext.ToolExecutionException e) {
            return errorResult(e.getMessage(), e.details());
        } catch (Exception e) {
            Optional<DatasourceRenameRecord> renameOpt = detectRenamedArg(safeArgs);
            if (renameOpt.isPresent()) {
                DatasourceRenameRecord rec = renameOpt.get();
                return renameErrorResult(rec.adviceMessage(), rec);
            }
            String msg = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName()
                    : e.getMessage();
            return errorResult(msg, null);
        }
    }

    private Optional<DatasourceRenameRecord> detectRenamedArg(JsonNode args) {
        if (args == null || !args.isObject()) {
            return Optional.empty();
        }
        @SuppressWarnings("resource")
        DatasheetRuntime rt = DatasheetContext.current();
        if (rt == null) {
            return Optional.empty();
        }
        String dsId = optText(args, "datasourceId");
        String tbl = optText(args, "tableName");
        if (tbl != null && (dsId == null || "views".equalsIgnoreCase(dsId))) {
            Optional<DatasourceRenameRecord> viewRen = rt.findDatasourceRename("VIEW", tbl);
            if (viewRen.isPresent()) {
                return viewRen;
            }
        }
        if (tbl != null && "updates".equalsIgnoreCase(dsId)) {
            Optional<DatasourceRenameRecord> updRen = rt.findDatasourceRename("UPDATE", tbl);
            if (updRen.isPresent()) {
                return updRen;
            }
        }
        for (String key : List.of("datasourceId", "id", "oldId")) {
            String candidate = optText(args, key);
            if (candidate != null) {
                Optional<DatasourceRenameRecord> found = rt.findDatasourceRenameAnyKind(candidate);
                if (found.isPresent()) {
                    return found;
                }
            }
        }
        String repo = optText(args, "repo");
        if (repo != null) {
            return rt.findDatasourceRename("GIT", repo);
        }
        return Optional.empty();
    }

    private static Map<String, Object> successResult(Map<String, Object> data) {
        String json;
        try {
            json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(data);
        } catch (Exception e) {
            json = String.valueOf(data);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", List.of(Map.of("type", "text", "text", json)));
        res.put("structuredContent", data);
        res.put("isError", false);
        return res;
    }

    private static Map<String, Object> errorResult(String message, Map<String, Object> details) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", message);
        if (details != null && !details.isEmpty()) {
            payload.putAll(details);
        }
        String json;
        try {
            json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(payload);
        } catch (Exception e) {
            json = "{\"error\":\"" + message.replace("\"", "'") + "\"}";
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", List.of(Map.of("type", "text", "text", json)));
        res.put("structuredContent", payload);
        res.put("isError", true);
        return res;
    }

    private static Map<String, Object> renameErrorResult(String message, DatasourceRenameRecord rec) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("code", "DATASOURCE_RENAMED");
        details.put("kind", rec.kind());
        details.put("oldId", rec.oldId());
        details.put("newId", rec.newId());
        details.put("renamedAt", rec.renamedAt());
        details.put("advice", "Update your reference from '" + rec.oldId() + "' to '" + rec.newId() + "'.");
        return errorResult(message, details);
    }
}
