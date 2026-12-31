package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Declarative MCP tool scoping policy configured via CLI/env or per-Datasheet {@code manifest.json}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record McpPolicyConfig(
        @JsonProperty("profile") McpProfile profile,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) @JsonProperty("allowTools") List<String> allowTools,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) @JsonProperty("denyTools") List<String> denyTools,
        @JsonProperty("requireApproval") Boolean requireApproval,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) @JsonProperty("requireApprovalRoles") List<String> requireApprovalRoles) {

    private static final McpPolicyConfig EMPTY = new McpPolicyConfig(null, List.of(), List.of(), null, List.of());

    /**
     * Backward-compatible 3-argument constructor for Phase 1 callers.
     */
    public McpPolicyConfig(McpProfile profile, List<String> allowTools, List<String> denyTools) {
        this(profile, allowTools, denyTools, null, List.of());
    }

    @JsonCreator
    public McpPolicyConfig {
        allowTools = normalizeList(allowTools);
        denyTools = normalizeList(denyTools);
        requireApprovalRoles = normalizeList(requireApprovalRoles);
    }

    public static McpPolicyConfig empty() {
        return EMPTY;
    }

    public static McpPolicyConfig ofProfile(McpProfile profile) {
        return profile == null ? EMPTY : new McpPolicyConfig(profile, List.of(), List.of(), null, List.of());
    }

    public boolean isEmpty() {
        return profile == null
                && allowTools.isEmpty()
                && denyTools.isEmpty()
                && requireApproval == null
                && requireApprovalRoles.isEmpty();
    }

    public boolean isApprovalRequired(boolean authEnabled, Set<String> callerRoles) {
        if (Boolean.TRUE.equals(requireApproval)) {
            return true;
        }
        if (requireApprovalRoles.isEmpty()) {
            return false;
        }
        if (!authEnabled) {
            return false;
        }
        if (callerRoles == null || callerRoles.isEmpty()) {
            return false;
        }
        for (String required : requireApprovalRoles) {
            for (String held : callerRoles) {
                if (held != null && required.equalsIgnoreCase(held.trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    public Map<String, Object> toSummaryMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (profile != null) {
            out.put("profile", profile.wireName());
        }
        if (!allowTools.isEmpty()) {
            out.put("allowTools", allowTools);
        }
        if (!denyTools.isEmpty()) {
            out.put("denyTools", denyTools);
        }
        if (requireApproval != null) {
            out.put("requireApproval", requireApproval);
        }
        if (!requireApprovalRoles.isEmpty()) {
            out.put("requireApprovalRoles", requireApprovalRoles);
        }
        return out;
    }

    public static List<String> parseCsvToolList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String[] parts = raw.split("[,\\s]+");
        List<String> items = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                items.add(part);
            }
        }
        return normalizeList(items);
    }

    private static List<String> normalizeList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String entry : raw) {
            if (entry == null) {
                continue;
            }
            String trimmed = entry.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                seen.add(trimmed);
            }
        }
        return seen.isEmpty() ? List.of() : List.copyOf(seen);
    }
}
