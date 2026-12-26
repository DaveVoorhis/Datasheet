package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.file.OpenOptions;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.backup.BackupOptions;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.backup.RestoreOptions;
import org.reldb.datasheet.iam.IamContext;
import org.reldb.datasheet.iam.IamPrincipal;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * REST routes for full Datasheet backup, inspection, restore, and Site-to-Site copy/migration.
 * Streams binary ZIP uploads directly to temp files so large databases do not buffer in heap memory.
 */
@RequiredArgsConstructor
public class DatasheetBackupRoutes implements RouteModule {

    private static final String CTX_UPLOADED_BACKUP_FILE = "uploadedBackupFile";

    private final RouterSupport s;

    public static boolean isStreamingBinaryBackupUpload(RoutingContext ctx) {
        if (!HttpMethod.POST.equals(ctx.request().method())) {
            return false;
        }
        String path = ctx.normalizedPath();
        if (!"/api/v1/datasheets/restore".equals(path)
                && !"/api/v1/datasheets/backup/inspect".equals(path)) {
            return false;
        }
        String ct = Optional.ofNullable(ctx.request().getHeader("Content-Type"))
                .orElse("")
                .trim()
                .toLowerCase(Locale.ROOT);
        return ct.startsWith("application/zip") || ct.startsWith("application/octet-stream");
    }

    @Override
    public void register(Router router) {
        router.get("/api/v1/datasheets/:id/backup").blockingHandler(s.blocking(this::handleBackupDatasheet), false);
        router.post("/api/v1/datasheets/:id/backup").blockingHandler(s.blocking(this::handleBackupDatasheet), false);

        router.post("/api/v1/datasheets/backup/inspect").handler(this::streamBinaryUploadToTempFile);
        router.post("/api/v1/datasheets/backup/inspect").blockingHandler(s.blocking(this::handleInspectBackup), false);

        router.post("/api/v1/datasheets/restore").handler(this::streamBinaryUploadToTempFile);
        router.post("/api/v1/datasheets/restore").blockingHandler(s.blocking(this::handleRestoreBackup), false);

        router.post("/api/v1/datasheets/pull").blockingHandler(s.blocking(this::handlePullDatasheet), false);
        router.post("/api/v1/datasheets/remote-list").blockingHandler(s.blocking(this::handleRemoteListDatasheets), false);
        router.post("/api/v1/datasheets/:id/transfer").blockingHandler(s.blocking(this::handleTransferDatasheet), false);
    }

    private void streamBinaryUploadToTempFile(RoutingContext ctx) {
        if (!isStreamingBinaryBackupUpload(ctx)) {
            ctx.next();
            return;
        }
        HttpServerRequest req = ctx.request();
        // Enforce admin privileges BEFORE reading any uploaded bytes
        IamPrincipal principal = ctx.get(RouterSupport.CTX_PRINCIPAL);
        if (s.iamService != null && s.iamService.isAuthEnabled()) {
            IamContext.RequestAuth prev = IamContext.get();
            IamContext.set(
                    principal != null ? principal : s.iamService.currentPrincipalOrDefault(),
                    ctx.get(RouterSupport.CTX_TOKEN));
            try {
                s.iamService.requireAdmin();
            } catch (SecurityException e) {
                req.resume();
                JsonSupport.sendError(ctx, 403, e.getMessage());
                return;
            } finally {
                if (prev == null) {
                    IamContext.clear();
                } else {
                    IamContext.set(prev.principal(), prev.bearerToken());
                }
            }
        }

        long maxBytes = DatasheetBackupService.maxBackupBytes();
        Path tempFile;
        try {
            tempFile = Files.createTempFile("ds-backup-upload-", DatasheetBackupService.BACKUP_EXTENSION);
        } catch (Exception e) {
            req.resume();
            JsonSupport.sendError(ctx, 500, "Failed creating temporary upload file: " + e.getMessage());
            return;
        }

        AtomicBoolean failed = new AtomicBoolean(false);
        AtomicBoolean cleaned = new AtomicBoolean(false);
        Runnable cleanup = () -> {
            if (cleaned.compareAndSet(false, true)) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (Exception ignored) {
                }
            }
        };
        ctx.addEndHandler(_ -> cleanup.run());
        ctx.put(CTX_UPLOADED_BACKUP_FILE, tempFile);

