package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.JsonSupport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

/**
 * Seeds a writable {@code dataDir} from a bundled template directory on first launch.
 *
 * <p>Supports two seed layouts:
 * <ul>
 *     <li>A full Cell data directory containing {@code datasheets/<id>/manifest.json}.</li>
 *     <li>A single standalone datasheet directory containing {@code manifest.json} at its root.</li>
 * </ul>
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SeedDataInitializer {

    private static final String MANIFEST_FILE = "manifest.json";
    private static final String DATASHEETS_DIR = "datasheets";
    private static final String ACTIVE_POINTER_FILE = "active.txt";

    /**
     * Copies {@code seedDir} into {@code dataDir} when {@code dataDir} has not yet been initialized
     * with any datasheets. Existing user data in {@code dataDir} is never overwritten.
     *
     * @return {@code true} if seed data was copied into {@code dataDir}, {@code false} otherwise
     */
    public static boolean seedIfNeeded(Path dataDir, Path seedDir) throws IOException {
        if (dataDir == null || seedDir == null || !Files.isDirectory(seedDir)) {
            return false;
        }
        Path targetDataDir = dataDir.toAbsolutePath().normalize();
        Path sourceSeedDir = seedDir.toAbsolutePath().normalize();
        if (sourceSeedDir.equals(targetDataDir) || hasExistingDatasheets(targetDataDir)) {
            return false;
        }

        if (Files.isDirectory(sourceSeedDir.resolve(DATASHEETS_DIR))) {
            copyDirectoryRecursively(sourceSeedDir, targetDataDir);
            log.info("Initialized datasheet workspace in {} from bundled seed {}", targetDataDir, sourceSeedDir);
            return true;
        }

        Path rootManifest = sourceSeedDir.resolve(MANIFEST_FILE);
        if (Files.isRegularFile(rootManifest)) {
            String datasheetId = readDatasheetId(rootManifest);
            Path datasheetsRoot = targetDataDir.resolve(DATASHEETS_DIR);
            Path targetDatasheetDir = datasheetsRoot.resolve(datasheetId);
            copyDirectoryRecursively(sourceSeedDir, targetDatasheetDir);
            if (!"default".equals(datasheetId)) {
                Files.createDirectories(datasheetsRoot);
                Files.writeString(datasheetsRoot.resolve(ACTIVE_POINTER_FILE), datasheetId, StandardCharsets.UTF_8);
            }
            log.info("Initialized datasheet '{}' in {} from bundled seed {}", datasheetId, targetDatasheetDir, sourceSeedDir);
            return true;
        }

        log.warn("Ignoring seed directory {} (expected '{}/' or '{}' at root)", sourceSeedDir, DATASHEETS_DIR, MANIFEST_FILE);
        return false;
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
