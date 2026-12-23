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
import org.reldb.datasheet.store.DatasheetRuntime;

/**
 * Route module for ProgrammaticAndFile.
 */
@RequiredArgsConstructor
public class ProgrammaticAndFileRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/programmatic").blockingHandler(s.blockingDs(this::handleListProgrammaticDatasources), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/programmatic").blockingHandler(s.blockingDs(this::handleRegisterProgrammaticDatasource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/config").blockingHandler(s.blockingDs(this::handleGetProgrammaticConfig), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id").blockingHandler(s.blockingDs(this::handleUpdateProgrammaticDatasource), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id").blockingHandler(s.blockingDs(this::handleUpdateProgrammaticDatasource), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id").blockingHandler(s.blockingDs(this::handleUnregisterProgrammaticDatasource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/tables").blockingHandler(s.blockingDs(this::handleListProgrammaticTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/tables/:table/schema").blockingHandler(s.blockingDs(this::handleProgrammaticSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListProgrammaticRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertProgrammaticRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateProgrammaticRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateProgrammaticRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteProgrammaticRow), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/query").blockingHandler(s.blockingDs(this::handleQueryProgrammatic), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/files").blockingHandler(s.blockingDs(this::handleListFileDatasources), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/files/browse").blockingHandler(s.blockingDs(this::handleBrowseFiles), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/files/probe").blockingHandler(s.blockingDs(this::handleProbeFile), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/files/probe").blockingHandler(s.blockingDs(this::handleProbeFile), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/files").blockingHandler(s.blockingDs(this::handleRegisterFileDatasource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/files/:id/config").blockingHandler(s.blockingDs(this::handleGetFileConfig), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/files/:id").blockingHandler(s.blockingDs(this::handleUpdateFileDatasource), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/files/:id").blockingHandler(s.blockingDs(this::handleUpdateFileDatasource), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/files/:id").blockingHandler(s.blockingDs(this::handleUnregisterFileDatasource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/files/:id/tables").blockingHandler(s.blockingDs(this::handleListFileTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/files/:id/text").blockingHandler(s.blockingDs(this::handleGetFileText), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/files/:id/text").blockingHandler(s.blockingDs(this::handlePutFileText), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/files/:id/tables/:table/schema").blockingHandler(s.blockingDs(this::handleFileSchema), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/files/:id/tables/:table/columns").blockingHandler(s.blockingDs(this::handleAddFileColumn), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/files/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListFileRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/files/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertFileRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateFileRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateFileRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteFileRow), false);
    }


    private void handleListProgrammaticDatasources(RoutingContext ctx, DatasheetRuntime rt) {
        List<Map<String, Object>> filtered = s.buildProgrammaticSummaries(rt).stream()
                .filter(ds -> s.canReadDatasource(String.valueOf(ds.get("datasourceId"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("programmaticDatasources", filtered));
    }

    private void handleRegisterProgrammaticDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireDatasourcePermission("prog:*", IamAction.ALTER);
            if (rt.getProgrammaticCatalog() == null || rt.getProgrammaticDataService() == null) {
                JsonSupport.sendError(ctx, 500, "Programmatic datasources are unavailable");
                return;
            }
            ProgrammaticDatasourceConfig cfg = JsonSupport.readBody(ctx, ProgrammaticDatasourceConfig.class);
            rt.getProgrammaticCatalog().register(cfg);
            rt.getProgrammaticDataService().invalidateCache(cfg.id());
            rt.clearRenameRecord("PROGRAMMATIC", cfg.id());
            rt.persist();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "registered");
            out.put("id", cfg.id());
            out.put("datasourceId", cfg.fullDatasourceId());
            out.put("pluginName", cfg.pluginName());
            out.put("runtime", cfg.runtime());
            out.put("configuredReadOnly", cfg.readOnly());
            try {
                out.put("tables", rt.getProgrammaticDataService().listTables(cfg.id()));
                out.put("readOnly", rt.getProgrammaticDataService().isReadOnly(cfg.id()));
                out.put("supportsQuery", rt.getProgrammaticDataService().supportsQuery(cfg.id()));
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

    private void handleGetProgrammaticConfig(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("prog:" + ProgrammaticDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            ProgrammaticDatasourceConfig cfg = rt.getProgrammaticCatalog().get(id);
            JsonSupport.sendJson(ctx, 200, cfg);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "PROGRAMMATIC", id, 404, e.getMessage());
        }
    }

    private void handleUpdateProgrammaticDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("prog:" + ProgrammaticDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            ProgrammaticDatasourceConfig existing = rt.getProgrammaticCatalog().get(id);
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
            rt.getProgrammaticCatalog().register(updated);
            rt.getProgrammaticDataService().invalidateCache(updated.id());

            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !ProgrammaticDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = rt.renameDatasource("PROGRAMMATIC", updated.id(), newId);
                s.publishDatasourceRenamedEvent(rt, renameRes);
                updated = rt.getProgrammaticCatalog().get(String.valueOf(renameRes.get("bareNewId")));
            }
            rt.persist();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("id", updated.id());
            out.put("datasourceId", updated.fullDatasourceId());
            out.put("pluginName", updated.pluginName());
            out.put("runtime", updated.runtime());
            out.put("configuredReadOnly", updated.readOnly());
            out.put("readOnly", rt.getProgrammaticDataService().isReadOnly(updated.id()));
            out.put("supportsQuery", rt.getProgrammaticDataService().supportsQuery(updated.id()));
            out.put("description", updated.description());
            out.put("config", updated.config());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterProgrammaticDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String fullId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireDatasourcePermission(fullId, IamAction.DELETE);
            if (!rt.getProgrammaticCatalog().unregister(id)) {
                s.sendMissingOrRenamedError(ctx, rt, "PROGRAMMATIC", id, 404, "Programmatic datasource not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.DATASOURCE, fullId);
            rt.getProgrammaticDataService().invalidateCache(id);
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", ProgrammaticDatasourceCatalog.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListProgrammaticTables(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = s.filterReadableTables(normDs, rt.getProgrammaticDataService().listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "tables", tables,
                    "readOnly", rt.getProgrammaticDataService().isReadOnly(id),
                    "supportsQuery", rt.getProgrammaticDataService().supportsQuery(id)));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleProgrammaticSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireTablePermission(normDs, table, "read");
            TableMetadata meta = s.enrichSchema(rt, rt.getProgrammaticDataService().inspectTable(id, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleListProgrammaticRows(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission(normDs, table, "read");
            QueryResult result = rt.getProgrammaticDataService().listRows(
                    id, table, RouterSupport.collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, RouterSupport.withRowEtags(result));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleInsertProgrammaticRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateProgrammaticRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteProgrammaticRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleQueryProgrammatic(RoutingContext ctx, DatasheetRuntime rt) {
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
            QueryResult result = rt.getProgrammaticDataService().executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleListFileDatasources(RoutingContext ctx, DatasheetRuntime rt) {
        List<Map<String, Object>> filtered = s.buildFileSummaries(rt).stream()
                .filter(ds -> s.canReadDatasource(String.valueOf(ds.get("datasourceId"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("fileDatasources", filtered));
    }

    private void handleBrowseFiles(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            if (rt.getFileDataService() == null) {
                JsonSupport.sendError(ctx, 500, "File datasources are unavailable");
                return;
            }
            String dir = ctx.request().getParam("dir");
            JsonSupport.sendJson(ctx, 200, rt.getFileDataService().browseDirectory(dir));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleProbeFile(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            if (rt.getFileDataService() == null) {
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
            JsonSupport.sendJson(ctx, 200, rt.getFileDataService().probeFile(filePath, format, contentBase64, uploadedName));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleRegisterFileDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireDatasourcePermission("file:*", IamAction.ALTER);
            if (rt.getFileCatalog() == null || rt.getFileDataService() == null) {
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
                filePath = rt.getFileDataService().saveUploadedFile(targetName, contentBase64);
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
                rt.getFileDataService().createFileIfMissing(baseCfg, initialColumns, sheetName);
            }

            FileDatasourceFormat resolvedFmt = rt.getFileCatalog().resolveFormat(baseCfg);
            if (splitSheets && resolvedFmt.isExcel()) {
                List<String> sheets = rt.getFileDataService().listWorkbookSheets(rt.getFileCatalog().resolveFilePath(baseCfg));
                if (sheets.size() > 1) {
                    List<FileDatasourceConfig> toRegister = rt.getFileCatalog().buildSplitSheetConfigs(baseCfg, sheets);
                    List<Map<String, Object>> registered = new ArrayList<>(toRegister.size());
                    try {
                        for (FileDatasourceConfig tabCfg : toRegister) {
                            rt.getFileCatalog().register(tabCfg);
                            List<String> tabTables = rt.getFileDataService().listTables(tabCfg.id());
                            rt.clearRenameRecord("FILE", tabCfg.id());
                            registered.add(buildRegisteredFileResponse(rt, tabCfg, resolvedFmt, tabTables));
                        }
                    } catch (Exception e) {
                        for (FileDatasourceConfig tabCfg : toRegister) {
                            rt.getFileCatalog().unregister(tabCfg.id());
                        }
                        throw e;
                    }
                    rt.persist();
                    Map<String, Object> splitOut = new LinkedHashMap<>(registered.getFirst());
                    splitOut.put("splitSheets", true);
                    splitOut.put("fileDatasources", registered);
                    JsonSupport.sendJson(ctx, 201, splitOut);
                    return;
                }
            }

            rt.getFileCatalog().register(baseCfg);
            List<String> tables;
            try {
                tables = rt.getFileDataService().listTables(baseCfg.id());
            } catch (Exception e) {
                rt.getFileCatalog().unregister(baseCfg.id());
                throw e;
            }
            rt.clearRenameRecord("FILE", baseCfg.id());
            rt.persist();

            JsonSupport.sendJson(ctx, 201, buildRegisteredFileResponse(rt, baseCfg, resolvedFmt, tables));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private Map<String, Object> buildRegisteredFileResponse(
            DatasheetRuntime rt,
            FileDatasourceConfig cfg,
            FileDatasourceFormat resolvedFmt,
            List<String> tables) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("datasourceId", cfg.fullDatasourceId());
        out.put("filePath", cfg.filePath());
        out.put("resolvedPath", rt.getFileCatalog().resolveFilePath(cfg).toString());
        out.put("format", resolvedFmt.name());
        out.put("configuredReadOnly", cfg.readOnly());
        out.put("readOnly", rt.getFileDataService().isReadOnly(cfg.id()));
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

    private void handleGetFileConfig(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("file:" + FileDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            FileDatasourceConfig cfg = rt.getFileCatalog().get(id);
            JsonSupport.sendJson(ctx, 200, cfg);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "FILE", id, 404, e.getMessage());
        }
    }

    private void handleUpdateFileDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("file:" + FileDatasourceCatalog.normalizeId(id), IamAction.ALTER);
            FileDatasourceConfig existing = rt.getFileCatalog().get(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);

            String filePath = RouterSupport.textOrNull(body, "filePath") != null ? RouterSupport.textOrNull(body, "filePath") : existing.filePath();
            String contentBase64 = RouterSupport.textOrNull(body, "contentBase64");
            String uploadedName = RouterSupport.textOrNull(body, "fileName");
            if (contentBase64 != null) {
                String targetName = uploadedName != null ? uploadedName : filePath;
                filePath = rt.getFileDataService().saveUploadedFile(targetName, contentBase64);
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
            rt.getFileCatalog().register(updated);

            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !FileDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = rt.renameDatasource("FILE", updated.id(), newId);
                s.publishDatasourceRenamedEvent(rt, renameRes);
                updated = rt.getFileCatalog().get(String.valueOf(renameRes.get("bareNewId")));
            }
            rt.persist();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("id", updated.id());
            out.put("datasourceId", updated.fullDatasourceId());
            out.put("filePath", updated.filePath());
            out.put("resolvedPath", rt.getFileCatalog().resolveFilePath(updated).toString());
            out.put("format", rt.getFileCatalog().resolveFormat(updated).name());
            out.put("configuredReadOnly", updated.readOnly());
            out.put("readOnly", rt.getFileDataService().isReadOnly(updated.id()));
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
            out.put("tables", rt.getFileDataService().listTables(updated.id()));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "FILE", id, rt.getFileCatalog() != null && rt.getFileCatalog().contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterFileDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String fullId = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireDatasourcePermission(fullId, IamAction.DELETE);
            if (rt.getFileCatalog() == null || !rt.getFileCatalog().unregister(id)) {
                s.sendMissingOrRenamedError(ctx, rt, "FILE", id, 404, "File datasource not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.DATASOURCE, fullId);
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", FileDatasourceCatalog.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleGetFileText(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = rt.getFileDataService().listTables(id);
            String table = tables.isEmpty() ? id : tables.getFirst();
            s.iamService.requireTablePermission(normDs, table, "read");
            Map<String, Object> data = rt.getFileDataService().readRawText(id);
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
            s.sendMissingOrRenamedError(ctx, rt, "FILE", id, rt.getFileCatalog() != null && rt.getFileCatalog().contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handlePutFileText(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = rt.getFileDataService().listTables(id);
            String table = tables.isEmpty() ? id : tables.getFirst();
            s.iamService.requireTablePermission(normDs, table, "update");
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String content = body.has("content") && !body.get("content").isNull()
                    ? body.get("content").asText()
                    : "";
            List<String> ifMatchHeaders = ctx.request().headers().getAll("If-Match");
            Map<String, Object> result = rt.getFileDataService().writeRawTextWithPrecondition(id, content, ifMatchHeaders);
            s.eventBus.publishForDatasheet(rt.getId(), "ROW_UPDATED", normDs, table);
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
            s.sendMissingOrRenamedError(ctx, rt, "FILE", id, rt.getFileCatalog() != null && rt.getFileCatalog().contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListFileTables(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            FileDatasourceConfig cfg = rt.getFileCatalog().get(id);
            List<String> tables = s.filterReadableTables(normDs, rt.getFileDataService().listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "format", rt.getFileCatalog().resolveFormat(cfg).name(),
                    "tables", tables,
                    "readOnly", rt.getFileDataService().isReadOnly(id),
                    "supportsQuery", false));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleFileSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            s.iamService.requireTablePermission(normDs, table, "read");
            TableMetadata meta = s.enrichSchema(rt, rt.getFileDataService().inspectTable(id, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleAddFileColumn(RoutingContext ctx, DatasheetRuntime rt) {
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
            TableMetadata updated = s.enrichSchema(rt, rt.getFileDataService().addColumn(id, table, name, defaultValue));
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", normDs, updated.tableName());
            JsonSupport.sendJson(ctx, 201, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "FILE", id, rt.getFileCatalog() != null && rt.getFileCatalog().contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListFileRows(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission(normDs, table, "read");
            FileDataService.FileRowPage page = rt.getFileDataService().listRowsWithKeys(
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
            s.sendMissingOrRenamedError(ctx, rt, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleInsertFileRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateFileRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteFileRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }
}
