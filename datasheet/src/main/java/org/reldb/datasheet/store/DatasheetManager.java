package org.reldb.datasheet.store;

import com.fasterxml.jackson.core.type.TypeReference;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.mcp.McpPolicyConfig;
import org.reldb.datasheet.peer.SiteRegistry;
import org.reldb.datasheet.resource.ExposedDatasourceResource;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.stream.RowEditingRegistry;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.tx.TxBranchManager;
import org.reldb.datasheet.util.FileTreeSupport;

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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Manages persisted {@link DatasheetManifest} workspaces and their isolated
 * {@link DatasheetRuntime} instances.
 *
 * <p>Multiple datasheets may be simultaneously loaded and active within the same Site.
 * By default, existing datasheets are discovered on startup and hydrated lazily on first
 * access via {@link #getOrLoadRuntime(String)}.</p>
 */
@Slf4j
public class DatasheetManager {

    public static final String DEFAULT_DATASHEET_ID = "default";
    private static final String MANIFEST_FILE = "manifest.json";
    private static final String UI_STATE_FILE = "ui-state.json";
    private static final String REGISTRY_FILE = "registry.json";
    private static final String DEFAULT_POINTER_FILE = "default.txt";
    private static final String LEGACY_ACTIVE_POINTER_FILE = "active.txt";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private final SiteConfig config;
    private final String runtimeMode;
    private final GridEventBus eventBus;
    private final RowEditingRegistry rowEditingRegistry;
    private final IamService iamService;
    private final WorkerPoolRegistry workerPool;
    private final LocalWorkerManager localWorkerManager;
    private final TxBranchManager txBranchManager;
    private final TransactionCoordinator txCoordinator;

    private final ConcurrentHashMap<String, DatasheetRuntime> loadedRuntimes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> loadLocks = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object registryLock = new Object();

    @Getter
    private volatile String defaultDatasheetId = DEFAULT_DATASHEET_ID;
    private volatile String rootGitOpsDatasheetId;
    private volatile String selfUrl;
    private volatile Map<String, Path> customDirRegistryCache;

    public DatasheetManager(
            SiteConfig config,
            String runtimeMode,
            GridEventBus eventBus,
            RowEditingRegistry rowEditingRegistry,
            IamService iamService,
            WorkerPoolRegistry workerPool,
            LocalWorkerManager localWorkerManager,
            TxBranchManager txBranchManager,
            TransactionCoordinator txCoordinator) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.runtimeMode = (runtimeMode == null || runtimeMode.isBlank()) ? "jvm-inprocess" : runtimeMode;
        this.eventBus = Objects.requireNonNull(eventBus, "eventBus must not be null");
        this.rowEditingRegistry = rowEditingRegistry;
        this.iamService = iamService;
        this.workerPool = workerPool;
        this.localWorkerManager = localWorkerManager;
        this.txBranchManager = txBranchManager;
        this.txCoordinator = txCoordinator;
    }

    public void initializeOnStartup(String runtimeMode, Consumer<String> progressReporter) throws Exception {
        synchronized (registryLock) {
            reportProgress(progressReporter, "Preparing workspace directory…");
            Path siteDir = config.dataDir().toAbsolutePath().normalize();
            Path rootManifest = siteDir.resolve(MANIFEST_FILE);
            Path dsRoot = datasheetsRoot();
            if (Files.isRegularFile(rootManifest) && !Files.isDirectory(dsRoot)) {
                DatasheetManifest manifest = JsonSupport.MAPPER.readValue(rootManifest.toFile(), DatasheetManifest.class);
                String wsId = (manifest.id() == null || manifest.id().isBlank())
                        ? DEFAULT_DATASHEET_ID
                        : validateId(manifest.id());
                this.rootGitOpsDatasheetId = wsId;
                this.defaultDatasheetId = wsId;
                reportProgress(progressReporter, "Loading single-directory GitOps workspace '" + wsId + "'…");
                getOrLoadRuntime(wsId);
                log.info("Loaded single-directory GitOps workspace '{}' from {}", wsId, siteDir);
                return;
            }
            Files.createDirectories(dsRoot);
            migrateLegacyFlatManifests();

            List<String> existingIds = discoverDatasheetIds();
            if (!existingIds.isEmpty()) {
                String targetId = readDefaultIdPointer();
                if (targetId == null || !Files.exists(manifestPath(targetId))) {
                    targetId = existingIds.contains(DEFAULT_DATASHEET_ID)
                            ? DEFAULT_DATASHEET_ID
                            : existingIds.getFirst();
                }
                this.defaultDatasheetId = targetId;
                writeDefaultIdPointer(targetId);
                reportProgress(progressReporter, "Discovered " + existingIds.size() + " datasheet(s) (lazy load enabled)");
                log.info("Discovered {} datasheet(s) {} (default='{}'); runtimes will load lazily on first access",
                        existingIds.size(), existingIds, targetId);
                return;
            }

            Path defaultDir = dataDirFor(DEFAULT_DATASHEET_ID);
            Files.createDirectories(defaultDir);
            String effectiveMode = (runtimeMode == null || runtimeMode.isBlank()) ? this.runtimeMode : runtimeMode;
            DatasheetRuntime rt = new DatasheetRuntime(
                    DEFAULT_DATASHEET_ID,
                    defaultDir,
                    config,
                    effectiveMode,
                    this,
                    eventBus,
                    rowEditingRegistry,
                    iamService,
                    workerPool,
                    localWorkerManager,
                    txBranchManager,
                    txCoordinator);
            if (selfUrl != null) {
                rt.updateSelfUrl(selfUrl);
            }
            try {
                if (config.bootstrapDemo()) {
                    reportProgress(progressReporter, "Creating demo databases and repositories…");
                } else {
                    reportProgress(progressReporter, "Initializing empty workspace…");
                }
                DatasheetContext.runWithRuntime(rt, () -> rt.bootstrapInitial(config.bootstrapDemo()));
            } catch (Throwable t) {
                rt.close();
                throw t;
            }
            loadedRuntimes.put(DEFAULT_DATASHEET_ID, rt);
            this.defaultDatasheetId = DEFAULT_DATASHEET_ID;
            writeDefaultIdPointer(DEFAULT_DATASHEET_ID);
        }
    }

    private static void reportProgress(Consumer<String> reporter, String message) {
        if (reporter != null && message != null && !message.isBlank()) {
            reporter.accept(message);
        }
    }

    public DatasheetRuntime getOrLoadRuntime(String id) {
        String cleanId = validateId(id);
        DatasheetRuntime existing = loadedRuntimes.get(cleanId);
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        if (closed.get()) {
            throw new IllegalStateException("DatasheetManager is closed");
        }
        Object lock = loadLocks.computeIfAbsent(cleanId, _ -> new Object());
        synchronized (lock) {
            existing = loadedRuntimes.get(cleanId);
            if (existing != null && !existing.isClosed()) {
                return existing;
            }
            if (closed.get()) {
                throw new IllegalStateException("DatasheetManager is closed");
            }
            Path dsDir;
            DatasheetManifest manifest;
            synchronized (registryLock) {
                if (!datasheetExists(cleanId)) {
                    throw new DatasheetNotFoundException("Datasheet not found: " + cleanId);
                }
                dsDir = dataDirFor(cleanId);
                manifest = readManifestFile(cleanId);
            }
            DatasheetRuntime rt = new DatasheetRuntime(
                    cleanId,
                    dsDir,
                    config,
                    runtimeMode,
                    this,
                    eventBus,
                    rowEditingRegistry,
                    iamService,
                    workerPool,
                    localWorkerManager,
                    txBranchManager,
                    txCoordinator);
            if (selfUrl != null) {
                rt.updateSelfUrl(selfUrl);
            }
            try {
                DatasheetContext.runWithRuntime(rt, () -> rt.hydrate(manifest, true));
            } catch (Throwable t) {
                rt.close();
                throw new IllegalStateException("Failed loading datasheet '" + cleanId + "': " + t.getMessage(), t);
            }
            if (closed.get()) {
                rt.close();
                throw new IllegalStateException("DatasheetManager closed while loading datasheet '" + cleanId + "'");
            }
            loadedRuntimes.put(cleanId, rt);
            eventBus.publishSiteEvent("DATASHEET_LOADED", null, cleanId, null);
            log.info("Loaded datasheet '{}' ('{}') from {}", cleanId, manifest.name(), dsDir);
            return rt;
        }
    }

    public DatasheetRuntime getLoadedRuntime(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        String cleanId = validateId(id);
        DatasheetRuntime rt = loadedRuntimes.get(cleanId);
        return (rt != null && !rt.isClosed()) ? rt : null;
    }

    public boolean isLoaded(String id) {
        return getLoadedRuntime(id) != null;
    }

    public Set<String> getLoadedDatasheetIds() {
        Set<String> ids = new LinkedHashSet<>();
        loadedRuntimes.forEach((id, rt) -> {
            if (rt != null && !rt.isClosed()) {
                ids.add(id);
            }
        });
        return ids.stream()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    public boolean unloadDatasheet(String id) {
        String cleanId = validateId(id);
        Object lock = loadLocks.computeIfAbsent(cleanId, _ -> new Object());
        boolean unloaded = false;
        synchronized (lock) {
            DatasheetRuntime rt = loadedRuntimes.remove(cleanId);
            if (rt != null) {
                try {
                    rt.persist();
                } catch (Throwable e) {
                    log.warn("Error persisting datasheet '{}' before unload: {}", cleanId, e.getMessage());
                }
                rt.close();
                unloaded = true;
            }
        }
        if (unloaded) {
            eventBus.publishSiteEvent("DATASHEET_UNLOADED", null, cleanId, null);
            log.info("Unloaded datasheet '{}'", cleanId);
        }
        return unloaded;
    }

    public DatasheetManifest persistDatasheet(String id) {
        DatasheetRuntime rt = getLoadedRuntime(id);
        if (rt == null) {
            return readManifestFile(validateId(id));
        }
        return rt.persist();
    }

    public void persistAllLoaded() {
        for (DatasheetRuntime rt : List.copyOf(loadedRuntimes.values())) {
            if (!rt.isClosed()) {
                try {
                    rt.persist();
                } catch (Throwable e) {
                    log.warn("Error persisting datasheet '{}': {}", rt.getId(), e.getMessage());
                }
            }
        }
    }

    public void closeAll() {
        closed.set(true);
        Set<String> drainedLocks = new LinkedHashSet<>();
        while (true) {
            Set<String> ids = new LinkedHashSet<>(loadedRuntimes.keySet());
            for (String lockId : loadLocks.keySet()) {
                if (!drainedLocks.contains(lockId)) {
                    ids.add(lockId);
                }
            }
            if (ids.isEmpty()) {
                break;
            }
            for (String id : ids) {
                Object lock = loadLocks.computeIfAbsent(id, _ -> new Object());
                synchronized (lock) {
                    DatasheetRuntime rt = loadedRuntimes.remove(id);
                    if (rt != null) {
                        try {
                            rt.persist();
                        } catch (Throwable e) {
                            log.warn("Error persisting datasheet '{}' on shutdown: {}", id, e.getMessage());
                        }
                        try {
                            rt.close();
                        } catch (Throwable e) {
                            log.warn("Error closing datasheet '{}' on shutdown: {}", id, e.getMessage());
                        }
                    }
                }
                drainedLocks.add(id);
            }
        }
    }

    public void setDefaultDatasheetId(String id) {
        String cleanId = validateId(id);
        synchronized (registryLock) {
            if (!datasheetExists(cleanId)) {
                throw new DatasheetNotFoundException("Datasheet not found: " + cleanId);
            }
            this.defaultDatasheetId = cleanId;
            writeDefaultIdPointer(cleanId);
        }
        eventBus.publishSiteEvent("DATASHEET_DEFAULT_CHANGED", null, cleanId, null);
        log.info("Default datasheet set to '{}'", cleanId);
    }

    public void updateSelfUrl(String selfUrl) {
        this.selfUrl = selfUrl;
        for (DatasheetRuntime rt : loadedRuntimes.values()) {
            if (rt != null && !rt.isClosed()) {
                rt.updateSelfUrl(selfUrl);
            }
        }
    }

    /**
     * Resolves a peer Site's base URL while keeping peer registrations strictly per-datasheet:
     * checks the preferred datasheet runtime first (if loaded), then other loaded runtimes,
     * then stored {@code manifest.json} files on disk without hydrating unloaded datasheets.
     */
    public Optional<String> resolvePeerBaseUrl(String peerSiteId, String preferredDatasheetId) {
        if (peerSiteId == null || peerSiteId.isBlank()) {
            return Optional.empty();
        }
        String needle = peerSiteId.trim();
        if (config.siteId().equalsIgnoreCase(needle) && selfUrl != null && !selfUrl.isBlank()) {
            return Optional.of(selfUrl);
        }
        if (preferredDatasheetId != null && !preferredDatasheetId.isBlank()) {
            DatasheetRuntime preferred = getLoadedRuntime(preferredDatasheetId);
            if (preferred != null) {
                Optional<String> url = preferred.getSiteRegistry().resolveBaseUrl(needle);
                if (url.isPresent()) {
                    return url;
                }
            } else {
                try {
                    if (datasheetExists(validateId(preferredDatasheetId))) {
                        Optional<String> url = findPeerInManifest(readManifestFile(validateId(preferredDatasheetId)), needle);
                        if (url.isPresent()) {
                            return url;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        for (DatasheetRuntime rt : loadedRuntimes.values()) {
            if (rt != null && !rt.isClosed()) {
                Optional<String> url = rt.getSiteRegistry().resolveBaseUrl(needle);
                if (url.isPresent()) {
                    return url;
                }
            }
        }
        for (String id : listDatasheetIds()) {
            if (isLoaded(id)) {
                continue;
            }
            try {
                Optional<String> url = findPeerInManifest(readManifestFile(id), needle);
                if (url.isPresent()) {
                    return url;
                }
            } catch (Exception ignored) {
            }
        }
        return Optional.empty();
    }

    private static Optional<String> findPeerInManifest(DatasheetManifest manifest, String peerSiteId) {
        if (manifest == null || manifest.peers() == null) {
            return Optional.empty();
        }
        for (SiteRegistry.PeerSite peer : manifest.peers()) {
            if (peer != null && peerSiteId.equalsIgnoreCase(peer.siteId())
                    && peer.baseUrl() != null && !peer.baseUrl().isBlank()) {
                String normalized = peer.baseUrl().endsWith("/")
                        ? peer.baseUrl().substring(0, peer.baseUrl().length() - 1)
                        : peer.baseUrl();
                return Optional.of(normalized);
            }
        }
        return Optional.empty();
    }

    /**
     * Lists exposed {@code ds://} resources across all datasheets without hydrating unloaded ones.
     */
    public List<Map<String, Object>> listAllExposedResources(IamPrincipal principal) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : listDatasheetIds()) {
            if (principal != null && iamService != null && iamService.isAuthEnabled()
                    && !iamService.hasAnyDatasheetReadAccess(principal, id)) {
                continue;
            }
            DatasheetRuntime rt = getLoadedRuntime(id);
            if (rt != null) {
                for (ExposedDatasourceResource res : rt.getExposedResourceService().listAll()) {
                    out.add(rt.getExposedResourceService().toSummary(config.siteId(), res, false));
                }
                continue;
            }
            try {
                DatasheetManifest m = readManifestFile(id);
                for (ExposedDatasourceResource res : m.exposedResources()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("resourceName", res.resourceName());
                    row.put("datasheetId", id);
                    row.put("uri", res.uriForSite(config.siteId(), id));
                    row.put("datasourceId", res.datasourceId());
                    row.put("description", res.description());
                    row.put("includedTables", res.includedTables());
                    row.put("readOnly", res.readOnly());
                    row.put("allowQuery", res.allowQuery());
                    row.put("enabled", res.enabled());
                    row.put("tables", res.includedTables());
                    row.put("loaded", false);
                    out.add(row);
                }
            } catch (Exception e) {
                log.debug("Failed reading exposed resources from unloaded datasheet '{}': {}", id, e.getMessage());
            }
        }
        return out;
    }

    public Path getDataDir(String id) {
        synchronized (registryLock) {
            return dataDirFor(validateId(id));
        }
    }

    public Path resolveCodeDir(Path dsDir, String codeDirSpec) {
        if (codeDirSpec == null || codeDirSpec.isBlank()) {
            return dsDir.toAbsolutePath().normalize().resolve("code");
        }
        Path raw = Path.of(codeDirSpec.trim());
        Path resolved = raw.isAbsolute()
                ? raw.toAbsolutePath().normalize()
                : dsDir.toAbsolutePath().normalize().resolve(raw).normalize();
        Path siteDir = config.dataDir().toAbsolutePath().normalize();
        if (resolved.equals(siteDir) || resolved.equals(datasheetsRoot()) || resolved.getParent() == null) {
            throw new IllegalArgumentException("Invalid custom codeDir: " + codeDirSpec);
        }
        return resolved;
    }

    public DatasheetUiState.LastViewEntry getLastDisplayedView(String datasheetId, String subject) {
        String cleanId = validateId(datasheetId);
        Path dsDir;
        synchronized (registryLock) {
            if (!Files.exists(manifestPath(cleanId))) {
                return null;
            }
            dsDir = dataDirFor(cleanId);
        }
        DatasheetUiState uiState = readUiStateFile(dsDir);
        if (uiState == null || uiState.lastViews().isEmpty()) {
            return null;
        }
        return uiState.lastViews().get(normalizeUiSubject(subject));
    }

    public DatasheetUiState.LastViewEntry setLastDisplayedView(
            String datasheetId,
            String subject,
            DatasheetUiState.LastDisplayedView view,
            Long updatedAt) {
        String cleanId = validateId(datasheetId);
        Path dsDir;
        synchronized (registryLock) {
            if (!Files.exists(manifestPath(cleanId))) {
                throw new DatasheetNotFoundException("Datasheet not found: " + cleanId);
            }
            dsDir = dataDirFor(cleanId);
        }
        String normalizedSubject = normalizeUiSubject(subject);
        long ts = (updatedAt != null && updatedAt > 0L) ? updatedAt : System.currentTimeMillis();

        synchronized (registryLock) {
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
    }

    public List<Map<String, Object>> listSummaries() {
        List<String> ids;
        synchronized (registryLock) {
            migrateLegacyFlatManifests();
            ids = discoverDatasheetIds();
        }
        String currentDefault = this.defaultDatasheetId;
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : ids) {
            Path dsDir;
            synchronized (registryLock) {
                dsDir = dataDirFor(id);
            }
            Path file = dsDir.resolve(MANIFEST_FILE);
            try {
                DatasheetRuntime loaded = getLoadedRuntime(id);
                DatasheetManifest m = (loaded != null)
                        ? loaded.getManifest()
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
                item.put("uri", SiteUri.forDatasheet(config.siteId(), m.id()).toString());
                item.put("loaded", loaded != null);
                item.put("isDefault", m.id().equals(currentDefault));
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

    public DatasheetManifest createDatasheet(
            String id,
            String name,
            String description,
            String cloneFromId,
            Path customDataDir) {
        return createDatasheet(id, name, description, cloneFromId, customDataDir, null);
    }

    public DatasheetManifest createDatasheet(
            String id,
            String name,
            String description,
            String cloneFromId,
            Path customDataDir,
            String customCodeDir) {
        String cleanId = validateId(id);
        synchronized (registryLock) {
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
            String now = Instant.now().toString();

            try {
                Files.createDirectories(targetDir);
            } catch (IOException e) {
                throw new IllegalStateException("Failed creating datasheet dataDir '" + targetDir + "': " + e.getMessage(), e);
            }

            DatasheetManifest created;
            if (cloneFromId != null && !cloneFromId.isBlank()) {
                String sourceId = validateId(cloneFromId);
                if (!datasheetExists(sourceId)) {
                    throw new DatasheetNotFoundException("Source datasheet not found: " + sourceId);
                }
                DatasheetRuntime sourceRt = getLoadedRuntime(sourceId);
                DatasheetManifest sourceManifest;
                DatasourceCatalog sourceCatalog = null;
                if (sourceRt != null) {
                    sourceRt.checkpointDatasources();
                    sourceManifest = sourceRt.persist();
                    sourceCatalog = sourceRt.getCatalog();
                } else {
                    sourceManifest = readManifestFile(sourceId);
                }
                Path sourceDir = dataDirFor(sourceId);
                cloneDatasheetFiles(sourceManifest, sourceCatalog, sourceDir, targetDir, resolvedTargetCodeDir);
                created = sourceManifest.toBuilder()
                        .id(cleanId)
                        .name((name == null || name.isBlank()) ? cleanId : name.trim())
                        .description(description != null ? description : sourceManifest.description())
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
            return created;
        }
    }

    public DatasheetManifest mountDatasheet(Path directory, String idOverride) {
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
        synchronized (registryLock) {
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
            return normalized;
        }
    }

    public void updateMetadata(String id, String name, String description) {
        updateMetadata(id, name, description, null, false);
    }

    public void updateMetadata(
            String id,
            String name,
            String description,
            String codeDir,
            boolean updateCodeDir) {
        updateMetadata(id, name, description, codeDir, updateCodeDir, null, false);
    }

    public DatasheetManifest updateMetadata(
            String id,
            String name,
            String description,
            String codeDir,
            boolean updateCodeDir,
            McpPolicyConfig mcpPolicy,
            boolean updateMcpPolicy) {
        String cleanId = validateId(id);
        DatasheetRuntime rt = getLoadedRuntime(cleanId);
        if (rt != null) {
            return rt.updateMetadata(name, description, codeDir, updateCodeDir, mcpPolicy, updateMcpPolicy);
        }
        synchronized (registryLock) {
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
            if (updateMcpPolicy) {
                builder.mcpPolicy((mcpPolicy == null || mcpPolicy.isEmpty()) ? null : mcpPolicy);
            }
            DatasheetManifest updated = builder.build();
            writeManifestFile(updated, dataDirFor(cleanId));
            return updated;
        }
    }

    /**
     * Reads the persisted per-Datasheet {@link McpPolicyConfig} without loading an unloaded runtime
     * or opening SQL pools. Safely returns {@code null} for null, blank, invalid, or non-existent IDs.
     */
    public McpPolicyConfig getMcpPolicy(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            String cleanId = validateId(id);
            DatasheetRuntime rt = getLoadedRuntime(cleanId);
            if (rt != null) {
                return rt.getMcpPolicy();
            }
            if (!exists(cleanId)) {
                return null;
            }
            return readManifestFile(cleanId).mcpPolicy();
        } catch (IllegalArgumentException e) {
            return null;
        } catch (Exception e) {
            log.debug("Failed reading MCP policy for datasheet '{}': {}", id, e.getMessage());
            return null;
        }
    }

    public void deleteDatasheet(String id) {
        deleteDatasheet(id, false);
    }

    public void deleteDatasheet(String id, boolean deleteExternalDir) {
        String cleanId = validateId(id);
        String newDefault = null;
        synchronized (registryLock) {
            List<String> allIds = discoverDatasheetIds();
            if (!allIds.contains(cleanId) && !Files.exists(manifestPath(cleanId))) {
                throw new DatasheetNotFoundException("Datasheet not found: " + cleanId);
            }
            if (allIds.size() <= 1) {
                throw new IllegalArgumentException("Cannot delete the only remaining datasheet on this Site");
            }
            if (cleanId.equals(defaultDatasheetId)) {
                newDefault = allIds.stream()
                        .filter(other -> !other.equals(cleanId))
                        .min(String.CASE_INSENSITIVE_ORDER)
                        .orElseThrow();
            }
            unloadDatasheet(cleanId);

            Path targetDir = dataDirFor(cleanId);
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
            if (newDefault != null) {
                this.defaultDatasheetId = newDefault;
                writeDefaultIdPointer(newDefault);
            }
        }
        if (newDefault != null) {
            eventBus.publishSiteEvent("DATASHEET_DEFAULT_CHANGED", null, newDefault, null);
        }
    }

    public DatasheetManifest exportDatasheet(String id, boolean redactSecrets) {
        DatasheetManifest manifest = readStoredManifest(id);
        return redactSecrets ? manifest.redactedCopy() : manifest;
    }

    public DatasheetManifest importDatasheet(DatasheetManifest incoming, boolean overwrite) {
        if (incoming == null) {
            throw new IllegalArgumentException("Datasheet manifest must not be null");
        }
        String cleanId = validateId(incoming.id());
        validateManifestGitRepoPaths(incoming);
        boolean wasLoaded;
        DatasheetManifest normalized;
        synchronized (registryLock) {
            if (datasheetExists(cleanId) && !overwrite) {
                throw new IllegalArgumentException("Datasheet already exists: " + cleanId);
            }
            wasLoaded = isLoaded(cleanId);
            if (wasLoaded) {
                unloadDatasheet(cleanId);
            }
            Path targetDir = dataDirFor(cleanId);
            normalized = incoming.toBuilder().id(cleanId).updatedAt(Instant.now().toString()).build();
            writeManifestFile(normalized, targetDir);
        }
        if (wasLoaded) {
            getOrLoadRuntime(cleanId);
        }
        return normalized;
    }

    public boolean exists(String id) {
        synchronized (registryLock) {
            return datasheetExists(validateId(id));
        }
    }

    public List<String> listDatasheetIds() {
        synchronized (registryLock) {
            return discoverDatasheetIds();
        }
    }

    public DatasheetManifest readStoredManifest(String id) {
        String cleanId = validateId(id);
        DatasheetRuntime rt = getLoadedRuntime(cleanId);
        if (rt != null) {
            return rt.persist();
        }
        synchronized (registryLock) {
            return readManifestFile(cleanId);
        }
    }

    public DatasheetManifest installRestoredDatasheet(
            Path stagingDir,
            DatasheetManifest finalManifest,
            Path customDataDir,
            boolean overwrite,
            boolean setDefault) {
        if (stagingDir == null || !Files.isDirectory(stagingDir)) {
            throw new IllegalArgumentException("Staging directory does not exist: " + stagingDir);
        }
        if (finalManifest == null) {
            throw new IllegalArgumentException("Final datasheet manifest must not be null");
        }
        String cleanId = validateId(finalManifest.id());
        validateManifestGitRepoPaths(finalManifest);

        boolean wasLoaded;
        DatasheetManifest normalized;
        synchronized (registryLock) {
            boolean exists = datasheetExists(cleanId);
            if (exists && !overwrite) {
                throw new IllegalStateException("Datasheet already exists: " + cleanId);
            }
            Path targetDir = (customDataDir != null)
                    ? resolveTargetCreateDir(cleanId, customDataDir)
                    : dataDirFor(cleanId);
            Path defaultDir = defaultDataDirFor(cleanId);

            wasLoaded = isLoaded(cleanId);
            if (wasLoaded) {
                unloadDatasheet(cleanId);
            }

            Path parent = targetDir.getParent() != null ? targetDir.getParent() : datasheetsRoot();
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            Path tempCopy = parent.resolve("." + cleanId + ".restore-staging-" + suffix);
            Path backupDir = parent.resolve("." + cleanId + ".restore-backup-" + suffix);
            normalized = finalManifest.toBuilder()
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
                    throw moveErr;
                }
            } catch (IOException e) {
                FileTreeSupport.deleteDirectoryQuietly(tempCopy);
                throw new IllegalStateException("Failed installing restored datasheet '" + cleanId + "': " + e.getMessage(), e);
            }

            if (!targetDir.equals(defaultDir)) {
                registerCustomDataDir(cleanId, targetDir);
            } else if (customDataDir == null) {
                unregisterCustomDataDir(cleanId);
            }
        }

        if (wasLoaded) {
            getOrLoadRuntime(cleanId);
        }
        if (setDefault) {
            setDefaultDatasheetId(cleanId);
        }
        return normalized;
    }

    /**
     * Installs a datasheet directory (typically extracted from a {@code .dsapp.zip} bundle)
     * as its own Datasheet workspace, ensuring {@code appToEnsure} is included in the manifest.
     */
    public DatasheetManifest installDatasheetFromDirectory(
            Path sourceDir,
            String targetDatasheetId,
            ApplicationDefinition appToEnsure,
            boolean overwrite,
            boolean setDefault) {
        if (sourceDir == null || !Files.isDirectory(sourceDir)) {
            throw new IllegalArgumentException("Source datasheet directory does not exist: " + sourceDir);
        }
        Path manifestFile = sourceDir.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            throw new IllegalArgumentException("Missing " + MANIFEST_FILE + " in " + sourceDir);
        }
        String cleanId = validateId(targetDatasheetId);

        DatasheetManifest incoming;
        try {
            incoming = JsonSupport.MAPPER.readValue(manifestFile.toFile(), DatasheetManifest.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed reading bundle datasheet manifest: " + e.getMessage(), e);
        }
        validateManifestGitRepoPaths(incoming);

        boolean wasLoaded;
        DatasheetManifest normalized;
        synchronized (registryLock) {
            boolean exists = datasheetExists(cleanId);
            if (exists && !overwrite) {
                throw new IllegalStateException("Datasheet already exists: " + cleanId);
            }
            wasLoaded = isLoaded(cleanId);
            if (wasLoaded) {
                unloadDatasheet(cleanId);
            }

            Path targetDir = dataDirFor(cleanId);
            Path parent = targetDir.getParent() != null ? targetDir.getParent() : datasheetsRoot();
            Path stagingDir = parent.resolve("." + cleanId + ".staging-" + UUID.randomUUID().toString().substring(0, 8));
            Path backupDir = parent.resolve("." + cleanId + ".backup-" + UUID.randomUUID().toString().substring(0, 8));
            List<ApplicationDefinition> apps = mergeApplicationIntoList(incoming.applications(), appToEnsure);
            normalized = incoming.toBuilder()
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
        }

        if (wasLoaded) {
            getOrLoadRuntime(cleanId);
        }
        if (setDefault) {
            setDefaultDatasheetId(cleanId);
        }
        return normalized;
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

    static Path resolveSafeGitRepoPath(DatasheetManifest.GitRepoSpec repo, Path dsDir, Path siteBaseDir) {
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
        Path siteNorm = siteBaseDir.toAbsolutePath().normalize();
        Path legacyCandidate = siteNorm.resolve(rawPath).normalize();
        if (!Files.exists(dsCandidate) && legacyCandidate.startsWith(siteNorm) && Files.exists(legacyCandidate)) {
            return legacyCandidate;
        }
        return dsCandidate;
    }

    private void cloneDatasheetFiles(
            DatasheetManifest sourceManifest,
            DatasourceCatalog sourceCatalog,
            Path sourceDir,
            Path targetDir,
            Path targetCodeDir) {
        Path srcCodeDir = resolveCodeDir(sourceDir, sourceManifest.codeDir());
        if (Files.isDirectory(srcCodeDir)) {
            try {
                copyCodeDirectoryFiltered(srcCodeDir, targetCodeDir);
                Path srcGit = srcCodeDir.resolve(".git");
                if (Files.isDirectory(srcGit)) {
                    FileTreeSupport.copyDirectoryRecursively(srcGit, targetCodeDir.resolve(".git"));
                }
            } catch (IOException e) {
                throw new IllegalStateException("Failed cloning code workspace: " + e.getMessage(), e);
            }
        }
        for (DatasourceConfig sql : sourceManifest.sqlDatasources()) {
            DatasourceCatalog.resolveSqliteFilePath(sql.jdbcUrl(), sourceDir).ifPresent(srcDb -> {
                if (srcDb.startsWith(sourceDir) && Files.isRegularFile(srcDb)) {
                    if (sourceCatalog != null) {
                        sourceCatalog.checkpointSqliteIfOpen(sql.id());
                    }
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
            DatasourceCatalog.resolveH2FilePath(sql.jdbcUrl(), sourceDir).ifPresent(srcDb -> {
                if (srcDb.startsWith(sourceDir) && Files.isRegularFile(srcDb)) {
                    Path rel = sourceDir.relativize(srcDb);
                    Path destDb = targetDir.resolve(rel);
                    try {
                        if (destDb.getParent() != null) {
                            Files.createDirectories(destDb.getParent());
                        }
                        if (sourceCatalog != null && sourceCatalog.exists(sql.id())) {
                            sourceCatalog.backupH2IfOpen(sql.id(), destDb);
                        } else {
                            Files.copy(srcDb, destDb, StandardCopyOption.REPLACE_EXISTING);
                        }
                    } catch (IOException e) {
                        throw new IllegalStateException(
                                "Failed cloning H2 database '" + sql.id() + "' to " + destDb + ": " + e.getMessage(), e);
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
                        FileTreeSupport.copyDirectoryRecursively(srcRepo, destRepo);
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
                FileTreeSupport.copyDirectoryRecursively(srcDerived, targetDir.resolve("derived"));
            } catch (IOException e) {
                throw new IllegalStateException("Failed cloning derived storage: " + e.getMessage(), e);
            }
        }

        Path srcMigrations = sourceDir.resolve("migrations");
        if (Files.isDirectory(srcMigrations)) {
            try {
                FileTreeSupport.copyDirectoryRecursively(srcMigrations, targetDir.resolve("migrations"));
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
        if (rootGitOpsDatasheetId != null && rootGitOpsDatasheetId.equalsIgnoreCase(datasheetId)) {
            return config.dataDir().toAbsolutePath().normalize();
        }
        Map<String, Path> registry = loadCustomDirRegistry();
        Path custom = registry.get(datasheetId);
        return custom != null ? custom : defaultDataDirFor(datasheetId);
    }

    private Path manifestPath(String id) {
        return dataDirFor(id).resolve(MANIFEST_FILE);
    }

    private Path defaultPointerPath() {
        return datasheetsRoot().resolve(DEFAULT_POINTER_FILE);
    }

    private Path legacyActivePointerPath() {
        return datasheetsRoot().resolve(LEGACY_ACTIVE_POINTER_FILE);
    }

    private Path registryPath() {
        return datasheetsRoot().resolve(REGISTRY_FILE);
    }

    private Path resolveTargetCreateDir(String cleanId, Path customDataDir) {
        if (customDataDir == null) {
            return defaultDataDirFor(cleanId);
        }
        Path normalized = customDataDir.toAbsolutePath().normalize();
        Path siteDir = config.dataDir().toAbsolutePath().normalize();
        if (normalized.equals(siteDir) || normalized.equals(datasheetsRoot())) {
            throw new IllegalArgumentException(
                    "Datasheet dataDir cannot be the Site root dataDir or datasheets index directory: " + normalized);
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
        if (rootGitOpsDatasheetId != null) {
            ids.add(rootGitOpsDatasheetId);
        }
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
            Path siteDir = config.dataDir().toAbsolutePath().normalize();
            Map<String, Path> resolved = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : raw.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isBlank()) {
                    continue;
                }
                Path p = Path.of(entry.getValue().trim());
                Path abs = p.isAbsolute() ? p.normalize() : siteDir.resolve(p).normalize();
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
            Path siteDir = config.dataDir().toAbsolutePath().normalize();
            Map<String, String> serialized = new LinkedHashMap<>();
            for (Map.Entry<String, Path> entry : registry.entrySet()) {
                Path abs = entry.getValue().toAbsolutePath().normalize();
                String stored = abs.startsWith(siteDir)
                        ? siteDir.relativize(abs).toString().replace('\\', '/')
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
            throw new DatasheetNotFoundException("Datasheet not found: " + id);
        }
        try {
            return JsonSupport.MAPPER.readValue(file.toFile(), DatasheetManifest.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed reading datasheet manifest '" + id + "': " + e.getMessage(), e);
        }
    }

    void writeManifestFile(DatasheetManifest manifest, Path targetDir) {
        try {
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(manifest);
            FileTreeSupport.writeStringAtomically(targetDir.resolve(MANIFEST_FILE), json);
        } catch (Exception e) {
            throw new IllegalStateException("Failed writing datasheet manifest '" + manifest.id() + "': " + e.getMessage(), e);
        }
    }

    private String readDefaultIdPointer() {
        for (Path ptr : List.of(defaultPointerPath(), legacyActivePointerPath())) {
            if (!Files.exists(ptr)) {
                continue;
            }
            try {
                String raw = Files.readString(ptr, StandardCharsets.UTF_8).trim();
                if (!raw.isEmpty()) {
                    return raw;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private void writeDefaultIdPointer(String id) {
        try {
            FileTreeSupport.writeStringAtomically(defaultPointerPath(), id);
        } catch (Exception e) {
            log.warn("Could not write default datasheet pointer: {}", e.getMessage());
        }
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
