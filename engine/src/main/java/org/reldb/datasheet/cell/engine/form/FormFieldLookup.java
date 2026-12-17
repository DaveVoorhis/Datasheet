package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.cell.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.cell.sdk.LookupOption;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Custom form-field lookup configuration attached to a {@link FormWidget}.
 *
 * <p>Supports overriding or disabling a datasource-level lookup on a form field:
 * <ul>
 *     <li>{@code AUTO}: inherit any lookup defined on the bound datasource/write-target column (default).</li>
 *     <li>{@code NONE}: disable datasource lookup inheritance for this field on this form.</li>
 *     <li>{@code STATIC}: inline selectable options.</li>
 *     <li>{@code TABLE}: selectable options queried from any Cell datasource table.</li>
 *     <li>{@code CODE}: dynamic selectable options produced by a polyglot {@code CellPlugin}.</li>
 * </ul></p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormFieldLookup(
        @JsonProperty("sourceType") String sourceType,
        @JsonProperty("allowCustomValue") Boolean allowCustomValue,
        @JsonProperty("targetDatasourceId") String targetDatasourceId,
        @JsonProperty("targetTable") String targetTable,
        @JsonProperty("valueColumn") String valueColumn,
        @JsonProperty("displayColumns") List<String> displayColumns,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("staticOptions") List<LookupOption> staticOptions) {

    private static final Set<String> VALID_TYPES = Set.of("AUTO", "NONE", "STATIC", "TABLE", "CODE");

    @JsonCreator
    public FormFieldLookup {
        sourceType = (sourceType == null || sourceType.isBlank())
                ? "AUTO"
                : sourceType.trim().toUpperCase(Locale.ROOT);
        if (!VALID_TYPES.contains(sourceType)) {
            throw new IllegalArgumentException(
                    "Invalid form field lookup sourceType '" + sourceType
                            + "'. Expected: AUTO, NONE, STATIC, TABLE, CODE");
        }
        allowCustomValue = allowCustomValue == null ? Boolean.FALSE : allowCustomValue;
        targetDatasourceId = trimToNull(targetDatasourceId);
        targetTable = trimToNull(targetTable);
        valueColumn = trimToNull(valueColumn);
        displayColumns = displayColumns == null ? List.of() : displayColumns.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .toList();
        pluginName = trimToNull(pluginName);
        runtime = trimToNull(runtime);
        gitRepo = trimToNull(gitRepo);
        gitCommitHash = trimToNull(gitCommitHash);
        staticOptions = staticOptions == null ? List.of() : List.copyOf(staticOptions);
    }

    @JsonIgnore
    public boolean isNone() {
        return "NONE".equals(sourceType);
    }

    @JsonIgnore
    public boolean isAuto() {
        return "AUTO".equals(sourceType);
    }

    @JsonIgnore
    public boolean isCustom() {
        return "STATIC".equals(sourceType) || "TABLE".equals(sourceType) || "CODE".equals(sourceType);
    }

    @JsonIgnore
    public boolean isAllowCustomValue() {
        return Boolean.TRUE.equals(allowCustomValue);
    }

    /**
     * Converts a custom form-field lookup ({@code STATIC}, {@code TABLE}, {@code CODE}) into a
     * {@link ColumnLookupMetadata} instance suitable for {@code LookupService.resolveForMetadata(...)}.
     */
    public ColumnLookupMetadata toLookupMetadata(String columnName) {
        if (!isCustom()) {
            return null;
        }
        String effectiveCol = (columnName == null || columnName.isBlank()) ? "value" : columnName.trim();
        return new ColumnLookupMetadata(
                "form-lkp:" + effectiveCol,
                effectiveCol,
                sourceType,
                false,
                isAllowCustomValue(),
                null,
                targetDatasourceId,
                targetTable,
                valueColumn,
                displayColumns,
                Map.of(),
                pluginName,
                runtime,
                gitRepo,
                gitCommitHash,
                staticOptions);
    }

    public FormFieldLookup withTarget(String newDatasourceId, String newTableName) {
        return new FormFieldLookup(
                sourceType, allowCustomValue, newDatasourceId, newTableName,
                valueColumn, displayColumns, pluginName, runtime, gitRepo, gitCommitHash, staticOptions);
    }

    public FormFieldLookup withGitRepo(String newGitRepo) {
        return new FormFieldLookup(
                sourceType, allowCustomValue, targetDatasourceId, targetTable,
                valueColumn, displayColumns, pluginName, runtime, newGitRepo, gitCommitHash, staticOptions);
    }

    private static String trimToNull(String raw) {
        return (raw == null || raw.isBlank()) ? null : raw.trim();
    }
}
