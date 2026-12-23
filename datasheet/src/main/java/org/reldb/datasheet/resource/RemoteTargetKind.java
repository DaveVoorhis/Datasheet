package org.reldb.datasheet.resource;

import org.reldb.datasheet.git.GitGridSchemas;
import org.reldb.datasheet.util.UrlPathSupport;

import java.util.ArrayList;
import java.util.List;

/**
 * Encapsulates remote Cell REST API URL conventions for each external {@code ds://} target type,
 * keeping transport routing cohesive instead of scattering string checks across {@link ExternalDsDataService}.
 */
enum RemoteTargetKind {

    RESOURCE("RESOURCE") {
        @Override
        String schemaUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/resources/" + encode(remoteName) + "/tables/" + encode(tableName) + "/schema";
        }

        @Override
        String rowsUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/resources/" + encode(remoteName) + "/tables/" + encode(tableName) + "/rows";
        }

        @Override
        String tablesUrl(String dsBaseUrl, String remoteName) {
            return dsBaseUrl + "/api/v1/resources/" + encode(remoteName) + "/tables";
        }
    },

    REST("REST") {
        @Override
        String schemaUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/rest/" + encode(remoteName) + "/resources/" + encode(tableName) + "/schema";
        }

        @Override
        String rowsUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/rest/" + encode(remoteName) + "/resources/" + encode(tableName) + "/rows";
        }

        @Override
        String tablesUrl(String dsBaseUrl, String remoteName) {
            return dsBaseUrl + "/api/v1/rest/" + encode(remoteName) + "/resources";
        }

        @Override
        String tablesArrayField() {
            return "resources";
        }
    },

    SQL_TABLE("TABLE") {
        @Override
        String schemaUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/datasources/" + encode(remoteName) + "/tables/" + encode(tableName) + "/schema";
        }

        @Override
        String rowsUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/datasources/" + encode(remoteName) + "/tables/" + encode(tableName) + "/rows";
        }
    },

    VIEW("VIEW") {
        @Override
        String schemaUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/views/" + encode(tableName) + "/schema";
        }

        @Override
        String rowsUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/views/" + encode(tableName) + "/rows";
        }

        @Override
        String tablesUrl(String dsBaseUrl, String remoteName) {
            return dsBaseUrl + "/api/v1/views";
        }
    },

    GIT_TABLE("TABLE") {
        @Override
        String schemaUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/logic/repos/" + encode(repoName(remoteName))
                    + "/tables/" + encode(tableName) + "/schema";
        }

        @Override
        String rowsUrl(String dsBaseUrl, String remoteName, String tableName) {
            String repo = encode(repoName(remoteName));
            if (GitGridSchemas.TABLE_COMMITS.equalsIgnoreCase(tableName)) {
                return dsBaseUrl + "/api/v1/logic/repos/" + repo + "/commits";
            }
            if (GitGridSchemas.TABLE_BRANCHES.equalsIgnoreCase(tableName)) {
                return dsBaseUrl + "/api/v1/logic/repos/" + repo + "/branches";
            }
            if (GitGridSchemas.TABLE_SOURCE_FILES.equalsIgnoreCase(tableName)) {
                return dsBaseUrl + "/api/v1/logic/repos/" + repo + "/files";
            }
            throw new IllegalArgumentException("Unknown Git virtual table: " + tableName);
        }

        @Override
        String gitFileUrl(String dsBaseUrl, String remoteName, String filePath) {
            return dsBaseUrl + "/api/v1/logic/repos/" + encode(repoName(remoteName))
                    + "/files/" + encodePathSegments(filePath);
        }
    },

    FILE("FILE") {
        @Override
        String schemaUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/files/" + encode(fileId(remoteName))
                    + "/tables/" + encode(tableName) + "/schema";
        }

        @Override
        String rowsUrl(String dsBaseUrl, String remoteName, String tableName) {
            return dsBaseUrl + "/api/v1/files/" + encode(fileId(remoteName))
                    + "/tables/" + encode(tableName) + "/rows";
        }

        @Override
        String tablesUrl(String dsBaseUrl, String remoteName) {
            return dsBaseUrl + "/api/v1/files/" + encode(fileId(remoteName)) + "/tables";
        }
    };

    private final String wireName;

    RemoteTargetKind(String wireName) {
        this.wireName = wireName;
    }

    String wireName() {
        return wireName;
    }

    static String datasheetBaseUrl(String baseUrl, String remoteDatasheetId) {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String dsId = (remoteDatasheetId == null || remoteDatasheetId.isBlank()) ? "default" : remoteDatasheetId.trim();
        return trimmed + "/datasheets/" + encode(dsId);
    }

    abstract String schemaUrl(String dsBaseUrl, String remoteName, String tableName);

    abstract String rowsUrl(String dsBaseUrl, String remoteName, String tableName);

    String tablesUrl(String dsBaseUrl, String remoteName) {
        return null;
    }

    String tablesArrayField() {
        return "tables";
    }

    String gitFileUrl(String dsBaseUrl, String remoteName, String filePath) {
        throw new UnsupportedOperationException("Not a Git table target");
    }

    static RemoteTargetKind fromConfig(ExternalDsConfig cfg) {
        if ("RESOURCE".equalsIgnoreCase(cfg.targetKind())) {
            return RESOURCE;
        }
        if ("REST".equalsIgnoreCase(cfg.targetKind())) {
            return REST;
        }
        if ("VIEW".equalsIgnoreCase(cfg.targetKind())) {
            return VIEW;
        }
        if ("FILE".equalsIgnoreCase(cfg.targetKind())
                || (cfg.remoteResourceName() != null && cfg.remoteResourceName().toLowerCase().startsWith("file:"))) {
            return FILE;
        }
        if (cfg.remoteResourceName() != null && cfg.remoteResourceName().toLowerCase().startsWith("git:")) {
            return GIT_TABLE;
        }
        return SQL_TABLE;
    }

    static String fileId(String remoteName) {
        return remoteName != null && remoteName.toLowerCase().startsWith("file:")
                ? remoteName.substring("file:".length())
                : remoteName;
    }

    static String repoName(String remoteName) {
        return remoteName.toLowerCase().startsWith("git:")
                ? remoteName.substring("git:".length())
                : remoteName;
    }

    static String encode(String value) {
        return UrlPathSupport.encodePathSegment(value);
    }

    static String encodePathSegments(String path) {
        String[] parts = path.split("/");
        List<String> encoded = new ArrayList<>(parts.length);
        for (String p : parts) {
            if (!p.isEmpty()) {
                encoded.add(encode(p));
            }
        }
        return String.join("/", encoded);
    }
}
