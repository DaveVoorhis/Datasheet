package org.reldb.datasheet.type;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.sdk.CellUri;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.DatasheetTypeDefinition;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persisted configuration for a programmatically extended, declarative, or linked {@code ds://}
 * Datasheet column type stored in {@link org.reldb.datasheet.store.DatasheetManifest}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record CustomDatasheetTypeConfig(
        @JsonProperty("name") String name,
        @JsonProperty("baseType") DatasheetType baseType,
        @JsonProperty("description") String description,
        @JsonProperty("defaultSqlType") String defaultSqlType,
        @JsonProperty("maxLength") Integer maxLength,
        @JsonProperty("defaultValue") String defaultValue,
        @JsonProperty("pattern") String pattern,
        @JsonProperty("placeholder") String placeholder,
        @JsonProperty("inputHint") String inputHint,
        @JsonProperty("align") String align,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("config") Map<String, Object> config,
        @JsonProperty("shareable") boolean shareable,
        @JsonProperty("sourceCellId") String sourceCellId,
        @JsonProperty("sourceUri") String sourceUri) {

    @JsonCreator
    public CustomDatasheetTypeConfig {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Custom type name must not be blank");
        }
        name = name.trim().toUpperCase(java.util.Locale.ROOT);
        baseType = (baseType == null || baseType == DatasheetType.UNKNOWN) ? DatasheetType.STRING : baseType;
        description = blankToNull(description);
        defaultSqlType = blankToNull(defaultSqlType);
        defaultValue = (defaultValue == null || defaultValue.isBlank()) ? null : defaultValue;
        pattern = (pattern == null || pattern.isBlank()) ? null : pattern;
        placeholder = (placeholder == null || placeholder.isBlank()) ? null : placeholder;
        inputHint = blankToNull(inputHint);
        align = blankToNull(align);
        pluginName = blankToNull(pluginName);
        runtime = blankToNull(runtime);
        gitRepo = blankToNull(gitRepo);
        gitCommitHash = blankToNull(gitCommitHash);
        config = (config == null || config.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(config));
        sourceCellId = blankToNull(sourceCellId);
        sourceUri = blankToNull(sourceUri);
    }

    public DatasheetTypeDefinition toDefinition(String localCellId, String datasheetId) {
        boolean programmatic = pluginName != null && !pluginName.isBlank();
        String uri = sourceUri;
        if (uri == null && shareable && localCellId != null && !localCellId.isBlank()) {
            uri = CellUri.forType(localCellId, datasheetId, name).toString();
        }
        return new DatasheetTypeDefinition(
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
                false,
                programmatic,
                pluginName,
                runtime,
                gitRepo,
                gitCommitHash,
                config,
                shareable,
                sourceCellId,
                uri);
    }

    public CustomDatasheetTypeConfig withShareable(boolean isShareable, String localCellId, String datasheetId) {
        String nextUri = sourceCellId != null ? sourceUri : (isShareable && localCellId != null
                ? CellUri.forType(localCellId, datasheetId, name).toString()
                : null);
        return new CustomDatasheetTypeConfig(
                name, baseType, description, defaultSqlType, maxLength, defaultValue, pattern,
                placeholder, inputHint, align, pluginName, runtime, gitRepo, gitCommitHash,
                config, isShareable, sourceCellId, nextUri);
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }
}
