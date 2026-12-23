package org.reldb.datasheet.server;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.store.DatasheetManifest;
import org.reldb.datasheet.util.FileTreeSupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Seeds a writable {@code dataDir} from a bundled template directory or {@code .dsapp.zip} archive on first launch.
 *
 * <p>Supports four seed layouts:
 * <ul>
 *     <li>A full Cell data directory containing {@code datasheets/<id>/manifest.json}.</li>
 *     <li>A single standalone datasheet directory containing {@code manifest.json} at its root.</li>
 *     <li>An extracted application bundle directory containing {@code application.json} and {@code datasheet/manifest.json}.</li>
 *     <li>A {@code .dsapp.zip} / {@code .zip} application or standalone archive.</li>
 * </ul>
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SeedDataInitializer {

    private static final String MANIFEST_FILE = "manifest.json";
    private static final String APP_MANIFEST_FILE = "application.json";
    private static final String BUNDLE_DATASHEET_DIR = "datasheet";
    private static final String DATASHEETS_DIR = "datasheets";
    private static final String DEFAULT_POINTER_FILE = "default.txt";

    /**
     * Copies {@code seedDir} into {@code dataDir} when {@code dataDir} has not yet been initialized
     * with any datasheets. Existing user data in {@code dataDir} is never overwritten.
     *
     * @return {@code true} if seed data was copied into {@code dataDir}, {@code false} otherwise
     */
    public static boolean seedIfNeeded(Path dataDir, Path seedDir) throws IOException {
        if (dataDir == null || seedDir == null || !Files.exists(seedDir)) {
            return false;
        }
        Path targetDataDir = dataDir.toAbsolutePath().normalize();
        Path sourceSeed = seedDir.toAbsolutePath().normalize();
        if (sourceSeed.equals(targetDataDir) || hasExistingDatasheets(targetDataDir)) {
            return false;
        }

        if (Files.isRegularFile(sourceSeed)
                && sourceSeed.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            Path extractDir = Files.createTempDirectory("datasheet-seed-zip-");
            try {
                FileTreeSupport.unzipSafely(sourceSeed, extractDir);
                Path resolvedRoot = resolveWrappedSeedRoot(extractDir);
                return seedIfNeeded(targetDataDir, resolvedRoot);
            } finally {
                FileTreeSupport.deleteDirectoryQuietly(extractDir);
            }
        }

        if (!Files.isDirectory(sourceSeed)) {
            return false;
        }

        if (Files.isDirectory(sourceSeed.resolve(DATASHEETS_DIR))) {
            FileTreeSupport.copyDirectoryRecursively(sourceSeed, targetDataDir);
            log.info("Initialized datasheet workspace in {} from bundled seed {}", targetDataDir, sourceSeed);
            return true;
        }

        Path appManifestFile = sourceSeed.resolve(APP_MANIFEST_FILE);
        Path bundleDatasheetDir = sourceSeed.resolve(BUNDLE_DATASHEET_DIR);
        if (Files.isRegularFile(appManifestFile) && Files.isRegularFile(bundleDatasheetDir.resolve(MANIFEST_FILE))) {
            Path copiedDir = installSingleDatasheetDir(targetDataDir, bundleDatasheetDir);
            ensureBundleApplicationInManifest(copiedDir.resolve(MANIFEST_FILE), appManifestFile);
            log.info("Initialized application seed in {} from bundle directory {}", copiedDir, sourceSeed);
            return true;
        }

        Path backupManifestFile = sourceSeed.resolve("backup.json");
        if (Files.isRegularFile(backupManifestFile) && Files.isRegularFile(bundleDatasheetDir.resolve(MANIFEST_FILE))) {
            Path copiedDir = installSingleDatasheetDir(targetDataDir, bundleDatasheetDir);
            log.info("Initialized datasheet seed in {} from backup archive directory {}", copiedDir, sourceSeed);
            return true;
        }

        Path rootManifest = sourceSeed.resolve(MANIFEST_FILE);
        if (Files.isRegularFile(rootManifest)) {
            Path copiedDir = installSingleDatasheetDir(targetDataDir, sourceSeed);
            log.info("Initialized datasheet in {} from bundled seed {}", copiedDir, sourceSeed);
            return true;
        }

        log.warn("Ignoring seed directory {} (expected '{}/', '{}', or '{}' + '{}/{}')",
                sourceSeed, DATASHEETS_DIR, MANIFEST_FILE, APP_MANIFEST_FILE, BUNDLE_DATASHEET_DIR, MANIFEST_FILE);
        return false;
    }

    private static Path installSingleDatasheetDir(Path targetDataDir, Path datasheetSourceDir) throws IOException {
        Path rootManifest = datasheetSourceDir.resolve(MANIFEST_FILE);
        String datasheetId = readDatasheetId(rootManifest);
        Path datasheetsRoot = targetDataDir.resolve(DATASHEETS_DIR);
        Path targetDatasheetDir = datasheetsRoot.resolve(datasheetId);
        FileTreeSupport.copyDirectoryRecursively(datasheetSourceDir, targetDatasheetDir);
        if (!"default".equals(datasheetId)) {
            Files.createDirectories(datasheetsRoot);
            FileTreeSupport.writeStringAtomically(datasheetsRoot.resolve(DEFAULT_POINTER_FILE), datasheetId);
        }
        return targetDatasheetDir;
    }

    private static void ensureBundleApplicationInManifest(Path targetManifestFile, Path appManifestFile) {
        try {
            ApplicationDefinition app = ApplicationPackageService.readApplicationFromManifestFile(appManifestFile);
            DatasheetManifest manifest = JsonSupport.MAPPER.readValue(targetManifestFile.toFile(), DatasheetManifest.class);
            boolean present = manifest.applications().stream()
                    .anyMatch(a -> a != null && a.id().equalsIgnoreCase(app.id()));
            if (!present) {
                List<ApplicationDefinition> updatedApps = new ArrayList<>(manifest.applications());
                updatedApps.add(app);
                DatasheetManifest updated = manifest.toBuilder()
                        .applications(updatedApps)
                        .build();
                String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(updated);
                FileTreeSupport.writeStringAtomically(targetManifestFile, json);
            }
        } catch (Exception e) {
            log.warn("Could not merge application manifest {} into {}: {}",
                    appManifestFile, targetManifestFile, e.getMessage());
        }
    }

    private static Path resolveWrappedSeedRoot(Path extractDir) throws IOException {
        if (Files.isRegularFile(extractDir.resolve(APP_MANIFEST_FILE))
                || Files.isRegularFile(extractDir.resolve(MANIFEST_FILE))
                || Files.isDirectory(extractDir.resolve(DATASHEETS_DIR))) {
            return extractDir;
        }
        Path libSeed = extractDir.resolve("lib").resolve("seed-data");
        if (Files.isDirectory(libSeed)) {
            return libSeed;
        }
        try (Stream<Path> children = Files.list(extractDir)) {
            List<Path> dirs = children.filter(Files::isDirectory).toList();
            if (dirs.size() == 1) {
                Path only = dirs.getFirst();
                Path nestedLibSeed = only.resolve("lib").resolve("seed-data");
                if (Files.isDirectory(nestedLibSeed)) {
                    return nestedLibSeed;
                }
                return only;
            }
        }
        return extractDir;
    }

    private static boolean hasExistingDatasheets(Path dataDir) {
        if (Files.isRegularFile(dataDir.resolve(MANIFEST_FILE))) {
            return true;
        }
        Path datasheetsRoot = dataDir.resolve(DATASHEETS_DIR);
        if (!Files.isDirectory(datasheetsRoot)) {
            return false;
        }
        Path registryFile = datasheetsRoot.resolve("registry.json");
        if (Files.isRegularFile(registryFile)) {
            try {
                JsonNode reg = JsonSupport.MAPPER.readTree(registryFile.toFile());
                if (reg != null && reg.isObject() && !reg.isEmpty()) {
                    return true;
                }
            } catch (IOException ignored) {
            }
        }
        try (Stream<Path> stream = Files.list(datasheetsRoot)) {
            return stream
                    .filter(Files::isDirectory)
                    .anyMatch(dir -> Files.isRegularFile(dir.resolve(MANIFEST_FILE)));
        } catch (IOException e) {
            return false;
        }
    }

    private static String readDatasheetId(Path manifestFile) {
        try {
            JsonNode root = JsonSupport.MAPPER.readTree(manifestFile.toFile());
            String id = root.path("id").asText("").trim();
            if (!id.isEmpty() && id.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
                return id;
            }
        } catch (Exception e) {
            log.warn("Could not read datasheet id from {}: {}", manifestFile, e.getMessage());
        }
        return "default";
    }
}
