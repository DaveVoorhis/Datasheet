package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.erd.ErdExportService;
import org.reldb.datasheet.erd.ErdMode;
import org.reldb.datasheet.erd.ErdModel;
import org.reldb.datasheet.erd.ErdOutputFormat;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Route module exposing per-database Entity-Relationship Diagram (ERD) introspection and exports.
 */
@RequiredArgsConstructor
public class ErdRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/erd").blockingHandler(s.blockingDs(this::handleGetErd), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/erd/export").blockingHandler(s.blockingDs(this::handleExportErd), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/erd/export").blockingHandler(s.blockingDs(this::handleExportErd), false);
    }

    private void handleGetErd(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getErdService() == null) {
            JsonSupport.sendError(ctx, 503, "ErdService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ErdModel model = rt.getErdService().buildErd(id);
            JsonSupport.sendJsonWithEtag(ctx, 200, model, "no-cache", "Authorization");
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExportErd(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getErdExportService() == null) {
            JsonSupport.sendError(ctx, 503, "ErdExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            JsonNode body = readOptionalBodyTree(ctx);
            String rawFormat = firstNonBlank(ctx.queryParams().get("format"), RouterSupport.textOrNull(body, "format"));
            String rawMode = firstNonBlank(ctx.queryParams().get("mode"), RouterSupport.textOrNull(body, "mode"));
            ErdOutputFormat format = ErdOutputFormat.parse(rawFormat);
            ErdMode mode = ErdMode.parse(rawMode);
            boolean darkTheme = parseDarkFlag(ctx, body);
            boolean download = parseDownloadFlag(ctx, body);
            Map<String, ErdModel.Point> customPositions = parseCustomPositions(body);

            ErdExportService.RenderedErd rendered = rt.getErdExportService().export(
                    id, format, mode, darkTheme, customPositions);

            String disposition = download ? "attachment" : "inline";
            byte[] bytes = rendered.bytes();
            if (HttpMethod.GET.equals(ctx.request().method())) {
                String etag = HttpEtagSupport.strongEtagFromBytes(bytes);
                if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache", "Authorization")) {
                    return;
                }
                ctx.response()
                        .putHeader("ETag", etag)
                        .putHeader("Cache-Control", "no-cache");
                HttpEtagSupport.appendVary(ctx, "Authorization");
            }
            ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", rendered.contentType())
                    .putHeader("Content-Disposition", disposition + "; filename=\"" + rendered.filename() + "\"");
            HttpEtagSupport.appendExposeHeaders(ctx, "Content-Disposition", "ETag", "Mcp-Session-Id");
            ctx.response().end(Buffer.buffer(bytes));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (!rt.getCatalog().exists(id)) {
                s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
            } else {
                JsonSupport.sendError(ctx, 400, e.getMessage());
            }
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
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

    private static boolean parseDarkFlag(RoutingContext ctx, JsonNode body) {
        String qDark = ctx.queryParams().get("dark");
        if (qDark != null) {
            return "true".equalsIgnoreCase(qDark);
        }
        String qTheme = ctx.queryParams().get("theme");
        if (qTheme != null) {
            return "dark".equalsIgnoreCase(qTheme);
        }
        if (body != null && body.has("dark")) {
            return body.path("dark").asBoolean(false);
        }
        if (body != null && body.has("theme")) {
            return "dark".equalsIgnoreCase(body.path("theme").asText(""));
        }
        return false;
    }

    private static boolean parseDownloadFlag(RoutingContext ctx, JsonNode body) {
        String qDownload = ctx.queryParams().get("download");
        if (qDownload != null) {
            return !"false".equalsIgnoreCase(qDownload);
        }
        if (body != null && body.has("download")) {
            return body.path("download").asBoolean(true);
        }
        return true;
    }

    private static Map<String, ErdModel.Point> parseCustomPositions(JsonNode body) {
        if (body == null || !body.has("positions") || !body.get("positions").isObject()) {
            return Map.of();
        }
        Map<String, ErdModel.Point> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : body.get("positions").properties()) {
            JsonNode pt = entry.getValue();
            if (pt == null || !pt.isObject()) {
                continue;
            }
            if (pt.has("x") && pt.has("y") && pt.get("x").isNumber() && pt.get("y").isNumber()) {
                double x = pt.get("x").asDouble();
                double y = pt.get("y").asDouble();
                if (Double.isFinite(x) && Double.isFinite(y)) {
                    out.put(entry.getKey(), new ErdModel.Point(x, y));
                }
            }
        }
        return out;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return (b != null && !b.isBlank()) ? b : null;
    }
}
