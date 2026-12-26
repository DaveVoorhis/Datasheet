package org.reldb.datasheet.sdk;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Describes a fundamental or programmatically extended / shared Datasheet column type.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record DatasheetTypeDefinition(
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
        @JsonProperty("builtIn") boolean builtIn,
        @JsonProperty("programmatic") boolean programmatic,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("config") Map<String, Object> config,
        @JsonProperty("shareable") boolean shareable,
        @JsonProperty("sourceSiteId") @JsonAlias("sourceCellId") String sourceSiteId,
        @JsonProperty("sourceUri") String sourceUri) {

    @JsonCreator
    public DatasheetTypeDefinition {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Datasheet type name must not be blank");
        }
        name = name.trim().toUpperCase();
        baseType = baseType == null ? DatasheetType.STRING : baseType;
        description = (description == null || description.isBlank()) ? null : description.trim();
        defaultSqlType = (defaultSqlType == null || defaultSqlType.isBlank()) ? null : defaultSqlType.trim();
        defaultValue = (defaultValue == null || defaultValue.isBlank()) ? null : defaultValue;
        pattern = (pattern == null || pattern.isBlank()) ? null : pattern;
        placeholder = (placeholder == null || placeholder.isBlank()) ? null : placeholder;
        inputHint = (inputHint == null || inputHint.isBlank()) ? null : inputHint.trim();
        align = (align == null || align.isBlank()) ? null : align.trim();
        pluginName = (pluginName == null || pluginName.isBlank()) ? null : pluginName.trim();
        runtime = (runtime == null || runtime.isBlank()) ? null : runtime.trim();
        gitRepo = (gitRepo == null || gitRepo.isBlank()) ? null : gitRepo.trim();
        gitCommitHash = (gitCommitHash == null || gitCommitHash.isBlank()) ? null : gitCommitHash.trim();
        config = config == null || config.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(config));
        sourceSiteId = (sourceSiteId == null || sourceSiteId.isBlank()) ? null : sourceSiteId.trim();
        sourceUri = (sourceUri == null || sourceUri.isBlank()) ? null : sourceUri.trim();
    }

    public DatasheetTypeDefinition(
            String name,
            DatasheetType baseType,
            String description,
            String defaultSqlType,
            Integer maxLength,
            String defaultValue,
            String pattern,
            String placeholder,
            String inputHint,
            String align) {
        this(name, baseType, description, defaultSqlType, maxLength, defaultValue, pattern,
                placeholder, inputHint, align, false, true, null, null, null, null, Map.of(), false, null, null);
    }

    public DatasheetTypeDefinition withShareMetadata(boolean isShareable, String siteId, String uri) {
        return new DatasheetTypeDefinition(
                name, baseType, description, defaultSqlType, maxLength, defaultValue, pattern,
                placeholder, inputHint, align, builtIn, programmatic, pluginName, runtime,
                gitRepo, gitCommitHash, config, isShareable, siteId, uri);
    }
}
