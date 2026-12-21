package org.reldb.datasheet.cell.engine.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationPackageService;
import org.reldb.datasheet.cell.engine.app.ApplicationService;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.code.CodeWorkspaceManager;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenameRecord;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenamedException;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDispatcher;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.execution.GitArtifactService;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.WorkerPoolRegistry;
import org.reldb.datasheet.cell.engine.file.FileDataService;
import org.reldb.datasheet.cell.engine.file.FileDatasourceCatalog;
import org.reldb.datasheet.cell.engine.form.FormCodeBehindService;
import org.reldb.datasheet.cell.engine.form.FormService;
import org.reldb.datasheet.cell.engine.form.FormViewWriteService;
import org.reldb.datasheet.cell.engine.form.SubformQueryService;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.lookup.LookupRegistry;
import org.reldb.datasheet.cell.engine.lookup.LookupService;
import org.reldb.datasheet.cell.engine.mcp.tools.ApplicationAndReportTools;
import org.reldb.datasheet.cell.engine.mcp.tools.DataCrudAndQueryTools;
import org.reldb.datasheet.cell.engine.mcp.tools.DatasheetAndCellTools;
import org.reldb.datasheet.cell.engine.mcp.tools.DatasourceAdminTools;
import org.reldb.datasheet.cell.engine.mcp.tools.DerivedViewTools;
import org.reldb.datasheet.cell.engine.mcp.tools.FormTools;
import org.reldb.datasheet.cell.engine.mcp.tools.LogicGitAndTxTools;
import org.reldb.datasheet.cell.engine.mcp.tools.ResourceAndEndpointTools;
import org.reldb.datasheet.cell.engine.mcp.tools.SchemaAndMigrationTools;
import org.reldb.datasheet.cell.engine.mcp.tools.UpdateTools;
import org.reldb.datasheet.cell.engine.migration.LiquibaseMigrationService;
import org.reldb.datasheet.cell.engine.migrator.DatabaseMigratorService;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.report.ReportExportService;
import org.reldb.datasheet.cell.engine.report.ReportService;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.engine.rest.RestDataService;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.engine.update.UpdateCatalog;
import org.reldb.datasheet.cell.engine.update.UpdateService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.reldb.datasheet.cell.engine.mcp.McpArgs.optText;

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

    private final McpServerContext context;
    private final Map<String, ToolSpec> tools = new LinkedHashMap<>();

    public McpToolRegistry(
            CellConfig config,
            DatasourceCatalog catalog,
            RestDatasourceCatalog restCatalog,
            ExternalDsCatalog externalDsCatalog,
            DerivedDatasourceCatalog derivedCatalog,
            SchemaIntrospector introspector,
            JdbcDataService dataService,
            RestDataService restDataService,
            ExternalDsDataService externalDsDataService,
            DerivedDataService derivedDataService,
            ExposedResourceService exposedResourceService,
            DataProviderRegistry providerRegistry,
            GitRepositoryManager gitManager,
            HookRegistry hookRegistry,
            LogicExecutor logicExecutor,
            GuardedMutationService mutationService,
            EndpointRegistry endpointRegistry,
            EndpointDispatcher endpointDispatcher,
            GitEndpointManifestLoader manifestLoader,
            CellRegistry cellRegistry,
            DatasheetManager datasheetManager) {
        this.context = new McpServerContext(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                dataService, restDataService, externalDsDataService, derivedDataService, exposedResourceService,
                providerRegistry, gitManager, hookRegistry, logicExecutor, mutationService,
                endpointRegistry, endpointDispatcher, manifestLoader, cellRegistry, datasheetManager);

        List<McpToolModule> modules = List.of(
                new DatasheetAndCellTools(context),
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

    public void setIamService(IamService iamService) { context.setIamService(iamService); }
    public void setArtifactService(GitArtifactService artifactService) { context.setArtifactService(artifactService); }
    public void setWorkerPool(WorkerPoolRegistry workerPool) { context.setWorkerPool(workerPool); }
    public void setCodeWorkspaceManager(CodeWorkspaceManager codeWorkspaceManager) { context.setCodeWorkspaceManager(codeWorkspaceManager); }
    public void setTxCoordinator(TransactionCoordinator txCoordinator) { context.setTxCoordinator(txCoordinator); }
    public void setMigrationService(LiquibaseMigrationService migrationService) { context.setMigrationService(migrationService); }
    public void setDatabaseMigratorService(DatabaseMigratorService databaseMigratorService) { context.setDatabaseMigratorService(databaseMigratorService); }
    public void setLookupRegistry(LookupRegistry lookupRegistry) { context.setLookupRegistry(lookupRegistry); }
    public void setLookupService(LookupService lookupService) { context.setLookupService(lookupService); }
    public void setProgrammaticCatalog(ProgrammaticDatasourceCatalog programmaticCatalog) { context.setProgrammaticCatalog(programmaticCatalog); }
    public void setProgrammaticDataService(ProgrammaticDataService programmaticDataService) { context.setProgrammaticDataService(programmaticDataService); }
    public void setFileCatalog(FileDatasourceCatalog fileCatalog) { context.setFileCatalog(fileCatalog); }
    public void setFileDataService(FileDataService fileDataService) { context.setFileDataService(fileDataService); }
    public void setTypeService(DatasheetTypeService typeService) { context.setTypeService(typeService); }
    public void setFormService(FormService formService) { context.setFormService(formService); }
    public void setFormCodeBehindService(FormCodeBehindService formCodeBehindService) { context.setFormCodeBehindService(formCodeBehindService); }
    public void setFormViewWriteService(FormViewWriteService formViewWriteService) { context.setFormViewWriteService(formViewWriteService); }
    public void setSubformQueryService(SubformQueryService subformQueryService) { context.setSubformQueryService(subformQueryService); }
    public void setApplicationService(ApplicationService applicationService) { context.setApplicationService(applicationService); }
    public void setApplicationPackageService(ApplicationPackageService applicationPackageService) { context.setApplicationPackageService(applicationPackageService); }
    public void setReportService(ReportService reportService) { context.setReportService(reportService); }
    public void setReportExportService(ReportExportService reportExportService) { context.setReportExportService(reportExportService); }
    public void setUpdateCatalog(UpdateCatalog updateCatalog) { context.setUpdateCatalog(updateCatalog); }
    public void setUpdateService(UpdateService updateService) { context.setUpdateService(updateService); }

    public List<Map<String, Object>> listToolDescriptors() {
        return tools.values().stream().map(ToolSpec::toProtocolMap).toList();
    }

    public boolean hasTool(String name) {
        return name != null && tools.containsKey(name);
    }

    public Map<String, Object> callTool(String name, JsonNode arguments) {
        ToolSpec spec = tools.get(name);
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
        var dm = context.getDatasheetManager();
        String dsId = optText(args, "datasourceId");
        String tbl = optText(args, "tableName");
        if (tbl != null && (dsId == null || "views".equalsIgnoreCase(dsId))) {
            Optional<DatasourceRenameRecord> viewRen = dm.findDatasourceRename("VIEW", tbl);
            if (viewRen.isPresent()) {
                return viewRen;
            }
        }
        if (tbl != null && "updates".equalsIgnoreCase(dsId)) {
            Optional<DatasourceRenameRecord> updRen = dm.findDatasourceRename("UPDATE", tbl);
            if (updRen.isPresent()) {
                return updRen;
            }
        }
        for (String key : List.of("datasourceId", "id", "oldId")) {
            String candidate = optText(args, key);
            if (candidate != null) {
                Optional<DatasourceRenameRecord> found = dm.findDatasourceRenameAnyKind(candidate);
                if (found.isPresent()) {
                    return found;
                }
            }
        }
        String repo = optText(args, "repo");
        if (repo != null) {
            return dm.findDatasourceRename("GIT", repo);
        }
        return Optional.empty();
    }

    private static Map<String, Object> renameErrorResult(String message, DatasourceRenameRecord rec) {
        return errorResult(message, Map.of(
                "code", "DATASOURCE_RENAMED",
                "kind", rec.kind(),
                "oldId", rec.oldId(),
                "newId", rec.newId(),
                "renamedAt", rec.renamedAt(),
                "advice", "Update your reference from '" + rec.oldId() + "' to '" + rec.newId() + "'."));
    }

    private static Map<String, Object> successResult(Map<String, Object> data) {
        Map<String, Object> result = new LinkedHashMap<>();
        String jsonText;
        try {
            jsonText = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(data);
        } catch (Exception e) {
            jsonText = String.valueOf(data);
        }
        result.put("content", List.of(Map.of("type", "text", "text", jsonText)));
        result.put("structuredContent", data);
        result.put("isError", false);
        return result;
    }

    private static Map<String, Object> errorResult(String message, Map<String, Object> details) {
        Map<String, Object> result = new LinkedHashMap<>();
        String text = message;
        if (details != null && !details.isEmpty()) {
            try {
                text = message + "\n" + JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(details);
            } catch (Exception ignored) {
            }
        }
        result.put("content", List.of(Map.of("type", "text", "text", text)));
        result.put("isError", true);
        return result;
    }
}
