package org.reldb.datasheet.cell.engine.mcp.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationBundleManifest;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.app.ApplicationIconSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationPackageService;
import org.reldb.datasheet.cell.engine.app.ApplicationService;
import org.reldb.datasheet.cell.engine.app.ApplicationVersionSupport;
import org.reldb.datasheet.cell.engine.form.FormDefinition;
import org.reldb.datasheet.cell.engine.mcp.McpArgs;
import org.reldb.datasheet.cell.engine.mcp.McpServerContext;
import org.reldb.datasheet.cell.engine.mcp.McpToolModule;
import org.reldb.datasheet.cell.engine.mcp.McpToolRegistry.ToolSpec;
import org.reldb.datasheet.cell.engine.report.EvaluatedReport;
import org.reldb.datasheet.cell.engine.report.ReportDefinition;
import org.reldb.datasheet.cell.engine.report.ReportExportService;
import org.reldb.datasheet.cell.engine.report.ReportOutputFormat;
import org.reldb.datasheet.cell.sdk.CellUri;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.enumProp;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.objectArrayProp;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.prop;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.schema;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.stringArrayProp;
import static org.reldb.datasheet.cell.engine.mcp.JsonSchemaBuilder.writeHints;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.optText;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.readStringMap;
import static org.reldb.datasheet.cell.engine.mcp.McpArgs.requireText;

/**
 * MCP tools for managing, packaging, deploying Applications and executing/exporting Summary Reports.
 */
@RequiredArgsConstructor
public class ApplicationAndReportTools implements McpToolModule {

    private static final long MAX_ICON_FILE_BYTES = 5L * 1024L * 1024L;
    private static final Set<String> UPDATE_IGNORED_KEYS = Set.of("action", "newId", "definition", "overwrite");

    private final McpServerContext ctx;