        ctx.vertx().fileSystem().open(tempFile.toString(), new OpenOptions().setWrite(true).setTruncateExisting(true))
                .onFailure(err -> {
                    if (failed.compareAndSet(false, true)) {
                        cleanup.run();
                        req.resume();
                        JsonSupport.sendError(ctx, 500, "Failed opening temporary upload file: " + err.getMessage());
                    }
                })
                .onSuccess(asyncFile -> {
                    AtomicLong totalBytes = new AtomicLong(0L);
                    req.handler(chunk -> {
                        if (failed.get()) {
                            return;
                        }
                        long next = totalBytes.addAndGet(chunk.length());
                        if (next > maxBytes) {
                            if (failed.compareAndSet(false, true)) {
                                req.handler(null);
                                asyncFile.close().onComplete(_ -> cleanup.run());
                                JsonSupport.sendError(ctx, 413,
                                        "Uploaded backup exceeds maximum allowed size (" + maxBytes + " bytes)");
                            }
                            return;
                        }
                        asyncFile.write(chunk);
                        if (asyncFile.writeQueueFull()) {
                            req.pause();
                            asyncFile.drainHandler(_ -> {
                                if (!failed.get()) {
                                    req.resume();
                                }
                            });
                        }
                    });
                    req.exceptionHandler(err -> {
                        if (failed.compareAndSet(false, true)) {
                            asyncFile.close().onComplete(_ -> cleanup.run());
                            JsonSupport.sendError(ctx, 400, "Upload stream error: " + err.getMessage());
                        }
                    });
                    req.endHandler(_ -> {
                        if (failed.get()) {
                            return;
                        }
                        asyncFile.flush().compose(_ -> asyncFile.close())
                                .onFailure(err -> {
                                    if (failed.compareAndSet(false, true)) {
                                        cleanup.run();
                                        JsonSupport.sendError(ctx, 500, "Failed finalizing uploaded backup: " + err.getMessage());
                                    }
                                })
                                .onSuccess(_ -> {
                                    if (!failed.get()) {
                                        ctx.next();
                                    }
                                });
                    });
                    req.resume();
                });
    }

    private void handleBackupDatasheet(RoutingContext ctx) {
        if (s.datasheetBackupService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetBackupService unavailable");
            return;
        }
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        Path tempZip = null;
        try {
            BackupOptions opts = parseBackupOptions(ctx);
            boolean timestamp = !"false".equalsIgnoreCase(ctx.queryParams().get("timestamp"));
            String resolvedId = "active".equalsIgnoreCase(id) ? s.datasheetManager.getDefaultDatasheetId() : id;
            String fileName = DatasheetBackupService.buildBackupFileName(resolvedId, timestamp);
            tempZip = Files.createTempFile("ds-backup-dl-", DatasheetBackupService.BACKUP_EXTENSION);

            DatasheetBackupService.BackupResult result = s.datasheetBackupService.createBackupToFile(id, tempZip, opts);
            final Path finalTemp = tempZip;
            ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", "application/zip")
                    .putHeader("Content-Disposition", "attachment; filename=\"" + fileName + "\"")
                    .putHeader("X-Datasheet-Id", result.manifest().datasheetId())
                    .putHeader("X-Backup-Format-Version", Integer.toString(result.manifest().formatVersion()))
                    .putHeader("X-Backup-Sha256", result.sha256())
                    .putHeader("X-Backup-Secrets-Redacted", Boolean.toString(result.manifest().secretsRedacted()));
            HttpEtagSupport.appendExposeHeaders(ctx,
                    "Content-Disposition", "X-Datasheet-Id", "X-Backup-Format-Version",
                    "X-Backup-Sha256", "X-Backup-Secrets-Redacted", "ETag", "Mcp-Session-Id");
            tempZip = null; // Ownership transferred to async sendFile completion handler
            ctx.response().sendFile(finalTemp.toString())
                    .onComplete(_ -> deleteQuietly(finalTemp));
        } catch (IllegalArgumentException e) {
            deleteQuietly(tempZip);
            int status = (e.getMessage() != null && e.getMessage().startsWith("Datasheet not found")) ? 404 : 400;
            JsonSupport.sendError(ctx, status, e.getMessage());
        } catch (SecurityException e) {
            deleteQuietly(tempZip);
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            deleteQuietly(tempZip);
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInspectBackup(RoutingContext ctx) {
        if (s.datasheetBackupService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetBackupService unavailable");
            return;
        }
        s.iamService.requireAdmin();
        Path uploaded = ctx.get(CTX_UPLOADED_BACKUP_FILE);
        Path tempDecoded = null;
        try {
            boolean verify = !"false".equalsIgnoreCase(ctx.queryParams().get("verify"));
            Path targetZip;
            if (uploaded != null) {
                targetZip = uploaded;
            } else {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                if (body.has("verify")) {
                    verify = body.path("verify").asBoolean(verify);
                }
                String b64 = RouterSupport.textOrNull(body, "backupBase64");
                String pathStr = RouterSupport.textOrNull(body, "backupPath");
                if (b64 != null) {
                    tempDecoded = Files.createTempFile("ds-backup-b64-", DatasheetBackupService.BACKUP_EXTENSION);
                    Files.write(tempDecoded, Base64.getDecoder().decode(b64));
                    targetZip = tempDecoded;
                } else if (pathStr != null) {
                    targetZip = Path.of(pathStr);
                } else {
                    JsonSupport.sendError(ctx, 400,
                            "Expected application/zip body or JSON with 'backupBase64' or 'backupPath'");
                    return;
                }
            }
            DatasheetBackupService.BackupInspectionResult report =
                    s.datasheetBackupService.inspectBackupFile(targetZip, verify);
            JsonSupport.sendJson(ctx, 200, report);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        } finally {
            deleteQuietly(tempDecoded);
        }
    }

    private void handleRestoreBackup(RoutingContext ctx) {
        if (s.datasheetBackupService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetBackupService unavailable");
            return;
        }
        s.iamService.requireAdmin();
        Path uploaded = ctx.get(CTX_UPLOADED_BACKUP_FILE);
        Path tempDecoded = null;
        try {
            RestoreOptions opts;
            Path targetZip;
            if (uploaded != null) {
                String expectedSha = ctx.request().getHeader("X-Backup-Sha256");
                if (expectedSha != null && !expectedSha.isBlank()) {
                    String actualSha = DatasheetBackupService.computeFileSha256(uploaded);
                    if (!expectedSha.trim().equalsIgnoreCase(actualSha)) {
                        JsonSupport.sendError(ctx, 400,
                                "Uploaded backup SHA-256 mismatch: expected " + expectedSha + ", got " + actualSha);
                        return;
                    }
                }
                opts = parseRestoreOptionsFromRequest(ctx);
                targetZip = uploaded;
            } else {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                opts = parseRestoreOptionsFromJson(body);
                String b64 = RouterSupport.textOrNull(body, "backupBase64");
                String pathStr = RouterSupport.textOrNull(body, "backupPath");
                if (b64 != null) {
                    tempDecoded = Files.createTempFile("ds-restore-b64-", DatasheetBackupService.BACKUP_EXTENSION);
                    Files.write(tempDecoded, Base64.getDecoder().decode(b64));
                    targetZip = tempDecoded;
                } else if (pathStr != null) {
                    targetZip = Path.of(pathStr);
                } else {
                    JsonSupport.sendError(ctx, 400,
                            "Expected application/zip body or JSON with 'backupBase64' or 'backupPath'");
                    return;
                }
            }

            DatasheetBackupService.RestoreResult result = s.datasheetBackupService.restoreBackupFile(targetZip, opts);
            int status = result.overwritten() ? 200 : 201;
            JsonSupport.sendJson(ctx, status, result);
        } catch (IllegalStateException e) {
            int status = (e.getMessage() != null && e.getMessage().contains("already exists")) ? 409 : 400;
            JsonSupport.sendError(ctx, status, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        } finally {
            deleteQuietly(tempDecoded);
        }
    }

    private void handleTransferDatasheet(RoutingContext ctx) {
        if (s.datasheetBackupService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetBackupService unavailable");
            return;
        }
        s.iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            DatasheetBackupService.TransferRequest req =
                    JsonSupport.MAPPER.treeToValue(body, DatasheetBackupService.TransferRequest.class);
            DatasheetBackupService.TransferResult result = s.datasheetBackupService.transferToRemoteSite(id, req);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handlePullDatasheet(RoutingContext ctx) {
        if (s.datasheetBackupService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetBackupService unavailable");
            return;
        }
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            DatasheetBackupService.PullRequest req =
                    JsonSupport.MAPPER.treeToValue(body, DatasheetBackupService.PullRequest.class);
            DatasheetBackupService.TransferResult result = s.datasheetBackupService.pullFromRemoteSite(req);
            int status = (result.localRestore() != null && result.localRestore().overwritten()) ? 200 : 201;
            JsonSupport.sendJson(ctx, status, result);
        } catch (IllegalStateException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("already exists")) {
                JsonSupport.sendError(ctx, 409, msg);
            } else if (msg.contains("HTTP ")) {
                JsonSupport.sendError(ctx, 502, msg);
            } else {
                JsonSupport.sendError(ctx, 400, msg);
            }
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleRemoteListDatasheets(RoutingContext ctx) {
        if (s.datasheetBackupService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetBackupService unavailable");
            return;
        }
        s.iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String remoteUrl = RouterSupport.firstText(
                    body, "remoteSiteUrl", "sourceSiteUrl", "targetSiteUrl",
                    "remoteCellUrl", "sourceCellUrl", "targetCellUrl", "baseUrl");
            if (remoteUrl == null || remoteUrl.isBlank()) {
                String peerSiteId = RouterSupport.firstText(body, "peerSiteId", "siteId", "peerCellId", "cellId");
                if (peerSiteId != null && !peerSiteId.isBlank()) {
                    remoteUrl = s.datasheetManager.resolvePeerBaseUrl(peerSiteId.trim(), null)
                            .orElseThrow(() -> new IllegalArgumentException("Unknown peer Site: " + peerSiteId));
                }
            }
            if (remoteUrl == null || remoteUrl.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Either 'remoteSiteUrl' or 'peerSiteId' is required");
                return;
            }
            String bearerToken = RouterSupport.firstText(body, "bearerToken", "token");
            Map<String, Object> result = s.datasheetBackupService.listRemoteDatasheets(remoteUrl, bearerToken);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private static BackupOptions parseBackupOptions(RoutingContext ctx) throws Exception {
        BackupOptions d = BackupOptions.defaults();
        boolean includeDbs = boolParam(ctx, "includeDatabases", d.includeDatabases());
        boolean includeExtDbs = boolParam(ctx, "includeExternalDatabases", d.includeExternalDatabases());
        boolean includeExtFiles = boolParam(ctx, "includeExternalFiles", d.includeExternalFiles());
        boolean includeDerived = boolParam(ctx, "includeDerived", d.includeDerived());
        boolean includeMigrations = boolParam(ctx, "includeMigrations", d.includeMigrations());
        boolean includeUiState = boolParam(ctx, "includeUiState", d.includeUiState());
        boolean includeSecrets = boolParam(ctx, "includeSecrets", d.includeSecrets());
        boolean includeCodeBuildCache = boolParam(ctx, "includeCodeBuildCache", d.includeCodeBuildCache());
        boolean failOnDbError = boolParam(ctx, "failOnDatabaseError", d.failOnDatabaseError());

        if (HttpMethod.POST.equals(ctx.request().method())) {
            String raw = ctx.body() != null ? ctx.body().asString() : null;
            if (raw != null && !raw.isBlank()) {
                JsonNode body = JsonSupport.MAPPER.readTree(raw);
                if (body.isObject()) {
                    includeDbs = body.path("includeDatabases").asBoolean(includeDbs);
                    includeExtDbs = body.path("includeExternalDatabases").asBoolean(includeExtDbs);
                    includeExtFiles = body.path("includeExternalFiles").asBoolean(includeExtFiles);
                    includeDerived = body.path("includeDerived").asBoolean(includeDerived);
                    includeMigrations = body.path("includeMigrations").asBoolean(includeMigrations);
                    includeUiState = body.path("includeUiState").asBoolean(includeUiState);
                    includeSecrets = body.path("includeSecrets").asBoolean(includeSecrets);
                    includeCodeBuildCache = body.path("includeCodeBuildCache").asBoolean(includeCodeBuildCache);
                    failOnDbError = body.path("failOnDatabaseError").asBoolean(failOnDbError);
                }
            }
        }
        return new BackupOptions(
                includeDbs, includeExtDbs, includeExtFiles, includeDerived, includeMigrations,
                includeUiState, includeSecrets, includeCodeBuildCache, failOnDbError);
    }

    private static RestoreOptions parseRestoreOptionsFromRequest(RoutingContext ctx) throws Exception {
        String headerB64 = ctx.request().getHeader("X-Datasheet-Restore-Options");
        if (headerB64 != null && !headerB64.isBlank()) {
            byte[] decoded = Base64.getDecoder().decode(headerB64.trim());
            JsonNode node = JsonSupport.MAPPER.readTree(new String(decoded, StandardCharsets.UTF_8));
            return parseRestoreOptionsFromJson(node);
        }
        RestoreOptions d = RestoreOptions.defaults();
        return new RestoreOptions(
                ctx.queryParams().get("targetDatasheetId"),
                ctx.queryParams().get("customDataDir"),
                boolParam(ctx, "overwrite", d.overwrite()),
                boolParam(ctx, "activate", d.activate()),
                boolParam(ctx, "restoreDatabases", d.restoreDatabases()),
                Optional.ofNullable(ctx.queryParams().get("externalDbStrategy")).orElse(d.externalDbStrategy()),
                Map.of(),
                boolParam(ctx, "preserveExistingSecrets", d.preserveExistingSecrets()),
                boolParam(ctx, "restoreUiState", d.restoreUiState()),
                boolParam(ctx, "rewriteSiteReferences",
                        boolParam(ctx, "rewriteCellReferences", d.rewriteSiteReferences())),
                boolParam(ctx, "verifyChecksums", d.verifyChecksums()));
    }

    private static RestoreOptions parseRestoreOptionsFromJson(JsonNode body) {
        RestoreOptions d = RestoreOptions.defaults();
        if (body == null || !body.isObject()) {
            return d;
        }
        Map<String, RestoreOptions.DatasourceTargetOverride> overrides = Map.of();
        if (body.has("datasourceOverrides") && body.get("datasourceOverrides").isObject()) {
            overrides = JsonSupport.MAPPER.convertValue(body.get("datasourceOverrides"), new TypeReference<>() {});
        }
        return new RestoreOptions(
                RouterSupport.firstText(body, "targetDatasheetId", "targetId"),
                RouterSupport.firstText(body, "customDataDir", "dataDir"),
                body.path("overwrite").asBoolean(d.overwrite()),
                body.path("activate").asBoolean(d.activate()),
                body.has("restoreDatabases") ? body.path("restoreDatabases").asBoolean(true) : d.restoreDatabases(),
                RouterSupport.firstText(body, "externalDbStrategy") != null
                        ? RouterSupport.firstText(body, "externalDbStrategy")
                        : d.externalDbStrategy(),
                overrides,
                body.has("preserveExistingSecrets") ? body.path("preserveExistingSecrets").asBoolean(true) : d.preserveExistingSecrets(),
                body.has("restoreUiState") ? body.path("restoreUiState").asBoolean(true) : d.restoreUiState(),
                body.has("rewriteSiteReferences")
                        ? body.path("rewriteSiteReferences").asBoolean(true)
                        : (body.has("rewriteCellReferences") ? body.path("rewriteCellReferences").asBoolean(true) : d.rewriteSiteReferences()),
                body.has("verifyChecksums") ? body.path("verifyChecksums").asBoolean(true) : d.verifyChecksums());
    }

    private static boolean boolParam(RoutingContext ctx, String name, boolean defaultValue) {
        String raw = ctx.queryParams().get(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(raw.trim());
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (Exception ignored) {
            }
        }
    }
}
