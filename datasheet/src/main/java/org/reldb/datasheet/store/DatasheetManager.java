package org.reldb.datasheet.store;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.server.DemoBootstrapper;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.app.ApplicationCatalog;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SqlSessionManager;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.form.FormCatalog;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.lookup.ColumnLookupConfig;
import org.reldb.datasheet.lookup.LookupRegistry;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.peer.CellRegistry;
import org.reldb.datasheet.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.report.ReportCatalog;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.resource.ExposedDatasourceResource;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsConfig;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateConfig;
import org.reldb.datasheet.update.UpdateService;
import org.reldb.datasheet.util.FileTreeSupport;
import org.reldb.datasheet.sdk.CellUri;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Manages persisted {@link DatasheetManifest} workspaces, each with its own {@code dataDir}
 * (defaulting to {@code <cellDataDir>/datasheets/<id>/}, or an explicitly mounted directory).
 *
 * <p>A datasheet directory owns {@code manifest.json}, local SQLite files ({@code db/}),
 * Git logic repositories ({@code repos/}), materialized derived snapshots ({@code derived/}),
 * and Liquibase migration archives ({@code migrations/}). The Cell's root {@code dataDir}
 * retains node-level configuration (IAM, compiled artifact cache, and the datasheet registry).</p>
 */
@Slf4j
@RequiredArgsConstructor
public class DatasheetManager {

    public static final String DEFAULT_DATASHEET_ID = "default";
    private static final String MANIFEST_FILE = "manifest.json";
    private static final String UI_STATE_FILE = "ui-state.json";
    private static final String REGISTRY_FILE = "registry.json";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private final CellConfig config;
    private final DatasourceCatalog catalog;
    private final RestDatasourceCatalog restCatalog;
    private final ExternalDsCatalog externalDsCatalog;
    private final DerivedDatasourceCatalog derivedCatalog;
    private final DerivedDataService derivedDataService;
    private final JdbcDataService jdbcDataService;
    private final GitRepositoryManager gitManager;
    private final HookRegistry hookRegistry;
    private final EndpointRegistry endpointRegistry;
    private final GitEndpointManifestLoader manifestLoader;
    private final ExposedResourceService exposedResourceService;
    private final CellRegistry cellRegistry;
    @Setter
    private volatile LookupRegistry lookupRegistry;
    @Setter
    private volatile LiquibaseMigrationService migrationService;
    @Setter
    private volatile ProgrammaticDatasourceCatalog programmaticCatalog;
    @Setter
    private volatile ProgrammaticDataService programmaticDataService;
    @Setter
    private volatile DatasheetTypeService typeService;
    @Setter
    private volatile FileDatasourceCatalog fileCatalog;
    @Setter
    private volatile FileDataService fileDataService;
    @Setter
    private volatile FormCatalog formCatalog;
    @Setter
    private volatile FormService formService;
    @Setter
    private volatile ApplicationCatalog applicationCatalog;
    @Setter
    private volatile ApplicationService applicationService;
    @Setter
    private volatile ReportCatalog reportCatalog;
    @Setter
    private volatile ReportService reportService;
    @Setter
    private volatile UpdateCatalog updateCatalog;
    @Setter
    private volatile UpdateService updateService;
    @Setter
    private volatile CodeWorkspaceManager codeWorkspaceManager;
    @Setter
    private volatile SqlSessionManager sqlSessionManager;

    @Getter
    private volatile String activeId = DEFAULT_DATASHEET_ID;
    private volatile String activeName = "Default Datasheet";
    private volatile String activeDescription;
    private volatile String activeDefaultDatasourceId;
    private volatile String activeCodeDir;
    private volatile String activeCreatedAt = Instant.now().toString();
    private volatile String activeUpdatedAt = activeCreatedAt;
    private final List<DatasourceRenameRecord> activeRenames = new ArrayList<>();
    private volatile Map<String, Path> customDirRegistryCache;

    public synchronized void initializeOnStartup(String runtimeMode, Consumer<String> progressReporter) throws Exception {
        reportProgress(progressReporter, "Preparing workspace directory…");
        Path dsRoot = datasheetsRoot();
        Files.createDirectories(dsRoot);
        migrateLegacyFlatManifests();

        List<String> existingIds = discoverDatasheetIds();
        if (!existingIds.isEmpty()) {
            String targetId = readActiveIdPointer();
            if (targetId == null || !Files.exists(manifestPath(targetId))) {
                targetId = existingIds.contains(DEFAULT_DATASHEET_ID)
                        ? DEFAULT_DATASHEET_ID
                        : existingIds.getFirst();
            }
            reportProgress(progressReporter, "Opening workspace '" + targetId + "'…");
            DatasheetManifest manifest = readManifestFile(targetId);
            hydrateManifest(manifest);
            if (config.bootstrapDemo()
                    && DEFAULT_DATASHEET_ID.equals(manifest.id())
                    && "Inventory & Finance Demo".equals(manifest.name())) {
                boolean changed = false;
                if (reportService != null && reportService.listReports().isEmpty()) {
                    reportProgress(progressReporter, "Seeding demo reports…");
                    int seededReports = DemoBootstrapper.seedDemoReports(reportService);
                    if (seededReports > 0) {
                        changed = true;
                        log.info("Seeded {} demo report(s) into existing demo datasheet '{}'",
                                seededReports, manifest.id());
                    }
                }
                if (applicationService != null
                        && applicationService.listApplications().isEmpty()
                        && formCatalog != null
                        && !formCatalog.listForms().isEmpty()) {
                    reportProgress(progressReporter, "Seeding demo applications…");
                    int seeded = DemoBootstrapper.seedDemoApplications(applicationService);
                    if (seeded > 0) {
                        changed = true;
                        log.info("Seeded {} demo application(s) into existing demo datasheet '{}'",
                                seeded, manifest.id());
                    }
                }
                if (updateService != null && updateCatalog != null && updateCatalog.listConfigs().isEmpty()) {
                    reportProgress(progressReporter, "Seeding demo updates…");
                    int seededUpdates = DemoBootstrapper.seedDemoUpdates(updateService);
                    if (seededUpdates > 0) {
                        changed = true;
                        log.info("Seeded {} demo update(s) into existing demo datasheet '{}'",
                                seededUpdates, manifest.id());
                    }
                }
                if (DemoBootstrapper.upgradeLegacyDemoSyncUpdateIfUntouched(
                        derivedCatalog, derivedDataService, updateCatalog, updateService)) {
                    changed = true;
                    log.info("Upgraded default demo 'sync-inventory-from-search' update to display MERGE diffs in '{}'",
                            manifest.id());
                }
                if (codeWorkspaceManager != null && codeWorkspaceManager.getActiveCodeDir() != null) {
                    Path codeDir = codeWorkspaceManager.getActiveCodeDir();
                    Path quoteFile = codeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/endpoints/InventoryQuotePlugin.java");
                    Path fxFile = codeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/datasources/FxRatesDatasourcePlugin.java");
                    if (!Files.exists(quoteFile) && !Files.exists(fxFile)) {
                        DemoBootstrapper.seedDemoCodeWorkspace(codeWorkspaceManager);
                    }
                }
                if (changed) {
                    persistActive();
                }
            }
            log.info("Restored persisted datasheet '{}' ('{}') from {}",
                    manifest.id(), manifest.name(), dataDirFor(manifest.id()));
            return;
        }

        Path defaultDir = dataDirFor(DEFAULT_DATASHEET_ID);
        Files.createDirectories(defaultDir);
        applyDatasheetPaths(defaultDir);

        if (config.bootstrapDemo()) {
            if (codeWorkspaceManager != null) {
                codeWorkspaceManager.activateWorkspace(DEFAULT_DATASHEET_ID, resolveActiveCodeDir(defaultDir), null);
                registerCanonicalCodeGitRepo();
                DemoBootstrapper.seedDemoCodeWorkspace(codeWorkspaceManager);
            }
            reportProgress(progressReporter, "Creating demo databases and repositories…");
            DemoBootstrapper.bootstrap(new DemoBootstrapper.BootstrapContext(
                    defaultDir,
                    config.cellId(),
                    catalog,
                    jdbcDataService,
                    restCatalog,
                    externalDsCatalog,
                    derivedCatalog,
                    derivedDataService,
                    exposedResourceService,
                    programmaticCatalog,
                    gitManager,
                    hookRegistry,
                    manifestLoader,
                    runtimeMode));
            reportProgress(progressReporter, "Creating demo types and forms…");
            DemoBootstrapper.seedDemoTypes(typeService);
            DemoBootstrapper.seedDemoForms(formService, runtimeMode);
            reportProgress(progressReporter, "Creating demo reports and applications…");
            DemoBootstrapper.seedDemoReports(reportService);
            DemoBootstrapper.seedDemoApplications(applicationService);
            DemoBootstrapper.seedDemoUpdates(updateService);
            this.activeId = DEFAULT_DATASHEET_ID;
            this.activeName = "Inventory & Finance Demo";
            this.activeDescription = "Multi-datasource demo workspace: SQL FK schemas (inventory, finance), programmatic plugins, loopback REST APIs, linked ds:// feeds, SQL/Graph/QBE/parametric Views, diverse master-detail/code-behind/View/unbound Forms, deployable form-only Applications, and polyglot Git repos";
            this.activeDefaultDatasourceId = DemoBootstrapper.DEMO_DATASOURCE_ID;
            this.activeCodeDir = null;
            this.activeCreatedAt = Instant.now().toString();
            this.activeUpdatedAt = this.activeCreatedAt;
            if (codeWorkspaceManager != null) {
                refreshWorkspaceSchemaStubs();
            }
            persistActive();
            writeActiveIdPointer(DEFAULT_DATASHEET_ID);
        } else {
            reportProgress(progressReporter, "Initializing empty workspace…");
            this.activeId = DEFAULT_DATASHEET_ID;
            this.activeName = "Default Datasheet";
            this.activeDescription = "Blank workspace datasheet";
            this.activeDefaultDatasourceId = null;
            this.activeCodeDir = null;
            this.activeCreatedAt = Instant.now().toString();
            this.activeUpdatedAt = this.activeCreatedAt;
            if (codeWorkspaceManager != null) {
                codeWorkspaceManager.activateWorkspace(DEFAULT_DATASHEET_ID, resolveActiveCodeDir(defaultDir), null);
                registerCanonicalCodeGitRepo();
            }
            manifestLoader.loadAllRepos();
            if (codeWorkspaceManager != null) {
                refreshWorkspaceSchemaStubs();
            }
            persistActive();
            writeActiveIdPointer(DEFAULT_DATASHEET_ID);
        }
    }

    private static void reportProgress(Consumer<String> reporter, String message) {
        if (reporter != null && message != null && !message.isBlank()) {
            reporter.accept(message);
        }
    }

    public Path getActiveDataDir() {
        return dataDirFor(activeId);
    }

    public Path getDataDir(String id) {
        return dataDirFor(validateId(id));
    }

    public Path getActiveCodeDir() {
        return resolveCodeDir(dataDirFor(activeId), activeCodeDir);
    }

    public Path resolveCodeDir(Path dsDir, String codeDirSpec) {
        if (codeDirSpec == null || codeDirSpec.isBlank()) {
            return dsDir.toAbsolutePath().normalize().resolve("code");
        }
        Path raw = Path.of(codeDirSpec.trim());
        Path resolved = raw.isAbsolute()
                ? raw.toAbsolutePath().normalize()
                : dsDir.toAbsolutePath().normalize().resolve(raw).normalize();
        Path cellDir = config.dataDir().toAbsolutePath().normalize();
        if (resolved.equals(cellDir) || resolved.equals(datasheetsRoot()) || resolved.getParent() == null) {
            throw new IllegalArgumentException("Invalid custom codeDir: " + codeDirSpec);
        }
        return resolved;
    }

