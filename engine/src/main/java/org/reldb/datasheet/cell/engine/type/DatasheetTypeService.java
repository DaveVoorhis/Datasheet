package org.reldb.datasheet.cell.engine.type;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.iam.IamContext;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellUri;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.cell.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Central registry and runtime service for fundamental, programmatically extensible,
 * and {@code ds://}-shareable Datasheet column types.
 */
@Slf4j
@RequiredArgsConstructor
public class DatasheetTypeService {

    public record ValidationOutcome(
            boolean valid,
            String rejectedColumn,
            String reason,
            Map<String, Object> normalizedValues) {

        public static ValidationOutcome ok(Map<String, Object> normalized) {
            return new ValidationOutcome(true, null, null, normalized);
        }

        public static ValidationOutcome invalid(String column, String reason) {
            return new ValidationOutcome(false, column, reason, Map.of());
        }
    }

    private static final Pattern SAFE_TYPE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]*");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Map<DatasheetType, DatasheetTypeDefinition> BUILTIN_TYPES = buildBuiltinTypes();

    private final String cellId;
    private final LogicExecutor logicExecutor;
    private final CellRegistry cellRegistry;
    @Setter
    private volatile GuardedMutationService mutationService;

    private final Map<String, CustomDatasheetTypeConfig> customTypes = new ConcurrentHashMap<>();
    private final Map<String, ColumnTypeBinding> columnBindings = new ConcurrentHashMap<>();
    private final Set<String> suppressedPluginTypes = ConcurrentHashMap.newKeySet();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    private static Map<DatasheetType, DatasheetTypeDefinition> buildBuiltinTypes() {
        Map<DatasheetType, DatasheetTypeDefinition> map = new LinkedHashMap<>();
        map.put(DatasheetType.STRING, builtinDef(DatasheetType.STRING, "Short UTF-8 text string", "VARCHAR(255)", 255, "text", "left"));
        map.put(DatasheetType.TEXT, builtinDef(DatasheetType.TEXT, "Unbounded multi-line text", "TEXT", null, "textarea", "left"));
        map.put(DatasheetType.INTEGER, builtinDef(DatasheetType.INTEGER, "64-bit signed integer", "BIGINT", null, "number", "right"));
        map.put(DatasheetType.DECIMAL, builtinDef(DatasheetType.DECIMAL, "Floating/decimal numeric value", "DOUBLE PRECISION", null, "decimal", "right"));
        map.put(DatasheetType.BOOLEAN, builtinDef(DatasheetType.BOOLEAN, "Logical true/false value", "BOOLEAN", null, "checkbox", "center"));
        map.put(DatasheetType.DATE, builtinDef(DatasheetType.DATE, "Calendar date (YYYY-MM-DD)", "DATE", null, "date", "left"));
        map.put(DatasheetType.TIMESTAMP, builtinDef(DatasheetType.TIMESTAMP, "Date and time timestamp", "TIMESTAMP", null, "datetime", "left"));
        map.put(DatasheetType.UUID, builtinDef(DatasheetType.UUID, "Universally unique identifier (UUID)", "UUID", 36, "uuid", "left"));
        map.put(DatasheetType.JSON, builtinDef(DatasheetType.JSON, "Structured JSON object or array", "TEXT", null, "json", "left"));
        map.put(DatasheetType.BINARY, builtinDef(DatasheetType.BINARY, "Binary byte payload", "BLOB", null, "binary", "left"));
        return Map.copyOf(map);
    }

    private static DatasheetTypeDefinition builtinDef(
            DatasheetType type,
            String description,
            String sqlType,
            Integer maxLength,
            String inputHint,
            String align) {
        return new DatasheetTypeDefinition(
                type.name(),
                type,
                description,
                sqlType,
                maxLength,
                null,
                null,
                null,
                inputHint,
                align,
                true,
                false,
                null,
                null,
                null,
                null,
                Map.of(),
                false,
                null,
                null);
    }

    public static boolean isBuiltInName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return false;
        }
        String norm = rawName.trim().toUpperCase(Locale.ROOT);
        for (DatasheetType t : DatasheetType.values()) {
            if (t.name().equals(norm)) {
                return true;
            }
        }
        return false;
    }

    public void clearWorkspaceState() {
        customTypes.clear();
        columnBindings.clear();
        suppressedPluginTypes.clear();
    }

    public void restoreWorkspaceState(
            List<CustomDatasheetTypeConfig> types,
            List<ColumnTypeBinding> bindings) {
        clearWorkspaceState();
        if (types != null) {
            for (CustomDatasheetTypeConfig t : types) {
                if (t != null && !isBuiltInName(t.name())) {
                    customTypes.put(t.name(), t);
                }
            }
        }
        if (bindings != null) {
            for (ColumnTypeBinding b : bindings) {
                if (b != null) {
                    columnBindings.put(bindingKey(b.datasourceId(), b.tableName(), b.columnName()), b);
                }
            }
        }
    }

    public List<CustomDatasheetTypeConfig> listCustomTypeConfigs() {
        return customTypes.values().stream()
                .sorted(Comparator.comparing(CustomDatasheetTypeConfig::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public List<ColumnTypeBinding> listColumnBindings() {
        return columnBindings.values().stream()
                .sorted(Comparator
                        .comparing(ColumnTypeBinding::datasourceId, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(ColumnTypeBinding::tableName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(ColumnTypeBinding::columnName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public List<DatasheetTypeDefinition> listAllTypes() {
        Map<String, DatasheetTypeDefinition> out = new LinkedHashMap<>();
        for (DatasheetTypeDefinition builtin : BUILTIN_TYPES.values()) {
            out.put(builtin.name(), builtin);
        }
        for (CustomDatasheetTypeConfig cfg : listCustomTypeConfigs()) {
            out.put(cfg.name(), cfg.toDefinition(cellId));
        }
        if (logicExecutor != null) {
            for (DatasheetTypeDefinition discovered : logicExecutor.listDiscoveredTypeDefinitions()) {
                if (discovered != null && !isBuiltInName(discovered.name())
                        && !out.containsKey(discovered.name())
                        && !suppressedPluginTypes.contains(discovered.name())) {
                    out.put(discovered.name(), discovered);
                }
            }
        }
        return List.copyOf(out.values());
    }

    public List<DatasheetTypeDefinition> listSharedTypes() {
        return listAllTypes().stream()
                .filter(d -> !d.builtIn() && d.shareable())
                .toList();
    }

    public Optional<DatasheetTypeDefinition> findType(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return Optional.empty();
        }
        String norm = typeName.trim().toUpperCase(Locale.ROOT);
        for (DatasheetTypeDefinition def : listAllTypes()) {
            if (def.name().equalsIgnoreCase(norm)) {
                return Optional.of(def);
            }
        }
        return Optional.empty();
    }

    public DatasheetTypeDefinition requireType(String typeName) {
        return findType(typeName)
                .orElseThrow(() -> new IllegalArgumentException("Unknown datasheet type: " + typeName));
    }

    public DatasheetType resolveBaseType(String rawTypeName) {
        if (rawTypeName == null || rawTypeName.isBlank()) {
            return DatasheetType.STRING;
        }
        String norm = rawTypeName.trim().toUpperCase(Locale.ROOT);
        for (DatasheetType t : DatasheetType.values()) {
            if (t.name().equals(norm)) {
                return t;
            }
        }
        Optional<DatasheetTypeDefinition> def = findType(norm);
        if (def.isPresent() && def.get().baseType() != null && def.get().baseType() != DatasheetType.UNKNOWN) {
            return def.get().baseType();
        }
        return DatasheetType.STRING;
    }

    public String resolveSqlColumnType(String customTypeName, DatasheetType fallbackBaseType, boolean sqlite, boolean postgres) {
        if (customTypeName != null && !customTypeName.isBlank()) {
            Optional<DatasheetTypeDefinition> def = findType(customTypeName);
            if (def.isPresent()) {
                if (def.get().defaultSqlType() != null && !def.get().defaultSqlType().isBlank() && !sqlite) {
                    return def.get().defaultSqlType();
                }
                return mapBaseSqlType(def.get().baseType(), sqlite, postgres);
            }
        }
        return mapBaseSqlType(fallbackBaseType == null ? DatasheetType.STRING : fallbackBaseType, sqlite, postgres);
    }

    public static String mapBaseSqlType(DatasheetType type, boolean sqlite, boolean postgres) {
        DatasheetType effective = type == null ? DatasheetType.STRING : type;
        return switch (effective) {
            case INTEGER -> sqlite ? "INTEGER" : "BIGINT";
            case DECIMAL -> sqlite ? "REAL" : "DOUBLE PRECISION";
            case BOOLEAN -> sqlite ? "INTEGER" : "BOOLEAN";
            case DATE -> sqlite ? "TEXT" : "DATE";
            case TIMESTAMP -> sqlite ? "TEXT" : "TIMESTAMP";
            case UUID -> "UUID";
            case TEXT -> "TEXT";
            case JSON -> postgres ? "JSONB" : "TEXT";
            case BINARY -> postgres ? "BYTEA" : "BLOB";
            case STRING, UNKNOWN -> sqlite ? "TEXT" : "VARCHAR(255)";
        };
    }

    public CustomDatasheetTypeConfig registerCustomType(CustomDatasheetTypeConfig incoming) {
        if (incoming == null) {
            throw new IllegalArgumentException("Type configuration must not be null");
        }
        String name = incoming.name().trim().toUpperCase(Locale.ROOT);
        if (!SAFE_TYPE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid datasheet type name: " + incoming.name());
        }
        if (isBuiltInName(name)) {
            throw new IllegalArgumentException("Cannot overwrite built-in fundamental type: " + name);
        }

        // If backed by a DatasheetTypePlugin and metadata fields are omitted, hydrate defaults from DESCRIBE
        DatasheetType baseType = incoming.baseType();
        String description = incoming.description();
        String defaultSqlType = incoming.defaultSqlType();
        Integer maxLength = incoming.maxLength();
        String defaultValue = incoming.defaultValue();
        String pattern = incoming.pattern();
        String placeholder = incoming.placeholder();
        String inputHint = incoming.inputHint();
        String align = incoming.align();

        if (incoming.pluginName() != null && !incoming.pluginName().isBlank() && logicExecutor != null) {
            DatasheetTypeResponse desc = invokePlugin(
                    incoming.pluginName(), incoming.runtime(), incoming.gitRepo(), incoming.gitCommitHash(),
                    DatasheetTypeRequest.builder()
                            .operation(DatasheetTypeRequest.Operation.DESCRIBE)
                            .typeName(name)
                            .config(incoming.config())
                            .build());
            if (desc != null && desc.isSuccess()) {
                DatasheetTypeDefinition pluginDef = selectMatchingDefinition(desc, name);
                if (pluginDef != null) {
                    if (baseType == null || baseType == DatasheetType.STRING) {
                        baseType = pluginDef.baseType();
                    }
                    if (description == null) description = pluginDef.description();
                    if (defaultSqlType == null) defaultSqlType = pluginDef.defaultSqlType();
                    if (maxLength == null) maxLength = pluginDef.maxLength();
                    if (defaultValue == null) defaultValue = pluginDef.defaultValue();
                    if (pattern == null) pattern = pluginDef.pattern();
                    if (placeholder == null) placeholder = pluginDef.placeholder();
                    if (inputHint == null) inputHint = pluginDef.inputHint();
                    if (align == null) align = pluginDef.align();
                }
            }
        }

        String uri = incoming.sourceUri();
        if (uri == null && incoming.shareable() && cellId != null && !cellId.isBlank()) {
            uri = CellUri.forType(cellId, name).toString();
        }
        CustomDatasheetTypeConfig normalized = new CustomDatasheetTypeConfig(
                name,
                baseType,
                description,
                defaultSqlType,
                maxLength,
                defaultValue,
                pattern,
                placeholder,
                inputHint,
                align,
                incoming.pluginName(),
                incoming.runtime(),
                incoming.gitRepo(),
                incoming.gitCommitHash(),
                incoming.config(),
                incoming.shareable(),
                incoming.sourceCellId(),
                uri);
        suppressedPluginTypes.remove(name);
        customTypes.put(name, normalized);
        log.info("Registered datasheet type '{}' (base={}, programmatic={}, shareable={})",
                normalized.name(), normalized.baseType(), normalized.pluginName() != null, normalized.shareable());
        return normalized;
    }

    public CustomDatasheetTypeConfig setShareable(String typeName, boolean shareable) {
        String norm = typeName == null ? "" : typeName.trim().toUpperCase(Locale.ROOT);
        if (isBuiltInName(norm)) {
            throw new IllegalArgumentException("Built-in fundamental type '" + norm + "' is always standard across all Cells");
        }
        CustomDatasheetTypeConfig existing = customTypes.get(norm);
        if (existing == null) {
            DatasheetTypeDefinition discovered = findType(norm)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown custom datasheet type: " + typeName));
            existing = new CustomDatasheetTypeConfig(
                    discovered.name(), discovered.baseType(), discovered.description(), discovered.defaultSqlType(),
                    discovered.maxLength(), discovered.defaultValue(), discovered.pattern(), discovered.placeholder(),
                    discovered.inputHint(), discovered.align(), discovered.pluginName(), discovered.runtime(),
                    discovered.gitRepo(), discovered.gitCommitHash(), discovered.config(), shareable,
                    discovered.sourceCellId(), null);
        }
        CustomDatasheetTypeConfig updated = existing.withShareable(shareable, cellId);
        customTypes.put(norm, updated);
        return updated;
    }

    public boolean unregisterCustomType(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return false;
        }
        String norm = typeName.trim().toUpperCase(Locale.ROOT);
        if (isBuiltInName(norm)) {
            throw new IllegalArgumentException("Cannot remove built-in fundamental type: " + norm);
        }
        boolean removedCustom = customTypes.remove(norm) != null;
        boolean suppressedPlugin = false;
        if (logicExecutor != null) {
            boolean isDiscovered = logicExecutor.listDiscoveredTypeDefinitions().stream()
                    .anyMatch(d -> d.name().equalsIgnoreCase(norm));
            if (isDiscovered) {
                suppressedPlugin = suppressedPluginTypes.add(norm);
            }
        }
        if (removedCustom || suppressedPlugin) {
            columnBindings.entrySet().removeIf(e -> e.getValue().typeName().equalsIgnoreCase(norm));
            return true;
        }
        return false;
    }

    /**
     * Discovers shareable custom types exposed by a peer Cell.
     */
    public List<DatasheetTypeDefinition> discoverPeerSharedTypes(String peerOrUrl) {
        String baseUrl = resolveBaseUrl(peerOrUrl);
        JsonNode root = getJson(baseUrl + "/api/v1/types/shared");
        JsonNode typesNode = root.has("types") ? root.get("types") : root;
        if (typesNode == null || !typesNode.isArray()) {
            return List.of();
        }
        List<DatasheetTypeDefinition> out = new ArrayList<>();
        for (JsonNode n : typesNode) {
            if (n.isObject()) {
                out.add(mapper.convertValue(n, DatasheetTypeDefinition.class));
            }
        }
        return out;
    }

    /**
     * Links a shareable type from a peer Cell ({@code ds://<cellId>/types/<typeName>}) into the active Datasheet.
     */
    public CustomDatasheetTypeConfig linkRemoteType(String rawUri, String peerBaseUrl, String localNameOverride) {
        CellUri uri = CellUri.parse(rawUri);
        String peerCellId = uri.getCellId();
        String remoteTypeName = uri.isTypeUri() ? uri.getTypeName() : uri.getFunctionName();
        if (remoteTypeName == null || remoteTypeName.isBlank()) {
            throw new IllegalArgumentException("Expected ds://<cellId>/types/<typeName> URI, got: " + rawUri);
        }
        String resolvedBaseUrl = resolveBaseUrlForLink(peerCellId, peerBaseUrl);
        if (peerBaseUrl != null && !peerBaseUrl.isBlank()) {
            cellRegistry.register(peerCellId, resolvedBaseUrl);
        }

        JsonNode remoteNode = getJson(resolvedBaseUrl + "/api/v1/types/"
                + URLEncoder.encode(remoteTypeName.trim().toUpperCase(Locale.ROOT), StandardCharsets.UTF_8));
        DatasheetTypeDefinition remoteDef = mapper.convertValue(
                remoteNode.has("type") ? remoteNode.get("type") : remoteNode,
                DatasheetTypeDefinition.class);

        String targetName = (localNameOverride != null && !localNameOverride.isBlank())
                ? localNameOverride.trim().toUpperCase(Locale.ROOT)
                : remoteDef.name();
        if (isBuiltInName(targetName)) {
            throw new IllegalArgumentException("Cannot shadow built-in fundamental type: " + targetName);
        }
        String canonicalUri = CellUri.forType(peerCellId, remoteDef.name()).toString();
        CustomDatasheetTypeConfig linked = new CustomDatasheetTypeConfig(
                targetName,
                remoteDef.baseType(),
                remoteDef.description(),
                remoteDef.defaultSqlType(),
                remoteDef.maxLength(),
                remoteDef.defaultValue(),
                remoteDef.pattern(),
                remoteDef.placeholder(),
                remoteDef.inputHint(),
                remoteDef.align(),
                null,
                null,
                null,
                null,
                remoteDef.config(),
                false,
                peerCellId,
                canonicalUri);
        suppressedPluginTypes.remove(targetName);
        customTypes.put(targetName, linked);
        log.info("Linked remote datasheet type '{}' from {} ({})", targetName, canonicalUri, resolvedBaseUrl);
        return linked;
    }

    public ColumnTypeBinding assignColumnType(String datasourceId, String tableName, String columnName, String typeName) {
        if (typeName == null || typeName.isBlank()) {
            clearColumnType(datasourceId, tableName, columnName);
            return null;
        }
        DatasheetTypeDefinition def = requireType(typeName);
        if (def.builtIn()) {
            clearColumnType(datasourceId, tableName, columnName);
            return null;
        }
        ColumnTypeBinding binding = new ColumnTypeBinding(datasourceId, tableName, columnName, def.name());
        columnBindings.put(bindingKey(datasourceId, tableName, columnName), binding);
        return binding;
    }

    public boolean clearColumnType(String datasourceId, String tableName, String columnName) {
        return columnBindings.remove(bindingKey(datasourceId, tableName, columnName)) != null;
    }

    public Optional<String> getColumnTypeName(String datasourceId, String tableName, String columnName) {
        ColumnTypeBinding binding = columnBindings.get(bindingKey(datasourceId, tableName, columnName));
        return binding == null ? Optional.empty() : Optional.of(binding.typeName());
    }

    public TableMetadata enrichSchema(TableMetadata schema) {
        if (schema == null) {
            return null;
        }
        List<ColumnMetadata> updatedCols = new ArrayList<>(schema.columns().size());
        boolean changed = false;
        for (ColumnMetadata col : schema.columns()) {
            String bound = getColumnTypeName(schema.datasourceId(), schema.tableName(), col.name())
                    .orElse(col.customType());
            if (bound != null && !bound.isBlank() && !isBuiltInName(bound)) {
                DatasheetType base = resolveBaseType(bound);
                DatasheetType effectiveBase = (col.datasheetType() == null || col.datasheetType() == DatasheetType.UNKNOWN)
                        ? base
                        : col.datasheetType();
                updatedCols.add(new ColumnMetadata(
                        col.name(), col.nativeType(), effectiveBase,
                        col.nullable(), col.primaryKey(), col.editable(),
                        col.maxLength(), col.defaultValue(), bound));
                changed = true;
            } else {
                updatedCols.add(col);
            }
        }
        if (!changed) {
            return schema;
        }
        return new TableMetadata(
                schema.datasourceId(),
                schema.tableName(),
                schema.tableType(),
                schema.primaryKeyColumns(),
                updatedCols,
                schema.attachedPlugins(),
                schema.canAddColumns(),
                schema.foreignKeys(),
                schema.lookups());
    }

    public ValidationOutcome validateAndNormalizeRow(
            TableMetadata schema,
            String datasourceId,
            String tableName,
            Map<String, Object> values,
            Map<String, Object> fullRow) {
        if (values == null || values.isEmpty()) {
            return ValidationOutcome.ok(Map.of());
        }
        Map<String, Object> normalized = new LinkedHashMap<>(values);
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String colName = entry.getKey();
            String customTypeName = getColumnTypeName(datasourceId, tableName, colName).orElse(null);
            if (customTypeName == null && schema != null) {
                customTypeName = schema.findColumn(colName).map(ColumnMetadata::customType).orElse(null);
            }
            if (customTypeName == null || customTypeName.isBlank() || isBuiltInName(customTypeName)) {
                ColumnMetadata colMeta = schema == null ? null : schema.findColumn(colName).orElse(null);
                DatasheetType builtInType = isBuiltInName(customTypeName)
                        ? resolveBaseType(customTypeName)
                        : (colMeta == null ? null : colMeta.datasheetType());
                if (builtInType == DatasheetType.UUID) {
                    DatasheetTypeResponse resp = validateBuiltIn(DatasheetType.UUID, entry.getValue());
                    if (!resp.isValid() || !resp.isSuccess()) {
                        return ValidationOutcome.invalid(colName,
                                resp.getError() != null ? resp.getError() : "Validation failed for type UUID");
                    }
                    normalized.put(colName, resp.getNormalizedValue());
                }
                continue;
            }
            DatasheetTypeResponse resp = validateValue(
                    customTypeName, entry.getValue(), datasourceId, tableName, colName, fullRow);
            if (!resp.isValid() || !resp.isSuccess()) {
                return ValidationOutcome.invalid(colName,
                        resp.getError() != null ? resp.getError() : "Validation failed for type " + customTypeName);
            }
            if (resp.getNormalizedValue() != null || entry.getValue() == null) {
                normalized.put(colName, resp.getNormalizedValue());
            }
        }
        return ValidationOutcome.ok(normalized);
    }

    public DatasheetTypeResponse validateValue(
            String typeName,
            Object value,
            String datasourceId,
            String tableName,
            String columnName,
            Map<String, Object> row) {
        DatasheetTypeDefinition def = findType(typeName).orElse(null);
        if (def == null) {
            return DatasheetTypeResponse.valid(value);
        }
        if (def.builtIn()) {
            return validateBuiltIn(def.baseType(), value);
        }
        // Linked remote ds:// type -> delegate to peer Cell if reachable, else declarative fallback
        if (def.sourceCellId() != null && !def.sourceCellId().isBlank() && !def.sourceCellId().equalsIgnoreCase(cellId)) {
            Optional<String> baseUrlOpt = cellRegistry.resolveBaseUrl(def.sourceCellId());
            if (baseUrlOpt.isPresent()) {
                try {
                    String remoteName = def.sourceUri() != null ? CellUri.parse(def.sourceUri()).getTypeName() : def.name();
                    return postRemoteTypeOperation(baseUrlOpt.get(), remoteName, "validate",
                            Map.of("value", value == null ? "" : value,
                                    "nullValue", value == null,
                                    "datasourceId", datasourceId == null ? "" : datasourceId,
                                    "tableName", tableName == null ? "" : tableName,
                                    "columnName", columnName == null ? "" : columnName));
                } catch (Exception e) {
                    log.debug("Remote validation fallback to declarative rules for {}: {}", def.name(), e.getMessage());
                }
            }
        }
        if (def.programmatic() && def.pluginName() != null && !def.pluginName().isBlank() && logicExecutor != null) {
            DatasheetTypeRequest req = DatasheetTypeRequest.builder()
                    .operation(DatasheetTypeRequest.Operation.VALIDATE)
                    .typeName(def.name())
                    .value(value)
                    .config(def.config())
                    .datasourceId(datasourceId)
                    .tableName(tableName)
                    .columnName(columnName)
                    .row(row)
                    .build();
            return invokePlugin(def.pluginName(), def.runtime(), def.gitRepo(), def.gitCommitHash(), req);
        }
        return validateDeclarative(def, value);
    }

    public DatasheetTypeResponse formatValue(String typeName, Object value) {
        DatasheetTypeDefinition def = findType(typeName).orElse(null);
        if (def == null || value == null) {
            return DatasheetTypeResponse.formatted(value == null ? "" : String.valueOf(value));
        }
        if (def.sourceCellId() != null && !def.sourceCellId().isBlank() && !def.sourceCellId().equalsIgnoreCase(cellId)) {
            Optional<String> baseUrlOpt = cellRegistry.resolveBaseUrl(def.sourceCellId());
            if (baseUrlOpt.isPresent()) {
                try {
                    String remoteName = def.sourceUri() != null ? CellUri.parse(def.sourceUri()).getTypeName() : def.name();
                    return postRemoteTypeOperation(baseUrlOpt.get(), remoteName, "format", Map.of("value", value));
                } catch (Exception ignored) {
                    // Fallback below
                }
            }
        }
        if (def.programmatic() && def.pluginName() != null && !def.pluginName().isBlank() && logicExecutor != null) {
            DatasheetTypeRequest req = DatasheetTypeRequest.builder()
                    .operation(DatasheetTypeRequest.Operation.FORMAT)
                    .typeName(def.name())
                    .value(value)
                    .config(def.config())
                    .build();
            DatasheetTypeResponse resp = invokePlugin(def.pluginName(), def.runtime(), def.gitRepo(), def.gitCommitHash(), req);
            if (resp != null && resp.isSuccess()) {
                return resp;
            }
        }
        if (def.builtIn() && def.baseType() == DatasheetType.UUID) {
            UUID parsed = parseUuidOrNull(value);
            return DatasheetTypeResponse.formatted(parsed != null ? parsed.toString() : String.valueOf(value).trim());
        }
        return DatasheetTypeResponse.formatted(String.valueOf(value));
    }

    public int renameDatasourceReferences(String oldDatasourceId, String newDatasourceId) {
        int count = 0;
        for (Map.Entry<String, ColumnTypeBinding> entry : List.copyOf(columnBindings.entrySet())) {
            ColumnTypeBinding b = entry.getValue();
            if (b.datasourceId().equalsIgnoreCase(oldDatasourceId)) {
                columnBindings.remove(entry.getKey());
                ColumnTypeBinding updated = new ColumnTypeBinding(newDatasourceId, b.tableName(), b.columnName(), b.typeName());
                columnBindings.put(bindingKey(updated.datasourceId(), updated.tableName(), updated.columnName()), updated);
                count++;
            }
        }
        return count;
    }

    public int renameViewReferences(String oldViewName, String newViewName) {
        int count = 0;
        for (Map.Entry<String, ColumnTypeBinding> entry : List.copyOf(columnBindings.entrySet())) {
            ColumnTypeBinding b = entry.getValue();
            if ("views".equalsIgnoreCase(b.datasourceId()) && b.tableName().equalsIgnoreCase(oldViewName)) {
                columnBindings.remove(entry.getKey());
                ColumnTypeBinding updated = new ColumnTypeBinding(b.datasourceId(), newViewName, b.columnName(), b.typeName());
                columnBindings.put(bindingKey(updated.datasourceId(), updated.tableName(), updated.columnName()), updated);
                count++;
            }
        }
        return count;
    }

    public int renameGitRepoReferences(String oldRepo, String newRepo) {
        int count = 0;
        for (Map.Entry<String, CustomDatasheetTypeConfig> entry : List.copyOf(customTypes.entrySet())) {
            CustomDatasheetTypeConfig t = entry.getValue();
            if (t.gitRepo() != null && t.gitRepo().equalsIgnoreCase(oldRepo)) {
                customTypes.put(entry.getKey(), new CustomDatasheetTypeConfig(
                        t.name(), t.baseType(), t.description(), t.defaultSqlType(), t.maxLength(),
                        t.defaultValue(), t.pattern(), t.placeholder(), t.inputHint(), t.align(),
                        t.pluginName(), t.runtime(), newRepo, t.gitCommitHash(), t.config(),
                        t.shareable(), t.sourceCellId(), t.sourceUri()));
                count++;
            }
        }
        return count;
    }

    public void renameTable(String datasourceId, String oldTable, String newTable) {
        for (Map.Entry<String, ColumnTypeBinding> entry : List.copyOf(columnBindings.entrySet())) {
            ColumnTypeBinding b = entry.getValue();
            if (b.datasourceId().equalsIgnoreCase(datasourceId) && b.tableName().equalsIgnoreCase(oldTable)) {
                columnBindings.remove(entry.getKey());
                ColumnTypeBinding updated = new ColumnTypeBinding(b.datasourceId(), newTable, b.columnName(), b.typeName());
                columnBindings.put(bindingKey(updated.datasourceId(), updated.tableName(), updated.columnName()), updated);
            }
        }
    }

    public void dropTable(String datasourceId, String tableName) {
        columnBindings.entrySet().removeIf(e ->
                e.getValue().datasourceId().equalsIgnoreCase(datasourceId)
                        && e.getValue().tableName().equalsIgnoreCase(tableName));
    }

    public void renameColumn(String datasourceId, String tableName, String oldCol, String newCol) {
        for (Map.Entry<String, ColumnTypeBinding> entry : List.copyOf(columnBindings.entrySet())) {
            ColumnTypeBinding b = entry.getValue();
            if (b.datasourceId().equalsIgnoreCase(datasourceId)
                    && b.tableName().equalsIgnoreCase(tableName)
                    && b.columnName().equalsIgnoreCase(oldCol)) {
                columnBindings.remove(entry.getKey());
                ColumnTypeBinding updated = new ColumnTypeBinding(b.datasourceId(), b.tableName(), newCol, b.typeName());
                columnBindings.put(bindingKey(updated.datasourceId(), updated.tableName(), updated.columnName()), updated);
            }
        }
    }

    public void dropColumn(String datasourceId, String tableName, String colName) {
        columnBindings.remove(bindingKey(datasourceId, tableName, colName));
    }

    private DatasheetTypeResponse invokePlugin(
            String pluginName,
            String runtime,
            String gitRepo,
            String gitCommitHash,
            DatasheetTypeRequest req) {
        CellContext ctx = mutationService != null ? mutationService.createContext(null, null) : null;
        return logicExecutor.executeType(pluginName, runtime, gitRepo, gitCommitHash, req, ctx);
    }

    private DatasheetTypeDefinition selectMatchingDefinition(DatasheetTypeResponse resp, String targetName) {
        if (resp.getDefinitions() != null && !resp.getDefinitions().isEmpty()) {
            for (DatasheetTypeDefinition d : resp.getDefinitions()) {
                if (d != null && d.name().equalsIgnoreCase(targetName)) {
                    return d;
                }
            }
            return resp.getDefinitions().getFirst();
        }
        return resp.getDefinition();
    }

    private static DatasheetTypeResponse validateDeclarative(DatasheetTypeDefinition def, Object value) {
        if (value == null) {
            return DatasheetTypeResponse.valid(null);
        }
        String str = String.valueOf(value).trim();
        if (str.isEmpty()) {
            return DatasheetTypeResponse.valid(null);
        }
        DatasheetTypeResponse baseRes = validateBuiltIn(def.baseType(), value);
        if (!baseRes.isValid()) {
            return baseRes;
        }
        if (def.maxLength() != null && def.maxLength() > 0 && str.length() > def.maxLength()) {
            return DatasheetTypeResponse.invalid(
                    def.name() + " exceeds max length of " + def.maxLength() + " character(s)");
        }
        if (def.pattern() != null && !def.pattern().isBlank() && !Pattern.matches(def.pattern(), str)) {
            return DatasheetTypeResponse.invalid(
                    "Value '" + value + "' does not match " + def.name() + " pattern");
        }
        return DatasheetTypeResponse.valid(baseRes.getNormalizedValue());
    }

    /**
     * Parses a canonical 8-4-4-4-12 UUID value, returning {@code null} when absent or malformed.
     */
    public static UUID parseUuidOrNull(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof UUID u) {
            return u;
        }
        String str = String.valueOf(value).trim();
        if (str.isEmpty() || !UUID_PATTERN.matcher(str).matches()) {
            return null;
        }
        try {
            return UUID.fromString(str);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static DatasheetTypeResponse validateBuiltIn(DatasheetType type, Object value) {
        if (value == null) {
            return DatasheetTypeResponse.valid(null);
        }
        if (type == DatasheetType.UUID) {
            if (value instanceof UUID u) {
                return DatasheetTypeResponse.valid(u.toString());
            }
            String str = String.valueOf(value).trim();
            if (str.isEmpty()) {
                return DatasheetTypeResponse.valid(null);
            }
            UUID parsed = parseUuidOrNull(str);
            if (parsed == null) {
                return DatasheetTypeResponse.invalid("Invalid UUID value: '" + value + "'");
            }
            return DatasheetTypeResponse.valid(parsed.toString());
        }
        if (type == DatasheetType.INTEGER) {
            try {
                long parsed = (value instanceof Number n) ? n.longValue() : Long.parseLong(String.valueOf(value).trim());
                return DatasheetTypeResponse.valid(parsed);
            } catch (NumberFormatException e) {
                return DatasheetTypeResponse.invalid("Invalid INTEGER value: '" + value + "'");
            }
        }
        if (type == DatasheetType.DECIMAL) {
            try {
                double parsed = (value instanceof Number n) ? n.doubleValue() : Double.parseDouble(String.valueOf(value).trim());
                return DatasheetTypeResponse.valid(parsed);
            } catch (NumberFormatException e) {
                return DatasheetTypeResponse.invalid("Invalid DECIMAL value: '" + value + "'");
            }
        }
        return DatasheetTypeResponse.valid(value);
    }

    private String resolveBaseUrl(String peerOrUrl) {
        String trimmed = peerOrUrl == null ? "" : peerOrUrl.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Peer Cell URL or ID must not be blank");
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        }
        String targetCellId = trimmed.toLowerCase(Locale.ROOT).startsWith("ds://")
                ? CellUri.parse(trimmed).getCellId()
                : trimmed;
        return cellRegistry.resolveBaseUrl(targetCellId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown peer Cell: " + targetCellId));
    }

    private String resolveBaseUrlForLink(String peerCellId, String peerBaseUrl) {
        if (peerBaseUrl != null && !peerBaseUrl.isBlank()) {
            String trimmed = peerBaseUrl.trim();
            return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        }
        return cellRegistry.resolveBaseUrl(peerCellId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown peer Cell '" + peerCellId + "'; provide peerBaseUrl or register the peer first"));
    }

    private JsonNode getJson(String url) {
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Accept", "application/json")
                    .GET();
            applyAuth(req);
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) {
                throw new IllegalStateException("Peer Cell returned HTTP " + resp.statusCode() + ": " + resp.body());
            }
            return mapper.readTree(resp.body());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed communicating with peer Cell at " + url + ": " + e.getMessage(), e);
        }
    }

    private DatasheetTypeResponse postRemoteTypeOperation(
            String baseUrl,
            String typeName,
            String opPath,
            Map<String, Object> body) throws Exception {
        String url = baseUrl + "/api/v1/types/"
                + URLEncoder.encode(typeName, StandardCharsets.UTF_8) + "/" + opPath;
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        applyAuth(req);
        HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.body() != null && !resp.body().isBlank()) {
            return mapper.readValue(resp.body(), DatasheetTypeResponse.class);
        }
        return DatasheetTypeResponse.error(resp.statusCode(), "Remote type operation failed");
    }

    private static void applyAuth(HttpRequest.Builder req) {
        String token = IamContext.currentBearerToken();
        if (token != null && !token.isBlank()) {
            req.header("Authorization", "Bearer " + token);
        }
    }

    private static String bindingKey(String datasourceId, String tableName, String columnName) {
        return (datasourceId == null ? "" : datasourceId.trim().toLowerCase(Locale.ROOT))
                + "::" + (tableName == null ? "" : tableName.trim().toLowerCase(Locale.ROOT))
                + "::" + (columnName == null ? "" : columnName.trim().toLowerCase(Locale.ROOT));
    }
}
