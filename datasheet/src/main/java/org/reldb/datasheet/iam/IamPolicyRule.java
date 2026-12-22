package org.reldb.datasheet.iam;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Policy rule binding a principal or role to allowed/denied actions on tables,
 * hosted endpoints, plugins, or datasheets.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record IamPolicyRule(
        @JsonProperty("id") String id,
        @JsonProperty("principal") String principal,
        @JsonProperty("targetType") TargetType targetType,
        @JsonProperty("targetPattern") String targetPattern,
        @JsonProperty("actions") Set<String> actions,
        @JsonProperty("effect") Effect effect,
        @JsonProperty("description") String description) {

    public enum TargetType {
        DATASOURCE,
        TABLE,
        VIEW,
        UPDATE,
        FORM,
        REPORT,
        APPLICATION,
        ENDPOINT,
        PLUGIN,
        DATASHEET,
        ADMIN,
        ALL
    }

    public enum Effect {
        ALLOW,
        DENY
    }

    @JsonCreator
    public IamPolicyRule {
        principal = (principal == null || principal.isBlank()) ? "*" : principal.trim();
        targetType = targetType == null ? TargetType.ALL : targetType;
        targetPattern = (targetPattern == null || targetPattern.isBlank()) ? "*" : targetPattern.trim();
        actions = actions == null || actions.isEmpty()
                ? Set.of("*")
                : Collections.unmodifiableSet(new LinkedHashSet<>(actions));
        effect = effect == null ? Effect.ALLOW : effect;
    }
}
