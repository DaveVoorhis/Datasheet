package org.reldb.datasheet.cell.engine.datasheet;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.DemoBootstrapper;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.lookup.ColumnLookupConfig;
import org.reldb.datasheet.cell.engine.lookup.LookupRegistry;
import org.reldb.datasheet.cell.engine.migration.LiquibaseMigrationService;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.resource.ExposedDatasourceResource;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsConfig;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Manages persisted {@link DatasheetManifest} workspaces inside {@code <dataDir>/datasheets/},
 * handling startup hydration, auto-persistence on datasource/hook/lookup/endpoint edits, switching,
 * creation, import, and export.
 */
@Slf4j
@RequiredArgsConstructor
public class DatasheetManager {

    public static final String DEFAULT_DATASHEET_ID = "default";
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

    @Getter
    private volatile String activeId = DEFAULT_DATASHEET_ID;
    private volatile String activeName = "Default Datasheet";
    private volatile String activeDescription;
    private volatile String activeCreatedAt = Instant.now().toString();

    public synchronized void initializeOnStartup(String runtimeMode) throws Exception {
        Path dsDir = datasheetsDir();
        Files.createDirectories(dsDir);

        List<Path> existingFiles = listManifestFiles();
        if (!existingFiles.isEmpty()) {
            String targetId = readActiveIdPointer();
            if (targetId == null || !Files.exists(manifestPath(targetId))) {
                targetId = stripJsonExt(existingFiles.getFirst().getFileName().toString());
            }
            DatasheetManifest manifest = readManifestFile(targetId);
            hydrateManifest(manifest);
            log.info("Restored persisted datasheet '{}' ('{}') from {}",
                    manifest.id(), manifest.name(), manifestPath(manifest.id()));
            return;
        }

        if (config.bootstrapDemo()) {
            DemoBootstrapper.bootstrap(
                    config.dataDir(), catalog, jdbcDataService, gitManager, hookRegistry, manifestLoader, runtimeMode);
            this.activeId = DEFAULT_DATASHEET_ID;
            this.activeName = "Inventory Demo";
            this.activeDescription = "Seeded vertical-slice datasheet with Inventory SQLite DB, PriceGuardPlugin, and hosted REST endpoints";
            this.activeCreatedAt = Instant.now().toString();
            derivedDataService.setStorageDir(derivedDirFor(DEFAULT_DATASHEET_ID));
            if (migrationService != null) {
                migrationService.setMigrationsRoot(migrationsDirFor(DEFAULT_DATASHEET_ID));
            }
            persistActive();
            writeActiveIdPointer(DEFAULT_DATASHEET_ID);
        } else {
            this.activeId = DEFAULT_DATASHEET_ID;
            this.activeName = "Default Datasheet";
            this.activeDescription = "Blank workspace datasheet";
            this.activeCreatedAt = Instant.now().toString();
            derivedDataService.setStorageDir(derivedDirFor(DEFAULT_DATASHEET_ID));
            if (migrationService != null) {
                migrationService.setMigrationsRoot(migrationsDirFor(DEFAULT_DATASHEET_ID));
            }
            manifestLoader.loadAllRepos();
            persistActive();
            writeActiveIdPointer(DEFAULT_DATASHEET_ID);
        }
    }

    public synchronized DatasheetManifest persistActive() {
        DatasheetManifest manifest = captureActiveManifest();
        writeManifestFile(manifest);
        writeActiveIdPointer(manifest.id());
        return manifest;
    }

    public synchronized DatasheetManifest getActiveManifest() {
        return captureActiveManifest();
    }

