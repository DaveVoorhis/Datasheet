package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.PreconditionFailedException;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.code.CodeConflictException;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.store.DatasheetRuntime;

import java.net.InetAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST route module for a datasheet's unified {@code code/} workspace.
 */
@RequiredArgsConstructor
public class CodeWorkspaceRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        String p = RouterSupport.DS_PREFIX;
        router.get(p + "/api/v1/code/workspace").blockingHandler(s.blockingDs(this::handleGetWorkspace), false);
        router.put(p + "/api/v1/code/workspace/settings").blockingHandler(s.blockingDs(this::handleUpdateSettings), false);
        router.get(p + "/api/v1/code/files").blockingHandler(s.blockingDs(this::handleListFiles), false);
        router.get(p + "/api/v1/code/search").blockingHandler(s.blockingDs(this::handleSearchFiles), false);
        router.get(p + "/api/v1/code/files/*").blockingHandler(s.blockingDs(this::handleReadFile), false);
        router.put(p + "/api/v1/code/files/*").blockingHandler(s.blockingDs(this::handleWriteFile), false);
        router.delete(p + "/api/v1/code/files/*").blockingHandler(s.blockingDs(this::handleDeleteFile), false);
        router.post(p + "/api/v1/code/build").blockingHandler(s.blockingDs(this::handleBuild), false);
        router.post(p + "/api/v1/code/scaffold").blockingHandler(s.blockingDs(this::handleScaffold), false);
        router.get(p + "/api/v1/code/git/status").blockingHandler(s.blockingDs(this::handleGitStatus), false);
        router.post(p + "/api/v1/code/git/commit").blockingHandler(s.blockingDs(this::handleGitCommit), false);
        router.post(p + "/api/v1/code/open-ide").blockingHandler(s.blockingDs(this::handleOpenIde), false);
    }

    private static JsonNode readBodyObject(RoutingContext ctx) throws Exception {
        JsonNode body = (ctx.body() != null && !ctx.body().isEmpty())
                ? JsonSupport.readBodyTree(ctx)
                : null;
        return body != null ? body : JsonSupport.MAPPER.createObjectNode();
    }

    private boolean isAdmin() {
        IamPrincipal principal = s.iamService.currentPrincipalOrDefault();
        return !s.iamService.isAuthEnabled() || s.iamService.isAdmin(principal);
    }

    private void handleGetWorkspace(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJsonWithEtag(ctx, 200, rt.getCodeWorkspaceManager().getWorkspaceSummary(isAdmin()), "no-cache", "Authorization");
    }

    private void handleUpdateSettings(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = readBodyObject(ctx);
            if (!body.has("codeDir")) {
                JsonSupport.sendError(ctx, 400, "Missing 'codeDir' field (pass null or blank to reset to default)");
                return;
            }
            String nextCodeDir = body.get("codeDir").isNull() ? null : body.get("codeDir").asText("");
            rt.updateMetadata(null, null, nextCodeDir, true);
            JsonSupport.sendJson(ctx, 200, rt.getCodeWorkspaceManager().getWorkspaceSummary(true));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListFiles(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            JsonSupport.sendJsonWithEtag(ctx, 200, Map.of(
                    "files", rt.getCodeWorkspaceManager().listFiles(),
                    "workspace", rt.getCodeWorkspaceManager().getWorkspaceSummary(isAdmin())), "no-cache", "Authorization");
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSearchFiles(RoutingContext ctx, DatasheetRuntime rt) {
        String q = ctx.queryParams().get("q");
        boolean caseSensitive = "true".equalsIgnoreCase(ctx.queryParams().get("caseSensitive"));
        boolean regex = "true".equalsIgnoreCase(ctx.queryParams().get("regex"));
        String lang = ctx.queryParams().get("lang");
        int limit = 200;
        String limitRaw = ctx.queryParams().get("limit");
        if (limitRaw != null && !limitRaw.isBlank()) {
            try {
                limit = Integer.parseInt(limitRaw.trim());
            } catch (NumberFormatException ignored) {
                JsonSupport.sendError(ctx, 400, "Invalid 'limit' query parameter: " + limitRaw);
                return;
            }
        }
        try {
            JsonSupport.sendJson(ctx, 200, rt.getCodeWorkspaceManager().searchFiles(q, caseSensitive, regex, lang, limit));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleReadFile(RoutingContext ctx, DatasheetRuntime rt) {
        String relPath = decodeWildcard(ctx);
        try {
            Map<String, Object> file = rt.getCodeWorkspaceManager().readFile(relPath);
            String etag = HttpEtagSupport.strongEtagForSha256(String.valueOf(file.get("sha256")));
            if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
                return;
            }
            if (etag != null) {
                ctx.response().putHeader("ETag", etag);
            }
            ctx.response().putHeader("Cache-Control", "no-cache");
            JsonSupport.sendJson(ctx, 200, file);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().contains("not found") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleWriteFile(RoutingContext ctx, DatasheetRuntime rt) {
        String relPath = decodeWildcard(ctx);
        try {
            s.iamService.requireAdmin();
            JsonNode body = readBodyObject(ctx);
            String content = (body.has("content") && !body.get("content").isNull())
                    ? body.get("content").asText()
                    : "";
            String expectedSha = RouterSupport.textOrNull(body, "expectedSha256");
            List<String> ifMatchHeaders = ctx.request().headers().getAll("If-Match");
            boolean autoBuild = !body.has("autoBuild") || body.path("autoBuild").asBoolean(true);
            Map<String, Object> result = rt.getCodeWorkspaceManager().writeFileWithPrecondition(
                    relPath, content, expectedSha, ifMatchHeaders, autoBuild);
            String newEtag = HttpEtagSupport.strongEtagForSha256(String.valueOf(result.get("sha256")));
            if (newEtag != null) {
                ctx.response().putHeader("ETag", newEtag);
            }
            ctx.response().putHeader("Cache-Control", "no-cache");
            JsonSupport.sendJson(ctx, 200, result);
        } catch (PreconditionFailedException e) {
            HttpEtagSupport.sendPreconditionFailed(
                    ctx, e.getStatusCode(), e.getCurrentEtag(), e.getMessage(), e.getDetails());
        } catch (CodeConflictException e) {
            String diskEtag = HttpEtagSupport.strongEtagForSha256(e.getDiskSha256());
            if (diskEtag != null) {
                ctx.response().putHeader("ETag", diskEtag);
            }
            Map<String, Object> conflictBody = new LinkedHashMap<>();
            conflictBody.put("error", e.getMessage());
            conflictBody.put("conflict", true);
            conflictBody.put("path", e.getPath());
            conflictBody.put("diskSha256", e.getDiskSha256());
            conflictBody.put("diskContent", e.getDiskContent());
            JsonSupport.sendJson(ctx, 409, conflictBody);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteFile(RoutingContext ctx, DatasheetRuntime rt) {
        String relPath = decodeWildcard(ctx);
        try {
            s.iamService.requireAdmin();
            List<String> ifMatchHeaders = ctx.request().headers().getAll("If-Match");
            JsonSupport.sendJson(ctx, 200, rt.getCodeWorkspaceManager().deleteFileWithPrecondition(relPath, ifMatchHeaders));
        } catch (PreconditionFailedException e) {
            HttpEtagSupport.sendPreconditionFailed(
                    ctx, e.getStatusCode(), e.getCurrentEtag(), e.getMessage(), e.getDetails());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().contains("not found") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleBuild(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = readBodyObject(ctx);
            String language = RouterSupport.textOrNull(body, "language");
            boolean useMaven = body.path("useMaven").asBoolean(false);
            JsonSupport.sendJson(ctx, 200, rt.getCodeWorkspaceManager().build(language, useMaven));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleScaffold(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = readBodyObject(ctx);
            String kind = RouterSupport.textOrNull(body, "kind");
            String language = RouterSupport.textOrNull(body, "language");
            String pluginName = RouterSupport.textOrNull(body, "pluginName");
            String filePath = RouterSupport.textOrNull(body, "filePath");
            boolean withTest = !body.has("withTest") || body.path("withTest").asBoolean(true);
            boolean bind = !body.has("bind") || body.path("bind").asBoolean(true);
            Map<String, Object> target = (body.has("target") && body.get("target").isObject())
                    ? JsonSupport.MAPPER.convertValue(body.get("target"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> result = rt.getCodeWorkspaceManager().scaffoldComponent(kind, language, pluginName, target, filePath, withTest, bind);
            if (Boolean.TRUE.equals(result.get("bound"))) {
                rt.persist();
            }
            JsonSupport.sendJson(ctx, 201, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGitStatus(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJson(ctx, 200, rt.getCodeWorkspaceManager().gitStatus());
    }

    private void handleGitCommit(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = readBodyObject(ctx);
            String message = RouterSupport.textOrNull(body, "message");
            String author = RouterSupport.textOrNull(body, "author");
            String email = RouterSupport.textOrNull(body, "email");
            List<String> paths = (body.has("paths") && body.get("paths").isArray())
                    ? JsonSupport.MAPPER.convertValue(body.get("paths"), new TypeReference<>() {})
                    : List.of();
            JsonSupport.sendJson(ctx, 200, rt.getCodeWorkspaceManager().gitCommit(message, paths, author, email));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleOpenIde(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            if (!isLoopbackRequest(ctx)) {
                JsonSupport.sendError(ctx, 403, "Open-in-IDE is only permitted from loopback connections");
                return;
            }
            JsonNode body = readBodyObject(ctx);
            String target = RouterSupport.textOrNull(body, "target");
            String filePath = RouterSupport.textOrNull(body, "filePath");
            Integer line = (body.has("line") && body.get("line").isNumber())
                    ? body.get("line").asInt()
                    : null;
            String customCommand = RouterSupport.textOrNull(body, "customCommand");
            Map<String, Object> result = rt.getCodeWorkspaceManager().getIdeLauncher().open(
                    rt.getCodeWorkspaceManager().getActiveCodeDir(), target, filePath, line, customCommand);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private static boolean isLoopbackRequest(RoutingContext ctx) {
        var remote = ctx.request().remoteAddress();
        if (remote == null) {
            return false;
        }
        String raw = (remote.hostAddress() != null && !remote.hostAddress().isBlank())
                ? remote.hostAddress()
                : remote.host();
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String addr = raw.trim();
        int zoneIdx = addr.indexOf('%');
        if (zoneIdx > 0) {
            addr = addr.substring(0, zoneIdx);
        }
        if ("127.0.0.1".equals(addr)
                || "::1".equals(addr)
                || "0:0:0:0:0:0:0:1".equals(addr)
                || "localhost".equalsIgnoreCase(addr)) {
            return true;
        }
        try {
            return InetAddress.getByName(addr).isLoopbackAddress();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String decodeWildcard(RoutingContext ctx) {
        String raw = ctx.pathParam("*");
        return URLDecoder.decode(raw == null ? "" : raw, StandardCharsets.UTF_8);
    }
}
