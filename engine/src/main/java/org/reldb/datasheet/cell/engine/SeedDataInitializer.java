package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.app.ApplicationPackageService;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManifest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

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
    private static final String ACTIVE_POINTER_FILE = "active.txt";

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
                unzipSafely(sourceSeed, extractDir);
                Path resolvedRoot = resolveWrappedSeedRoot(extractDir);
                return seedIfNeeded(targetDataDir, resolvedRoot);
            } finally {
                deleteDirectoryQuietly(extractDir);
            }
        }

        if (!Files.isDirectory(sourceSeed)) {
            return false;
        }

        if (Files.isDirectory(sourceSeed.resolve(DATASHEETS_DIR))) {
            copyDirectoryRecursively(sourceSeed, targetDataDir);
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
        copyDirectoryRecursively(datasheetSourceDir, targetDatasheetDir);
        if (!"default".equals(datasheetId)) {
            Files.createDirectories(datasheetsRoot);
            Files.writeString(datasheetsRoot.resolve(ACTIVE_POINTER_FILE), datasheetId, StandardCharsets.UTF_8);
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
                DatasheetManifest updated = new DatasheetManifest(
                        manifest.id(),
                        manifest.name(),
                        manifest.description(),
                        manifest.createdAt(),
                        manifest.updatedAt(),
                        manifest.sqlDatasources(),
                        manifest.restDatasources(),
                        manifest.dsDatasources(),
                        manifest.derivedDatasources(),
                        manifest.gitRepos(),
                        manifest.exposedResources(),
                        manifest.hooks(),
                        manifest.endpoints(),
                        manifest.peers(),
                        manifest.lookups(),
                        manifest.datasourceRenames(),
                        manifest.programmaticDatasources(),
                        manifest.defaultDatasourceId(),
                        manifest.customTypes(),
                        manifest.columnTypes(),
                        manifest.autoGeneratedColumns(),
                        manifest.fileDatasources(),
                        manifest.forms(),
                        updatedApps);
                String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(updated);
                Files.writeString(targetManifestFile, json, StandardCharsets.UTF_8);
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

    private static void unzipSafely(Path zipFile, Path targetDir) throws IOException {
        Path normRoot = targetDir.toAbsolutePath().normalize();
        Files.createDirectories(normRoot);
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipFile), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                Path destPath = normRoot.resolve(entry.getName()).normalize();
                if (!destPath.startsWith(normRoot)) {
                    throw new IOException("Blocked unsafe ZIP entry outside target directory: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(destPath);
                } else {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent());
                    }
                    Files.copy(zis, destPath, StandardCopyOption.REPLACE_EXISTING);
                }
                zis.closeEntry();
            }
        }
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
        }
    }

    private static boolean hasExistingDatasheets(Path dataDir) {
        if (Files.isRegularFile(dataDir.resolve(MANIFEST_FILE))) {
            return true;
        }
        Path datasheetsRoot = dataDir.resolve(DATASHEETS_DIR);
        if (!Files.isDirectory(datasheetsRoot)) {
            return false;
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

    private static void copyDirectoryRecursively(Path source, Path target) throws IOException {
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path srcPath : walk.toList()) {
                Path fileName = srcPath.getFileName();
                if (fileName != null && ".DS_Store".equals(fileName.toString())) {
                    continue;
                }
                Path destPath = target.resolve(source.relativize(srcPath));
                if (Files.isDirectory(srcPath)) {
                    Files.createDirectories(destPath);
                } else {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent());
                    }
                    Files.copy(srcPath, destPath, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
