package org.reldb.datasheet.cell.engine.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Shared safe filesystem helpers providing atomic writes, symlink-safe recursive copies,
 * recursive cleanup, and Zip-Slip/Zip-Bomb protected extraction.
 */
public final class FileTreeSupport {

    public static final int DEFAULT_MAX_ZIP_ENTRIES = 10_000;
    public static final long DEFAULT_MAX_ZIP_BYTES = 512L * 1024L * 1024L;

    private FileTreeSupport() {
    }

    public static void writeStringAtomically(Path target, String content) throws IOException {
        writeStringAtomically(target, content, StandardCharsets.UTF_8);
    }

    public static void writeStringAtomically(Path target, String content, Charset charset) throws IOException {
        writeBytesAtomically(target, content.getBytes(charset == null ? StandardCharsets.UTF_8 : charset));
    }

    public static void writeBytesAtomically(Path target, byte[] bytes) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = (parent != null ? parent : Path.of("."))
                .resolve("." + normalized.getFileName() + "." + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
        try {
            Files.write(temp, bytes);
            moveAtomically(temp, normalized);
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    public static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void copyDirectoryRecursively(Path source, Path target) throws IOException {
        Path normSource = source.toAbsolutePath().normalize();
        Path normTarget = target.toAbsolutePath().normalize();
        Files.createDirectories(normTarget);
        try (Stream<Path> walk = Files.walk(normSource)) {
            for (Path srcPath : walk.toList()) {
                if (Files.isSymbolicLink(srcPath)) {
                    continue;
                }
                Path fileName = srcPath.getFileName();
                if (fileName != null && ".DS_Store".equals(fileName.toString())) {
                    continue;
                }
                Path rel = normSource.relativize(srcPath);
                Path destPath = normTarget.resolve(rel).normalize();
                if (!destPath.startsWith(normTarget)) {
                    throw new IOException("Blocked unsafe path outside target directory: " + rel);
                }
                if (Files.isDirectory(srcPath, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(destPath);
                } else if (Files.isRegularFile(srcPath, LinkOption.NOFOLLOW_LINKS)) {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent());
                    }
                    Files.copy(srcPath, destPath, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                }
            }
        }
    }

    public static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
        }
    }

    public static void unzipSafely(Path zipFile, Path targetDir) throws IOException {
        unzipSafely(zipFile, targetDir, DEFAULT_MAX_ZIP_ENTRIES, DEFAULT_MAX_ZIP_BYTES);
    }

    public static void unzipSafely(Path zipFile, Path targetDir, int maxEntries, long maxTotalBytes) throws IOException {
        try (InputStream in = Files.newInputStream(zipFile)) {
            unzipSafely(in, targetDir, maxEntries, maxTotalBytes);
        }
    }

    public static void unzipSafely(InputStream zipInput, Path targetDir, int maxEntries, long maxTotalBytes) throws IOException {
        Path normRoot = targetDir.toAbsolutePath().normalize();
        Files.createDirectories(normRoot);
        int entryCount = 0;
        long totalBytes = 0L;
        byte[] buffer = new byte[8192];

        try (ZipInputStream zis = new ZipInputStream(zipInput, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > maxEntries) {
                    throw new IOException("ZIP archive exceeds maximum allowed entry count (" + maxEntries + ")");
                }
                String entryName = entry.getName();
                if (entryName.contains("\0")) {
                    throw new IOException("Blocked unsafe ZIP entry name");
                }
                Path destPath = normRoot.resolve(entryName).normalize();
                if (!destPath.startsWith(normRoot)) {
                    throw new IOException("Blocked unsafe ZIP entry outside target directory: " + entryName);
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(destPath);
                } else {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent());
                    }
                    try (OutputStream out = Files.newOutputStream(destPath)) {
                        int read;
                        while ((read = zis.read(buffer)) >= 0) {
                            totalBytes += read;
                            if (totalBytes > maxTotalBytes) {
                                throw new IOException(
                                        "ZIP archive exceeds maximum allowed uncompressed size (" + maxTotalBytes + " bytes)");
                            }
                            out.write(buffer, 0, read);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
    }
}
