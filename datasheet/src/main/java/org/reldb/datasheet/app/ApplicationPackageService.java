package org.reldb.datasheet.app;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.server.SiteEngineServer;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.store.DatasheetManifest;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.util.FileTreeSupport;
import org.reldb.datasheet.util.UrlPathSupport;
import org.reldb.datasheet.sdk.SiteUri;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Packages Datasheet applications into portable {@code .dsapp.zip} deployment bundles
 * and self-contained standalone runnable archives (with bundled Site Engine JAR), and
 * deploys bundles locally or pushes them into remote Site Engines.
 */
@Slf4j
@RequiredArgsConstructor
public class ApplicationPackageService {

    public static final String MODE_MERGE_ACTIVE = "MERGE_ACTIVE";
    public static final String MODE_DATASHEET = "DATASHEET";

    public record BundlePackage(
            String fileName,
            byte[] zipBytes,
            ApplicationBundleManifest manifest,
            ApplicationService.ReleaseResult release) {
    }

    public record StandalonePackage(
            String fileName,
            byte[] zipBytes,
            ApplicationBundleManifest manifest,
            ApplicationService.ReleaseResult release) {
    }

    public record DeployOptions(
            String mode,
            String appIdOverride,
            String targetDatasheetId,
            boolean overwrite,
            boolean activate) {

        public String normalizedMode() {
            if (mode == null || mode.isBlank()) {
                return MODE_MERGE_ACTIVE;
            }
            String upper = mode.trim().toUpperCase(Locale.ROOT);
            if (!MODE_MERGE_ACTIVE.equals(upper) && !MODE_DATASHEET.equals(upper)) {
                throw new IllegalArgumentException(
                        "Unsupported deployment mode '" + mode + "' (expected MERGE_ACTIVE or DATASHEET)");
            }
            return upper;
        }
    }

    private final SiteConfig config;
    private final DatasheetManager datasheetManager;
    private final DatasheetRuntime runtime;
    private final ApplicationCatalog applicationCatalog;
    private final ApplicationService applicationService;
    private final FormService formService;
    @Setter
    private volatile ReportService reportService;
    @Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;

    public BundlePackage exportBundleZip(String appId, boolean redactSecrets) throws IOException {
        return exportBundleZip(appId, redactSecrets, null, null, false);
    }

    public BundlePackage exportBundleZip(
            String appId,
            boolean redactSecrets,
            String requestedBump,
            String releaseNotes,
            boolean forceBump) throws IOException {
        ApplicationDefinition previewApp = applicationService.getApplication(appId);
        boolean willRelease = applicationService.willArtifactExportMutateVersion(appId, requestedBump);
        String targetVersion = willRelease
                ? ApplicationVersionSupport.resolveNextVersion(
                        previewApp.version(),
                        previewApp.lastReleasedVersion(),
                        ApplicationVersionSupport.normalizeRequestedBump(requestedBump, previewApp.effectiveVersionBumpMode()),
                        null,
                        forceBump).targetVersion()
                : previewApp.version();
        BundlePackage bundle = exportBundleZipInternal(previewApp.withVersion(targetVersion), redactSecrets);
        Optional<ApplicationService.ReleaseResult> relOpt = applicationService.maybeAutoReleaseForArtifact(
                appId, requestedBump, releaseNotes, "bundle", null, forceBump);
        if (relOpt.isPresent()) {
            runtime.persist();
        }
        return new BundlePackage(bundle.fileName(), bundle.zipBytes(), bundle.manifest(), relOpt.orElse(null));
    }

    private BundlePackage exportBundleZipInternal(
            ApplicationDefinition app,
            boolean redactSecrets) throws IOException {
        runtime.checkpointDatasources();
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm != null) {
            cwm.ensurePrebuiltJavaArtifact();
        }
        DatasheetManifest activeManifest = runtime.persist();
        DatasheetManifest exportedManifest = redactSecrets ? activeManifest.redactedCopy() : activeManifest;
        // Always export custom codeDir portably inside datasheet/code/
        Path activeDataDir = runtime.getDataDir().toAbsolutePath().normalize();
        Path activeCodeDir = runtime.getCodeDir().toAbsolutePath().normalize();
        boolean externalCodeDir = activeManifest.codeDir() != null
                && !activeCodeDir.startsWith(activeDataDir);
        if (exportedManifest.codeDir() != null) {
            exportedManifest = exportedManifest.toBuilder().codeDir(null).build();
        }
        List<ApplicationDefinition> exportedApps = exportedManifest.applications().stream()
                .map(existing -> existing.id().equalsIgnoreCase(app.id()) ? app : existing)
                .toList();
        if (!exportedApps.equals(exportedManifest.applications())) {
            exportedManifest = exportedManifest.toBuilder().applications(exportedApps).build();
        }
        ApplicationService.ResolvedApplicationForms resolved = applicationService.resolveApplicationForms(app);

        ApplicationBundleManifest bundleManifest = new ApplicationBundleManifest(
                ApplicationBundleManifest.CURRENT_FORMAT_VERSION,
                Instant.now().toString(),
                config.siteId(),
                activeManifest.id(),
                activeManifest.name(),
                redactSecrets,
                resolved.includedFormIds(),
                resolved.allowedReportIds(),
                app);