    @Override
    public void register(Consumer<ToolSpec> registrar) {
        registrar.accept(new ToolSpec(
                "manage_application",
                "Manage Applications",
                "List, get, create, update, duplicate, rename, delete, release (with smart SemVer auto-increment & release history), manage application icons (upload or auto-generate), package (.dsapp.zip or standalone ZIP with bundled Cell Engine), or deploy standalone/form-and-report applications.",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Application operation to perform", List.of(
                                "list", "get", "create", "update", "rename", "duplicate", "delete",
                                "release", "list_releases",
                                "set_icon", "generate_icon", "clear_icon",
                                "export_bundle", "export_standalone", "deploy", "deploy_remote"))),
                        Map.entry("id", prop("string", "Application ID")),
                        Map.entry("newId", prop("string", "New application ID (for rename or duplicate)")),
                        Map.entry("name", prop("string", "Application display name")),
                        Map.entry("description", prop("string", "Application description")),
                        Map.entry("version", prop("string", "Application version (default 1.0.0; also used as explicit override for release)")),
                        Map.entry("versionBumpMode", enumProp("Automatic version bump policy on export/deploy (default manual)",
                                List.of("manual", "patch", "minor", "major"))),
                        Map.entry("bump", enumProp("Per-operation version bump override for release, export_bundle, export_standalone, or deploy_remote",
                                List.of("auto", "none", "patch", "minor", "major"))),
                        Map.entry("forceBump", prop("boolean", "Force version increment even when current version differs from lastReleasedVersion")),
                        Map.entry("notes", prop("string", "Release notes recorded on release/export")),
                        Map.entry("channel", prop("string", "Optional release channel label (default release)")),
                        Map.entry("target", prop("string", "Optional release target identifier")),
                        Map.entry("homeFormId", prop("string", "Required initial home form ID")),
                        Map.entry("formIds", stringArrayProp("Ordered list of navigable form IDs")),
                        Map.entry("reportIds", stringArrayProp("Ordered list of navigable summary report IDs")),
                        Map.entry("showNavigation", prop("boolean", "Show form/report navigation bar in player (default true)")),
                        Map.entry("readOnly", prop("boolean", "Disable data mutations across the application (default false)")),
                        Map.entry("properties", prop("object", "Custom application metadata properties")),
                        Map.entry("icon", prop("string", "Application icon as a base64 data:<mime>;base64,... URI (SVG, PNG, JPEG, WebP, GIF, ICO)")),
                        Map.entry("dataBase64", prop("string", "Base64-encoded icon image payload for set_icon")),
                        Map.entry("mimeType", prop("string", "Optional MIME type for set_icon (image/png, image/svg+xml, image/jpeg, image/webp, image/gif, image/x-icon)")),
                        Map.entry("filePath", prop("string", "Optional image file path inside the active Datasheet directory for set_icon")),
                        Map.entry("style", enumProp("Icon generator style for generate_icon",
                                List.of("auto", "monogram", "glyph", "geometric", "badge"))),
                        Map.entry("shape", enumProp("Icon generator shape for generate_icon",
                                List.of("rounded", "circle", "square"))),
                        Map.entry("symbol", enumProp("Icon generator vector motif for generate_icon",
                                List.of("auto", "grid", "boxes", "chart", "clipboard", "calculator", "users", "gauge", "calendar", "shield", "rocket", "database", "layers"))),
                        Map.entry("initials", prop("string", "Optional 1-3 character monogram override for generate_icon")),
                        Map.entry("primaryColor", prop("string", "Optional #RRGGBB gradient start color for generate_icon")),
                        Map.entry("secondaryColor", prop("string", "Optional #RRGGBB gradient end color for generate_icon")),
                        Map.entry("seed", prop("string", "Optional seed string to vary generated palette/motif")),
                        Map.entry("apply", prop("boolean", "Persist generated icon on the application (default true for generate_icon)")),
                        Map.entry("definition", prop("object", "Full or partial ApplicationDefinition JSON object (for create/update)")),
                        Map.entry("overwrite", prop("boolean", "Overwrite existing application/datasheet items")),
                        Map.entry("redactSecrets", prop("boolean", "Redact datasource secrets in exported archives (default true)")),
                        Map.entry("outputPath", prop("string", "Optional file path inside <activeDatasheetDir>/exports/ to write exported ZIP archive")),
                        Map.entry("includeBase64", prop("boolean", "Include base64-encoded ZIP payload in export response (default false)")),
                        Map.entry("bundlePath", prop("string", "Path inside the active Datasheet directory to a .dsapp.zip bundle or extracted directory to deploy")),
                        Map.entry("bundleBase64", prop("string", "Base64-encoded .dsapp.zip archive to deploy")),
                        Map.entry("application", prop("object", "Inline ApplicationDefinition object for deploy")),
                        Map.entry("forms", objectArrayProp("Optional inline FormDefinition objects to install with inline application")),
                        Map.entry("reports", objectArrayProp("Optional inline ReportDefinition objects to install with inline application")),
                        Map.entry("mode", enumProp("Deployment mode (MERGE_ACTIVE or DATASHEET)", List.of("MERGE_ACTIVE", "DATASHEET"))),
                        Map.entry("appId", prop("string", "Optional target application ID override when deploying")),
                        Map.entry("targetDatasheetId", prop("string", "Target Datasheet ID when deploying in DATASHEET mode")),
                        Map.entry("activate", prop("boolean", "Activate newly created Datasheet when deploying in DATASHEET mode")),
                        Map.entry("targetCellUrl", prop("string", "Target peer Cell HTTP base URL for deploy_remote")),
                        Map.entry("peerCellId", prop("string", "Registered peer Cell ID for deploy_remote")),
                        Map.entry("bearerToken", prop("string", "Optional IAM Bearer token for remote Cell authentication"))
                ), List.of("action")),
                writeHints(true),
                this::handleManageApplication));

        registrar.accept(new ToolSpec(
                "manage_report",
                "Manage Summary Reports",
                "Manage and execute summary reports (headers, footers, breakpoints, sections, KPI summary bars, 2D & 3D charts) and export HTML, PDF, DOCX, DOC, or JSON.",
                schema(Map.ofEntries(
                        Map.entry("action", enumProp("Report operation to perform", List.of(
                                "list", "get", "create", "update", "rename", "duplicate", "delete",
                                "generate_from_table", "preview", "render"))),
                        Map.entry("id", prop("string", "Report ID")),
                        Map.entry("newId", prop("string", "Target report ID for rename or duplicate")),
                        Map.entry("title", prop("string", "Report title (for duplicate/generate_from_table)")),
                        Map.entry("definition", prop("object", "Full or partial ReportDefinition JSON object")),
                        Map.entry("report", prop("object", "Optional inline ReportDefinition JSON object alias for preview/render")),
                        Map.entry("datasourceId", prop("string", "Source datasource/view ID for generate_from_table")),
                        Map.entry("tableName", prop("string", "Source table/view name for generate_from_table")),
                        Map.entry("groupByField", prop("string", "Optional field/expression to group rows by for generate_from_table")),
                        Map.entry("includeCharts", prop("boolean", "Generate default 2D/3D charts for generate_from_table (default: true)")),
                        Map.entry("save", prop("boolean", "Save generated report to the catalog (default: true)")),
                        Map.entry("overwrite", prop("boolean", "Overwrite existing report if ID already exists")),
                        Map.entry("format", enumProp("Output format for render (default: html)",
                                List.of("html", "pdf", "docx", "doc", "json"))),
                        Map.entry("filter", prop("string", "Optional runtime filter expression for preview/render")),
                        Map.entry("viewParams", prop("object", "Runtime View parameters map for preview/render")),
                        Map.entry("darkThemeCharts", prop("boolean", "Render charts using dark palette (default: false)")),
                        Map.entry("interactive", prop("boolean", "Include interactive Plotly charts in HTML output (default: true)")),
                        Map.entry("embedPlotlyScript", prop("boolean", "Embed Plotly bundle inline into standalone HTML (default: false)")),
                        Map.entry("outputPath", prop("string", "Optional file path inside <activeDatasheetDir>/exports/ to write rendered output bytes")),
                        Map.entry("includeBase64", prop("boolean", "Include base64 payload for binary formats when outputPath is set"))
                ), List.of("action")),
                writeHints(true),
                this::handleManageReport));
    }

    private Map<String, Object> handleManageApplication(JsonNode args) throws Exception {
        var applicationService = ctx.getApplicationService();
        if (applicationService == null) {
            throw new IllegalStateException("ApplicationService is not initialized");
        }
        String action = requireText(args, "action").trim().toLowerCase(Locale.ROOT);
        return switch (action) {
            case "list" -> Map.of("applications", applicationService.listApplications());
            case "get" -> {
                String id = requireText(args, "id");
                ApplicationDefinition app = applicationService.getApplication(id);
                ApplicationService.ResolvedApplicationForms resolved = applicationService.resolveApplicationForms(app);
                yield Map.of("application", app, "resolvedForms", resolved);
            }
            case "create" -> {
                ctx.requireAdmin();
                JsonNode defNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                ApplicationDefinition incoming = JsonSupport.MAPPER.treeToValue(defNode, ApplicationDefinition.class);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                if (applicationService.findApplication(incoming.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Application already exists: " + incoming.id());
                }
                ApplicationDefinition saved = applicationService.saveApplication(incoming);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "application", saved);
            }
            case "update" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                ApplicationDefinition existing = applicationService.getApplication(id);
                JsonNode patchNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                ObjectNode merged = McpArgs.mergePatch(
                        JsonSupport.MAPPER.valueToTree(existing), patchNode, UPDATE_IGNORED_KEYS);
                merged.put("id", existing.id());
                ApplicationDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, ApplicationDefinition.class);
                ApplicationDefinition saved = applicationService.saveApplication(incoming);
                String newId = optText(args, "newId");
                if (newId != null && !ApplicationDefinition.normalizeId(newId).equals(saved.id())) {
                    saved = applicationService.renameApplication(saved.id(), newId);
                }
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "updated", "application", saved);
            }
            case "rename" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ApplicationDefinition renamed = applicationService.renameApplication(id, newId);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "renamed", "application", renamed);
            }
            case "duplicate" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ApplicationDefinition duplicated = applicationService.duplicateApplication(id, newId, optText(args, "name"));
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "application", duplicated);
            }
            case "delete" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                boolean deleted = applicationService.deleteApplication(id);
                if (!deleted) {
                    throw new IllegalArgumentException("Unknown application: " + id);
                }
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "deleted", "id", ApplicationDefinition.normalizeId(id));
            }
            case "set_icon" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                String rawIcon = optText(args, "icon");
                String dataBase64 = optText(args, "dataBase64");
                String filePath = optText(args, "filePath");
                String mimeType = optText(args, "mimeType");
                String iconDataUri;
                if (rawIcon != null) {
                    iconDataUri = ApplicationIconSupport.normalizeAndValidateIconDataUri(rawIcon);
                } else if (dataBase64 != null) {
                    byte[] bytes = Base64.getMimeDecoder().decode(dataBase64.trim());
                    iconDataUri = ApplicationIconSupport.fromRawBytes(bytes, mimeType).dataUri();
                } else if (filePath != null) {
                    byte[] bytes = McpArgs.safeReadConfinedFile(
                            ctx.getDatasheetManager().getActiveDataDir(), filePath, MAX_ICON_FILE_BYTES);
                    iconDataUri = ApplicationIconSupport.fromRawBytes(bytes, mimeType).dataUri();
                } else {
                    throw new IllegalArgumentException("Provide 'icon', 'dataBase64', or 'filePath'");
                }
                ApplicationDefinition updated = applicationService.setApplicationIcon(id, iconDataUri);
                ctx.getDatasheetManager().persistActive();
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "icon_updated");
                out.put("application", updated);
                out.put("icon", updated.icon());
                yield out;
            }
            case "generate_icon" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                boolean apply = !args.has("apply") || args.path("apply").asBoolean(true);
                ApplicationIconSupport.IconSpec spec = new ApplicationIconSupport.IconSpec(
                        optText(args, "style"),
                        optText(args, "shape"),
                        optText(args, "symbol"),
                        optText(args, "initials"),
                        optText(args, "primaryColor"),
                        optText(args, "secondaryColor"),
                        optText(args, "seed"));
                ApplicationIconSupport.GeneratedIcon gen = applicationService.generateApplicationIcon(id, spec, apply);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", apply ? "icon_generated" : "preview");
                out.put("icon", gen.dataUri());
                out.put("mimeType", gen.mimeType());
                out.put("sizeBytes", gen.bytes().length);
                out.put("spec", gen.resolvedSpec());
                if (apply) {
                    ctx.getDatasheetManager().persistActive();
                    out.put("application", applicationService.getApplication(id));
                }
                yield out;
            }
            case "clear_icon" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                ApplicationDefinition cleared = applicationService.clearApplicationIcon(id);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "icon_cleared", "application", cleared);
            }
            case "release" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                ApplicationService.ReleaseResult rel = applicationService.releaseApplication(
                        id,
                        optText(args, "bump"),
                        optText(args, "version"),
                        optText(args, "notes"),
                        optText(args, "channel"),
                        optText(args, "target"),
                        args.path("forceBump").asBoolean(false));
                ctx.getDatasheetManager().persistActive();
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "released");
                out.put("previousVersion", rel.previousVersion());
                out.put("version", rel.version());
                out.put("versionBumped", rel.versionBumped());
                out.put("release", rel.release());
                out.put("application", rel.application());
                yield out;
            }
            case "list_releases" -> {
                String id = requireText(args, "id");
                ApplicationDefinition app = applicationService.getApplication(id);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("applicationId", app.id());
                out.put("version", app.version());
                out.put("versionBumpMode", app.effectiveVersionBumpMode());
                if (app.lastReleasedVersion() != null) {
                    out.put("lastReleasedVersion", app.lastReleasedVersion());
                }
                out.put("nextVersions", ApplicationVersionSupport.previewNextVersions(
                        app.version(), app.lastReleasedVersion(), app.effectiveVersionBumpMode()));
                out.put("releases", app.releases());
                yield out;
            }
            case "export_bundle", "export_standalone" -> {
                var applicationPackageService = ctx.getApplicationPackageService();
                if (applicationPackageService == null) {
                    throw new IllegalStateException("ApplicationPackageService is not initialized");
                }
                String id = requireText(args, "id");
                boolean redactSecrets = !args.has("redactSecrets") || args.path("redactSecrets").asBoolean(true);
                String bump = optText(args, "bump");
                String notes = optText(args, "notes");
                boolean forceBump = args.path("forceBump").asBoolean(false);
                String outputPath = optText(args, "outputPath");
                if (ctx.isAuthEnabled()) {
                    if (outputPath != null || !redactSecrets || applicationService.willArtifactExportMutateVersion(id, bump)) {
                        ctx.requireAdmin();
                    } else {
                        ctx.requireTablePermission("applications", id, "read");
                    }
                } else if (applicationService.willArtifactExportMutateVersion(id, bump)) {
                    ctx.requireAdmin();
                }
                boolean standalone = "export_standalone".equals(action);
                String fileName;
                byte[] zipBytes;
                ApplicationBundleManifest manifest;
                ApplicationService.ReleaseResult rel;
                if (standalone) {
                    ApplicationPackageService.StandalonePackage pkg = applicationPackageService.exportStandaloneZip(
                            id, redactSecrets, bump, notes, forceBump);
                    fileName = pkg.fileName();
                    zipBytes = pkg.zipBytes();
                    manifest = pkg.manifest();
                    rel = pkg.release();
                } else {
                    ApplicationPackageService.BundlePackage pkg = applicationPackageService.exportBundleZip(
                            id, redactSecrets, bump, notes, forceBump);
                    fileName = pkg.fileName();
                    zipBytes = pkg.zipBytes();
                    manifest = pkg.manifest();
                    rel = pkg.release();
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", standalone ? "exported_standalone" : "exported_bundle");
                out.put("fileName", fileName);
                out.put("sizeBytes", zipBytes.length);
                out.put("version", manifest.application().version());
                out.put("versionBumped", rel != null && rel.versionBumped());
                if (rel != null) {
                    out.put("release", rel.release());
                }
                out.put("manifest", manifest);
                if (outputPath != null) {
                    Path outFile = McpArgs.safeWriteExportFile(
                            ctx.getDatasheetManager().getActiveDataDir(), outputPath, zipBytes);
                    out.put("writtenTo", outFile.toString());
                }
                if (args.path("includeBase64").asBoolean(false)) {
                    out.put("bundleBase64", Base64.getEncoder().encodeToString(zipBytes));
                }
                yield out;
            }
            case "deploy" -> {
                var applicationPackageService = ctx.getApplicationPackageService();
                if (applicationPackageService == null) {
                    throw new IllegalStateException("ApplicationPackageService is not initialized");
                }
                ctx.requireAdmin();
                ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                        optText(args, "mode"),
                        optText(args, "appId"),
                        optText(args, "targetDatasheetId"),
                        args.path("overwrite").asBoolean(false),
                        args.path("activate").asBoolean(false));
                String bundleBase64 = optText(args, "bundleBase64");
                String bundlePath = optText(args, "bundlePath");
                if (bundleBase64 != null) {
                    byte[] zipBytes = Base64.getDecoder().decode(bundleBase64.trim());
                    yield applicationPackageService.deployBundle(zipBytes, options);
                }
                if (bundlePath != null) {
                    Path activeDir = ctx.getDatasheetManager().getActiveDataDir().toAbsolutePath().normalize().toRealPath();
                    Path requested = Path.of(bundlePath.trim());
                    Path candidate = requested.isAbsolute() ? requested.normalize() : activeDir.resolve(requested).normalize();
                    if (!candidate.startsWith(activeDir) || Files.isSymbolicLink(candidate)) {
                        throw new SecurityException("bundlePath must stay inside the active Datasheet directory");
                    }
                    Path realBundle = candidate.toRealPath();
                    if (!realBundle.startsWith(activeDir)) {
                        throw new SecurityException("bundlePath escapes the active Datasheet directory");
                    }
                    yield applicationPackageService.deployBundleFile(realBundle, options);
                }
                if (args.has("application") && args.get("application").isObject()) {
                    ApplicationDefinition app = JsonSupport.MAPPER.treeToValue(args.get("application"), ApplicationDefinition.class);
                    List<FormDefinition> forms = (args.has("forms") && args.get("forms").isArray())
                            ? JsonSupport.MAPPER.convertValue(args.get("forms"), new TypeReference<>() {})
                            : List.of();
                    List<ReportDefinition> reports = (args.has("reports") && args.get("reports").isArray())
                            ? JsonSupport.MAPPER.convertValue(args.get("reports"), new TypeReference<>() {})
                            : List.of();
                    yield applicationPackageService.deployInline(app, forms, reports, options);
                }
                throw new IllegalArgumentException("Provide 'bundleBase64', 'bundlePath', or 'application'");
            }
            case "deploy_remote" -> {
                var applicationPackageService = ctx.getApplicationPackageService();
                if (applicationPackageService == null) {
                    throw new IllegalStateException("ApplicationPackageService is not initialized");
                }
                ctx.requireAdmin();
                String id = requireText(args, "id");
                String targetCellUrl = optText(args, "targetCellUrl");
                if (targetCellUrl == null) {
                    String peerCellId = optText(args, "peerCellId");
                    if (peerCellId != null) {
                        targetCellUrl = ctx.getCellRegistry().resolveBaseUrl(peerCellId)
                                .orElseThrow(() -> new IllegalArgumentException("Unknown peer Cell: " + peerCellId));
                    }
                }
                if (targetCellUrl == null) {
                    throw new IllegalArgumentException("Provide 'targetCellUrl' or 'peerCellId'");
                }
                boolean redactSecrets = !args.has("redactSecrets") || args.path("redactSecrets").asBoolean(true);
                String bump = optText(args, "bump");
                String notes = optText(args, "notes");
                boolean forceBump = args.path("forceBump").asBoolean(false);
                ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                        optText(args, "mode"),
                        optText(args, "appId"),
                        optText(args, "targetDatasheetId"),
                        args.path("overwrite").asBoolean(false),
                        !args.has("activate") || args.path("activate").asBoolean(true));
                yield applicationPackageService.deployToRemoteCell(
                        id, targetCellUrl, optText(args, "bearerToken"), options, redactSecrets, bump, notes, forceBump);
            }
            default -> throw new IllegalArgumentException("Unknown manage_application action: " + action);
        };
    }

    private Map<String, Object> handleManageReport(JsonNode args) throws Exception {
        var reportService = ctx.getReportService();
        if (reportService == null) {
            throw new IllegalStateException("ReportService is not initialized");
        }
        String action = requireText(args, "action").trim().toLowerCase(Locale.ROOT);
        return switch (action) {
            case "list" -> Map.of("reports", reportService.listReports());
            case "get" -> {
                String id = requireText(args, "id");
                ReportDefinition report = reportService.getReport(id);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("report", report);
                out.put("uri", CellUri.forReport(ctx.getConfig().cellId(), report.id()).toString());
                out.put("reportDatasourceId", report.fullDatasourceId());
                yield out;
            }
            case "create" -> {
                ctx.requireAdmin();
                JsonNode defNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(defNode, ReportDefinition.class);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                if (reportService.findReport(incoming.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Report already exists: " + incoming.id());
                }
                ReportDefinition saved = reportService.saveReport(incoming);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "report", saved);
            }
            case "update" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                ReportDefinition existing = reportService.getReport(id);
                JsonNode patchNode = args.has("definition") && args.get("definition").isObject()
                        ? args.get("definition")
                        : args;
                ObjectNode merged = McpArgs.mergePatch(
                        JsonSupport.MAPPER.valueToTree(existing), patchNode, UPDATE_IGNORED_KEYS);
                merged.put("id", existing.id());
                ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, ReportDefinition.class);
                ReportDefinition saved = reportService.saveReport(incoming);
                String newId = optText(args, "newId");
                if (newId != null && !ReportDefinition.normalizeId(newId).equals(saved.id())) {
                    saved = reportService.renameReport(saved.id(), newId);
                }
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "updated", "report", saved);
            }
            case "rename" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ReportDefinition renamed = reportService.renameReport(id, newId);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "renamed", "report", renamed);
            }
            case "duplicate" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                String newId = requireText(args, "newId");
                ReportDefinition duplicated = reportService.duplicateReport(id, newId, optText(args, "title"));
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "report", duplicated);
            }
            case "delete" -> {
                ctx.requireAdmin();
                String id = requireText(args, "id");
                boolean deleted = reportService.deleteReport(id);
                if (!deleted) {
                    throw new IllegalArgumentException("Unknown report: " + id);
                }
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "deleted", "id", ReportDefinition.normalizeId(id));
            }
            case "generate_from_table" -> {
                String dsId = requireText(args, "datasourceId");
                String tableName = requireText(args, "tableName");
                ctx.requireTablePermission(dsId, tableName, "read");
                boolean save = !args.has("save") || args.path("save").asBoolean(true);
                boolean includeCharts = !args.has("includeCharts") || args.path("includeCharts").asBoolean(true);
                boolean overwrite = args.path("overwrite").asBoolean(false);
                ReportDefinition generated = reportService.generateReportFromTable(
                        optText(args, "id"),
                        optText(args, "title"),
                        dsId,
                        tableName,
                        optText(args, "groupByField"),
                        includeCharts,
                        false);
                if (!save) {
                    yield Map.of("status", "generated", "report", generated);
                }
                ctx.requireAdmin();
                if (reportService.findReport(generated.id()).isPresent() && !overwrite) {
                    throw new IllegalArgumentException("Report already exists: " + generated.id());
                }
                ReportDefinition saved = reportService.saveReport(generated);
                ctx.getDatasheetManager().persistActive();
                yield Map.of("status", "created", "report", saved);
            }
            case "preview" -> {
                var reportExportService = ctx.getReportExportService();
                if (reportExportService == null) {
                    throw new IllegalStateException("ReportExportService is not initialized");
                }
                ReportDefinition report = resolveMcpReport(args);
                requireReportReadPermission(report);
                EvaluatedReport evaluated = reportExportService.preview(
                        report,
                        readStringMap(args, "viewParams"),
                        optText(args, "filter"),
                        args.path("darkThemeCharts").asBoolean(false));
                yield Map.of("reportId", report.id(), "evaluated", evaluated);
            }
            case "render" -> {
                var reportExportService = ctx.getReportExportService();
                if (reportExportService == null) {
                    throw new IllegalStateException("ReportExportService is not initialized");
                }
                String outputPath = optText(args, "outputPath");
                if (outputPath != null) {
                    ctx.requireAdmin();
                }
                ReportDefinition report = resolveMcpReport(args);
                requireReportReadPermission(report);
                String rawFmt = optText(args, "format");
                ReportOutputFormat format = rawFmt == null ? ReportOutputFormat.HTML : ReportOutputFormat.parse(rawFmt);
                boolean dark = args.path("darkThemeCharts").asBoolean(false);
                boolean interactive = !args.has("interactive") || args.path("interactive").asBoolean(true);
                boolean embedPlotly = args.path("embedPlotlyScript").asBoolean(false);
                ReportExportService.ExportOptions opts = new ReportExportService.ExportOptions(
                        interactive, embedPlotly, "/vendor/plotly.min.js", dark);
                ReportExportService.RenderedReport rendered = reportExportService.executeAndRender(
                        report,
                        format,
                        readStringMap(args, "viewParams"),
                        optText(args, "filter"),
                        opts);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("reportId", report.id());
                out.put("format", format.name());
                out.put("contentType", rendered.contentType());
                out.put("filename", rendered.filename());
                out.put("sizeBytes", rendered.bytes().length);
                out.put("rowCount", rendered.evaluated().totalRowCount());
                out.put("chartCount", rendered.evaluated().charts().size());

                if (outputPath != null) {
                    Path outFile = McpArgs.safeWriteExportFile(
                            ctx.getDatasheetManager().getActiveDataDir(), outputPath, rendered.bytes());
                    out.put("writtenTo", outFile.toString());
                }
                if (format == ReportOutputFormat.HTML) {
                    out.put("html", new String(rendered.bytes(), StandardCharsets.UTF_8));
                } else if (format == ReportOutputFormat.JSON) {
                    out.put("evaluated", rendered.evaluated());
                } else if (outputPath == null || args.path("includeBase64").asBoolean(false)) {
                    out.put("base64", Base64.getEncoder().encodeToString(rendered.bytes()));
                }
                yield out;
            }
            default -> throw new IllegalArgumentException("Unknown manage_report action: " + action);
        };
    }

    private void requireReportReadPermission(ReportDefinition report) {
        if (report != null && report.datasourceId() != null && report.tableName() != null) {
            ctx.requireTablePermission(report.datasourceId(), report.tableName(), "read");
        }
    }

    private ReportDefinition resolveMcpReport(JsonNode args) throws Exception {
        if (args.has("definition") && args.get("definition").isObject()) {
            return JsonSupport.MAPPER.treeToValue(args.get("definition"), ReportDefinition.class);
        }
        if (args.has("report") && args.get("report").isObject()) {
            return JsonSupport.MAPPER.treeToValue(args.get("report"), ReportDefinition.class);
        }
        String id = requireText(args, "id");
        return ctx.getReportService().getReport(id);
    }
}
