package org.reldb.datasheet.cell.engine.git;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;

/**
 * Virtual relational schemas projecting Git repositories as Datasheet grids.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class GitGridSchemas {

    public static final String TABLE_COMMITS = "Commits";
    public static final String TABLE_BRANCHES = "Branches";
    public static final String TABLE_SOURCE_FILES = "Source_Files";

    public static List<String> virtualTables() {
        return List.of(TABLE_COMMITS, TABLE_BRANCHES, TABLE_SOURCE_FILES);
    }

    public static TableMetadata schemaFor(String repoName, String tableName) {
        String datasourceId = "git:" + repoName;
        if (TABLE_COMMITS.equalsIgnoreCase(tableName)) {
            return new TableMetadata(
                    datasourceId,
                    TABLE_COMMITS,
                    "GIT_VIRTUAL",
                    List.of("commit_hash"),
                    List.of(
                            new ColumnMetadata("commit_hash", "GIT_OID", DatasheetType.STRING, false, true, false, 40, null),
                            new ColumnMetadata("short_hash", "GIT_OID", DatasheetType.STRING, false, false, false, 8, null),
                            new ColumnMetadata("author", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                            new ColumnMetadata("timestamp", "TIMESTAMP", DatasheetType.TIMESTAMP, false, false, false, null, null),
                            new ColumnMetadata("message", "TEXT", DatasheetType.TEXT, true, false, false, null, null)),
                    List.of());
        }
        if (TABLE_BRANCHES.equalsIgnoreCase(tableName)) {
            return new TableMetadata(
                    datasourceId,
                    TABLE_BRANCHES,
                    "GIT_VIRTUAL",
                    List.of("branch"),
                    List.of(
                            new ColumnMetadata("branch", "GIT_REF", DatasheetType.STRING, false, true, false, 255, null),
                            new ColumnMetadata("commit_hash", "GIT_OID", DatasheetType.STRING, false, false, false, 40, null)),
                    List.of());
        }
        if (TABLE_SOURCE_FILES.equalsIgnoreCase(tableName)) {
            return new TableMetadata(
                    datasourceId,
                    TABLE_SOURCE_FILES,
                    "GIT_VIRTUAL",
                    List.of("path"),
                    List.of(
                            new ColumnMetadata("path", "GIT_PATH", DatasheetType.STRING, false, true, false, 512, null),
                            new ColumnMetadata("commit_hash", "GIT_OID", DatasheetType.STRING, false, false, false, 40, null),
                            new ColumnMetadata("size_bytes", "INTEGER", DatasheetType.INTEGER, false, false, false, null, null),
                            new ColumnMetadata("content", "TEXT", DatasheetType.TEXT, true, false, true, null, null)),
                    List.of());
        }
        throw new IllegalArgumentException("Unknown Git virtual table: " + tableName);
    }
}
