package org.reldb.datasheet.cell.engine.git;

import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.reldb.datasheet.cell.sdk.QueryResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Projects Git repositories as virtual relational tables ("Git-as-a-Database") using JGit.
 *
 * <p>Allows the Dynamic Grid UI to browse commits, branches, and source files identically
 * to SQL tables, and translates cell edits in {@code Source_Files} directly into Git commits.</p>
 */
@Slf4j
public class GitRepositoryManager implements AutoCloseable {

    private static final Pattern SAFE_REPO_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final int MAX_TEXT_PREVIEW_BYTES = 2 * 1024 * 1024;

    private final Map<String, Path> repoPaths = new ConcurrentHashMap<>();

    public synchronized void registerOrInitRepo(String repoName, Path directory) throws IOException, GitAPIException {
        Files.createDirectories(directory);
        if (!Files.exists(directory.resolve(".git"))) {
            try (Git git = Git.init().setDirectory(directory.toFile()).setInitialBranch("main").call()) {
                log.info("Initialized Git logic repository '{}' at {}", repoName, git.getRepository().getWorkTree());
            }
        } else {
            log.info("Registered existing Git logic repository '{}' at {}", repoName, directory);
        }
        repoPaths.put(repoName, directory);
    }

    public synchronized void renameRepository(String oldName, String newName, Path managedReposDir) throws IOException {
        String cleanOld = normalizeRepoName(oldName);
        String cleanNew = normalizeRepoName(newName);
        if (cleanOld.isBlank() || cleanNew.isBlank()) {
            throw new IllegalArgumentException("Git repository name must not be blank");
        }
        if (!SAFE_REPO_NAME.matcher(cleanNew).matches() || cleanNew.contains("..")) {
            throw new IllegalArgumentException("Invalid Git repository name: " + newName);
        }
        String actualOld = repoPaths.keySet().stream()
                .filter(k -> k.equalsIgnoreCase(cleanOld))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown Git repository: " + oldName));
        if (actualOld.equals(cleanNew)) {
            return;
        }
        if (!actualOld.equalsIgnoreCase(cleanNew)
                && repoPaths.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(cleanNew))) {
            throw new IllegalArgumentException("Git repository already exists: git:" + cleanNew);
        }
        Path currentPath = repoPaths.get(actualOld).toAbsolutePath().normalize();
        Path nextPath = currentPath;
        if (managedReposDir != null) {
            Path managedRoot = managedReposDir.toAbsolutePath().normalize();
            if (currentPath.startsWith(managedRoot)) {
                Path candidate = managedRoot.resolve(cleanNew).normalize();
                if (!candidate.startsWith(managedRoot)) {
                    throw new IllegalArgumentException("Invalid target Git repository path: " + newName);
                }
                if (!candidate.equals(currentPath)) {
                    if (Files.exists(candidate)) {
                        throw new IllegalArgumentException("Target Git repository directory already exists: " + candidate);
                    }
                    Files.createDirectories(managedRoot);
                    Files.move(currentPath, candidate);
                    nextPath = candidate;
                }
            }
        }
        repoPaths.remove(actualOld);
        repoPaths.put(cleanNew, nextPath);
        log.info("Renamed Git repository 'git:{}' -> 'git:{}' ({})", actualOld, cleanNew, nextPath);
    }

    public static String normalizeRepoName(String name) {
        if (name == null) {
            return "";
        }
        String trimmed = name.trim();
        return trimmed.toLowerCase(Locale.ROOT).startsWith("git:")
                ? trimmed.substring("git:".length()).trim()
                : trimmed;
    }

    public List<String> listRepositories() {
        return repoPaths.keySet().stream().sorted(String::compareToIgnoreCase).toList();
    }

    public Map<String, Path> listRepoEntries() {
        return Map.copyOf(repoPaths);
    }

    public void clear() {
        repoPaths.clear();
    }

    public synchronized Optional<String> getHeadCommitHash(String repoName) throws IOException {
        try (Git git = openGit(repoName)) {
            ObjectId head = git.getRepository().resolve(Constants.HEAD);
            return head == null ? Optional.empty() : Optional.of(head.getName());
        }
    }

    public synchronized Optional<String> resolveCommitHash(String repoName, String refOrHash) throws IOException {
        try (Git git = openGit(repoName)) {
            Repository repo = git.getRepository();
            String target = (refOrHash == null || refOrHash.isBlank()) ? Constants.HEAD : refOrHash.trim();
            ObjectId oid = repo.resolve(target);
            if (oid == null) {
                return Optional.empty();
            }
            try (RevWalk revWalk = new RevWalk(repo)) {
                return Optional.of(revWalk.parseCommit(oid).getName());
            }
        }
    }

    public synchronized QueryResult listCommits(String repoName, int limit) throws IOException, GitAPIException {
        List<String> columns = List.of("commit_hash", "short_hash", "author", "timestamp", "message");
        List<Map<String, Object>> rows = new ArrayList<>();

        try (Git git = openGit(repoName)) {
            if (git.getRepository().resolve(Constants.HEAD) == null) {
                return new QueryResult(columns, rows);
            }
            int max = Math.clamp(limit, 1, 500);
            Iterable<RevCommit> commits = git.log().setMaxCount(max).call();
            for (RevCommit commit : commits) {
                Map<String, Object> row = new LinkedHashMap<>();
                String fullHash = commit.getName();
                row.put("commit_hash", fullHash);
                row.put("short_hash", fullHash.substring(0, Math.min(8, fullHash.length())));
                row.put("author", commit.getAuthorIdent().getName());
                row.put("timestamp", Instant.ofEpochSecond(commit.getCommitTime()).toString());
                row.put("message", commit.getShortMessage());
                rows.add(row);
            }
        }
        return new QueryResult(columns, rows);
    }

    public synchronized QueryResult listBranches(String repoName) throws IOException, GitAPIException {
        List<String> columns = List.of("branch", "commit_hash");
        List<Map<String, Object>> rows = new ArrayList<>();

        try (Git git = openGit(repoName)) {
            List<Ref> refs = git.branchList().call();
            for (Ref ref : refs) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("branch", Repository.shortenRefName(ref.getName()));
                row.put("commit_hash", ref.getObjectId() != null ? ref.getObjectId().getName() : null);
                rows.add(row);
            }
        }
        return new QueryResult(columns, rows);
    }

    public synchronized QueryResult listFiles(String repoName, String refOrHash) throws IOException {
        List<String> columns = List.of("path", "commit_hash", "size_bytes", "content");
        List<Map<String, Object>> rows = new ArrayList<>();

        try (Git git = openGit(repoName)) {
            Repository repo = git.getRepository();
            String target = (refOrHash == null || refOrHash.isBlank()) ? Constants.HEAD : refOrHash;
            ObjectId commitId = repo.resolve(target);
            if (commitId == null) {
                return new QueryResult(columns, rows);
            }

            try (RevWalk revWalk = new RevWalk(repo)) {
                RevCommit commit = revWalk.parseCommit(commitId);
                RevTree tree = commit.getTree();
                try (TreeWalk treeWalk = new TreeWalk(repo)) {
                    treeWalk.addTree(tree);
                    treeWalk.setRecursive(true);
                    while (treeWalk.next()) {
                        String path = treeWalk.getPathString();
                        ObjectId blobId = treeWalk.getObjectId(0);
                        ObjectLoader loader = repo.open(blobId);
                        long size = loader.getSize();
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("path", path);
                        row.put("commit_hash", commit.getName());
                        row.put("size_bytes", size);
                        if (size > MAX_TEXT_PREVIEW_BYTES) {
                            row.put("content", "[binary or large file omitted: " + size + " bytes]");
                        } else {
                            byte[] bytes = loader.getBytes();
                            if (looksBinary(bytes)) {
                                row.put("content", "[binary file omitted: " + bytes.length + " bytes]");
                            } else {
                                row.put("content", new String(bytes, StandardCharsets.UTF_8));
                            }
                        }
                        rows.add(row);
                    }
                }
            }
        }
        return new QueryResult(columns, rows);
    }

    private static boolean looksBinary(byte[] bytes) {
        int probe = Math.min(bytes.length, 4096);
        for (int i = 0; i < probe; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns raw file contents for every blob at {@code refOrHash} (or {@code HEAD} if null/blank),
     * preserving exact binary payloads such as pre-built {@code .jar} artifacts.
     */
    public synchronized Map<String, byte[]> listFileEntries(String repoName, String refOrHash) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (Git git = openGit(repoName)) {
            Repository repo = git.getRepository();
            String target = (refOrHash == null || refOrHash.isBlank()) ? Constants.HEAD : refOrHash;
            ObjectId commitId = repo.resolve(target);
            if (commitId == null) {
                return entries;
            }
            try (RevWalk revWalk = new RevWalk(repo)) {
                RevCommit commit = revWalk.parseCommit(commitId);
                RevTree tree = commit.getTree();
                try (TreeWalk treeWalk = new TreeWalk(repo)) {
                    treeWalk.addTree(tree);
                    treeWalk.setRecursive(true);
                    while (treeWalk.next()) {
                        ObjectLoader loader = repo.open(treeWalk.getObjectId(0));
                        entries.put(treeWalk.getPathString(), loader.getBytes());
                    }
                }
            }
        }
        return entries;
    }

    /**
     * Reads raw bytes of a file at a given branch/ref/commit hash.
     */
    public synchronized Optional<byte[]> readFileBytes(String repoName, String refOrHash, String relativePath) throws IOException {
        String sanitized = normalizeRelativePath(relativePath);
        try (Git git = openGit(repoName)) {
            Repository repo = git.getRepository();
            String target = (refOrHash == null || refOrHash.isBlank()) ? Constants.HEAD : refOrHash;
            ObjectId commitId = repo.resolve(target);
            if (commitId == null) {
                return Optional.empty();
            }
            try (RevWalk revWalk = new RevWalk(repo)) {
                RevCommit commit = revWalk.parseCommit(commitId);
                try (TreeWalk treeWalk = TreeWalk.forPath(repo, sanitized, commit.getTree())) {
                    if (treeWalk == null) {
                        return Optional.empty();
                    }
                    ObjectLoader loader = repo.open(treeWalk.getObjectId(0));
                    return Optional.of(loader.getBytes());
                }
            }
        }
    }

    /**
     * Reads a single UTF-8 file from the repository at {@code HEAD}, if present.
     */
    public Optional<String> readFile(String repoName, String relativePath) throws IOException {
        return readFileBytes(repoName, Constants.HEAD, relativePath)
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8));
    }

    /**
     * Writes or updates a file in the repository and immediately records a Git commit.
     *
     * @return the resulting commit hash
     */
    public synchronized String upsertFileAndCommit(
            String repoName,
            String relativePath,
            String content,
            String commitMessage,
            String authorName,
            String authorEmail) throws IOException, GitAPIException {
        return upsertFilesAndCommit(
                repoName,
                Map.of(relativePath, content == null ? "" : content),
                commitMessage,
                authorName,
                authorEmail);
    }

    /**
     * Writes or updates multiple files in a single atomic Git commit.
     *
     * @return the resulting commit hash
     */
    public synchronized String upsertFilesAndCommit(
            String repoName,
            Map<String, String> files,
            String commitMessage,
            String authorName,
            String authorEmail) throws IOException, GitAPIException {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("At least one file must be provided");
        }
        Path repoDir = requireRepoPath(repoName).toAbsolutePath().normalize();
        List<String> sanitizedPaths = new ArrayList<>();
        Map<String, byte[]> previousContents = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, String> entry : files.entrySet()) {
                String sanitized = normalizeRelativePath(entry.getKey());
                Path targetFile = repoDir.resolve(sanitized).normalize();
                if (!targetFile.startsWith(repoDir)) {
                    throw new IllegalArgumentException("Path traversal rejected: " + entry.getKey());
                }
                if (Files.exists(targetFile)) {
                    previousContents.put(sanitized, Files.readAllBytes(targetFile));
                } else {
                    previousContents.put(sanitized, null);
                }
                if (targetFile.getParent() != null) {
                    Files.createDirectories(targetFile.getParent());
                }
                Files.writeString(targetFile, entry.getValue() == null ? "" : entry.getValue(), StandardCharsets.UTF_8);
                sanitizedPaths.add(sanitized);
            }

            try (Git git = openGit(repoName)) {
                var addCmd = git.add();
                for (String p : sanitizedPaths) {
                    addCmd.addFilepattern(p);
                }
                addCmd.call();
                String msg = (commitMessage == null || commitMessage.isBlank())
                        ? "Update " + String.join(", ", sanitizedPaths) + " via Datasheet Grid"
                        : commitMessage;
                String author = (authorName == null || authorName.isBlank()) ? "Datasheet User" : authorName;
                String email = (authorEmail == null || authorEmail.isBlank()) ? "user@datasheet.local" : authorEmail;
                RevCommit commit = git.commit()
                        .setMessage(msg)
                        .setAuthor(author, email)
                        .setCommitter(author, email)
                        .call();
                log.info("Committed {} to repo '{}' -> {}", sanitizedPaths, repoName, commit.getName());
                return commit.getName();
            }
        } catch (IOException | GitAPIException | RuntimeException e) {
            restoreWorkingTreeAndIndex(repoName, repoDir, previousContents);
            throw e;
        }
    }

    private void restoreWorkingTreeAndIndex(String repoName, Path repoDir, Map<String, byte[]> previousContents) {
        for (Map.Entry<String, byte[]> prev : previousContents.entrySet()) {
            Path targetFile = repoDir.resolve(prev.getKey()).normalize();
            try {
                if (prev.getValue() == null) {
                    Files.deleteIfExists(targetFile);
                } else {
                    if (targetFile.getParent() != null) {
                        Files.createDirectories(targetFile.getParent());
                    }
                    Files.write(targetFile, prev.getValue());
                }
            } catch (IOException ignored) {
            }
        }
        try (Git git = openGit(repoName)) {
            if (git.getRepository().resolve(Constants.HEAD) != null) {
                var reset = git.reset();
                for (String path : previousContents.keySet()) {
                    reset.addPath(path);
                }
                reset.call();
            }
        } catch (Exception ignored) {
        }
    }

    private Git openGit(String repoName) throws IOException {
        return Git.open(requireRepoPath(repoName).toFile());
    }

    private Path requireRepoPath(String repoName) {
        Path path = repoPaths.get(repoName);
        if (path == null) {
            throw new IllegalArgumentException("Unknown Git repository: " + repoName);
        }
        return path;
    }

    private static String normalizeRelativePath(String path) {
        if (path == null || path.isBlank() || path.indexOf('\0') >= 0 || path.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("Invalid relative file path: " + path);
        }
        String trimmed = path.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isBlank()) {
            throw new IllegalArgumentException("File path must not be blank");
        }
        for (String segment : trimmed.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment) || ".git".equalsIgnoreCase(segment)) {
                throw new IllegalArgumentException("Invalid relative file path: " + path);
            }
        }
        return trimmed;
    }

    @Override
    public void close() {
        repoPaths.clear();
    }
}
