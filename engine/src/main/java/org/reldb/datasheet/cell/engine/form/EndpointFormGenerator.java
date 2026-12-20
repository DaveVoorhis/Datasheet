package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.PathTemplateMatcher;
import org.reldb.datasheet.cell.engine.endpoint.SqlTemplateExecutor;
import org.reldb.datasheet.cell.engine.rest.RestActionMapping;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;
import org.reldb.datasheet.cell.engine.rest.RestQueryParamSpec;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Introspects hosted Cell REST endpoints ({@link EndpointDefinition}) and external REST operations
 * ({@link RestActionMapping}) into structured form field descriptors and generates callable
 * {@link FormDefinition}s wired to structured {@code CALL_ENDPOINT} actions.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class EndpointFormGenerator {

    private static final int MAX_FLATTEN_DEPTH = 2;
    private static final int MAX_BODY_LEAF_FIELDS = 8;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FieldSpec(
            String name,
            String fieldName,
            String jsonPath,
            String section,
            String label,
            String type,
            String format,
            String widgetType,
            boolean required,
            Object defaultValue,
            String description,
            List<String> enumValues,
            Double min,
            Double max,
            Integer minLength,
            Integer maxLength,
            String pattern) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EndpointFormDescriptor(
            String scope,
            String endpointId,
            String restId,
            String operationName,
            String method,
            String pathTemplate,
            String baseUrl,
            String title,
            String description,
            String handlerKind,
            String bodyMode,
            List<FieldSpec> pathParams,
            List<FieldSpec> queryParams,
            List<FieldSpec> bodyFields,
            Object sampleBody,
            Map<String, Object> requestSchema) {
    }

    public static EndpointFormDescriptor describeHostedEndpoint(EndpointDefinition ep, TableMetadata optionalTableMeta) {
        if (ep == null) {
            throw new IllegalArgumentException("Endpoint definition must not be null");
        }
        String method = (ep.method() == null || ep.method().isBlank()) ? "GET" : ep.method().trim().toUpperCase(Locale.ROOT);
        String pathTemplate = ep.pathTemplate() == null ? "/" : ep.pathTemplate();
        Set<String> usedFieldNames = new HashSet<>();

        // 1. Path params
        List<String> pathNames = PathTemplateMatcher.extractParamNames(pathTemplate);
        Set<String> pathNameSet = new LinkedHashSet<>(pathNames);
        List<FieldSpec> pathFields = new ArrayList<>();
        for (String param : pathNames) {
            Object rawDefault = ep.defaultParams().get(param);
            String type = "string";
            String format = null;
            if (ep.handlerKind() == EndpointDefinition.HandlerKind.TABLE_RESOURCE && optionalTableMeta != null) {
                ColumnMetadata pkCol = findPrimaryKeyColumn(optionalTableMeta, param);
                if (pkCol != null) {
                    type = jsonTypeForDatasheetType(pkCol.datasheetType());
                    format = jsonFormatForDatasheetType(pkCol.datasheetType());
                }
            } else if (rawDefault != null) {
                type = inferJsonTypeFromValue(rawDefault);
            }
            if (rawDefault == null) {
                if ("sku".equalsIgnoreCase(param)) {
                    rawDefault = "SKU-1001";
                } else if ("id".equalsIgnoreCase(param)) {
                    rawDefault = "1";
                }
            }
            String fieldName = allocateFieldName(param, "path", usedFieldNames);
            pathFields.add(new FieldSpec(
                    param,
                    fieldName,
                    null,
                    "PATH",
                    humanizeName(param),
                    type,
                    format,
                    widgetTypeForSpec(type, format, null, param, null),
                    true,
                    rawDefault,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
        }

        // 2. Query params
        List<FieldSpec> queryFields = new ArrayList<>();
        Set<String> queryNameSet = new LinkedHashSet<>();
        List<String> sqlBodyKeys = new ArrayList<>();
        if (ep.handlerKind() == EndpointDefinition.HandlerKind.SQL) {
            for (String p : SqlTemplateExecutor.extractNamedParameters(ep.sqlTemplate())) {
                if (p.startsWith("body.")) {
                    String bodyKey = p.substring("body.".length());
                    if (!bodyKey.isBlank() && !sqlBodyKeys.contains(bodyKey)) {
                        sqlBodyKeys.add(bodyKey);
                    }
                    continue;
                }
                if (!pathNameSet.contains(p) && queryNameSet.add(p)) {
                    Object defVal = ep.defaultParams().get(p);
                    String type = inferJsonTypeFromValue(defVal);
                    String fieldName = allocateFieldName(p, "query", usedFieldNames);
                    queryFields.add(new FieldSpec(
                            p, fieldName, null, "QUERY", humanizeName(p), type, null,
                            widgetTypeForSpec(type, null, null, p, null),
                            false, defVal, null, null, null, null, null, null, null));
                }
            }
        }
        for (Map.Entry<String, Object> entry : ep.defaultParams().entrySet()) {
            String key = entry.getKey();
            if (pathNameSet.contains(key) || key.startsWith("body.") || !queryNameSet.add(key)) {
                continue;
            }
            Object defVal = entry.getValue();
            String type = inferJsonTypeFromValue(defVal);
            String fieldName = allocateFieldName(key, "query", usedFieldNames);
            queryFields.add(new FieldSpec(
                    key, fieldName, null, "QUERY", humanizeName(key), type, null,
                    widgetTypeForSpec(type, null, null, key, null),
                    false, defVal, null, null, null, null, null, null, null));
        }
        if (ep.handlerKind() == EndpointDefinition.HandlerKind.TABLE_RESOURCE
                && "GET".equalsIgnoreCase(method)
                && pathNames.isEmpty()) {
            addCollectionQueryParam(queryFields, queryNameSet, usedFieldNames, "filter", "string", null, null, "Search filter expression");
            addCollectionQueryParam(queryFields, queryNameSet, usedFieldNames, "filterColumn", "string", null, null, "Column to filter");
            addCollectionQueryParam(queryFields, queryNameSet, usedFieldNames, "sortBy", "string", null, null, "Sort column name");
            addCollectionQueryParam(queryFields, queryNameSet, usedFieldNames, "sortDir", "string", "ASC", List.of("ASC", "DESC"), "Sort direction");
            addCollectionQueryParam(queryFields, queryNameSet, usedFieldNames, "limit", "integer", 100, null, "Maximum rows to return");
            addCollectionQueryParam(queryFields, queryNameSet, usedFieldNames, "offset", "integer", 0, null, "Row offset");
        }

        // 3. Body fields
        boolean acceptsBody = acceptsBodyMethod(method) || (ep.requestSchema() != null && !ep.requestSchema().isEmpty());
        List<FieldSpec> bodyFields = new ArrayList<>();
        String bodyMode = "NONE";
        Object sampleBody = null;

        if (acceptsBody) {
            if (ep.requestSchema() != null && !ep.requestSchema().isEmpty()) {
                BodyBuildResult built = buildBodyFieldsFromSchema(ep.requestSchema(), null, usedFieldNames);
                bodyMode = built.bodyMode();
                bodyFields.addAll(built.fields());
                sampleBody = built.sampleBody();
            } else if (!sqlBodyKeys.isEmpty()) {
                bodyMode = "FIELDS";
                Map<String, Object> sample = new LinkedHashMap<>();
                for (String key : sqlBodyKeys) {
                    Object defVal = ep.defaultParams().get("body." + key);
                    if (defVal == null) {
                        defVal = ep.defaultParams().get(key);
                    }
                    String type = inferJsonTypeFromValue(defVal);
                    String fieldName = allocateFieldName(key, "body", usedFieldNames);
                    bodyFields.add(new FieldSpec(
                            key, fieldName, key, "BODY", humanizeName(key), type, null,
                            widgetTypeForSpec(type, null, null, key, null),
                            false, defVal, null, null, null, null, null, null, null));
                    sample.put(key, defVal != null ? defVal : defaultSampleValue(type, null));
                }
                sampleBody = sample;
            } else if (ep.handlerKind() == EndpointDefinition.HandlerKind.TABLE_RESOURCE
                    && optionalTableMeta != null
                    && !optionalTableMeta.columns().isEmpty()
                    && !"DELETE".equalsIgnoreCase(method)) {
                bodyMode = "FIELDS";
                Map<String, Object> sample = new LinkedHashMap<>();
                boolean isPost = "POST".equalsIgnoreCase(method);
                boolean isPatch = "PATCH".equalsIgnoreCase(method);
                for (ColumnMetadata col : optionalTableMeta.columns()) {
                    if (isPost && col.primaryKey() && col.autoGenerated()) {
                        continue;
                    }
                    if (!col.editable() && !col.primaryKey()) {
                        continue;
                    }
                    String type = jsonTypeForDatasheetType(col.datasheetType());
                    String format = jsonFormatForDatasheetType(col.datasheetType());
                    boolean required = isPost && !col.nullable() && !col.primaryKey() && col.defaultValue() == null;
                    if (isPatch) {
                        required = false;
                    }
                    Object defVal = coerceDefaultValue(col.defaultValue(), type);
                    Integer maxLen = (col.maxLength() != null && col.maxLength() > 0) ? col.maxLength() : null;
                    String fieldName = allocateFieldName(col.name(), "body", usedFieldNames);
                    bodyFields.add(new FieldSpec(
                            col.name(), fieldName, col.name(), "BODY", humanizeName(col.name()),
                            type, format,
                            widgetTypeForSpec(type, format, null, col.name(), maxLen),
                            required, defVal, null, null, null, null, null, maxLen, null));
                    sample.put(col.name(), defVal != null ? defVal : defaultSampleValue(type, format));
                }
                if (bodyFields.isEmpty()) {
                    bodyMode = "RAW_JSON";
                    bodyFields.add(rawJsonBodyField(usedFieldNames, Map.of()));
                    sampleBody = Map.of();
                } else {
                    sampleBody = sample;
                }
            } else {
                bodyMode = "RAW_JSON";
                bodyFields.add(rawJsonBodyField(usedFieldNames, Map.of()));
                sampleBody = Map.of();
            }
        }

        String title = method + " " + pathTemplate;
        return new EndpointFormDescriptor(
                "HOSTED",
                ep.endpointId(),
                null,
                null,
                method,
                pathTemplate,
                "/endpoints",
                title,
                ep.description(),
                ep.handlerKind().name(),
                bodyMode,
                List.copyOf(pathFields),
                List.copyOf(queryFields),
                List.copyOf(bodyFields),
                sampleBody,
                ep.requestSchema());
    }

    public static EndpointFormDescriptor describeRestOperation(
            RestDatasourceConfig cfg,
            String displayBaseUrl,
            RestActionMapping op) {
        if (cfg == null) {
            throw new IllegalArgumentException("REST datasource config must not be null");
        }
        if (op == null) {
            throw new IllegalArgumentException("REST operation mapping must not be null");
        }
        String method = (op.method() == null || op.method().isBlank()) ? "POST" : op.method().trim().toUpperCase(Locale.ROOT);
        String pathTemplate = op.pathTemplate() == null ? "/" : op.pathTemplate();
        Set<String> usedFieldNames = new HashSet<>();

        // 1. Path params (merge template placeholders with declared op.pathParams())
        Map<String, RestQueryParamSpec> declaredPathMap = new LinkedHashMap<>();
        for (RestQueryParamSpec p : op.pathParams()) {
            if (p != null && p.name() != null && !p.name().isBlank()) {
                declaredPathMap.put(p.name(), p);
            }
        }
        List<FieldSpec> pathFields = new ArrayList<>();
        for (String param : PathTemplateMatcher.extractParamNames(pathTemplate)) {
            RestQueryParamSpec spec = declaredPathMap.get(param);
            String type = normalizeJsonType(spec != null ? spec.type() : null);
            String format = spec != null ? spec.format() : null;
            List<String> enums = spec != null ? spec.enumValues() : null;
            Object defVal = spec != null ? coerceDefaultValue(spec.defaultValue(), type) : null;
            if (defVal == null) {
                if ("sku".equalsIgnoreCase(param)) {
                    defVal = "SKU-1001";
                } else if ("id".equalsIgnoreCase(param)) {
                    defVal = "1";
                }
            }
            String desc = spec != null ? spec.description() : null;
            String fieldName = allocateFieldName(param, "path", usedFieldNames);
            pathFields.add(new FieldSpec(
                    param, fieldName, null, "PATH", humanizeName(param),
                    type, format,
                    widgetTypeForSpec(type, format, enums, param, null),
                    true, defVal, desc, enums, null, null, null, null, null));
        }

        // 2. Query params
        List<FieldSpec> queryFields = new ArrayList<>();
        for (RestQueryParamSpec qp : op.queryParams()) {
            if (qp == null || qp.name() == null || qp.name().isBlank()) {
                continue;
            }
            String type = normalizeJsonType(qp.type());
            String format = qp.format();
            List<String> enums = qp.enumValues();
            Object defVal = coerceDefaultValue(qp.defaultValue(), type);
            String fieldName = allocateFieldName(qp.name(), "query", usedFieldNames);
            queryFields.add(new FieldSpec(
                    qp.name(), fieldName, null, "QUERY", humanizeName(qp.name()),
                    type, format,
                    widgetTypeForSpec(type, format, enums, qp.name(), null),
                    qp.required(), defVal, qp.description(), enums, null, null, null, null, null));
        }

        // 3. Body fields
        boolean acceptsBody = acceptsBodyMethod(method)
                || (op.requestSchema() != null && !op.requestSchema().isEmpty())
                || op.sampleBody() != null;
        List<FieldSpec> bodyFields = new ArrayList<>();
        String bodyMode = "NONE";
        Object sampleBody = op.sampleBody();

        if (acceptsBody) {
            if (op.requestSchema() != null && !op.requestSchema().isEmpty()) {
                BodyBuildResult built = buildBodyFieldsFromSchema(op.requestSchema(), op.sampleBody(), usedFieldNames);
                bodyMode = built.bodyMode();
                bodyFields.addAll(built.fields());
                if (sampleBody == null) {
                    sampleBody = built.sampleBody();
                }
            } else if (op.sampleBody() instanceof Map<?, ?> sampleMap && !sampleMap.isEmpty()) {
                List<FieldSpec> inferred = new ArrayList<>();
                boolean overflow = flattenSampleMap(sampleMap, "", 0, inferred, usedFieldNames);
                if (!overflow && !inferred.isEmpty()) {
                    bodyMode = "FIELDS";
                    bodyFields.addAll(inferred);
                } else {
                    // Roll back allocated field names? Allocate cleanly as RAW_JSON
                    bodyMode = "RAW_JSON";
                    bodyFields.add(rawJsonBodyField(usedFieldNames, op.sampleBody()));
                }
            } else {
                bodyMode = "RAW_JSON";
                bodyFields.add(rawJsonBodyField(usedFieldNames, op.sampleBody() != null ? op.sampleBody() : Map.of()));
                if (sampleBody == null) {
                    sampleBody = Map.of();
                }
            }
        }

        String title = op.name() != null && !op.name().isBlank()
                ? op.name() + " (" + method + " " + pathTemplate + ")"
                : method + " " + pathTemplate;
        return new EndpointFormDescriptor(
                "REST_OPERATION",
                null,
                cfg.id(),
                op.name(),
                method,
                pathTemplate,
                displayBaseUrl,
                title,
                op.description(),
                "REST_OPERATION",
                bodyMode,
                List.copyOf(pathFields),
                List.copyOf(queryFields),
                List.copyOf(bodyFields),
                sampleBody,
                op.requestSchema());
    }

    public static FormDefinition generateForm(
            EndpointFormDescriptor desc,
            String formId,
            String title,
            String layout,
            Map<String, Object> initialValues) {
        if (desc == null) {
            throw new IllegalArgumentException("Endpoint form descriptor must not be null");
        }
        String layoutMode = (layout == null || layout.isBlank()) ? "TABLE_2COL" : layout.trim().toUpperCase(Locale.ROOT);
        if (!"TABLE_2COL".equals(layoutMode) && !"COMPACT_2COL".equals(layoutMode) && !"STACKED_1COL".equals(layoutMode)) {
            throw new IllegalArgumentException(
                    "Invalid form generation layout '" + layout + "' (expected TABLE_2COL, COMPACT_2COL, or STACKED_1COL)");
        }

        String defaultIdBase = "REST_OPERATION".equalsIgnoreCase(desc.scope())
                ? "rest-" + sanitizeFormId(desc.restId()) + "-" + sanitizeFormId(desc.operationName())
                : sanitizeFormId(desc.endpointId() != null ? desc.endpointId() : desc.pathTemplate());
        String effectiveId = (formId == null || formId.isBlank())
                ? defaultIdBase + "-form"
                : FormDefinition.normalizeId(formId);
        String effectiveTitle = (title == null || title.isBlank())
                ? (desc.title() != null && !desc.title().isBlank() ? desc.title() : desc.method() + " " + desc.pathTemplate())
                : title.trim();

        Map<String, Object> overrides = initialValues == null ? Map.of() : initialValues;
        boolean twoColLabelField = "TABLE_2COL".equals(layoutMode);
        boolean compactTwoCol = "COMPACT_2COL".equals(layoutMode);

        List<FormColumn> gridCols;
        if (twoColLabelField) {
            gridCols = List.of(
                    new FormColumn("Field", 180.0, FormSizeUnit.PX, 110.0, 340.0, Boolean.TRUE),
                    new FormColumn("Value", 1.0, FormSizeUnit.FR, 180.0, null, Boolean.TRUE));
        } else if (compactTwoCol) {
            gridCols = List.of(FormColumn.fr(1), FormColumn.fr(1));
        } else {
            gridCols = List.of(FormColumn.fr(1));
        }
        int colCount = gridCols.size();
        List<FormRow> gridRows = new ArrayList<>();
        List<FormCell> gridCells = new ArrayList<>();
        int r = 0;

        // Title banner
        gridRows.add(FormRow.auto());
        gridCells.add(FormCell.widget(r++, 0, 1, colCount, styledLabel(effectiveTitle, "h2")));

        // Description subtitle
        if (desc.description() != null && !desc.description().isBlank()) {
            gridRows.add(FormRow.auto());
            gridCells.add(FormCell.widget(r++, 0, 1, colCount, styledLabel(desc.description(), "subtitle")));
        }

        // Sections
        r = appendSection(gridRows, gridCells, r, colCount, layoutMode, "Path Parameters", desc.pathParams(), overrides);
        r = appendSection(gridRows, gridCells, r, colCount, layoutMode, "Query Parameters", desc.queryParams(), overrides);
        r = appendSection(gridRows, gridCells, r, colCount, layoutMode, "Request Payload", desc.bodyFields(), overrides);

        // Action buttons
        Map<String, Object> endpointCall = buildEndpointCallConfig(desc);
        Map<String, Object> sendProps = new LinkedHashMap<>();
        sendProps.put("action", "CALL_ENDPOINT");
        sendProps.put("variant", "primary");
        sendProps.put("httpMethod", desc.method());
        if ("HOSTED".equalsIgnoreCase(desc.scope())) {
            sendProps.put("endpointPath", buildLegacyEndpointPath(desc));
        }
        sendProps.put("endpointCall", endpointCall);

        FormWidget sendBtn = new FormWidget(
                FormWidgetType.BUTTON,
                "btn-send-endpoint",
                "Send " + desc.method(),
                null,
                null,
                null,
                false,
                false,
                false,
                true,
                "Invoke " + desc.method() + " " + desc.pathTemplate(),
                List.of(),
                null,
                FormAlignment.of(FormAlignment.Horizontal.LEFT, FormAlignment.Vertical.MIDDLE),
                sendProps);
        FormWidget resetBtn = new FormWidget(
                FormWidgetType.BUTTON,
                "btn-reset-endpoint",
                "Reset",
                null,
                null,
                null,
                false,
                false,
                false,
                true,
                "Reset fields to defaults",
                List.of(),
                null,
                FormAlignment.of(FormAlignment.Horizontal.LEFT, FormAlignment.Vertical.MIDDLE),
                Map.of("action", "RESET", "variant", "secondary"));

        gridRows.add(FormRow.auto());
        if (colCount >= 2) {
            gridCells.add(FormCell.widget(r, 0, sendBtn));
            gridCells.add(FormCell.widget(r, 1, resetBtn));
        } else {
            gridCells.add(FormCell.widget(r++, 0, sendBtn));
            gridRows.add(FormRow.auto());
            gridCells.add(FormCell.widget(r, 0, resetBtn));
        }

        Map<String, Object> endpointBinding = new LinkedHashMap<>();
        endpointBinding.put("scope", desc.scope());
        if (desc.endpointId() != null) endpointBinding.put("endpointId", desc.endpointId());
        if (desc.restId() != null) endpointBinding.put("restId", desc.restId());
        if (desc.operationName() != null) endpointBinding.put("operationName", desc.operationName());
        endpointBinding.put("method", desc.method());
        endpointBinding.put("pathTemplate", desc.pathTemplate());

        Map<String, Object> formProps = new LinkedHashMap<>();
        formProps.put("gapPx", 10);
        formProps.put("endpointBinding", endpointBinding);

        String formDesc = desc.description() != null && !desc.description().isBlank()
                ? desc.description()
                : "Generated from " + ("REST_OPERATION".equalsIgnoreCase(desc.scope())
                        ? "rest:" + desc.restId() + " operation " + desc.operationName()
                        : desc.method() + " /endpoints" + desc.pathTemplate());

        return new FormDefinition(
                effectiveId,
                effectiveTitle,
                formDesc,
                null,
                null,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.FALSE,
                gridCols,
                gridRows,
                gridCells,
                formProps);
    }

    // ==================== Internal Helpers ====================

    private record BodyBuildResult(String bodyMode, List<FieldSpec> fields, Object sampleBody) {
    }

    private static BodyBuildResult buildBodyFieldsFromSchema(
            Map<String, Object> requestSchema, Object sampleHint, Set<String> usedFieldNames) {
        String rootType = requestSchema.get("type") instanceof String s ? s.toLowerCase(Locale.ROOT) : "";
        boolean hasProps = requestSchema.get("properties") instanceof Map<?, ?> pm && !pm.isEmpty();
        if ("object".equals(rootType) || hasProps) {
            if (!hasProps) {
                Object sample = sampleHint != null ? sampleHint : Map.of();
                return new BodyBuildResult("RAW_JSON", List.of(rawJsonBodyField(usedFieldNames, sample)), sample);
            }
            List<FieldSpec> collected = new ArrayList<>();
            Set<String> tempAllocated = new HashSet<>(usedFieldNames);
            boolean overflow = flattenSchemaObject(
                    requestSchema, "", sampleHint, 0, collected, tempAllocated);
            if (!overflow && !collected.isEmpty()) {
                usedFieldNames.addAll(tempAllocated);
                Object synthesized = sampleHint != null ? sampleHint : synthesizeSampleFromSchema(requestSchema, 0);
                return new BodyBuildResult("FIELDS", collected, synthesized);
            }
            Object sample = sampleHint != null ? sampleHint : synthesizeSampleFromSchema(requestSchema, 0);
            if (sample == null) sample = Map.of();
            return new BodyBuildResult("RAW_JSON", List.of(rawJsonBodyField(usedFieldNames, sample)), sample);
        }
        Object sample = sampleHint != null ? sampleHint : synthesizeSampleFromSchema(requestSchema, 0);
        if (sample == null) {
            sample = "array".equals(rootType) ? List.of() : Map.of();
        }
        return new BodyBuildResult("RAW_JSON", List.of(rawJsonBodyField(usedFieldNames, sample)), sample);
    }

    @SuppressWarnings("unchecked")
    private static boolean flattenSchemaObject(
            Map<String, Object> schema,
            String prefix,
            Object sampleHint,
            int depth,
            List<FieldSpec> out,
            Set<String> usedFieldNames) {
        Object propsObj = schema.get("properties");
        if (!(propsObj instanceof Map<?, ?> propsMap) || propsMap.isEmpty()) {
            return true;
        }
        Set<String> requiredSet = new HashSet<>();
        if (schema.get("required") instanceof List<?> reqList) {
            for (Object r : reqList) {
                if (r != null) requiredSet.add(String.valueOf(r));
            }
        }
        for (Map.Entry<?, ?> entry : propsMap.entrySet()) {
            if (out.size() >= MAX_BODY_LEAF_FIELDS) {
                return true;
            }
            String propName = String.valueOf(entry.getKey());
            String jsonPath = prefix.isEmpty() ? propName : prefix + "." + propName;
            Map<String, Object> propSchema = entry.getValue() instanceof Map<?, ?> m
                    ? (Map<String, Object>) m
                    : Map.of();
            String propType = propSchema.get("type") instanceof String s ? s.toLowerCase(Locale.ROOT) : inferTypeFromSchemaMap(propSchema);
            boolean nestedObjWithProps = ("object".equals(propType) || propSchema.containsKey("properties"))
                    && propSchema.get("properties") instanceof Map<?, ?> np && !np.isEmpty();

            if (nestedObjWithProps && depth < MAX_FLATTEN_DEPTH) {
                Object nestedSample = lookupPath(sampleHint, jsonPath);
                if (flattenSchemaObject(propSchema, jsonPath, sampleHint, depth + 1, out, usedFieldNames)) {
                    // Fallback nested object to single JSON_EDITOR if flattening overflows
                    if (out.size() >= MAX_BODY_LEAF_FIELDS) {
                        return true;
                    }
                    Object defVal = nestedSample != null ? nestedSample : synthesizeSampleFromSchema(propSchema, depth);
                    out.add(schemaLeafField(propName, jsonPath, propSchema, "object", requiredSet.contains(propName), defVal, usedFieldNames));
                }
                continue;
            }

            Object defVal = propSchema.get("default");
            if (defVal == null) {
                defVal = propSchema.get("example");
            }
            if (defVal == null) {
                defVal = lookupPath(sampleHint, jsonPath);
            }
            if (defVal == null && ("array".equals(propType) || "object".equals(propType))) {
                defVal = synthesizeSampleFromSchema(propSchema, depth);
            }
            out.add(schemaLeafField(propName, jsonPath, propSchema, propType, requiredSet.contains(propName), defVal, usedFieldNames));
        }
        return false;
    }

    private static FieldSpec schemaLeafField(
            String propName,
            String jsonPath,
            Map<String, Object> schema,
            String rawType,
            boolean required,
            Object defaultValue,
            Set<String> usedFieldNames) {
        String type = (rawType == null || rawType.isBlank()) ? "string" : rawType.toLowerCase(Locale.ROOT);
        String format = schema.get("format") instanceof String f ? f : null;
        String desc = schema.get("description") instanceof String d ? d : null;
        List<String> enums = null;
        if (schema.get("enum") instanceof List<?> el && !el.isEmpty()) {
            enums = el.stream().filter(Objects::nonNull).map(String::valueOf).toList();
            if (enums.isEmpty()) enums = null;
        }
        Double min = toDoubleOrNull(schema.get("minimum"));
        Double max = toDoubleOrNull(schema.get("maximum"));
        Integer minLen = toIntOrNull(schema.get("minLength"));
        Integer maxLen = toIntOrNull(schema.get("maxLength"));
        String pattern = schema.get("pattern") instanceof String p ? p : null;

        String rawCandidate = jsonPath.replace('.', '_');
        String fieldName = allocateFieldName(rawCandidate, "body", usedFieldNames);
        String label = schema.get("title") instanceof String t && !t.isBlank()
                ? t.trim()
                : humanizeName(jsonPath.replace('.', ' '));
        String widgetType = widgetTypeForSpec(type, format, enums, propName, maxLen);
        return new FieldSpec(
                propName, fieldName, jsonPath, "BODY", label, type, format, widgetType,
                required, defaultValue, desc, enums, min, max, minLen, maxLen, pattern);
    }

    private static boolean flattenSampleMap(
            Map<?, ?> map,
            String prefix,
            int depth,
            List<FieldSpec> out,
            Set<String> usedFieldNames) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (out.size() >= MAX_BODY_LEAF_FIELDS) {
                return true;
            }
            String key = String.valueOf(entry.getKey());
            String jsonPath = prefix.isEmpty() ? key : prefix + "." + key;
            Object val = entry.getValue();
            if (val instanceof Map<?, ?> nested && !nested.isEmpty() && depth < MAX_FLATTEN_DEPTH) {
                if (flattenSampleMap(nested, jsonPath, depth + 1, out, usedFieldNames)) {
                    return true;
                }
                continue;
            }
            String type = inferJsonTypeFromValue(val);
            String fieldName = allocateFieldName(jsonPath.replace('.', '_'), "body", usedFieldNames);
            out.add(new FieldSpec(
                    key, fieldName, jsonPath, "BODY", humanizeName(jsonPath.replace('.', ' ')),
                    type, null,
                    widgetTypeForSpec(type, null, null, key, null),
                    false, val, null, null, null, null, null, null, null));
        }
        return false;
    }

    private static FieldSpec rawJsonBodyField(Set<String> usedFieldNames, Object defaultPayload) {
        String fieldName = allocateFieldName("body", "body", usedFieldNames);
        return new FieldSpec(
                "body",
                fieldName,
                null,
                "RAW_BODY",
                "JSON Payload",
                "json",
                null,
                FormWidgetType.JSON_EDITOR.name(),
                false,
                defaultPayload != null ? defaultPayload : Map.of(),
                "Raw JSON request body",
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static int appendSection(
            List<FormRow> gridRows,
            List<FormCell> gridCells,
            int startRow,
            int colCount,
            String layoutMode,
            String heading,
            List<FieldSpec> fields,
            Map<String, Object> overrides) {
        if (fields == null || fields.isEmpty()) {
            return startRow;
        }
        int r = startRow;
        gridRows.add(FormRow.auto());
        gridCells.add(FormCell.widget(r++, 0, 1, colCount, styledLabel(heading, "callout")));

        if ("TABLE_2COL".equals(layoutMode)) {
            for (FieldSpec fs : fields) {
                gridRows.add(FormRow.auto());
                gridCells.add(FormCell.widget(r, 0, FormWidget.label(fs.label() + (fs.required() ? " *" : ""))));
                gridCells.add(FormCell.widget(r, 1, toFormWidget(fs, true, overrides)));
                r++;
            }
            return r;
        }

        if ("COMPACT_2COL".equals(layoutMode)) {
            int c = 0;
            for (FieldSpec fs : fields) {
                FormWidget w = toFormWidget(fs, false, overrides);
                boolean wide = w.type() == FormWidgetType.TEXT_AREA || w.type() == FormWidgetType.JSON_EDITOR;
                if (wide) {
                    if (c != 0) {
                        r++;
                        c = 0;
                    }
                    gridRows.add(FormRow.auto());
                    gridCells.add(FormCell.widget(r++, 0, 1, 2, w));
                } else {
                    if (c == 0) {
                        gridRows.add(FormRow.auto());
                    }
                    gridCells.add(FormCell.widget(r, c, w));
                    if (c == 0) {
                        c = 1;
                    } else {
                        c = 0;
                        r++;
                    }
                }
            }
            if (c != 0) {
                r++;
            }
            return r;
        }

        // STACKED_1COL
        for (FieldSpec fs : fields) {
            gridRows.add(FormRow.auto());
            gridCells.add(FormCell.widget(r++, 0, toFormWidget(fs, false, overrides)));
        }
        return r;
    }

    private static FormWidget toFormWidget(FieldSpec fs, boolean hideLabel, Map<String, Object> overrides) {
        FormWidgetType widgetType = FormWidgetType.valueOf(fs.widgetType());
        Map<String, Object> props = new LinkedHashMap<>();
        if (hideLabel) {
            props.put("hideLabel", true);
        }
        if (widgetType == FormWidgetType.UUID_INPUT) {
            props.put("autoGenerate", false);
        }
        if (widgetType == FormWidgetType.TEXT_AREA) {
            props.put("rows", 3);
        }
        if (widgetType == FormWidgetType.JSON_EDITOR) {
            props.put("rows", "RAW_BODY".equals(fs.section()) ? 6 : 4);
        }

        List<FormWidgetOption> options = List.of();
        if (fs.enumValues() != null && !fs.enumValues().isEmpty()) {
            options = fs.enumValues().stream().map(FormWidgetOption::of).toList();
        }

        Double step = "integer".equalsIgnoreCase(fs.type()) ? 1.0 : null;
        FormWidgetValidation validation = (fs.minLength() != null || fs.maxLength() != null
                || fs.min() != null || fs.max() != null || step != null || fs.pattern() != null)
                ? new FormWidgetValidation(fs.minLength(), fs.maxLength(), fs.min(), fs.max(), step, fs.pattern(), null, null)
                : null;

        // Keep structured JSON defaults as-is; runtime handles both string and object/array
        Object defaultValue = overrides.containsKey(fs.fieldName())
                ? overrides.get(fs.fieldName())
                : (overrides.containsKey(fs.name()) ? overrides.get(fs.name()) : fs.defaultValue());

        String placeholder = fs.description() != null && !fs.description().isBlank()
                ? fs.description()
                : (fs.defaultValue() != null && !("boolean".equalsIgnoreCase(fs.type()))
                        ? String.valueOf(fs.defaultValue())
                        : null);

        return new FormWidget(
                widgetType,
                null,
                fs.label(),
                fs.fieldName(),
                placeholder,
                defaultValue,
                fs.required(),
                false,
                false,
                true,
                fs.description(),
                options,
                validation,
                null,
                props);
    }

    private static Map<String, Object> buildEndpointCallConfig(EndpointFormDescriptor desc) {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("scope", desc.scope());
        if (desc.endpointId() != null) call.put("endpointId", desc.endpointId());
        if (desc.restId() != null) call.put("restId", desc.restId());
        if (desc.operationName() != null) call.put("operationName", desc.operationName());
        call.put("method", desc.method());
        call.put("pathTemplate", desc.pathTemplate());
        call.put("pathParams", toCallParamEntries(desc.pathParams(), false));
        call.put("queryParams", toCallParamEntries(desc.queryParams(), false));
        call.put("bodyMode", desc.bodyMode());
        if ("RAW_JSON".equals(desc.bodyMode()) && !desc.bodyFields().isEmpty()) {
            call.put("rawBodyField", desc.bodyFields().getFirst().fieldName());
            call.put("bodyFields", List.of());
        } else {
            call.put("bodyFields", toCallParamEntries(desc.bodyFields(), true));
        }
        return call;
    }

    private static List<Map<String, Object>> toCallParamEntries(List<FieldSpec> specs, boolean includeJsonPath) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (FieldSpec fs : specs) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", fs.name());
            entry.put("fieldName", fs.fieldName());
            entry.put("type", fs.type());
            entry.put("required", fs.required());
            if (includeJsonPath && fs.jsonPath() != null) {
                entry.put("jsonPath", fs.jsonPath());
            }
            out.add(entry);
        }
        return out;
    }

    private static String buildLegacyEndpointPath(EndpointFormDescriptor desc) {
        String path = desc.pathTemplate() == null ? "/" : desc.pathTemplate();
        for (FieldSpec p : desc.pathParams()) {
            path = path.replace(":" + p.name(), "{{" + p.fieldName() + "}}")
                    .replace("{" + p.name() + "}", "{{" + p.fieldName() + "}}");
        }
        return "/endpoints" + (path.startsWith("/") ? path : "/" + path);
    }

    private static FormWidget styledLabel(String text, String style) {
        return new FormWidget(
                FormWidgetType.LABEL, null, text, null, null, null,
                false, false, false, true, null, List.of(), null, null,
                Map.of("text", text, "style", style));
    }

    private static void addCollectionQueryParam(
            List<FieldSpec> queryFields,
            Set<String> queryNameSet,
            Set<String> usedFieldNames,
            String name,
            String type,
            Object defaultValue,
            List<String> enums,
            String description) {
        if (!queryNameSet.add(name)) {
            return;
        }
        String fieldName = allocateFieldName(name, "query", usedFieldNames);
        queryFields.add(new FieldSpec(
                name, fieldName, null, "QUERY", humanizeName(name), type, null,
                widgetTypeForSpec(type, null, enums, name, null),
                false, defaultValue, description, enums, null, null, null, null, null));
    }

    private static ColumnMetadata findPrimaryKeyColumn(TableMetadata meta, String paramName) {
        for (ColumnMetadata col : meta.columns()) {
            if (col.name().equalsIgnoreCase(paramName)) {
                return col;
            }
        }
        if (!meta.primaryKeyColumns().isEmpty()) {
            String pk = meta.primaryKeyColumns().getFirst();
            for (ColumnMetadata col : meta.columns()) {
                if (col.name().equalsIgnoreCase(pk)) {
                    return col;
                }
            }
        }
        return null;
    }

    private static boolean acceptsBodyMethod(String method) {
        return "POST".equalsIgnoreCase(method)
                || "PUT".equalsIgnoreCase(method)
                || "PATCH".equalsIgnoreCase(method)
                || "*".equals(method);
    }

    private static String widgetTypeForSpec(
            String type, String format, List<String> enumValues, String name, Integer maxLen) {
        if (enumValues != null && !enumValues.isEmpty()) {
            return FormWidgetType.SELECT.name();
        }
        String t = type == null ? "string" : type.toLowerCase(Locale.ROOT);
        String f = format == null ? "" : format.toLowerCase(Locale.ROOT);
        return switch (t) {
            case "boolean" -> FormWidgetType.CHECKBOX.name();
            case "integer", "number" -> FormWidgetType.NUMBER_INPUT.name();
            case "object", "array", "json" -> FormWidgetType.JSON_EDITOR.name();
            default -> switch (f) {
                case "date" -> FormWidgetType.DATE_PICKER.name();
                case "date-time", "datetime" -> FormWidgetType.DATETIME_PICKER.name();
                case "uuid" -> FormWidgetType.UUID_INPUT.name();
                default -> {
                    String lowerName = name == null ? "" : name.toLowerCase(Locale.ROOT);
                    yield ((maxLen != null && maxLen > 255)
                            || lowerName.equals("prompt")
                            || lowerName.equals("input")
                            || lowerName.equals("notes")
                            || lowerName.equals("message")
                            || lowerName.equals("description")
                            || lowerName.equals("body")
                            || lowerName.equals("content"))
                            ? FormWidgetType.TEXT_AREA.name()
                            : FormWidgetType.TEXT_INPUT.name();
                }
            };
        };
    }

    private static String allocateFieldName(String rawName, String sectionPrefix, Set<String> usedFieldNames) {
        String base = sanitizeFieldName(rawName);
        if (usedFieldNames.add(base.toLowerCase(Locale.ROOT))) {
            return base;
        }
        String prefixed = sectionPrefix + "_" + base;
        if (usedFieldNames.add(prefixed.toLowerCase(Locale.ROOT))) {
            return prefixed;
        }
        int i = 2;
        while (!usedFieldNames.add((prefixed + "_" + i).toLowerCase(Locale.ROOT))) {
            i++;
        }
        return prefixed + "_" + i;
    }

    private static String sanitizeFieldName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "field";
        }
        String cleaned = raw.trim().replaceAll("[^A-Za-z0-9_]+", "_").replaceAll("^_+|_+$", "");
        if (cleaned.isEmpty()) {
            return "field";
        }
        return Character.isDigit(cleaned.charAt(0)) ? "p_" + cleaned : cleaned;
    }

    private static String sanitizeFormId(String raw) {
        String cleaned = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        if (cleaned.isEmpty() || !Character.isLetterOrDigit(cleaned.charAt(0))) {
            return "endpoint";
        }
        return cleaned;
    }

    private static String humanizeName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String spaced = raw.trim()
                .replaceAll("([a-z0-9])([A-Z])", "$1 $2")
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceAll("\\s+", " ");
        String[] parts = spaced.split(" ");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            String lower = part.toLowerCase(Locale.ROOT);
            if ("id".equals(lower) || "sku".equals(lower) || "uuid".equals(lower) || "url".equals(lower) || "api".equals(lower)) {
                sb.append(lower.toUpperCase(Locale.ROOT));
            } else {
                sb.append(Character.toUpperCase(lower.charAt(0))).append(lower.substring(1));
            }
        }
        return sb.toString();
    }

    private static String jsonTypeForDatasheetType(DatasheetType dt) {
        if (dt == null) return "string";
        return switch (dt) {
            case INTEGER -> "integer";
            case DECIMAL -> "number";
            case BOOLEAN -> "boolean";
            case JSON -> "json";
            default -> "string";
        };
    }

    private static String jsonFormatForDatasheetType(DatasheetType dt) {
        if (dt == null) return null;
        return switch (dt) {
            case DATE -> "date";
            case TIMESTAMP -> "date-time";
            case UUID -> "uuid";
            default -> null;
        };
    }

    private static String normalizeJsonType(String declaredType) {
        if (declaredType != null && !declaredType.isBlank()) {
            return declaredType.trim().toLowerCase(Locale.ROOT);
        }
        return "string";
    }

    private static String inferJsonTypeFromValue(Object val) {
        return switch (val) {
            case Boolean _ -> "boolean";
            case Integer _, Long _ -> "integer";
            case Number _ -> "number";
            case List<?> _ -> "array";
            case Map<?, ?> _ -> "object";
            case null, default -> "string";
        };
    }

    private static String inferTypeFromSchemaMap(Map<String, Object> schema) {
        if (schema.containsKey("properties")) return "object";
        if (schema.containsKey("items")) return "array";
        return "string";
    }

    private static Object coerceDefaultValue(String raw, String jsonType) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return switch (jsonType == null ? "string" : jsonType.toLowerCase(Locale.ROOT)) {
                case "integer" -> Long.parseLong(trimmed);
                case "number" -> Double.parseDouble(trimmed);
                case "boolean" -> Boolean.parseBoolean(trimmed);
                default -> raw;
            };
        } catch (Exception ignored) {
            return raw;
        }
    }

    private static Object defaultSampleValue(String type, String format) {
        if ("uuid".equalsIgnoreCase(format)) {
            return "00000000-0000-4000-8000-000000000000";
        }
        return switch (type == null ? "string" : type.toLowerCase(Locale.ROOT)) {
            case "integer" -> 1;
            case "number" -> 0.5;
            case "boolean" -> false;
            case "array" -> List.of();
            case "object", "json" -> Map.of();
            default -> "";
        };
    }

    private static Object synthesizeSampleFromSchema(Map<String, Object> schema, int depth) {
        if (schema == null || schema.isEmpty() || depth > 4) {
            return null;
        }
        if (schema.containsKey("example")) {
            return schema.get("example");
        }
        if (schema.containsKey("default")) {
            return schema.get("default");
        }
        if (schema.get("enum") instanceof List<?> el && !el.isEmpty()) {
            return el.getFirst();
        }
        String type = schema.get("type") instanceof String s ? s.toLowerCase(Locale.ROOT) : inferTypeFromSchemaMap(schema);
        if ("object".equals(type)) {
            if (schema.get("properties") instanceof Map<?, ?> props) {
                Map<String, Object> out = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : props.entrySet()) {
                    if (e.getValue() instanceof Map<?, ?> pm) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> propMap = (Map<String, Object>) pm;
                        out.put(String.valueOf(e.getKey()), synthesizeSampleFromSchema(propMap, depth + 1));
                    }
                }
                return out;
            }
            return Collections.emptyMap();
        }
        if ("array".equals(type)) {
            if (schema.get("items") instanceof Map<?, ?> im) {
                @SuppressWarnings("unchecked")
                Map<String, Object> itemMap = (Map<String, Object>) im;
                Object item = synthesizeSampleFromSchema(itemMap, depth + 1);
                return item == null ? List.of() : List.of(item);
            }
            return List.of();
        }
        String format = schema.get("format") instanceof String f ? f : null;
        return defaultSampleValue(type, format);
    }

    private static Object lookupPath(Object root, String dottedPath) {
        if (!(root instanceof Map<?, ?>) || dottedPath == null || dottedPath.isBlank()) {
            return null;
        }
        String[] parts = dottedPath.split("\\.");
        Object cur = root;
        for (String part : parts) {
            if (cur instanceof Map<?, ?> m && m.containsKey(part)) {
                cur = m.get(part);
            } else {
                return null;
            }
        }
        return cur;
    }

    private static Double toDoubleOrNull(Object raw) {
        if (raw instanceof Number n && Double.isFinite(n.doubleValue())) {
            return n.doubleValue();
        }
        return null;
    }

    private static Integer toIntOrNull(Object raw) {
        if (raw instanceof Number n) {
            return n.intValue();
        }
        return null;
    }
}
