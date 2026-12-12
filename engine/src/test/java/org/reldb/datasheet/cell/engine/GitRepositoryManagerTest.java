package org.reldb.datasheet.cell.engine;

import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitRepositoryManagerTest {

    @Test
    void commitsAndProjectsGitRepoAsGridTables(@TempDir Path tempDir) throws Exception {
        try (GitRepositoryManager git = new GitRepositoryManager()) {
            git.registerOrInitRepo("logic", tempDir.resolve("logic-repo"));

            String hash1 = git.upsertFileAndCommit(
                    "logic",
                    "plugins/TaxRule.java",
                    "public class TaxRule {}",
                    "Add TaxRule",
                    "Alice",
                    "alice@datasheet.local");
            assertNotNull(hash1);

            String hash2 = git.upsertFileAndCommit(
                    "logic",
                    "plugins/TaxRule.java",
                    "public class TaxRule { double rate = 0.2; }",
                    "Update TaxRule rate",
                    "Bob",
                    "bob@datasheet.local");
            assertNotNull(hash2);

            QueryResult commits = git.listCommits("logic", 10);
            assertEquals(2, commits.rowCount());
            assertEquals("Update TaxRule rate", commits.getValue(0, "message").asString());
            assertEquals("Add TaxRule", commits.getValue(1, "message").asString());

            QueryResult branches = git.listBranches("logic");
            assertFalse(branches.isEmpty());

            QueryResult files = git.listFiles("logic", null);
            assertEquals(1, files.rowCount());
            assertEquals("plugins/TaxRule.java", files.getValue(0, "path").asString());
            String content = files.getValue(0, "content").asString();
            assertNotNull(content);
            assertTrue(content.contains("0.2"));

            // Time-travel query against previous commit hash
            QueryResult oldFiles = git.listFiles("logic", hash1);
            assertEquals("public class TaxRule {}", oldFiles.getValue(0, "content").asString());
        }
    }
}
