package org.reldb.datasheet.migration;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.DirectoryResourceAccessor;
import lombok.Getter;
import lombok.Setter;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.AddColumnRequest;
import org.reldb.datasheet.catalog.CreateTableRequest;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.ForeignKeySpec;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.migrator.DbmsDialect;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.util.FileTreeSupport;
import org.reldb.datasheet.util.HtmlXmlEscaper;
import org.reldb.datasheet.util.SqlReadOnlyGuard;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Executes all SQL Schema changes implicitly as real Liquibase migrations
 * ({@code DATABASECHANGELOG} / {@code DATABASECHANGELOGLOCK}), archives pre-drop column/table
 * data so local reversions do not destroy data, audits changelogs for destructive drop+re-add
 * reversion pairs, prunes/squashes cancelled pairs, and deploys clean changelogs to target datasources.
 */
public class LiquibaseMigrationService {

    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$-]*");

    private final DatasourceCatalog catalog;
    private final SchemaIntrospector introspector;
    @Getter
    @Setter
    private volatile Path migrationsRoot;
    @Setter
    private volatile DatasheetTypeService typeService;
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();

    public LiquibaseMigrationService(
            DatasourceCatalog catalog,
            SchemaIntrospector introspector,
            Path migrationsRoot) {
        this.catalog = Objects.requireNonNull(catalog);
        this.introspector = Objects.requireNonNull(introspector);
        this.migrationsRoot = migrationsRoot;
    }

    // ==================== Implicit Schema Change Entry Points ====================

    public TableMetadata createTable(String datasourceId, CreateTableRequest request) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            if (request == null || request.tableName() == null || request.tableName().isBlank()) {
                throw new IllegalArgumentException("tableName must not be blank");
            }
            if (request.columns().isEmpty()) {
                throw new IllegalArgumentException("At least one column is required");
            }
            String tableName = request.tableName().trim();
            validateIdentifier(tableName);
            for (String existing : introspector.listTables(datasourceId)) {
                if (existing.equalsIgnoreCase(tableName)) {
                    throw new IllegalArgumentException("Table already exists: " + tableName);
                }
            }

            List<CreateTableRequest.ColumnSpec> cleanedCols = new ArrayList<>();
            Set<String> newColNames = new LinkedHashSet<>();
            List<ForeignKeySpec> mergedFks = new ArrayList<>();

            for (CreateTableRequest.ColumnSpec col : request.columns()) {
                if (col == null || col.name() == null || col.name().isBlank()) {
                    throw new IllegalArgumentException("Column name must not be blank");
                }
                String colName = col.name().trim();
                validateIdentifier(colName);
                if (!newColNames.add(colName.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("Duplicate column name: " + colName);
                }
                DatasheetType baseType = col.datasheetType();
                String customType = col.customType();
                if (customType != null && !customType.isBlank()) {
                    baseType = typeService != null
                            ? typeService.resolveBaseType(customType)
                            : (baseType == DatasheetType.UNKNOWN ? DatasheetType.STRING : baseType);
                }
                if (baseType == DatasheetType.UUID && col.defaultValue() != null && !col.defaultValue().isBlank()
                        && DatasheetTypeService.parseUuidOrNull(col.defaultValue().trim()) == null) {
                    throw new IllegalArgumentException("Invalid UUID default value: " + col.defaultValue().trim());
                }
                CreateTableRequest.ColumnSpec cleaned = new CreateTableRequest.ColumnSpec(
                        colName, baseType, col.primaryKey(), col.autoIncrement(),
                        col.nullable(), col.defaultValue(), col.references(), customType);
                cleanedCols.add(cleaned);

                if (col.references() != null && col.references().table() != null && !col.references().table().isBlank()) {
                    String refTable = col.references().table().trim();
                    String refCol = col.references().column();
                    if (refCol == null || refCol.isBlank()) {
                        TableMetadata refSchema = introspector.inspectTable(datasourceId, refTable);
                        if (refSchema.primaryKeyColumns().size() != 1) {
                            throw new IllegalArgumentException(
                                    "Referenced table '" + refTable + "' must specify referenced column");
                        }
                        refCol = refSchema.primaryKeyColumns().getFirst();
                    }
                    mergedFks.add(new ForeignKeySpec(
                            col.references().name(),
                            List.of(colName),
                            refTable,
                            List.of(refCol.trim()),
                            col.references().onDelete(),
                            col.references().onUpdate()));
                }
            }

            if (request.foreignKeys() != null) {
                mergedFks.addAll(request.foreignKeys());
            }

            List<ForeignKeySpec> resolvedFks = new ArrayList<>();
            Set<String> usedFkNames = new LinkedHashSet<>();
            for (ForeignKeySpec fk : mergedFks) {
                ForeignKeySpec validated = validateForeignKeyForNewTable(datasourceId, tableName, cleanedCols, fk);
                String fkName = validated.resolvedName(tableName);
                if (!usedFkNames.add(fkName.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("Duplicate foreign key constraint name: " + fkName);
                }
                resolvedFks.add(new ForeignKeySpec(
                        fkName, validated.columns(), validated.referencedTable(),
                        validated.referencedColumns(), validated.onDelete(), validated.onUpdate()));
            }

            CreateTableRequest normalizedReq = new CreateTableRequest(tableName, cleanedCols, resolvedFks);
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "create-" + sanitizeSlug(tableName));

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("request", normalizedReq);

            SchemaChangeRecord record = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "CREATE_TABLE", tableName, null, null, null, null,
                    false, false, null, null, false, null,
                    "Create table " + tableName + (resolvedFks.isEmpty() ? "" : " (" + resolvedFks.size() + " FK)"),
                    details);

            applyAndPersistRecord(datasourceId, history, record);
            if (typeService != null) {
                for (CreateTableRequest.ColumnSpec col : cleanedCols) {
                    if (col.customType() != null && !col.customType().isBlank()) {
                        typeService.assignColumnType(datasourceId, tableName, col.name(), col.customType());
                    }
                    if (col.primaryKey() && col.autoIncrement() && col.datasheetType() == DatasheetType.UUID) {
                        typeService.setColumnAutoGenerated(datasourceId, tableName, col.name(), true);
                    }
                }
            }
            return introspector.inspectTable(datasourceId, tableName);
        }
    }

    // ==================== Migrator Batch DDL Entry Points ====================

    public List<String> createTablesFromBlueprints(
            String datasourceId,
            DbmsDialect targetDialect,
            DbmsDialect sourceDialect,
            List<DbmsDialect.TableBlueprint> blueprints,
            boolean includeInlineFks) throws SQLException {
        if (blueprints == null || blueprints.isEmpty()) {
            return List.of();
        }
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            List<SchemaChangeRecord> newRecords = new ArrayList<>(blueprints.size());
            List<String> createdIds = new ArrayList<>(blueprints.size());
            DbmsDialect src = sourceDialect == null ? targetDialect : sourceDialect;

            for (DbmsDialect.TableBlueprint bp : blueprints) {
                String tableName = bp.targetTable().trim();
                validateQuotedName(tableName);
                String id = nextChangeId(history, newRecords.size(), "migrate-tbl-" + sanitizeSlug(tableName));

                List<CreateTableRequest.ColumnSpec> colSpecs = new ArrayList<>(bp.columns().size());
                for (DbmsDialect.ColumnBlueprint col : bp.columns()) {
                    colSpecs.add(new CreateTableRequest.ColumnSpec(
                            col.name(),
                            col.datasheetType() == null ? DatasheetType.STRING : col.datasheetType(),
                            col.primaryKey(),
                            col.autoIncrement() || col.autoGeneratedUuid(),
                            col.nullable(),
                            col.defaultValue(),
                            null,
                            col.customType()));
                }
                List<ForeignKeySpec> fkSpecs = new ArrayList<>();
                if (includeInlineFks && bp.foreignKeys() != null) {
                    for (ForeignKeyMetadata fk : bp.foreignKeys()) {
                        fkSpecs.add(new ForeignKeySpec(
                                fk.name(), fk.columns(), fk.referencedTable(),
                                fk.referencedColumns(), fk.onDelete(), fk.onUpdate()));
                    }
                }
                CreateTableRequest req = new CreateTableRequest(tableName, colSpecs, fkSpecs);

                Map<String, Object> details = new LinkedHashMap<>();
                details.put("blueprint", bp);
                details.put("sourceDialect", src.name());
                details.put("includeInlineFks", includeInlineFks);
                details.put("request", req);

                SchemaChangeRecord rec = new SchemaChangeRecord(
                        id, "datasheet", Instant.now().toString(),
                        "CREATE_TABLE", tableName, null, null, null, null,
                        false, false, null, null, false, null,
                        "Create table " + tableName + " (migration from " + src.displayName() + ")",
                        details);
                newRecords.add(rec);
                createdIds.add(id);
            }

            applyAndPersistRecords(datasourceId, history, newRecords);
            return createdIds;
        }
    }

    public List<String> dropTablesForMigrator(String datasourceId, List<String> tableNames) throws SQLException {
        if (tableNames == null || tableNames.isEmpty()) {
            return List.of();
        }
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            List<SchemaChangeRecord> newRecords = new ArrayList<>(tableNames.size());
            List<String> createdIds = new ArrayList<>(tableNames.size());
            List<String> archiveRels = new ArrayList<>(tableNames.size());
            List<String> resolvedNames = new ArrayList<>(tableNames.size());

            try {
                for (String rawName : tableNames) {
                    validateQuotedName(rawName);
                    TableMetadata schema = introspector.inspectTable(datasourceId, rawName.trim());
                    String id = nextChangeId(history, newRecords.size(), "migrate-drop-" + sanitizeSlug(schema.tableName()));
                    Map<String, Object> archive = captureTableArchive(datasourceId, schema);
                    String archiveRel = writeArchive(datasourceId, id, archive);
                    archiveRels.add(archiveRel);

                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("archivedRowCount", ((List<?>) archive.getOrDefault("rows", List.of())).size());
                    details.put("disableSqliteForeignKeys", true);

                    SchemaChangeRecord rec = new SchemaChangeRecord(
                            id, "datasheet", Instant.now().toString(),
                            "DROP_TABLE", schema.tableName(), null, null, null, null,
                            true, false, null, null, false, archiveRel,
                            "Drop table " + schema.tableName() + " (migration)",
                            details);
                    newRecords.add(rec);
                    createdIds.add(id);
                    resolvedNames.add(schema.tableName());
                }

                applyAndPersistRecords(datasourceId, history, newRecords);
                if (typeService != null) {
                    for (String name : resolvedNames) {
                        typeService.dropTable(datasourceId, name);
                    }
                }
                return createdIds;
            } catch (SQLException | RuntimeException e) {
                for (String archiveRel : archiveRels) {
                    deleteArchiveSilently(datasourceId, archiveRel);
                }
                throw e;
            }
        }
    }

    public List<String> createIndexesFromBlueprints(
            String datasourceId,
            List<Map.Entry<String, DbmsDialect.IndexBlueprint>> indexes) throws SQLException {
        if (indexes == null || indexes.isEmpty()) {
            return List.of();
        }
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            List<SchemaChangeRecord> newRecords = new ArrayList<>(indexes.size());
            List<String> createdIds = new ArrayList<>(indexes.size());

            for (Map.Entry<String, DbmsDialect.IndexBlueprint> entry : indexes) {
                String tableName = entry.getKey().trim();
                DbmsDialect.IndexBlueprint idx = entry.getValue();
                validateQuotedName(tableName);
                validateQuotedName(idx.targetName());
                String id = nextChangeId(history, newRecords.size(), "create-idx-" + sanitizeSlug(idx.targetName()));
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("index", idx);

                SchemaChangeRecord rec = new SchemaChangeRecord(
                        id, "datasheet", Instant.now().toString(),
                        "CREATE_INDEX", tableName, null, idx.targetName(), null, null,
                        false, false, null, null, false, null,
                        "Create " + (idx.unique() ? "unique " : "") + "index " + idx.targetName() + " on " + tableName,
                        details);
                newRecords.add(rec);
                createdIds.add(id);
            }

            applyAndPersistRecords(datasourceId, history, newRecords);
            return createdIds;
        }
    }

    public List<String> addForeignKeysFromMigrator(
            String datasourceId,
            List<Map.Entry<String, ForeignKeySpec>> foreignKeys) throws SQLException {
        if (foreignKeys == null || foreignKeys.isEmpty()) {
            return List.of();
        }
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            boolean sqlite = isSqlite(resolveProductName(datasourceId));
            if (sqlite) {
                List<String> ids = new ArrayList<>(foreignKeys.size());
                for (Map.Entry<String, ForeignKeySpec> entry : foreignKeys) {
                    String tableName = entry.getKey().trim();
                    ForeignKeySpec spec = entry.getValue();
                    TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
                    String fkName = spec.resolvedName(schema.tableName());
                    validateQuotedName(fkName);
                    List<SchemaChangeRecord> history = loadHistory(datasourceId);
                    String id = nextChangeId(history, "addfk-" + sanitizeSlug(schema.tableName()) + "-" + sanitizeSlug(fkName));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("foreignKey", new ForeignKeySpec(
                            fkName, spec.columns(), spec.referencedTable(),
                            spec.referencedColumns(), spec.onDelete(), spec.onUpdate()));
                    details.put("sqliteRebuildSql", buildSqliteRebuildSql(
                            datasourceId, schema, null,
                            new ForeignKeySpec(fkName, spec.columns(), spec.referencedTable(),
                                    spec.referencedColumns(), spec.onDelete(), spec.onUpdate()),
                            null));
                    SchemaChangeRecord rec = new SchemaChangeRecord(
                            id, "datasheet", Instant.now().toString(),
                            "ADD_FOREIGN_KEY", schema.tableName(), spec.referencedTable(),
                            String.join(",", spec.columns()), String.join(",", spec.referencedColumns()), fkName,
                            false, false, null, null, false, null,
                            "Add FK " + fkName + " on " + schema.tableName() + " -> " + spec.referencedTable(),
                            details);
                    applyAndPersistRecord(datasourceId, history, rec);
                    ids.add(id);
                }
                return ids;
            }

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            List<SchemaChangeRecord> newRecords = new ArrayList<>(foreignKeys.size());
            List<String> createdIds = new ArrayList<>(foreignKeys.size());

            for (Map.Entry<String, ForeignKeySpec> entry : foreignKeys) {
                String tableName = entry.getKey().trim();
                ForeignKeySpec spec = entry.getValue();
                validateQuotedName(tableName);
                String fkName = spec.resolvedName(tableName);
                validateQuotedName(fkName);
                ForeignKeySpec normalized = new ForeignKeySpec(
                        fkName, spec.columns(), spec.referencedTable(),
                        spec.referencedColumns(), spec.onDelete(), spec.onUpdate());
                String id = nextChangeId(history, newRecords.size(), "addfk-" + sanitizeSlug(tableName) + "-" + sanitizeSlug(fkName));
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("foreignKey", normalized);
                SchemaChangeRecord rec = new SchemaChangeRecord(
                        id, "datasheet", Instant.now().toString(),
                        "ADD_FOREIGN_KEY", tableName, normalized.referencedTable(),
                        String.join(",", normalized.columns()), String.join(",", normalized.referencedColumns()), fkName,
                        false, false, null, null, false, null,
                        "Add FK " + fkName + " on " + tableName + " -> " + normalized.referencedTable(),
                        details);
                newRecords.add(rec);
                createdIds.add(id);
            }

            applyAndPersistRecords(datasourceId, history, newRecords);
            return createdIds;
        }
    }

    // ==================== SQL View & Stored Procedure Entry Points ====================

    public String createView(
            String datasourceId,
            String viewName,
            String selectSql,
            boolean replaceIfExists) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            String cleanName = viewName == null ? "" : viewName.trim();
            validateQuotedName(cleanName);
            String cleanSql = stripTrailingSemicolons(selectSql);
            SqlReadOnlyGuard.assertReadOnly(cleanSql, "SQL view definition must be a read-only SELECT/WITH query");

            Map<String, String> existingTypes = introspector.discoverAllTablesWithTypes(datasourceId);
            String matchedName = null;
            String matchedType = null;
            for (Map.Entry<String, String> e : existingTypes.entrySet()) {
                if (e.getKey().equalsIgnoreCase(cleanName)) {
                    matchedName = e.getKey();
                    matchedType = e.getValue();
                    break;
                }
            }
            if (matchedType != null) {
                if (!"VIEW".equalsIgnoreCase(matchedType)) {
                    throw new IllegalArgumentException(
                            "A base table named '" + matchedName + "' already exists in datasource '" + datasourceId + "'");
                }
                if (!replaceIfExists) {
                    throw new IllegalArgumentException(
                            "SQL view '" + matchedName + "' already exists in datasource '" + datasourceId + "'");
                }
                return replaceView(datasourceId, matchedName, cleanSql, null);
            }

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "create-view-" + sanitizeSlug(cleanName));
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("selectSql", cleanSql);
            details.put("replaceIfExists", false);

            SchemaChangeRecord rec = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "CREATE_VIEW", cleanName, null, null, null, null,
                    false, false, null, null, false, null,
                    "Create SQL view " + cleanName,
                    details);
            applyAndPersistRecord(datasourceId, history, rec);
            return id;
        }
    }

    public String replaceView(
            String datasourceId,
            String viewName,
            String newSelectSql,
            String previousSelectSql) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            String cleanName = viewName == null ? "" : viewName.trim();
            validateQuotedName(cleanName);
            String cleanSql = stripTrailingSemicolons(newSelectSql);
            SqlReadOnlyGuard.assertReadOnly(cleanSql, "SQL view definition must be a read-only SELECT/WITH query");

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "replace-view-" + sanitizeSlug(cleanName));
            String archiveRel = null;
            if (previousSelectSql != null && !previousSelectSql.isBlank()) {
                Map<String, Object> archive = new LinkedHashMap<>();
                archive.put("type", "REPLACE_VIEW");
                archive.put("viewName", cleanName);
                archive.put("selectSql", stripTrailingSemicolons(previousSelectSql));
                archiveRel = writeArchive(datasourceId, id, archive);
            }

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("selectSql", cleanSql);
            details.put("replaceIfExists", true);

            SchemaChangeRecord rec = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "REPLACE_VIEW", cleanName, null, null, null, null,
                    false, false, null, null, false, archiveRel,
                    "Replace SQL view " + cleanName,
                    details);
            try {
                applyAndPersistRecord(datasourceId, history, rec);
                return id;
            } catch (SQLException | RuntimeException e) {
                deleteArchiveSilently(datasourceId, archiveRel);
                throw e;
            }
        }
    }

    public void dropView(
            String datasourceId,
            String viewName,
            String previousSelectSql) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            String cleanName = viewName == null ? "" : viewName.trim();
            validateQuotedName(cleanName);

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "drop-view-" + sanitizeSlug(cleanName));
            String archiveRel = null;
            if (previousSelectSql != null && !previousSelectSql.isBlank()) {
                Map<String, Object> archive = new LinkedHashMap<>();
                archive.put("type", "DROP_VIEW");
                archive.put("viewName", cleanName);
                archive.put("selectSql", stripTrailingSemicolons(previousSelectSql));
                archiveRel = writeArchive(datasourceId, id, archive);
            }

            SchemaChangeRecord rec = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "DROP_VIEW", cleanName, null, null, null, null,
                    false, false, null, null, false, archiveRel,
                    "Drop SQL view " + cleanName,
                    Map.of());
            try {
                applyAndPersistRecord(datasourceId, history, rec);
            } catch (SQLException | RuntimeException e) {
                deleteArchiveSilently(datasourceId, archiveRel);
                throw e;
            }
        }
    }

    public void createProcedure(
            String datasourceId,
            String name,
            String routineType,
            String definitionSql,
            boolean replaceIfExists,
            String previousDefinitionSql) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            if (isSqlite(resolveProductName(datasourceId))) {
                throw new UnsupportedOperationException(
                        "SQLite does not support stored procedures or user-defined SQL functions");
            }
            String cleanName = name == null ? "" : name.trim();
            validateQuotedName(cleanName);
            if (definitionSql == null || definitionSql.isBlank()) {
                throw new IllegalArgumentException("Stored procedure definition SQL must not be blank");
            }
            String normType = normalizeRoutineType(routineType);
            String cleanDef = stripTrailingSemicolons(definitionSql);

            boolean isReplace = replaceIfExists && previousDefinitionSql != null && !previousDefinitionSql.isBlank();
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String prefix = isReplace ? "replace-proc-" : "create-proc-";
            String id = nextChangeId(history, prefix + sanitizeSlug(cleanName));
            String archiveRel = null;
            if (isReplace) {
                Map<String, Object> archive = new LinkedHashMap<>();
                archive.put("type", "REPLACE_PROCEDURE");
                archive.put("name", cleanName);
                archive.put("routineType", normType);
                archive.put("definitionSql", stripTrailingSemicolons(previousDefinitionSql));
                archiveRel = writeArchive(datasourceId, id, archive);
            }

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("routineType", normType);
            details.put("definitionSql", cleanDef);
            details.put("replaceIfExists", replaceIfExists);

            SchemaChangeRecord rec = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    isReplace ? "REPLACE_PROCEDURE" : "CREATE_PROCEDURE",
                    cleanName, normType, null, null, null,
                    false, false, null, null, false, archiveRel,
                    (isReplace ? "Replace " : "Create ") + normType.toLowerCase(Locale.ROOT) + " " + cleanName,
                    details);
            try {
                applyAndPersistRecord(datasourceId, history, rec);
            } catch (SQLException | RuntimeException e) {
                deleteArchiveSilently(datasourceId, archiveRel);
                throw e;
            }
        }
    }

    public void dropProcedure(
            String datasourceId,
            String name,
            String routineType,
            String previousDefinitionSql) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            if (isSqlite(resolveProductName(datasourceId))) {
                throw new UnsupportedOperationException(
                        "SQLite does not support stored procedures or user-defined SQL functions");
            }
            String cleanName = name == null ? "" : name.trim();
            validateQuotedName(cleanName);
            String normType = normalizeRoutineType(routineType);

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "drop-proc-" + sanitizeSlug(cleanName));
            String archiveRel = null;
            if (previousDefinitionSql != null && !previousDefinitionSql.isBlank()) {
                Map<String, Object> archive = new LinkedHashMap<>();
                archive.put("type", "DROP_PROCEDURE");
                archive.put("name", cleanName);
                archive.put("routineType", normType);
                archive.put("definitionSql", stripTrailingSemicolons(previousDefinitionSql));
                archiveRel = writeArchive(datasourceId, id, archive);
            }

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("routineType", normType);

            SchemaChangeRecord rec = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "DROP_PROCEDURE", cleanName, normType, null, null, null,
                    false, false, null, null, false, archiveRel,
                    "Drop " + normType.toLowerCase(Locale.ROOT) + " " + cleanName,
                    details);
            try {
                applyAndPersistRecord(datasourceId, history, rec);
            } catch (SQLException | RuntimeException e) {
                deleteArchiveSilently(datasourceId, archiveRel);
                throw e;
            }
        }
    }

    public void rollbackChangeSets(String datasourceId, List<String> changeSetIds) {
        if (changeSetIds == null || changeSetIds.isEmpty()) {
            return;
        }
        synchronized (lockFor(datasourceId)) {
            Set<String> idSet = new HashSet<>(changeSetIds);
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            List<SchemaChangeRecord> remaining = history.stream()
                    .filter(r -> !idSet.contains(r.id()))
                    .toList();
            saveHistory(datasourceId, remaining);
            try {
                String dialectKey = resolveDialectKey(resolveProductName(datasourceId));
                String xml = renderChangelogXmlForRecords(activeNonPruned(remaining), dialectKey);
                Files.createDirectories(dsMigrationDir(datasourceId));
                writeString(changelogPath(datasourceId), xml);
            } catch (SQLException | IOException ignored) {
            }
            deleteChangelogEntries(datasourceId, idSet);
            for (SchemaChangeRecord r : history) {
                if (idSet.contains(r.id()) && r.archiveFile() != null) {
                    deleteArchiveSilently(datasourceId, r.archiveFile());
                }
            }
        }
    }

    public TableMetadata addColumn(String datasourceId, String tableName, AddColumnRequest request) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            if (request == null || request.name() == null || request.name().isBlank()) {
                throw new IllegalArgumentException("Column name must not be blank");
            }
            TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
            if (!schema.canAddColumns()) {
                throw new SecurityException(
                        "Table '" + schema.tableName() + "' does not allow ALTER TABLE ADD COLUMN");
            }

            String colName = request.name().trim();
            validateIdentifier(colName);
            if (schema.findColumn(colName).isPresent()) {
                throw new IllegalArgumentException("Column already exists: " + colName);
            }
            boolean nullable = Boolean.TRUE.equals(request.nullable());
            String defaultVal = request.defaultValue() == null ? null : request.defaultValue().trim();
            if (!nullable && (defaultVal == null || defaultVal.isEmpty())) {
                throw new IllegalArgumentException(
                        "A default value is required when adding a NOT NULL column to an existing table");
            }

            ForeignKeySpec resolvedFk = null;
            if (request.foreignKey() != null && request.foreignKey().referencedTable() != null
                    && !request.foreignKey().referencedTable().isBlank()) {
                ForeignKeySpec fk = request.foreignKey().withColumnsIfEmpty(colName);
                if (fk.columns().size() != 1 || !fk.columns().getFirst().equalsIgnoreCase(colName)) {
                    throw new IllegalArgumentException(
                            "Column-level foreign key must target only added column '" + colName + "'");
                }
                TableMetadata refSchema = introspector.inspectTable(datasourceId, fk.referencedTable());
                List<String> refCols = fk.referencedColumns();
                if (refCols.isEmpty()) {
                    if (refSchema.primaryKeyColumns().size() != 1) {
                        throw new IllegalArgumentException(
                                "Referenced table '" + refSchema.tableName() + "' must specify referencedColumns");
                    }
                    refCols = List.of(refSchema.primaryKeyColumns().getFirst());
                } else if (refCols.size() != 1) {
                    throw new IllegalArgumentException("Single-column foreign key must reference 1 parent column");
                } else {
                    String rc = refCols.getFirst();
                    refCols = List.of(refSchema.findColumn(rc)
                            .orElseThrow(() -> new IllegalArgumentException("Unknown referenced column: " + rc))
                            .name());
                }
                String fkName = fk.resolvedName(schema.tableName());
                if (hasFkNamed(schema, fkName)) {
                    throw new IllegalArgumentException("Foreign key already exists: " + fkName);
                }
                resolvedFk = new ForeignKeySpec(
                        fkName, List.of(colName), refSchema.tableName(), refCols, fk.onDelete(), fk.onUpdate());
            }

            DatasheetType baseType = request.datasheetType();
            String customType = request.customType();
            if (customType != null && !customType.isBlank()) {
                baseType = typeService != null
                        ? typeService.resolveBaseType(customType)
                        : (baseType == DatasheetType.UNKNOWN ? DatasheetType.STRING : baseType);
            }
            if (baseType == DatasheetType.UUID && defaultVal != null && !defaultVal.isEmpty()
                    && DatasheetTypeService.parseUuidOrNull(defaultVal) == null) {
                throw new IllegalArgumentException("Invalid UUID default value: " + defaultVal);
            }
            AddColumnRequest normalized = new AddColumnRequest(
                    colName, baseType, nullable, defaultVal, resolvedFk, customType);

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "addcol-" + sanitizeSlug(schema.tableName()) + "-" + sanitizeSlug(colName));
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("request", normalized);

            SchemaChangeRecord record = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "ADD_COLUMN", schema.tableName(), null, colName, null,
                    resolvedFk != null ? resolvedFk.name() : null,
                    false, false, null, null, false, null,
                    "Add column " + schema.tableName() + "." + colName
                            + (resolvedFk != null ? " -> " + resolvedFk.referencedTable() : ""),
                    details);

            applyAndPersistRecord(datasourceId, history, record);
            if (typeService != null && customType != null && !customType.isBlank()) {
                typeService.assignColumnType(datasourceId, schema.tableName(), colName, customType);
            }
            return introspector.inspectTable(datasourceId, schema.tableName());
        }
    }

    public TableMetadata renameTable(String datasourceId, String tableName, String newTableName) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            if (newTableName == null || newTableName.isBlank()) {
                throw new IllegalArgumentException("newTableName must not be blank");
            }
            TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
            if (!schema.canAddColumns()) {
                throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
            }
            String target = newTableName.trim();
            validateIdentifier(target);
            for (String existing : introspector.listTables(datasourceId)) {
                if (existing.equalsIgnoreCase(target)) {
                    throw new IllegalArgumentException("Target table already exists: " + target);
                }
            }

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "rentbl-" + sanitizeSlug(schema.tableName()) + "-" + sanitizeSlug(target));
            SchemaChangeRecord record = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "RENAME_TABLE", schema.tableName(), target, null, null, null,
                    false, false, null, null, false, null,
                    "Rename table " + schema.tableName() + " -> " + target,
                    Map.of());

            applyAndPersistRecord(datasourceId, history, record);
            if (typeService != null) {
                typeService.renameTable(datasourceId, schema.tableName(), target);
            }
            return introspector.inspectTable(datasourceId, target);
        }
    }

    public void dropTable(String datasourceId, String tableName) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
            if (!schema.canAddColumns()) {
                throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
            }

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "droptbl-" + sanitizeSlug(schema.tableName()));

            // Pre-drop archive: capture complete table schema, FKs, and all rows before dropping
            Map<String, Object> archive = captureTableArchive(datasourceId, schema);
            String archiveRel = writeArchive(datasourceId, id, archive);

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("archivedRowCount", ((List<?>) archive.getOrDefault("rows", List.of())).size());

            SchemaChangeRecord record = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "DROP_TABLE", schema.tableName(), null, null, null, null,
                    true, false, null, null, false, archiveRel,
                    "Drop table " + schema.tableName(),
                    details);

            try {
                applyAndPersistRecord(datasourceId, history, record);
                if (typeService != null) {
                    typeService.dropTable(datasourceId, schema.tableName());
                }
            } catch (SQLException | RuntimeException e) {
                deleteArchiveSilently(datasourceId, archiveRel);
                throw e;
            }
        }
    }

    public TableMetadata renameColumn(
            String datasourceId,
            String tableName,
            String columnName,
            String newColumnName) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            if (newColumnName == null || newColumnName.isBlank()) {
                throw new IllegalArgumentException("newColumnName must not be blank");
            }
            TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
            if (!schema.canAddColumns()) {
                throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
            }
            ColumnMetadata existing = schema.findColumn(columnName)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + columnName));
            String target = newColumnName.trim();
            validateIdentifier(target);
            if (schema.findColumn(target).isPresent()) {
                throw new IllegalArgumentException("Column already exists: " + target);
            }

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "rencol-" + sanitizeSlug(schema.tableName()) + "-" + sanitizeSlug(existing.name()));
            SchemaChangeRecord record = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "RENAME_COLUMN", schema.tableName(), null, existing.name(), target, null,
                    false, false, null, null, false, null,
                    "Rename column " + schema.tableName() + "." + existing.name() + " -> " + target,
                    Map.of());

            applyAndPersistRecord(datasourceId, history, record);
            if (typeService != null) {
                typeService.renameColumn(datasourceId, schema.tableName(), existing.name(), target);
            }
            return introspector.inspectTable(datasourceId, schema.tableName());
        }
    }

    public TableMetadata dropColumn(String datasourceId, String tableName, String columnName) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
            if (!schema.canAddColumns()) {
                throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
            }
            ColumnMetadata existing = schema.findColumn(columnName)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + columnName));
            if (existing.primaryKey()) {
                throw new IllegalArgumentException("Cannot drop primary key column: " + existing.name());
            }
            if (schema.columns().size() <= 1) {
                throw new IllegalArgumentException("Cannot drop the last remaining column of table: " + schema.tableName());
            }

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "dropcol-" + sanitizeSlug(schema.tableName()) + "-" + sanitizeSlug(existing.name()));

            // Pre-drop archive: capture column metadata, values keyed by PK, and affected FKs
            Map<String, Object> archive = captureColumnArchive(datasourceId, schema, existing);
            String archiveRel = writeArchive(datasourceId, id, archive);

            List<ForeignKeyMetadata> affectedFks = schema.findForeignKeysForColumn(existing.name());
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("droppedColumn", existing);
            details.put("affectedForeignKeys", affectedFks);
            details.put("archivedRowCount", ((List<?>) archive.getOrDefault("rows", List.of())).size());

            // Precompute SQLite table-rebuild script if needed (when column participates in FK/index or SQLite rebuild required)
            String product = resolveProductName(datasourceId);
            if (isSqlite(product) && (!affectedFks.isEmpty() || hasColumnIndexOnSqlite(datasourceId, schema.tableName(), existing.name()))) {
                String rebuildSql = buildSqliteRebuildSql(
                        datasourceId, schema, existing.name(), null, null);
                details.put("sqliteRebuildSql", rebuildSql);
            }

            SchemaChangeRecord record = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "DROP_COLUMN", schema.tableName(), null, existing.name(), null, null,
                    true, false, null, null, false, archiveRel,
                    "Drop column " + schema.tableName() + "." + existing.name(),
                    details);

            try {
                applyAndPersistRecord(datasourceId, history, record);
                if (typeService != null) {
                    typeService.dropColumn(datasourceId, schema.tableName(), existing.name());
                }
            } catch (SQLException | RuntimeException e) {
                deleteArchiveSilently(datasourceId, archiveRel);
                throw e;
            }
            return introspector.inspectTable(datasourceId, schema.tableName());
        }
    }

    public TableMetadata addForeignKey(String datasourceId, String tableName, ForeignKeySpec spec) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            if (spec == null) {
                throw new IllegalArgumentException("ForeignKeySpec must not be null");
            }
            TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
            if (!schema.canAddColumns()) {
                throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
            }
            if (spec.columns().isEmpty()) {
                throw new IllegalArgumentException("Foreign key must specify at least one local column");
            }
            if (spec.referencedTable() == null || spec.referencedTable().isBlank()) {
                throw new IllegalArgumentException("Foreign key must specify referencedTable");
            }

            List<String> localCols = new ArrayList<>();
            for (String c : spec.columns()) {
                ColumnMetadata col = schema.findColumn(c)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown local column: " + c));
                localCols.add(col.name());
            }

            TableMetadata refSchema = introspector.inspectTable(datasourceId, spec.referencedTable());
            List<String> refCols;
            if (spec.referencedColumns().isEmpty()) {
                if (refSchema.primaryKeyColumns().size() != localCols.size()) {
                    throw new IllegalArgumentException(
                            "referencedColumns is required when referenced table PK count does not match local FK column count");
                }
                refCols = List.copyOf(refSchema.primaryKeyColumns());
            } else {
                if (spec.referencedColumns().size() != localCols.size()) {
                    throw new IllegalArgumentException(
                            "Foreign key local column count (" + localCols.size()
                                    + ") must match referencedColumns count (" + spec.referencedColumns().size() + ")");
                }
                refCols = new ArrayList<>();
                for (String rc : spec.referencedColumns()) {
                    ColumnMetadata col = refSchema.findColumn(rc)
                            .orElseThrow(() -> new IllegalArgumentException("Unknown referenced column: " + rc));
                    refCols.add(col.name());
                }
            }

            String fkName = spec.resolvedName(schema.tableName());
            validateIdentifier(fkName);
            if (hasFkNamed(schema, fkName)) {
                throw new IllegalArgumentException("Foreign key already exists: " + fkName);
            }

            ForeignKeySpec normalizedFk = new ForeignKeySpec(
                    fkName, localCols, refSchema.tableName(), refCols, spec.onDelete(), spec.onUpdate());

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "addfk-" + sanitizeSlug(schema.tableName()) + "-" + sanitizeSlug(fkName));
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("foreignKey", normalizedFk);

            String product = resolveProductName(datasourceId);
            if (isSqlite(product)) {
                String rebuildSql = buildSqliteRebuildSql(
                        datasourceId, schema, null, normalizedFk, null);
                details.put("sqliteRebuildSql", rebuildSql);
            }

            SchemaChangeRecord record = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "ADD_FOREIGN_KEY", schema.tableName(), refSchema.tableName(),
                    String.join(",", localCols), String.join(",", refCols), fkName,
                    false, false, null, null, false, null,
                    "Add FK " + fkName + " on " + schema.tableName() + "(" + String.join(", ", localCols) + ") -> "
                            + refSchema.tableName() + "(" + String.join(", ", refCols) + ")",
                    details);

            applyAndPersistRecord(datasourceId, history, record);
            return introspector.inspectTable(datasourceId, schema.tableName());
        }
    }

    public TableMetadata dropForeignKey(String datasourceId, String tableName, String fkName) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            if (fkName == null || fkName.isBlank()) {
                throw new IllegalArgumentException("Foreign key name must not be blank");
            }
            TableMetadata schema = introspector.inspectTable(datasourceId, tableName);
            if (!schema.canAddColumns()) {
                throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
            }
            ForeignKeyMetadata existingFk = schema.foreignKeys().stream()
                    .filter(fk -> fk.name() != null && fk.name().equalsIgnoreCase(fkName.trim()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Foreign key '" + fkName + "' not found on table '" + schema.tableName() + "'"));

            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            String id = nextChangeId(history, "dropfk-" + sanitizeSlug(schema.tableName()) + "-" + sanitizeSlug(existingFk.name()));

            Map<String, Object> archive = new LinkedHashMap<>();
            archive.put("type", "DROP_FOREIGN_KEY");
            archive.put("tableName", schema.tableName());
            archive.put("foreignKey", existingFk);
            String archiveRel = writeArchive(datasourceId, id, archive);

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("droppedForeignKey", existingFk);

            String product = resolveProductName(datasourceId);
            if (isSqlite(product)) {
                String rebuildSql = buildSqliteRebuildSql(
                        datasourceId, schema, null, null, existingFk.name());
                details.put("sqliteRebuildSql", rebuildSql);
            }

            SchemaChangeRecord record = new SchemaChangeRecord(
                    id, "datasheet", Instant.now().toString(),
                    "DROP_FOREIGN_KEY", schema.tableName(), existingFk.referencedTable(),
                    String.join(",", existingFk.columns()), String.join(",", existingFk.referencedColumns()),
                    existingFk.name(),
                    true, false, null, null, false, archiveRel,
                    "Drop FK " + existingFk.name() + " on " + schema.tableName(),
                    details);

            try {
                applyAndPersistRecord(datasourceId, history, record);
            } catch (SQLException | RuntimeException e) {
                deleteArchiveSilently(datasourceId, archiveRel);
                throw e;
            }
            return introspector.inspectTable(datasourceId, schema.tableName());
        }
    }

    // ==================== Safe Local Revert, Audit, Prune & Deploy ====================

    public Map<String, Object> listMigrations(String datasourceId) {
        synchronized (lockFor(datasourceId)) {
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            MigrationAuditReport audit = computeAudit(datasourceId, history);
            List<Map<String, Object>> appliedRows = readAppliedChangelogRows(datasourceId);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("datasourceId", datasourceId);
            out.put("history", history);
            out.put("databaseChangelog", appliedRows);
            out.put("audit", audit);
            return out;
        }
    }

    public MigrationAuditReport auditChangelog(String datasourceId) {
        synchronized (lockFor(datasourceId)) {
            return computeAudit(datasourceId, loadHistory(datasourceId));
        }
    }

    /**
     * Reverts a previous schema change locally by issuing an inverse Liquibase changeSet AND restoring
     * any pre-drop archived data (e.g., column values keyed by PK or dropped table rows & FKs) so data
     * is preserved locally while marking the reversion pair clearly for pre-deployment audit.
     */
    public Map<String, Object> revertChangeSet(String datasourceId, String changeSetId) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            requireWritable(datasourceId);
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            int idx = -1;
            for (int i = 0; i < history.size(); i++) {
                if (history.get(i).id().equals(changeSetId)) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) {
                throw new IllegalArgumentException("ChangeSet not found: " + changeSetId);
            }
            SchemaChangeRecord target = history.get(idx);
            if (target.pruned()) {
                throw new IllegalArgumentException("ChangeSet has already been pruned: " + changeSetId);
            }
            if (target.reverted()) {
                throw new IllegalArgumentException("ChangeSet has already been reverted by: " + target.revertedById());
            }

            int restoredRows = 0;
            String product = resolveProductName(datasourceId);
            String revertId;
            SchemaChangeRecord revertRecord;

            switch (target.operation()) {
                case "DROP_COLUMN" -> {
                    Map<String, Object> archive = readArchive(datasourceId, target.archiveFile());
                    ColumnMetadata archivedCol = convertMap(archive.get("column"), ColumnMetadata.class);
                    TableMetadata currentSchema = introspector.inspectTable(datasourceId, target.tableName());
                    if (currentSchema.findColumn(archivedCol.name()).isPresent()) {
                        throw new IllegalArgumentException("Column already exists: " + archivedCol.name());
                    }

                    // If column was NOT NULL without default in original table, add nullable or with default first,
                    // restore rows, and carry archived FKs back if single-column or addFk cleanly.
                    AddColumnRequest addBackReq = new AddColumnRequest(
                            archivedCol.name(),
                            archivedCol.datasheetType(),
                            true,
                            archivedCol.defaultValue(),
                            null);
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("request", addBackReq);
                    details.put("restoredFromArchive", target.archiveFile());

                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "ADD_COLUMN", target.tableName(), null, archivedCol.name(), null, null,
                            false, false, null, target.id(), false, null,
                            "Revert drop column " + target.tableName() + "." + archivedCol.name() + " (with data restore)",
                            details);

                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                    if (typeService != null) {
                        if (archivedCol.customType() != null && !archivedCol.customType().isBlank()) {
                            typeService.assignColumnType(datasourceId, target.tableName(), archivedCol.name(), archivedCol.customType());
                        }
                        if (archivedCol.primaryKey() && archivedCol.autoGenerated() && archivedCol.datasheetType() == DatasheetType.UUID) {
                            typeService.setColumnAutoGenerated(datasourceId, target.tableName(), archivedCol.name(), true);
                        }
                    }
                    restoredRows = restoreColumnArchiveData(datasourceId, currentSchema, archivedCol, archive);

                    // Restore any FKs that were dropped alongside the column
                    List<ForeignKeyMetadata> archivedFks = convertList(archive.get("foreignKeys"), ForeignKeyMetadata.class);
                    for (ForeignKeyMetadata fk : archivedFks) {
                        TableMetadata refreshed = introspector.inspectTable(datasourceId, target.tableName());
                        boolean allColsPresent = fk.columns().stream().allMatch(c -> refreshed.findColumn(c).isPresent());
                        if (allColsPresent && !hasFkNamed(refreshed, fk.name())) {
                            addForeignKey(datasourceId, target.tableName(), new ForeignKeySpec(
                                    fk.name(), fk.columns(), fk.referencedTable(),
                                    fk.referencedColumns(), fk.onDelete(), fk.onUpdate()));
                        }
                    }
                }
                case "DROP_TABLE" -> {
                    Map<String, Object> archive = readArchive(datasourceId, target.archiveFile());
                    TableMetadata archivedSchema = convertMap(archive.get("tableSchema"), TableMetadata.class);
                    for (String existing : introspector.listTables(datasourceId)) {
                        if (existing.equalsIgnoreCase(archivedSchema.tableName())) {
                            throw new IllegalArgumentException("Table already exists: " + archivedSchema.tableName());
                        }
                    }
                    List<CreateTableRequest.ColumnSpec> colSpecs = new ArrayList<>();
                    for (ColumnMetadata col : archivedSchema.columns()) {
                        colSpecs.add(new CreateTableRequest.ColumnSpec(
                                col.name(), col.datasheetType(), col.primaryKey(), col.autoGenerated(),
                                col.nullable(), col.defaultValue(), null, col.customType()));
                    }
                    List<ForeignKeySpec> fkSpecs = archivedSchema.foreignKeys().stream()
                            .map(fk -> new ForeignKeySpec(
                                    fk.name(), fk.columns(), fk.referencedTable(),
                                    fk.referencedColumns(), fk.onDelete(), fk.onUpdate()))
                            .toList();
                    CreateTableRequest recreateReq = new CreateTableRequest(archivedSchema.tableName(), colSpecs, fkSpecs);

                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("request", recreateReq);
                    details.put("restoredFromArchive", target.archiveFile());

                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "CREATE_TABLE", archivedSchema.tableName(), null, null, null, null,
                            false, false, null, target.id(), false, null,
                            "Revert drop table " + archivedSchema.tableName() + " (with data restore)",
                            details);

                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                    if (typeService != null) {
                        for (ColumnMetadata col : archivedSchema.columns()) {
                            if (col.customType() != null && !col.customType().isBlank()) {
                                typeService.assignColumnType(datasourceId, archivedSchema.tableName(), col.name(), col.customType());
                            }
                            if (col.primaryKey() && col.autoGenerated() && col.datasheetType() == DatasheetType.UUID) {
                                typeService.setColumnAutoGenerated(datasourceId, archivedSchema.tableName(), col.name(), true);
                            }
                        }
                    }
                    restoredRows = restoreTableArchiveRows(datasourceId, archivedSchema, archive);
                }
                case "DROP_FOREIGN_KEY" -> {
                    Map<String, Object> archive = readArchive(datasourceId, target.archiveFile());
                    ForeignKeyMetadata archivedFk = convertMap(archive.get("foreignKey"), ForeignKeyMetadata.class);
                    TableMetadata schema = introspector.inspectTable(datasourceId, target.tableName());
                    if (hasFkNamed(schema, archivedFk.name())) {
                        throw new IllegalArgumentException("Foreign key already exists: " + archivedFk.name());
                    }
                    ForeignKeySpec fkSpec = new ForeignKeySpec(
                            archivedFk.name(), archivedFk.columns(), archivedFk.referencedTable(),
                            archivedFk.referencedColumns(), archivedFk.onDelete(), archivedFk.onUpdate());

                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("foreignKey", fkSpec);
                    if (isSqlite(product)) {
                        details.put("sqliteRebuildSql", buildSqliteRebuildSql(
                                datasourceId, schema, null, fkSpec, null));
                    }
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "ADD_FOREIGN_KEY", schema.tableName(), fkSpec.referencedTable(),
                            String.join(",", fkSpec.columns()), String.join(",", fkSpec.referencedColumns()),
                            fkSpec.name(),
                            false, false, null, target.id(), false, null,
                            "Revert drop FK " + fkSpec.name() + " on " + schema.tableName(),
                            details);

                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "ADD_COLUMN" -> {
                    TableMetadata schema = introspector.inspectTable(datasourceId, target.tableName());
                    ColumnMetadata col = schema.findColumn(target.columnName())
                            .orElseThrow(() -> new IllegalArgumentException("Column no longer exists: " + target.columnName()));
                    if (col.primaryKey()) {
                        throw new IllegalArgumentException("Cannot revert addition of primary key column");
                    }
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> archive = captureColumnArchive(datasourceId, schema, col);
                    String archiveRel = writeArchive(datasourceId, revertId, archive);

                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("droppedColumn", col);
                    List<ForeignKeyMetadata> affectedFks = schema.findForeignKeysForColumn(col.name());
                    details.put("affectedForeignKeys", affectedFks);
                    if (isSqlite(product) && (!affectedFks.isEmpty() || hasColumnIndexOnSqlite(datasourceId, schema.tableName(), col.name()))) {
                        details.put("sqliteRebuildSql", buildSqliteRebuildSql(datasourceId, schema, col.name(), null, null));
                    }

                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "DROP_COLUMN", schema.tableName(), null, col.name(), null, null,
                            true, false, null, target.id(), false, archiveRel,
                            "Revert add column " + schema.tableName() + "." + col.name(),
                            details);

                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                    if (typeService != null) {
                        typeService.dropColumn(datasourceId, schema.tableName(), col.name());
                    }
                }
                case "CREATE_TABLE" -> {
                    TableMetadata schema = introspector.inspectTable(datasourceId, target.tableName());
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> archive = captureTableArchive(datasourceId, schema);
                    String archiveRel = writeArchive(datasourceId, revertId, archive);

                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "DROP_TABLE", schema.tableName(), null, null, null, null,
                            true, false, null, target.id(), false, archiveRel,
                            "Revert create table " + schema.tableName(),
                            Map.of());

                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                    if (typeService != null) {
                        typeService.dropTable(datasourceId, schema.tableName());
                    }
                }
                case "RENAME_TABLE" -> {
                    TableMetadata schema = introspector.inspectTable(datasourceId, target.targetTableName());
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "RENAME_TABLE", schema.tableName(), target.tableName(), null, null, null,
                            false, false, null, target.id(), false, null,
                            "Revert rename table " + schema.tableName() + " -> " + target.tableName(),
                            Map.of());

                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                    if (typeService != null) {
                        typeService.renameTable(datasourceId, schema.tableName(), target.tableName());
                    }
                }
                case "RENAME_COLUMN" -> {
                    TableMetadata schema = introspector.inspectTable(datasourceId, target.tableName());
                    ColumnMetadata col = schema.findColumn(target.targetColumnName())
                            .orElseThrow(() -> new IllegalArgumentException(
                                    "Renamed column no longer exists: " + target.targetColumnName()));
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "RENAME_COLUMN", schema.tableName(), null, col.name(), target.columnName(), null,
                            false, false, null, target.id(), false, null,
                            "Revert rename column " + schema.tableName() + "." + col.name() + " -> " + target.columnName(),
                            Map.of());

                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                    if (typeService != null) {
                        typeService.renameColumn(datasourceId, schema.tableName(), col.name(), target.columnName());
                    }
                }
                case "ADD_FOREIGN_KEY" -> {
                    TableMetadata schema = introspector.inspectTable(datasourceId, target.tableName());
                    ForeignKeyMetadata existingFk = schema.foreignKeys().stream()
                            .filter(fk -> fk.name() != null && fk.name().equalsIgnoreCase(target.foreignKeyName()))
                            .findFirst()
                            .orElseThrow(() -> new IllegalArgumentException(
                                    "Foreign key no longer exists: " + target.foreignKeyName()));

                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> archive = new LinkedHashMap<>();
                    archive.put("type", "DROP_FOREIGN_KEY");
                    archive.put("tableName", schema.tableName());
                    archive.put("foreignKey", existingFk);
                    String archiveRel = writeArchive(datasourceId, revertId, archive);

                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("droppedForeignKey", existingFk);
                    if (isSqlite(product)) {
                        details.put("sqliteRebuildSql", buildSqliteRebuildSql(
                                datasourceId, schema, null, null, existingFk.name()));
                    }

                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "DROP_FOREIGN_KEY", schema.tableName(), existingFk.referencedTable(),
                            String.join(",", existingFk.columns()), String.join(",", existingFk.referencedColumns()),
                            existingFk.name(),
                            true, false, null, target.id(), false, archiveRel,
                            "Revert add FK " + existingFk.name(),
                            details);

                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "CREATE_INDEX" -> {
                    DbmsDialect.IndexBlueprint idxBp = convertMap(target.details().get("index"), DbmsDialect.IndexBlueprint.class);
                    String indexName = idxBp != null ? idxBp.targetName() : target.columnName();
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    if (idxBp != null) {
                        details.put("index", idxBp);
                    }
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "DROP_INDEX", target.tableName(), null, indexName, null, null,
                            false, false, null, target.id(), false, null,
                            "Revert create index " + indexName + " on " + target.tableName(),
                            details);
                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "DROP_INDEX" -> {
                    DbmsDialect.IndexBlueprint idxBp = convertMap(target.details().get("index"), DbmsDialect.IndexBlueprint.class);
                    if (idxBp == null) {
                        throw new IllegalArgumentException("Index definition missing; cannot revert DROP_INDEX: " + changeSetId);
                    }
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("index", idxBp);
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "CREATE_INDEX", target.tableName(), null, idxBp.targetName(), null, null,
                            false, false, null, target.id(), false, null,
                            "Revert drop index " + idxBp.targetName() + " on " + target.tableName(),
                            details);
                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "CREATE_VIEW" -> {
                    String viewName = target.tableName();
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    String archiveRel = null;
                    Object sqlObj = target.details().get("selectSql");
                    if (sqlObj instanceof String s && !s.isBlank()) {
                        Map<String, Object> archive = new LinkedHashMap<>();
                        archive.put("type", "DROP_VIEW");
                        archive.put("viewName", viewName);
                        archive.put("selectSql", s);
                        archiveRel = writeArchive(datasourceId, revertId, archive);
                    }
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "DROP_VIEW", viewName, null, null, null, null,
                            false, false, null, target.id(), false, archiveRel,
                            "Revert create SQL view " + viewName,
                            Map.of());
                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "REPLACE_VIEW" -> {
                    Map<String, Object> archive = readArchive(datasourceId, target.archiveFile());
                    String prevSql = String.valueOf(archive.getOrDefault("selectSql", ""));
                    if (prevSql.isBlank()) {
                        throw new IllegalStateException("Archived previous SQL view definition is empty");
                    }
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("selectSql", prevSql);
                    details.put("replaceIfExists", true);
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "REPLACE_VIEW", target.tableName(), null, null, null, null,
                            false, false, null, target.id(), false, null,
                            "Revert replace SQL view " + target.tableName(),
                            details);
                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "DROP_VIEW" -> {
                    Map<String, Object> archive = readArchive(datasourceId, target.archiveFile());
                    String prevSql = String.valueOf(archive.getOrDefault("selectSql", ""));
                    if (prevSql.isBlank()) {
                        throw new IllegalStateException("Archived SQL view definition is empty");
                    }
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("selectSql", prevSql);
                    details.put("replaceIfExists", true);
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "CREATE_VIEW", target.tableName(), null, null, null, null,
                            false, false, null, target.id(), false, null,
                            "Revert drop SQL view " + target.tableName(),
                            details);
                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "CREATE_PROCEDURE" -> {
                    String procName = target.tableName();
                    String routineType = normalizeRoutineType(
                            target.targetTableName() != null
                                    ? target.targetTableName()
                                    : String.valueOf(target.details().getOrDefault("routineType", "PROCEDURE")));
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    String archiveRel = null;
                    Object defObj = target.details().get("definitionSql");
                    if (defObj instanceof String def && !def.isBlank()) {
                        Map<String, Object> archive = new LinkedHashMap<>();
                        archive.put("type", "DROP_PROCEDURE");
                        archive.put("name", procName);
                        archive.put("routineType", routineType);
                        archive.put("definitionSql", def);
                        archiveRel = writeArchive(datasourceId, revertId, archive);
                    }
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("routineType", routineType);
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "DROP_PROCEDURE", procName, routineType, null, null, null,
                            false, false, null, target.id(), false, archiveRel,
                            "Revert create " + routineType.toLowerCase(Locale.ROOT) + " " + procName,
                            details);
                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "REPLACE_PROCEDURE" -> {
                    Map<String, Object> archive = readArchive(datasourceId, target.archiveFile());
                    String prevDef = String.valueOf(archive.getOrDefault("definitionSql", ""));
                    String routineType = normalizeRoutineType(
                            String.valueOf(archive.getOrDefault("routineType",
                                    target.targetTableName() != null ? target.targetTableName() : "PROCEDURE")));
                    if (prevDef.isBlank()) {
                        throw new IllegalStateException("Archived previous procedure definition is empty");
                    }
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("routineType", routineType);
                    details.put("definitionSql", prevDef);
                    details.put("replaceIfExists", true);
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "REPLACE_PROCEDURE", target.tableName(), routineType, null, null, null,
                            false, false, null, target.id(), false, null,
                            "Revert replace " + routineType.toLowerCase(Locale.ROOT) + " " + target.tableName(),
                            details);
                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                case "DROP_PROCEDURE" -> {
                    Map<String, Object> archive = readArchive(datasourceId, target.archiveFile());
                    String prevDef = String.valueOf(archive.getOrDefault("definitionSql", ""));
                    String routineType = normalizeRoutineType(
                            String.valueOf(archive.getOrDefault("routineType",
                                    target.targetTableName() != null ? target.targetTableName() : "PROCEDURE")));
                    if (prevDef.isBlank()) {
                        throw new IllegalStateException("Archived procedure definition is empty");
                    }
                    revertId = nextChangeId(history, "revert-" + sanitizeSlug(target.id()));
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("routineType", routineType);
                    details.put("definitionSql", prevDef);
                    details.put("replaceIfExists", true);
                    revertRecord = new SchemaChangeRecord(
                            revertId, "datasheet", Instant.now().toString(),
                            "CREATE_PROCEDURE", target.tableName(), routineType, null, null, null,
                            false, false, null, target.id(), false, null,
                            "Revert drop " + routineType.toLowerCase(Locale.ROOT) + " " + target.tableName(),
                            details);
                    applyAndPersistRevert(datasourceId, history, idx, revertRecord);
                }
                default -> throw new IllegalArgumentException("Unsupported operation for revert: " + target.operation());
            }

            MigrationAuditReport auditAfter = computeAudit(datasourceId, loadHistory(datasourceId));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("revertedChangeId", changeSetId);
            result.put("revertingChangeId", revertId);
            result.put("restoredRowCount", restoredRows);
            result.put("audit", auditAfter);
            return result;
        }
    }

    /**
     * Prunes / squashes cancelled reversion pairs from the deployable changelog and synchronizes
     * the local {@code DATABASECHANGELOG} table so clean deployments do not wipe pre-existing data.
     */
    public Map<String, Object> pruneReversions(String datasourceId) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            MigrationAuditReport audit = computeAudit(datasourceId, history);

            Set<String> idsToPrune = new LinkedHashSet<>();
            for (MigrationAuditReport.AuditIssue issue : audit.issues()) {
                if (issue.canPrune()) {
                    idsToPrune.add(issue.originalChangeId());
                    idsToPrune.add(issue.revertingChangeId());
                }
            }

            if (idsToPrune.isEmpty()) {
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("prunedCount", 0);
                res.put("prunedChangeSetIds", List.of());
                res.put("audit", audit);
                res.put("changelogXml", renderChangelogXmlForRecords(
                        activeNonPruned(history), resolveDialectKey(resolveProductName(datasourceId))));
                return res;
            }

            List<SchemaChangeRecord> updated = history.stream()
                    .map(r -> idsToPrune.contains(r.id()) ? r.markPruned() : r)
                    .toList();

            saveHistory(datasourceId, updated);
            String localDialect = resolveDialectKey(resolveProductName(datasourceId));
            String cleanXml = renderChangelogXmlForRecords(activeNonPruned(updated), localDialect);
            try {
                Files.createDirectories(dsMigrationDir(datasourceId));
                writeString(changelogPath(datasourceId), cleanXml);
            } catch (IOException e) {
                throw new SQLException("Failed writing pruned Liquibase changelog: " + e.getMessage(), e);
            }

            // Keep DATABASECHANGELOG synchronized on the local datasource
            deleteChangelogEntries(datasourceId, idsToPrune);
            for (SchemaChangeRecord r : history) {
                if (idsToPrune.contains(r.id()) && r.archiveFile() != null) {
                    deleteArchiveSilently(datasourceId, r.archiveFile());
                }
            }

            MigrationAuditReport auditAfter = computeAudit(datasourceId, updated);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("prunedCount", idsToPrune.size());
            res.put("prunedChangeSetIds", List.copyOf(idsToPrune));
            res.put("audit", auditAfter);
            res.put("changelogXml", cleanXml);
            return res;
        }
    }

    public Map<String, Object> exportDeploymentChangelog(
            String datasourceId,
            String targetDbms,
            boolean pruneReversions) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            List<SchemaChangeRecord> history = loadHistory(datasourceId);
            MigrationAuditReport audit = computeAudit(datasourceId, history);

            Set<String> cancelledIds = new HashSet<>();
            if (pruneReversions) {
                for (MigrationAuditReport.AuditIssue issue : audit.issues()) {
                    if (issue.canPrune()) {
                        cancelledIds.add(issue.originalChangeId());
                        cancelledIds.add(issue.revertingChangeId());
                    }
                }
            }

            List<SchemaChangeRecord> exportRecords = activeNonPruned(history).stream()
                    .filter(r -> !cancelledIds.contains(r.id()))
                    .toList();

            String dialectKey = (targetDbms == null || targetDbms.isBlank() || "auto".equalsIgnoreCase(targetDbms))
                    ? resolveDialectKey(resolveProductName(datasourceId))
                    : normalizeDialectKey(targetDbms);

            String xml = renderChangelogXmlForRecords(exportRecords, dialectKey);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("datasourceId", datasourceId);
            out.put("dialect", dialectKey);
            out.put("changeSetCount", exportRecords.size());
            out.put("excludedReversionCount", cancelledIds.size());
            out.put("audit", audit);
            out.put("changelogXml", xml);
            return out;
        }
    }

    public Map<String, Object> deployChangelogToDatasource(
            String sourceDatasourceId,
            String targetDatasourceId,
            boolean pruneReversions,
            boolean force) throws SQLException {
        if (targetDatasourceId == null || targetDatasourceId.isBlank()) {
            throw new IllegalArgumentException("targetDatasourceId must not be blank");
        }
        requireWritable(targetDatasourceId);

        MigrationAuditReport audit;
        List<SchemaChangeRecord> recordsToDeploy;
        Set<String> excludedIds = new LinkedHashSet<>();

        synchronized (lockFor(sourceDatasourceId)) {
            List<SchemaChangeRecord> history = loadHistory(sourceDatasourceId);
            audit = computeAudit(sourceDatasourceId, history);
            if (!audit.safeToDeploy() && !pruneReversions && !force) {
                throw new IllegalStateException(
                        "Deployment blocked by migration audit: " + audit.destructiveReversionRisks()
                                + " destructive reversion data-loss risk(s) detected. "
                                + "Run prune-reversions or enable pruneReversions=true.");
            }
            if (pruneReversions) {
                for (MigrationAuditReport.AuditIssue issue : audit.issues()) {
                    if (issue.canPrune()) {
                        excludedIds.add(issue.originalChangeId());
                        excludedIds.add(issue.revertingChangeId());
                    }
                }
            }
            recordsToDeploy = activeNonPruned(history).stream()
                    .filter(r -> !excludedIds.contains(r.id()))
                    .toList();
        }

        String targetDialect = resolveDialectKey(resolveProductName(targetDatasourceId));
        String deployXml = renderChangelogXmlForRecords(recordsToDeploy, targetDialect);

        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("ds-liquibase-deploy-");
            Path tempXml = tempDir.resolve("changelog.xml");
            Files.writeString(tempXml, deployXml, StandardCharsets.UTF_8);
            runLiquibaseUpdate(targetDatasourceId, tempDir);
        } catch (IOException e) {
            throw new SQLException("Failed staging deployment changelog: " + e.getMessage(), e);
        } finally {
            if (tempDir != null) {
                deleteDirectoryQuietly(tempDir);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "DEPLOYED");
        out.put("sourceDatasourceId", sourceDatasourceId);
        out.put("targetDatasourceId", targetDatasourceId);
        out.put("targetDialect", targetDialect);
        out.put("deployedChangeSetCount", recordsToDeploy.size());
        out.put("excludedReversionCount", excludedIds.size());
        out.put("auditBefore", audit);
        return out;
    }

    // ==================== Audit Engine ====================

    private MigrationAuditReport computeAudit(String datasourceId, List<SchemaChangeRecord> history) {
        List<SchemaChangeRecord> active = activeNonPruned(history);
        List<MigrationAuditReport.AuditIssue> issues = new ArrayList<>();
        Set<String> pairedIds = new HashSet<>();

        // 1. Explicitly linked revert pairs
        Map<String, SchemaChangeRecord> byId = new LinkedHashMap<>();
        Map<String, Integer> indexById = new LinkedHashMap<>();
        for (int i = 0; i < active.size(); i++) {
            SchemaChangeRecord r = active.get(i);
            byId.put(r.id(), r);
            indexById.put(r.id(), i);
        }
        for (SchemaChangeRecord rev : active) {
            if (rev.revertsChangeId() != null && !rev.revertsChangeId().isBlank()) {
                SchemaChangeRecord orig = byId.get(rev.revertsChangeId());
                if (orig != null && !pairedIds.contains(orig.id()) && !pairedIds.contains(rev.id())) {
                    pairedIds.add(orig.id());
                    pairedIds.add(rev.id());
                    int oi = indexById.getOrDefault(orig.id(), -1);
                    int ri = indexById.getOrDefault(rev.id(), -1);
                    boolean canPrune = hasNoInterveningReference(active, oi, ri, orig);
                    issues.add(classifyPair(orig, rev, false, canPrune));
                }
            }
        }

        // 2. Unlinked manual inverse pairs (e.g. manually DROP_COLUMN then manually ADD_COLUMN same column)
        for (int i = 0; i < active.size(); i++) {
            SchemaChangeRecord a = active.get(i);
            if (pairedIds.contains(a.id())) {
                continue;
            }
            for (int j = i + 1; j < active.size(); j++) {
                SchemaChangeRecord b = active.get(j);
                if (pairedIds.contains(b.id())) {
                    continue;
                }
                if (isInversePair(a, b)) {
                    pairedIds.add(a.id());
                    pairedIds.add(b.id());
                    boolean canPrune = hasNoInterveningReference(active, i, j, a);
                    issues.add(classifyPair(a, b, true, canPrune));
                    break;
                }
            }
        }

        int destructiveRisks = (int) issues.stream()
                .filter(i -> "REVERSION_DATA_LOSS_RISK".equals(i.issueCode()))
                .count();
        int noopPairs = (int) issues.stream()
                .filter(i -> "NOOP_CANCELLED_PAIR".equals(i.issueCode()))
                .count();
        boolean safe = destructiveRisks == 0;
        String recommended = issues.isEmpty()
                ? "Changelog is clean and ready for deployment."
                : destructiveRisks > 0
                ? "Prune/squash " + issues.size() + " cancelled reversion pair(s) before deployment to prevent data loss on existing target databases."
                : "Optionally prune " + noopPairs + " redundant no-op change pair(s) for a cleaner deployment history.";

        return new MigrationAuditReport(
                datasourceId,
                history.size(),
                active.size(),
                destructiveRisks,
                noopPairs,
                safe,
                issues,
                recommended);
    }

    private static boolean hasNoInterveningReference(
            List<SchemaChangeRecord> active,
            int startIdx,
            int endIdx,
            SchemaChangeRecord orig) {
        if (startIdx < 0 || endIdx <= startIdx) {
            return true;
        }
        for (int k = startIdx + 1; k < endIdx; k++) {
            SchemaChangeRecord mid = active.get(k);
            if (eqIgnoreCase(mid.tableName(), orig.tableName())
                    || eqIgnoreCase(mid.targetTableName(), orig.tableName())
                    || (orig.targetTableName() != null && (eqIgnoreCase(mid.tableName(), orig.targetTableName())
                            || eqIgnoreCase(mid.targetTableName(), orig.targetTableName())))) {
                return false;
            }
        }
        return true;
    }

    private static MigrationAuditReport.AuditIssue classifyPair(
            SchemaChangeRecord orig,
            SchemaChangeRecord rev,
            boolean inferredManual,
            boolean canPrune) {
        boolean destructive = orig.destructive()
                || "DROP_COLUMN".equals(orig.operation())
                || "DROP_TABLE".equals(orig.operation())
                || "DROP_FOREIGN_KEY".equals(orig.operation());
        String kindLabel = inferredManual ? "Manual inverse pair" : "Reverted change pair";
        if (destructive) {
            String target = orig.columnName() != null
                    ? orig.tableName() + "." + orig.columnName()
                    : orig.tableName();
            return new MigrationAuditReport.AuditIssue(
                    "CRITICAL",
                    "REVERSION_DATA_LOSS_RISK",
                    orig.id(),
                    rev.id(),
                    orig.operation() + " -> " + rev.operation(),
                    orig.tableName(),
                    orig.columnName(),
                    kindLabel + " on '" + target + "' (" + orig.id() + " followed by " + rev.id()
                            + "): deploying both will destroy pre-existing data on target databases."
                            + (canPrune ? "" : " Intervening changes reference this table; review manually before pruning."),
                    canPrune);
        }
        return new MigrationAuditReport.AuditIssue(
                "WARNING",
                "NOOP_CANCELLED_PAIR",
                orig.id(),
                rev.id(),
                orig.operation() + " -> " + rev.operation(),
                orig.tableName(),
                orig.columnName(),
                kindLabel + " (" + orig.id() + " cancelled by " + rev.id() + ") is a net no-op"
                        + (canPrune ? " and can be pruned." : ", but intervening changes reference this table."),
                canPrune);
    }

    private static boolean isInversePair(SchemaChangeRecord a, SchemaChangeRecord b) {
        if ("DROP_COLUMN".equals(a.operation()) && "ADD_COLUMN".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName()) && eqIgnoreCase(a.columnName(), b.columnName());
        }
        if ("ADD_COLUMN".equals(a.operation()) && "DROP_COLUMN".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName()) && eqIgnoreCase(a.columnName(), b.columnName());
        }
        if ("DROP_TABLE".equals(a.operation()) && "CREATE_TABLE".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName());
        }
        if ("CREATE_TABLE".equals(a.operation()) && "DROP_TABLE".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName());
        }
        if ("RENAME_TABLE".equals(a.operation()) && "RENAME_TABLE".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.targetTableName()) && eqIgnoreCase(a.targetTableName(), b.tableName());
        }
        if ("RENAME_COLUMN".equals(a.operation()) && "RENAME_COLUMN".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName())
                    && eqIgnoreCase(a.columnName(), b.targetColumnName())
                    && eqIgnoreCase(a.targetColumnName(), b.columnName());
        }
        if ("DROP_FOREIGN_KEY".equals(a.operation()) && "ADD_FOREIGN_KEY".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName()) && eqIgnoreCase(a.foreignKeyName(), b.foreignKeyName());
        }
        if ("ADD_FOREIGN_KEY".equals(a.operation()) && "DROP_FOREIGN_KEY".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName()) && eqIgnoreCase(a.foreignKeyName(), b.foreignKeyName());
        }
        if ("CREATE_INDEX".equals(a.operation()) && "DROP_INDEX".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName()) && eqIgnoreCase(a.columnName(), b.columnName());
        }
        if ("DROP_INDEX".equals(a.operation()) && "CREATE_INDEX".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName()) && eqIgnoreCase(a.columnName(), b.columnName());
        }
        if ("CREATE_VIEW".equals(a.operation()) && "DROP_VIEW".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName());
        }
        if ("DROP_VIEW".equals(a.operation()) && "CREATE_VIEW".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName());
        }
        if ("CREATE_PROCEDURE".equals(a.operation()) && "DROP_PROCEDURE".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName());
        }
        if ("DROP_PROCEDURE".equals(a.operation()) && "CREATE_PROCEDURE".equals(b.operation())) {
            return eqIgnoreCase(a.tableName(), b.tableName());
        }
        return false;
    }

    // ==================== Liquibase Execution & XML Generation ====================

    private void applyAndPersistRecord(
            String datasourceId,
            List<SchemaChangeRecord> existingHistory,
            SchemaChangeRecord newRecord) throws SQLException {
        List<SchemaChangeRecord> updated = new ArrayList<>(existingHistory);
        updated.add(newRecord);
        executeAndSaveChangelog(datasourceId, updated);
    }

    private void applyAndPersistRecords(
            String datasourceId,
            List<SchemaChangeRecord> existingHistory,
            List<SchemaChangeRecord> newRecords) throws SQLException {
        List<SchemaChangeRecord> updated = new ArrayList<>(existingHistory);
        updated.addAll(newRecords);
        executeAndSaveChangelog(datasourceId, updated);
    }

    private void applyAndPersistRevert(
            String datasourceId,
            List<SchemaChangeRecord> existingHistory,
            int targetIdx,
            SchemaChangeRecord revertRecord) throws SQLException {
        List<SchemaChangeRecord> updated = new ArrayList<>(existingHistory);
        updated.set(targetIdx, updated.get(targetIdx).markReverted(revertRecord.id()));
        updated.add(revertRecord);
        executeAndSaveChangelog(datasourceId, updated);
    }

    private void executeAndSaveChangelog(String datasourceId, List<SchemaChangeRecord> updatedHistory)
            throws SQLException {
        Path dsDir = dsMigrationDir(datasourceId);
        Path xmlPath = changelogPath(datasourceId);
        String previousXml = null;
        boolean hadXml = Files.exists(xmlPath);
        try {
            Files.createDirectories(dsDir);
            if (hadXml) {
                previousXml = Files.readString(xmlPath, StandardCharsets.UTF_8);
            }
            String dialectKey = resolveDialectKey(resolveProductName(datasourceId));
            String xml = renderChangelogXmlForRecords(activeNonPruned(updatedHistory), dialectKey);
            Files.writeString(xmlPath, xml, StandardCharsets.UTF_8);
            runLiquibaseUpdate(datasourceId, dsDir);
            saveHistory(datasourceId, updatedHistory);
        } catch (Exception e) {
            // Rollback changelog.xml to keep filesystem consistent with DB
            try {
                if (hadXml && previousXml != null) {
                    Files.writeString(xmlPath, previousXml, StandardCharsets.UTF_8);
                } else {
                    Files.deleteIfExists(xmlPath);
                }
            } catch (IOException ignored) {
            }
            if (e instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            throw new SQLException("Liquibase migration failed: " + e.getMessage(), e);
        }
    }

    public boolean applySeedChangelogIfPresent(String datasourceId) throws SQLException {
        synchronized (lockFor(datasourceId)) {
            Path dsDir = dsMigrationDir(datasourceId);
            Path seedXml = dsDir.resolve("seed-changelog.xml");
            if (!Files.isRegularFile(seedXml)) {
                return false;
            }
            if (catalog.getConfig(datasourceId).readOnly()) {
                return false;
            }
            runLiquibaseUpdate(datasourceId, dsDir, "seed-changelog.xml");
            return true;
        }
    }

    private void runLiquibaseUpdate(String datasourceId, Path changelogDir) throws SQLException {
        runLiquibaseUpdate(datasourceId, changelogDir, "changelog.xml");
    }

    private void runLiquibaseUpdate(String datasourceId, Path changelogDir, String changelogFileName) throws SQLException {
        try (Connection conn = catalog.getConnection(datasourceId);
             QuietDirectoryResourceAccessor accessor = new QuietDirectoryResourceAccessor(changelogDir)) {
            boolean isSqlite = isSqlite(resolveProductName(datasourceId));
            boolean failed = false;
            Database database = null;
            Liquibase liquibase = null;
            try {
                JdbcConnection jdbcConn = new JdbcConnection(conn);
                database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(jdbcConn);
                liquibase = new Liquibase(changelogFileName, accessor, database);
                liquibase.update(new Contexts(), new LabelExpression());
            } catch (Exception e) {
                failed = true;
                try {
                    if (!conn.getAutoCommit()) {
                        conn.rollback();
                    }
                } catch (SQLException ignored) {
                }
                throw e;
            } finally {
                if (isSqlite) {
                    try (Statement st = conn.createStatement()) {
                        if (failed && conn.getAutoCommit()) {
                            try {
                                st.execute("ROLLBACK");
                            } catch (SQLException ignored) {
                            }
                        }
                        st.execute("PRAGMA foreign_keys = ON");
                    } catch (SQLException ignored) {
                    }
                }
                if (liquibase != null) {
                    try {
                        liquibase.close();
                    } catch (Exception ignored) {
                    }
                } else if (database != null) {
                    try {
                        database.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (SQLException e) {
            throw e;
        } catch (Exception e) {
            Throwable cause = e.getCause();
            if (cause instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            throw new SQLException("Liquibase execution error: " + e.getMessage(), e);
        }
    }

    private static final class QuietDirectoryResourceAccessor extends DirectoryResourceAccessor {
        QuietDirectoryResourceAccessor(Path directory) throws FileNotFoundException {
            super(directory);
        }

        @Override
        public void close() {
            try {
                super.close();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
            }
        }
    }

    String renderChangelogXmlForRecords(List<SchemaChangeRecord> records, String dialectKey) {
        String resolvedDialect = (dialectKey == null || dialectKey.isBlank()) ? "standard" : dialectKey;

        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<databaseChangeLog\n");
        sb.append("        xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\"\n");
        sb.append("        xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n");
        sb.append("        xsi:schemaLocation=\"http://www.liquibase.org/xml/ns/dbchangelog\n");
        sb.append("        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.27.xsd\"\n");
        sb.append("        logicalFilePath=\"changelog.xml\"\n");
        sb.append("        objectQuotingStrategy=\"QUOTE_ALL_OBJECTS\">\n\n");

        for (SchemaChangeRecord rec : records) {
            appendChangeSetXml(sb, rec, resolvedDialect);
        }

        sb.append("</databaseChangeLog>\n");
        return sb.toString();
    }

    private void appendChangeSetXml(
            StringBuilder sb,
            SchemaChangeRecord rec,
            String dialectKey) {
        boolean sqlite = "sqlite".equals(dialectKey);
        boolean postgres = "postgresql".equals(dialectKey);
        boolean h2 = "h2".equals(dialectKey);
        boolean disableSqliteFks = sqlite
                && "DROP_TABLE".equals(rec.operation())
                && Boolean.TRUE.equals(rec.details().get("disableSqliteForeignKeys"));
        boolean needsNoTx = (sqlite && rec.details().containsKey("sqliteRebuildSql")) || disableSqliteFks;
        sb.append("    <changeSet id=\"").append(escapeXml(rec.id()))
                .append("\" author=\"").append(escapeXml(rec.author())).append("\"");
        if (needsNoTx) {
            sb.append(" runInTransaction=\"false\"");
        }
        sb.append(">\n");
        if (rec.summary() != null && !rec.summary().isBlank()) {
            sb.append("        <comment>").append(escapeXml(rec.summary())).append("</comment>\n");
        }

        switch (rec.operation()) {
            case "CREATE_TABLE" -> {
                if (rec.details().containsKey("blueprint") && rec.details().get("blueprint") != null) {
                    DbmsDialect.TableBlueprint bp = convertMap(
                            rec.details().get("blueprint"), DbmsDialect.TableBlueprint.class);
                    DbmsDialect targetDialectEnum = dialectEnumForKey(dialectKey);
                    DbmsDialect srcDialectEnum = parseDialectEnum(rec.details().get("sourceDialect"), targetDialectEnum);
                    boolean includeInlineFks = Boolean.TRUE.equals(rec.details().get("includeInlineFks"));
                    String ddl = targetDialectEnum.buildCreateTableDdl(
                            bp, includeInlineFks, srcDialectEnum, typeService, null);
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">\n")
                            .append(escapeXml(ddl)).append("\n        </sql>\n");
                } else {
                    CreateTableRequest req = convertMap(rec.details().get("request"), CreateTableRequest.class);
                    if (sqlite) {
                        String ddl = buildCreateTableSql(req);
                        sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">\n")
                                .append(escapeXml(ddl)).append("\n        </sql>\n");
                    } else {
                        appendStandardCreateTable(sb, req, postgres, h2);
                    }
                }
            }
            case "ADD_COLUMN" -> {
                AddColumnRequest req = convertMap(rec.details().get("request"), AddColumnRequest.class);
                if (sqlite) {
                    String ddl = buildAddColumnSql(rec.tableName(), req);
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">\n")
                            .append(escapeXml(ddl)).append("\n        </sql>\n");
                } else {
                    appendStandardAddColumn(sb, rec.tableName(), req, postgres, h2);
                }
            }
            case "RENAME_TABLE" -> sb.append("        <renameTable oldTableName=\"")
                    .append(escapeXml(rec.tableName()))
                    .append("\" newTableName=\"")
                    .append(escapeXml(rec.targetTableName()))
                    .append("\"/>\n");
            case "DROP_TABLE" -> {
                if (disableSqliteFks) {
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">PRAGMA foreign_keys = OFF</sql>\n");
                    sb.append("        <dropTable tableName=\"")
                            .append(escapeXml(rec.tableName()))
                            .append("\" cascadeConstraints=\"false\"/>\n");
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">PRAGMA foreign_keys = ON</sql>\n");
                } else {
                    sb.append("        <dropTable tableName=\"")
                            .append(escapeXml(rec.tableName()))
                            .append("\" cascadeConstraints=\"false\"/>\n");
                }
            }
            case "RENAME_COLUMN" -> {
                if (sqlite) {
                    String ddl = "ALTER TABLE " + quoteId(rec.tableName())
                            + " RENAME COLUMN " + quoteId(rec.columnName()) + " TO " + quoteId(rec.targetColumnName());
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">")
                            .append(escapeXml(ddl)).append("</sql>\n");
                } else {
                    sb.append("        <renameColumn tableName=\"").append(escapeXml(rec.tableName()))
                            .append("\" oldColumnName=\"").append(escapeXml(rec.columnName()))
                            .append("\" newColumnName=\"").append(escapeXml(rec.targetColumnName()))
                            .append("\"/>\n");
                }
            }
            case "DROP_COLUMN" -> {
                Object rebuildSqlObj = rec.details().get("sqliteRebuildSql");
                if (sqlite && rebuildSqlObj instanceof String rebuildSql && !rebuildSql.isBlank()) {
                    sb.append("        <sql splitStatements=\"true\" stripComments=\"false\">\n")
                            .append(escapeXml(rebuildSql)).append("\n        </sql>\n");
                } else if (sqlite) {
                    String ddl = "ALTER TABLE " + quoteId(rec.tableName())
                            + " DROP COLUMN " + quoteId(rec.columnName());
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">")
                            .append(escapeXml(ddl)).append("</sql>\n");
                } else {
                    sb.append("        <dropColumn tableName=\"").append(escapeXml(rec.tableName()))
                            .append("\" columnName=\"").append(escapeXml(rec.columnName()))
                            .append("\"/>\n");
                }
            }
            case "ADD_FOREIGN_KEY" -> {
                ForeignKeySpec fk = convertMap(rec.details().get("foreignKey"), ForeignKeySpec.class);
                Object rebuildSqlObj = rec.details().get("sqliteRebuildSql");
                if (sqlite && rebuildSqlObj instanceof String rebuildSql && !rebuildSql.isBlank()) {
                    sb.append("        <sql splitStatements=\"true\" stripComments=\"false\">\n")
                            .append(escapeXml(rebuildSql)).append("\n        </sql>\n");
                } else {
                    appendStandardAddForeignKey(sb, rec.tableName(), fk);
                }
            }
            case "DROP_FOREIGN_KEY" -> {
                Object rebuildSqlObj = rec.details().get("sqliteRebuildSql");
                if (sqlite && rebuildSqlObj instanceof String rebuildSql && !rebuildSql.isBlank()) {
                    sb.append("        <sql splitStatements=\"true\" stripComments=\"false\">\n")
                            .append(escapeXml(rebuildSql)).append("\n        </sql>\n");
                } else {
                    sb.append("        <dropForeignKeyConstraint baseTableName=\"")
                            .append(escapeXml(rec.tableName()))
                            .append("\" constraintName=\"")
                            .append(escapeXml(rec.foreignKeyName()))
                            .append("\"/>\n");
                }
            }
            case "CREATE_INDEX" -> {
                DbmsDialect.IndexBlueprint idx = convertMap(rec.details().get("index"), DbmsDialect.IndexBlueprint.class);
                sb.append("        <createIndex indexName=\"").append(escapeXml(idx.targetName()))
                        .append("\" tableName=\"").append(escapeXml(rec.tableName()))
                        .append("\" unique=\"").append(idx.unique()).append("\">\n");
                for (String col : idx.columns()) {
                    sb.append("            <column name=\"").append(escapeXml(col)).append("\"/>\n");
                }
                sb.append("        </createIndex>\n");
            }
            case "DROP_INDEX" -> {
                String indexName = rec.columnName();
                if ((indexName == null || indexName.isBlank()) && rec.details().containsKey("index")) {
                    DbmsDialect.IndexBlueprint idx = convertMap(rec.details().get("index"), DbmsDialect.IndexBlueprint.class);
                    indexName = idx.targetName();
                }
                sb.append("        <dropIndex indexName=\"").append(escapeXml(indexName))
                        .append("\" tableName=\"").append(escapeXml(rec.tableName()))
                        .append("\"/>\n");
            }
            case "CREATE_VIEW", "REPLACE_VIEW" -> {
                boolean replace = "REPLACE_VIEW".equals(rec.operation())
                        || Boolean.TRUE.equals(rec.details().get("replaceIfExists"));
                String selectSql = stripTrailingSemicolons(String.valueOf(rec.details().getOrDefault("selectSql", "")));
                if (sqlite) {
                    if (replace) {
                        sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">")
                                .append(escapeXml("DROP VIEW IF EXISTS " + quoteId(rec.tableName())))
                                .append("</sql>\n");
                    }
                    String createDdl = "CREATE VIEW " + quoteId(rec.tableName()) + " AS\n" + selectSql;
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">\n")
                            .append(escapeXml(createDdl)).append("\n        </sql>\n");
                } else {
                    sb.append("        <createView viewName=\"").append(escapeXml(rec.tableName()))
                            .append("\" replaceIfExists=\"").append(replace).append("\">\n")
                            .append(escapeXml(selectSql)).append("\n        </createView>\n");
                }
            }
            case "DROP_VIEW" -> {
                if (sqlite) {
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">")
                            .append(escapeXml("DROP VIEW IF EXISTS " + quoteId(rec.tableName())))
                            .append("</sql>\n");
                } else {
                    sb.append("        <dropView viewName=\"").append(escapeXml(rec.tableName())).append("\"/>\n");
                }
            }
            case "CREATE_PROCEDURE", "REPLACE_PROCEDURE" -> {
                boolean replace = "REPLACE_PROCEDURE".equals(rec.operation())
                        || Boolean.TRUE.equals(rec.details().get("replaceIfExists"));
                String routineType = normalizeRoutineType(
                        rec.targetTableName() != null
                                ? rec.targetTableName()
                                : String.valueOf(rec.details().getOrDefault("routineType", "PROCEDURE")));
                String defSql = stripTrailingSemicolons(String.valueOf(rec.details().getOrDefault("definitionSql", "")));
                String upperDef = defSql.toUpperCase(Locale.ROOT);
                DbmsDialect dialectEnum = dialectEnumForKey(dialectKey);
                if (h2) {
                    if (replace) {
                        sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">")
                                .append(escapeXml("DROP ALIAS IF EXISTS " + quoteId(rec.tableName())))
                                .append("</sql>\n");
                    }
                } else if (replace && !upperDef.contains("OR REPLACE") && !upperDef.contains("OR ALTER")
                        && ("mysql".equals(dialectKey) || "mariadb".equals(dialectKey)
                                || "sqlserver".equals(dialectKey) || "sybase".equals(dialectKey))) {
                    sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">")
                            .append(escapeXml("DROP " + routineType + " IF EXISTS " + dialectEnum.quoteIdentifier(rec.tableName())))
                            .append("</sql>\n");
                }
                sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">\n")
                        .append(escapeXml(defSql)).append("\n        </sql>\n");
            }
            case "DROP_PROCEDURE" -> {
                String routineType = normalizeRoutineType(
                        rec.targetTableName() != null
                                ? rec.targetTableName()
                                : String.valueOf(rec.details().getOrDefault("routineType", "PROCEDURE")));
                DbmsDialect dialectEnum = dialectEnumForKey(dialectKey);
                String dropSql;
                if (h2) {
                    dropSql = "DROP ALIAS IF EXISTS " + quoteId(rec.tableName());
                } else if ("oracle".equals(dialectKey)) {
                    dropSql = "DROP " + routineType + " " + dialectEnum.quoteIdentifier(rec.tableName());
                } else {
                    dropSql = "DROP " + routineType + " IF EXISTS " + dialectEnum.quoteIdentifier(rec.tableName());
                }
                sb.append("        <sql splitStatements=\"false\" stripComments=\"false\">")
                        .append(escapeXml(dropSql)).append("</sql>\n");
            }
            default -> throw new IllegalStateException("Unknown migration operation: " + rec.operation());
        }
        sb.append("    </changeSet>\n\n");
    }

    private void appendStandardCreateTable(
            StringBuilder sb,
            CreateTableRequest req,
            boolean postgres,
            boolean h2) {
        List<String> pkCols = req.columns().stream()
                .filter(CreateTableRequest.ColumnSpec::primaryKey)
                .map(CreateTableRequest.ColumnSpec::name)
                .toList();
        boolean singleAutoIncPk = pkCols.size() == 1 && req.columns().stream()
                .anyMatch(c -> c.primaryKey() && c.autoIncrement() && c.datasheetType() == DatasheetType.INTEGER);

        sb.append("        <createTable tableName=\"").append(escapeXml(req.tableName())).append("\">\n");
        for (CreateTableRequest.ColumnSpec col : req.columns()) {
            String sqlType = typeService != null
                    ? typeService.resolveSqlColumnType(col.customType(), col.datasheetType(), false, postgres, h2)
                    : mapSqlType(col.datasheetType(), false, postgres, h2);
            sb.append("            <column name=\"").append(escapeXml(col.name()))
                    .append("\" type=\"").append(escapeXml(sqlType)).append("\"");
            if (singleAutoIncPk && col.primaryKey() && col.autoIncrement()) {
                sb.append(" autoIncrement=\"true\"");
            }
            if (col.defaultValue() != null && !col.defaultValue().isBlank() && !col.autoIncrement()) {
                appendColumnDefaultAttribute(sb, col.datasheetType(), col.defaultValue().trim());
            }
            boolean needsConstraints = col.primaryKey() || !Boolean.TRUE.equals(col.nullable());
            if (!needsConstraints) {
                sb.append("/>\n");
            } else {
                sb.append(">\n                <constraints");
                if (col.primaryKey()) {
                    sb.append(" primaryKey=\"true\" primaryKeyName=\"pk_")
                            .append(escapeXml(req.tableName())).append("\"");
                }
                if (!Boolean.TRUE.equals(col.nullable())) {
                    sb.append(" nullable=\"false\"");
                }
                sb.append("/>\n            </column>\n");
            }
        }
        sb.append("        </createTable>\n");

        if (req.foreignKeys() != null) {
            for (ForeignKeySpec fk : req.foreignKeys()) {
                appendStandardAddForeignKey(sb, req.tableName(), fk);
            }
        }
    }

    private void appendStandardAddColumn(
            StringBuilder sb,
            String tableName,
            AddColumnRequest req,
            boolean postgres,
            boolean h2) {
        String sqlType = typeService != null
                ? typeService.resolveSqlColumnType(req.customType(), req.datasheetType(), false, postgres, h2)
                : mapSqlType(req.datasheetType(), false, postgres, h2);
        sb.append("        <addColumn tableName=\"").append(escapeXml(tableName)).append("\">\n");
        sb.append("            <column name=\"").append(escapeXml(req.name()))
                .append("\" type=\"").append(escapeXml(sqlType)).append("\"");
        if (req.defaultValue() != null && !req.defaultValue().isBlank()) {
            appendColumnDefaultAttribute(sb, req.datasheetType(), req.defaultValue().trim());
        }
        if (!Boolean.TRUE.equals(req.nullable())) {
            sb.append(">\n                <constraints nullable=\"false\"/>\n            </column>\n");
        } else {
            sb.append("/>\n");
        }
        sb.append("        </addColumn>\n");

        if (req.foreignKey() != null) {
            appendStandardAddForeignKey(sb, tableName, req.foreignKey());
        }
    }

    private static void appendStandardAddForeignKey(StringBuilder sb, String tableName, ForeignKeySpec fk) {
        String fkName = fk.resolvedName(tableName);
        sb.append("        <addForeignKeyConstraint")
                .append(" baseTableName=\"").append(escapeXml(tableName)).append("\"")
                .append(" baseColumnNames=\"").append(escapeXml(String.join(",", fk.columns()))).append("\"")
                .append(" constraintName=\"").append(escapeXml(fkName)).append("\"")
                .append(" referencedTableName=\"").append(escapeXml(fk.referencedTable())).append("\"")
                .append(" referencedColumnNames=\"").append(escapeXml(String.join(",", fk.referencedColumns()))).append("\"");
        if (fk.onDelete() != null && !fk.onDelete().isBlank()) {
            sb.append(" onDelete=\"").append(escapeXml(fk.onDelete())).append("\"");
        }
        if (fk.onUpdate() != null && !fk.onUpdate().isBlank()) {
            sb.append(" onUpdate=\"").append(escapeXml(fk.onUpdate())).append("\"");
        }
        sb.append("/>\n");
    }

    private static void appendColumnDefaultAttribute(StringBuilder sb, DatasheetType type, String raw) {
        if (type == DatasheetType.INTEGER || type == DatasheetType.DECIMAL) {
            sb.append(" defaultValueNumeric=\"").append(escapeXml(raw)).append("\"");
        } else if (type == DatasheetType.BOOLEAN) {
            boolean b = "true".equalsIgnoreCase(raw) || "1".equals(raw);
            sb.append(" defaultValueBoolean=\"").append(b).append("\"");
        } else if (type == DatasheetType.UUID) {
            UUID parsed = DatasheetTypeService.parseUuidOrNull(raw);
            if (parsed == null) {
                throw new IllegalArgumentException("Invalid UUID default value: " + raw);
            }
            sb.append(" defaultValue=\"").append(escapeXml(parsed.toString())).append("\"");
        } else {
            sb.append(" defaultValue=\"").append(escapeXml(raw)).append("\"");
        }
    }

    // ==================== SQL & SQLite Table-Rebuild Builders ====================

    String buildCreateTableSql(CreateTableRequest request) {
        List<String> pkCols = request.columns().stream()
                .filter(CreateTableRequest.ColumnSpec::primaryKey)
                .map(CreateTableRequest.ColumnSpec::name)
                .toList();

        List<String> defs = new ArrayList<>();
        boolean inlinePkUsed = false;
        for (CreateTableRequest.ColumnSpec col : request.columns()) {
            StringBuilder def = new StringBuilder(quoteId(col.name().trim())).append(' ');
            if (col.primaryKey() && col.autoIncrement() && pkCols.size() == 1 && col.datasheetType() == DatasheetType.INTEGER) {
                def.append("INTEGER PRIMARY KEY AUTOINCREMENT");
                inlinePkUsed = true;
            } else {
                String sqlType = typeService != null
                        ? typeService.resolveSqlColumnType(col.customType(), col.datasheetType(), true, false, false)
                        : mapSqlType(col.datasheetType(), true, false, false);
                def.append(sqlType);
                if (!Boolean.TRUE.equals(col.nullable())) {
                    def.append(" NOT NULL");
                }
                if (col.defaultValue() != null && !col.defaultValue().isBlank()) {
                    def.append(" DEFAULT ").append(formatDefaultLiteral(col.datasheetType(), col.defaultValue().trim()));
                }
            }
            defs.add(def.toString());
        }

        if (!inlinePkUsed && !pkCols.isEmpty()) {
            String pkList = String.join(", ", pkCols.stream().map(c -> quoteId(c.trim())).toList());
            defs.add("PRIMARY KEY (" + pkList + ")");
        }

        if (request.foreignKeys() != null) {
            for (ForeignKeySpec fk : request.foreignKeys()) {
                defs.add(buildTableForeignKeyClause(request.tableName(), fk));
            }
        }

        return "CREATE TABLE " + quoteId(request.tableName()) + " (\n    "
                + String.join(",\n    ", defs) + "\n)";
    }

    private static String buildTableForeignKeyClause(String tableName, ForeignKeySpec fk) {
        String fkCols = String.join(", ", fk.columns().stream().map(LiquibaseMigrationService::quoteId).toList());
        String refCols = String.join(", ", fk.referencedColumns().stream().map(LiquibaseMigrationService::quoteId).toList());
        StringBuilder sb = new StringBuilder();
        String name = fk.resolvedName(tableName);
        if (name != null && !name.isBlank()) {
            sb.append("CONSTRAINT ").append(quoteId(name)).append(' ');
        }
        sb.append("FOREIGN KEY (").append(fkCols).append(") REFERENCES ")
                .append(quoteId(fk.referencedTable())).append(" (").append(refCols).append(')');
        if (fk.onDelete() != null && !fk.onDelete().isBlank()) {
            sb.append(" ON DELETE ").append(fk.onDelete());
        }
        if (fk.onUpdate() != null && !fk.onUpdate().isBlank()) {
            sb.append(" ON UPDATE ").append(fk.onUpdate());
        }
        return sb.toString();
    }

    private String buildAddColumnSql(String tableName, AddColumnRequest req) {
        String sqlType = typeService != null
                ? typeService.resolveSqlColumnType(req.customType(), req.datasheetType(), true, false, false)
                : mapSqlType(req.datasheetType(), true, false, false);
        StringBuilder ddl = new StringBuilder("ALTER TABLE ")
                .append(quoteId(tableName))
                .append(" ADD COLUMN ")
                .append(quoteId(req.name()))
                .append(' ')
                .append(sqlType);
        if (!Boolean.TRUE.equals(req.nullable())) {
            ddl.append(" NOT NULL");
        }
        if (req.defaultValue() != null && !req.defaultValue().isBlank()) {
            ddl.append(" DEFAULT ").append(formatDefaultLiteral(req.datasheetType(), req.defaultValue().trim()));
        }
        if (req.foreignKey() != null) {
            ForeignKeySpec fk = req.foreignKey();
            ddl.append(" REFERENCES ").append(quoteId(fk.referencedTable()))
                    .append(" (").append(quoteId(fk.referencedColumns().getFirst())).append(')');
            if (fk.onDelete() != null && !fk.onDelete().isBlank()) {
                ddl.append(" ON DELETE ").append(fk.onDelete());
            }
            if (fk.onUpdate() != null && !fk.onUpdate().isBlank()) {
                ddl.append(" ON UPDATE ").append(fk.onUpdate());
            }
        }
        return ddl.toString();
    }

    private String buildSqliteRebuildSql(
            String datasourceId,
            TableMetadata schema,
            String dropColumnName,
            ForeignKeySpec addFk,
            String dropFkName) throws SQLException {
        String tableName = schema.tableName();
        String tempName = "__ds_rebuild_" + sanitizeSlug(tableName) + "_" + System.currentTimeMillis();

        boolean autoIncrementSinglePk = false;
        List<String> indexDdls = new ArrayList<>();
        try (Connection conn = catalog.getConnection(datasourceId)) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT sql FROM sqlite_master WHERE type='table' AND lower(name)=lower(?)")) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        String rawSql = rs.getString(1);
                        if (rawSql != null && rawSql.toUpperCase(Locale.ROOT).contains("AUTOINCREMENT")) {
                            autoIncrementSinglePk = true;
                        }
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT name, sql FROM sqlite_master WHERE type='index' AND lower(tbl_name)=lower(?) AND sql IS NOT NULL")) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String idxSql = rs.getString("sql");
                        if (idxSql != null && !idxSql.isBlank()) {
                            if (dropColumnName == null || !indexReferencesColumn(idxSql, dropColumnName)) {
                                indexDdls.add(idxSql.endsWith(";") ? idxSql : idxSql + ";");
                            }
                        }
                    }
                }
            }
        }

        List<CreateTableRequest.ColumnSpec> keptCols = new ArrayList<>();
        List<String> keptColNames = new ArrayList<>();
        for (ColumnMetadata col : schema.columns()) {
            if (col.name().equalsIgnoreCase(dropColumnName)) {
                continue;
            }
            keptColNames.add(col.name());
            boolean isAutoInc = autoIncrementSinglePk
                    && schema.primaryKeyColumns().size() == 1
                    && col.primaryKey()
                    && col.datasheetType() == DatasheetType.INTEGER;
            String cleanDefault = cleanSqliteDefault(col.defaultValue());
            keptCols.add(new CreateTableRequest.ColumnSpec(
                    col.name(), col.datasheetType(), col.primaryKey(), isAutoInc,
                    col.nullable(), cleanDefault, null));
        }

        List<ForeignKeySpec> rebuiltFks = new ArrayList<>();
        for (ForeignKeyMetadata existingFk : schema.foreignKeys()) {
            if (existingFk.name() != null && existingFk.name().equalsIgnoreCase(dropFkName)) {
                continue;
            }
            if (existingFk.includesColumn(dropColumnName)) {
                continue;
            }
            rebuiltFks.add(new ForeignKeySpec(
                    existingFk.name(), existingFk.columns(), existingFk.referencedTable(),
                    existingFk.referencedColumns(), existingFk.onDelete(), existingFk.onUpdate()));
        }
        if (addFk != null) {
            rebuiltFks.add(addFk);
        }

        CreateTableRequest tempReq = new CreateTableRequest(tempName, keptCols, rebuiltFks);
        String createTemp = buildCreateTableSql(tempReq);
        String colList = String.join(", ", keptColNames.stream().map(LiquibaseMigrationService::quoteId).toList());

        StringBuilder sql = new StringBuilder();
        sql.append("PRAGMA foreign_keys = OFF;\n");
        sql.append("SAVEPOINT ds_rebuild;\n");
        sql.append(createTemp).append(";\n");
        sql.append("INSERT INTO ").append(quoteId(tempName)).append(" (").append(colList)
                .append(") SELECT ").append(colList).append(" FROM ").append(quoteId(tableName)).append(";\n");
        sql.append("DROP TABLE ").append(quoteId(tableName)).append(";\n");
        sql.append("ALTER TABLE ").append(quoteId(tempName)).append(" RENAME TO ").append(quoteId(tableName)).append(";\n");
        for (String idxSql : indexDdls) {
            sql.append(idxSql).append("\n");
        }
        sql.append("RELEASE SAVEPOINT ds_rebuild;\n");
        sql.append("PRAGMA foreign_keys = ON;");
        return sql.toString();
    }

    private static String cleanSqliteDefault(String rawDefault) {
        if (rawDefault == null) {
            return null;
        }
        String trimmed = rawDefault.trim();
        if (trimmed.isEmpty() || "NULL".equalsIgnoreCase(trimmed)) {
            return null;
        }
        if (trimmed.length() >= 2 && trimmed.startsWith("'") && trimmed.endsWith("'")) {
            return trimmed.substring(1, trimmed.length() - 1).replace("''", "'");
        }
        return trimmed;
    }

    private static boolean indexReferencesColumn(String idxSql, String columnName) {
        if (idxSql == null || columnName == null || columnName.isBlank()) {
            return false;
        }
        int open = idxSql.indexOf('(');
        int close = idxSql.lastIndexOf(')');
        if (open < 0 || close <= open) {
            return false;
        }
        String colsPart = idxSql.substring(open + 1, close);
        Pattern colPat = Pattern.compile(
                "(?i)(?<![A-Za-z0-9_$])\"?" + Pattern.quote(columnName) + "\"?(?![A-Za-z0-9_$])");
        return colPat.matcher(colsPart).find();
    }

    private boolean hasColumnIndexOnSqlite(String datasourceId, String tableName, String colName) {
        try (Connection conn = catalog.getConnection(datasourceId);
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT sql FROM sqlite_master WHERE type='index' AND lower(tbl_name)=lower(?) AND sql IS NOT NULL")) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (indexReferencesColumn(rs.getString(1), colName)) {
                        return true;
                    }
                }
            }
        } catch (SQLException ignored) {
        }
        return false;
    }

    // ==================== Pre-Drop Data Archival & Restore ====================

    private Map<String, Object> captureColumnArchive(
            String datasourceId,
            TableMetadata schema,
            ColumnMetadata col) throws SQLException {
        List<String> pkCols = schema.primaryKeyColumns();
        List<String> selectCols = new ArrayList<>(pkCols);
        selectCols.add(col.name());
        String sql = "SELECT " + String.join(", ", selectCols.stream().map(LiquibaseMigrationService::quoteId).toList())
                + " FROM " + quoteId(schema.tableName());

        List<Map<String, Object>> archivedRows = new ArrayList<>();
        try (Connection conn = catalog.getConnection(datasourceId);
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            long rowIdx = 0;
            while (rs.next()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                if (!pkCols.isEmpty()) {
                    Map<String, Object> pkMap = new LinkedHashMap<>();
                    for (String pk : pkCols) {
                        pkMap.put(pk, rs.getObject(pk));
                    }
                    entry.put("pk", pkMap);
                } else {
                    entry.put("rowIndex", rowIdx);
                }
                entry.put("value", rs.getObject(col.name()));
                archivedRows.add(entry);
                rowIdx++;
            }
        }

        Map<String, Object> archive = new LinkedHashMap<>();
        archive.put("type", "DROP_COLUMN");
        archive.put("tableName", schema.tableName());
        archive.put("column", col);
        archive.put("primaryKeyColumns", pkCols);
        archive.put("foreignKeys", schema.findForeignKeysForColumn(col.name()));
        archive.put("rows", archivedRows);
        return archive;
    }

    private Map<String, Object> captureTableArchive(String datasourceId, TableMetadata schema) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        String sql = "SELECT * FROM " + quoteId(schema.tableName());
        try (Connection conn = catalog.getConnection(datasourceId);
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (ColumnMetadata col : schema.columns()) {
                    row.put(col.name(), rs.getObject(col.name()));
                }
                rows.add(row);
            }
        }

        TableMetadata effectiveSchema = typeService != null ? typeService.enrichSchema(schema) : schema;
        Map<String, Object> archive = new LinkedHashMap<>();
        archive.put("type", "DROP_TABLE");
        archive.put("tableSchema", effectiveSchema);
        archive.put("rows", rows);
        return archive;
    }

    private int restoreColumnArchiveData(
            String datasourceId,
            TableMetadata schema,
            ColumnMetadata archivedCol,
            Map<String, Object> archive) throws SQLException {
        Object rowsObj = archive.get("rows");
        if (!(rowsObj instanceof List<?> rawList) || rawList.isEmpty()) {
            return 0;
        }
        List<String> pkCols = convertList(archive.get("primaryKeyColumns"), String.class);
        if (pkCols.isEmpty()) {
            pkCols = schema.primaryKeyColumns();
        }
        if (pkCols.isEmpty()) {
            return 0;
        }

        String whereClause = String.join(" AND ",
                pkCols.stream().map(pk -> quoteId(pk) + " = ?").toList());
        String updateSql = "UPDATE " + quoteId(schema.tableName())
                + " SET " + quoteId(archivedCol.name()) + " = ? WHERE " + whereClause;

        int restored = 0;
        try (Connection conn = catalog.getConnection(datasourceId)) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
                int batchCount = 0;
                for (Object item : rawList) {
                    if (!(item instanceof Map<?, ?> entry)) {
                        continue;
                    }
                    Object val = entry.get("value");
                    Object pkObj = entry.get("pk");
                    if (!(pkObj instanceof Map<?, ?> pkMap)) {
                        continue;
                    }
                    ps.setObject(1, coerceArchiveValue(archivedCol, val));
                    int paramIdx = 2;
                    for (String pk : pkCols) {
                        ColumnMetadata pkMeta = schema.findColumn(pk).orElse(null);
                        ps.setObject(paramIdx++, coerceArchiveValue(pkMeta, pkMap.get(pk)));
                    }
                    ps.addBatch();
                    batchCount++;
                    if (batchCount % 500 == 0) {
                        for (int n : ps.executeBatch()) {
                            restored += Math.max(0, n);
                        }
                    }
                }
                if (batchCount % 500 != 0) {
                    for (int n : ps.executeBatch()) {
                        restored += Math.max(0, n);
                    }
                }
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                }
            }
        }
        return restored;
    }

    private int restoreTableArchiveRows(
            String datasourceId,
            TableMetadata archivedSchema,
            Map<String, Object> archive) throws SQLException {
        Object rowsObj = archive.get("rows");
        if (!(rowsObj instanceof List<?> rawList) || rawList.isEmpty()) {
            return 0;
        }
        List<ColumnMetadata> cols = archivedSchema.columns();
        List<String> colNames = cols.stream().map(ColumnMetadata::name).toList();
        if (colNames.isEmpty()) {
            return 0;
        }
        String quotedCols = String.join(", ", colNames.stream().map(LiquibaseMigrationService::quoteId).toList());
        String placeholders = String.join(", ", colNames.stream().map(_ -> "?").toList());
        String insertSql = "INSERT INTO " + quoteId(archivedSchema.tableName())
                + " (" + quotedCols + ") VALUES (" + placeholders + ")";

        int restored = 0;
        try (Connection conn = catalog.getConnection(datasourceId)) {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                int batchCount = 0;
                for (Object item : rawList) {
                    if (!(item instanceof Map<?, ?> rowMap)) {
                        continue;
                    }
                    for (int i = 0; i < cols.size(); i++) {
                        ColumnMetadata col = cols.get(i);
                        ps.setObject(i + 1, coerceArchiveValue(col, rowMap.get(col.name())));
                    }
                    ps.addBatch();
                    batchCount++;
                    if (batchCount % 500 == 0) {
                        for (int n : ps.executeBatch()) {
                            restored += Math.max(0, n);
                        }
                    }
                }
                if (batchCount % 500 != 0) {
                    for (int n : ps.executeBatch()) {
                        restored += Math.max(0, n);
                    }
                }
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                }
            }
        }
        return restored;
    }

    // ==================== Validation, Dialect & File Helpers ====================

    private ForeignKeySpec validateForeignKeyForNewTable(
            String datasourceId,
            String tableName,
            List<CreateTableRequest.ColumnSpec> cols,
            ForeignKeySpec spec) throws SQLException {
        if (spec == null || spec.referencedTable() == null || spec.referencedTable().isBlank()) {
            throw new IllegalArgumentException("Foreign key must specify referencedTable");
        }
        if (spec.columns().isEmpty()) {
            throw new IllegalArgumentException("Foreign key must specify at least one local column");
        }
        Map<String, String> colLookup = new LinkedHashMap<>();
        for (CreateTableRequest.ColumnSpec col : cols) {
            colLookup.put(col.name().toLowerCase(Locale.ROOT), col.name());
        }
        List<String> localCols = new ArrayList<>();
        for (String c : spec.columns()) {
            String matched = colLookup.get(c.toLowerCase(Locale.ROOT));
            if (matched == null) {
                throw new IllegalArgumentException("Foreign key column '" + c + "' does not exist in table '" + tableName + "'");
            }
            localCols.add(matched);
        }

        if (spec.referencedTable().equalsIgnoreCase(tableName)) {
            List<String> pkCols = cols.stream()
                    .filter(CreateTableRequest.ColumnSpec::primaryKey)
                    .map(CreateTableRequest.ColumnSpec::name)
                    .toList();
            List<String> refCols;
            if (spec.referencedColumns().isEmpty()) {
                if (pkCols.size() != localCols.size()) {
                    throw new IllegalArgumentException(
                            "referencedColumns required for composite/mismatched PK on table '" + tableName + "'");
                }
                refCols = pkCols;
            } else {
                if (spec.referencedColumns().size() != localCols.size()) {
                    throw new IllegalArgumentException(
                            "Foreign key local column count (" + localCols.size()
                                    + ") must match referencedColumns count (" + spec.referencedColumns().size() + ")");
                }
                refCols = new ArrayList<>();
                for (String rc : spec.referencedColumns()) {
                    String matchedRef = colLookup.get(rc.toLowerCase(Locale.ROOT));
                    if (matchedRef == null) {
                        throw new IllegalArgumentException("Unknown referenced column: " + rc);
                    }
                    refCols.add(matchedRef);
                }
            }
            return new ForeignKeySpec(spec.name(), localCols, tableName, refCols, spec.onDelete(), spec.onUpdate());
        }

        TableMetadata refSchema = introspector.inspectTable(datasourceId, spec.referencedTable());
        List<String> refCols;
        if (spec.referencedColumns().isEmpty()) {
            if (refSchema.primaryKeyColumns().size() != localCols.size()) {
                throw new IllegalArgumentException(
                        "referencedColumns required for composite/mismatched PK on table '" + refSchema.tableName() + "'");
            }
            refCols = List.copyOf(refSchema.primaryKeyColumns());
        } else {
            if (spec.referencedColumns().size() != localCols.size()) {
                throw new IllegalArgumentException(
                        "Foreign key local column count (" + localCols.size()
                                + ") must match referencedColumns count (" + spec.referencedColumns().size() + ")");
            }
            refCols = new ArrayList<>();
            for (String rc : spec.referencedColumns()) {
                ColumnMetadata col = refSchema.findColumn(rc)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown referenced column: " + rc));
                refCols.add(col.name());
            }
        }
        return new ForeignKeySpec(spec.name(), localCols, refSchema.tableName(), refCols, spec.onDelete(), spec.onUpdate());
    }

    private void deleteChangelogEntries(String datasourceId, Set<String> changeSetIds) {
        if (changeSetIds.isEmpty()) {
            return;
        }
        try (Connection conn = catalog.getConnection(datasourceId)) {
            for (String id : changeSetIds) {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM DATABASECHANGELOG WHERE ID = ?")) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                } catch (SQLException ignored) {
                    try (PreparedStatement ps2 = conn.prepareStatement("DELETE FROM \"DATABASECHANGELOG\" WHERE \"ID\" = ?")) {
                        ps2.setString(1, id);
                        ps2.executeUpdate();
                    } catch (SQLException ignored2) {
                    }
                }
            }
        } catch (SQLException ignored) {
        }
    }

    private List<Map<String, Object>> readAppliedChangelogRows(String datasourceId) {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = catalog.getConnection(datasourceId);
             Statement st = conn.createStatement()) {
            ResultSet rawRs;
            try {
                rawRs = st.executeQuery("SELECT ID, AUTHOR, FILENAME, DATEEXECUTED, ORDEREXECUTED, DESCRIPTION FROM DATABASECHANGELOG ORDER BY ORDEREXECUTED ASC");
            } catch (SQLException e) {
                rawRs = st.executeQuery("SELECT \"ID\", \"AUTHOR\", \"FILENAME\", \"DATEEXECUTED\", \"ORDEREXECUTED\", \"DESCRIPTION\" FROM \"DATABASECHANGELOG\" ORDER BY \"ORDEREXECUTED\" ASC");
            }
            try (ResultSet rs = rawRs) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString(1));
                    m.put("author", rs.getString(2));
                    m.put("filename", rs.getString(3));
                    m.put("dateExecuted", String.valueOf(rs.getObject(4)));
                    m.put("orderExecuted", rs.getObject(5));
                    m.put("description", rs.getString(6));
                    rows.add(m);
                }
            }
        } catch (SQLException ignored) {
            // DATABASECHANGELOG may not exist yet if no migrations have been executed on this datasource
        }
        return rows;
    }

    private void requireWritable(String datasourceId) {
        if (catalog.getConfig(datasourceId).readOnly()) {
            throw new SecurityException("Datasource '" + datasourceId + "' is read-only");
        }
    }

    private String resolveProductName(String datasourceId) throws SQLException {
        String product = catalog.getDatabaseProduct(datasourceId);
        return product == null ? "" : product.toLowerCase(Locale.ROOT);
    }

    private static boolean isSqlite(String lowerProduct) {
        return lowerProduct != null && lowerProduct.contains("sqlite");
    }

    private static String resolveDialectKey(String lowerProduct) {
        if (lowerProduct == null) {
            return "standard";
        }
        if (lowerProduct.contains("sqlite")) return "sqlite";
        if (lowerProduct.contains("postgresql") || lowerProduct.contains("postgres")) return "postgresql";
        if (lowerProduct.contains("mariadb")) return "mariadb";
        if (lowerProduct.contains("mysql")) return "mysql";
        if (lowerProduct.contains("h2")) return "h2";
        if (lowerProduct.contains("sql server") || lowerProduct.contains("microsoft") || lowerProduct.contains("mssql")) return "sqlserver";
        if (lowerProduct.contains("oracle")) return "oracle";
        if (lowerProduct.contains("adaptive server") || lowerProduct.contains("sybase")) return "sybase";
        return "standard";
    }

    private static String normalizeDialectKey(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("sqlite")) return "sqlite";
        if (lower.contains("postgres")) return "postgresql";
        if (lower.contains("mariadb")) return "mariadb";
        if (lower.contains("mysql")) return "mysql";
        if (lower.equals("h2")) return "h2";
        if (lower.contains("sqlserver") || lower.contains("sql server") || lower.contains("mssql")) return "sqlserver";
        if (lower.contains("oracle")) return "oracle";
        if (lower.contains("sybase")) return "sybase";
        return "standard";
    }

    private static DbmsDialect dialectEnumForKey(String dialectKey) {
        return switch (dialectKey == null ? "standard" : dialectKey) {
            case "sqlite" -> DbmsDialect.SQLITE;
            case "postgresql" -> DbmsDialect.POSTGRESQL;
            case "mariadb" -> DbmsDialect.MARIADB;
            case "mysql" -> DbmsDialect.MYSQL;
            case "h2" -> DbmsDialect.H2;
            case "sqlserver" -> DbmsDialect.SQLSERVER;
            case "oracle" -> DbmsDialect.ORACLE;
            case "sybase" -> DbmsDialect.SYBASE;
            default -> DbmsDialect.STANDARD;
        };
    }

    private static DbmsDialect parseDialectEnum(Object raw, DbmsDialect fallback) {
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return DbmsDialect.valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return dialectEnumForKey(normalizeDialectKey(s));
            }
        }
        return fallback;
    }

    private static String normalizeRoutineType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "PROCEDURE";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return "FUNCTION".equals(upper) ? "FUNCTION" : "PROCEDURE";
    }

    private static String stripTrailingSemicolons(String sql) {
        if (sql == null) {
            return "";
        }
        String trimmed = sql.trim();
        while (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    private static boolean hasFkNamed(TableMetadata schema, String fkName) {
        return schema.foreignKeys().stream()
                .anyMatch(fk -> fk.name() != null && fk.name().equalsIgnoreCase(fkName));
    }

    private static List<SchemaChangeRecord> activeNonPruned(List<SchemaChangeRecord> history) {
        return history.stream().filter(r -> !r.pruned()).toList();
    }

    public void renameDatasourceMigrations(String oldDatasourceId, String newDatasourceId) {
        if (migrationsRoot == null || oldDatasourceId == null || newDatasourceId == null) {
            return;
        }
        String oldSlug = sanitizeSlug(oldDatasourceId);
        String newSlug = sanitizeSlug(newDatasourceId);
        if (oldSlug.equals(newSlug)) {
            return;
        }
        String first = oldSlug.compareTo(newSlug) < 0 ? oldSlug : newSlug;
        String second = oldSlug.compareTo(newSlug) < 0 ? newSlug : oldSlug;
        synchronized (lockFor(first)) {
            synchronized (lockFor(second)) {
                Path oldDir = migrationsRoot.resolve(oldSlug).normalize();
                Path newDir = migrationsRoot.resolve(newSlug).normalize();
                Path rootNorm = migrationsRoot.toAbsolutePath().normalize();
                if (!oldDir.toAbsolutePath().normalize().startsWith(rootNorm)
                        || !newDir.toAbsolutePath().normalize().startsWith(rootNorm)) {
                    throw new IllegalArgumentException("Invalid migration directory path");
                }
                if (Files.exists(oldDir) && !Files.exists(newDir)) {
                    try {
                        Files.createDirectories(migrationsRoot);
                        Files.move(oldDir, newDir);
                    } catch (IOException e) {
                        throw new IllegalStateException(
                                "Failed moving Liquibase migrations from '" + oldDatasourceId
                                        + "' to '" + newDatasourceId + "': " + e.getMessage(), e);
                    }
                }
            }
        }
    }

    private Object lockFor(String datasourceId) {
        return locks.computeIfAbsent(sanitizeSlug(datasourceId), _ -> new Object());
    }

    private Path dsMigrationDir(String datasourceId) {
        return migrationsRoot.resolve(sanitizeSlug(datasourceId));
    }

    private Path historyPath(String datasourceId) {
        return dsMigrationDir(datasourceId).resolve("history.json");
    }

    private Path changelogPath(String datasourceId) {
        return dsMigrationDir(datasourceId).resolve("changelog.xml");
    }

    private List<SchemaChangeRecord> loadHistory(String datasourceId) {
        Path path = historyPath(datasourceId);
        if (!Files.exists(path)) {
            return new ArrayList<>();
        }
        try {
            SchemaChangeRecord[] arr = JsonSupport.MAPPER.readValue(path.toFile(), SchemaChangeRecord[].class);
            List<SchemaChangeRecord> list = new ArrayList<>();
            if (arr != null) {
                list.addAll(List.of(arr));
            }
            return list;
        } catch (IOException e) {
            throw new IllegalStateException("Failed reading migration history for '" + datasourceId + "': " + e.getMessage(), e);
        }
    }

    private void saveHistory(String datasourceId, List<SchemaChangeRecord> records) {
        try {
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(records);
            FileTreeSupport.writeStringAtomically(historyPath(datasourceId), json, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed writing migration history for '" + datasourceId + "': " + e.getMessage(), e);
        }
    }

    private String writeArchive(String datasourceId, String changeSetId, Map<String, Object> archive) {
        try {
            String rel = "archives/" + changeSetId + ".json";
            String json = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(archive);
            FileTreeSupport.writeStringAtomically(dsMigrationDir(datasourceId).resolve(rel), json, StandardCharsets.UTF_8);
            return rel;
        } catch (IOException e) {
            throw new IllegalStateException("Failed writing pre-drop archive: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readArchive(String datasourceId, String archiveRel) {
        if (archiveRel == null || archiveRel.isBlank()) {
            throw new IllegalStateException("No pre-drop archive found for this destructive changeSet");
        }
        Path path = dsMigrationDir(datasourceId).resolve(archiveRel).normalize();
        if (!path.startsWith(dsMigrationDir(datasourceId).normalize()) || !Files.exists(path)) {
            throw new IllegalStateException("Archive file missing: " + archiveRel);
        }
        try {
            return JsonSupport.MAPPER.readValue(path.toFile(), LinkedHashMap.class);
        } catch (IOException e) {
            throw new IllegalStateException("Failed reading archive '" + archiveRel + "': " + e.getMessage(), e);
        }
    }

    private void deleteArchiveSilently(String datasourceId, String archiveRel) {
        if (archiveRel == null) {
            return;
        }
        try {
            Path base = dsMigrationDir(datasourceId).toAbsolutePath().normalize();
            Path target = base.resolve(archiveRel).normalize();
            if (target.startsWith(base)) {
                Files.deleteIfExists(target);
            }
        } catch (IOException ignored) {
        }
    }

    private static void writeString(Path path, String content) {
        try {
            FileTreeSupport.writeStringAtomically(path, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed writing " + path + ": " + e.getMessage(), e);
        }
    }

    private static String nextChangeId(List<SchemaChangeRecord> history, String label) {
        return nextChangeId(history, 0, label);
    }

    private static String nextChangeId(List<SchemaChangeRecord> history, int offset, String label) {
        int seq = history.size() + 1 + offset;
        String shortUuid = UUID.randomUUID().toString().substring(0, 8);
        return String.format("chg-%04d-%s-%s", seq, label, shortUuid);
    }

    private static String sanitizeSlug(String raw) {
        if (raw == null || raw.isBlank()) {
            return "item";
        }
        String cleaned = raw.trim().replaceAll("[^A-Za-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
        return cleaned.isEmpty() ? "item" : cleaned;
    }

    private static Object coerceArchiveValue(ColumnMetadata col, Object val) {
        if (col != null && col.datasheetType() == DatasheetType.UUID && val instanceof String s) {
            UUID parsed = DatasheetTypeService.parseUuidOrNull(s);
            if (parsed != null) {
                return parsed;
            }
        }
        return val;
    }

    static String mapSqlType(DatasheetType type, boolean sqlite, boolean postgres, boolean h2) {
        return DatasheetTypeService.mapBaseSqlType(type, sqlite, postgres, h2);
    }

    static String formatDefaultLiteral(DatasheetType type, String raw) {
        if (type == DatasheetType.INTEGER || type == DatasheetType.DECIMAL) {
            try {
                BigDecimal bd = new BigDecimal(raw);
                return type == DatasheetType.INTEGER ? bd.toBigIntegerExact().toString() : bd.toPlainString();
            } catch (NumberFormatException | ArithmeticException ignored) {
                throw new IllegalArgumentException("Invalid numeric default value: " + raw);
            }
        }
        if (type == DatasheetType.BOOLEAN) {
            if ("true".equalsIgnoreCase(raw) || "1".equals(raw)) {
                return "1";
            }
            if ("false".equalsIgnoreCase(raw) || "0".equals(raw)) {
                return "0";
            }
            throw new IllegalArgumentException("Invalid boolean default value: " + raw);
        }
        if (type == DatasheetType.UUID) {
            UUID parsed = DatasheetTypeService.parseUuidOrNull(raw);
            if (parsed == null) {
                throw new IllegalArgumentException("Invalid UUID default value: " + raw);
            }
            return "'" + parsed + "'";
        }
        return "'" + raw.replace("'", "''") + "'";
    }

    private static void validateQuotedName(String name) {
        if (name == null || name.isBlank() || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid SQL object name: " + name);
        }
    }

    private static void validateIdentifier(String identifier) {
        if (identifier == null || !SAFE_IDENTIFIER.matcher(identifier).matches()) {
            throw new IllegalArgumentException("Invalid SQL identifier: " + identifier);
        }
    }

    private static String quoteId(String identifier) {
        if (identifier == null || identifier.isBlank() || identifier.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid SQL identifier: " + identifier);
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static boolean eqIgnoreCase(String a, String b) {
        return a != null && a.equalsIgnoreCase(b);
    }

    private static <T> T convertMap(Object obj, Class<T> type) {
        return JsonSupport.MAPPER.convertValue(obj, type);
    }

    private static <T> List<T> convertList(Object obj, Class<T> elementType) {
        if (!(obj instanceof List<?> list)) {
            return List.of();
        }
        List<T> out = new ArrayList<>(list.size());
        for (Object item : list) {
            out.add(JsonSupport.MAPPER.convertValue(item, elementType));
        }
        return out;
    }

    private static String escapeXml(String s) {
        return HtmlXmlEscaper.escapeXml(s);
    }

    private static void deleteDirectoryQuietly(Path dir) {
        FileTreeSupport.deleteDirectoryQuietly(dir);
    }
}
