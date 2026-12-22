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
        router.get("/api/v1/reports").blockingHandler(s.blocking(this::handleListReports), false);
        router.post("/api/v1/reports").blockingHandler(s.blocking(this::handleCreateReport), false);
        router.post("/api/v1/reports/generate").blockingHandler(s.blocking(this::handleGenerateReport), false);
        router.post("/api/v1/reports/convert-mode").blockingHandler(s.blocking(this::handleConvertReportMode), false);
        router.post("/api/v1/reports/preview").blockingHandler(s.blocking(this::handlePreviewAdHocReport), false);
        router.post("/api/v1/reports/render").blockingHandler(s.blocking(this::handleRenderAdHocReport), false);
        router.get("/api/v1/reports/code-behind/plugins").blockingHandler(s.blocking(this::handleListReportCodeBehindPlugins), false);
        router.get("/api/v1/reports/tables").blockingHandler(s.blocking(this::handleListReportCatalogTables), false);
        router.get("/api/v1/reports/tables/:table/schema").blockingHandler(s.blocking(this::handleReportCatalogSchema), false);
        router.get("/api/v1/reports/tables/:table/rows").blockingHandler(s.blocking(this::handleListReportCatalogRows), false);
        router.post("/api/v1/reports/tables/:table/rows").blockingHandler(s.blocking(this::handleInsertReportCatalogRow), false);
        router.patch("/api/v1/reports/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateReportCatalogRow), false);
        router.put("/api/v1/reports/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateReportCatalogRow), false);
        router.delete("/api/v1/reports/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleDeleteReportCatalogRow), false);
        router.get("/api/v1/reports/:id").blockingHandler(s.blocking(this::handleGetReport), false);
        router.put("/api/v1/reports/:id").blockingHandler(s.blocking(this::handleUpdateReport), false);
        router.patch("/api/v1/reports/:id").blockingHandler(s.blocking(this::handleUpdateReport), false);
        router.delete("/api/v1/reports/:id").blockingHandler(s.blocking(this::handleDeleteReport), false);
        router.post("/api/v1/reports/:id/rename").blockingHandler(s.blocking(this::handleRenameReport), false);
        router.post("/api/v1/reports/:id/duplicate").blockingHandler(s.blocking(this::handleDuplicateReport), false);
        router.post("/api/v1/reports/:id/events").blockingHandler(s.blocking(this::handleDispatchReportEvent), false);
        router.post("/api/v1/reports/:id/code-behind/describe").blockingHandler(s.blocking(this::handleDescribeReportCodeBehind), false);
        router.post("/api/v1/reports/:id/code-behind/scaffold").blockingHandler(s.blocking(this::handleScaffoldReportCodeBehind), false);
        router.post("/api/v1/reports/:id/preview").blockingHandler(s.blocking(this::handlePreviewReport), false);
        router.get("/api/v1/reports/:id/render").blockingHandler(s.blocking(this::handleRenderReport), false);
        router.post("/api/v1/reports/:id/render").blockingHandler(s.blocking(this::handleRenderReport), false);
        router.get("/api/v1/reports/:id/charts/:chartId.png").blockingHandler(s.blocking(this::handleRenderReportChartPng), false);
        router.get("/api/v1/reports/:id/tables").blockingHandler(s.blocking(this::handleListPerReportTables), false);
        router.get("/api/v1/reports/:id/tables/:table/schema").blockingHandler(s.blocking(this::handlePerReportSchema), false);
        router.get("/api/v1/reports/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleListPerReportRows), false);
        router.post("/api/v1/reports/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleInsertPerReportRow), false);
        router.patch("/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdatePerReportRow), false);
        router.put("/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdatePerReportRow), false);
        router.delete("/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleDeletePerReportRow), false);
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

    private void handleListReports(RoutingContext ctx) {
        if (s.reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        List<Map<String, Object>> filtered = s.buildReportSummaries().stream()
                .filter(r -> s.canReadResource(IamResourceType.REPORT, String.valueOf(r.get("id"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("reports", filtered));
    }

    private void handleGetReport(RoutingContext ctx) {
        if (s.reportService == null) {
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
        s.reportService.findReport(id).ifPresentOrElse(
                report -> JsonSupport.sendJsonWithEtag(ctx, 200, s.toReportSummary(report), "no-cache"),
                () -> JsonSupport.sendError(ctx, 404, "Report not found: " + id));
    }

    private void handleCreateReport(RoutingContext ctx) {
        if (s.reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(body, ReportDefinition.class);
            if (s.reportService.findReport(incoming.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Report already exists: " + incoming.id());
                return;
            }
            ReportDefinition saved = s.reportService.saveReport(incoming);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> summary = s.toReportSummary(saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "report", summary));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateReport(RoutingContext ctx) {
        if (s.reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.ALTER);
            Optional<ReportDefinition> existingOpt = s.reportService.findReport(id);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = existingOpt
                        .map(r -> HttpEtagSupport.strongEtagForJson(s.toReportSummary(r)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "report '" + id + "'")) {
                    return;
                }
            }
            ReportDefinition existing = existingOpt.orElseGet(() -> s.reportService.getReport(id));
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
            ReportDefinition saved = s.reportService.saveReport(incoming);
            String newId = RouterSupport.firstText(body, "newId");
            if (newId != null && !ReportDefinition.normalizeId(newId).equals(saved.id())) {
                saved = s.reportService.renameReport(saved.id(), newId);
            }
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> summary = s.toReportSummary(saved);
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

    private void handleDeleteReport(RoutingContext ctx) {
        if (s.reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.DELETE);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = s.reportService.findReport(id)
                        .map(r -> HttpEtagSupport.strongEtagForJson(s.toReportSummary(r)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "report '" + id + "'")) {
                    return;
                }
            }
            if (!s.reportService.deleteReport(id)) {
                JsonSupport.sendError(ctx, 404, "Report not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(s.datasheetManager.getActiveId(), IamResourceType.REPORT, ReportDefinition.normalizeId(id));
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("REPORT_DELETED", ReportSchemas.REPORTS_DATASOURCE_ID, ReportDefinition.normalizeId(id));
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", ReportDefinition.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleRenameReport(RoutingContext ctx) {
        if (s.reportService == null) {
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
            ReportDefinition renamed = s.reportService.renameReport(oldId, newId);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("REPORT_RENAMED", ReportSchemas.REPORTS_DATASOURCE_ID, renamed.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "renamed",
                    "oldId", ReportDefinition.normalizeId(oldId),
                    "newId", renamed.id(),
                    "report", s.toReportSummary(renamed)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDuplicateReport(RoutingContext ctx) {
        if (s.reportService == null) {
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
            ReportDefinition duplicated = s.reportService.duplicateReport(sourceId, newId, title);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, duplicated.id());
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "report", s.toReportSummary(duplicated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateReport(RoutingContext ctx) {
        if (s.reportService == null) {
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

            ReportDefinition generated = s.reportService.generateReportFromTable(
                    reportId, title, dsId, tableName, groupBy, includeCharts, false);
            if (!save) {
                JsonSupport.sendJson(ctx, 200, Map.of("status", "generated", "report", s.toReportSummary(generated)));
                return;
            }
            s.iamService.requireResourcePermission(IamResourceType.REPORT, generated.id(), IamAction.ALTER);
            if (s.reportService.findReport(generated.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Report already exists: " + generated.id());
                return;
            }
            ReportDefinition saved = s.reportService.saveReport(generated);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish("REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> summary = s.toReportSummary(saved);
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

    private void handlePreviewReport(RoutingContext ctx) {
        if (s.reportService == null || s.reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.READ);
            ReportDefinition report = s.reportService.getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            Map<String, String> viewParams = collectReportViewParams(ctx, body);
            String filter = firstNonBlank(ctx.queryParams().get("filter"), RouterSupport.textOrNull(body, "filter"));
            boolean dark = parseDarkFlag(ctx, body);
            EvaluatedReport evaluated = s.reportExportService.preview(report, viewParams, filter, dark);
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

    private void handlePreviewAdHocReport(RoutingContext ctx) {
        if (s.reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ReportDefinition report = extractReportFromBody(body);
            Map<String, String> viewParams = collectReportViewParams(ctx, body);
            String filter = firstNonBlank(ctx.queryParams().get("filter"), RouterSupport.textOrNull(body, "filter"));
            boolean dark = parseDarkFlag(ctx, body);
            EvaluatedReport evaluated = s.reportExportService.preview(report, viewParams, filter, dark);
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

    private void handleRenderReport(RoutingContext ctx) {
        if (s.reportService == null || s.reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.READ);
            ReportDefinition report = s.reportService.getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            sendRenderedReportResponse(ctx, report, body);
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

    private void handleRenderAdHocReport(RoutingContext ctx) {
        if (s.reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ReportDefinition report = extractReportFromBody(body);
            sendRenderedReportResponse(ctx, report, body);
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

    private void sendRenderedReportResponse(RoutingContext ctx, ReportDefinition report, JsonNode body) throws Exception {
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
        ReportExportService.RenderedReport rendered = s.reportExportService.executeAndRender(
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

    private void handleRenderReportChartPng(RoutingContext ctx) {
        if (s.reportService == null || s.reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        String chartId = ctx.pathParam("chartId");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.READ);
            ReportDefinition report = s.reportService.getReport(id);
            Map<String, String> viewParams = collectReportViewParams(ctx, null);
            String filter = ctx.queryParams().get("filter");
            boolean dark = parseDarkFlag(ctx, null);
            byte[] png = s.reportExportService.renderChartPng(report, chartId, viewParams, filter, dark);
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

    private void handleListReportCatalogTables(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("tables", ReportSchemas.catalogTables()));
    }

    private void handleReportCatalogSchema(RoutingContext ctx) {
        s.handleVirtualSchema(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleListReportCatalogRows(RoutingContext ctx) {
        s.handleVirtualRows(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleInsertReportCatalogRow(RoutingContext ctx) {
        s.executeGuardedInsert(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateReportCatalogRow(RoutingContext ctx) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteReportCatalogRow(RoutingContext ctx) {
        s.executeGuardedDelete(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListPerReportTables(RoutingContext ctx) {
        if (s.reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, ctx.pathParam("id"), IamAction.READ);
            JsonSupport.sendJson(ctx, 200, Map.of("tables", s.reportService.listTables(dsId)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handlePerReportSchema(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        s.handleVirtualSchema(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleListPerReportRows(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        s.handleVirtualRows(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleInsertPerReportRow(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdatePerReportRow(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeletePerReportRow(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListReportCodeBehindPlugins(RoutingContext ctx) {
        if (s.reportCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "ReportCodeBehindService unavailable");
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("plugins", s.reportCodeBehindService.listAvailableReportPlugins()));
    }

    private void handleDispatchReportEvent(RoutingContext ctx) {
        if (s.reportCodeBehindService == null) {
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
            ReportEventResponse resp = s.reportCodeBehindService.dispatchEvent(id, req);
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

    private void handleDescribeReportCodeBehind(RoutingContext ctx) {
        if (s.reportCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "ReportCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ReportDefinition report = s.reportService.getReport(id);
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
            ReportEventResponse resp = s.reportCodeBehindService.describePlugin(pluginName, runtime, gitRepo, gitCommit);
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

    private void handleScaffoldReportCodeBehind(RoutingContext ctx) {
        if (s.reportCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "ReportCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.REPORT, id, IamAction.ALTER);
            ReportDefinition report = s.reportService.getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            String language = RouterSupport.textOrNull(body, "language");
            String pluginName = RouterSupport.textOrNull(body, "pluginName");
            String gitRepo = RouterSupport.textOrNull(body, "gitRepo");
            String filePath = RouterSupport.textOrNull(body, "filePath");
            boolean commitToGit = body.path("commitToGit").asBoolean(false);
            boolean buildArtifact = body.path("buildArtifact").asBoolean(false);
            Map<String, Object> result = s.reportCodeBehindService.scaffoldCodeBehind(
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

    private void handleConvertReportMode(RoutingContext ctx) {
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
                        "report", s.toReportSummary(converted),
                        "gridLayout", grid,
                        "warnings", List.of()));
            } else {
                ReportGridLayoutConverter.ConversionResult res = ReportGridLayoutConverter.toStructured(incoming);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("report", s.toReportSummary(res.report()));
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
