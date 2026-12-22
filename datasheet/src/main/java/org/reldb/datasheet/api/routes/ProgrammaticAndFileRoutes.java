package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.file.FileDatasourceFormat;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.api.RouterSupport;

/**
 * Route module for ProgrammaticAndFile.
 */
@RequiredArgsConstructor
public class ProgrammaticAndFileRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/programmatic").blockingHandler(s.blocking(this::handleListProgrammaticDatasources), false);
        router.post("/api/v1/programmatic").blockingHandler(s.blocking(this::handleRegisterProgrammaticDatasource), false);
        router.get("/api/v1/programmatic/:id/config").blockingHandler(s.blocking(this::handleGetProgrammaticConfig), false);
        router.patch("/api/v1/programmatic/:id").blockingHandler(s.blocking(this::handleUpdateProgrammaticDatasource), false);
        router.put("/api/v1/programmatic/:id").blockingHandler(s.blocking(this::handleUpdateProgrammaticDatasource), false);
        router.delete("/api/v1/programmatic/:id").blockingHandler(s.blocking(this::handleUnregisterProgrammaticDatasource), false);
        router.get("/api/v1/programmatic/:id/tables").blockingHandler(s.blocking(this::handleListProgrammaticTables), false);
        router.get("/api/v1/programmatic/:id/tables/:table/schema").blockingHandler(s.blocking(this::handleProgrammaticSchema), false);
        router.get("/api/v1/programmatic/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleListProgrammaticRows), false);
        router.post("/api/v1/programmatic/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleInsertProgrammaticRow), false);
        router.patch("/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateProgrammaticRow), false);
        router.put("/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateProgrammaticRow), false);
        router.delete("/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleDeleteProgrammaticRow), false);
        router.post("/api/v1/programmatic/:id/query").blockingHandler(s.blocking(this::handleQueryProgrammatic), false);
        router.get("/api/v1/files").blockingHandler(s.blocking(this::handleListFileDatasources), false);
        router.get("/api/v1/files/browse").blockingHandler(s.blocking(this::handleBrowseFiles), false);
        router.get("/api/v1/files/probe").blockingHandler(s.blocking(this::handleProbeFile), false);
        router.post("/api/v1/files/probe").blockingHandler(s.blocking(this::handleProbeFile), false);
        router.post("/api/v1/files").blockingHandler(s.blocking(this::handleRegisterFileDatasource), false);
        router.get("/api/v1/files/:id/config").blockingHandler(s.blocking(this::handleGetFileConfig), false);
        router.patch("/api/v1/files/:id").blockingHandler(s.blocking(this::handleUpdateFileDatasource), false);
        router.put("/api/v1/files/:id").blockingHandler(s.blocking(this::handleUpdateFileDatasource), false);
        router.delete("/api/v1/files/:id").blockingHandler(s.blocking(this::handleUnregisterFileDatasource), false);
        router.get("/api/v1/files/:id/tables").blockingHandler(s.blocking(this::handleListFileTables), false);
        router.get("/api/v1/files/:id/text").blockingHandler(s.blocking(this::handleGetFileText), false);
        router.put("/api/v1/files/:id/text").blockingHandler(s.blocking(this::handlePutFileText), false);
        router.get("/api/v1/files/:id/tables/:table/schema").blockingHandler(s.blocking(this::handleFileSchema), false);
        router.post("/api/v1/files/:id/tables/:table/columns").blockingHandler(s.blocking(this::handleAddFileColumn), false);
        router.get("/api/v1/files/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleListFileRows), false);
        router.post("/api/v1/files/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleInsertFileRow), false);
        router.patch("/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateFileRow), false);
        router.put("/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateFileRow), false);
        router.delete("/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleDeleteFileRow), false);
    }


    private void handleListProgrammaticDatasources(RoutingContext ctx) {
        List<Map<String, Object>> filtered = s.buildProgrammaticSummaries().stream()
                .filter(ds -> s.canReadDatasource(String.valueOf(ds.get("datasourceId"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("programmaticDatasources", filtered));
    }

    private void handleRegisterProgrammaticDatasource(RoutingContext ctx) {
        try {
            s.iamService.requireDatasourcePermission("prog:*", IamAction.ALTER);
            if (s.programmaticCatalog == null || s.programmaticDataService == null) {
                JsonSupport.sendError(ctx, 500, "Programmatic datasources are unavailable");
                return;
            }
            ProgrammaticDatasourceConfig cfg = JsonSupport.readBody(ctx, ProgrammaticDatasourceConfig.class);
            s.programmaticCatalog.register(cfg);
            s.programmaticDataService.invalidateCache(cfg.id());
            s.datasheetManager.clearRenameRecord("PROGRAMMATIC", cfg.id());
            s.datasheetManager.persistActive();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "registered");
            out.put("id", cfg.id());
            out.put("datasourceId", cfg.fullDatasourceId());
            out.put("pluginName", cfg.pluginName());
            out.put("runtime", cfg.runtime());
            out.put("configuredReadOnly", cfg.readOnly());
            try {
                out.put("tables", s.programmaticDataService.listTables(cfg.id()));
                out.put("readOnly", s.programmaticDataService.isReadOnly(cfg.id()));
                out.put("supportsQuery", s.programmaticDataService.supportsQuery(cfg.id()));
            } catch (Exception e) {
                out.put("tables", List.of());
                out.put("probeError", e.getMessage());
                out.put("readOnly", cfg.readOnly());
                out.put("supportsQuery", Boolean.TRUE.equals(cfg.supportsQuery()));
            }
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGetProgrammaticConfig(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("prog:" + ProgrammaticDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            ProgrammaticDatasourceConfig cfg = s.programmaticCatalog.get(id);
            JsonSupport.sendJson(ctx, 200, cfg);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        }
    }

    private void handleUpdateProgrammaticDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("prog:" + ProgrammaticDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            ProgrammaticDatasourceConfig existing = s.programmaticCatalog.get(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);

            String pluginName = RouterSupport.textOrNull(body, "pluginName") != null
                    ? RouterSupport.textOrNull(body, "pluginName")
                    : existing.pluginName();
            String runtime = RouterSupport.textOrNull(body, "runtime") != null
                    ? RouterSupport.textOrNull(body, "runtime")
                    : existing.runtime();
            String gitRepo = body.has("gitRepo") ? RouterSupport.textOrNull(body, "gitRepo") : existing.gitRepo();
            String gitCommitHash = body.has("gitCommitHash")
                    ? RouterSupport.textOrNull(body, "gitCommitHash")
                    : existing.gitCommitHash();
            boolean readOnly = body.has("readOnly") && !body.get("readOnly").isNull()
                    ? body.get("readOnly").asBoolean()
                    : existing.readOnly();
            Boolean supportsQuery = body.has("supportsQuery")
                    ? (body.get("supportsQuery").isNull() ? null : body.get("supportsQuery").asBoolean())
                    : existing.supportsQuery();
            String description = body.has("description")
                    ? RouterSupport.textOrNull(body, "description")
                    : existing.description();
            Map<String, Object> cfgMap = body.has("config") && body.get("config").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("config"), new TypeReference<>() {})
                    : existing.config();

            ProgrammaticDatasourceConfig updated = new ProgrammaticDatasourceConfig(
                    existing.id(), pluginName, runtime, gitRepo, gitCommitHash,
                    readOnly, supportsQuery, description, cfgMap);
            s.programmaticCatalog.register(updated);
            s.programmaticDataService.invalidateCache(updated.id());

            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !ProgrammaticDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = s.datasheetManager.renameDatasource("PROGRAMMATIC", updated.id(), newId);
                s.publishDatasourceRenamedEvent(renameRes);
                updated = s.programmaticCatalog.get(String.valueOf(renameRes.get("bareNewId")));
            }
            s.datasheetManager.persistActive();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("id", updated.id());
            out.put("datasourceId", updated.fullDatasourceId());
            out.put("pluginName", updated.pluginName());
            out.put("runtime", updated.runtime());
            out.put("configuredReadOnly", updated.readOnly());
            out.put("readOnly", s.programmaticDataService.isReadOnly(updated.id()));
            out.put("supportsQuery", s.programmaticDataService.supportsQuery(updated.id()));
            out.put("description", updated.description());
            out.put("config", updated.config());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterProgrammaticDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String fullId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireDatasourcePermission(fullId, IamAction.DELETE);
            if (!s.programmaticCatalog.unregister(id)) {
                s.sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, "Programmatic datasource not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(s.datasheetManager.getActiveId(), IamResourceType.DATASOURCE, fullId);
            s.programmaticDataService.invalidateCache(id);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", ProgrammaticDatasourceCatalog.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListProgrammaticTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = s.filterReadableTables(normDs, s.programmaticDataService.listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "tables", tables,
                    "readOnly", s.programmaticDataService.isReadOnly(id),
                    "supportsQuery", s.programmaticDataService.supportsQuery(id)));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleProgrammaticSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireTablePermission(normDs, table, "read");
            TableMetadata meta = s.enrichSchema(s.programmaticDataService.inspectTable(id, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleListProgrammaticRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission(normDs, table, "read");
            QueryResult result = s.programmaticDataService.listRows(
                    id, table, RouterSupport.collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, RouterSupport.withRowEtags(result));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleInsertProgrammaticRow(RoutingContext ctx) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateProgrammaticRow(RoutingContext ctx) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteProgrammaticRow(RoutingContext ctx) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleQueryProgrammatic(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireTablePermission(normDs, "*", "read");
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null) {
                sql = "";
            }
            List<Object> params = RouterSupport.safeParamsList(body);
            QueryResult result = s.programmaticDataService.executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleListFileDatasources(RoutingContext ctx) {
        List<Map<String, Object>> filtered = s.buildFileSummaries().stream()
                .filter(ds -> s.canReadDatasource(String.valueOf(ds.get("datasourceId"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("fileDatasources", filtered));
    }

    private void handleBrowseFiles(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            if (s.fileDataService == null) {
                JsonSupport.sendError(ctx, 500, "File datasources are unavailable");
                return;
            }
            String dir = ctx.request().getParam("dir");
            JsonSupport.sendJson(ctx, 200, s.fileDataService.browseDirectory(dir));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleProbeFile(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            if (s.fileDataService == null) {
                JsonSupport.sendError(ctx, 500, "File datasources are unavailable");
                return;
            }
            String filePath;
            String rawFormat;
            String contentBase64 = null;
            String uploadedName = null;
            if (HttpMethod.POST.equals(ctx.request().method())) {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                filePath = RouterSupport.textOrNull(body, "filePath");
                rawFormat = RouterSupport.textOrNull(body, "format");
                contentBase64 = RouterSupport.textOrNull(body, "contentBase64");
                uploadedName = RouterSupport.textOrNull(body, "fileName");
            } else {
                filePath = ctx.request().getParam("filePath");
                rawFormat = ctx.request().getParam("format");
            }
            FileDatasourceFormat format = rawFormat == null || rawFormat.isBlank()
                    ? FileDatasourceFormat.AUTO
                    : FileDatasourceFormat.valueOf(rawFormat.trim().toUpperCase(java.util.Locale.ROOT));
            JsonSupport.sendJson(ctx, 200, s.fileDataService.probeFile(filePath, format, contentBase64, uploadedName));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleRegisterFileDatasource(RoutingContext ctx) {
        try {
            s.iamService.requireDatasourcePermission("file:*", IamAction.ALTER);
            if (s.fileCatalog == null || s.fileDataService == null) {
                JsonSupport.sendError(ctx, 500, "File datasources are unavailable");
                return;
            }
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String id = RouterSupport.firstText(body, "id");
            String filePath = RouterSupport.textOrNull(body, "filePath");
            String contentBase64 = RouterSupport.textOrNull(body, "contentBase64");
            String uploadedName = RouterSupport.textOrNull(body, "fileName");
            String rawFormat = RouterSupport.textOrNull(body, "format");
            FileDatasourceFormat format = rawFormat == null
                    ? FileDatasourceFormat.AUTO
                    : FileDatasourceFormat.valueOf(rawFormat.trim().toUpperCase(java.util.Locale.ROOT));
            if (contentBase64 != null) {
                String fallbackExt = switch (format) {
                    case TXT -> ".txt";
                    case XLS -> ".xls";
                    case XLSX -> ".xlsx";
                    default -> ".csv";
                };
                String targetName = uploadedName != null ? uploadedName : (filePath != null ? filePath : (id + fallbackExt));
                filePath = s.fileDataService.saveUploadedFile(targetName, contentBase64);
            }
            boolean readOnly = body.path("readOnly").asBoolean(false);
            Boolean hasHeader = body.has("hasHeader") && !body.get("hasHeader").isNull()
                    ? body.get("hasHeader").asBoolean()
                    : Boolean.TRUE;
            String delimiter = body.has("delimiter") && !body.get("delimiter").isNull()
                    ? body.get("delimiter").asText()
                    : null;
            String charset = RouterSupport.textOrNull(body, "charset");
            String primaryKeyColumn = RouterSupport.textOrNull(body, "primaryKeyColumn");
            String tableName = RouterSupport.textOrNull(body, "tableName");
            String description = RouterSupport.textOrNull(body, "description");
            boolean createIfMissing = body.path("createIfMissing").asBoolean(false);
            List<String> initialColumns = new ArrayList<>();
            if (body.has("columns") && body.get("columns").isArray()) {
                for (JsonNode colNode : body.get("columns")) {
                    if (colNode != null && !colNode.isNull()) {
                        String c = colNode.asText("").trim();
                        if (!c.isEmpty()) initialColumns.add(c);
                    }
                }
            }
            String sheetName = RouterSupport.textOrNull(body, "sheetName");
            Integer startRow = FileDatasourceConfig.parseRowNumber(body.get("startRow"));
            Integer startColumn = FileDatasourceConfig.parseColumnNumber(
                    body.has("startColumn") ? body.get("startColumn") : body.get("startCol"));
            Map<String, FileDatasourceConfig.SheetOffset> sheetOffsets =
                    FileDatasourceConfig.parseSheetOffsets(body.get("sheetOffsets"));
            String txtMode = RouterSupport.textOrNull(body, "txtMode");
            boolean splitSheets = body.path("splitSheets").asBoolean(false);

            if (!splitSheets && sheetName != null && sheetOffsets != null) {
                FileDatasourceConfig.SheetOffset resolvedOffset = new FileDatasourceConfig(
                        id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn,
                        tableName, sheetName, startRow, startColumn, sheetOffsets, txtMode, description)
                        .effectiveOffsetForSheet(sheetName);
                startRow = resolvedOffset.startRow();
                startColumn = resolvedOffset.startColumn();
                if (!body.has("hasHeader") && resolvedOffset.hasHeader() != null) {
                    hasHeader = resolvedOffset.hasHeader();
                }
                sheetOffsets = null;
            }

            FileDatasourceConfig baseCfg = new FileDatasourceConfig(
                    id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn,
                    tableName, sheetName, startRow, startColumn, sheetOffsets, txtMode, description);
            if (createIfMissing) {
                s.fileDataService.createFileIfMissing(baseCfg, initialColumns, sheetName);
            }

            FileDatasourceFormat resolvedFmt = s.fileCatalog.resolveFormat(baseCfg);
            if (splitSheets && resolvedFmt.isExcel()) {
                List<String> sheets = s.fileDataService.listWorkbookSheets(s.fileCatalog.resolveFilePath(baseCfg));
                if (sheets.size() > 1) {
                    List<FileDatasourceConfig> toRegister = s.fileCatalog.buildSplitSheetConfigs(baseCfg, sheets);
                    List<Map<String, Object>> registered = new ArrayList<>(toRegister.size());
                    try {
                        for (FileDatasourceConfig tabCfg : toRegister) {
                            s.fileCatalog.register(tabCfg);
                            List<String> tabTables = s.fileDataService.listTables(tabCfg.id());
                            s.datasheetManager.clearRenameRecord("FILE", tabCfg.id());
                            registered.add(buildRegisteredFileResponse(tabCfg, resolvedFmt, tabTables));
                        }
                    } catch (Exception e) {
                        for (FileDatasourceConfig tabCfg : toRegister) {
                            s.fileCatalog.unregister(tabCfg.id());
                        }
                        throw e;
                    }
                    s.datasheetManager.persistActive();
                    Map<String, Object> splitOut = new LinkedHashMap<>(registered.getFirst());
                    splitOut.put("splitSheets", true);
                    splitOut.put("fileDatasources", registered);
                    JsonSupport.sendJson(ctx, 201, splitOut);
                    return;
                }
            }

            s.fileCatalog.register(baseCfg);
            List<String> tables;
            try {
                tables = s.fileDataService.listTables(baseCfg.id());
            } catch (Exception e) {
                s.fileCatalog.unregister(baseCfg.id());
                throw e;
            }
            s.datasheetManager.clearRenameRecord("FILE", baseCfg.id());
            s.datasheetManager.persistActive();

            JsonSupport.sendJson(ctx, 201, buildRegisteredFileResponse(baseCfg, resolvedFmt, tables));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private Map<String, Object> buildRegisteredFileResponse(
            FileDatasourceConfig cfg,
            FileDatasourceFormat resolvedFmt,
            List<String> tables) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("datasourceId", cfg.fullDatasourceId());
        out.put("filePath", cfg.filePath());
        out.put("resolvedPath", s.fileCatalog.resolveFilePath(cfg).toString());
        out.put("format", resolvedFmt.name());
        out.put("configuredReadOnly", cfg.readOnly());
        out.put("readOnly", s.fileDataService.isReadOnly(cfg.id()));
        out.put("supportsQuery", false);
        out.put("hasHeader", cfg.effectiveHasHeader());
        out.put("delimiter", cfg.delimiter() == null ? "," : cfg.delimiter());
        out.put("charset", cfg.effectiveCharset().name());
        out.put("primaryKeyColumn", cfg.primaryKeyColumn());
        out.put("tableName", cfg.tableName());
        out.put("sheetName", cfg.sheetName());
        out.put("startRow", cfg.startRow());
        out.put("startColumn", cfg.startColumn());
        out.put("sheetOffsets", cfg.sheetOffsets());
        out.put("txtMode", cfg.effectiveTxtMode());
        out.put("description", cfg.description());
        out.put("tables", tables);
        return out;
    }

    private void handleGetFileConfig(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("file:" + FileDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            FileDatasourceConfig cfg = s.fileCatalog.get(id);
            JsonSupport.sendJson(ctx, 200, cfg);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "FILE", id, 404, e.getMessage());
        }
    }

    private void handleUpdateFileDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("file:" + FileDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            FileDatasourceConfig existing = s.fileCatalog.get(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);

            String filePath = RouterSupport.textOrNull(body, "filePath") != null ? RouterSupport.textOrNull(body, "filePath") : existing.filePath();
            String contentBase64 = RouterSupport.textOrNull(body, "contentBase64");
            String uploadedName = RouterSupport.textOrNull(body, "fileName");
            if (contentBase64 != null) {
                String targetName = uploadedName != null ? uploadedName : filePath;
                filePath = s.fileDataService.saveUploadedFile(targetName, contentBase64);
            }
            String rawFormat = RouterSupport.textOrNull(body, "format");
            FileDatasourceFormat format = rawFormat != null
                    ? FileDatasourceFormat.valueOf(rawFormat.trim().toUpperCase(java.util.Locale.ROOT))
                    : existing.format();
            boolean readOnly = body.has("readOnly") && !body.get("readOnly").isNull()
                    ? body.get("readOnly").asBoolean()
                    : existing.readOnly();
            Boolean hasHeader = body.has("hasHeader") && !body.get("hasHeader").isNull()
                    ? body.get("hasHeader").asBoolean()
                    : existing.hasHeader();
            String delimiter = body.has("delimiter")
                    ? (body.get("delimiter").isNull() || body.get("delimiter").asText().isEmpty() ? null : body.get("delimiter").asText())
                    : existing.delimiter();
            String charset = body.has("charset") ? RouterSupport.textOrNull(body, "charset") : existing.charset();
            String primaryKeyColumn = body.has("primaryKeyColumn") ? RouterSupport.textOrNull(body, "primaryKeyColumn") : existing.primaryKeyColumn();
            String tableName = body.has("tableName") ? RouterSupport.textOrNull(body, "tableName") : existing.tableName();
            String sheetName = body.has("sheetName") ? RouterSupport.textOrNull(body, "sheetName") : existing.sheetName();
            Integer startRow = body.has("startRow")
                    ? FileDatasourceConfig.parseRowNumber(body.get("startRow"))
                    : existing.startRow();
            Integer startColumn = body.has("startColumn")
                    ? FileDatasourceConfig.parseColumnNumber(body.get("startColumn"))
                    : (body.has("startCol")
                        ? FileDatasourceConfig.parseColumnNumber(body.get("startCol"))
                        : existing.startColumn());
            Map<String, FileDatasourceConfig.SheetOffset> sheetOffsets = body.has("sheetOffsets")
                    ? FileDatasourceConfig.parseSheetOffsets(body.get("sheetOffsets"))
                    : existing.sheetOffsets();
            String txtMode = body.has("txtMode") ? RouterSupport.textOrNull(body, "txtMode") : existing.txtMode();
            String description = body.has("description") ? RouterSupport.textOrNull(body, "description") : existing.description();

            FileDatasourceConfig updated = new FileDatasourceConfig(
                    existing.id(), filePath, format, readOnly, hasHeader, delimiter,
                    charset, primaryKeyColumn, tableName, sheetName, startRow, startColumn, sheetOffsets,
                    txtMode, description);
            s.fileCatalog.register(updated);

            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !FileDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = s.datasheetManager.renameDatasource("FILE", updated.id(), newId);
                s.publishDatasourceRenamedEvent(renameRes);
                updated = s.fileCatalog.get(String.valueOf(renameRes.get("bareNewId")));
            }
            s.datasheetManager.persistActive();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("id", updated.id());
            out.put("datasourceId", updated.fullDatasourceId());
            out.put("filePath", updated.filePath());
            out.put("resolvedPath", s.fileCatalog.resolveFilePath(updated).toString());
            out.put("format", s.fileCatalog.resolveFormat(updated).name());
            out.put("configuredReadOnly", updated.readOnly());
            out.put("readOnly", s.fileDataService.isReadOnly(updated.id()));
            out.put("supportsQuery", false);
            out.put("hasHeader", updated.effectiveHasHeader());
            out.put("delimiter", updated.delimiter() == null ? "," : updated.delimiter());
            out.put("charset", updated.effectiveCharset().name());
            out.put("primaryKeyColumn", updated.primaryKeyColumn());
            out.put("tableName", updated.tableName());
            out.put("sheetName", updated.sheetName());
            out.put("startRow", updated.startRow());
            out.put("startColumn", updated.startColumn());
            out.put("sheetOffsets", updated.sheetOffsets());
            out.put("txtMode", updated.effectiveTxtMode());
            out.put("description", updated.description());
            out.put("tables", s.fileDataService.listTables(updated.id()));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "FILE", id, s.fileCatalog != null && s.fileCatalog.contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterFileDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String fullId = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireDatasourcePermission(fullId, IamAction.DELETE);
            if (s.fileCatalog == null || !s.fileCatalog.unregister(id)) {
                s.sendMissingOrRenamedError(ctx, "FILE", id, 404, "File datasource not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(s.datasheetManager.getActiveId(), IamResourceType.DATASOURCE, fullId);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", FileDatasourceCatalog.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleGetFileText(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = s.fileDataService.listTables(id);
            String table = tables.isEmpty() ? id : tables.getFirst();
            s.iamService.requireTablePermission(normDs, table, "read");
            Map<String, Object> data = s.fileDataService.readRawText(id);
            String etag = HttpEtagSupport.strongEtagFromBytes(
                    String.valueOf(data.getOrDefault("content", "")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
                return;
            }
            ctx.response()
                    .putHeader("ETag", etag)
                    .putHeader("Cache-Control", "no-cache");
            JsonSupport.sendJson(ctx, 200, data);
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "FILE", id, s.fileCatalog != null && s.fileCatalog.contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handlePutFileText(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = s.fileDataService.listTables(id);
            String table = tables.isEmpty() ? id : tables.getFirst();
            s.iamService.requireTablePermission(normDs, table, "update");
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String content = body.has("content") && !body.get("content").isNull()
                    ? body.get("content").asText()
                    : "";
            List<String> ifMatchHeaders = ctx.request().headers().getAll("If-Match");
            Map<String, Object> result = s.fileDataService.writeRawTextWithPrecondition(id, content, ifMatchHeaders);
            s.eventBus.publish("ROW_UPDATED", normDs, table);
            Object newEtag = result.get("etag");
            if (newEtag != null) {
                ctx.response().putHeader("ETag", String.valueOf(newEtag));
            }
            ctx.response().putHeader("Cache-Control", "no-cache");
            JsonSupport.sendJson(ctx, 200, result);
        } catch (PreconditionFailedException e) {
            HttpEtagSupport.sendPreconditionFailed(
                    ctx, e.getStatusCode(), e.getCurrentEtag(), e.getMessage(), e.getDetails());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "FILE", id, s.fileCatalog != null && s.fileCatalog.contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListFileTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            FileDatasourceConfig cfg = s.fileCatalog.get(id);
            List<String> tables = s.filterReadableTables(normDs, s.fileDataService.listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "format", s.fileCatalog.resolveFormat(cfg).name(),
                    "tables", tables,
                    "readOnly", s.fileDataService.isReadOnly(id),
                    "supportsQuery", false));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleFileSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireTablePermission(normDs, table, "read");
            TableMetadata meta = s.enrichSchema(s.fileDataService.inspectTable(id, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleAddFileColumn(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireDatasourcePermission(normDs, IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String name = RouterSupport.firstText(body, "name", "columnName");
            String defaultValue = body.has("defaultValue") && !body.get("defaultValue").isNull()
                    ? body.get("defaultValue").asText()
                    : null;
            TableMetadata updated = s.enrichSchema(s.fileDataService.addColumn(id, table, name, defaultValue));
            s.datasheetManager.persistActive();
            s.eventBus.publish("SCHEMA_ALTERED", normDs, updated.tableName());
            JsonSupport.sendJson(ctx, 201, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "FILE", id, s.fileCatalog != null && s.fileCatalog.contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListFileRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission(normDs, table, "read");
            FileDataService.FileRowPage page = s.fileDataService.listRowsWithKeys(
                    id, table, q.limit(), q.offset(), q.cursor(),
                    q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("columns", page.result().getColumns());
            payload.put("rows", page.result().getRows());
            if (page.result().getPageInfo() != null) {
                payload.put("pageInfo", page.result().getPageInfo());
            }
            if (page.rowKeys() != null) {
                payload.put("rowKeys", page.rowKeys());
            }
            payload.put("rowEtags", HttpEtagSupport.strongRowEtags(page.result().getRows()));
            JsonSupport.sendJson(ctx, 200, payload);
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleInsertFileRow(RoutingContext ctx) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateFileRow(RoutingContext ctx) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteFileRow(RoutingContext ctx) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }
}