    public Map<String, Object> getActiveSummary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", activeId);
        m.put("name", activeName);
        m.put("description", activeDescription);
        m.put("createdAt", activeCreatedAt);
        m.put("uri", org.reldb.datasheet.cell.sdk.CellUri.forDatasheet(config.cellId(), activeId).toString());
        return m;
    }

    public synchronized List<Map<String, Object>> listSummaries() {
        // Ensure active manifest on disk reflects latest runtime state
        persistActive();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Path file : listManifestFiles()) {
            try {
                DatasheetManifest m = JsonSupport.MAPPER.readValue(file.toFile(), DatasheetManifest.class);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", m.id());
                item.put("name", m.name());
                item.put("description", m.description());
                item.put("uri", org.reldb.datasheet.cell.sdk.CellUri.forDatasheet(config.cellId(), m.id()).toString());
                item.put("active", m.id().equals(activeId));
                item.put("createdAt", m.createdAt());
                item.put("updatedAt", m.updatedAt());
                item.put("sqlCount", m.sqlDatasources().size());
                item.put("restCount", m.restDatasources().size());
                item.put("dsCount", m.dsDatasources().size());
                item.put("derivedCount", m.derivedDatasources().size());
                item.put("gitCount", m.gitRepos().size());
                item.put("hookCount", m.hooks().size());
                item.put("endpointCount", m.endpoints().size());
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
            boolean activate) {
        String cleanId = validateId(id);
        Path target = manifestPath(cleanId);
        if (Files.exists(target)) {
            throw new IllegalArgumentException("Datasheet already exists: " + cleanId);
        }

        // Flush current active state before creating/cloning
        DatasheetManifest current = persistActive();
        String now = Instant.now().toString();
        DatasheetManifest created;
        if (cloneActive) {
            created = new DatasheetManifest(
                    cleanId,
                    (name == null || name.isBlank()) ? cleanId : name.trim(),
                    description != null ? description : current.description(),
                    now,
                    now,
                    current.sqlDatasources(),
                    current.restDatasources(),
                    current.dsDatasources(),
                    current.derivedDatasources(),
                    current.gitRepos(),
                    current.exposedResources(),
                    current.hooks(),
                    current.endpoints(),
                    current.peers(),
                    current.lookups());
        } else {
            created = DatasheetManifest.empty(cleanId, name, description);
        }
        writeManifestFile(created);
        if (activate) {
            return switchDatasheet(cleanId);
        }
        return created;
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
        log.info("Switched active datasheet to '{}' ('{}')", next.id(), next.name());
        return next;
    }

    public synchronized DatasheetManifest updateMetadata(String id, String name, String description) {
        String cleanId = validateId(id);
        if (cleanId.equals(activeId)) {
            if (name != null && !name.isBlank()) {
                this.activeName = name.trim();
            }
            if (description != null) {
                this.activeDescription = description.isBlank() ? null : description.trim();
            }
            return persistActive();
        }
        DatasheetManifest existing = readManifestFile(cleanId);
        DatasheetManifest updated = new DatasheetManifest(
                existing.id(),
                (name != null && !name.isBlank()) ? name.trim() : existing.name(),
                description != null ? (description.isBlank() ? null : description.trim()) : existing.description(),
                existing.createdAt(),
                Instant.now().toString(),
                existing.sqlDatasources(),
                existing.restDatasources(),
                existing.dsDatasources(),
                existing.derivedDatasources(),
                existing.gitRepos(),
                existing.exposedResources(),
                existing.hooks(),
                existing.endpoints(),
                existing.peers(),
                existing.lookups());
        writeManifestFile(updated);
        return updated;
    }

    public synchronized void deleteDatasheet(String id) {
        String cleanId = validateId(id);
        if (cleanId.equals(activeId)) {
            throw new IllegalArgumentException("Cannot delete the currently active datasheet; switch to another datasheet first");
        }
        Path target = manifestPath(cleanId);
        if (!Files.exists(target)) {
            throw new IllegalArgumentException("Datasheet not found: " + cleanId);
        }
        try {
            Files.deleteIfExists(target);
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
        Path target = manifestPath(cleanId);
        if (Files.exists(target) && !overwrite) {
            throw new IllegalArgumentException("Datasheet already exists: " + cleanId);
        }
        String now = Instant.now().toString();
        DatasheetManifest normalized = new DatasheetManifest(
                cleanId,
                incoming.name(),
                incoming.description(),
                incoming.createdAt(),
                now,
                incoming.sqlDatasources(),
                incoming.restDatasources(),
                incoming.dsDatasources(),
                incoming.derivedDatasources(),
                incoming.gitRepos(),
                incoming.exposedResources(),
                incoming.hooks(),
                incoming.endpoints(),
                incoming.peers(),
                incoming.lookups());
        writeManifestFile(normalized);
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
        Path baseDir = config.dataDir().toAbsolutePath().normalize();
        List<DatasheetManifest.GitRepoSpec> repos = gitManager.listRepoEntries().entrySet().stream()
                .sorted(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER))
                .map(e -> {
                    Path abs = e.getValue().toAbsolutePath().normalize();
                    String rel = abs.startsWith(baseDir)
                            ? baseDir.relativize(abs).toString()
                            : abs.toString();
                    return new DatasheetManifest.GitRepoSpec(e.getKey(), rel);
                })
                .toList();

        return new DatasheetManifest(
                activeId,
                activeName,
                activeDescription,
                activeCreatedAt,
                Instant.now().toString(),
                catalog.listConfigs(),
                restCatalog.listConfigs(),
                externalDsCatalog.listAll(),
                derivedCatalog.listConfigs(),
                repos,
                exposedResourceService.listAll(),
                hookRegistry.listAll(),
                endpointRegistry.listNonGitManaged(),
                cellRegistry.listPeersExcluding(config.cellId()),
                lookupRegistry != null ? lookupRegistry.listAll() : List.of());
    }

    private void hydrateManifest(DatasheetManifest manifest) {
        // Clear runtime registries before rehydrating target datasheet
        derivedDataService.clearMaterializedPools();
        derivedCatalog.clear();
        exposedResourceService.clear();
        hookRegistry.clear();
        if (lookupRegistry != null) {
            lookupRegistry.clear();
        }
        endpointRegistry.clear();
        externalDsCatalog.clear();
        restCatalog.clear();
        catalog.clear();
        gitManager.clear();
        cellRegistry.clearNonSelf(config.cellId());

        this.activeId = manifest.id();
        this.activeName = manifest.name();
        this.activeDescription = manifest.description();
        this.activeCreatedAt = manifest.createdAt();
        derivedDataService.setStorageDir(derivedDirFor(manifest.id()));
        if (migrationService != null) {
            migrationService.setMigrationsRoot(migrationsDirFor(manifest.id()));
        }

        for (CellRegistry.PeerCell peer : manifest.peers()) {
            try {
                cellRegistry.register(peer.cellId(), peer.baseUrl());
            } catch (Exception e) {
                log.warn("Failed restoring peer '{}' in datasheet '{}': {}", peer.cellId(), manifest.id(), e.getMessage());
            }
        }

        Path baseDir = config.dataDir().toAbsolutePath().normalize();
        for (DatasheetManifest.GitRepoSpec repo : manifest.gitRepos()) {
            try {
                Path repoPath = Path.of(repo.relativePath());
                if (!repoPath.isAbsolute()) {
                    repoPath = baseDir.resolve(repoPath).normalize();
                }
                gitManager.registerOrInitRepo(repo.name(), repoPath);
            } catch (Exception e) {
                log.warn("Failed restoring Git repo '{}' in datasheet '{}': {}", repo.name(), manifest.id(), e.getMessage());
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

        // Register all derived configs first so chained dependencies resolve cleanly
        for (DerivedDatasourceConfig derived : manifest.derivedDatasources()) {
            derivedCatalog.register(derived);
        }
        for (DerivedDatasourceConfig derived : manifest.derivedDatasources()) {
            try {
                derivedDataService.createOrUpdate(derived, false);
            } catch (Exception e) {
                log.warn("Failed hydrating derived datasource '{}' in datasheet '{}': {}",
                        derived.fullDatasourceId(), manifest.id(), e.getMessage());
                derivedCatalog.updateRefreshStatus(derived.id(), 0L, e.getMessage());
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
    }

    private Path datasheetsDir() {
        return config.dataDir().toAbsolutePath().normalize().resolve("datasheets");
    }

    private Path derivedDirFor(String datasheetId) {
        return datasheetsDir().resolve(datasheetId).resolve("derived");
    }

    private Path migrationsDirFor(String datasheetId) {
        return datasheetsDir().resolve(datasheetId).resolve("migrations");
    }

    private Path manifestPath(String id) {
        return datasheetsDir().resolve(id + ".json");
    }

    private Path activePointerPath() {
        return datasheetsDir().resolve("active.txt");
    }

    private List<Path> listManifestFiles() {
        Path dir = datasheetsDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList();
        } catch (Exception e) {
            return List.of();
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

    private void writeManifestFile(DatasheetManifest manifest) {
        try {
            Files.createDirectories(datasheetsDir());
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(manifest);
            Files.writeString(manifestPath(manifest.id()), json, StandardCharsets.UTF_8);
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
            Files.createDirectories(datasheetsDir());
            Files.writeString(activePointerPath(), id, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("Could not write active datasheet pointer: {}", e.getMessage());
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