    private void registerCanonicalCodeGitRepo() {
        if (codeWorkspaceManager == null || codeWorkspaceManager.getActiveCodeDir() == null) {
            return;
        }
        try {
            gitManager.registerOrInitRepo(CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY, codeWorkspaceManager.getActiveCodeDir());
        } catch (Exception e) {
            log.warn("Failed registering canonical 'code' Git repository at {}: {}",
                    codeWorkspaceManager.getActiveCodeDir(), e.getMessage());
        }
    }

    private Path resolveActiveCodeDir(Path dsDir) {
        return resolveCodeDir(dsDir, activeCodeDir);
    }

    public void refreshWorkspaceSchemaStubs() {
        CodeWorkspaceManager cwm = this.codeWorkspaceManager;
        if (cwm == null) {
            return;
        }
        try {
            Map<String, List<String>> dsTables = new LinkedHashMap<>();
            for (DatasourceConfig cfg : catalog.listConfigs()) {
                dsTables.put(cfg.id(), List.of());
            }
            Map<String, List<String>> formFields = new LinkedHashMap<>();
            if (formCatalog != null) {
                for (FormDefinition fm : formCatalog.listForms()) {
                    List<String> fields = new ArrayList<>();
                    for (var cell : fm.cells()) {
                        if (cell.widget() != null && cell.widget().fieldName() != null && !cell.widget().fieldName().isBlank()) {
                            fields.add(cell.widget().fieldName().trim());
                        }
                    }
                    formFields.put(fm.id(), fields);
                }
            }
            cwm.refreshSchemaStubs(dsTables, formFields);
        } catch (Exception e) {
            log.debug("Failed refreshing workspace schema stubs: {}", e.getMessage());
        }
    }

    public synchronized DatasheetManifest persistActive() {
        this.activeUpdatedAt = Instant.now().toString();
        DatasheetManifest manifest = captureActiveManifest();
        writeManifestFile(manifest, dataDirFor(manifest.id()));
        writeActiveIdPointer(manifest.id());
        return manifest;
    }

    public synchronized DatasheetManifest getActiveManifest() {
        return captureActiveManifest();
    }

    public Map<String, Object> getActiveSummary() {
        return getActiveSummary(null);
    }

