package org.reldb.datasheet.iam;

import java.util.Locale;

/**
 * Granular resource categories controlled by Datasheet RBAC policies.
 */
public enum IamResourceType {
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
    ALL;

    public static IamResourceType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return ALL;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "APP", "APPS", "APPLICATION", "APPLICATIONS" -> APPLICATION;
            case "FORMS" -> FORM;
            case "REPORTS" -> REPORT;
            case "VIEWS" -> VIEW;
            case "UPDATES" -> UPDATE;
            case "DATASOURCES", "DS" -> DATASOURCE;
            case "TABLES" -> TABLE;
            case "ENDPOINTS" -> ENDPOINT;
            case "PLUGINS" -> PLUGIN;
            case "DATASHEETS" -> DATASHEET;
            case "SYSTEM" -> ADMIN;
            default -> valueOf(norm);
        };
    }

    public static IamResourceType fromLegacyTarget(IamPolicyRule.TargetType targetType) {
        if (targetType == null) {
            return ALL;
        }
        return valueOf(targetType.name());
    }

    public IamPolicyRule.TargetType toLegacyTarget() {
        return IamPolicyRule.TargetType.valueOf(name());
    }
}
