package org.reldb.datasheet.iam;

import java.util.Locale;

/**
 * Granular actions supported by Datasheet RBAC policies.
 */
public enum IamAction {
    READ("read"),
    WRITE("write"),
    ALTER("alter"),
    DELETE("delete"),
    INSERT("insert"),
    UPDATE("update"),
    INVOKE("invoke"),
    ADMIN("admin"),
    ALL("*");

    private final String wireName;

    IamAction(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static IamAction parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return READ;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case "*" -> ALL;
            case "read", "view", "list", "select" -> READ;
            case "write", "edit", "modify" -> WRITE;
            case "alter", "ddl", "manage", "configure", "design" -> ALTER;
            case "delete", "drop", "remove", "truncate" -> DELETE;
            case "insert", "create", "add" -> INSERT;
            case "update", "patch", "put" -> UPDATE;
            case "invoke", "execute", "run", "call" -> INVOKE;
            case "admin" -> ADMIN;
            default -> READ;
        };
    }
}