    public synchronized Map<String, Object> getActiveSummary(String subject) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", activeId);
        m.put("name", activeName);
        m.put("description", activeDescription);
        if (activeDefaultDatasourceId != null) {
            m.put("defaultDatasourceId", activeDefaultDatasourceId);
        }
        if (subject != null && !subject.isBlank()) {
            DatasheetUiState.LastViewEntry lastView = getActiveLastDisplayedView(subject);
            if (lastView != null) {
                m.put("lastDisplayedView", lastView);
            }
        }
        m.put("createdAt", activeCreatedAt);
        m.put("dataDir", dataDirFor(activeId).toString());
        m.put("codeDir", getActiveCodeDir().toString());
        if (activeCodeDir != null) {
            m.put("customCodeDir", activeCodeDir);
        }
        m.put("uri", CellUri.forDatasheet(config.cellId(), activeId).toString());
        return m;
    }

    public synchronized DatasheetUiState.LastViewEntry getActiveLastDisplayedView(String subject) {
        return getLastDisplayedView(activeId, subject);
    }

    public synchronized DatasheetUiState.LastViewEntry getLastDisplayedView(String datasheetId, String subject) {
        String cleanId = validateId(datasheetId);
        if (!Files.exists(manifestPath(cleanId))) {
            return null;
        }
        DatasheetUiState uiState = readUiStateFile(dataDirFor(cleanId));
        if (uiState == null || uiState.lastViews().isEmpty()) {
            return null;
        }
        return uiState.lastViews().get(normalizeUiSubject(subject));
    }

    public synchronized DatasheetUiState.LastViewEntry setLastDisplayedView(
            String datasheetId,
            String subject,
            DatasheetUiState.LastDisplayedView view,
            Long updatedAt) {
        String cleanId = validateId(datasheetId);
        if (!Files.exists(manifestPath(cleanId))) {
            throw new IllegalArgumentException("Datasheet not found: " + cleanId);
        }
        Path dsDir = dataDirFor(cleanId);
        String normalizedSubject = normalizeUiSubject(subject);
        long ts = (updatedAt != null && updatedAt > 0L) ? updatedAt : System.currentTimeMillis();

        DatasheetUiState current = readUiStateFile(dsDir);
        DatasheetUiState.LastViewEntry existing = current != null ? current.lastViews().get(normalizedSubject) : null;
        if (existing != null && existing.updatedAt() > ts) {
            return existing;
        }

        Map<String, DatasheetUiState.LastViewEntry> nextViews = new LinkedHashMap<>();
        if (current != null && !current.lastViews().isEmpty()) {
            nextViews.putAll(current.lastViews());
        }
        DatasheetUiState.LastViewEntry entry = new DatasheetUiState.LastViewEntry(view, ts);
        nextViews.put(normalizedSubject, entry);
        writeUiStateFile(new DatasheetUiState(nextViews), dsDir);
        return entry;
    }

    public synchronized List<Map<String, Object>> listSummaries() {
        migrateLegacyFlatManifests();
        DatasheetManifest activeSnapshot = captureActiveManifest();
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : discoverDatasheetIds()) {
            Path dsDir = dataDirFor(id);
            Path file = dsDir.resolve(MANIFEST_FILE);
            try {
                DatasheetManifest m = id.equals(activeId)
                        ? activeSnapshot
                        : JsonSupport.MAPPER.readValue(file.toFile(), DatasheetManifest.class);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", m.id());
                item.put("name", m.name());
                item.put("description", m.description());
                item.put("dataDir", dsDir.toString());
                item.put("codeDir", resolveCodeDir(dsDir, m.codeDir()).toString());
                if (m.codeDir() != null) {
                    item.put("customCodeDir", m.codeDir());
                }
                item.put("uri", CellUri.forDatasheet(config.cellId(), m.id()).toString());
                item.put("active", m.id().equals(activeId));
                item.put("createdAt", m.createdAt());
                item.put("updatedAt", m.updatedAt());
                item.put("sqlCount", m.sqlDatasources().size());
                item.put("restCount", m.restDatasources().size());
                item.put("dsCount", m.dsDatasources().size());
                item.put("derivedCount", m.derivedDatasources().size());
                item.put("updateCount", m.updates().size());
                item.put("gitCount", m.gitRepos().size());
                item.put("hookCount", m.hooks().size());
                item.put("endpointCount", m.endpoints().size());
                item.put("programmaticCount", m.programmaticDatasources().size());
                item.put("fileCount", m.fileDatasources().size());
                item.put("formCount", m.forms().size());
                item.put("applicationCount", m.applications().size());
                item.put("reportCount", m.reports().size());
                out.add(item);
            } catch (Exception e) {
                log.warn("Failed reading datasheet manifest {}: {}", file, e.getMessage());
            }
        }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("id")), String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    public synchronized DatasheetManifest createDatasheet(
            String id,
            String name,
            String description,
            boolean cloneActive,
            boolean activate,
            Path customDataDir) {
        return createDatasheet(id, name, description, cloneActive, activate, customDataDir, null);
    }

    public synchronized DatasheetManifest createDatasheet(
            String id,
            String name,
            String description,
            boolean cloneActive,
            boolean activate,
            Path customDataDir,
            String customCodeDir) {
        String cleanId = validateId(id);
        if (datasheetExists(cleanId)) {
            throw new IllegalArgumentException("Datasheet already exists: " + cleanId);
        }

        Path targetDir = resolveTargetCreateDir(cleanId, customDataDir);
        Path targetManifest = targetDir.resolve(MANIFEST_FILE);
        if (Files.exists(targetManifest)) {
            throw new IllegalArgumentException(
                    "Directory already contains a datasheet manifest: " + targetManifest + " (use mount to attach it)");
        }
        String validatedCodeDir = (customCodeDir == null || customCodeDir.isBlank()) ? null : customCodeDir.trim();
        Path resolvedTargetCodeDir = resolveCodeDir(targetDir, validatedCodeDir);

        // Flush current active state before creating/cloning
        DatasheetManifest current = persistActive();
        Path sourceDir = dataDirFor(activeId);
        String now = Instant.now().toString();

        try {
            Files.createDirectories(targetDir);
        } catch (IOException e) {
            throw new IllegalStateException("Failed creating datasheet dataDir '" + targetDir + "': " + e.getMessage(), e);
        }

        DatasheetManifest created;
        if (cloneActive) {
            cloneDatasheetFiles(current, sourceDir, targetDir, resolvedTargetCodeDir);
            created = current.toBuilder()
                    .id(cleanId)
                    .name((name == null || name.isBlank()) ? cleanId : name.trim())
                    .description(description != null ? description : current.description())
                    .codeDir(validatedCodeDir)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
        } else {
            DatasheetManifest empty = DatasheetManifest.empty(cleanId, name, description);
            created = validatedCodeDir == null ? empty : empty.toBuilder().codeDir(validatedCodeDir).build();
        }

        writeManifestFile(created, targetDir);
        if (!targetDir.equals(defaultDataDirFor(cleanId))) {
            registerCustomDataDir(cleanId, targetDir);
        }
        if (activate) {
            return switchDatasheet(cleanId);
        }
        return created;
    }

    public synchronized DatasheetManifest mountDatasheet(
            Path directory,
            String idOverride,
            boolean activate) {
        if (directory == null) {
            throw new IllegalArgumentException("Datasheet directory must not be null");
        }
        Path normalizedDir = directory.toAbsolutePath().normalize();
        Path manifestFile = normalizedDir.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            throw new IllegalArgumentException("No " + MANIFEST_FILE + " found in directory: " + normalizedDir);
        }

        DatasheetManifest loaded;
        try {
            loaded = JsonSupport.MAPPER.readValue(manifestFile.toFile(), DatasheetManifest.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed reading datasheet manifest from " + manifestFile + ": " + e.getMessage(), e);
        }

        String cleanId = validateId((idOverride != null && !idOverride.isBlank()) ? idOverride : loaded.id());
        if (datasheetExists(cleanId)) {
            throw new IllegalArgumentException("Datasheet already exists: " + cleanId);
        }
        ensureDirNotUsedByAnother(cleanId, normalizedDir);

        DatasheetManifest normalized = cleanId.equals(loaded.id())
                ? loaded
                : loaded.toBuilder().id(cleanId).updatedAt(Instant.now().toString()).build();
        if (!cleanId.equals(loaded.id())) {
            writeManifestFile(normalized, normalizedDir);
        }

        if (!normalizedDir.equals(defaultDataDirFor(cleanId))) {
            registerCustomDataDir(cleanId, normalizedDir);
        }
        if (activate) {
            return switchDatasheet(cleanId);
        }
        return normalized;
    }

    public synchronized DatasheetManifest switchDatasheet(String targetId) {
        String cleanId = validateId(targetId);
        if (!Files.exists(manifestPath(cleanId))) {
            throw new IllegalArgumentException("Datasheet not found: " + cleanId);
        }
        if (cleanId.equals(activeId)) {
            return persistActive();
        }
        persistActive();
        DatasheetManifest next = readManifestFile(cleanId);
        hydrateManifest(next);
        writeActiveIdPointer(cleanId);
        log.info("Switched active datasheet to '{}' ('{}') at {}", next.id(), next.name(), dataDirFor(next.id()));
        return next;
    }

    public synchronized void updateMetadata(String id, String name, String description) {
        updateMetadata(id, name, description, null, false);
    }

    public synchronized DatasheetManifest updateMetadata(
            String id,
            String name,
            String description,
            String codeDir,
            boolean updateCodeDir) {
        String cleanId = validateId(id);
        if (cleanId.equals(activeId)) {
            if (name != null && !name.isBlank()) {
                this.activeName = name.trim();
            }
            if (description != null) {
                this.activeDescription = description.isBlank() ? null : description.trim();
            }
            if (updateCodeDir) {
                String cleanCodeDir = (codeDir == null || codeDir.isBlank()) ? null : codeDir.trim();
                Path nextDir = resolveCodeDir(dataDirFor(activeId), cleanCodeDir);
                this.activeCodeDir = cleanCodeDir;
                if (codeWorkspaceManager != null) {
                    codeWorkspaceManager.activateWorkspace(activeId, nextDir, cleanCodeDir);
                    registerCanonicalCodeGitRepo();
                    refreshWorkspaceSchemaStubs();
                }
            }
            return persistActive();
        }
        DatasheetManifest existing = readManifestFile(cleanId);
        DatasheetManifest.DatasheetManifestBuilder builder = existing.toBuilder()
                .name((name != null && !name.isBlank()) ? name.trim() : existing.name())
                .description(description != null ? (description.isBlank() ? null : description.trim()) : existing.description())
                .updatedAt(Instant.now().toString());
        if (updateCodeDir) {
            String cleanCodeDir = (codeDir == null || codeDir.isBlank()) ? null : codeDir.trim();
            resolveCodeDir(dataDirFor(cleanId), cleanCodeDir);
            builder.codeDir(cleanCodeDir);
        }
        DatasheetManifest updated = builder.build();
        writeManifestFile(updated, dataDirFor(cleanId));
        return updated;
    }

    public synchronized void deleteDatasheet(String id) {
        deleteDatasheet(id, false);
    }

    public synchronized void deleteDatasheet(String id, boolean deleteExternalDir) {
        String cleanId = validateId(id);
        if (cleanId.equals(activeId)) {
            throw new IllegalArgumentException("Cannot delete the currently active datasheet; switch to another datasheet first");
        }
        Path targetDir = dataDirFor(cleanId);
        Path targetManifest = targetDir.resolve(MANIFEST_FILE);
        if (!Files.exists(targetManifest)) {
            throw new IllegalArgumentException("Datasheet not found: " + cleanId);
        }
        try {
            unregisterCustomDataDir(cleanId);
            Path managedRoot = datasheetsRoot();
            boolean isManagedDir = targetDir.startsWith(managedRoot) && !targetDir.equals(managedRoot);
            if (isManagedDir || deleteExternalDir) {
                FileTreeSupport.deleteDirectoryQuietly(targetDir);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed deleting datasheet '" + cleanId + "': " + e.getMessage(), e);
        }
    }

    public synchronized DatasheetManifest exportDatasheet(String id, boolean redactSecrets) {
        String cleanId = validateId(id);
        DatasheetManifest manifest = cleanId.equals(activeId)
                ? persistActive()
                : readManifestFile(cleanId);
        return redactSecrets ? manifest.redactedCopy() : manifest;
    }

    public synchronized DatasheetManifest importDatasheet(
            DatasheetManifest incoming,
            boolean overwrite,
            boolean activate) {
        if (incoming == null) {
            throw new IllegalArgumentException("Datasheet manifest must not be null");
        }
        String cleanId = validateId(incoming.id());
        if (datasheetExists(cleanId) && !overwrite) {
            throw new IllegalArgumentException("Datasheet already exists: " + cleanId);
        }
        validateManifestGitRepoPaths(incoming);
        Path targetDir = dataDirFor(cleanId);
        String now = Instant.now().toString();
        DatasheetManifest normalized = incoming.toBuilder().id(cleanId).updatedAt(now).build();
        writeManifestFile(normalized, targetDir);
        if (activate) {
            if (cleanId.equals(activeId)) {
                hydrateManifest(normalized);
                return normalized;
            }
            return switchDatasheet(cleanId);
        }
        return normalized;
    }

    private DatasheetManifest captureActiveManifest() {
        Path dsDir = dataDirFor(activeId);
        List<DatasheetManifest.GitRepoSpec> repos = gitManager.listRepoEntries().entrySet().stream()
                .filter(e -> !CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(e.getKey()))
                .sorted(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER))
                .map(e -> {
                    Path abs = e.getValue().toAbsolutePath().normalize();
                    String rel = abs.startsWith(dsDir)
                            ? dsDir.relativize(abs).toString().replace('\\', '/')
                            : abs.toString();
                    return new DatasheetManifest.GitRepoSpec(e.getKey(), rel);
                })
                .toList();

        List<DatasourceConfig> sqlConfigs = catalog.listConfigs().stream()
                .map(cfg -> {
                    String portableUrl = DatasourceCatalog.relativizeSqliteJdbcUrl(cfg.jdbcUrl(), dsDir);
                    if (portableUrl.equals(cfg.jdbcUrl())) {
                        return cfg;
                    }
                    return new DatasourceConfig(
                            cfg.id(),
                            portableUrl,
                            cfg.username(),
                            cfg.password(),
                            cfg.driverClassName(),
                            cfg.readOnly(),
                            cfg.maxPoolSize(),
                            cfg.xaDataSourceClassName(),
                            cfg.xaProperties(),
                            cfg.autoIncludeTables(),
                            cfg.includedTables());
                })
                .toList();

        if (activeDefaultDatasourceId != null && !catalog.exists(activeDefaultDatasourceId)) {
            activeDefaultDatasourceId = null;
        }

        List<FileDatasourceConfig> fileConfigs = fileCatalog == null ? List.of() : fileCatalog.listConfigs().stream()
                .map(cfg -> {
                    String portablePath = FileDatasourceCatalog.relativizeFilePath(cfg.filePath(), dsDir);
                    if (portablePath.equals(cfg.filePath())) {
                        return cfg;
                    }
                    return cfg.withFilePath(portablePath);
                })
                .toList();

        return new DatasheetManifest(
                activeId,
                activeName,
                activeDescription,
                activeCreatedAt,
                activeUpdatedAt,
                sqlConfigs,
                restCatalog.listConfigs(),
                externalDsCatalog.listAll(),
                derivedCatalog.listConfigs(),
                repos,
                exposedResourceService.listAll(),
                hookRegistry.listAll(),
                endpointRegistry.listNonGitManaged(),
                cellRegistry.listPeersExcluding(config.cellId()),
                lookupRegistry != null ? lookupRegistry.listAll() : List.of(),
                List.copyOf(activeRenames),
                programmaticCatalog != null ? programmaticCatalog.listConfigs() : List.of(),
                activeDefaultDatasourceId,
                typeService != null ? typeService.listCustomTypeConfigs() : List.of(),
                typeService != null ? typeService.listColumnBindings() : List.of(),
                typeService != null ? typeService.listAutoGeneratedColumns() : List.of(),
                fileConfigs,
                formCatalog != null ? formCatalog.listForms() : List.of(),
                applicationCatalog != null ? applicationCatalog.listApplications() : List.of(),
                reportCatalog != null ? reportCatalog.listReports() : List.of(),
                activeCodeDir,
                updateCatalog != null ? updateCatalog.listConfigs() : List.of());
    }

    public synchronized void checkpointActiveDatasources() {
        for (DatasourceConfig sql : catalog.listConfigs()) {
            try {
                catalog.checkpointSqliteIfOpen(sql.id());
            } catch (Exception e) {
                log.debug("Failed checkpointing SQL datasource '{}' before packaging: {}", sql.id(), e.getMessage());
            }
        }
    }

    public synchronized boolean exists(String id) {
        return datasheetExists(validateId(id));
    }

    public synchronized List<String> listDatasheetIds() {
        return discoverDatasheetIds();
    }

    public synchronized DatasheetManifest readStoredManifest(String id) {
        String cleanId = validateId(id);
        return cleanId.equals(activeId)
                ? persistActive()
                : readManifestFile(cleanId);
    }

    public synchronized DatasheetManifest installRestoredDatasheet(
            Path stagingDir,
            DatasheetManifest finalManifest,
            Path customDataDir,
            boolean overwrite,
            boolean activate) {
        if (stagingDir == null || !Files.isDirectory(stagingDir)) {
            throw new IllegalArgumentException("Staging directory does not exist: " + stagingDir);
        }
        if (finalManifest == null) {
            throw new IllegalArgumentException("Final datasheet manifest must not be null");
        }
        String cleanId = validateId(finalManifest.id());
        boolean exists = datasheetExists(cleanId);
        if (exists && !overwrite) {
            throw new IllegalStateException("Datasheet already exists: " + cleanId);
        }
        validateManifestGitRepoPaths(finalManifest);

        Path targetDir = (customDataDir != null)
                ? resolveTargetCreateDir(cleanId, customDataDir)
                : dataDirFor(cleanId);
        Path defaultDir = defaultDataDirFor(cleanId);
        boolean replacingActive = cleanId.equals(activeId);
        DatasheetManifest previousActiveManifest = replacingActive ? persistActive() : null;
        if (replacingActive) {
            clearRuntimeRegistries();
        } else {
            persistActive();
        }

        Path parent = targetDir.getParent() != null ? targetDir.getParent() : datasheetsRoot();
        String suffix = java.util.UUID.randomUUID().toString().substring(0, 8);
        Path tempCopy = parent.resolve("." + cleanId + ".restore-staging-" + suffix);
        Path backupDir = parent.resolve("." + cleanId + ".restore-backup-" + suffix);
        DatasheetManifest normalized = finalManifest.toBuilder()
                .id(cleanId)
                .updatedAt(Instant.now().toString())
                .build();
        try {
            Files.createDirectories(parent);
            FileTreeSupport.copyDirectoryRecursively(stagingDir, tempCopy);
            writeManifestFile(normalized, tempCopy);
            boolean hadExisting = Files.exists(targetDir);
            if (hadExisting && overwrite) {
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
                if (replacingActive && previousActiveManifest != null) {
                    try {
                        hydrateManifest(previousActiveManifest);
                    } catch (Exception suppressed) {
                        moveErr.addSuppressed(suppressed);
                    }
                }
                throw moveErr;
            }
        } catch (IOException e) {
            FileTreeSupport.deleteDirectoryQuietly(tempCopy);
            if (replacingActive && previousActiveManifest != null && Files.exists(targetDir)) {
                try {
                    hydrateManifest(previousActiveManifest);
                } catch (Exception ignored) {
                }
            }
            throw new IllegalStateException("Failed installing restored datasheet '" + cleanId + "': " + e.getMessage(), e);
        }

        if (!targetDir.equals(defaultDir)) {
            registerCustomDataDir(cleanId, targetDir);
        } else if (customDataDir == null) {
            unregisterCustomDataDir(cleanId);
        }

        if (replacingActive) {
            hydrateManifest(normalized);
            writeActiveIdPointer(cleanId);
            return normalized;
        }
        if (activate) {
            return switchDatasheet(cleanId);
        }
        return normalized;
    }

    private void clearRuntimeRegistries() {
        if (sqlSessionManager != null) {
            sqlSessionManager.closeAll();
        }
        if (codeWorkspaceManager != null) {
            codeWorkspaceManager.deactivateWorkspace();
        }
        derivedDataService.clearMaterializedPools();
        derivedCatalog.clear();
        if (updateCatalog != null) {
            updateCatalog.clear();
        }
        exposedResourceService.clear();
        hookRegistry.clear();
        if (lookupRegistry != null) {
            lookupRegistry.clear();
        }
        if (typeService != null) {
            typeService.clearWorkspaceState();
        }
        endpointRegistry.clear();
        externalDsCatalog.clear();
        restCatalog.clear();
        if (programmaticDataService != null) {
            programmaticDataService.clearCache();
        }
        if (programmaticCatalog != null) {
            programmaticCatalog.clear();
        }
        if (fileDataService != null) {
            fileDataService.clearLocks();
        }
        if (fileCatalog != null) {
            fileCatalog.clear();
        }
        if (applicationCatalog != null) {
            applicationCatalog.clear();
        }
        if (reportCatalog != null) {
            reportCatalog.clear();
        }
        if (formCatalog != null) {
            formCatalog.clear();
        }
        catalog.clear();
        gitManager.clear();
        cellRegistry.clearNonSelf(config.cellId());
    }

    private void hydrateManifest(DatasheetManifest manifest) {
        clearRuntimeRegistries();

        this.activeId = manifest.id();
        this.activeName = manifest.name();
        this.activeDescription = manifest.description();
        this.activeDefaultDatasourceId = manifest.defaultDatasourceId();
        this.activeCodeDir = manifest.codeDir();
        this.activeCreatedAt = manifest.createdAt();
        this.activeUpdatedAt = (manifest.updatedAt() != null && !manifest.updatedAt().isBlank())
                ? manifest.updatedAt()
                : manifest.createdAt();
        this.activeRenames.clear();
        if (manifest.datasourceRenames() != null) {
            this.activeRenames.addAll(manifest.datasourceRenames());
        }

        Path dsDir = dataDirFor(manifest.id());
        try {
            Files.createDirectories(dsDir);
        } catch (IOException e) {
            log.warn("Failed ensuring directory {} for datasheet '{}': {}", dsDir, manifest.id(), e.getMessage());
        }
        applyDatasheetPaths(dsDir);

        for (CellRegistry.PeerCell peer : manifest.peers()) {
            if (peer == null || config.cellId().equals(peer.cellId())) {
                continue;
            }
            try {
                cellRegistry.register(peer.cellId(), peer.baseUrl());
            } catch (Exception e) {
                log.warn("Failed restoring peer '{}' in datasheet '{}': {}", peer.cellId(), manifest.id(), e.getMessage());
            }
        }

        Path cellBaseDir = config.dataDir().toAbsolutePath().normalize();
        for (DatasheetManifest.GitRepoSpec repo : manifest.gitRepos()) {
            if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(repo.name())) {
                continue;
            }
            try {
                Path repoPath = resolveSafeGitRepoPath(repo, dsDir, cellBaseDir);
                gitManager.registerOrInitRepo(repo.name(), repoPath);
            } catch (Exception e) {
                log.warn("Failed restoring Git repo '{}' in datasheet '{}': {}", repo.name(), manifest.id(), e.getMessage());
            }
        }

        if (codeWorkspaceManager != null) {
            try {
                codeWorkspaceManager.activateWorkspace(manifest.id(), resolveCodeDir(dsDir, manifest.codeDir()), manifest.codeDir());
                registerCanonicalCodeGitRepo();
            } catch (Exception e) {
                log.warn("Failed activating code workspace for datasheet '{}': {}", manifest.id(), e.getMessage());
            }
        }

        for (DatasourceConfig sql : manifest.sqlDatasources()) {
            try {
                catalog.register(sql);
            } catch (Exception e) {
                log.warn("Failed restoring SQL datasource '{}' in datasheet '{}': {}", sql.id(), manifest.id(), e.getMessage());
            }
        }

        for (RestDatasourceConfig rest : manifest.restDatasources()) {
            try {
                restCatalog.register(rest);
            } catch (Exception e) {
                log.warn("Failed restoring REST datasource '{}' in datasheet '{}': {}", rest.id(), manifest.id(), e.getMessage());
            }
        }

        for (ExternalDsConfig ds : manifest.dsDatasources()) {
            try {
                externalDsCatalog.register(ds);
            } catch (Exception e) {
                log.warn("Failed restoring ds:// datasource '{}' in datasheet '{}': {}", ds.id(), manifest.id(), e.getMessage());
            }
        }

        if (programmaticCatalog != null) {
            for (ProgrammaticDatasourceConfig prog : manifest.programmaticDatasources()) {
                try {
                    programmaticCatalog.register(prog);
                } catch (Exception e) {
                    log.warn("Failed restoring programmatic datasource '{}' in datasheet '{}': {}",
                            prog.id(), manifest.id(), e.getMessage());
                }
            }
        }

        if (fileCatalog != null) {
            for (FileDatasourceConfig fileCfg : manifest.fileDatasources()) {
                try {
                    fileCatalog.register(fileCfg);
                } catch (Exception e) {
                    log.warn("Failed restoring file datasource '{}' in datasheet '{}': {}",
                            fileCfg.id(), manifest.id(), e.getMessage());
                }
            }
        }

        // Register all derived configs first so chained dependencies resolve cleanly
        for (DerivedDatasourceConfig derived : manifest.derivedDatasources()) {
            derivedCatalog.register(derived);
        }
        for (DerivedDatasourceConfig derived : manifest.derivedDatasources()) {
            try {
                derivedDataService.createOrUpdate(derived, false);
            } catch (Exception e) {
                log.warn("Failed hydrating view '{}' in datasheet '{}': {}",
                        derived.id(), manifest.id(), e.getMessage());
                derivedCatalog.updateRefreshStatus(derived.id(), 0L, e.getMessage());
            }
        }

        if (updateCatalog != null) {
            for (UpdateConfig update : manifest.updates()) {
                updateCatalog.register(update);
            }
        }

        for (PluginHook hook : manifest.hooks()) {
            hookRegistry.register(hook);
        }

        if (lookupRegistry != null) {
            for (ColumnLookupConfig lookup : manifest.lookups()) {
                lookupRegistry.register(lookup);
            }
        }

        if (manifestLoader != null) {
            try {
                manifestLoader.loadAllRepos();
            } catch (Exception e) {
                log.warn("Failed loading Git endpoint manifests for datasheet '{}': {}", manifest.id(), e.getMessage());
            }
        }

        for (EndpointDefinition ep : manifest.endpoints()) {
            endpointRegistry.register(ep);
        }

        for (ExposedDatasourceResource res : manifest.exposedResources()) {
            exposedResourceService.restore(res);
        }

        if (typeService != null) {
            typeService.restoreWorkspaceState(
                    manifest.customTypes(),
                    manifest.columnTypes(),
                    manifest.autoGeneratedColumns());
        }
        if (formCatalog != null && !manifest.forms().isEmpty()) {
            try {
                if (formService != null) {
                    formService.saveForms(manifest.forms());
                } else {
                    for (FormDefinition f : manifest.forms()) {
                        formCatalog.register(f);
                    }
                }
            } catch (Exception e) {
                log.warn("Failed restoring forms in datasheet '{}': {}", manifest.id(), e.getMessage());
            }
        }
        if (reportCatalog != null && !manifest.reports().isEmpty()) {
            try {
                if (reportService != null) {
                    reportService.saveReports(manifest.reports());
                } else {
                    for (ReportDefinition r : manifest.reports()) {
                        reportCatalog.register(r);
                    }
                }
            } catch (Exception e) {
                log.warn("Failed restoring reports in datasheet '{}': {}", manifest.id(), e.getMessage());
            }
        }
        if (applicationCatalog != null && !manifest.applications().isEmpty()) {
            try {
                if (applicationService != null) {
                    applicationService.saveApplications(manifest.applications());
                } else {
                    for (ApplicationDefinition app : manifest.applications()) {
                        applicationCatalog.register(app);
                    }
                }
            } catch (Exception e) {
                log.warn("Failed restoring applications in datasheet '{}': {}", manifest.id(), e.getMessage());
            }
        }
        if (codeWorkspaceManager != null) {
            refreshWorkspaceSchemaStubs();
        }
    }

    /**
     * Installs a datasheet directory (typically extracted from a {@code .dsapp.zip} bundle)
     * as its own Datasheet workspace, ensuring {@code appToEnsure} is included in the manifest.
     */
    public synchronized DatasheetManifest installDatasheetFromDirectory(
            Path sourceDir,
            String targetDatasheetId,
            ApplicationDefinition appToEnsure,
            boolean overwrite,
            boolean activate) {
        if (sourceDir == null || !Files.isDirectory(sourceDir)) {
            throw new IllegalArgumentException("Source datasheet directory does not exist: " + sourceDir);
        }
        Path manifestFile = sourceDir.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            throw new IllegalArgumentException("Missing " + MANIFEST_FILE + " in " + sourceDir);
        }
        String cleanId = validateId(targetDatasheetId);
        boolean exists = datasheetExists(cleanId);
        if (exists && !overwrite) {
            throw new IllegalStateException("Datasheet already exists: " + cleanId);
        }

        DatasheetManifest incoming;
        try {
            incoming = JsonSupport.MAPPER.readValue(manifestFile.toFile(), DatasheetManifest.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed reading bundle datasheet manifest: " + e.getMessage(), e);
        }

        validateManifestGitRepoPaths(incoming);
        boolean replacingActive = cleanId.equals(activeId);
        if (!replacingActive) {
            persistActive();
        } else {
            clearRuntimeRegistries();
        }

        Path targetDir = dataDirFor(cleanId);
        Path parent = targetDir.getParent() != null ? targetDir.getParent() : datasheetsRoot();
        Path stagingDir = parent.resolve("." + cleanId + ".staging-" + java.util.UUID.randomUUID().toString().substring(0, 8));
        Path backupDir = parent.resolve("." + cleanId + ".backup-" + java.util.UUID.randomUUID().toString().substring(0, 8));
        List<ApplicationDefinition> apps = mergeApplicationIntoList(incoming.applications(), appToEnsure);
        DatasheetManifest normalized = incoming.toBuilder()
                .id(cleanId)
                .name(appToEnsure != null ? appToEnsure.name() : incoming.name())
                .description(appToEnsure != null && appToEnsure.description() != null ? appToEnsure.description() : incoming.description())
                .updatedAt(Instant.now().toString())
                .applications(apps)
                .build();
        try {
            Files.createDirectories(parent);
            FileTreeSupport.copyDirectoryRecursively(sourceDir, stagingDir);
            writeManifestFile(normalized, stagingDir);
            boolean hadExisting = Files.exists(targetDir);
            if (hadExisting && overwrite) {
                FileTreeSupport.moveAtomically(targetDir, backupDir);
            }
            try {
                FileTreeSupport.moveAtomically(stagingDir, targetDir);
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
            FileTreeSupport.deleteDirectoryQuietly(stagingDir);
            throw new IllegalStateException("Failed installing datasheet '" + cleanId + "': " + e.getMessage(), e);
        }

        if (activate) {
            if (replacingActive) {
                hydrateManifest(normalized);
                writeActiveIdPointer(cleanId);
                return normalized;
            }
            return switchDatasheet(cleanId);
        }
        if (replacingActive) {
            hydrateManifest(normalized);
            writeActiveIdPointer(cleanId);
        }
        return normalized;
    }

    /**
     * Merges a bundle's datasheet files and manifest definitions into the currently active workspace
     * without wiping unrelated existing datasources, forms, or applications.
     */
    public synchronized DatasheetManifest mergeDatasheetDirectory(
            Path sourceDir,
            DatasheetManifest incoming,
            boolean overwrite,
            ApplicationDefinition appToEnsure) {
        if (applicationCatalog != null && appToEnsure != null
                && applicationCatalog.contains(appToEnsure.id()) && !overwrite) {
            throw new IllegalStateException("Application already exists: " + appToEnsure.id());
        }

        Path activeDir = dataDirFor(activeId);
        if (sourceDir != null && Files.isDirectory(sourceDir)) {
            for (String sub : List.of("db", "files", "repos", "derived", "migrations", "code")) {
                Path srcSub = sourceDir.resolve(sub);
                if (Files.isDirectory(srcSub)) {
                    try {
                        Path destSub = "code".equals(sub) ? resolveActiveCodeDir(activeDir) : activeDir.resolve(sub);
                        copyDirectoryMerging(srcSub, destSub, overwrite);
                        if ("code".equals(sub) && codeWorkspaceManager != null) {
                            codeWorkspaceManager.build("all", false);
                            registerCanonicalCodeGitRepo();
                        }
                    } catch (IOException e) {
                        throw new IllegalStateException(
                                "Failed copying bundle '" + sub + "' assets into active workspace: " + e.getMessage(), e);
                    }
                }
            }
        }

        if (incoming != null) {
            mergeIncomingManifestEntries(incoming, activeDir, overwrite);
        }

        if (appToEnsure != null && applicationService != null) {
            applicationService.saveApplication(appToEnsure);
        } else if (appToEnsure != null && applicationCatalog != null) {
            applicationCatalog.register(appToEnsure);
        }
        return persistActive();
    }

    private void mergeIncomingManifestEntries(DatasheetManifest incoming, Path dsDir, boolean overwrite) {
        Path cellBaseDir = config.dataDir().toAbsolutePath().normalize();
        Set<String> existingPeerIds = new LinkedHashSet<>();
        for (CellRegistry.PeerCell p : cellRegistry.listPeers()) {
            existingPeerIds.add(p.cellId().toLowerCase(Locale.ROOT));
        }
        for (CellRegistry.PeerCell peer : incoming.peers()) {
            if (overwrite || !existingPeerIds.contains(peer.cellId().toLowerCase(Locale.ROOT))) {
                try {
                    cellRegistry.register(peer.cellId(), peer.baseUrl());
                } catch (Exception e) {
                    log.warn("Failed merging peer '{}' during app deployment: {}", peer.cellId(), e.getMessage());
                }
            }
        }

        Set<String> existingRepos = gitManager.listRepositories().stream()
                .map(r -> r.toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toSet());
        for (DatasheetManifest.GitRepoSpec repo : incoming.gitRepos()) {
            if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(repo.name())) {
                continue;
            }
            if (!overwrite && existingRepos.contains(repo.name().toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                Path repoPath = resolveSafeGitRepoPath(repo, dsDir, cellBaseDir);
                gitManager.registerOrInitRepo(repo.name(), repoPath);
            } catch (Exception e) {
                log.warn("Failed merging Git repo '{}' during app deployment: {}", repo.name(), e.getMessage());
            }
        }

        for (DatasourceConfig sql : incoming.sqlDatasources()) {
            if (overwrite || !catalog.existsIgnoreCase(sql.id())) {
                try {
                    catalog.register(sql);
                } catch (Exception e) {
                    log.warn("Failed merging SQL datasource '{}' during app deployment: {}", sql.id(), e.getMessage());
                }
            }
        }

        for (RestDatasourceConfig rest : incoming.restDatasources()) {
            if (overwrite || !restCatalog.contains(rest.id())) {
                try {
                    restCatalog.register(rest);
                } catch (Exception e) {
                    log.warn("Failed merging REST datasource '{}' during app deployment: {}", rest.id(), e.getMessage());
                }
            }
        }

        for (ExternalDsConfig ds : incoming.dsDatasources()) {
            if (overwrite || !externalDsCatalog.contains(ds.id())) {
                try {
                    externalDsCatalog.register(ds);
                } catch (Exception e) {
                    log.warn("Failed merging ds:// datasource '{}' during app deployment: {}", ds.id(), e.getMessage());
                }
            }
        }

        if (programmaticCatalog != null) {
            for (ProgrammaticDatasourceConfig prog : incoming.programmaticDatasources()) {
                if (overwrite || !programmaticCatalog.contains(prog.id())) {
                    try {
                        programmaticCatalog.register(prog);
                    } catch (Exception e) {
                        log.warn("Failed merging programmatic datasource '{}' during app deployment: {}", prog.id(), e.getMessage());
                    }
                }
            }
        }

        if (fileCatalog != null) {
            for (FileDatasourceConfig fileCfg : incoming.fileDatasources()) {
                if (overwrite || !fileCatalog.contains(fileCfg.id())) {
                    try {
                        fileCatalog.register(fileCfg);
                    } catch (Exception e) {
                        log.warn("Failed merging file datasource '{}' during app deployment: {}", fileCfg.id(), e.getMessage());
                    }
                }
            }
        }

        List<DerivedDatasourceConfig> derivedToCreate = new ArrayList<>();
        for (DerivedDatasourceConfig derived : incoming.derivedDatasources()) {
            if (overwrite || !derivedCatalog.contains(derived.id())) {
                derivedCatalog.register(derived);
                derivedToCreate.add(derived);
            }
        }
        for (DerivedDatasourceConfig derived : derivedToCreate) {
            try {
                derivedDataService.createOrUpdate(derived, false);
            } catch (Exception e) {
                log.warn("Failed hydrating merged view '{}': {}", derived.id(), e.getMessage());
                derivedCatalog.updateRefreshStatus(derived.id(), 0L, e.getMessage());
            }
        }

        if (updateCatalog != null) {
            for (UpdateConfig update : incoming.updates()) {
                if (overwrite || !updateCatalog.contains(update.id())) {
                    updateCatalog.register(update);
                }
            }
        }

        Set<String> existingHookIds = hookRegistry.listAll().stream()
                .map(PluginHook::hookId)
                .collect(java.util.stream.Collectors.toSet());
        for (PluginHook hook : incoming.hooks()) {
            if (overwrite || !existingHookIds.contains(hook.hookId())) {
                hookRegistry.register(hook);
            }
        }

        if (lookupRegistry != null) {
            for (ColumnLookupConfig lookup : incoming.lookups()) {
                if (overwrite || lookupRegistry.find(lookup.datasourceId(), lookup.tableName(), lookup.columnName()).isEmpty()) {
                    lookupRegistry.register(lookup);
                }
            }
        }

        if (manifestLoader != null) {
            try {
                manifestLoader.loadAllRepos();
            } catch (Exception e) {
                log.warn("Failed reloading Git endpoint manifests during app deployment: {}", e.getMessage());
            }
        }

        for (EndpointDefinition ep : incoming.endpoints()) {
            if (overwrite || endpointRegistry.findById(ep.endpointId()).isEmpty()) {
                endpointRegistry.register(ep);
            }
        }

        Set<String> existingExposed = exposedResourceService.listAll().stream()
                .map(r -> r.resourceName().toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toSet());
        for (ExposedDatasourceResource res : incoming.exposedResources()) {
            if (overwrite || !existingExposed.contains(res.resourceName().toLowerCase(Locale.ROOT))) {
                exposedResourceService.restore(res);
            }
        }

        if (typeService != null) {
            typeService.mergeWorkspaceState(
                    incoming.customTypes(),
                    incoming.columnTypes(),
                    incoming.autoGeneratedColumns(),
                    overwrite);
        }

        if (formCatalog != null && !incoming.forms().isEmpty()) {
            List<FormDefinition> formsToSave = new ArrayList<>();
            for (FormDefinition f : incoming.forms()) {
                if (overwrite || !formCatalog.contains(f.id())) {
                    formsToSave.add(f);
                }
            }
            if (!formsToSave.isEmpty()) {
                if (formService != null) {
                    formService.saveForms(formsToSave);
                } else {
                    for (FormDefinition f : formsToSave) {
                        formCatalog.register(f);
                    }
                }
            }
        }
        if (reportCatalog != null && !incoming.reports().isEmpty()) {
            List<ReportDefinition> reportsToSave = new ArrayList<>();
            for (ReportDefinition r : incoming.reports()) {
                if (overwrite || !reportCatalog.contains(r.id())) {
                    reportsToSave.add(r);
                }
            }
            if (!reportsToSave.isEmpty()) {
                if (reportService != null) {
                    reportService.saveReports(reportsToSave);
                } else {
                    for (ReportDefinition r : reportsToSave) {
                        reportCatalog.register(r);
                    }
                }
            }
        }
    }

    private static List<ApplicationDefinition> mergeApplicationIntoList(
            List<ApplicationDefinition> existing,
            ApplicationDefinition appToEnsure) {
        if (appToEnsure == null) {
            return existing == null ? List.of() : existing;
        }
        List<ApplicationDefinition> out = new ArrayList<>();
        if (existing != null) {
            for (ApplicationDefinition item : existing) {
                if (item != null && !item.id().equalsIgnoreCase(appToEnsure.id())) {
                    out.add(item);
                }
            }
        }
        out.add(appToEnsure);
        return out;
    }

    private static void copyDirectoryMerging(Path source, Path target, boolean overwrite) throws IOException {
        Path srcAbs = source.toAbsolutePath().normalize();
        Path dstAbs = target.toAbsolutePath().normalize();
        try (Stream<Path> walk = Files.walk(srcAbs)) {
            for (Path srcPath : walk.toList()) {
                Path fileName = srcPath.getFileName();
                if (fileName != null && ".DS_Store".equals(fileName.toString())) {
                    continue;
                }
                Path destPath = dstAbs.resolve(srcAbs.relativize(srcPath));
                if (Files.isDirectory(srcPath)) {
                    Files.createDirectories(destPath);
                } else if (overwrite || !Files.exists(destPath)) {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent());
                    }
                    Files.copy(srcPath, destPath, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    public synchronized Map<String, Object> renameDatasource(String kindHint, String oldId, String newId) throws Exception {
        if (oldId == null || oldId.isBlank()) {
            throw new IllegalArgumentException("Source datasource id must not be blank");
        }
        if (newId == null || newId.isBlank()) {
            throw new IllegalArgumentException("New datasource id must not be blank");
        }
        String kind = resolveRenameKind(kindHint, oldId);
        String cleanNew = validateNewDatasourceName(kind, newId);

        String oldCanonicalDs;
        String newCanonicalDs;
        String oldRecordId;
        String newRecordId;
        String oldViewName = null;
        String newViewName = null;
        String oldUpdateName = null;
        String newUpdateName = null;
        String oldRepoName = null;
        String newRepoName = null;

        switch (kind) {
            case "SQL" -> {
                String actualOld = catalog.listConfigs().stream()
                        .map(DatasourceConfig::id)
                        .filter(id -> id.equalsIgnoreCase(oldId.trim()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Unknown SQL datasource: " + oldId));
                if (actualOld.equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "SQL",
                            "oldId", actualOld,
                            "newId", cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                catalog.rename(actualOld, cleanNew);
                if (migrationService != null) {
                    migrationService.renameDatasourceMigrations(actualOld, cleanNew);
                }
                if (actualOld.equals(activeDefaultDatasourceId)) {
                    activeDefaultDatasourceId = cleanNew;
                }
                oldCanonicalDs = actualOld;
                newCanonicalDs = cleanNew;
                oldRecordId = actualOld;
                newRecordId = cleanNew;
            }
            case "REST" -> {
                var oldCfg = restCatalog.get(oldId);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "REST",
                            "oldId", "rest:" + oldCfg.id(),
                            "newId", "rest:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = restCatalog.rename(oldCfg.id(), cleanNew);
                oldCanonicalDs = "rest:" + oldCfg.id();
                newCanonicalDs = "rest:" + newCfg.id();
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            case "DS" -> {
                var oldCfg = externalDsCatalog.get(oldId);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "DS",
                            "oldId", oldCfg.fullDatasourceId(),
                            "newId", "ds:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = externalDsCatalog.rename(oldCfg.id(), cleanNew);
                oldCanonicalDs = oldCfg.fullDatasourceId();
                newCanonicalDs = newCfg.fullDatasourceId();
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            case "VIEW" -> {
                String bareOld = stripViewPrefix(oldId);
                var oldCfg = derivedCatalog.get(bareOld);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "VIEW",
                            "oldId", "views/" + oldCfg.id(),
                            "newId", "views/" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = derivedDataService.rename(oldCfg.id(), cleanNew);
                oldViewName = oldCfg.id();
                newViewName = newCfg.id();
                oldCanonicalDs = DerivedDatasourceConfig.DATASOURCE_ID;
                newCanonicalDs = DerivedDatasourceConfig.DATASOURCE_ID;
                oldRecordId = "views/" + oldCfg.id();
                newRecordId = "views/" + newCfg.id();
            }
            case "UPDATE" -> {
                if (updateCatalog == null || updateService == null) {
                    throw new IllegalStateException("Update catalog is unavailable");
                }
                String bareOld = stripUpdatePrefix(oldId);
                var oldCfg = updateCatalog.get(bareOld);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "UPDATE",
                            "oldId", "updates/" + oldCfg.id(),
                            "newId", "updates/" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = updateService.rename(oldCfg.id(), cleanNew);
                oldUpdateName = oldCfg.id();
                newUpdateName = newCfg.id();
                oldCanonicalDs = UpdateConfig.DATASOURCE_ID;
                newCanonicalDs = UpdateConfig.DATASOURCE_ID;
                oldRecordId = "updates/" + oldCfg.id();
                newRecordId = "updates/" + newCfg.id();
            }
            case "GIT" -> {
                String bareOld = GitRepositoryManager.normalizeRepoName(oldId);
                String actualOld = gitManager.listRepositories().stream()
                        .filter(r -> r.equalsIgnoreCase(bareOld))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Unknown Git repository: " + oldId));
                if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(actualOld)) {
                    throw new IllegalArgumentException("Cannot rename the canonical 'code' repository");
                }
                if (actualOld.equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "GIT",
                            "oldId", "git:" + actualOld,
                            "newId", "git:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                gitManager.renameRepository(actualOld, cleanNew, dataDirFor(activeId).resolve("repos"));
                oldRepoName = actualOld;
                newRepoName = cleanNew;
                oldCanonicalDs = "git:" + actualOld;
                newCanonicalDs = "git:" + cleanNew;
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            case "PROGRAMMATIC" -> {
                if (programmaticCatalog == null) {
                    throw new IllegalStateException("Programmatic datasource catalog is unavailable");
                }
                var oldCfg = programmaticCatalog.get(oldId);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "PROGRAMMATIC",
                            "oldId", oldCfg.fullDatasourceId(),
                            "newId", "prog:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = programmaticCatalog.rename(oldCfg.id(), cleanNew);
                if (programmaticDataService != null) {
                    programmaticDataService.invalidateCache(oldCfg.id());
                    programmaticDataService.invalidateCache(newCfg.id());
                }
                oldCanonicalDs = oldCfg.fullDatasourceId();
                newCanonicalDs = newCfg.fullDatasourceId();
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            case "FILE" -> {
                if (fileCatalog == null) {
                    throw new IllegalStateException("File datasource catalog is unavailable");
                }
                var oldCfg = fileCatalog.get(oldId);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "FILE",
                            "oldId", oldCfg.fullDatasourceId(),
                            "newId", "file:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = fileCatalog.rename(oldCfg.id(), cleanNew);
                oldCanonicalDs = oldCfg.fullDatasourceId();
                newCanonicalDs = newCfg.fullDatasourceId();
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            default -> throw new IllegalArgumentException("Unsupported datasource kind for rename: " + kind);
        }

        boolean isView = "VIEW".equals(kind);
        boolean isUpdate = "UPDATE".equals(kind);
        boolean isGit = "GIT".equals(kind);

        int updatedViews = isUpdate ? 0 : DatasourceRenameSupport.updateDerivedReferences(
                derivedCatalog, kind, oldCanonicalDs, newCanonicalDs, oldViewName, newViewName);
        int updatedUpdates = isUpdate ? 0 : DatasourceRenameSupport.updateUpdateReferences(
                updateCatalog, kind, oldCanonicalDs, newCanonicalDs, oldViewName, newViewName);
        int updatedResources = isUpdate ? 0 : (isView
                ? exposedResourceService.renameViewReferences(oldViewName, newViewName)
                : exposedResourceService.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs));
        int updatedHooks = isUpdate ? 0 : (isView
                ? hookRegistry.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? hookRegistry.renameGitRepoReferences(oldRepoName, newRepoName)
                        : hookRegistry.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedLookups = (isUpdate || lookupRegistry == null) ? 0 : (isView
                ? lookupRegistry.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? lookupRegistry.renameGitRepoReferences(oldRepoName, newRepoName)
                        : lookupRegistry.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedEndpoints = isUpdate ? 0 : (isView
                ? endpointRegistry.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? endpointRegistry.renameGitRepoReferences(oldRepoName, newRepoName)
                        : endpointRegistry.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedGitManifests = isUpdate ? 0 : DatasourceRenameSupport.updateGitEndpointManifests(
                gitManager, manifestLoader, kind, oldCanonicalDs, newCanonicalDs, oldViewName, newViewName);
        int updatedTypeBindings = (isUpdate || typeService == null) ? 0 : (isView
                ? typeService.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? typeService.renameGitRepoReferences(oldRepoName, newRepoName)
                        : typeService.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedForms = formService == null ? 0 : (isUpdate
                ? formService.renameUpdateReferences(oldUpdateName, newUpdateName)
                : (isView
                        ? formService.renameViewReferences(oldViewName, newViewName)
                        : (isGit
                                ? formService.renameGitRepoReferences(oldRepoName, newRepoName)
                                : formService.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs))));
        int updatedReports = (isUpdate || reportService == null) ? 0 : (isView
                ? reportService.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? reportService.renameGitRepoReferences(oldRepoName, newRepoName)
                        : reportService.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));

        DatasourceRenameRecord record = recordDatasourceRename(kind, oldRecordId, newRecordId);
        persistActive();

        int totalUpdated = updatedViews + updatedUpdates + updatedResources + updatedHooks + updatedLookups
                + updatedEndpoints + updatedGitManifests + updatedTypeBindings + updatedForms + updatedReports;
        Map<String, Object> refBreakdown = new LinkedHashMap<>();
        refBreakdown.put("views", updatedViews);
        refBreakdown.put("updates", updatedUpdates);
        refBreakdown.put("exposedResources", updatedResources);
        refBreakdown.put("hooks", updatedHooks);
        refBreakdown.put("lookups", updatedLookups);
        refBreakdown.put("endpoints", updatedEndpoints);
        refBreakdown.put("gitEndpointManifests", updatedGitManifests);
        refBreakdown.put("typeBindings", updatedTypeBindings);
        refBreakdown.put("forms", updatedForms);
        refBreakdown.put("reports", updatedReports);
        refBreakdown.put("total", totalUpdated);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "renamed");
        out.put("kind", kind);
        out.put("oldId", oldRecordId);
        out.put("newId", newRecordId);
        out.put("bareOldId", isView ? oldViewName : (isUpdate ? oldUpdateName : (isGit ? oldRepoName : stripKindPrefix(kind, oldRecordId))));
        out.put("bareNewId", isUpdate ? newUpdateName : cleanNew);
        out.put("datasourceId", isView ? DerivedDatasourceConfig.DATASOURCE_ID : (isUpdate ? UpdateConfig.DATASOURCE_ID : newCanonicalDs));
        out.put("renamedAt", record.renamedAt());
        out.put("updatedReferences", refBreakdown);
        out.put("record", record);
        return out;
    }

    public synchronized void updateDefaultDatasourceIfMatches(String oldDatasourceId, String newDatasourceId) {
        if (activeDefaultDatasourceId != null && oldDatasourceId != null
                && activeDefaultDatasourceId.equalsIgnoreCase(oldDatasourceId.trim())) {
            activeDefaultDatasourceId = newDatasourceId;
        }
    }

    public synchronized List<DatasourceRenameRecord> listDatasourceRenames() {
        return List.copyOf(activeRenames);
    }

    public synchronized void clearRenameRecord(String kind, String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        String normKind = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        String needle = normalizeComparableId(normKind, id);
        boolean removed = activeRenames.removeIf(r ->
                (normKind.isEmpty() || r.kind().equalsIgnoreCase(normKind))
                        && normalizeComparableId(r.kind(), r.oldId()).equalsIgnoreCase(needle));
        if (removed) {
            persistActive();
        }
    }

    public synchronized Optional<DatasourceRenameRecord> findDatasourceRename(String kind, String requestedId) {
        if (requestedId == null || requestedId.isBlank()) {
            return Optional.empty();
        }
        String normKind = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        String needle = normalizeComparableId(normKind, requestedId);
        if (isCurrentlyActive(normKind, requestedId)) {
            return Optional.empty();
        }
        for (int i = activeRenames.size() - 1; i >= 0; i--) {
            DatasourceRenameRecord rec = activeRenames.get(i);
            if ((normKind.isEmpty() || rec.kind().equalsIgnoreCase(normKind))
                    && normalizeComparableId(rec.kind(), rec.oldId()).equalsIgnoreCase(needle)) {
                return Optional.of(rec);
            }
        }
        return Optional.empty();
    }

    public synchronized Optional<DatasourceRenameRecord> findDatasourceRenameAnyKind(String requestedId) {
        if (requestedId == null || requestedId.isBlank()) {
            return Optional.empty();
        }
        String trimmed = requestedId.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("rest:")) {
            return findDatasourceRename("REST", trimmed);
        }
        if (lower.startsWith("ds:")) {
            return findDatasourceRename("DS", trimmed);
        }
        if (lower.startsWith("git:")) {
            return findDatasourceRename("GIT", trimmed);
        }
        if (lower.startsWith("views/") || lower.startsWith("views:")) {
            return findDatasourceRename("VIEW", trimmed);
        }
        if (lower.startsWith("updates/") || lower.startsWith("updates:")) {
            return findDatasourceRename("UPDATE", trimmed);
        }
        if (lower.startsWith("prog:")) {
            return findDatasourceRename("PROGRAMMATIC", trimmed);
        }
        if (lower.startsWith("file:")) {
            return findDatasourceRename("FILE", trimmed);
        }
        for (String candidateKind : List.of("SQL", "REST", "DS", "PROGRAMMATIC", "FILE", "VIEW", "UPDATE", "GIT")) {
            Optional<DatasourceRenameRecord> found = findDatasourceRename(candidateKind, trimmed);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private DatasourceRenameRecord recordDatasourceRename(String kind, String oldId, String newId) {
        String now = Instant.now().toString();
        String normNew = normalizeComparableId(kind, newId);
        String normOld = normalizeComparableId(kind, oldId);

        // If a previously retired name is now active again, drop the obsolete rename entry
        activeRenames.removeIf(r -> r.kind().equalsIgnoreCase(kind)
                && normalizeComparableId(kind, r.oldId()).equalsIgnoreCase(normNew));

        // Collapse chained renames (A -> B, then B -> C becomes A -> C, B -> C)
        for (int i = 0; i < activeRenames.size(); i++) {
            DatasourceRenameRecord existing = activeRenames.get(i);
            if (existing.kind().equalsIgnoreCase(kind)
                    && normalizeComparableId(kind, existing.newId()).equalsIgnoreCase(normOld)) {
                activeRenames.set(i, new DatasourceRenameRecord(kind, existing.oldId(), newId, now));
            }
        }

        // Remove any previous entry with the same oldId to avoid duplicates
        activeRenames.removeIf(r -> r.kind().equalsIgnoreCase(kind)
                && normalizeComparableId(kind, r.oldId()).equalsIgnoreCase(normOld));

        DatasourceRenameRecord created = new DatasourceRenameRecord(kind, oldId, newId, now);
        activeRenames.add(created);
        return created;
    }

    private boolean isCurrentlyActive(String kind, String requestedId) {
        if (requestedId == null) {
            return false;
        }
        return switch (kind) {
            case "SQL" -> catalog.existsIgnoreCase(requestedId);
            case "REST" -> restCatalog.contains(requestedId);
            case "DS" -> externalDsCatalog.contains(requestedId);
            case "VIEW" -> derivedCatalog.contains(stripViewPrefix(requestedId));
            case "UPDATE" -> updateCatalog != null && updateCatalog.contains(stripUpdatePrefix(requestedId));
            case "PROGRAMMATIC" -> programmaticCatalog != null && programmaticCatalog.contains(requestedId);
            case "FILE" -> fileCatalog != null && fileCatalog.contains(requestedId);
            case "GIT" -> gitManager.listRepositories().stream()
                    .anyMatch(r -> r.equalsIgnoreCase(GitRepositoryManager.normalizeRepoName(requestedId)));
            default -> false;
        };
    }

    private String resolveRenameKind(String kindHint, String oldId) {
        if (kindHint != null && !kindHint.isBlank()) {
            String upper = kindHint.trim().toUpperCase(Locale.ROOT);
            return switch (upper) {
                case "SQL", "JDBC" -> "SQL";
                case "REST" -> "REST";
                case "DS", "EXTERNAL_DS" -> "DS";
                case "VIEW", "DERIVED", "VIEWS" -> "VIEW";
                case "UPDATE", "UPDATES" -> "UPDATE";
                case "PROGRAMMATIC", "PROG" -> "PROGRAMMATIC";
                case "FILE", "CSV", "TXT", "TEXT", "EXCEL", "XLS", "XLSX" -> "FILE";
                case "GIT" -> "GIT";
                default -> throw new IllegalArgumentException("Unknown datasource kind: " + kindHint);
            };
        }
        String trimmed = oldId.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("rest:")) return "REST";
        if (lower.startsWith("ds:")) return "DS";
        if (lower.startsWith("git:")) return "GIT";
        if (lower.startsWith("prog:")) return "PROGRAMMATIC";
        if (lower.startsWith("file:")) return "FILE";
        if (lower.startsWith("views/") || lower.startsWith("views:")) return "VIEW";
        if (lower.startsWith("updates/") || lower.startsWith("updates:")) return "UPDATE";
        if (catalog.existsIgnoreCase(trimmed)) return "SQL";
        if (restCatalog.contains(trimmed)) return "REST";
        if (externalDsCatalog.contains(trimmed)) return "DS";
        if (programmaticCatalog != null && programmaticCatalog.contains(trimmed)) return "PROGRAMMATIC";
        if (fileCatalog != null && fileCatalog.contains(trimmed)) return "FILE";
        if (derivedCatalog.contains(trimmed)) return "VIEW";
        if (updateCatalog != null && updateCatalog.contains(trimmed)) return "UPDATE";
        if (gitManager.listRepositories().stream().anyMatch(r -> r.equalsIgnoreCase(trimmed))) return "GIT";
        throw new IllegalArgumentException("Datasource not found: " + oldId);
    }

    private static String validateNewDatasourceName(String kind, String rawNewId) {
        String clean = switch (kind) {
            case "REST" -> RestDatasourceCatalog.normalizeId(rawNewId);
            case "DS" -> ExternalDsCatalog.normalizeId(rawNewId);
            case "PROGRAMMATIC" -> ProgrammaticDatasourceCatalog.normalizeId(rawNewId);
            case "FILE" -> FileDatasourceCatalog.normalizeId(rawNewId);
            case "GIT" -> GitRepositoryManager.normalizeRepoName(rawNewId);
            case "VIEW" -> stripViewPrefix(rawNewId);
            case "UPDATE" -> stripUpdatePrefix(rawNewId);
            default -> rawNewId.trim();
        };
        if (clean.isBlank() || !SAFE_ID.matcher(clean).matches()) {
            throw new IllegalArgumentException("Invalid datasource name: " + rawNewId);
        }
        if ("SQL".equals(kind) && ("views".equalsIgnoreCase(clean) || "updates".equalsIgnoreCase(clean) || "cell:system".equalsIgnoreCase(clean))) {
            throw new IllegalArgumentException("Reserved datasource id: " + clean);
        }
        return clean;
    }

    private static String stripViewPrefix(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("views/")) {
            return trimmed.substring("views/".length()).trim();
        }
        if (lower.startsWith("views:")) {
            return trimmed.substring("views:".length()).trim();
        }
        return trimmed;
    }

    private static String stripUpdatePrefix(String id) {
        if (id == null) {
            return "";
        }
        String trimmed = id.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("updates/")) {
            return trimmed.substring("updates/".length()).trim();
        }
        if (lower.startsWith("updates:")) {
            return trimmed.substring("updates:".length()).trim();
        }
        return trimmed;
    }

    private static String stripKindPrefix(String kind, String id) {
        return normalizeComparableId(kind, id);
    }

    private static String normalizeComparableId(String kind, String id) {
        if (id == null) {
            return "";
        }
        return switch (kind) {
            case "REST" -> RestDatasourceCatalog.normalizeId(id);
            case "DS" -> ExternalDsCatalog.normalizeId(id);
            case "PROGRAMMATIC" -> ProgrammaticDatasourceCatalog.normalizeId(id);
            case "FILE" -> FileDatasourceCatalog.normalizeId(id);
            case "GIT" -> GitRepositoryManager.normalizeRepoName(id);
            case "VIEW" -> stripViewPrefix(id);
            case "UPDATE" -> stripUpdatePrefix(id);
            default -> id.trim();
        };
    }

    private static void validateManifestGitRepoPaths(DatasheetManifest manifest) {
        if (manifest == null || manifest.gitRepos() == null) {
            return;
        }
        for (DatasheetManifest.GitRepoSpec repo : manifest.gitRepos()) {
            if (repo == null || repo.relativePath() == null || repo.relativePath().isBlank()) {
                throw new IllegalArgumentException("Git repository relativePath must not be blank");
            }
            String rel = repo.relativePath().replace('\\', '/').trim();
            if (rel.startsWith("/") || Path.of(repo.relativePath()).isAbsolute()) {
                throw new IllegalArgumentException("Git repository relativePath must be relative: " + repo.relativePath());
            }
            for (String seg : rel.split("/")) {
                if ("..".equals(seg)) {
                    throw new IllegalArgumentException("Git repository relativePath must not contain '..': " + repo.relativePath());
                }
            }
        }
    }

    private static Path resolveSafeGitRepoPath(DatasheetManifest.GitRepoSpec repo, Path dsDir, Path cellBaseDir) {
        if (repo == null || repo.relativePath() == null || repo.relativePath().isBlank()) {
            throw new IllegalArgumentException("Git repository path must not be blank");
        }
        Path rawPath = Path.of(repo.relativePath());
        if (rawPath.isAbsolute()) {
            return rawPath.normalize();
        }
        Path dsNorm = dsDir.toAbsolutePath().normalize();
        Path dsCandidate = dsNorm.resolve(rawPath).normalize();
        if (!dsCandidate.startsWith(dsNorm)) {
            throw new SecurityException("Blocked unsafe Git repository path outside datasheet directory: " + repo.relativePath());
        }
        Path cellNorm = cellBaseDir.toAbsolutePath().normalize();
        Path legacyCandidate = cellNorm.resolve(rawPath).normalize();
        if (!Files.exists(dsCandidate) && legacyCandidate.startsWith(cellNorm) && Files.exists(legacyCandidate)) {
            return legacyCandidate;
        }
        return dsCandidate;
    }

    private void applyDatasheetPaths(Path dsDir) {
        catalog.setSqliteBaseDir(dsDir);
        derivedDataService.setStorageDir(dsDir.resolve("derived"));
        if (fileCatalog != null) {
            fileCatalog.setBaseDir(dsDir);
        }
        if (migrationService != null) {
            migrationService.setMigrationsRoot(dsDir.resolve("migrations"));
        }
    }

    private void cloneDatasheetFiles(
            DatasheetManifest sourceManifest,
            Path sourceDir,
            Path targetDir,
            Path targetCodeDir) {
        Path srcCodeDir = resolveCodeDir(sourceDir, sourceManifest.codeDir());
        if (Files.isDirectory(srcCodeDir)) {
            try {
                copyCodeDirectoryFiltered(srcCodeDir, targetCodeDir);
                Path srcGit = srcCodeDir.resolve(".git");
                if (Files.isDirectory(srcGit)) {
                    copyDirectoryRecursively(srcGit, targetCodeDir.resolve(".git"));
                }
            } catch (IOException e) {
                throw new IllegalStateException("Failed cloning code workspace: " + e.getMessage(), e);
            }
        }
        for (DatasourceConfig sql : sourceManifest.sqlDatasources()) {
            DatasourceCatalog.resolveSqliteFilePath(sql.jdbcUrl(), sourceDir).ifPresent(srcDb -> {
                if (srcDb.startsWith(sourceDir) && Files.isRegularFile(srcDb)) {
                    catalog.checkpointSqliteIfOpen(sql.id());
                    Path rel = sourceDir.relativize(srcDb);
                    Path destDb = targetDir.resolve(rel);
                    try {
                        if (destDb.getParent() != null) {
                            Files.createDirectories(destDb.getParent());
                        }
                        Files.copy(srcDb, destDb, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        throw new IllegalStateException(
                                "Failed cloning SQLite database '" + sql.id() + "' to " + destDb + ": " + e.getMessage(), e);
                    }
                }
            });
        }

        for (DatasheetManifest.GitRepoSpec repo : sourceManifest.gitRepos()) {
            Path raw = Path.of(repo.relativePath());
            if (!raw.isAbsolute()) {
                Path srcRepo = sourceDir.resolve(raw).normalize();
                if (srcRepo.startsWith(sourceDir) && Files.isDirectory(srcRepo)) {
                    Path destRepo = targetDir.resolve(raw).normalize();
                    try {
                        copyDirectoryRecursively(srcRepo, destRepo);
                    } catch (IOException e) {
                        throw new IllegalStateException(
                                "Failed cloning Git repository '" + repo.name() + "' to " + destRepo + ": " + e.getMessage(), e);
                    }
                }
            }
        }

        Path srcDerived = sourceDir.resolve("derived");
        if (Files.isDirectory(srcDerived)) {
            try {
                copyDirectoryRecursively(srcDerived, targetDir.resolve("derived"));
            } catch (IOException e) {
                throw new IllegalStateException("Failed cloning derived storage: " + e.getMessage(), e);
            }
        }

        Path srcMigrations = sourceDir.resolve("migrations");
        if (Files.isDirectory(srcMigrations)) {
            try {
                copyDirectoryRecursively(srcMigrations, targetDir.resolve("migrations"));
            } catch (IOException e) {
                throw new IllegalStateException("Failed cloning migrations storage: " + e.getMessage(), e);
            }
        }

        Path srcNorm = sourceDir.toAbsolutePath().normalize();
        for (FileDatasourceConfig fileCfg : sourceManifest.fileDatasources()) {
            String raw = fileCfg.filePath();
            if (raw == null || raw.isBlank() || raw.contains("${")) {
                continue;
            }
            Path p = Path.of(raw);
            Path srcFile = p.isAbsolute() ? p.normalize() : srcNorm.resolve(p).normalize();
            if (srcFile.startsWith(srcNorm) && Files.isRegularFile(srcFile)) {
                Path rel = srcNorm.relativize(srcFile);
                Path destFile = targetDir.toAbsolutePath().normalize().resolve(rel);
                try {
                    if (destFile.getParent() != null) {
                        Files.createDirectories(destFile.getParent());
                    }
                    Files.copy(srcFile, destFile, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    throw new IllegalStateException(
                            "Failed cloning file datasource '" + fileCfg.id() + "' to " + destFile + ": " + e.getMessage(), e);
                }
            }
        }
    }

    private Path datasheetsRoot() {
        return config.dataDir().toAbsolutePath().normalize().resolve("datasheets");
    }

    private Path defaultDataDirFor(String datasheetId) {
        return datasheetsRoot().resolve(datasheetId);
    }

    private Path dataDirFor(String datasheetId) {
        Map<String, Path> registry = loadCustomDirRegistry();
        Path custom = registry.get(datasheetId);
        return custom != null ? custom : defaultDataDirFor(datasheetId);
    }

    private Path manifestPath(String id) {
        return dataDirFor(id).resolve(MANIFEST_FILE);
    }

    private Path activePointerPath() {
        return datasheetsRoot().resolve("active.txt");
    }

    private Path registryPath() {
        return datasheetsRoot().resolve(REGISTRY_FILE);
    }

    private Path resolveTargetCreateDir(String cleanId, Path customDataDir) {
        if (customDataDir == null) {
            return defaultDataDirFor(cleanId);
        }
        Path normalized = customDataDir.toAbsolutePath().normalize();
        Path cellDir = config.dataDir().toAbsolutePath().normalize();
        if (normalized.equals(cellDir) || normalized.equals(datasheetsRoot())) {
            throw new IllegalArgumentException(
                    "Datasheet dataDir cannot be the Cell root dataDir or datasheets index directory: " + normalized);
        }
        ensureDirNotUsedByAnother(cleanId, normalized);
        return normalized;
    }

    private void ensureDirNotUsedByAnother(String targetId, Path candidateDir) {
        for (String existingId : discoverDatasheetIds()) {
            if (!existingId.equalsIgnoreCase(targetId) && dataDirFor(existingId).equals(candidateDir)) {
                throw new IllegalArgumentException(
                        "Directory '" + candidateDir + "' is already used by datasheet '" + existingId + "'");
            }
        }
    }

    private boolean datasheetExists(String id) {
        return Files.exists(manifestPath(id)) || discoverDatasheetIds().contains(id);
    }

    private List<String> discoverDatasheetIds() {
        Set<String> ids = new LinkedHashSet<>();
        Path root = datasheetsRoot();
        if (Files.isDirectory(root)) {
            try (Stream<Path> stream = Files.list(root)) {
                stream.filter(Files::isDirectory)
                        .filter(dir -> Files.isRegularFile(dir.resolve(MANIFEST_FILE)))
                        .map(dir -> dir.getFileName().toString())
                        .forEach(ids::add);
            } catch (Exception ignored) {
            }
        }
        for (Map.Entry<String, Path> entry : loadCustomDirRegistry().entrySet()) {
            if (Files.isRegularFile(entry.getValue().resolve(MANIFEST_FILE))) {
                ids.add(entry.getKey());
            }
        }
        return ids.stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private void migrateLegacyFlatManifests() {
        Path root = datasheetsRoot();
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> stream = Files.list(root)) {
            List<Path> legacyFiles = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.endsWith(".json") && !REGISTRY_FILE.equals(name);
                    })
                    .sorted()
                    .toList();
            for (Path legacyFile : legacyFiles) {
                String id = stripJsonExt(legacyFile.getFileName().toString());
                try {
                    String cleanId = validateId(id);
                    Path targetDir = defaultDataDirFor(cleanId);
                    Path targetManifest = targetDir.resolve(MANIFEST_FILE);
                    if (!Files.exists(targetManifest)) {
                        DatasheetManifest legacy = JsonSupport.MAPPER.readValue(legacyFile.toFile(), DatasheetManifest.class);
                        Files.createDirectories(targetDir);
                        writeManifestFile(legacy, targetDir);
                    }
                    Files.deleteIfExists(legacyFile);
                    log.info("Migrated legacy datasheet manifest '{}' into {}", cleanId, targetManifest);
                } catch (Exception e) {
                    log.warn("Failed migrating legacy manifest {}: {}", legacyFile, e.getMessage());
                }
            }
        } catch (Exception ignored) {
        }
    }

    private Map<String, Path> loadCustomDirRegistry() {
        Map<String, Path> cached = customDirRegistryCache;
        if (cached != null) {
            return cached;
        }
        Path regFile = registryPath();
        if (!Files.isRegularFile(regFile)) {
            customDirRegistryCache = Map.of();
            return Map.of();
        }
        try {
            Map<String, String> raw = JsonSupport.MAPPER.readValue(regFile.toFile(), new TypeReference<>() {});
            if (raw == null || raw.isEmpty()) {
                customDirRegistryCache = Map.of();
                return Map.of();
            }
            Path cellDir = config.dataDir().toAbsolutePath().normalize();
            Map<String, Path> resolved = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : raw.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isBlank()) {
                    continue;
                }
                Path p = Path.of(entry.getValue().trim());
                Path abs = p.isAbsolute() ? p.normalize() : cellDir.resolve(p).normalize();
                resolved.put(entry.getKey(), abs);
            }
            Map<String, Path> immutable = Map.copyOf(resolved);
            customDirRegistryCache = immutable;
            return immutable;
        } catch (Exception e) {
            log.warn("Failed reading datasheet registry {}: {}", regFile, e.getMessage());
            return Map.of();
        }
    }

    private void registerCustomDataDir(String id, Path targetDir) {
        Map<String, Path> map = new LinkedHashMap<>(loadCustomDirRegistry());
        map.put(id, targetDir.toAbsolutePath().normalize());
        saveCustomDirRegistry(map);
    }

    private void unregisterCustomDataDir(String id) {
        Map<String, Path> existing = loadCustomDirRegistry();
        if (!existing.containsKey(id)) {
            return;
        }
        Map<String, Path> updated = new LinkedHashMap<>(existing);
        updated.remove(id);
        saveCustomDirRegistry(updated);
    }

    private void saveCustomDirRegistry(Map<String, Path> registry) {
        Path regFile = registryPath();
        try {
            if (registry.isEmpty()) {
                Files.deleteIfExists(regFile);
                customDirRegistryCache = Map.of();
                return;
            }
            Files.createDirectories(datasheetsRoot());
            Path cellDir = config.dataDir().toAbsolutePath().normalize();
            Map<String, String> serialized = new LinkedHashMap<>();
            for (Map.Entry<String, Path> entry : registry.entrySet()) {
                Path abs = entry.getValue().toAbsolutePath().normalize();
                String stored = abs.startsWith(cellDir)
                        ? cellDir.relativize(abs).toString().replace('\\', '/')
                        : abs.toString();
                serialized.put(entry.getKey(), stored);
            }
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(serialized);
            FileTreeSupport.writeStringAtomically(regFile, json);
            customDirRegistryCache = Map.copyOf(registry);
        } catch (Exception e) {
            throw new IllegalStateException("Failed writing datasheet registry: " + e.getMessage(), e);
        }
    }

    private static String normalizeUiSubject(String subject) {
        return (subject == null || subject.isBlank()) ? "local-admin" : subject.trim();
    }

    private DatasheetUiState readUiStateFile(Path dsDir) {
        Path file = dsDir.resolve(UI_STATE_FILE);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return JsonSupport.MAPPER.readValue(file.toFile(), DatasheetUiState.class);
        } catch (Exception e) {
            log.warn("Failed reading datasheet UI state {}: {}", file, e.getMessage());
            return null;
        }
    }

    private void writeUiStateFile(DatasheetUiState uiState, Path targetDir) {
        try {
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(uiState);
            FileTreeSupport.writeStringAtomically(targetDir.resolve(UI_STATE_FILE), json);
        } catch (Exception e) {
            throw new IllegalStateException("Failed writing datasheet UI state in '" + targetDir + "': " + e.getMessage(), e);
        }
    }

    private DatasheetManifest readManifestFile(String id) {
        Path file = manifestPath(id);
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("Datasheet not found: " + id);
        }
        try {
            return JsonSupport.MAPPER.readValue(file.toFile(), DatasheetManifest.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed reading datasheet manifest '" + id + "': " + e.getMessage(), e);
        }
    }

    private void writeManifestFile(DatasheetManifest manifest, Path targetDir) {
        try {
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(manifest);
            FileTreeSupport.writeStringAtomically(targetDir.resolve(MANIFEST_FILE), json);
        } catch (Exception e) {
            throw new IllegalStateException("Failed writing datasheet manifest '" + manifest.id() + "': " + e.getMessage(), e);
        }
    }

    private String readActiveIdPointer() {
        Path ptr = activePointerPath();
        if (!Files.exists(ptr)) {
            return null;
        }
        try {
            String raw = Files.readString(ptr, StandardCharsets.UTF_8).trim();
            return raw.isEmpty() ? null : raw;
        } catch (Exception e) {
            return null;
        }
    }

    private void writeActiveIdPointer(String id) {
        try {
            FileTreeSupport.writeStringAtomically(activePointerPath(), id);
        } catch (Exception e) {
            log.warn("Could not write active datasheet pointer: {}", e.getMessage());
        }
    }

    private static void copyDirectoryRecursively(Path source, Path target) throws IOException {
        FileTreeSupport.copyDirectoryRecursively(source, target);
    }

    private static void copyCodeDirectoryFiltered(Path source, Path target) throws IOException {
        Path normSource = source.toAbsolutePath().normalize();
        Path normTarget = target.toAbsolutePath().normalize();
        Files.createDirectories(normTarget);
        try (Stream<Path> walk = Files.walk(normSource)) {
            for (Path srcPath : walk.toList()) {
                if (Files.isSymbolicLink(srcPath) || srcPath.equals(normSource)) {
                    continue;
                }
                if (CodeWorkspaceManager.isExcludedTreePath(normSource, srcPath)) {
                    continue;
                }
                Path rel = normSource.relativize(srcPath);
                Path destPath = normTarget.resolve(rel).normalize();
                if (!destPath.startsWith(normTarget)) {
                    continue;
                }
                if (Files.isDirectory(srcPath)) {
                    Files.createDirectories(destPath);
                } else if (Files.isRegularFile(srcPath)) {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent());
                    }
                    Files.copy(srcPath, destPath, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static String stripJsonExt(String filename) {
        return filename.endsWith(".json") ? filename.substring(0, filename.length() - ".json".length()) : filename;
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
}
