package org.reldb.datasheet.erd;

import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Introspects live SQL datasource schemas, primary keys, unique indexes, and foreign key
 * constraints to assemble unified {@link ErdModel} graphs with precomputed layouts.
 */
@RequiredArgsConstructor
public class ErdService {

    private static final int MAX_GENERATED_AT_CACHE = 256;

    private final DatasourceCatalog catalog;
    private final SchemaIntrospector introspector;
    private final Map<String, String> generatedAtByFingerprint = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_GENERATED_AT_CACHE;
                }
            });
    @Setter
    private volatile DatasheetTypeService typeService;
    @Setter
    private volatile IamService iamService;

    public ErdModel buildErd(String datasourceId) throws SQLException {
        DatasourceConfig cfg = catalog.getConfig(datasourceId);
        String databaseProduct = catalog.getDatabaseProduct(datasourceId);
        boolean canEdit = !cfg.readOnly() && canAlterDatasource(datasourceId);
        List<String> allTables = introspector.listTables(datasourceId);
        List<String> readableTables = filterReadableTables(datasourceId, allTables);
        if (!allTables.isEmpty() && readableTables.isEmpty()) {
            throw new SecurityException("Permission denied to view schema for datasource '" + datasourceId + "'");
        }

        List<TableMetadata> metas = new ArrayList<>(readableTables.size());
        for (String table : readableTables) {
            TableMetadata meta = introspector.inspectTable(datasourceId, table);
            if (typeService != null) {
                meta = typeService.enrichSchema(meta);
            }
            metas.add(meta);
        }

        // Deterministic sort: base tables first, then views, alphabetically case-insensitive
        metas.sort(Comparator
                .<TableMetadata>comparingInt(m -> "VIEW".equalsIgnoreCase(m.tableType()) ? 1 : 0)
                .thenComparing(m -> m.tableName().toLowerCase(Locale.ROOT)));

        Map<String, List<Set<String>>> uniqueIndexSetsByTable = readUniqueIndexes(datasourceId, metas);
        Map<String, TableMetadata> metaByLower = new LinkedHashMap<>();
        for (TableMetadata meta : metas) {
            metaByLower.put(meta.tableName().toLowerCase(Locale.ROOT), meta);
        }

        // Keep only foreign keys pointing to readable tables inside this ERD
        Map<String, List<ForeignKeyMetadata>> keptFksByTable = new LinkedHashMap<>();
        Map<String, Set<String>> fkColsLowerByTable = new HashMap<>();
        for (TableMetadata meta : metas) {
            String lowerTable = meta.tableName().toLowerCase(Locale.ROOT);
            List<ForeignKeyMetadata> kept = new ArrayList<>();
            Set<String> fkColsLower = new HashSet<>();
            for (ForeignKeyMetadata fk : meta.foreignKeys()) {
                if (fk == null || fk.referencedTable() == null || fk.columns().isEmpty()) {
                    continue;
                }
                if (!metaByLower.containsKey(fk.referencedTable().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                kept.add(fk);
                for (String c : fk.columns()) {
                    if (c != null) {
                        fkColsLower.add(c.toLowerCase(Locale.ROOT));
                    }
                }
            }
            keptFksByTable.put(lowerTable, kept);
            fkColsLowerByTable.put(lowerTable, fkColsLower);
        }

        List<ErdModel.ErdEntity> entities = new ArrayList<>(metas.size());
        List<ErdModel.ErdRelationship> relationships = new ArrayList<>();
        int relSeq = 1;
        int tableCount = 0;
        int viewCount = 0;
        int columnCount = 0;
        int pkCount = 0;

        for (TableMetadata meta : metas) {
            String lowerTable = meta.tableName().toLowerCase(Locale.ROOT);
            boolean isView = "VIEW".equalsIgnoreCase(meta.tableType());
            if (isView) {
                viewCount++;
            } else {
                tableCount++;
            }
            List<Set<String>> uniqueSets = uniqueIndexSetsByTable.getOrDefault(lowerTable, List.of());
            Set<String> fkColsLower = fkColsLowerByTable.getOrDefault(lowerTable, Set.of());
            Set<String> pkLower = new LinkedHashSet<>();
            for (String pk : meta.primaryKeyColumns()) {
                if (pk != null) {
                    pkLower.add(pk.toLowerCase(Locale.ROOT));
                }
            }
            pkCount += pkLower.size();

            List<ErdModel.ErdColumn> erdColumns = new ArrayList<>(meta.columns().size());
            for (ColumnMetadata col : meta.columns()) {
                String colLower = col.name().toLowerCase(Locale.ROOT);
                boolean isUnique = (col.primaryKey() && pkLower.size() == 1)
                        || uniqueSets.stream().anyMatch(s -> s.size() == 1 && s.contains(colLower));
                erdColumns.add(new ErdModel.ErdColumn(
                        col.name(),
                        formatDataType(col),
                        col.nativeType(),
                        col.datasheetType() == null ? DatasheetType.STRING.name() : col.datasheetType().name(),
                        col.primaryKey(),
                        fkColsLower.contains(colLower),
                        isUnique,
                        col.nullable(),
                        col.autoGenerated(),
                        col.maxLength(),
                        col.defaultValue()));
            }
            columnCount += erdColumns.size();
            entities.add(new ErdModel.ErdEntity(
                    meta.tableName(),
                    meta.tableType() == null ? "TABLE" : meta.tableType(),
                    meta.primaryKeyColumns(),
                    erdColumns,
                    canEdit && meta.canAddColumns()));

            for (ForeignKeyMetadata fk : keptFksByTable.getOrDefault(lowerTable, List.of())) {
                TableMetadata targetMeta = metaByLower.get(fk.referencedTable().toLowerCase(Locale.ROOT));
                List<String> fromCols = canonicalizeColumnNames(meta, fk.columns());
                List<String> toCols = canonicalizeColumnNames(targetMeta, fk.referencedColumns());
                Set<String> fromColsLowerSet = new LinkedHashSet<>();
                for (String fc : fromCols) {
                    fromColsLowerSet.add(fc.toLowerCase(Locale.ROOT));
                }

                boolean identifying = !fromColsLowerSet.isEmpty() && pkLower.containsAll(fromColsLowerSet);
                boolean optionalParent = fromCols.stream()
                        .map(meta::findColumn)
                        .anyMatch(opt -> opt.map(ColumnMetadata::nullable).orElse(false));
                boolean oneToOne = !fromColsLowerSet.isEmpty() && (
                        fromColsLowerSet.equals(pkLower)
                                || uniqueSets.stream().anyMatch(s -> s.equals(fromColsLowerSet)));
                boolean selfRef = meta.tableName().equalsIgnoreCase(targetMeta.tableName());
                String cardinalityLabel = (optionalParent ? "0..1" : "1") + " : " + (oneToOne ? "0..1" : "N");

                relationships.add(new ErdModel.ErdRelationship(
                        "rel-" + (relSeq++),
                        fk.name(),
                        meta.tableName(),
                        fromCols,
                        targetMeta.tableName(),
                        toCols,
                        fk.onDelete(),
                        fk.onUpdate(),
                        identifying,
                        optionalParent,
                        oneToOne,
                        selfRef,
                        cardinalityLabel));
            }
        }

        ErdModel.ErdLayout detailedLayout = ErdLayoutEngine.computeLayout(entities, relationships, ErdMode.DETAILED, null);
        ErdModel.ErdLayout overviewLayout = ErdLayoutEngine.computeLayout(entities, relationships, ErdMode.OVERVIEW, null);
        ErdModel.ErdStats stats = new ErdModel.ErdStats(tableCount, viewCount, columnCount, pkCount, relationships.size());

        ErdModel structural = new ErdModel(
                datasourceId,
                databaseProduct,
                cfg.readOnly(),
                canEdit,
                "",
                entities,
                relationships,
                detailedLayout,
                overviewLayout,
                stats);
        String generatedAt;
        try {
            String fingerprint = HttpEtagSupport.strongEtagForJson(structural);
            generatedAt = generatedAtByFingerprint.computeIfAbsent(fingerprint, _ -> Instant.now().toString());
        } catch (RuntimeException e) {
            generatedAt = Instant.now().toString();
        }
        return new ErdModel(
                datasourceId,
                databaseProduct,
                cfg.readOnly(),
                canEdit,
                generatedAt,
                entities,
                relationships,
                detailedLayout,
                overviewLayout,
                stats);
    }

    private boolean canAlterDatasource(String datasourceId) {
        if (iamService == null || !iamService.isAuthEnabled()) {
            return true;
        }
        return iamService.hasDatasourcePermission(
                iamService.currentPrincipalOrDefault(), datasourceId, IamAction.ALTER);
    }

    public ErdModel.ErdLayout computeCustomLayout(
            ErdModel model,
            ErdMode mode,
            Map<String, ErdModel.Point> customPositions) {
        return ErdLayoutEngine.computeLayout(model.entities(), model.relationships(), mode, customPositions);
    }

    private List<String> filterReadableTables(String datasourceId, List<String> tables) {
        if (iamService == null || !iamService.isAuthEnabled() || tables == null) {
            return tables == null ? List.of() : tables;
        }
        IamPrincipal principal = iamService.currentPrincipalOrDefault();
        return tables.stream()
                .filter(t -> iamService.hasTablePermission(principal, datasourceId, t, "read"))
                .toList();
    }

    private Map<String, List<Set<String>>> readUniqueIndexes(String datasourceId, List<TableMetadata> metas) {
        Map<String, List<Set<String>>> out = new HashMap<>();
        if (metas.isEmpty()) {
            return out;
        }
        try (Connection conn = catalog.getConnection(datasourceId)) {
            DatabaseMetaData dbMeta = conn.getMetaData();
            String catalogName = conn.getCatalog();
            for (TableMetadata meta : metas) {
                if ("VIEW".equalsIgnoreCase(meta.tableType())) {
                    continue;
                }
                List<Set<String>> idxSets = readUniqueIndexSetsForTable(dbMeta, catalogName, meta.tableName());
                if (idxSets.isEmpty() && catalogName != null) {
                    idxSets = readUniqueIndexSetsForTable(dbMeta, null, meta.tableName());
                }
                if (!idxSets.isEmpty()) {
                    out.put(meta.tableName().toLowerCase(Locale.ROOT), idxSets);
                }
            }
        } catch (SQLException ignored) {
            // Gracefully omit unique-index hints if driver does not support getIndexInfo
        }
        return out;
    }

    private static List<Set<String>> readUniqueIndexSetsForTable(
            DatabaseMetaData dbMeta,
            String catalogName,
            String tableName) {
        Map<String, Set<String>> byIndex = new LinkedHashMap<>();
        try (ResultSet rs = dbMeta.getIndexInfo(catalogName, null, tableName, true, false)) {
            while (rs.next()) {
                short type = rs.getShort("TYPE");
                if (type == DatabaseMetaData.tableIndexStatistic) {
                    continue;
                }
                if (rs.getBoolean("NON_UNIQUE")) {
                    continue;
                }
                String indexName = rs.getString("INDEX_NAME");
                String colName = rs.getString("COLUMN_NAME");
                if (indexName == null || indexName.isBlank() || colName == null || colName.isBlank()) {
                    continue;
                }
                byIndex.computeIfAbsent(indexName.toLowerCase(Locale.ROOT), _ -> new LinkedHashSet<>())
                        .add(colName.toLowerCase(Locale.ROOT));
            }
        } catch (SQLException ignored) {
            return List.of();
        }
        return List.copyOf(byIndex.values());
    }

    private static List<String> canonicalizeColumnNames(TableMetadata meta, List<String> rawCols) {
        List<String> out = new ArrayList<>(rawCols.size());
        for (String c : rawCols) {
            if (c == null) {
                continue;
            }
            out.add(meta.findColumn(c).map(ColumnMetadata::name).orElse(c));
        }
        return out;
    }

    private static String formatDataType(ColumnMetadata col) {
        if (col.customType() != null && !col.customType().isBlank()) {
            return col.customType();
        }
        String nativeType = col.nativeType() == null ? "" : col.nativeType().trim();
        if (!nativeType.isEmpty()) {
            String upper = nativeType.toUpperCase(Locale.ROOT);
            if (!upper.contains("(") && col.maxLength() != null && col.maxLength() > 0
                    && (upper.equals("VARCHAR") || upper.equals("NVARCHAR")
                    || upper.equals("CHAR") || upper.equals("NCHAR")
                    || upper.equals("CHARACTER VARYING"))) {
                String base = upper.equals("CHARACTER VARYING") ? "VARCHAR" : upper;
                return base + "(" + col.maxLength() + ")";
            }
            return nativeType;
        }
        return col.datasheetType() == null ? DatasheetType.STRING.name() : col.datasheetType().name();
    }
}
