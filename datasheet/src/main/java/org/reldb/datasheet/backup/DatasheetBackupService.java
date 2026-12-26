package org.reldb.datasheet.backup;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.config.EnvPlaceholderResolver;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.peer.SiteRegistry;
import org.reldb.datasheet.resource.ExternalDsConfig;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.SdkVersion;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.store.DatasheetManifest;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.type.CustomDatasheetTypeConfig;
import org.reldb.datasheet.util.FileTreeSupport;
import org.reldb.datasheet.util.UrlPathSupport;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Core archive engine powering full Datasheet backup, integrity verification, restore,
 * offline CLI backup/restore, and Site-to-Site copy/migration using the {@code .dsbackup.zip} format.
 */
@Slf4j
public class DatasheetBackupService {

    public static final int MAX_BACKUP_ZIP_ENTRIES = 100_000;
    public static final long DEFAULT_MAX_BACKUP_BYTES = 2L * 1024L * 1024L * 1024L;
    public static final String BACKUP_EXTENSION = ".dsbackup.zip";
    private static final String MANIFEST_FILE = "manifest.json";
    private static final String UI_STATE_FILE = "ui-state.json";
    private static final String REGISTRY_FILE = "registry.json";
    private static final String BACKUP_MANIFEST_FILE = "backup.json";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private static final Set<String> CODE_EXCLUDED_SEGMENTS = Set.of(
            ".sdk", "target", "build", "node_modules", "__pycache__", ".venv", "venv",
            ".idea", ".eclipse", ".settings");

    private final SiteConfig config;
    private final DatasheetManager datasheetManager;
    @Setter
    private volatile GridEventBus eventBus;

    public DatasheetBackupService(SiteConfig config, DatasheetManager datasheetManager) {
        this(config, datasheetManager, null);
    }

