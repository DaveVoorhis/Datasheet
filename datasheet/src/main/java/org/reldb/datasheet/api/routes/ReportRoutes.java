package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.derived.MissingViewParametersException;
import org.reldb.datasheet.report.EvaluatedReport;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportDefinitionMode;
import org.reldb.datasheet.report.ReportExportService;
import org.reldb.datasheet.report.ReportGridLayout;
import org.reldb.datasheet.report.ReportGridLayoutConverter;
import org.reldb.datasheet.report.ReportHtmlExporter;
import org.reldb.datasheet.report.ReportOutputFormat;
import org.reldb.datasheet.report.ReportSchemas;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.ReportEventResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;

/**
 * Route module for Report.
 */
@RequiredArgsConstructor
public class ReportRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports").blockingHandler(s.blockingDs(this::handleListReports), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports").blockingHandler(s.blockingDs(this::handleCreateReport), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/generate").blockingHandler(s.blockingDs(this::handleGenerateReport), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/convert-mode").blockingHandler(s.blockingDs(this::handleConvertReportMode), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/preview").blockingHandler(s.blockingDs(this::handlePreviewAdHocReport), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/render").blockingHandler(s.blockingDs(this::handleRenderAdHocReport), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/code-behind/plugins").blockingHandler(s.blockingDs(this::handleListReportCodeBehindPlugins), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/tables").blockingHandler(s.blockingDs(this::handleListReportCatalogTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/tables/:table/schema").blockingHandler(s.blockingDs(this::handleReportCatalogSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListReportCatalogRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertReportCatalogRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/reports/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateReportCatalogRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/reports/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateReportCatalogRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/reports/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteReportCatalogRow), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/:id").blockingHandler(s.blockingDs(this::handleGetReport), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/reports/:id").blockingHandler(s.blockingDs(this::handleUpdateReport), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/reports/:id").blockingHandler(s.blockingDs(this::handleUpdateReport), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/reports/:id").blockingHandler(s.blockingDs(this::handleDeleteReport), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/rename").blockingHandler(s.blockingDs(this::handleRenameReport), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/duplicate").blockingHandler(s.blockingDs(this::handleDuplicateReport), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/events").blockingHandler(s.blockingDs(this::handleDispatchReportEvent), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/code-behind/describe").blockingHandler(s.blockingDs(this::handleDescribeReportCodeBehind), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/code-behind/scaffold").blockingHandler(s.blockingDs(this::handleScaffoldReportCodeBehind), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/preview").blockingHandler(s.blockingDs(this::handlePreviewReport), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/render").blockingHandler(s.blockingDs(this::handleRenderReport), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/render").blockingHandler(s.blockingDs(this::handleRenderReport), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/charts/:chartId.png").blockingHandler(s.blockingDs(this::handleRenderReportChartPng), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/tables").blockingHandler(s.blockingDs(this::handleListPerReportTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/tables/:table/schema").blockingHandler(s.blockingDs(this::handlePerReportSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListPerReportRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertPerReportRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdatePerReportRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdatePerReportRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeletePerReportRow), false);
        router.get("/vendor/plotly.min.js").blockingHandler(s.blocking(this::handleServePlotlyJs), false);
    }


    private void handleServePlotlyJs(RoutingContext ctx) {
        try {
            byte[] bytes = loadPlotlyJsBytes();
            if (bytes == null) {
                JsonSupport.sendError(ctx, 404, "Plotly bundle not found");
                return;
            }
            String etag = s.cachedPlotlyEtag;
            if (etag == null) {
                etag = HttpEtagSupport.strongEtagFromBytes(bytes);
                s.cachedPlotlyEtag = etag;
            }
            HttpEtagSupport.sendBytesWithEtag(ctx, "application/javascript; charset=utf-8", bytes, etag, "public, max-age=86400");
        } catch (IOException e) {
            JsonSupport.sendError(ctx, 500, "Failed serving plotly bundle: " + e.getMessage());
        }
    }

    private byte[] loadPlotlyJsBytes() throws IOException {
        byte[] current = s.cachedPlotlyJs;
        if (current != null) {
            return current;
        }
        try (InputStream is = RouterSupport.class.getClassLoader().getResourceAsStream(ReportHtmlExporter.PLOTLY_WEBJAR_RESOURCE)) {
            if (is == null) {
                return null;
            }
            byte[] loaded = is.readAllBytes();
            s.cachedPlotlyJs = loaded;
            return loaded;
        }
    }

    private void handleListReports(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        List<Map<String, Object>> filtered = s.buildReportSummaries(rt).stream()
                .filter(r -> s.canReadResource(IamResourceType.REPORT, String.valueOf(r.get("id"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("reports", filtered));
    }

    private void handleGetReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.READ);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return;
        }
        rt.getReportService().findReport(id).ifPresentOrElse(
                report -> JsonSupport.sendJsonWithEtag(ctx, 200, s.toReportSummary(rt, report), "no-cache"),
                () -> JsonSupport.sendError(ctx, 404, "Report not found: " + id));
    }

    private void handleCreateReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(body, ReportDefinition.class);
            if (rt.getReportService().findReport(incoming.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Report already exists: " + incoming.id());
                return;
            }
            ReportDefinition saved = rt.getReportService().saveReport(incoming);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> summary = s.toReportSummary(rt, saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "report", summary));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.ALTER);
            Optional<ReportDefinition> existingOpt = rt.getReportService().findReport(id);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = existingOpt
                        .map(r -> HttpEtagSupport.strongEtagForJson(s.toReportSummary(rt, r)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "report '" + id + "'")) {
                    return;
                }
            }
            ReportDefinition existing = existingOpt.orElseGet(() -> rt.getReportService().getReport(id));
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ObjectNode merged = JsonSupport.MAPPER.valueToTree(existing);
            if (body.isObject()) {
                for (Map.Entry<String, JsonNode> entry : body.properties()) {
                    if (!"newId".equals(entry.getKey())
                            && !"uri".equals(entry.getKey())
                            && !"reportDatasourceId".equals(entry.getKey())) {
                        merged.set(entry.getKey(), entry.getValue());
                    }
                }
            }
            merged.put("id", existing.id());
            ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, ReportDefinition.class);
            ReportDefinition saved = rt.getReportService().saveReport(incoming);
            String newId = RouterSupport.firstText(body, "newId");
            if (newId != null && !ReportDefinition.normalizeId(newId).equals(saved.id())) {
                saved = rt.getReportService().renameReport(saved.id(), newId);
            }
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> summary = s.toReportSummary(rt, saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "report", summary));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.DELETE);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = rt.getReportService().findReport(id)
                        .map(r -> HttpEtagSupport.strongEtagForJson(s.toReportSummary(rt, r)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "report '" + id + "'")) {
                    return;
                }
            }
            if (!rt.getReportService().deleteReport(id)) {
                JsonSupport.sendError(ctx, 404, "Report not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.REPORT, ReportDefinition.normalizeId(id));
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "REPORT_DELETED", ReportSchemas.REPORTS_DATASOURCE_ID, ReportDefinition.normalizeId(id));
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", ReportDefinition.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleRenameReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String oldId = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, oldId, IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "newName", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            ReportDefinition renamed = rt.getReportService().renameReport(oldId, newId);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "REPORT_RENAMED", ReportSchemas.REPORTS_DATASOURCE_ID, renamed.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "renamed",
                    "oldId", ReportDefinition.normalizeId(oldId),
                    "newId", renamed.id(),
                    "report", s.toReportSummary(rt, renamed)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDuplicateReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String sourceId = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, sourceId, IamAction.READ);
            s.iamService.requireResourcePermission(IamResourceType.REPORT, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            String title = RouterSupport.firstText(body, "title", "newTitle");
            ReportDefinition duplicated = rt.getReportService().duplicateReport(sourceId, newId, title);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, duplicated.id());
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "report", s.toReportSummary(rt, duplicated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String dsId = RouterSupport.textOrNull(body, "datasourceId");
            String tableName = RouterSupport.textOrNull(body, "tableName");
            if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Both 'datasourceId' and 'tableName' are required");
                return;
            }
            s.iamService.requireTablePermission(dsId, tableName, "read");
            String reportId = RouterSupport.textOrNull(body, "id");
            String title = RouterSupport.textOrNull(body, "title");
            String groupBy = RouterSupport.firstText(body, "groupByField", "groupBy", "breakpointField");
            boolean includeCharts = !body.has("includeCharts") || body.get("includeCharts").asBoolean(true);
            boolean save = body.path("save").asBoolean(false);
            boolean overwrite = body.path("overwrite").asBoolean(false);

            ReportDefinition generated = rt.getReportService().generateReportFromTable(
                    reportId, title, dsId, tableName, groupBy, includeCharts, false);
            if (!save) {
                JsonSupport.sendJson(ctx, 200, Map.of("status", "generated", "report", s.toReportSummary(rt, generated)));
                return;
            }
            s.iamService.requireResourcePermission(IamResourceType.REPORT, generated.id(), IamAction.ALTER);
            if (rt.getReportService().findReport(generated.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Report already exists: " + generated.id());
                return;
            }
            ReportDefinition saved = rt.getReportService().saveReport(generated);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> summary = s.toReportSummary(rt, saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "report", summary));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePreviewReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null || rt.getReportExportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.READ);
            ReportDefinition report = rt.getReportService().getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            Map<String, String> viewParams = collectReportViewParams(ctx, body);
            String filter = firstNonBlank(ctx.queryParams().get("filter"), RouterSupport.textOrNull(body, "filter"));
            boolean dark = parseDarkFlag(ctx, body);
            EvaluatedReport evaluated = rt.getReportExportService().preview(report, viewParams, filter, dark);
            JsonSupport.sendJson(ctx, 200, evaluated);
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePreviewAdHocReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportExportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ReportDefinition report = extractReportFromBody(body);
            Map<String, String> viewParams = collectReportViewParams(ctx, body);
            String filter = firstNonBlank(ctx.queryParams().get("filter"), RouterSupport.textOrNull(body, "filter"));
            boolean dark = parseDarkFlag(ctx, body);
            EvaluatedReport evaluated = rt.getReportExportService().preview(report, viewParams, filter, dark);
            JsonSupport.sendJson(ctx, 200, evaluated);
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenderReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null || rt.getReportExportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.READ);
            ReportDefinition report = rt.getReportService().getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            sendRenderedReportResponse(ctx, rt, report, body);
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenderAdHocReport(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportExportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ReportDefinition report = extractReportFromBody(body);
            sendRenderedReportResponse(ctx, rt, report, body);
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void sendRenderedReportResponse(RoutingContext ctx, DatasheetRuntime rt, ReportDefinition report, JsonNode body) throws Exception {
        String rawFormat = firstNonBlank(ctx.queryParams().get("format"), RouterSupport.textOrNull(body, "format"));
        ReportOutputFormat format = rawFormat == null ? ReportOutputFormat.HTML : ReportOutputFormat.parse(rawFormat);
        Map<String, String> viewParams = collectReportViewParams(ctx, body);
        String filter = firstNonBlank(ctx.queryParams().get("filter"), RouterSupport.textOrNull(body, "filter"));
        boolean dark = parseDarkFlag(ctx, body);
        boolean download = "true".equalsIgnoreCase(ctx.queryParams().get("download"))
                || body.path("download").asBoolean(false);
        boolean interactive = body.has("interactive")
                ? body.path("interactive").asBoolean(true)
                : !"false".equalsIgnoreCase(ctx.queryParams().get("interactive"));
        boolean embedPlotly = body.has("embedPlotlyScript")
                ? body.path("embedPlotlyScript").asBoolean(download)
                : (ctx.queryParams().get("embedPlotlyScript") != null
                        ? "true".equalsIgnoreCase(ctx.queryParams().get("embedPlotlyScript"))
                        : download);

        ReportExportService.ExportOptions options = new ReportExportService.ExportOptions(
                interactive, embedPlotly, "/vendor/plotly.min.js", dark);
        ReportExportService.RenderedReport rendered = rt.getReportExportService().executeAndRender(
                report, format, viewParams, filter, options);

        if (format == ReportOutputFormat.JSON && !download) {
            JsonSupport.sendJson(ctx, 200, rendered.evaluated());
            return;
        }
        String dispositionType = (download || format != ReportOutputFormat.HTML) ? "attachment" : "inline";
        byte[] bytes = rendered.bytes();
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", rendered.contentType())
                .putHeader("Content-Disposition", dispositionType + "; filename=\"" + rendered.filename() + "\"");
        HttpEtagSupport.appendExposeHeaders(ctx, "Content-Disposition", "Mcp-Session-Id");
        ctx.response().end(Buffer.buffer(bytes));
    }

    private void handleRenderReportChartPng(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null || rt.getReportExportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        String chartId = ctx.pathParam("chartId");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.READ);
            ReportDefinition report = rt.getReportService().getReport(id);
            Map<String, String> viewParams = collectReportViewParams(ctx, null);
            String filter = ctx.queryParams().get("filter");
            boolean dark = parseDarkFlag(ctx, null);
            byte[] png = rt.getReportExportService().renderChartPng(report, chartId, viewParams, filter, dark);
            HttpEtagSupport.sendBytesWithEtag(ctx, "image/png", png, null, "no-cache");
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListReportCatalogTables(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJson(ctx, 200, Map.of("tables", ReportSchemas.catalogTables()));
    }

    private void handleReportCatalogSchema(RoutingContext ctx, DatasheetRuntime rt) {
        s.handleVirtualSchema(ctx, rt, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleListReportCatalogRows(RoutingContext ctx, DatasheetRuntime rt) {
        s.handleVirtualRows(ctx, rt, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleInsertReportCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedInsert(ctx, rt, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateReportCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteReportCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedDelete(ctx, rt, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListPerReportTables(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, ctx.pathParam("id"), IamAction.READ);
            JsonSupport.sendJson(ctx, 200, Map.of("tables", rt.getReportService().listTables(dsId)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handlePerReportSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        s.handleVirtualSchema(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleListPerReportRows(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        s.handleVirtualRows(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleInsertPerReportRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleUpdatePerReportRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeletePerReportRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListReportCodeBehindPlugins(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportCodeBehindService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportCodeBehindService unavailable");
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("plugins", rt.getReportCodeBehindService().listAvailableReportPlugins()));
    }

    private void handleDispatchReportEvent(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportCodeBehindService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            JsonNode body = readOptionalBodyTree(ctx);
            ReportEventRequest req = body.isObject() && !body.isEmpty()
                    ? JsonSupport.MAPPER.treeToValue(body, ReportEventRequest.class)
                    : ReportEventRequest.builder().build();
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.READ);
            ReportEventResponse resp = rt.getReportCodeBehindService().dispatchEvent(id, req);
            JsonSupport.sendJson(ctx, resp.isSuccess() ? 200 : resp.getStatusCode(), resp);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDescribeReportCodeBehind(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportCodeBehindService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ReportDefinition report = rt.getReportService().getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            var cb = report.codeBehind();
            String pluginName = RouterSupport.firstText(body, "pluginName");
            if (pluginName == null && cb != null) pluginName = cb.pluginName();
            String runtime = RouterSupport.firstText(body, "runtime");
            if (runtime == null && cb != null) runtime = cb.runtime();
            String gitRepo = RouterSupport.firstText(body, "gitRepo");
            if (gitRepo == null && cb != null) gitRepo = cb.gitRepo();
            String gitCommit = RouterSupport.firstText(body, "gitCommitHash");
            if (gitCommit == null && cb != null) gitCommit = cb.gitCommitHash();
            ReportEventResponse resp = rt.getReportCodeBehindService().describePlugin(pluginName, runtime, gitRepo, gitCommit);
            JsonSupport.sendJson(ctx, resp.isSuccess() ? 200 : resp.getStatusCode(), resp);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleScaffoldReportCodeBehind(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getReportCodeBehindService() == null) {
            JsonSupport.sendError(ctx, 503, "ReportCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.ALTER);
            ReportDefinition report = rt.getReportService().getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            String language = RouterSupport.textOrNull(body, "language");
            String pluginName = RouterSupport.textOrNull(body, "pluginName");
            String gitRepo = RouterSupport.textOrNull(body, "gitRepo");
            String filePath = RouterSupport.textOrNull(body, "filePath");
            boolean commitToGit = body.path("commitToGit").asBoolean(false);
            boolean buildArtifact = body.path("buildArtifact").asBoolean(false);
            Map<String, Object> result = rt.getReportCodeBehindService().scaffoldCodeBehind(
                    report, language, pluginName, gitRepo, filePath, commitToGit, buildArtifact);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleConvertReportMode(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String targetModeRaw = RouterSupport.textOrNull(body, "targetMode");
            ReportDefinitionMode targetMode = (targetModeRaw != null && "GRID".equalsIgnoreCase(targetModeRaw.trim()))
                    ? ReportDefinitionMode.GRID
                    : ReportDefinitionMode.STRUCTURED;
            ReportDefinition incoming = extractReportFromBody(body);
            if (targetMode == ReportDefinitionMode.GRID) {
                ReportGridLayout grid = ReportGridLayoutConverter.fromStructured(incoming);
                ReportDefinition converted = incoming
                        .withGridLayout(grid)
                        .withDefinitionMode(ReportDefinitionMode.GRID);
                JsonSupport.sendJson(ctx, 200, Map.of(
                        "report", s.toReportSummary(rt, converted),
                        "gridLayout", grid,
                        "warnings", List.of()));
            } else {
                ReportGridLayoutConverter.ConversionResult res = ReportGridLayoutConverter.toStructured(incoming);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("report", s.toReportSummary(rt, res.report()));
                out.put("gridLayout", res.report().gridLayout());
                out.put("warnings", res.warnings());
                JsonSupport.sendJson(ctx, 200, out);
            }
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private static ReportDefinition extractReportFromBody(JsonNode body) throws Exception {
        if (body != null && body.has("report") && body.get("report").isObject()) {
            return JsonSupport.MAPPER.treeToValue(body.get("report"), ReportDefinition.class);
        }
        return JsonSupport.MAPPER.treeToValue(body, ReportDefinition.class);
    }

    private static JsonNode readOptionalBodyTree(RoutingContext ctx) throws Exception {
        if (ctx.body() == null || ctx.body().isEmpty()) {
            return JsonSupport.MAPPER.createObjectNode();
        }
        String raw = ctx.body().asString();
        if (raw == null || raw.isBlank()) {
            return JsonSupport.MAPPER.createObjectNode();
        }
        return JsonSupport.readBodyTree(ctx);
    }

    private static Map<String, String> collectReportViewParams(RoutingContext ctx, JsonNode body) {
        Map<String, String> out = new LinkedHashMap<>();
        if (body != null && body.isObject()) {
            for (String key : List.of("viewParams", "params", "viewParameters")) {
                JsonNode node = body.get(key);
                if (node != null && node.isObject()) {
                    for (Map.Entry<String, JsonNode> e : node.properties()) {
                        out.put(e.getKey(), e.getValue().isNull() ? "" : e.getValue().asText(""));
                    }
                }
            }
        }
        if (ctx.queryParams() != null) {
            for (Map.Entry<String, String> entry : ctx.queryParams().entries()) {
                String k = entry.getKey();
                if (k != null && k.startsWith("param.") && k.length() > "param.".length()) {
                    out.put(k.substring("param.".length()), entry.getValue() == null ? "" : entry.getValue());
                }
            }
        }
        return out;
    }

    private static boolean parseDarkFlag(RoutingContext ctx, JsonNode body) {
        String qDark = ctx.queryParams().get("dark");
        if (qDark != null) {
            return "true".equalsIgnoreCase(qDark);
        }
        return body != null && body.path("darkThemeCharts").asBoolean(false);
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return (b != null && !b.isBlank()) ? b : null;
    }
}