        String bundleJson = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(bundleManifest);
        String datasheetJson = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(exportedManifest);

        ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            writeZipString(zos, "application.json", bundleJson);
            writeZipString(zos, "datasheet/manifest.json", datasheetJson);
            if (app.hasIcon()) {
                ApplicationIconSupport.ParsedIcon parsedIcon = ApplicationIconSupport.parseDataUri(app.icon());
                String ext = ApplicationIconSupport.extensionForMime(parsedIcon.mimeType());
                writeZipBytes(zos, "icon." + ext, parsedIcon.bytes());
                if (!"png".equals(ext)) {
                    Optional<byte[]> pngIcon = ApplicationIconSupport.rasterizeToPng(
                            app.icon(), ApplicationIconSupport.DEFAULT_PNG_SIZE);
                    if (pngIcon.isPresent()) {
                        writeZipBytes(zos, "icon.png", pngIcon.get());
                    }
                }
                if (!"ico".equals(ext)) {
                    Optional<byte[]> icoIcon = ApplicationIconSupport.rasterizeToIco(app.icon());
                    if (icoIcon.isPresent()) {
                        writeZipBytes(zos, "icon.ico", icoIcon.get());
                    }
                }
            }
            SplashSupport.SplashConfig splashCfg = SplashSupport.resolveForApplication(app);
            if (splashCfg.enabled()) {
                writeZipBytes(zos, "splash.png", SplashSupport.renderSplashPng(
                        splashCfg, SplashSupport.DEFAULT_WIDTH, SplashSupport.DEFAULT_HEIGHT));
                writeZipBytes(zos, "splash@2x.png", SplashSupport.renderSplashPng(
                        splashCfg, SplashSupport.RETINA_WIDTH, SplashSupport.RETINA_HEIGHT));
            }
            copyDirectoryIntoZip(activeDataDir, zos, externalCodeDir);
            if (externalCodeDir && Files.isDirectory(activeCodeDir)) {
                copyCodeDirectoryIntoZip(activeCodeDir, zos);
            }
        }

        String fileName = sanitizeSlug(app.id()) + "-" + sanitizeSlug(app.version()) + ".dsapp.zip";
        return new BundlePackage(fileName, baos.toByteArray(), bundleManifest, null);
    }

    public StandalonePackage exportStandaloneZip(String appId, boolean redactSecrets) throws IOException {
        return exportStandaloneZip(appId, redactSecrets, null, null, false);
    }

    public StandalonePackage exportStandaloneZip(
            String appId,
            boolean redactSecrets,
            String requestedBump,
            String releaseNotes,
            boolean forceBump) throws IOException {
        Path engineJar = resolveEngineJar();
        ApplicationDefinition previewApp = applicationService.getApplication(appId);
        boolean willRelease = applicationService.willArtifactExportMutateVersion(appId, requestedBump);
        String targetVersion = willRelease
                ? ApplicationVersionSupport.resolveNextVersion(
                        previewApp.version(),
                        previewApp.lastReleasedVersion(),
                        ApplicationVersionSupport.normalizeRequestedBump(requestedBump, previewApp.effectiveVersionBumpMode()),
                        null,
                        forceBump).targetVersion()
                : previewApp.version();
        ApplicationDefinition app = previewApp.withVersion(targetVersion);
        BundlePackage bundle = exportBundleZipInternal(app, redactSecrets);

        String slug = sanitizeSlug(app.id());
        String ver = sanitizeSlug(app.version());
        String rootPrefix = slug + "-" + ver + "/";
        String fileName = slug + "-" + ver + "-standalone.zip";

        String bundleJson = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(bundle.manifest());
        Path tempZip = Files.createTempFile("dsapp-standalone-", ".zip");
        byte[] standaloneBytes;
        try {
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tempZip), StandardCharsets.UTF_8)) {
                writeZipString(zos, rootPrefix + "application.json", bundleJson);
                writeZipFile(zos, rootPrefix + "lib/datasheet.jar", engineJar);
                writeZipString(zos, rootPrefix + "lib/seed-data/application.json", bundleJson);

                // Re-use the datasheet, icon, and splash entries from the generated bundle under lib/seed-data/
                // and place splash PNGs directly under lib/ for fast native JVM -splash: startup.
                try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bundle.zipBytes()), StandardCharsets.UTF_8)) {
                    ZipEntry entry;
                    while ((entry = zis.getNextEntry()) != null) {
                        String name = entry.getName();
                        if (!entry.isDirectory()
                                && (name.startsWith("datasheet/") || name.startsWith("icon.")
                                || "splash.png".equals(name) || "splash@2x.png".equals(name))) {
                            byte[] entryBytes = zis.readAllBytes();
                            writeZipBytes(zos, rootPrefix + "lib/seed-data/" + name, entryBytes);
                            if ("splash.png".equals(name) || "splash@2x.png".equals(name)) {
                                writeZipBytes(zos, rootPrefix + "lib/" + name, entryBytes);
                            }
                        }
                        zis.closeEntry();
                    }
                }

                writeZipString(zos, rootPrefix + "run.sh", buildUnixLauncher(app, false));
                writeZipString(zos, rootPrefix + "run-server.sh", buildUnixLauncher(app, true));
                writeZipString(zos, rootPrefix + "run.cmd", buildWindowsLauncher(app, false));
                writeZipString(zos, rootPrefix + "run-server.cmd", buildWindowsLauncher(app, true));
                writeZipString(zos, rootPrefix + "README.txt", buildStandaloneReadme(app, bundle.manifest()));
                byte[] notices = loadThirdPartyNotices();
                if (notices != null && notices.length > 0) {
                    writeZipBytes(zos, rootPrefix + "THIRD-PARTY-NOTICES.txt", notices);
                }
            }
            standaloneBytes = Files.readAllBytes(tempZip);
        } finally {
            Files.deleteIfExists(tempZip);
        }

        Optional<ApplicationService.ReleaseResult> relOpt = applicationService.maybeAutoReleaseForArtifact(
                appId, requestedBump, releaseNotes, "standalone", null, forceBump);
        if (relOpt.isPresent()) {
            runtime.persist();
        }
        return new StandalonePackage(fileName, standaloneBytes, bundle.manifest(), relOpt.orElse(null));
    }

    public Map<String, Object> deployBundle(byte[] zipBytes, DeployOptions rawOptions) throws IOException {
        if (zipBytes == null || zipBytes.length == 0) {
            throw new IllegalArgumentException("Deployment bundle payload must not be empty");
        }
        Path tempZip = Files.createTempFile("dsapp-upload-", ".zip");
        try {
            Files.write(tempZip, zipBytes);
            return deployBundleFile(tempZip, rawOptions);
        } finally {
            Files.deleteIfExists(tempZip);
        }
    }

    public Map<String, Object> deployBundleFile(Path bundlePath, DeployOptions rawOptions) throws IOException {
        if (bundlePath == null || !Files.exists(bundlePath)) {
            throw new IllegalArgumentException("Application bundle does not exist: " + bundlePath);
        }
        DeployOptions options = rawOptions != null
                ? rawOptions
                : new DeployOptions(MODE_MERGE_ACTIVE, null, null, false, false);

        if (Files.isDirectory(bundlePath)) {
            return deployFromExtractedDirectory(bundlePath, options);
        }

        Path extractDir = Files.createTempDirectory("dsapp-deploy-");
        try {
            FileTreeSupport.unzipSafely(bundlePath, extractDir);
            return deployFromExtractedDirectory(extractDir, options);
        } finally {
            FileTreeSupport.deleteDirectoryQuietly(extractDir);
        }
    }

    public Map<String, Object> deployInline(
            ApplicationDefinition rawApp,
            List<FormDefinition> forms,
            List<ReportDefinition> reports,
            DeployOptions rawOptions) {
        if (rawApp == null) {
            throw new IllegalArgumentException("Application definition must not be null");
        }
        DeployOptions options = rawOptions != null
                ? rawOptions
                : new DeployOptions(MODE_MERGE_ACTIVE, null, null, false, false);
        ApplicationDefinition app = (options.appIdOverride() != null && !options.appIdOverride().isBlank())
                ? rawApp.withId(options.appIdOverride().trim())
                : rawApp;

        if (applicationCatalog.contains(app.id()) && !options.overwrite()) {
            throw new IllegalStateException("Application already exists: " + app.id());
        }
        String mode = options.normalizedMode();
        if (MODE_DATASHEET.equals(mode)) {
            DatasheetManifest base = runtime.getManifest();
            List<FormDefinition> mergedForms = new java.util.ArrayList<>(base.forms());
            if (forms != null) {
                for (FormDefinition f : forms) {
                    mergedForms.removeIf(e -> e.id().equalsIgnoreCase(f.id()));
                    mergedForms.add(f);
                }
            }
            List<ReportDefinition> mergedReports = new java.util.ArrayList<>(base.reports());
            if (reports != null) {
                for (ReportDefinition r : reports) {
                    mergedReports.removeIf(e -> e.id().equalsIgnoreCase(r.id()));
                    mergedReports.add(r);
                }
            }
            List<ApplicationDefinition> mergedApps = new java.util.ArrayList<>(base.applications());
            mergedApps.removeIf(e -> e.id().equalsIgnoreCase(app.id()));
            mergedApps.add(app);
            DatasheetManifest staged = base.toBuilder()
                    .forms(mergedForms)
                    .reports(mergedReports)
                    .applications(mergedApps)
                    .build();
            String targetDsId = (options.targetDatasheetId() != null && !options.targetDatasheetId().isBlank())
                    ? options.targetDatasheetId().trim()
                    : sanitizeSlug("app-" + app.id());
            Path tempDir = null;
            try {
                tempDir = Files.createTempDirectory("dsapp-inline-");
                FileTreeSupport.copyDirectoryRecursively(runtime.getDataDir(), tempDir);
                Files.writeString(
                        tempDir.resolve("manifest.json"),
                        JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(staged),
                        StandardCharsets.UTF_8);
                DatasheetManifest installed = datasheetManager.installDatasheetFromDirectory(
                        tempDir, targetDsId, app, options.overwrite(), options.activate());
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "deployed");
                out.put("mode", MODE_DATASHEET);
                out.put("datasheetId", installed.id());
                out.put("activated", options.activate());
                out.put("application", app);
                out.put("launchPath", buildAppLaunchPath(installed.id(), app.id()));
                out.put("uri", SiteUri.forApp(config.siteId(), installed.id(), app.id()).toString());
                return out;
            } catch (IOException e) {
                throw new IllegalStateException("Failed staging inline application datasheet: " + e.getMessage(), e);
            } finally {
                FileTreeSupport.deleteDirectoryQuietly(tempDir);
            }
        }
        // Snapshot existing definitions so partial failures leave catalog unchanged
        List<FormDefinition> prevForms = List.copyOf(formService.listForms());
        List<ReportDefinition> prevReports = reportService != null ? List.copyOf(reportService.listReports()) : List.of();
        ApplicationDefinition saved;
        try {
            if (forms != null && !forms.isEmpty()) {
                formService.saveForms(forms);
            }
            if (reports != null && !reports.isEmpty() && reportService != null) {
                reportService.saveReports(reports);
            }
            saved = applicationService.saveApplication(app);
        } catch (RuntimeException e) {
            for (FormDefinition f : prevForms) {
                formService.saveForm(f);
            }
            if (reportService != null) {
                for (ReportDefinition r : prevReports) {
                    reportService.saveReport(r);
                }
            }
            throw e;
        }
        DatasheetManifest active = runtime.persist();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "deployed");
        out.put("mode", MODE_MERGE_ACTIVE);
        out.put("datasheetId", active.id());
        out.put("application", saved);
        out.put("launchPath", buildAppLaunchPath(active.id(), saved.id()));
        out.put("uri", SiteUri.forApp(config.siteId(), active.id(), saved.id()).toString());
        return out;
    }

    public Map<String, Object> deployToRemoteSite(
            String appId,
            String targetSiteUrl,
            String bearerToken,
            DeployOptions rawOptions,
            boolean redactSecrets,
            String requestedBump,
            String releaseNotes,
            boolean forceBump) throws IOException, InterruptedException {
        if (targetSiteUrl == null || targetSiteUrl.isBlank()) {
            throw new IllegalArgumentException("targetSiteUrl must not be blank");
        }
        DeployOptions options = rawOptions != null
                ? rawOptions
                : new DeployOptions(MODE_MERGE_ACTIVE, null, null, false, true);
        String normalizedTarget = targetSiteUrl.trim();
        String base = normalizedTarget.replaceAll("/+$", "");
        URI targetUri = UrlPathSupport.assertSafeOutboundUrl(base);
        ApplicationDefinition previewApp = applicationService.getApplication(appId);
        boolean willRelease = applicationService.willArtifactExportMutateVersion(appId, requestedBump);
        String targetVersion = willRelease
                ? ApplicationVersionSupport.resolveNextVersion(
                        previewApp.version(),
                        previewApp.lastReleasedVersion(),
                        ApplicationVersionSupport.normalizeRequestedBump(requestedBump, previewApp.effectiveVersionBumpMode()),
                        null,
                        forceBump).targetVersion()
                : previewApp.version();
        ApplicationDefinition app = previewApp.withVersion(targetVersion);
        BundlePackage bundle = exportBundleZipInternal(app, redactSecrets);

        String normalizedMode = options.normalizedMode();
        String targetPrefix = "";
        if (MODE_MERGE_ACTIVE.equals(normalizedMode)
                && options.targetDatasheetId() != null
                && !options.targetDatasheetId().isBlank()) {
            targetPrefix = "/datasheets/" + UrlPathSupport.encodePathSegment(options.targetDatasheetId().trim());
        }
        StringBuilder url = new StringBuilder(targetUri.toString().replaceAll("/+$", ""))
                .append(targetPrefix)
                .append("/api/v1/applications/deploy?mode=")
                .append(encodeParam(normalizedMode))
                .append("&overwrite=").append(options.overwrite())
                .append("&activate=").append(options.activate());
        if (options.appIdOverride() != null && !options.appIdOverride().isBlank()) {
            url.append("&appId=").append(encodeParam(options.appIdOverride().trim()));
        }
        if (options.targetDatasheetId() != null && !options.targetDatasheetId().isBlank()) {
            url.append("&targetDatasheetId=").append(encodeParam(options.targetDatasheetId().trim()));
        }

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(UrlPathSupport.assertSafeOutboundUrl(url.toString()))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/zip")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bundle.zipBytes()));
        if (bearerToken != null && !bearerToken.isBlank()) {
            String tok = bearerToken.trim();
            reqBuilder.header("Authorization", tok.regionMatches(true, 0, "Bearer ", 0, 7) ? tok : "Bearer " + tok);
        }

        try (HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            HttpResponse<String> resp = http.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException(
                        "Remote Site deployment failed with HTTP " + resp.statusCode() + ": " + resp.body());
            }
            Optional<ApplicationService.ReleaseResult> relOpt = applicationService.maybeAutoReleaseForArtifact(
                    appId, requestedBump, releaseNotes, "deploy_remote", base, forceBump);
            if (relOpt.isPresent()) {
                runtime.persist();
            }
            Map<String, Object> parsed = JsonSupport.MAPPER.readValue(resp.body(), new TypeReference<>() {});
            Map<String, Object> out = new LinkedHashMap<>(parsed);
            out.put("targetSiteUrl", base);
            out.put("bundleFileName", bundle.fileName());
            out.put("version", app.version());
            out.put("versionBumped", relOpt.map(ApplicationService.ReleaseResult::versionBumped).orElse(false));
            relOpt.ifPresent(r -> out.put("release", r.release()));
            return out;
        }
    }

    private Map<String, Object> deployFromExtractedDirectory(Path extractDir, DeployOptions options) throws IOException {
        Path bundleRoot = locateBundleRoot(extractDir);
        Path appJsonPath = bundleRoot.resolve("application.json");
        if (!Files.isRegularFile(appJsonPath)) {
            throw new IllegalArgumentException("Bundle is missing application.json");
        }

        ApplicationDefinition app = readApplicationFromManifestFile(appJsonPath);
        if (options.appIdOverride() != null && !options.appIdOverride().isBlank()) {
            app = app.withId(options.appIdOverride().trim());
        }

        Path datasheetDir = bundleRoot.resolve("datasheet");
        Path manifestFile = datasheetDir.resolve("manifest.json");
        DatasheetManifest incomingManifest = Files.isRegularFile(manifestFile)
                ? JsonSupport.MAPPER.readValue(manifestFile.toFile(), DatasheetManifest.class)
                : null;

        String mode = options.normalizedMode();
        if (MODE_DATASHEET.equals(mode)) {
            if (!Files.isDirectory(datasheetDir) || incomingManifest == null) {
                throw new IllegalArgumentException(
                        "DATASHEET deployment mode requires datasheet/manifest.json inside the bundle");
            }
            String targetDsId = (options.targetDatasheetId() != null && !options.targetDatasheetId().isBlank())
                    ? options.targetDatasheetId().trim()
                    : sanitizeSlug("app-" + app.id());
            DatasheetManifest installed = datasheetManager.installDatasheetFromDirectory(
                    datasheetDir, targetDsId, app, options.overwrite(), options.activate());
            log.info("Deployed application '{}' as isolated datasheet '{}' (activate={})",
                    app.id(), installed.id(), options.activate());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "deployed");
            out.put("mode", MODE_DATASHEET);
            out.put("datasheetId", installed.id());
            out.put("activated", options.activate());
            out.put("application", app);
            out.put("launchPath", buildAppLaunchPath(installed.id(), app.id()));
            out.put("uri", SiteUri.forApp(config.siteId(), installed.id(), app.id()).toString());
            return out;
        }

        DatasheetRuntime targetRt = (options.targetDatasheetId() != null && !options.targetDatasheetId().isBlank())
                ? datasheetManager.getOrLoadRuntime(options.targetDatasheetId().trim())
                : runtime;
        DatasheetManifest merged = targetRt.mergeDatasheetDirectory(
                Files.isDirectory(datasheetDir) ? datasheetDir : null,
                incomingManifest,
                options.overwrite(),
                app);
        ApplicationDefinition saved = targetRt.getApplicationService().getApplication(app.id());
        log.info("Deployed application '{}' into datasheet '{}'", saved.id(), merged.id());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "deployed");
        out.put("mode", MODE_MERGE_ACTIVE);
        out.put("datasheetId", merged.id());
        out.put("application", saved);
        out.put("launchPath", buildAppLaunchPath(merged.id(), saved.id()));
        out.put("uri", SiteUri.forApp(config.siteId(), merged.id(), saved.id()).toString());
        return out;
    }

    public static ApplicationDefinition readApplicationFromManifestFile(Path appJsonPath) throws IOException {
        var tree = JsonSupport.MAPPER.readTree(appJsonPath.toFile());
        if (tree.has("application") && tree.get("application").isObject()) {
            ApplicationBundleManifest bundle = JsonSupport.MAPPER.treeToValue(tree, ApplicationBundleManifest.class);
            return bundle.application();
        }
        return JsonSupport.MAPPER.treeToValue(tree, ApplicationDefinition.class);
    }

    /**
     * Resolves the shaded Site Engine JAR for bundling inside standalone application packages.
     */
    public Path resolveEngineJar() {
        String explicit = System.getProperty("datasheet.engine.jar");
        if (explicit == null || explicit.isBlank()) {
            explicit = System.getenv("DATASHEET_ENGINE_JAR");
        }
        if (explicit != null && !explicit.isBlank()) {
            Path p = Path.of(explicit.trim()).toAbsolutePath().normalize();
            if (Files.isRegularFile(p)) {
                return p;
            }
        }

        Path codeSourcePath = resolveCodeSourcePath();
        if (codeSourcePath != null && Files.isRegularFile(codeSourcePath)
                && codeSourcePath.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
            return codeSourcePath;
        }

        Optional<Path> found = searchForShadedJar(
                codeSourcePath != null ? codeSourcePath.getParent() : null,
                Path.of("datasheet", "target"),
                Path.of("target"),
                Path.of("..", "datasheet", "target"));
        if (found.isPresent()) {
            return found.get();
        }

        throw new IllegalStateException(
                "Shaded Site Engine JAR (datasheet-*-all.jar) not found. "
                        + "Build it with 'mvn clean install -DskipTests' or set DATASHEET_ENGINE_JAR.");
    }

    private static Path resolveCodeSourcePath() {
        try {
            var cs = SiteEngineServer.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                return Path.of(cs.getLocation().toURI()).toAbsolutePath().normalize();
            }
        } catch (URISyntaxException | SecurityException ignored) {
        }
        return null;
    }

    private static Optional<Path> searchForShadedJar(Path... candidateDirs) {
        for (Path dir : candidateDirs) {
            if (dir == null) {
                continue;
            }
            Path absDir = dir.toAbsolutePath().normalize();
            if (!Files.isDirectory(absDir)) {
                continue;
            }
            try (Stream<Path> stream = Files.list(absDir)) {
                Optional<Path> match = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> {
                            String name = p.getFileName().toString();
                            return name.startsWith("datasheet-")
                                    && name.endsWith("-all.jar")
                                    && !name.startsWith("datasheet-worker-")
                                    && !name.startsWith("datasheet-sdk-");
                        })
                        .sorted()
                        .findFirst();
                if (match.isPresent()) {
                    return match;
                }
            } catch (IOException ignored) {
            }
        }
        return Optional.empty();
    }

    private static Path locateBundleRoot(Path extractDir) throws IOException {
        if (Files.isRegularFile(extractDir.resolve("application.json"))) {
            return extractDir;
        }
        Path seedCandidate = extractDir.resolve("lib").resolve("seed-data");
        if (Files.isRegularFile(seedCandidate.resolve("application.json"))) {
            return seedCandidate;
        }
        try (Stream<Path> children = Files.list(extractDir)) {
            List<Path> dirs = children.filter(Files::isDirectory).toList();
            if (dirs.size() == 1) {
                Path only = dirs.getFirst();
                if (Files.isRegularFile(only.resolve("application.json"))) {
                    return only;
                }
                Path nestedSeed = only.resolve("lib").resolve("seed-data");
                if (Files.isRegularFile(nestedSeed.resolve("application.json"))) {
                    return nestedSeed;
                }
            }
        }
        return extractDir;
    }

    private static final java.util.Set<String> CODE_EXCLUDED_SEGMENTS = java.util.Set.of(
            ".sdk", "target", "build", "node_modules", "__pycache__", ".venv", "venv",
            ".idea", ".eclipse", ".settings");

    private static boolean shouldExcludeCodeRelativePath(String codeRelUnix) {
        String[] parts = codeRelUnix.split("/");
        for (String part : parts) {
            if (CODE_EXCLUDED_SEGMENTS.contains(part) || ".DS_Store".equals(part)) {
                return true;
            }
        }
        // Keep canonical .built/java-workspace.jar for fast standalone startup; skip transient revision jars/classes
        if (codeRelUnix.startsWith(".built/")) {
            return !".built/java-workspace.jar".equals(codeRelUnix);
        }
        return false;
    }

    private static void copyCodeDirectoryIntoZip(Path codeRoot, ZipOutputStream zos) throws IOException {
        try (Stream<Path> walk = Files.walk(codeRoot)) {
            for (Path p : walk.sorted().toList()) {
                if (Files.isSymbolicLink(p) || Files.isDirectory(p) || !Files.isRegularFile(p)) {
                    continue;
                }
                String relUnix = codeRoot.relativize(p).toString().replace('\\', '/');
                String fileName = p.getFileName().toString();
                if (shouldExcludeCodeRelativePath(relUnix)
                        || fileName.endsWith(".lock")
                        || fileName.endsWith(".lck")) {
                    continue;
                }
                writeZipFile(zos, "datasheet/code/" + relUnix, p);
            }
        }
    }

    private static void copyDirectoryIntoZip(Path rootDir, ZipOutputStream zos, boolean skipEmbeddedCodeDir) throws IOException {
        if (!Files.isDirectory(rootDir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(rootDir)) {
            for (Path p : walk.sorted().toList()) {
                if (Files.isSymbolicLink(p) || Files.isDirectory(p) || !Files.isRegularFile(p)) {
                    continue;
                }
                Path relPath = rootDir.relativize(p);
                String relUnix = relPath.toString().replace('\\', '/');
                String fileName = p.getFileName().toString();
                if ("manifest.json".equals(relUnix)
                        || "ui-state.json".equals(relUnix)
                        || ".DS_Store".equals(fileName)
                        || fileName.endsWith(".lock")
                        || fileName.endsWith(".lck")) {
                    continue;
                }
                if (relUnix.startsWith("code/")) {
                    if (skipEmbeddedCodeDir) {
                        continue;
                    }
                    String codeRel = relUnix.substring("code/".length());
                    if (shouldExcludeCodeRelativePath(codeRel)) {
                        continue;
                    }
                }
                writeZipFile(zos, "datasheet/" + relUnix, p);
            }
        }
    }

    private static void writeZipString(ZipOutputStream zos, String entryName, String content) throws IOException {
        writeZipBytes(zos, entryName, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeZipBytes(ZipOutputStream zos, String entryName, byte[] content) throws IOException {
        zos.putNextEntry(new ZipEntry(entryName));
        zos.write(content);
        zos.closeEntry();
    }

    private static void writeZipFile(ZipOutputStream zos, String entryName, Path file) throws IOException {
        zos.putNextEntry(new ZipEntry(entryName));
        try (InputStream in = Files.newInputStream(file)) {
            in.transferTo(zos);
        }
        zos.closeEntry();
    }

    private String buildAppLaunchPath(String datasheetId, String appId) {
        return "/datasheets/" + UrlPathSupport.encodePathSegment(datasheetId)
                + "/apps/" + UrlPathSupport.encodePathSegment(appId);
    }

    private String buildUnixLauncher(ApplicationDefinition app, boolean serverMode) {
        String safeName = sanitizeShellDisplay(app.name());
        String safeAppId = sanitizeShellToken(app.id());
        String safeDsId = sanitizeShellToken(runtime.getId());
        if (serverMode) {
            return """
                    #!/bin/sh
                    DIR="$(cd "$(dirname "$0")" && pwd)"
                    cd "$DIR" || exit 1
                    exec java --enable-native-access=ALL-UNNAMED -Dio.netty.noUnsafe=true -Dvertx.disableDnsResolver=true \\
                      -Ddatasheet.packaged=true -Ddatasheet.app.name="%s" \\
                      -Ddatasheet.seed.dir="$DIR/lib/seed-data" -Ddatasheet.bootstrap.demo=false \\
                      -Ddatasheet.standalone.app="%s" -Ddatasheet.standalone.datasheet="%s" \\
                      -jar "$DIR/lib/datasheet.jar" --app "%s" --datasheet "%s" --noopen --daemon "$@"
                    """.formatted(safeName, safeAppId, safeDsId, safeAppId, safeDsId);
        }
        return """
                #!/bin/sh
                DIR="$(cd "$(dirname "$0")" && pwd)"
                cd "$DIR" || exit 1
                SUPPRESS_SPLASH=false
                case "$(printf '%%s' "${DATASHEET_OPEN_BROWSER:-}" | tr '[:upper:]' '[:lower:]')" in
                  false) SUPPRESS_SPLASH=true ;;
                esac
                case "$(printf '%%s' "${DATASHEET_MCP_STDIO:-}" | tr '[:upper:]' '[:lower:]')" in
                  true) SUPPRESS_SPLASH=true ;;
                esac
                case "$(printf '%%s' "${DATASHEET_SPLASH:-}" | tr '[:upper:]' '[:lower:]')" in
                  false) SUPPRESS_SPLASH=true ;;
                esac
                for arg in "$@"; do
                  case "$(printf '%%s' "$arg" | tr '[:upper:]' '[:lower:]')" in
                    --noopen|--no-open|--no-splash|--nosplash|--mcp-stdio|--version|-v|--help|-h|-?) SUPPRESS_SPLASH=true ;;
                  esac
                done
                if [ "$SUPPRESS_SPLASH" = "false" ] && [ -f "$DIR/lib/splash.png" ]; then
                  exec java -splash:"$DIR/lib/splash.png" --enable-native-access=ALL-UNNAMED -Dio.netty.noUnsafe=true -Dvertx.disableDnsResolver=true \\
                    -Ddatasheet.packaged=true -Ddatasheet.app.name="%s" \\
                    -Ddatasheet.seed.dir="$DIR/lib/seed-data" -Ddatasheet.bootstrap.demo=false \\
                    -Ddatasheet.standalone.app="%s" -Ddatasheet.standalone.datasheet="%s" \\
                    -jar "$DIR/lib/datasheet.jar" --app "%s" --datasheet "%s" "$@"
                fi
                exec java --enable-native-access=ALL-UNNAMED -Dio.netty.noUnsafe=true -Dvertx.disableDnsResolver=true \\
                  -Ddatasheet.packaged=true -Ddatasheet.app.name="%s" \\
                  -Ddatasheet.seed.dir="$DIR/lib/seed-data" -Ddatasheet.bootstrap.demo=false \\
                  -Ddatasheet.standalone.app="%s" -Ddatasheet.standalone.datasheet="%s" \\
                  -jar "$DIR/lib/datasheet.jar" --app "%s" --datasheet "%s" "$@"
                """.formatted(safeName, safeAppId, safeDsId, safeAppId, safeDsId, safeName, safeAppId, safeDsId, safeAppId, safeDsId);
    }

    private String buildWindowsLauncher(ApplicationDefinition app, boolean serverMode) {
        String safeName = sanitizeBatchToken(app.name());
        String safeAppId = sanitizeShellToken(app.id());
        String safeDsId = sanitizeShellToken(runtime.getId());
        if (serverMode) {
            return String.join("\r\n",
                    "@echo off",
                    "setlocal",
                    "cd /d \"%~dp0\"",
                    "java --enable-native-access=ALL-UNNAMED -Dio.netty.noUnsafe=true -Dvertx.disableDnsResolver=true "
                            + "-Ddatasheet.packaged=true -Ddatasheet.app.name=\"" + safeName + "\" "
                            + "-Ddatasheet.seed.dir=\"%~dp0lib\\seed-data\" -Ddatasheet.bootstrap.demo=false "
                            + "-Ddatasheet.standalone.app=\"" + safeAppId + "\" "
                            + "-Ddatasheet.standalone.datasheet=\"" + safeDsId + "\" "
                            + "-jar \"%~dp0lib\\datasheet.jar\" --app \"" + safeAppId + "\" --datasheet \"" + safeDsId + "\" --noopen --daemon %*",
                    "endlocal",
                    "");
        }
        return String.join("\r\n",
                "@echo off",
                "setlocal",
                "cd /d \"%~dp0\"",
                "set \"SPLASH_OPT=\"",
                "if exist \"%~dp0lib\\splash.png\" set \"SPLASH_OPT=-splash:lib\\splash.png\"",
                "if /i \"%DATASHEET_OPEN_BROWSER%\"==\"false\" set \"SPLASH_OPT=\"",
                "if /i \"%DATASHEET_MCP_STDIO%\"==\"true\" set \"SPLASH_OPT=\"",
                "if /i \"%DATASHEET_SPLASH%\"==\"false\" set \"SPLASH_OPT=\"",
                "for %%A in (%*) do (",
                "  if /i \"%%~A\"==\"--noopen\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"--no-open\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"--no-splash\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"--nosplash\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"--mcp-stdio\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"--version\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"-V\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"--help\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"-h\" set \"SPLASH_OPT=\"",
                "  if /i \"%%~A\"==\"-?\" set \"SPLASH_OPT=\"",
                ")",
                "java %SPLASH_OPT% --enable-native-access=ALL-UNNAMED -Dio.netty.noUnsafe=true -Dvertx.disableDnsResolver=true "
                        + "-Ddatasheet.packaged=true -Ddatasheet.app.name=\"" + safeName + "\" "
                        + "-Ddatasheet.seed.dir=\"%~dp0lib\\seed-data\" -Ddatasheet.bootstrap.demo=false "
                        + "-Ddatasheet.standalone.app=\"" + safeAppId + "\" "
                        + "-Ddatasheet.standalone.datasheet=\"" + safeDsId + "\" "
                        + "-jar \"%~dp0lib\\datasheet.jar\" --app \"" + safeAppId + "\" --datasheet \"" + safeDsId + "\" %*",
                "endlocal",
                "");
    }

    private static String buildStandaloneReadme(ApplicationDefinition app, ApplicationBundleManifest manifest) {
        String bundledReports = manifest.includedReportIds().isEmpty()
                ? "(none)"
                : String.join(", ", manifest.includedReportIds());
        return """
                %s (%s) — Standalone Datasheet Application
                ======================================================================
                Application ID: %s
                Version:        %s
                Home Form:      %s
                Bundled Forms:  %s
                Bundled Reports:%s

                This package contains a self-contained Datasheet Site Engine and seeded
                application data running in standalone application mode (forms and
                summary reports with zero workbench/design edit functionality).

                Launch Interactive Desktop/Browser Mode:
                  macOS / Linux:  sh ./run.sh
                  Windows:        run.cmd

                Launch Headless Server Mode:
                  macOS / Linux:  sh ./run-server.sh --port 8080
                  Windows:        run-server.cmd --port 8080

                Installable Browser SPA (PWA):
                  Open the application URL in a modern browser to install it as a
                  standalone desktop/mobile web app via /manifest.webmanifest and /sw.js
                  (requires HTTPS or localhost).

                Requires Java 25 or newer on PATH.

                Licensing:
                  The bundled Datasheet Site Engine (lib/datasheet.jar) is licensed
                  under the Apache License, Version 2.0. Third-party notices are
                  provided in THIRD-PARTY-NOTICES.txt, and full license texts are
                  included under META-INF/LICENSE* inside lib/datasheet.jar.
                  Your application data and code under lib/seed-data/ remain under
                  your own license.
                """.formatted(
                app.name(),
                app.id(),
                app.id(),
                app.version(),
                app.homeFormId(),
                String.join(", ", manifest.includedFormIds()),
                " " + bundledReports);
    }

    private static byte[] loadThirdPartyNotices() {
        try (InputStream in = ApplicationPackageService.class.getResourceAsStream("/META-INF/THIRD-PARTY-NOTICES.txt")) {
            if (in != null) {
                return in.readAllBytes();
            }
        } catch (IOException ignored) {
            // Fall through to filesystem lookup for dev/source runs
        }
        for (Path candidate : new Path[]{
                Path.of("THIRD-PARTY-NOTICES.txt"),
                Path.of("..", "THIRD-PARTY-NOTICES.txt")}) {
            if (Files.isRegularFile(candidate)) {
                try {
                    return Files.readAllBytes(candidate);
                } catch (IOException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static String sanitizeSlug(String raw) {
        String cleaned = raw == null ? "" : raw.trim().replaceAll("[^A-Za-z0-9._-]+", "-");
        return cleaned.isEmpty() ? "datasheet-app" : cleaned;
    }

    private static String sanitizeShellDisplay(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Datasheet App";
        }
        return raw.trim().replaceAll("[\"`$\\\\\\r\\n]", "");
    }

    private static String sanitizeBatchToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Datasheet App";
        }
        return raw.trim().replaceAll("[\"%!^&|<>\\r\\n]", "");
    }

    private static String sanitizeShellToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return "app";
        }
        return raw.trim().replaceAll("[^A-Za-z0-9._-]", "-");
    }

    private static String encodeParam(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