    public DatasheetBackupService(
            SiteConfig config,
            DatasheetManager datasheetManager,
            GridEventBus eventBus) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.datasheetManager = Objects.requireNonNull(datasheetManager, "datasheetManager must not be null");
        this.eventBus = eventBus;
    }

    public static long maxBackupBytes() {
        String env = System.getenv("DATASHEET_MAX_BACKUP_BYTES");
        String prop = System.getProperty("datasheet.max.backup.bytes");
        String raw = (env != null && !env.isBlank()) ? env : prop;
        if (raw == null || raw.isBlank()) {
            return DEFAULT_MAX_BACKUP_BYTES;
        }
        try {
            long val = Long.parseLong(raw.trim());
            return val > 0 ? val : DEFAULT_MAX_BACKUP_BYTES;
        } catch (NumberFormatException ignored) {
            return DEFAULT_MAX_BACKUP_BYTES;
        }
    }

    public record BackupResult(
            String fileName,
            Path outputFile,
            long sizeBytes,
            String sha256,
            BackupManifest manifest) {
    }

    public record BackupInspectionResult(
            boolean valid,
            boolean checksumsChecked,
            int verifiedCount,
            List<String> mismatchedFiles,
            List<String> missingFiles,
            boolean targetExists,
            boolean targetIsActive,
            String suggestedTargetId,
            BackupManifest manifest,
            List<String> warnings) {
    }

    public record RestoreResult(
            String status,
            String datasheetId,
            String datasheetName,
            boolean overwritten,
            boolean activated,
            String dataDir,
            int formatVersion,
            String sourceSiteId,
            String sourceDatasheetId,
            boolean secretsPreserved,
            List<ExternalDatabaseSnapshot.DatabaseRestoreResult> databaseResults,
            int externalFilesRestored,
            List<String> warnings,
            DatasheetManifest manifest) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TransferRequest(
            @JsonProperty("targetSiteUrl") @JsonAlias("targetCellUrl") String targetSiteUrl,
            @JsonProperty("peerSiteId") @JsonAlias("peerCellId") String peerSiteId,
            @JsonProperty("bearerToken") String bearerToken,
            @JsonProperty("targetDatasheetId") String targetDatasheetId,
            @JsonProperty("mode") String mode,
            @JsonProperty("deleteSource") Boolean deleteSource,
            @JsonProperty("fallbackDatasheetId") String fallbackDatasheetId,
            @JsonProperty("overwrite") Boolean overwrite,
            @JsonProperty("activate") Boolean activate,
            @JsonProperty("includeSecrets") Boolean includeSecrets,
            @JsonProperty("includeDatabases") Boolean includeDatabases,
            @JsonProperty("includeExternalDatabases") Boolean includeExternalDatabases,
            @JsonProperty("includeExternalFiles") Boolean includeExternalFiles,
            @JsonProperty("externalDbStrategy") String externalDbStrategy,
            @JsonProperty("rewriteSiteReferences") @JsonAlias("rewriteCellReferences") Boolean rewriteSiteReferences,
            @JsonProperty("datasourceOverrides") Map<String, RestoreOptions.DatasourceTargetOverride> datasourceOverrides) {

        @JsonCreator
        public TransferRequest {
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PullRequest(
            @JsonProperty("sourceSiteUrl") @JsonAlias({"sourceCellUrl", "remoteCellUrl"}) String sourceSiteUrl,
            @JsonProperty("peerSiteId") @JsonAlias("peerCellId") String peerSiteId,
            @JsonProperty("sourceDatasheetId") String sourceDatasheetId,
            @JsonProperty("bearerToken") String bearerToken,
            @JsonProperty("targetDatasheetId") String targetDatasheetId,
            @JsonProperty("mode") String mode,
            @JsonProperty("deleteSource") Boolean deleteSource,
            @JsonProperty("overwrite") Boolean overwrite,
            @JsonProperty("activate") Boolean activate,
            @JsonProperty("includeSecrets") Boolean includeSecrets,
            @JsonProperty("includeDatabases") Boolean includeDatabases,
            @JsonProperty("includeExternalDatabases") Boolean includeExternalDatabases,
            @JsonProperty("includeExternalFiles") Boolean includeExternalFiles,
            @JsonProperty("externalDbStrategy") String externalDbStrategy,
            @JsonProperty("rewriteSiteReferences") @JsonAlias("rewriteCellReferences") Boolean rewriteSiteReferences,
            @JsonProperty("datasourceOverrides") Map<String, RestoreOptions.DatasourceTargetOverride> datasourceOverrides) {

        @JsonCreator
        public PullRequest {
        }
    }

    public record TransferResult(
            String status,
            String direction,
            String mode,
            String sourceSiteId,
            String sourceDatasheetId,
            String targetSiteUrl,
            String targetDatasheetId,
            boolean sourceDeleted,
            String switchedSourceActiveTo,
            String sha256,
            long archiveSizeBytes,
            Map<String, Object> remoteResponse,
            RestoreResult localRestore,
            List<String> warnings) {
    }

    // ==================== Online Backup / Inspect / Restore ====================

    public BackupResult createBackupToFile(String datasheetId, Path outputZipFile, BackupOptions rawOptions) throws Exception {
        BackupOptions options = rawOptions == null ? BackupOptions.defaults() : rawOptions;
        String resolvedId = resolveDatasheetId(datasheetId);
        DatasheetRuntime loaded = datasheetManager.getLoadedRuntime(resolvedId);
        DatasheetManifest manifest;
        Path dsDir;
        if (loaded != null) {
            if (options.includeDatabases()) {
                loaded.checkpointDatasources();
            }
            if (options.includeCodeBuildCache()) {
                loaded.getCodeWorkspaceManager().ensurePrebuiltJavaArtifact();
            }
            manifest = loaded.persist();
            dsDir = loaded.getDataDir().toAbsolutePath().normalize();
        } else {
            manifest = datasheetManager.readStoredManifest(resolvedId);
            dsDir = datasheetManager.getDataDir(resolvedId).toAbsolutePath().normalize();
        }

        Path codeDir = datasheetManager.resolveCodeDir(dsDir, manifest.codeDir());
        return createBackupInternal(
                config.siteId(),
                manifest,
                dsDir,
                codeDir,
                loaded != null ? loaded.getCatalog() : null,
                loaded != null ? loaded.getIntrospector() : null,
                outputZipFile,
                options);
    }

    public BackupInspectionResult inspectBackupFile(Path backupZip, boolean verifyChecksums) throws IOException {
        return inspectBackupInternal(backupZip, verifyChecksums, datasheetManager, null);
    }

    public RestoreResult restoreBackupFile(Path backupZip, RestoreOptions rawOptions) throws Exception {
        RestoreOptions options = rawOptions == null ? RestoreOptions.defaults() : rawOptions;
        return restoreBackupInternal(
                backupZip,
                options,
                config.siteId(),
                datasheetManager,
                null,
                eventBus);
    }

    // ==================== Site-to-Site Push / Pull / Discovery ====================

    public TransferResult transferToRemoteSite(String rawDatasheetId, TransferRequest req) throws Exception {
        Objects.requireNonNull(req, "Transfer request must not be null");
        String sourceId = resolveDatasheetId(rawDatasheetId);
        String targetUrl = resolveSiteUrl(req.targetSiteUrl(), req.peerSiteId(), sourceId, "targetSiteUrl");
        String mode = normalizeTransferMode(req.mode());
        boolean deleteSource = "MIGRATE".equals(mode) && (req.deleteSource() == null || req.deleteSource());
        boolean isDefault = sourceId.equals(datasheetManager.getDefaultDatasheetId());

        String chosenFallback = null;
        if (deleteSource) {
            if (!datasheetManager.exists(sourceId)) {
                throw new IllegalArgumentException("Datasheet not found: " + sourceId);
            }
            if (isDefault) {
                chosenFallback = selectFallbackDatasheetId(sourceId, req.fallbackDatasheetId());
            }
        }

        BackupOptions backupOpts = new BackupOptions(
                req.includeDatabases() == null || req.includeDatabases(),
                req.includeExternalDatabases() == null || req.includeExternalDatabases(),
                req.includeExternalFiles() == null || req.includeExternalFiles(),
                true,
                true,
                false,
                Boolean.TRUE.equals(req.includeSecrets()),
                true,
                true);

        Path tempZip = Files.createTempFile("ds-transfer-push-", BACKUP_EXTENSION);
        try {
            BackupResult backup = createBackupToFile(sourceId, tempZip, backupOpts);
            List<String> warnings = new ArrayList<>(backup.manifest().warnings());

            RestoreOptions remoteRestoreOpts = new RestoreOptions(
                    req.targetDatasheetId() != null && !req.targetDatasheetId().isBlank()
                            ? req.targetDatasheetId().trim()
                            : sourceId,
                    null,
                    Boolean.TRUE.equals(req.overwrite()),
                    Boolean.TRUE.equals(req.activate()),
                    backupOpts.includeDatabases(),
                    req.externalDbStrategy() == null ? RestoreOptions.STRATEGY_CONVERT_TO_SQLITE : req.externalDbStrategy(),
                    req.datasourceOverrides(),
                    true,
                    false,
                    req.rewriteSiteReferences() == null || req.rewriteSiteReferences(),
                    true);

            String optsJson = JsonSupport.MAPPER.writeValueAsString(remoteRestoreOpts);
            String optsB64 = Base64.getEncoder().encodeToString(optsJson.getBytes(StandardCharsets.UTF_8));
            String restoreEndpoint = targetUrl + "/api/v1/datasheets/restore";
            URI uri = UrlPathSupport.assertSafeOutboundUrl(restoreEndpoint);

            HttpRequest.Builder rb = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMinutes(10))
                    .header("Content-Type", "application/zip")
                    .header("Accept", "application/json")
                    .header("X-Backup-Sha256", backup.sha256())
                    .header("X-Datasheet-Restore-Options", optsB64)
                    .POST(HttpRequest.BodyPublishers.ofFile(tempZip));
            applyBearerToken(rb, req.bearerToken());

            Map<String, Object> remoteParsed;
            try (HttpClient http = newHttpClient()) {
                HttpResponse<String> resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    throw new IllegalStateException("Remote Site restore failed with HTTP "
                            + resp.statusCode() + ": " + resp.body());
                }
                remoteParsed = JsonSupport.MAPPER.readValue(resp.body(), new TypeReference<>() {});
            }

            Object remoteStatus = remoteParsed.get("status");
            if (remoteStatus == null || !"restored".equalsIgnoreCase(String.valueOf(remoteStatus))) {
                throw new IllegalStateException("Unexpected remote restore response status: " + remoteStatus);
            }

            String targetId = remoteParsed.get("datasheetId") != null
                    ? String.valueOf(remoteParsed.get("datasheetId"))
                    : remoteRestoreOpts.targetDatasheetId();

            boolean sourceDeleted = false;
            String switchedTo = null;
            if (deleteSource) {
                if (sourceId.equals(datasheetManager.getDefaultDatasheetId())) {
                    String fallback = selectFallbackDatasheetId(sourceId, chosenFallback);
                    datasheetManager.setDefaultDatasheetId(fallback);
                    switchedTo = fallback;
                }
                datasheetManager.deleteDatasheet(sourceId, false);
                sourceDeleted = true;
                if (eventBus != null) {
                    eventBus.publishSiteEvent("DATASHEET_DELETED", null, sourceId, null);
                }
            }

            return new TransferResult(
                    "transferred",
                    "PUSH",
                    mode,
                    config.siteId(),
                    sourceId,
                    targetUrl,
                    targetId,
                    sourceDeleted,
                    switchedTo,
                    backup.sha256(),
                    backup.sizeBytes(),
                    remoteParsed,
                    null,
                    List.copyOf(warnings));
        } finally {
            Files.deleteIfExists(tempZip);
        }
    }

    public TransferResult pullFromRemoteSite(PullRequest req) throws Exception {
        Objects.requireNonNull(req, "Pull request must not be null");
        String sourceUrl = resolveSiteUrl(req.sourceSiteUrl(), req.peerSiteId(), null, "sourceSiteUrl");
        String requestedSourceId = (req.sourceDatasheetId() == null || req.sourceDatasheetId().isBlank())
                ? "active"
                : req.sourceDatasheetId().trim();
        String mode = normalizeTransferMode(req.mode());
        boolean deleteSource = "MIGRATE".equals(mode) && (req.deleteSource() == null || req.deleteSource());

        boolean includeDbs = req.includeDatabases() == null || req.includeDatabases();
        boolean includeExtDbs = req.includeExternalDatabases() == null || req.includeExternalDatabases();
        boolean includeExtFiles = req.includeExternalFiles() == null || req.includeExternalFiles();
        boolean includeSecrets = Boolean.TRUE.equals(req.includeSecrets());

        String backupEndpoint = sourceUrl + "/api/v1/datasheets/"
                + UrlPathSupport.encodePathSegment(requestedSourceId)
                + "/backup?includeDatabases=" + includeDbs
                + "&includeExternalDatabases=" + includeExtDbs
                + "&includeExternalFiles=" + includeExtFiles
                + "&includeSecrets=" + includeSecrets;
        URI backupUri = UrlPathSupport.assertSafeOutboundUrl(backupEndpoint);

        Path tempZip = Files.createTempFile("ds-transfer-pull-", BACKUP_EXTENSION);
        try {
            HttpRequest.Builder getReq = HttpRequest.newBuilder(backupUri)
                    .timeout(Duration.ofMinutes(10))
                    .header("Accept", "application/zip, application/octet-stream")
                    .GET();
            applyBearerToken(getReq, req.bearerToken());

            String expectedSha;
            String remoteResolvedDsId;
            try (HttpClient http = newHttpClient()) {
                HttpResponse<Path> resp = http.send(getReq.build(), HttpResponse.BodyHandlers.ofFile(tempZip));
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    String errBody = Files.exists(tempZip) ? Files.readString(tempZip, StandardCharsets.UTF_8) : "";
                    throw new IllegalStateException("Remote Site backup download failed with HTTP "
                            + resp.statusCode() + ": " + errBody);
                }
                expectedSha = resp.headers().firstValue("X-Backup-Sha256").orElse(null);
                remoteResolvedDsId = resp.headers().firstValue("X-Datasheet-Id").orElse(null);
            }

            long archiveSize = Files.size(tempZip);
            String actualSha = computeFileSha256(tempZip);
            if (expectedSha != null && !expectedSha.isBlank() && !expectedSha.trim().equalsIgnoreCase(actualSha)) {
                throw new IllegalArgumentException(
                        "Downloaded backup SHA-256 mismatch: expected " + expectedSha + ", got " + actualSha);
            }

            RestoreOptions restoreOpts = new RestoreOptions(
                    req.targetDatasheetId(),
                    null,
                    Boolean.TRUE.equals(req.overwrite()),
                    Boolean.TRUE.equals(req.activate()),
                    includeDbs,
                    req.externalDbStrategy() == null ? RestoreOptions.STRATEGY_CONVERT_TO_SQLITE : req.externalDbStrategy(),
                    req.datasourceOverrides(),
                    true,
                    false,
                    req.rewriteSiteReferences() == null || req.rewriteSiteReferences(),
                    true);
            RestoreResult localRestore = restoreBackupFile(tempZip, restoreOpts);
            List<String> warnings = new ArrayList<>(localRestore.warnings());

            String resolvedSourceId = (remoteResolvedDsId != null && !remoteResolvedDsId.isBlank())
                    ? remoteResolvedDsId.trim()
                    : localRestore.sourceDatasheetId();

            boolean sourceDeleted = false;
            if (deleteSource && resolvedSourceId != null && !resolvedSourceId.isBlank()) {
                String delUrl = sourceUrl + "/api/v1/datasheets/" + UrlPathSupport.encodePathSegment(resolvedSourceId);
                HttpRequest.Builder delReq = HttpRequest.newBuilder(UrlPathSupport.assertSafeOutboundUrl(delUrl))
                        .timeout(Duration.ofSeconds(60))
                        .DELETE();
                applyBearerToken(delReq, req.bearerToken());
                try (HttpClient http = newHttpClient()) {
                    HttpResponse<String> delResp = http.send(delReq.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    if (delResp.statusCode() >= 200 && delResp.statusCode() < 300) {
                        sourceDeleted = true;
                    } else if (delResp.statusCode() == 400) {
                        warnings.add("Local restore succeeded, but remote source datasheet '" + resolvedSourceId
                                + "' was not deleted (likely currently active or sole workspace on source Site): "
                                + delResp.body());
                    } else {
                        warnings.add("Local restore succeeded, but remote delete returned HTTP "
                                + delResp.statusCode() + ": " + delResp.body());
                    }
                }
            }

            return new TransferResult(
                    "transferred",
                    "PULL",
                    mode,
                    localRestore.sourceSiteId(),
                    resolvedSourceId,
                    sourceUrl,
                    localRestore.datasheetId(),
                    sourceDeleted,
                    null,
                    actualSha,
                    archiveSize,
                    null,
                    localRestore,
                    List.copyOf(warnings));
        } finally {
            Files.deleteIfExists(tempZip);
        }
    }

    public Map<String, Object> listRemoteDatasheets(String remoteSiteUrl, String bearerToken) throws IOException, InterruptedException {
        String baseUrl = resolveSiteUrl(remoteSiteUrl, null, null, "remoteSiteUrl");
        URI uri = UrlPathSupport.assertSafeOutboundUrl(baseUrl + "/api/v1/datasheets");
        HttpRequest.Builder rb = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/json")
                .GET();
        applyBearerToken(rb, bearerToken);
        try (HttpClient http = newHttpClient()) {
            HttpResponse<String> resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("Remote Site datasheet listing failed with HTTP "
                        + resp.statusCode() + ": " + resp.body());
            }
            return JsonSupport.MAPPER.readValue(resp.body(), new TypeReference<>() {});
        }
    }

    // ==================== Offline CLI Operations ====================

    public static BackupResult backupOffline(
            Path siteDataDir,
            String siteId,
            String rawDatasheetId,
            Path outputFile,
            BackupOptions rawOptions) throws Exception {
        BackupOptions options = rawOptions == null ? BackupOptions.defaults() : rawOptions;
        Path normCellDir = siteDataDir.toAbsolutePath().normalize();
        String targetId = resolveOfflineDatasheetId(normCellDir, rawDatasheetId);
        Map<String, Path> registry = readOfflineRegistry(normCellDir);
        Path dsDir = resolveOfflineDatasheetDir(normCellDir, registry, targetId);
        Path manifestFile = dsDir.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            throw new IllegalArgumentException("Datasheet manifest not found: " + manifestFile);
        }
        DatasheetManifest manifest = JsonSupport.MAPPER.readValue(manifestFile.toFile(), DatasheetManifest.class);
        Path codeDir = resolveCodeDirStatic(normCellDir, dsDir, manifest.codeDir());
        String effectiveSiteId = (siteId == null || siteId.isBlank()) ? "local-site" : siteId.trim();
        return createBackupInternal(effectiveSiteId, manifest, dsDir, codeDir, null, null, outputFile, options);
    }

    public static List<BackupResult> backupAllOffline(
            Path siteDataDir,
            String siteId,
            Path outputDir,
            boolean timestamped,
            BackupOptions rawOptions) throws Exception {
        Path normCellDir = siteDataDir.toAbsolutePath().normalize();
        List<String> ids = discoverOfflineDatasheetIds(normCellDir);
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("No datasheets found in " + normCellDir.resolve("datasheets"));
        }
        Files.createDirectories(outputDir);
        String ts = TS_FMT.format(Instant.now());
        List<BackupResult> results = new ArrayList<>(ids.size());
        for (String id : ids) {
            String fileName = timestamped ? (id + "-" + ts + BACKUP_EXTENSION) : (id + BACKUP_EXTENSION);
            results.add(backupOffline(normCellDir, siteId, id, outputDir.resolve(fileName), rawOptions));
        }
        return results;
    }

    public static BackupInspectionResult inspectOffline(Path backupZip, Path siteDataDir, boolean verifyChecksums)
            throws IOException {
        Path normCellDir = siteDataDir == null ? null : siteDataDir.toAbsolutePath().normalize();
        return inspectBackupInternal(backupZip, verifyChecksums, null, normCellDir);
    }

    public static RestoreResult restoreOffline(
            Path siteDataDir,
            String siteId,
            Path backupZip,
            RestoreOptions rawOptions) throws Exception {
        RestoreOptions options = rawOptions == null ? RestoreOptions.defaults() : rawOptions;
        Path normCellDir = siteDataDir.toAbsolutePath().normalize();
        String effectiveSiteId = (siteId == null || siteId.isBlank()) ? "local-site" : siteId.trim();
        return restoreBackupInternal(backupZip, options, effectiveSiteId, null, normCellDir, null);
    }

    // ==================== Shared Core Archive Writer ====================

    private static BackupResult createBackupInternal(
            String sourceSiteId,
            DatasheetManifest rawManifest,
            Path dsDir,
            Path codeDir,
            DatasourceCatalog activeCatalog,
            SchemaIntrospector activeIntrospector,
            Path outputZipFile,
            BackupOptions options) throws Exception {
        Path outAbs = outputZipFile.toAbsolutePath().normalize();
        if (outAbs.getParent() != null) {
            Files.createDirectories(outAbs.getParent());
        }
        Path tempZip = (outAbs.getParent() != null ? outAbs.getParent() : Path.of("."))
                .resolve("." + outAbs.getFileName() + "." + UUID.randomUUID().toString().substring(0, 8) + ".tmp");

        List<String> warnings = new ArrayList<>();
        List<BackupManifest.DatabaseEntry> dbEntries = new ArrayList<>();
        List<BackupManifest.ExternalFileEntry> extFileEntries = new ArrayList<>();
        Map<String, String> checksums = new LinkedHashMap<>();
        Map<String, Long> entrySizes = new LinkedHashMap<>();
        Set<Path> alreadySnapshottedFiles = new HashSet<>();
        Set<String> writtenEntries = new HashSet<>();

        Path tempSnapDir = Files.createTempDirectory("ds-backup-snap-");
        BackupManifest backupManifest;
        try {
            try (OutputStream fos = Files.newOutputStream(tempZip);
                 ZipOutputStream zos = new ZipOutputStream(fos, StandardCharsets.UTF_8)) {
                HashingZipWriter zw = new HashingZipWriter(zos, checksums, entrySizes, writtenEntries);

                // 1. SQL databases
                if (options.includeDatabases()) {
                    for (DatasourceConfig sql : rawManifest.sqlDatasources()) {
                        snapshotSqlDatasource(
                                sql, dsDir, activeCatalog, activeIntrospector, tempSnapDir,
                                options, zw, alreadySnapshottedFiles, dbEntries, warnings);
                    }
                }

                // 2. Managed datasheet directory files (db/ skipped since snapshotted or excluded)
                Path normDsDir = dsDir.toAbsolutePath().normalize();
                if (Files.isDirectory(normDsDir)) {
                    try (Stream<Path> walk = Files.walk(normDsDir)) {
                        for (Path p : walk.sorted().toList()) {
                            if (Files.isSymbolicLink(p) || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                                continue;
                            }
                            Path relPath = normDsDir.relativize(p);
                            String relUnix = relPath.toString().replace('\\', '/');
                            String fileName = p.getFileName().toString();
                            if (MANIFEST_FILE.equals(relUnix)
                                    || UI_STATE_FILE.equals(relUnix)
                                    || shouldSkipVolatileFile(fileName)) {
                                continue;
                            }
                            if (relUnix.startsWith("code/")) {
                                continue; // Handled explicitly below to support custom codeDir
                            }
                            if (relUnix.startsWith("db/")) {
                                if (!options.includeDatabases() || alreadySnapshottedFiles.contains(p.toAbsolutePath().normalize())) {
                                    continue;
                                }
                                if (isSqliteDbFile(fileName)) {
                                    snapshotStandaloneSqliteFile(p, "datasheet/" + relUnix, tempSnapDir, zw, warnings);
                                    continue;
                                }
                            }
                            if (relUnix.startsWith("derived/")) {
                                if (!options.includeDerived()) {
                                    continue;
                                }
                                if (isSqliteDbFile(fileName)) {
                                    snapshotStandaloneSqliteFile(p, "datasheet/" + relUnix, tempSnapDir, zw, warnings);
                                    continue;
                                }
                            }
                            if (relUnix.startsWith("migrations/") && !options.includeMigrations()) {
                                continue;
                            }
                            zw.writeFile("datasheet/" + relUnix, p);
                        }
                    }
                }

                // 3. Optional UI state
                if (options.includeUiState()) {
                    Path uiState = normDsDir.resolve(UI_STATE_FILE);
                    if (Files.isRegularFile(uiState, LinkOption.NOFOLLOW_LINKS)) {
                        zw.writeFile("datasheet/" + UI_STATE_FILE, uiState);
                    }
                }

                // 4. Canonical or custom code/ workspace (normalized into datasheet/code/)
                if (codeDir != null && Files.isDirectory(codeDir)) {
                    Path normCode = codeDir.toAbsolutePath().normalize();
                    try (Stream<Path> walk = Files.walk(normCode)) {
                        for (Path p : walk.sorted().toList()) {
                            if (Files.isSymbolicLink(p) || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                                continue;
                            }
                            String relUnix = normCode.relativize(p).toString().replace('\\', '/');
                            String fileName = p.getFileName().toString();
                            if (shouldExcludeCodeRelativePath(relUnix, options.includeCodeBuildCache())
                                    || shouldSkipVolatileFile(fileName)) {
                                continue;
                            }
                            zw.writeFile("datasheet/code/" + relUnix, p);
                        }
                    }
                }

                // 5. External Git repositories listed in manifest.gitRepos
                List<DatasheetManifest.GitRepoSpec> portableRepos = new ArrayList<>();
                for (DatasheetManifest.GitRepoSpec repo : rawManifest.gitRepos()) {
                    if (repo == null || repo.relativePath() == null || repo.relativePath().isBlank()) {
                        continue;
                    }
                    Path rawPath = Path.of(repo.relativePath());
                    if (rawPath.isAbsolute()) {
                        Path repoAbs = rawPath.normalize();
                        if (Files.isDirectory(repoAbs)) {
                            String relTarget = "repos/" + ExternalDatabaseSnapshot.sanitizeSlug(repo.name());
                            copyTreeIntoZip(repoAbs, "datasheet/" + relTarget, zw);
                            portableRepos.add(new DatasheetManifest.GitRepoSpec(repo.name(), relTarget));
                        } else {
                            warnings.add("External Git repo '" + repo.name() + "' not found at " + repoAbs);
                            portableRepos.add(repo);
                        }
                    } else {
                        portableRepos.add(repo);
                    }
                }

                // 6. External file datasources outside dsDir
                if (options.includeExternalFiles()) {
                    for (FileDatasourceConfig fc : rawManifest.fileDatasources()) {
                        String rawPath = fc.filePath();
                        if (rawPath == null || rawPath.isBlank() || rawPath.contains("${")) {
                            continue;
                        }
                        Path p = Path.of(rawPath);
                        Path abs = p.isAbsolute() ? p.normalize() : normDsDir.resolve(p).normalize();
                        if (abs.startsWith(normDsDir)) {
                            continue; // Already included under datasheet/
                        }
                        if (Files.isRegularFile(abs, LinkOption.NOFOLLOW_LINKS)) {
                            String archivePath = "external-files/"
                                    + ExternalDatabaseSnapshot.sanitizeSlug(fc.id())
                                    + "/" + abs.getFileName().toString();
                            zw.writeFile(archivePath, abs);
                            extFileEntries.add(new BackupManifest.ExternalFileEntry(
                                    fc.id(), abs.toString(), archivePath, Files.size(abs)));
                        } else {
                            warnings.add("External file datasource 'file:" + fc.id() + "' not found at " + abs);
                        }
                    }
                }

                // 7. Write portable datasheet/manifest.json
                DatasheetManifest portable = rawManifest.toBuilder()
                        .codeDir(null)
                        .gitRepos(portableRepos)
                        .build();
                DatasheetManifest manifestToWrite = options.includeSecrets() ? portable : portable.redactedCopy();
                byte[] manifestBytes = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifestToWrite);
                zw.writeStream("datasheet/" + MANIFEST_FILE, out -> out.write(manifestBytes));

                // 8. Build & write backup.json LAST (not listed in its own checksums map)
                Map<String, Integer> assetCounts = new LinkedHashMap<>();
                assetCounts.put("sqlDatasources", rawManifest.sqlDatasources().size());
                assetCounts.put("restDatasources", rawManifest.restDatasources().size());
                assetCounts.put("dsDatasources", rawManifest.dsDatasources().size());
                assetCounts.put("programmaticDatasources", rawManifest.programmaticDatasources().size());
                assetCounts.put("fileDatasources", rawManifest.fileDatasources().size());
                assetCounts.put("views", rawManifest.derivedDatasources().size());
                assetCounts.put("updates", rawManifest.updates().size());
                assetCounts.put("forms", rawManifest.forms().size());
                assetCounts.put("reports", rawManifest.reports().size());
                assetCounts.put("applications", rawManifest.applications().size());
                assetCounts.put("hooks", rawManifest.hooks().size());
                assetCounts.put("endpoints", rawManifest.endpoints().size());
                assetCounts.put("lookups", rawManifest.lookups().size());
                assetCounts.put("customTypes", rawManifest.customTypes().size());
                assetCounts.put("gitRepos", portableRepos.size());

                backupManifest = new BackupManifest(
                        BackupManifest.CURRENT_FORMAT_VERSION,
                        Instant.now().toString(),
                        EngineVersion.versionString(),
                        SdkVersion.versionString(),
                        sourceSiteId,
                        rawManifest.id(),
                        rawManifest.name(),
                        rawManifest.description(),
                        rawManifest.codeDir(),
                        !options.includeSecrets(),
                        options,
                        assetCounts,
                        dbEntries,
                        extFileEntries,
                        warnings,
                        checksums,
                        entrySizes);
                byte[] backupJson = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(backupManifest);
                zos.putNextEntry(new ZipEntry(BACKUP_MANIFEST_FILE));
                zos.write(backupJson);
                zos.closeEntry();

                zos.finish();
                zos.flush();
            }
            FileTreeSupport.moveAtomically(tempZip, outAbs);
            long finalSize = Files.size(outAbs);
            String archiveSha = computeFileSha256(outAbs);
            String fileName = outAbs.getFileName().toString();
            log.info("Created datasheet backup '{}' ({} bytes, sha256={}, {} DB entries, {} warnings)",
                    fileName, finalSize, archiveSha, dbEntries.size(), warnings.size());
            return new BackupResult(fileName, outAbs, finalSize, archiveSha, backupManifest);
        } catch (Exception e) {
            Files.deleteIfExists(tempZip);
            throw e;
        } finally {
            FileTreeSupport.deleteDirectoryQuietly(tempSnapDir);
        }
    }

    private static void snapshotSqlDatasource(
            DatasourceConfig sql,
            Path dsDir,
            DatasourceCatalog activeCatalog,
            SchemaIntrospector activeIntrospector,
            Path tempSnapDir,
            BackupOptions options,
            HashingZipWriter zw,
            Set<Path> alreadySnapshottedFiles,
            List<BackupManifest.DatabaseEntry> dbEntries,
            List<String> warnings) throws Exception {
        String dsId = sql.id();
        String resolvedUrl = EnvPlaceholderResolver.resolveForDatasource(dsId, sql.jdbcUrl());
        if (resolvedUrl == null || resolvedUrl.isBlank()) {
            warnings.add("Database '" + dsId + "' has blank jdbcUrl; skipped snapshot.");
            dbEntries.add(new BackupManifest.DatabaseEntry(dsId, "UNKNOWN", "UNKNOWN", null, 0, 0L, "SKIPPED", "Blank JDBC URL"));
            return;
        }

        if (resolvedUrl.startsWith("jdbc:sqlite:")) {
            if (isMemorySqliteUrl(resolvedUrl)) {
                if (activeCatalog != null && activeCatalog.exists(dsId)) {
                    Path snap = tempSnapDir.resolve("mem-" + ExternalDatabaseSnapshot.sanitizeSlug(dsId) + "-" + UUID.randomUUID() + ".db");
                    try (Connection conn = activeCatalog.getConnection(dsId)) {
                        vacuumInto(conn, snap);
                    }
                    String archivePath = "databases/sqlite/" + ExternalDatabaseSnapshot.sanitizeSlug(dsId) + ".db";
                    zw.writeFile(archivePath, snap);
                    long[] stats = countSqliteTablesAndRows(snap);
                    dbEntries.add(new BackupManifest.DatabaseEntry(
                            dsId, "MEMORY_SQLITE", "SQLITE", archivePath, (int) stats[0], stats[1], "CAPTURED", null));
                } else {
                    String msg = "In-memory SQLite database '" + dsId + "' is not active and cannot be snapshotted offline.";
                    warnings.add(msg);
                    dbEntries.add(new BackupManifest.DatabaseEntry(dsId, "MEMORY_SQLITE", "SQLITE", null, 0, 0L, "SKIPPED", msg));
                }
                return;
            }

            Optional<Path> fileOpt = DatasourceCatalog.resolveSqliteFilePath(resolvedUrl, dsDir);
            if (fileOpt.isEmpty()) {
                warnings.add("SQLite datasource '" + dsId + "' uses unsupported URL form; skipped file snapshot.");
                dbEntries.add(new BackupManifest.DatabaseEntry(dsId, "SQLITE", "SQLITE", null, 0, 0L, "SKIPPED", "Unsupported SQLite URL"));
                return;
            }
            Path srcDb = fileOpt.get().toAbsolutePath().normalize();
            if (!Files.isRegularFile(srcDb)) {
                String msg = "SQLite file for '" + dsId + "' not found: " + srcDb;
                if (options.failOnDatabaseError()) {
                    throw new IllegalStateException(msg);
                }
                warnings.add(msg);
                dbEntries.add(new BackupManifest.DatabaseEntry(dsId, "SQLITE", "SQLITE", null, 0, 0L, "SKIPPED", msg));
                return;
            }
            alreadySnapshottedFiles.add(srcDb);
            Path normDsDir = dsDir.toAbsolutePath().normalize();
            boolean managed = srcDb.startsWith(normDsDir);
            String archivePath = managed
                    ? "datasheet/" + normDsDir.relativize(srcDb).toString().replace('\\', '/')
                    : "databases/sqlite/" + ExternalDatabaseSnapshot.sanitizeSlug(dsId) + ".db";
            String kind = managed ? "MANAGED_SQLITE" : "EXTERNAL_SQLITE";

            Path snap = tempSnapDir.resolve("sqlite-" + ExternalDatabaseSnapshot.sanitizeSlug(dsId) + "-" + UUID.randomUUID() + ".db");
            snapshotSqliteSource(sql, dsId, srcDb, activeCatalog, snap, warnings);
            zw.writeFile(archivePath, snap);
            long[] stats = countSqliteTablesAndRows(snap);
            dbEntries.add(new BackupManifest.DatabaseEntry(
                    dsId, kind, "SQLITE", archivePath, (int) stats[0], stats[1], "CAPTURED", null));
            return;
        }

        // Managed embedded H2 database inside dsDir (preserve .mv.db directly including views, aliases, and Liquibase history)
        if (DatasourceCatalog.isH2FileUrl(resolvedUrl)) {
            Optional<Path> h2FileOpt = DatasourceCatalog.resolveH2FilePath(resolvedUrl, dsDir);
            Path normDsDir = dsDir.toAbsolutePath().normalize();
            if (h2FileOpt.isPresent()) {
                Path srcH2 = h2FileOpt.get().toAbsolutePath().normalize();
                if (srcH2.startsWith(normDsDir)) {
                    if (!Files.isRegularFile(srcH2)) {
                        String msg = "H2 file for '" + dsId + "' not found: " + srcH2;
                        if (options.failOnDatabaseError()) {
                            throw new IllegalStateException(msg);
                        }
                        warnings.add(msg);
                        dbEntries.add(new BackupManifest.DatabaseEntry(dsId, "MANAGED_H2", "H2", null, 0, 0L, "SKIPPED", msg));
                        return;
                    }
                    alreadySnapshottedFiles.add(srcH2);
                    String archivePath = "datasheet/" + normDsDir.relativize(srcH2).toString().replace('\\', '/');
                    Path snap = tempSnapDir.resolve("h2-" + ExternalDatabaseSnapshot.sanitizeSlug(dsId) + "-" + UUID.randomUUID() + ".mv.db");
                    boolean isOpen = activeCatalog != null && activeCatalog.exists(dsId);
                    if (isOpen) {
                        activeCatalog.backupH2IfOpen(dsId, snap);
                    } else {
                        Files.copy(srcH2, snap, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                    zw.writeFile(archivePath, snap);
                    long[] stats = countH2TablesAndRows(sql, dsId, srcH2, activeCatalog);
                    dbEntries.add(new BackupManifest.DatabaseEntry(
                            dsId, "MANAGED_H2", "H2", archivePath, (int) stats[0], stats[1], "CAPTURED", null));
                    return;
                }
            }
        }

        // External non-SQLite JDBC database
        if (!options.includeExternalDatabases()) {
            dbEntries.add(new BackupManifest.DatabaseEntry(
                    dsId, "EXTERNAL_JDBC", "UNKNOWN", null, 0, 0L, "SKIPPED", "Excluded by includeExternalDatabases=false"));
            return;
        }
        try {
            BackupManifest.DatabaseEntry entry = ExternalDatabaseSnapshot.exportExternalDatabase(
                    sql, activeCatalog, activeIntrospector, zw::writeStream, warnings);
            dbEntries.add(entry);
        } catch (Exception e) {
            if (options.failOnDatabaseError()) {
                throw new IllegalStateException("Failed snapshotting external database '" + dsId + "': " + e.getMessage(), e);
            }
            String msg = "Skipped external database '" + dsId + "' due to error: " + e.getMessage();
            log.warn(msg, e);
            warnings.add(msg);
            dbEntries.add(new BackupManifest.DatabaseEntry(dsId, "EXTERNAL_JDBC", "UNKNOWN", null, 0, 0L, "SKIPPED", e.getMessage()));
        }
    }

    private static void snapshotStandaloneSqliteFile(
            Path srcDb,
            String archivePath,
            Path tempSnapDir,
            HashingZipWriter zw,
            List<String> warnings) throws IOException {
        Path snap = tempSnapDir.resolve("db-" + UUID.randomUUID() + ".db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + srcDb.toAbsolutePath())) {
            vacuumInto(conn, snap);
        } catch (SQLException e) {
            warnings.add("VACUUM INTO failed for " + srcDb.getFileName() + " (" + e.getMessage() + "); copied raw file.");
            Files.copy(srcDb, snap);
        }
        zw.writeFile(archivePath, snap);
    }

    private static void snapshotSqliteSource(
            DatasourceConfig sql,
            String dsId,
            Path srcDb,
            DatasourceCatalog activeCatalog,
            Path destSnap,
            List<String> warnings) throws IOException {
        boolean isOpen = activeCatalog != null && activeCatalog.exists(dsId);
        try {
            if (isOpen) {
                try (Connection conn = activeCatalog.getConnection(dsId)) {
                    vacuumInto(conn, destSnap);
                    return;
                }
            }
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + srcDb.toAbsolutePath())) {
                vacuumInto(conn, destSnap);
            }
        } catch (SQLException vacErr) {
            log.debug("VACUUM INTO failed for SQLite '{}' ({}); attempting checkpoint+copy fallback", dsId, vacErr.getMessage());
            Files.deleteIfExists(destSnap);
            if (isOpen && !sql.readOnly()) {
                try {
                    activeCatalog.checkpointSqliteIfOpen(dsId);
                } catch (Exception ignored) {
                }
            } else if (!sql.readOnly()) {
                try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + srcDb.toAbsolutePath());
                     Statement st = conn.createStatement()) {
                    st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
                } catch (SQLException ignored) {
                }
            }
            Files.copy(srcDb, destSnap);
            warnings.add("SQLite '" + dsId + "': VACUUM INTO fallback used raw copy (" + vacErr.getMessage() + ").");
        }
    }

    private static void vacuumInto(Connection conn, Path destFile) throws SQLException {
        String escaped = destFile.toAbsolutePath().normalize().toString().replace("'", "''");
        try (Statement st = conn.createStatement()) {
            st.execute("VACUUM INTO '" + escaped + "'");
        }
    }

    private static long[] countSqliteTablesAndRows(Path sqliteFile) {
        long tables = 0L;
        long rows = 0L;
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + sqliteFile.toAbsolutePath());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
            List<String> names = new ArrayList<>();
            while (rs.next()) {
                String n = rs.getString(1);
                if (DatasourceCatalog.isUserTable(n)) {
                    names.add(n);
                }
            }
            tables = names.size();
            for (String tbl : names) {
                String quoted = "\"" + tbl.replace("\"", "\"\"") + "\"";
                try (ResultSet crs = st.executeQuery("SELECT COUNT(*) FROM " + quoted)) {
                    if (crs.next()) {
                        rows += crs.getLong(1);
                    }
                }
            }
        } catch (SQLException ignored) {
        }
        return new long[]{tables, rows};
    }

    // ==================== Shared Core Inspect & Restore ====================

    private static BackupInspectionResult inspectBackupInternal(
            Path backupZip,
            boolean verifyChecksums,
            DatasheetManager liveManager,
            Path offlineSiteDataDir) throws IOException {
        if (backupZip == null || !Files.isRegularFile(backupZip)) {
            throw new IllegalArgumentException("Backup archive does not exist: " + backupZip);
        }
        Path extractDir = Files.createTempDirectory("ds-backup-inspect-");
        try {
            FileTreeSupport.unzipSafely(backupZip, extractDir, MAX_BACKUP_ZIP_ENTRIES, maxBackupBytes());
            BackupManifest backupManifest = readBackupManifest(extractDir);
            readDatasheetManifestFromExtracted(extractDir);

            List<String> warnings = new ArrayList<>(backupManifest.warnings());
            if (backupManifest.formatVersion() > BackupManifest.CURRENT_FORMAT_VERSION) {
                warnings.add("Archive format version " + backupManifest.formatVersion()
                        + " is newer than supported version " + BackupManifest.CURRENT_FORMAT_VERSION);
            }

            List<String> mismatched = new ArrayList<>();
            List<String> missing = new ArrayList<>();
            int verifiedCount = 0;
            if (verifyChecksums) {
                ChecksumReport report = verifyExtractedChecksums(extractDir, backupManifest.checksums());
                verifiedCount = report.verifiedCount();
                mismatched.addAll(report.mismatched());
                missing.addAll(report.missing());
            }

            String suggestedId = backupManifest.datasheetId();
            boolean targetExists;
            boolean targetIsActive;
            if (liveManager != null) {
                targetExists = liveManager.exists(suggestedId);
                targetIsActive = suggestedId.equals(liveManager.getDefaultDatasheetId());
            } else if (offlineSiteDataDir != null) {
                targetExists = offlineDatasheetExists(offlineSiteDataDir, suggestedId);
                targetIsActive = suggestedId.equals(readOfflineActivePointer(offlineSiteDataDir));
            } else {
                targetExists = false;
                targetIsActive = false;
            }

            boolean valid = backupManifest.formatVersion() <= BackupManifest.CURRENT_FORMAT_VERSION
                    && mismatched.isEmpty()
                    && missing.isEmpty();

            return new BackupInspectionResult(
                    valid,
                    verifyChecksums,
                    verifiedCount,
                    List.copyOf(mismatched),
                    List.copyOf(missing),
                    targetExists,
                    targetIsActive,
                    suggestedId,
                    backupManifest,
                    List.copyOf(warnings));
        } finally {
            FileTreeSupport.deleteDirectoryQuietly(extractDir);
        }
    }

    private static RestoreResult restoreBackupInternal(
            Path backupZip,
            RestoreOptions options,
            String targetSiteId,
            DatasheetManager liveManager,
            Path offlineSiteDataDir,
            GridEventBus eventBus) throws Exception {
        if (backupZip == null || !Files.isRegularFile(backupZip)) {
            throw new IllegalArgumentException("Backup archive does not exist: " + backupZip);
        }
        String extStrategy = options.normalizedExternalDbStrategy();
        Path extractDir = Files.createTempDirectory("ds-backup-restore-");
        Path stagingDir = Files.createTempDirectory("ds-backup-stage-");
        try {
            FileTreeSupport.unzipSafely(backupZip, extractDir, MAX_BACKUP_ZIP_ENTRIES, maxBackupBytes());
            BackupManifest backupManifest = readBackupManifest(extractDir);
            if (backupManifest.formatVersion() > BackupManifest.CURRENT_FORMAT_VERSION) {
                throw new IllegalArgumentException("Unsupported backup formatVersion "
                        + backupManifest.formatVersion() + " (max supported: "
                        + BackupManifest.CURRENT_FORMAT_VERSION + ")");
            }

            if (options.verifyChecksums()) {
                ChecksumReport report = verifyExtractedChecksums(extractDir, backupManifest.checksums());
                if (!report.missing().isEmpty() || !report.mismatched().isEmpty()) {
                    throw new IllegalArgumentException(
                            "Backup integrity check failed (missing=" + report.missing()
                                    + ", mismatched=" + report.mismatched() + ")");
                }
            }

            DatasheetManifest incoming = readDatasheetManifestFromExtracted(extractDir);
            String targetId = validateId(options.targetDatasheetId() != null ? options.targetDatasheetId() : incoming.id());

            boolean exists;
            DatasheetManifest existingManifest = null;
            if (liveManager != null) {
                exists = liveManager.exists(targetId);
                if (exists && !options.overwrite()) {
                    throw new IllegalStateException("Datasheet already exists: " + targetId);
                }
                if (exists) {
                    existingManifest = liveManager.readStoredManifest(targetId);
                }
            } else {
                exists = offlineDatasheetExists(offlineSiteDataDir, targetId);
                if (exists && !options.overwrite()) {
                    throw new IllegalStateException("Datasheet already exists: " + targetId);
                }
                if (exists) {
                    existingManifest = readOfflineManifest(offlineSiteDataDir, targetId);
                }
            }

            List<String> warnings = new ArrayList<>(backupManifest.warnings());
            boolean secretsPreserved = false;
            DatasheetManifest merged = incoming.toBuilder()
                    .id(targetId)
                    .codeDir(null)
                    .updatedAt(Instant.now().toString())
                    .build();

            // Preserve existing secrets when overwriting with a redacted backup
            if (exists && existingManifest != null && backupManifest.secretsRedacted() && options.preserveExistingSecrets()) {
                merged = mergePreservedSecrets(merged, existingManifest);
                secretsPreserved = true;
            }

            // Rewrite self-site references when moving to a different Site
            if (options.rewriteSiteReferences()
                    && backupManifest.sourceSiteId() != null
                    && !backupManifest.sourceSiteId().equals(targetSiteId)) {
                merged = rewriteSelfSiteReferences(merged, backupManifest.sourceSiteId(), targetSiteId);
            } else {
                merged = filterOutSelfPeer(merged, targetSiteId);
            }

            // Stage datasheet directory files
            Path srcDatasheetDir = extractDir.resolve("datasheet");
            if (Files.isDirectory(srcDatasheetDir)) {
                copyDatasheetStaging(srcDatasheetDir, stagingDir, options.restoreDatabases(), options.restoreUiState());
            }

            // Restore external file datasources into staging/files/imported/<fileId>/<filename>
            int externalFilesRestored = 0;
            if (!backupManifest.externalFiles().isEmpty()) {
                Map<String, String> filePathUpdates = new HashMap<>();
                for (BackupManifest.ExternalFileEntry extFile : backupManifest.externalFiles()) {
                    Path src = extractDir.resolve(extFile.archivePath()).normalize();
                    if (!src.startsWith(extractDir.toAbsolutePath().normalize()) || !Files.isRegularFile(src)) {
                        warnings.add("Missing external file entry in archive: " + extFile.archivePath());
                        continue;
                    }
                    String relDest = "files/imported/"
                            + ExternalDatabaseSnapshot.sanitizeSlug(extFile.fileId())
                            + "/" + src.getFileName().toString();
                    Path dest = stagingDir.resolve(relDest).normalize();
                    Files.createDirectories(dest.getParent());
                    Files.copy(src, dest, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    filePathUpdates.put(extFile.fileId().toLowerCase(Locale.ROOT), relDest);
                    externalFilesRestored++;
                }
                if (!filePathUpdates.isEmpty()) {
                    List<FileDatasourceConfig> updatedFiles = merged.fileDatasources().stream()
                            .map(fc -> {
                                String replacement = filePathUpdates.get(fc.id().toLowerCase(Locale.ROOT));
                                return replacement == null ? fc : fc.withFilePath(replacement);
                            })
                            .toList();
                    merged = merged.toBuilder().fileDatasources(updatedFiles).build();
                }
            }

            // Restore external/in-memory SQLite and external JDBC database snapshots
            List<ExternalDatabaseSnapshot.DatabaseRestoreResult> dbResults = new ArrayList<>();
            if (options.restoreDatabases()) {
                Map<String, DatasourceConfig> sqlByIdLower = new LinkedHashMap<>();
                for (DatasourceConfig sql : merged.sqlDatasources()) {
                    sqlByIdLower.put(sql.id().toLowerCase(Locale.ROOT), sql);
                }
                for (BackupManifest.DatabaseEntry dbEntry : backupManifest.databases()) {
                    if (!"CAPTURED".equalsIgnoreCase(dbEntry.status()) || dbEntry.archivePath() == null) {
                        continue;
                    }
                    String key = dbEntry.datasourceId().toLowerCase(Locale.ROOT);
                    DatasourceConfig cfg = sqlByIdLower.get(key);
                    if (cfg == null) {
                        continue;
                    }
                    if ("EXTERNAL_SQLITE".equals(dbEntry.kind()) || "MEMORY_SQLITE".equals(dbEntry.kind())) {
                        if (RestoreOptions.STRATEGY_SKIP_DATA.equals(extStrategy)) {
                            warnings.add("Skipped data restore for '" + dbEntry.datasourceId() + "' (externalDbStrategy=SKIP_DATA).");
                            continue;
                        }
                        Path srcDb = extractDir.resolve(dbEntry.archivePath()).normalize();
                        if (!srcDb.startsWith(extractDir.toAbsolutePath().normalize()) || !Files.isRegularFile(srcDb)) {
                            warnings.add("Missing SQLite snapshot in archive: " + dbEntry.archivePath());
                            continue;
                        }
                        String relDb = "db/" + ExternalDatabaseSnapshot.sanitizeSlug(dbEntry.datasourceId()) + ".db";
                        Path destDb = stagingDir.resolve(relDb).normalize();
                        Files.createDirectories(destDb.getParent());
                        Files.copy(srcDb, destDb, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        DatasourceConfig rewritten = new DatasourceConfig(
                                cfg.id(), "jdbc:sqlite:" + relDb, null, null, "org.sqlite.JDBC",
                                cfg.readOnly(), cfg.maxPoolSize(), null, Map.of(),
                                cfg.autoIncludeTables(), cfg.includedTables());
                        sqlByIdLower.put(key, rewritten);
                        dbResults.add(new ExternalDatabaseSnapshot.DatabaseRestoreResult(
                                dbEntry.datasourceId(), "SQLITE", dbEntry.tableCount(), dbEntry.rowCount(), 0, 0, List.of()));
                    } else if ("EXTERNAL_JDBC".equals(dbEntry.kind())) {
                        RestoreOptions.DatasourceTargetOverride override = options.findOverride(dbEntry.datasourceId());
                        if (RestoreOptions.STRATEGY_SKIP_DATA.equals(extStrategy)) {
                            if (override != null && override.jdbcUrl() != null) {
                                sqlByIdLower.put(key, applyOverride(cfg, override));
                            }
                            warnings.add("Skipped data restore for external database '" + dbEntry.datasourceId()
                                    + "' (externalDbStrategy=SKIP_DATA).");
                            continue;
                        }
                        Path snapDir = extractDir.resolve(dbEntry.archivePath()).normalize();
                        if (!snapDir.startsWith(extractDir.toAbsolutePath().normalize()) || !Files.isDirectory(snapDir)) {
                            warnings.add("Missing external database snapshot directory: " + dbEntry.archivePath());
                            continue;
                        }
                        if (RestoreOptions.STRATEGY_CONVERT_TO_SQLITE.equals(extStrategy)) {
                            String relDb = "db/" + ExternalDatabaseSnapshot.sanitizeSlug(dbEntry.datasourceId()) + ".db";
                            Path destDb = stagingDir.resolve(relDb).normalize();
                            DatasourceConfig tempTarget = new DatasourceConfig(
                                    cfg.id(), "jdbc:sqlite:" + destDb.toAbsolutePath(), null, null,
                                    "org.sqlite.JDBC", false, 1, null, Map.of(), true, List.of());
                            ExternalDatabaseSnapshot.DatabaseRestoreResult res =
                                    ExternalDatabaseSnapshot.restoreExternalDatabase(snapDir, tempTarget, true, null);
                            dbResults.add(res);
                            warnings.addAll(res.warnings());
                            DatasourceConfig storedCfg = new DatasourceConfig(
                                    cfg.id(), "jdbc:sqlite:" + relDb, null, null,
                                    "org.sqlite.JDBC", cfg.readOnly(), cfg.maxPoolSize(), null, Map.of(),
                                    cfg.autoIncludeTables(), cfg.includedTables());
                            sqlByIdLower.put(key, storedCfg);
                        } else {
                            DatasourceConfig effectiveTarget = applyOverride(cfg, override);
                            if (effectiveTarget.password() != null && "***".equals(effectiveTarget.password())) {
                                throw new IllegalArgumentException(
                                        "External database '" + cfg.id() + "' has redacted password '***'. "
                                                + "Provide a datasourceOverride or restore from a backup created with includeSecrets=true, "
                                                + "or use externalDbStrategy=CONVERT_TO_SQLITE.");
                            }
                            DatasourceConfig writableTarget = new DatasourceConfig(
                                    effectiveTarget.id(), effectiveTarget.jdbcUrl(), effectiveTarget.username(),
                                    effectiveTarget.password(), effectiveTarget.driverClassName(),
                                    false, effectiveTarget.maxPoolSize(),
                                    effectiveTarget.xaDataSourceClassName(), effectiveTarget.xaProperties(),
                                    true, List.of());
                            ExternalDatabaseSnapshot.DatabaseRestoreResult res =
                                    ExternalDatabaseSnapshot.restoreExternalDatabase(snapDir, writableTarget, options.overwrite(), null);
                            dbResults.add(res);
                            warnings.addAll(res.warnings());
                            sqlByIdLower.put(key, effectiveTarget);
                        }
                    }
                }
                merged = merged.toBuilder().sqlDatasources(new ArrayList<>(sqlByIdLower.values())).build();
            }

            // Install into live DatasheetManager or offline directory layout
            Path customDir = options.customDataDir() == null ? null : Path.of(options.customDataDir());
            DatasheetManifest installed;
            Path finalDir;
            boolean activated;
            if (liveManager != null) {
                boolean wasDefault = targetId.equals(liveManager.getDefaultDatasheetId());
                installed = liveManager.installRestoredDatasheet(stagingDir, merged, customDir, options.overwrite(), options.activate());
                finalDir = liveManager.getDataDir(targetId).toAbsolutePath().normalize();
                activated = options.activate() || wasDefault;
                if (eventBus != null) {
                    eventBus.publishSiteEvent("DATASHEET_RESTORED", null, targetId, null);
                }
            } else {
                finalDir = installOffline(offlineSiteDataDir, stagingDir, merged, customDir, options.overwrite(), options.activate());
                installed = merged;
                activated = options.activate();
            }

            return new RestoreResult(
                    "restored",
                    installed.id(),
                    installed.name(),
                    exists && options.overwrite(),
                    activated,
                    finalDir.toString(),
                    backupManifest.formatVersion(),
                    backupManifest.sourceSiteId(),
                    backupManifest.datasheetId(),
                    secretsPreserved,
                    List.copyOf(dbResults),
                    externalFilesRestored,
                    List.copyOf(warnings),
                    installed.redactedCopy());
        } finally {
            FileTreeSupport.deleteDirectoryQuietly(extractDir);
            FileTreeSupport.deleteDirectoryQuietly(stagingDir);
        }
    }

    // ==================== Secret Preservation & Cell Reference Rewriting ====================

    private static DatasourceConfig applyOverride(
            DatasourceConfig base,
            RestoreOptions.DatasourceTargetOverride override) {
        if (override == null) {
            return base;
        }
        return new DatasourceConfig(
                base.id(),
                override.jdbcUrl() != null ? override.jdbcUrl() : base.jdbcUrl(),
                override.username() != null ? override.username() : base.username(),
                override.password() != null ? override.password() : base.password(),
                override.driverClassName() != null ? override.driverClassName() : base.driverClassName(),
                override.readOnly() != null ? override.readOnly() : base.readOnly(),
                base.maxPoolSize(),
                override.jdbcUrl() != null ? null : base.xaDataSourceClassName(),
                override.jdbcUrl() != null ? Map.of() : base.xaProperties(),
                base.autoIncludeTables(),
                base.includedTables());
    }

    private static DatasheetManifest mergePreservedSecrets(DatasheetManifest incoming, DatasheetManifest existing) {
        Map<String, DatasourceConfig> existingSql = new HashMap<>();
        for (DatasourceConfig s : existing.sqlDatasources()) {
            existingSql.put(s.id().toLowerCase(Locale.ROOT), s);
        }
        List<DatasourceConfig> sqlOut = incoming.sqlDatasources().stream().map(s -> {
            DatasourceConfig prev = existingSql.get(s.id().toLowerCase(Locale.ROOT));
            if (prev == null) {
                return s;
            }
            String url = (s.jdbcUrl() != null && s.jdbcUrl().contains("***")) ? prev.jdbcUrl() : s.jdbcUrl();
            String pw = "***".equals(s.password()) ? prev.password() : s.password();
            Map<String, Object> xa = restoreRedactedMap(s.xaProperties(), prev.xaProperties());
            return new DatasourceConfig(s.id(), url, s.username(), pw, s.driverClassName(),
                    s.readOnly(), s.maxPoolSize(), s.xaDataSourceClassName(), xa,
                    s.autoIncludeTables(), s.includedTables());
        }).toList();

        Map<String, RestDatasourceConfig> existingRest = new HashMap<>();
        for (RestDatasourceConfig r : existing.restDatasources()) {
            existingRest.put(r.id().toLowerCase(Locale.ROOT), r);
        }
        List<RestDatasourceConfig> restOut = incoming.restDatasources().stream().map(r -> {
            RestDatasourceConfig prev = existingRest.get(r.id().toLowerCase(Locale.ROOT));
            if (prev == null) {
                return r;
            }
            String baseUrl = (r.baseUrl() != null && r.baseUrl().contains("***")) ? prev.baseUrl() : r.baseUrl();
            String tok = "***".equals(r.authToken()) ? prev.authToken() : r.authToken();
            Map<String, String> headers = new LinkedHashMap<>(r.defaultHeaders());
            headers.replaceAll((k, v) -> "***".equals(v) && prev.defaultHeaders().containsKey(k)
                    ? prev.defaultHeaders().get(k) : v);
            return new RestDatasourceConfig(r.id(), baseUrl, r.authType(), tok, r.authHeader(),
                    headers, r.resources(), r.operations(), r.readOnly());
        }).toList();

        Map<String, org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig> existingProg = new HashMap<>();
        for (var p : existing.programmaticDatasources()) {
            existingProg.put(p.id().toLowerCase(Locale.ROOT), p);
        }
        List<org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig> progOut = incoming.programmaticDatasources().stream().map(p -> {
            var prev = existingProg.get(p.id().toLowerCase(Locale.ROOT));
            if (prev == null) {
                return p;
            }
            return new org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig(
                    p.id(), p.pluginName(), p.runtime(), p.gitRepo(), p.gitCommitHash(),
                    p.readOnly(), p.supportsQuery(), p.description(),
                    restoreRedactedMap(p.config(), prev.config()));
        }).toList();

        Map<String, CustomDatasheetTypeConfig> existingTypes = new HashMap<>();
        for (CustomDatasheetTypeConfig t : existing.customTypes()) {
            existingTypes.put(t.name().toLowerCase(Locale.ROOT), t);
        }
        List<CustomDatasheetTypeConfig> typeOut = incoming.customTypes().stream().map(t -> {
            CustomDatasheetTypeConfig prev = existingTypes.get(t.name().toLowerCase(Locale.ROOT));
            if (prev == null) {
                return t;
            }
            return new CustomDatasheetTypeConfig(
                    t.name(), t.baseType(), t.description(), t.defaultSqlType(), t.maxLength(),
                    t.defaultValue(), t.pattern(), t.placeholder(), t.inputHint(), t.align(),
                    t.pluginName(), t.runtime(), t.gitRepo(), t.gitCommitHash(),
                    restoreRedactedMap(t.config(), prev.config()),
                    t.shareable(), t.sourceSiteId(), t.sourceUri());
        }).toList();

        return incoming.toBuilder()
                .sqlDatasources(sqlOut)
                .restDatasources(restOut)
                .programmaticDatasources(progOut)
                .customTypes(typeOut)
                .build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> restoreRedactedMap(Map<String, Object> incoming, Map<String, Object> existing) {
        if (incoming == null || incoming.isEmpty() || existing == null || existing.isEmpty()) {
            return incoming;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        incoming.forEach((k, v) -> {
            Object prev = existing.get(k);
            if ("***".equals(v) && prev != null) {
                out.put(k, prev);
            } else if (v instanceof Map<?, ?> inNested && prev instanceof Map<?, ?> prevNested) {
                out.put(k, restoreRedactedMap((Map<String, Object>) inNested, (Map<String, Object>) prevNested));
            } else if (v instanceof String s && s.contains("***") && prev instanceof String ps) {
                out.put(k, ps);
            } else {
                out.put(k, v);
            }
        });
        return out;
    }

    private static DatasheetManifest rewriteSelfSiteReferences(
            DatasheetManifest manifest,
            String sourceSiteId,
            String targetSiteId) {
        String oldPrefix = "ds://" + sourceSiteId + "/";
        String newPrefix = "ds://" + targetSiteId + "/";

        List<ExternalDsConfig> dsList = manifest.dsDatasources().stream().map(ds -> {
            String uri = ds.resourceUri();
            boolean hasOldPrefix = uri != null && uri.startsWith(oldPrefix);
            boolean matchesSite = sourceSiteId.equals(ds.siteId()) || hasOldPrefix;
            if (!matchesSite) {
                return ds;
            }
            String nextUri = hasOldPrefix
                    ? newPrefix + uri.substring(oldPrefix.length())
                    : uri;
            return new ExternalDsConfig(
                    ds.id(), nextUri, targetSiteId, ds.remoteDatasheetId(), null, ds.targetKind(),
                    ds.remoteResourceName(), ds.scopedTableName(), ds.tables(),
                    ds.defaultQueryParams(), ds.readOnly(), ds.remoteReadOnly(),
                    ds.allowQuery(), ds.description());
        }).toList();

        List<CustomDatasheetTypeConfig> typeList = manifest.customTypes().stream().map(t -> {
            String uri = t.sourceUri();
            boolean hasOldPrefix = uri != null && uri.startsWith(oldPrefix);
            boolean matchesSite = sourceSiteId.equals(t.sourceSiteId()) || hasOldPrefix;
            if (!matchesSite) {
                return t;
            }
            String nextSourceSite = sourceSiteId.equals(t.sourceSiteId()) ? targetSiteId : t.sourceSiteId();
            String nextUri = hasOldPrefix
                    ? newPrefix + uri.substring(oldPrefix.length())
                    : (t.shareable() ? SiteUri.forType(targetSiteId, manifest.id(), t.name()).toString() : uri);
            return new CustomDatasheetTypeConfig(
                    t.name(), t.baseType(), t.description(), t.defaultSqlType(), t.maxLength(),
                    t.defaultValue(), t.pattern(), t.placeholder(), t.inputHint(), t.align(),
                    t.pluginName(), t.runtime(), t.gitRepo(), t.gitCommitHash(),
                    t.config(), t.shareable(), nextSourceSite, nextUri);
        }).toList();

        return filterOutSelfPeer(manifest.toBuilder()
                .dsDatasources(dsList)
                .customTypes(typeList)
                .build(), targetSiteId);
    }

    private static DatasheetManifest filterOutSelfPeer(DatasheetManifest manifest, String targetSiteId) {
        List<SiteRegistry.PeerSite> filtered = manifest.peers().stream()
                .filter(p -> p != null && !targetSiteId.equals(p.siteId()))
                .toList();
        return manifest.toBuilder().peers(filtered).build();
    }

    // ==================== Offline Directory Helpers ====================

    private static Path installOffline(
            Path siteDataDir,
            Path stagingDir,
            DatasheetManifest manifest,
            Path customDataDir,
            boolean overwrite,
            boolean activate) throws IOException {
        Path dsRoot = siteDataDir.resolve("datasheets");
        Files.createDirectories(dsRoot);
        Map<String, Path> registry = new LinkedHashMap<>(readOfflineRegistry(siteDataDir));
        String cleanId = validateId(manifest.id());
        Path defaultDir = dsRoot.resolve(cleanId);
        Path targetDir;
        if (customDataDir != null) {
            Path norm = customDataDir.toAbsolutePath().normalize();
            if (norm.equals(siteDataDir) || norm.equals(dsRoot)) {
                throw new IllegalArgumentException("Datasheet dataDir cannot be the Site root or datasheets index dir");
            }
            targetDir = norm;
        } else {
            targetDir = registry.getOrDefault(cleanId, defaultDir);
        }

        boolean hadExisting = Files.exists(targetDir);
        if (hadExisting && !overwrite) {
            throw new IllegalStateException("Datasheet already exists: " + cleanId);
        }

        Path parent = targetDir.getParent() != null ? targetDir.getParent() : dsRoot;
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Path tempCopy = parent.resolve("." + cleanId + ".restore-staging-" + suffix);
        Path backupDir = parent.resolve("." + cleanId + ".restore-backup-" + suffix);
        try {
            Files.createDirectories(parent);
            FileTreeSupport.copyDirectoryRecursively(stagingDir, tempCopy);
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(manifest);
            FileTreeSupport.writeStringAtomically(tempCopy.resolve(MANIFEST_FILE), json);
            if (hadExisting) {
                FileTreeSupport.moveAtomically(targetDir, backupDir);
            }
            try {
                FileTreeSupport.moveAtomically(tempCopy, targetDir);
                FileTreeSupport.deleteDirectoryQuietly(backupDir);
            } catch (IOException moveErr) {
                if (hadExisting && Files.exists(backupDir) && !Files.exists(targetDir)) {
                    try {
                        FileTreeSupport.moveAtomically(backupDir, targetDir);
                    } catch (IOException suppressed) {
                        moveErr.addSuppressed(suppressed);
                    }
                }
                throw moveErr;
            }
        } catch (IOException e) {
            FileTreeSupport.deleteDirectoryQuietly(tempCopy);
            throw e;
        }

        if (!targetDir.equals(defaultDir)) {
            registry.put(cleanId, targetDir);
            writeOfflineRegistry(siteDataDir, registry);
        } else if (customDataDir == null && registry.remove(cleanId) != null) {
            writeOfflineRegistry(siteDataDir, registry);
        }

        if (activate) {
            FileTreeSupport.writeStringAtomically(dsRoot.resolve("default.txt"), cleanId);
        }
        return targetDir;
    }

    private static String resolveOfflineDatasheetId(Path siteDataDir, String rawId) {
        if (rawId != null && !rawId.isBlank() && !"active".equalsIgnoreCase(rawId.trim())) {
            return validateId(rawId);
        }
        String active = readOfflineActivePointer(siteDataDir);
        if (active != null && offlineDatasheetExists(siteDataDir, active)) {
            return active;
        }
        List<String> ids = discoverOfflineDatasheetIds(siteDataDir);
        if (ids.contains("default")) {
            return "default";
        }
        if (!ids.isEmpty()) {
            return ids.getFirst();
        }
        throw new IllegalArgumentException("No datasheets found in " + siteDataDir.resolve("datasheets"));
    }

    private static List<String> discoverOfflineDatasheetIds(Path siteDataDir) {
        Set<String> ids = new LinkedHashSet<>();
        Path root = siteDataDir.resolve("datasheets");
        if (Files.isDirectory(root)) {
            try (Stream<Path> stream = Files.list(root)) {
                stream.filter(Files::isDirectory)
                        .filter(dir -> Files.isRegularFile(dir.resolve(MANIFEST_FILE)))
                        .map(dir -> dir.getFileName().toString())
                        .forEach(ids::add);
            } catch (IOException ignored) {
            }
        }
        for (Map.Entry<String, Path> e : readOfflineRegistry(siteDataDir).entrySet()) {
            if (Files.isRegularFile(e.getValue().resolve(MANIFEST_FILE))) {
                ids.add(e.getKey());
            }
        }
        return ids.stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private static boolean offlineDatasheetExists(Path siteDataDir, String id) {
        Map<String, Path> reg = readOfflineRegistry(siteDataDir);
        return Files.isRegularFile(resolveOfflineDatasheetDir(siteDataDir, reg, id).resolve(MANIFEST_FILE));
    }

    private static DatasheetManifest readOfflineManifest(Path siteDataDir, String id) throws IOException {
        Map<String, Path> reg = readOfflineRegistry(siteDataDir);
        Path mf = resolveOfflineDatasheetDir(siteDataDir, reg, id).resolve(MANIFEST_FILE);
        return JsonSupport.MAPPER.readValue(mf.toFile(), DatasheetManifest.class);
    }

    private static Path resolveOfflineDatasheetDir(Path siteDataDir, Map<String, Path> registry, String id) {
        Path custom = registry.get(id);
        return custom != null ? custom : siteDataDir.resolve("datasheets").resolve(id);
    }

    private static String readOfflineActivePointer(Path siteDataDir) {
        Path dsRoot = siteDataDir.resolve("datasheets");
        for (Path ptr : List.of(dsRoot.resolve("default.txt"), dsRoot.resolve("active.txt"))) {
            if (!Files.isRegularFile(ptr)) {
                continue;
            }
            try {
                String raw = Files.readString(ptr, StandardCharsets.UTF_8).trim();
                if (!raw.isEmpty()) {
                    return raw;
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    private static Map<String, Path> readOfflineRegistry(Path siteDataDir) {
        Path regFile = siteDataDir.resolve("datasheets").resolve(REGISTRY_FILE);
        if (!Files.isRegularFile(regFile)) {
            return Map.of();
        }
        try {
            Map<String, String> raw = JsonSupport.MAPPER.readValue(regFile.toFile(), new TypeReference<>() {});
            if (raw == null || raw.isEmpty()) {
                return Map.of();
            }
            Map<String, Path> out = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : raw.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue().isBlank()) {
                    continue;
                }
                Path p = Path.of(e.getValue().trim());
                out.put(e.getKey(), p.isAbsolute() ? p.normalize() : siteDataDir.resolve(p).normalize());
            }
            return out;
        } catch (IOException ignored) {
            return Map.of();
        }
    }

    private static void writeOfflineRegistry(Path siteDataDir, Map<String, Path> registry) throws IOException {
        Path regFile = siteDataDir.resolve("datasheets").resolve(REGISTRY_FILE);
        if (registry.isEmpty()) {
            Files.deleteIfExists(regFile);
            return;
        }
        Map<String, String> serialized = new LinkedHashMap<>();
        for (Map.Entry<String, Path> e : registry.entrySet()) {
            Path abs = e.getValue().toAbsolutePath().normalize();
            String stored = abs.startsWith(siteDataDir)
                    ? siteDataDir.relativize(abs).toString().replace('\\', '/')
                    : abs.toString();
            serialized.put(e.getKey(), stored);
        }
        String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(serialized);
        FileTreeSupport.writeStringAtomically(regFile, json);
    }

    private static Path resolveCodeDirStatic(Path siteDataDir, Path dsDir, String codeDirSpec) {
        if (codeDirSpec == null || codeDirSpec.isBlank()) {
            return dsDir.resolve("code").toAbsolutePath().normalize();
        }
        Path raw = Path.of(codeDirSpec.trim());
        Path resolved = raw.isAbsolute() ? raw.normalize() : dsDir.resolve(raw).normalize();
        if (resolved.equals(siteDataDir) || resolved.equals(siteDataDir.resolve("datasheets")) || resolved.getParent() == null) {
            throw new IllegalArgumentException("Invalid custom codeDir: " + codeDirSpec);
        }
        return resolved;
    }

    // ==================== General Archive & IO Helpers ====================

    private String resolveDatasheetId(String rawId) {
        if (rawId == null || rawId.isBlank() || "active".equalsIgnoreCase(rawId.trim())) {
            return datasheetManager.getDefaultDatasheetId();
        }
        return validateId(rawId);
    }

    private String selectFallbackDatasheetId(String sourceId, String requestedFallback) {
        List<String> allIds = datasheetManager.listDatasheetIds();
        if (requestedFallback != null && !requestedFallback.isBlank()) {
            String fb = requestedFallback.trim();
            if (fb.equalsIgnoreCase(sourceId)) {
                throw new IllegalArgumentException("fallbackDatasheetId cannot equal the datasheet being deleted: " + sourceId);
            }
            if (!datasheetManager.exists(fb)) {
                throw new IllegalArgumentException("Fallback datasheet not found: " + fb);
            }
            return fb;
        }
        return allIds.stream()
                .filter(id -> !id.equalsIgnoreCase(sourceId))
                .min(String.CASE_INSENSITIVE_ORDER)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Cannot migrate with deleteSource=true because '" + sourceId
                                + "' is the only active datasheet on this Site."));
    }

    private String resolveSiteUrl(String explicitUrl, String peerSiteId, String preferredDatasheetId, String label) {
        String raw = explicitUrl;
        if ((raw == null || raw.isBlank()) && peerSiteId != null && !peerSiteId.isBlank()) {
            raw = datasheetManager.resolvePeerBaseUrl(peerSiteId.trim(), preferredDatasheetId)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown peer Site: " + peerSiteId));
        }
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Either '" + label + "' or 'peerSiteId' is required");
        }
        String cleaned = raw.trim().replaceAll("/+$", "");
        UrlPathSupport.assertSafeOutboundUrl(cleaned);
        return cleaned;
    }

    private static String normalizeTransferMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return "COPY";
        }
        String upper = rawMode.trim().toUpperCase(Locale.ROOT);
        if (!"COPY".equals(upper) && !"MIGRATE".equals(upper)) {
            throw new IllegalArgumentException("Unsupported transfer mode '" + rawMode + "' (expected COPY or MIGRATE)");
        }
        return upper;
    }

    private static void applyBearerToken(HttpRequest.Builder builder, String bearerToken) {
        if (bearerToken != null && !bearerToken.isBlank()) {
            String tok = bearerToken.trim();
            builder.header("Authorization", tok.regionMatches(true, 0, "Bearer ", 0, 7) ? tok : "Bearer " + tok);
        }
    }

    private static HttpClient newHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private static BackupManifest readBackupManifest(Path extractDir) throws IOException {
        Path file = extractDir.resolve(BACKUP_MANIFEST_FILE);
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Backup archive is missing " + BACKUP_MANIFEST_FILE);
        }
        return JsonSupport.MAPPER.readValue(file.toFile(), BackupManifest.class);
    }

    private static DatasheetManifest readDatasheetManifestFromExtracted(Path extractDir) throws IOException {
        Path file = extractDir.resolve("datasheet").resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Backup archive is missing datasheet/" + MANIFEST_FILE);
        }
        return JsonSupport.MAPPER.readValue(file.toFile(), DatasheetManifest.class);
    }

    private record ChecksumReport(int verifiedCount, List<String> mismatched, List<String> missing) {
    }

    private static ChecksumReport verifyExtractedChecksums(Path extractDir, Map<String, String> checksums) throws IOException {
        Path root = extractDir.toAbsolutePath().normalize();
        List<String> mismatched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        int verified = 0;
        for (Map.Entry<String, String> e : checksums.entrySet()) {
            Path p = root.resolve(e.getKey()).normalize();
            if (!p.startsWith(root) || !Files.isRegularFile(p)) {
                missing.add(e.getKey());
                continue;
            }
            String actual = computeFileSha256(p);
            if (!actual.equalsIgnoreCase(e.getValue())) {
                mismatched.add(e.getKey());
            } else {
                verified++;
            }
        }
        return new ChecksumReport(verified, mismatched, missing);
    }

    private static void copyDatasheetStaging(
            Path srcDatasheetDir,
            Path stagingDir,
            boolean restoreDatabases,
            boolean restoreUiState) throws IOException {
        Path srcAbs = srcDatasheetDir.toAbsolutePath().normalize();
        Path dstAbs = stagingDir.toAbsolutePath().normalize();
        Files.createDirectories(dstAbs);
        try (Stream<Path> walk = Files.walk(srcAbs)) {
            for (Path srcPath : walk.sorted().toList()) {
                if (Files.isSymbolicLink(srcPath) || srcPath.equals(srcAbs)) {
                    continue;
                }
                String relUnix = srcAbs.relativize(srcPath).toString().replace('\\', '/');
                if (!restoreDatabases && (relUnix.equals("db") || relUnix.startsWith("db/"))) {
                    continue;
                }
                if (!restoreUiState && UI_STATE_FILE.equals(relUnix)) {
                    continue;
                }
                Path destPath = dstAbs.resolve(relUnix).normalize();
                if (!destPath.startsWith(dstAbs)) {
                    throw new IOException("Blocked unsafe path in backup archive: " + relUnix);
                }
                if (Files.isDirectory(srcPath, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(destPath);
                } else if (Files.isRegularFile(srcPath, LinkOption.NOFOLLOW_LINKS)) {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent());
                    }
                    Files.copy(srcPath, destPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void copyTreeIntoZip(Path rootDir, String zipPrefix, HashingZipWriter zw) throws IOException {
        Path normRoot = rootDir.toAbsolutePath().normalize();
        try (Stream<Path> walk = Files.walk(normRoot)) {
            for (Path p : walk.sorted().toList()) {
                if (Files.isSymbolicLink(p) || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                if (shouldSkipVolatileFile(p.getFileName().toString())) {
                    continue;
                }
                String relUnix = normRoot.relativize(p).toString().replace('\\', '/');
                zw.writeFile(zipPrefix + "/" + relUnix, p);
            }
        }
    }

    private static boolean shouldExcludeCodeRelativePath(String codeRelUnix, boolean includeBuildCache) {
        String[] parts = codeRelUnix.split("/");
        for (String part : parts) {
            if (CODE_EXCLUDED_SEGMENTS.contains(part)) {
                return true;
            }
        }
        if (codeRelUnix.startsWith(".built/")) {
            return !(includeBuildCache && ".built/java-workspace.jar".equals(codeRelUnix));
        }
        return false;
    }

    private static long[] countH2TablesAndRows(
            DatasourceConfig sql,
            String dsId,
            Path h2MvDbFile,
            DatasourceCatalog activeCatalog) {
        long tables = 0L;
        long rows = 0L;
        boolean useOpen = activeCatalog != null && activeCatalog.exists(dsId);
        try (Connection conn = useOpen ? activeCatalog.getConnection(dsId) : openH2ReadOnly(sql, h2MvDbFile);
             Statement st = conn.createStatement()) {
            List<String> names = new ArrayList<>();
            try (ResultSet rs = st.executeQuery(
                    "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES "
                            + "WHERE TABLE_SCHEMA = CURRENT_SCHEMA() AND TABLE_TYPE = 'BASE TABLE'")) {
                while (rs.next()) {
                    String n = rs.getString(1);
                    if (DatasourceCatalog.isUserTable(n)) {
                        names.add(n);
                    }
                }
            }
            tables = names.size();
            for (String tbl : names) {
                String quoted = "\"" + tbl.replace("\"", "\"\"") + "\"";
                try (ResultSet crs = st.executeQuery("SELECT COUNT(*) FROM " + quoted)) {
                    if (crs.next()) {
                        rows += crs.getLong(1);
                    }
                }
            }
        } catch (SQLException ignored) {
        }
        return new long[]{tables, rows};
    }

    private static Connection openH2ReadOnly(DatasourceConfig sql, Path h2MvDbFile) throws SQLException {
        String p = h2MvDbFile.toAbsolutePath().normalize().toString();
        if (p.endsWith(".mv.db")) {
            p = p.substring(0, p.length() - ".mv.db".length());
        }
        String user = sql.username() == null || sql.username().isBlank() ? "sa" : sql.username();
        String pw = sql.password() == null ? "" : sql.password();
        return DriverManager.getConnection("jdbc:h2:file:" + p + ";ACCESS_MODE_DATA=r;AUTO_SERVER=FALSE", user, pw);
    }

    private static boolean shouldSkipVolatileFile(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        return ".ds_store".equals(lower)
                || lower.endsWith(".lock")
                || lower.endsWith(".lck")
                || lower.endsWith(".trace.db")
                || lower.endsWith("-wal")
                || lower.endsWith("-shm")
                || lower.endsWith("-journal");
    }

    private static boolean isSqliteDbFile(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mv.db") || lower.endsWith(".trace.db")) {
            return false;
        }
        return lower.endsWith(".db") || lower.endsWith(".sqlite") || lower.endsWith(".sqlite3");
    }

    private static boolean isMemorySqliteUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains(":memory:") || lower.contains("mode=memory");
    }

    public static String computeFileSha256(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16_384];
            try (InputStream in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    md.update(buf, 0, n);
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String buildBackupFileName(String datasheetId, boolean includeTimestamp) {
        String slug = ExternalDatabaseSnapshot.sanitizeSlug(datasheetId);
        if (!includeTimestamp) {
            return slug + BACKUP_EXTENSION;
        }
        return slug + "-" + TS_FMT.format(Instant.now()) + BACKUP_EXTENSION;
    }

    private static String validateId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Datasheet id must not be blank");
        }
        String trimmed = id.trim();
        if (!SAFE_ID.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid datasheet id: " + trimmed);
        }
        return trimmed;
    }

    private static final class CountingNonClosingOutputStream extends FilterOutputStream {
        long count = 0L;

        CountingNonClosingOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte @NonNull [] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }

        @Override
        public void close() {
            // Never close underlying ZipOutputStream
        }
    }

    private record HashingZipWriter(
            ZipOutputStream zos,
            Map<String, String> checksums,
            Map<String, Long> entrySizes,
            Set<String> writtenEntries) {

        void writeFile(String entryPath, Path file) throws IOException {
            writeStream(entryPath, out -> {
                try (InputStream in = Files.newInputStream(file)) {
                    in.transferTo(out);
                }
            });
        }

        void writeStream(String entryPath, ExternalDatabaseSnapshot.IOConsumer<OutputStream> writer) throws IOException {
            if (!writtenEntries.add(entryPath)) {
                return;
            }
            MessageDigest md;
            try {
                md = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 unavailable", e);
            }
            CountingNonClosingOutputStream nonClosing = new CountingNonClosingOutputStream(zos);
            zos.putNextEntry(new ZipEntry(entryPath));
            DigestOutputStream dos = new DigestOutputStream(nonClosing, md);
            writer.accept(dos);
            dos.flush();
            zos.closeEntry();
            checksums.put(entryPath, HexFormat.of().formatHex(md.digest()));
            entrySizes.put(entryPath, nonClosing.count);
        }
    }
}
